package com.portfolio.access.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.portfolio.access.config.AccessProperties
import com.portfolio.access.domain.AccessRequest
import com.portfolio.access.domain.AccessRequestRepository
import com.portfolio.access.domain.Attachment
import com.portfolio.access.domain.AttachmentRepository
import com.portfolio.access.domain.CheckRecordRepository
import com.portfolio.access.domain.CheckResult
import com.portfolio.access.domain.RequestStatus
import com.portfolio.access.storage.DocumentStorage
import com.portfolio.access.support.BadRequestException
import com.portfolio.access.support.ConflictException
import com.portfolio.access.support.Hashing
import com.portfolio.access.support.IdempotencyConflictException
import com.portfolio.access.support.NotFoundException
import com.portfolio.access.support.PayloadTooLargeException
import com.portfolio.access.support.afterRollback
import com.portfolio.access.web.CreateAccessRequest
import com.portfolio.access.web.ReviseAccessRequest
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.multipart.MultipartFile
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

data class RequestSubmittedEvent(val requestId: String)

data class CreateResult(val request: AccessRequest, val created: Boolean)

/** 신청자(EMPLOYEE)가 쓰는 기능 */
@Service
class AccessRequestService(
    private val requests: AccessRequestRepository,
    private val attachments: AttachmentRepository,
    private val checkRecords: CheckRecordRepository,
    private val storage: DocumentStorage,
    private val audit: AuditService,
    private val events: ApplicationEventPublisher,
    private val objectMapper: ObjectMapper,
    private val props: AccessProperties,
    transactionManager: PlatformTransactionManager,
) {
    private val tx = TransactionTemplate(transactionManager)

    /**
     * 멱등 생성. 네트워크 재시도로 같은 요청이 여러 번 와도 신청은 하나만 만든다.
     * 동시에 두 요청이 들어와 둘 다 "없음"을 보고 insert 하면 (requester_id, idempotency_key) 유니크 제약이
     * 하나를 막는다. 막힌 쪽은 트랜잭션 밖에서 먼저 만들어진 신청을 다시 읽어 같은 응답을 돌려준다.
     */
    fun create(requesterId: String, idempotencyKey: String, body: CreateAccessRequest): CreateResult {
        val requestHash = Hashing.sha256Hex(objectMapper.writeValueAsBytes(body))

        requests.findByRequesterIdAndIdempotencyKey(requesterId, idempotencyKey)?.let {
            return replay(it, requestHash)
        }
        return try {
            val created = tx.execute {
                requests.findFirstByRequesterIdAndTargetSystemAndPermissionLevelAndStatusIn(
                    requesterId, body.targetSystem, body.permissionLevel, IN_PROGRESS,
                )?.let {
                    throw ConflictException("같은 권한으로 진행 중인 신청이 있습니다(requestId=${it.id}). 그 신청을 이어서 진행해 주세요.")
                }
                val request = requests.saveAndFlush(
                    AccessRequest(
                        requesterId = requesterId,
                        idempotencyKey = idempotencyKey,
                        requestHash = requestHash,
                        targetSystem = body.targetSystem,
                        permissionLevel = body.permissionLevel,
                        reason = body.reason.trim(),
                        requestedDays = body.requestedDays,
                    ),
                )
                audit.record(request.id, requesterId, "REQUEST_CREATED", to = request.status,
                    detail = "${request.targetSystem}/${request.permissionLevel}/${request.requestedDays}d")
                request
            }!!
            CreateResult(created, created = true)
        } catch (e: DataIntegrityViolationException) {
            // 두 제약 중 하나에 걸렸다: 같은 멱등키(재시도)면 처음 만든 신청을 돌려주고,
            // 아니면 다른 키로 거의 동시에 온 같은 권한 신청이라 진행 중인 신청을 알려준다.
            requests.findByRequesterIdAndIdempotencyKey(requesterId, idempotencyKey)?.let { return replay(it, requestHash) }
            val inProgress = requests.findFirstByRequesterIdAndTargetSystemAndPermissionLevelAndStatusIn(
                requesterId, body.targetSystem, body.permissionLevel, IN_PROGRESS,
            ) ?: throw e
            throw ConflictException("같은 권한으로 진행 중인 신청이 있습니다(requestId=${inProgress.id}). 그 신청을 이어서 진행해 주세요.")
        }
    }

    private fun replay(existing: AccessRequest, requestHash: String): CreateResult {
        if (existing.requestHash != requestHash) throw IdempotencyConflictException()
        return CreateResult(existing, created = false)
    }

    /** 증빙 파일 업로드. 한도를 넘으면 "권한 없음" 같은 엉뚱한 오류가 아니라, 이유를 담은 413 을 돌려준다. */
    @Transactional
    fun uploadAttachment(requesterId: String, requestId: String, file: MultipartFile): Attachment {
        val request = getOwned(requesterId, requestId)
        if (request.status != RequestStatus.DRAFT && request.status != RequestStatus.RESUBMISSION_REQUIRED) {
            throw ConflictException("현재 상태(${request.status})에서는 파일을 올릴 수 없습니다.")
        }
        val maxBytes = props.upload.maxBytes
        if (file.size > maxBytes) {
            throw PayloadTooLargeException(
                "파일이 너무 큽니다(%.1fMB). %dMB 이하로 줄여서 다시 올려 주세요.".format(file.size / 1048576.0, maxBytes / 1048576),
            )
        }
        val contentType = file.contentType ?: ""
        if (contentType !in ALLOWED_CONTENT_TYPES) {
            throw BadRequestException("PDF, JPEG, PNG 파일만 올릴 수 있습니다.")
        }
        val bytes = file.bytes
        // 확장자/Content-Type 은 위조할 수 있으므로 실제 내용이 그 형식인지 확인한다.
        if (!looksLike(contentType, bytes)) {
            throw BadRequestException("파일 내용이 $contentType 형식이 아닙니다.")
        }

        attachments.findByRequestIdAndActiveTrue(requestId).forEach { it.active = false }
        val storageKey = storage.store(bytes)
        // 파일은 DB 트랜잭션 밖에 있으므로, DB 저장이 롤백되면 방금 쓴 파일을 지워 고아 파일이 남지 않게 한다.
        afterRollback { storage.delete(storageKey) }
        val attachment = attachments.save(
            Attachment(
                requestId = requestId,
                contentType = contentType,
                sizeBytes = bytes.size.toLong(),
                sha256 = Hashing.sha256Hex(bytes),
                storageKey = storageKey,
            ),
        )
        request.touch()
        audit.record(requestId, requesterId, "ATTACHMENT_UPLOADED", detail = "$contentType, ${bytes.size} bytes")
        return attachment
    }

    /**
     * 제출. 검사는 이벤트로 넘겨 비동기로 돈다.
     * 리스너는 AFTER_COMMIT 에서 실행되므로, 커밋 전에 검사 스레드가 신청을 읽어 SUBMITTED 를 못 보는 문제가 없다.
     */
    @Transactional
    fun submit(requesterId: String, requestId: String): AccessRequest {
        val request = getOwned(requesterId, requestId)
        val from = request.status
        request.submit()
        audit.record(requestId, requesterId, "REQUEST_SUBMITTED", from, request.status, "run #${request.checkRunNo}")
        events.publishEvent(RequestSubmittedEvent(requestId))
        return request
    }

    /** 재제출 요청을 받은 신청의 기간이나 사유를 고친다. 고친 뒤 submit 하면 검사가 다시 돈다. */
    @Transactional
    fun revise(requesterId: String, requestId: String, body: ReviseAccessRequest): AccessRequest {
        val request = getOwned(requesterId, requestId)
        request.revise(body.requestedDays, body.reason?.trim())
        audit.record(requestId, requesterId, "REQUEST_REVISED", detail = "days=${request.requestedDays}")
        return request
    }

    @Transactional(readOnly = true)
    fun get(requesterId: String, requestId: String): AccessRequest = getOwned(requesterId, requestId)

    @Transactional(readOnly = true)
    fun listMine(requesterId: String): List<AccessRequest> = requests.findByRequesterIdOrderByCreatedAtDesc(requesterId)

    /** 보류된 신청이라면, 신청자가 바로 고칠 수 있도록 최근 검사에서 걸린 이유를 돌려준다. */
    @Transactional(readOnly = true)
    fun holdReasons(request: AccessRequest): List<String> {
        if (request.status != RequestStatus.PENDING_REVIEW && request.status != RequestStatus.RESUBMISSION_REQUIRED) return emptyList()
        return checkRecords.findByRequestIdAndRunNoOrderByCreatedAtAsc(request.id, request.checkRunNo)
            .filter { it.result != CheckResult.PASS }
            .sortedBy { if (it.result == CheckResult.FAIL) 0 else 1 } // 고쳐야 하는 것부터
            // 검사 오류의 내부 내용(예외 이름 등)은 신청자에게 보이지 않는다. 담당자 화면에는 원문이 남는다.
            .map { if (it.result == CheckResult.ERROR) ERROR_NOTICE else it.detail }
            .distinct()
    }

    /** 다른 사람의 신청은 존재 여부도 알려주지 않도록 403 대신 404 를 돌려준다. */
    private fun getOwned(requesterId: String, requestId: String): AccessRequest =
        requests.findByIdOrNull(requestId)?.takeIf { it.requesterId == requesterId }
            ?: throw NotFoundException("신청을 찾을 수 없습니다.")

    private fun looksLike(contentType: String, bytes: ByteArray): Boolean = when (contentType) {
        "application/pdf" -> bytes.size >= 5 && String(bytes, 0, 5, Charsets.US_ASCII) == "%PDF-"
        else -> imageSize(bytes)?.let { (w, h) ->
            // 압축 폭탄 방지: 파일은 작아도 가로세로를 아주 크게 적어 두면, 전체를 풀 때 메모리가 바닥난다.
            // 헤더만 읽어 크기를 확인하고 픽셀을 풀지 않는다.
            if (w.toLong() * h > MAX_IMAGE_PIXELS) throw BadRequestException("이미지 해상도가 너무 큽니다(${w}x$h). 4,000만 화소 이하로 올려 주세요.")
            true
        } ?: false
    }

    /** 이미지 헤더만 읽어 (가로, 세로)를 돌려준다. 이미지가 아니면 null */
    private fun imageSize(bytes: ByteArray): Pair<Int, Int>? = runCatching {
        ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
            try {
                reader.input = input
                reader.getWidth(0) to reader.getHeight(0)
            } finally {
                reader.dispose()
            }
        }
    }.getOrNull()

    companion object {
        private val ALLOWED_CONTENT_TYPES = setOf("application/pdf", "image/jpeg", "image/png")
        /** 아직 결론이 나지 않은 상태. 같은 권한을 이 상태로 둘 이상 갖지 못한다. */
        private val IN_PROGRESS = listOf(
            RequestStatus.DRAFT, RequestStatus.SUBMITTED, RequestStatus.CHECKING,
            RequestStatus.PENDING_REVIEW, RequestStatus.RESUBMISSION_REQUIRED,
        )
        private const val MAX_IMAGE_PIXELS = 40_000_000L
        const val ERROR_NOTICE = "자동 검사 일부를 완료하지 못해 보안 담당자가 직접 확인합니다."
    }
}

package com.portfolio.access.service

import com.portfolio.access.check.CheckContext
import com.portfolio.access.check.SegregationOfDutiesCheck
import com.portfolio.access.domain.AccessRequest
import com.portfolio.access.domain.CheckResult
import com.portfolio.access.domain.AccessRequestRepository
import com.portfolio.access.domain.AttachmentRepository
import com.portfolio.access.domain.AuditLogRepository
import com.portfolio.access.domain.CheckRecordRepository
import com.portfolio.access.domain.Decision
import com.portfolio.access.domain.RequestStatus
import com.portfolio.access.storage.DocumentStorage
import com.portfolio.access.support.BadRequestException
import com.portfolio.access.support.ConflictException
import com.portfolio.access.support.GoneException
import com.portfolio.access.support.NotFoundException
import com.portfolio.access.web.DecisionRequest
import com.portfolio.access.web.PageResponse
import com.portfolio.access.web.ReviewDetail
import com.portfolio.access.web.ReviewSummary
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

class FileContent(val bytes: ByteArray, val contentType: String)

/** 보안 담당자(SECURITY)가 쓰는 기능 */
@Service
class ReviewService(
    private val requests: AccessRequestRepository,
    private val attachments: AttachmentRepository,
    private val checkRecords: CheckRecordRepository,
    private val auditLogs: AuditLogRepository,
    private val storage: DocumentStorage,
    private val audit: AuditService,
    private val clock: Clock,
) {

    /** 오래 기다린 신청부터 보여준다(제출 시각 오름차순). */
    @Transactional(readOnly = true)
    fun list(status: RequestStatus, page: Int, size: Int): PageResponse<ReviewSummary> {
        val pageable = PageRequest.of(page.coerceAtLeast(0), size.coerceIn(1, 100), Sort.by("submittedAt").ascending())
        return PageResponse.of(requests.findByStatus(status, pageable).map { ReviewSummary.from(it) })
    }

    @Transactional
    fun detail(requestId: String, reviewer: String): ReviewDetail {
        val request = load(requestId)
        audit.record(requestId, reviewer, "REQUEST_VIEWED")
        return ReviewDetail.from(
            request = request,
            attachment = attachments.findFirstByRequestIdAndActiveTrue(requestId),
            checks = checkRecords.findByRequestIdAndRunNoOrderByCreatedAtAsc(requestId, request.checkRunNo),
            auditLogs = auditLogs.findByRequestIdOrderByCreatedAtAsc(requestId),
        )
    }

    /** 증빙 파일 열람도 감사 로그에 남긴다. */
    @Transactional
    fun attachment(requestId: String, reviewer: String): FileContent {
        load(requestId)
        val attachment = attachments.findFirstByRequestIdAndActiveTrue(requestId)
            ?: throw NotFoundException("첨부된 파일이 없습니다.")
        val key = attachment.storageKey ?: throw GoneException("보존기간이 지나 원본 파일이 삭제되었습니다.")
        audit.record(requestId, reviewer, "ATTACHMENT_VIEWED", detail = "attachment=${attachment.id}")
        return FileContent(storage.load(key), attachment.contentType)
    }

    /**
     * 결정. 담당자가 화면에서 본 version 을 함께 받아서, 그사이 다른 담당자가 처리했으면 409 로 막는다.
     * (커밋 시점 경합은 엔티티의 @Version 이 한 번 더 막는다.)
     */
    @Transactional
    fun decide(requestId: String, reviewer: String, body: DecisionRequest): AccessRequest {
        val request = load(requestId)
        if (request.version != body.expectedVersion) {
            throw ConflictException("다른 담당자가 먼저 처리했거나 화면 정보가 최신이 아닙니다. 새로고침 후 다시 시도하세요.")
        }
        if (body.decision != Decision.APPROVE && body.reason.isNullOrBlank()) {
            throw BadRequestException("반려나 재제출 요청에는 사유가 필요합니다.")
        }
        if (body.decision == Decision.APPROVE) {
            // 같은 신청자에 대한 승인은 한 번에 하나씩: 먼저 잠근 쪽이 커밋할 때까지 다른 승인은 기다렸다가 최신 상태로 다시 확인한다.
            requests.lockAllOfRequester(request.requesterId)
            recheckSegregationOfDuties(request)
        }
        val from = request.status
        request.decide(body.decision.target, reviewer, body.reason?.trim())
        audit.record(requestId, reviewer, "DECISION_${body.decision}", from, request.status, body.reason)
        return request
    }

    /**
     * 직무 분리는 승인 직전에 한 번 더 확인한다.
     * 송금 실행, 송금 승인 신청이 둘 다 검토 대기 중일 때는 제출 시점 검사가 둘 다 통과하므로, 하나를 승인한 뒤 다른 하나를 승인하면 충돌이 생긴다.
     */
    private fun recheckSegregationOfDuties(request: AccessRequest) {
        val now = Instant.now(clock)
        val activeGrants = requests.findByRequesterIdAndStatus(request.requesterId, RequestStatus.APPROVED)
            .filter { it.id != request.id && (it.expiresAt == null || it.expiresAt!!.isAfter(now)) }
        val outcome = SegregationOfDutiesCheck().run(CheckContext(request, null, activeGrants))
        if (outcome.result == CheckResult.FAIL) throw ConflictException("승인할 수 없습니다. ${outcome.detail}")
    }

    private fun load(requestId: String): AccessRequest =
        requests.findByIdOrNull(requestId) ?: throw NotFoundException("신청을 찾을 수 없습니다.")
}

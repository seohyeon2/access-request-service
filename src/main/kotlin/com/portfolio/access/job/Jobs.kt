package com.portfolio.access.job

import com.portfolio.access.config.AccessProperties
import com.portfolio.access.domain.AccessRequestRepository
import com.portfolio.access.domain.AttachmentRepository
import com.portfolio.access.domain.RequestStatus
import com.portfolio.access.service.AuditService
import com.portfolio.access.service.CheckRunner
import com.portfolio.access.storage.DocumentStorage
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

/** 권한 자동 회수: 사용 기간이 끝난 권한을 EXPIRED 로 바꾼다. 사람이 회수를 잊어도 권한이 남지 않게 한다. */
@Component
class AccessExpiryJob(
    private val requests: AccessRequestRepository,
    private val audit: AuditService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "\${access.expiry.cron}")
    @Transactional
    fun expireNow() {
        expireBefore(Instant.now())
    }

    @Transactional
    fun expireBefore(now: Instant): Int {
        val expired = requests.findByStatusAndExpiresAtBefore(RequestStatus.APPROVED, now)
        expired.forEach {
            it.expire()
            audit.record(it.id, AuditService.SYSTEM, "ACCESS_EXPIRED", RequestStatus.APPROVED, RequestStatus.EXPIRED, "expiresAt=${it.expiresAt}")
        }
        if (expired.isNotEmpty()) log.info("만료된 권한 {}건 회수", expired.size)
        return expired.size
    }
}

/** 개인정보 최소 보관: 결정이 끝난 신청의 증빙 원본을 보존기간 뒤 지운다. 해시와 감사 로그는 남긴다. */
@Component
class AttachmentRetentionJob(
    private val requests: AccessRequestRepository,
    private val attachments: AttachmentRepository,
    private val storage: DocumentStorage,
    private val audit: AuditService,
    private val props: AccessProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "\${access.retention.cron}")
    @Transactional
    fun purgeExpired() {
        purgeDecidedBefore(Instant.now().minus(Duration.ofDays(props.retention.days)))
    }

    @Transactional
    fun purgeDecidedBefore(cutoff: Instant): Int {
        var purged = 0
        val closed = listOf(RequestStatus.APPROVED, RequestStatus.REJECTED, RequestStatus.EXPIRED)
        requests.findByStatusInAndDecidedAtBefore(closed, cutoff).forEach { request ->
            attachments.findByRequestIdAndPurgedAtIsNull(request.id).forEach { file ->
                file.storageKey?.let(storage::delete)
                file.purge()
                audit.record(request.id, AuditService.SYSTEM, "ATTACHMENT_PURGED", detail = "attachment=${file.id}")
                purged++
            }
        }
        if (purged > 0) log.info("증빙 원본 {}건 삭제", purged)
        return purged
    }
}

/** 서버가 검사 도중 내려가면 신청이 SUBMITTED/CHECKING 에 남는다. 일정 시간 넘게 멈춘 신청을 다시 돌린다. */
@Component
class StuckRequestRecoveryJob(
    private val requests: AccessRequestRepository,
    private val runner: CheckRunner,
    private val props: AccessProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${access.recovery.fixed-delay-ms}")
    fun recover() {
        val threshold = Instant.now().minus(props.recovery.stuckAfter)
        requests.findByStatusInAndUpdatedAtBefore(listOf(RequestStatus.SUBMITTED, RequestStatus.CHECKING), threshold).forEach {
            log.warn("멈춘 신청 재실행: {} ({})", it.id, it.status)
            runner.run(it.id, recover = true)
        }
    }
}

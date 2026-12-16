package com.portfolio.access.job

import com.portfolio.access.config.AccessProperties
import com.portfolio.access.domain.AccessRequestRepository
import com.portfolio.access.domain.AttachmentRepository
import com.portfolio.access.domain.RequestStatus
import com.portfolio.access.service.AuditService
import com.portfolio.access.service.CheckRunner
import com.portfolio.access.storage.DocumentStorage
import com.portfolio.access.support.afterCommit
import org.slf4j.LoggerFactory
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * 배치 공통: 정해진 건수씩 나눠 각각 별도 트랜잭션으로 처리한다.
 * 한 묶음이 실패해도 앞서 커밋된 묶음은 유지되고, 남은 건은 다음 실행에서 이어서 처리된다.
 * 처리된 건은 조회 조건에서 빠지므로(상태나 purgedAt 이 바뀜) 같은 건을 다시 읽지 않는다.
 */
internal fun runInChunks(tx: TransactionTemplate, chunk: () -> Int, batchSize: Int): Int {
    var total = 0
    while (true) {
        val processed = tx.execute { chunk() } ?: 0
        total += processed
        if (processed < batchSize) return total
    }
}

/** 권한 자동 회수: 사용 기간이 끝난 권한을 EXPIRED 로 바꾼다. 사람이 회수를 잊어도 권한이 남지 않게 한다. */
@Component
class AccessExpiryJob(
    private val requests: AccessRequestRepository,
    private val audit: AuditService,
    private val props: AccessProperties,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val tx = TransactionTemplate(transactionManager)

    @Scheduled(cron = "\${access.expiry.cron}")
    @SchedulerLock(name = "accessExpiry", lockAtMostFor = "PT9M")
    fun expireNow() {
        expireBefore(Instant.now(clock))
    }

    fun expireBefore(now: Instant): Int {
        val total = runInChunks(tx, {
            val batch = requests.findByStatusAndExpiresAtBefore(RequestStatus.APPROVED, now, PageRequest.of(0, props.batchSize))
            batch.forEach {
                it.expire()
                audit.record(it.id, AuditService.SYSTEM, "ACCESS_EXPIRED", RequestStatus.APPROVED, RequestStatus.EXPIRED, "expiresAt=${it.expiresAt}")
            }
            batch.size
        }, props.batchSize)
        if (total > 0) log.info("만료된 권한 {}건 회수", total)
        return total
    }
}

/**
 * 개인정보 최소 보관: 권한이 끝난 신청(반려, 만료)의 증빙 원본을 보존기간 뒤 지운다. 해시와 감사 로그는 남긴다.
 * 승인되어 아직 사용 중인 권한의 증빙은 지우지 않는다. 사용 중인 권한의 근거를 감사 때 확인할 수 있어야 하기 때문이다.
 * 기준 시각은 권한이 끝난 시각(반려 결정, 만료 처리 = updatedAt)이다.
 */
@Component
class AttachmentRetentionJob(
    private val attachments: AttachmentRepository,
    private val storage: DocumentStorage,
    private val audit: AuditService,
    private val props: AccessProperties,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val tx = TransactionTemplate(transactionManager)

    @Scheduled(cron = "\${access.retention.cron}")
    @SchedulerLock(name = "attachmentRetention", lockAtMostFor = "PT30M")
    fun purgeExpired() {
        purgeClosedBefore(Instant.now(clock).minus(Duration.ofDays(props.retention.days)))
    }

    fun purgeClosedBefore(cutoff: Instant): Int {
        val closed = listOf(RequestStatus.REJECTED, RequestStatus.EXPIRED)
        val total = runInChunks(tx, {
            val batch = attachments.findPurgeTargets(closed, cutoff, PageRequest.of(0, props.batchSize))
            batch.forEach { file ->
                // 파일은 커밋된 뒤에 지운다. 먼저 지우고 DB 가 롤백되면 "있다고 기록된 파일"이 사라져 열람이 500 이 된다.
                file.storageKey?.let { key -> afterCommit { storage.delete(key) } }
                file.purge()
                audit.record(file.requestId, AuditService.SYSTEM, "ATTACHMENT_PURGED", detail = "attachment=${file.id}")
            }
            batch.size
        }, props.batchSize)
        if (total > 0) log.info("증빙 원본 {}건 삭제", total)
        return total
    }
}

/** 서버가 검사 도중 내려가면 신청이 SUBMITTED/CHECKING 에 남는다. 일정 시간 넘게 멈춘 신청을 다시 돌린다. */
@Component
class StuckRequestRecoveryJob(
    private val requests: AccessRequestRepository,
    private val runner: CheckRunner,
    private val props: AccessProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(
        fixedDelayString = "\${access.recovery.fixed-delay-ms}",
        // 서버가 막 뜬 순간에는 돌지 않는다(시작 직후 검사 이벤트가 정상 처리될 시간을 준다).
        initialDelayString = "\${access.recovery.initial-delay-ms:60000}",
    )
    @SchedulerLock(name = "stuckRequestRecovery", lockAtMostFor = "PT5M")
    fun recover() {
        val threshold = Instant.now(clock).minus(props.recovery.stuckAfter)
        requests.findByStatusInAndUpdatedAtBefore(
            listOf(RequestStatus.SUBMITTED, RequestStatus.CHECKING), threshold, PageRequest.of(0, props.batchSize),
        ).forEach {
            log.warn("멈춘 신청 재실행: {} ({})", it.id, it.status)
            runner.run(it.id, recover = true)
        }
    }
}

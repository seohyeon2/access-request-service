package com.portfolio.access.service

import com.portfolio.access.check.CheckContext
import com.portfolio.access.check.CheckOutcome
import com.portfolio.access.check.PolicyCheck
import com.portfolio.access.check.PolicyRegistry
import com.portfolio.access.domain.AccessRequest
import com.portfolio.access.domain.AccessRequestRepository
import com.portfolio.access.domain.AttachmentRepository
import com.portfolio.access.domain.CheckRecord
import com.portfolio.access.domain.CheckRecordRepository
import com.portfolio.access.domain.CheckResult
import com.portfolio.access.domain.CheckType
import com.portfolio.access.domain.RequestStatus
import com.portfolio.access.domain.RiskLevel
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant

/**
 * 자동 정책 검사 실행기. 세 단계로 나눈다.
 *  1) 선점(짧은 트랜잭션): SUBMITTED → CHECKING. @Version 덕분에 두 실행기가 동시에 잡으면 하나만 성공한다.
 *  2) 검사: 정책 순서대로 검사한다.
 *  3) 완료(짧은 트랜잭션): 결과 저장 + CHECKING → APPROVED / PENDING_REVIEW.
 * 검사 하나가 예외를 던져도 ERROR 로 기록하고 사람 검토로 넘겨서, 신청이 CHECKING 에 멈추지 않게 한다.
 */
@Component
class CheckRunner(
    private val requests: AccessRequestRepository,
    private val attachments: AttachmentRepository,
    private val checkRecords: CheckRecordRepository,
    private val audit: AuditService,
    checks: List<PolicyCheck>,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val tx = TransactionTemplate(transactionManager)
    private val checksByType: Map<CheckType, PolicyCheck> = checks.associateBy { it.type }

    /** @param recover true 면 서버 재시작 등으로 CHECKING 에 멈춘 신청도 다시 실행한다(복구 배치 전용). */
    fun run(requestId: String, recover: Boolean = false) {
        val claimed: AccessRequest? = try {
            tx.execute { claim(requestId, recover) }
        } catch (e: ObjectOptimisticLockingFailureException) {
            log.info("request {} 는 다른 실행기가 이미 처리 중", requestId)
            null
        }
        val request = claimed ?: return

        val outcomes = runChecks(request)

        try {
            tx.executeWithoutResult { complete(requestId, request.checkRunNo, outcomes) }
        } catch (e: ObjectOptimisticLockingFailureException) {
            log.warn("request {} 결과 저장 중 동시 변경 감지, 복구 배치가 다시 실행한다", requestId)
        }
    }

    private fun claim(requestId: String, recover: Boolean): AccessRequest? {
        val request = requests.findByIdOrNull(requestId) ?: return null
        when {
            request.status == RequestStatus.SUBMITTED -> {
                request.transitionTo(RequestStatus.CHECKING)
                audit.record(requestId, AuditService.SYSTEM, "CHECK_STARTED", RequestStatus.SUBMITTED, RequestStatus.CHECKING, "run #${request.checkRunNo}")
            }
            recover && request.status == RequestStatus.CHECKING -> {
                request.touch() // version 이 올라가므로 동시에 복구하려는 다른 인스턴스는 실패한다
                audit.record(requestId, AuditService.SYSTEM, "CHECK_RESTARTED", RequestStatus.CHECKING, RequestStatus.CHECKING, "run #${request.checkRunNo}")
            }
            else -> return null
        }
        return requests.saveAndFlush(request)
    }

    private fun runChecks(request: AccessRequest): Map<CheckType, CheckOutcome> {
        val outcomes = linkedMapOf<CheckType, CheckOutcome>()
        val context = try {
            val now = Instant.now()
            val activeGrants = requests.findByRequesterIdAndStatus(request.requesterId, RequestStatus.APPROVED)
                .filter { it.id != request.id && (it.expiresAt == null || it.expiresAt!!.isAfter(now)) }
            CheckContext(request, attachments.findFirstByRequestIdAndActiveTrue(request.id), activeGrants)
        } catch (e: Exception) {
            log.error("request {} 검사 준비 실패", request.id, e)
            PolicyRegistry.checks.forEach { outcomes[it] = CheckOutcome.error("검사 준비 실패: ${e.javaClass.simpleName}") }
            return outcomes
        }

        for (type in PolicyRegistry.checks) {
            val outcome = try {
                checksByType[type]?.run(context) ?: CheckOutcome.error("등록되지 않은 검사: $type")
            } catch (e: Exception) {
                log.error("request {} {} 검사 실패", request.id, type, e)
                CheckOutcome.error("검사 중 오류: ${e.javaClass.simpleName}")
            }
            outcomes[type] = outcome
            context.results[type] = outcome
        }
        return outcomes
    }

    private fun complete(requestId: String, runNo: Int, outcomes: Map<CheckType, CheckOutcome>) {
        val request = requests.findByIdOrNull(requestId) ?: return
        if (request.status != RequestStatus.CHECKING || request.checkRunNo != runNo) {
            log.info("request {} 상태가 바뀌어 결과를 버림 (status={}, run={})", requestId, request.status, request.checkRunNo)
            return
        }
        outcomes.forEach { (type, o) ->
            checkRecords.save(
                CheckRecord(requestId = requestId, runNo = runNo, checkType = type, result = o.result, score = o.score, detail = o.detail.take(1000)),
            )
        }
        outcomes[CheckType.RISK_ASSESSMENT]?.score?.let {
            request.riskScore = it.toInt()
            request.riskLevel = RiskLevel.of(it.toInt())
        }

        val summary = outcomes.entries.joinToString { "${it.key}=${it.value.result}" }
        if (outcomes.values.all { it.result == CheckResult.PASS }) {
            request.decide(RequestStatus.APPROVED, AuditService.SYSTEM, "자동 승인: 저위험이며 모든 정책 검사 통과")
            audit.record(requestId, AuditService.SYSTEM, "AUTO_APPROVED", RequestStatus.CHECKING, RequestStatus.APPROVED, summary)
        } else if (outcomes.values.any { it.result == CheckResult.FAIL }) {
            // 신청자가 고칠 수 있는 문제(기간 초과, 증빙 누락 등)는 담당자를 거치지 않고 바로 돌려보낸다.
            request.transitionTo(RequestStatus.RESUBMISSION_REQUIRED)
            audit.record(requestId, AuditService.SYSTEM, "AUTO_RETURNED", RequestStatus.CHECKING, RequestStatus.RESUBMISSION_REQUIRED, summary)
        } else {
            request.transitionTo(RequestStatus.PENDING_REVIEW)
            audit.record(requestId, AuditService.SYSTEM, "CHECK_COMPLETED", RequestStatus.CHECKING, RequestStatus.PENDING_REVIEW, summary)
        }
        requests.save(request)
    }
}

@Component
class RequestSubmittedListener(private val runner: CheckRunner) {
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onSubmitted(event: RequestSubmittedEvent) {
        runner.run(event.requestId)
    }
}

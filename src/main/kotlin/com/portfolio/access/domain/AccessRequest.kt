package com.portfolio.access.domain

import com.portfolio.access.support.ConflictException
import com.portfolio.access.support.InvalidStateTransitionException
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * 권한 신청 건. 상태 변경은 반드시 transitionTo/decide/expire 를 거쳐 허용된 전이만 일어나게 한다.
 * @Version 으로 낙관적 락을 걸어, 두 담당자가 동시에 결정하거나 자동 검사와 결정이 겹칠 때 하나만 반영되게 한다.
 */
@Entity
@Table(name = "access_request")
class AccessRequest(
    @Id
    val id: String = UUID.randomUUID().toString(),

    /** 신청자 사번 (인증 주체) */
    @Column(nullable = false)
    val requesterId: String,

    @Column(nullable = false)
    val idempotencyKey: String,

    /** 같은 멱등키로 다른 내용이 들어오는 것을 막기 위한 요청 본문 해시 */
    @Column(nullable = false)
    val requestHash: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val targetSystem: TargetSystem,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val permissionLevel: PermissionLevel,

    reason: String,
    requestedDays: Int,
) {
    @Column(nullable = false)
    var reason: String = reason
        protected set

    @Column(nullable = false)
    var requestedDays: Int = requestedDays
        protected set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: RequestStatus = RequestStatus.DRAFT
        protected set

    @Enumerated(EnumType.STRING)
    var riskLevel: RiskLevel? = null
        protected set

    var riskScore: Int? = null
        protected set

    /** 제출(재제출 포함) 횟수. 검사 결과는 회차별로 저장된다. */
    @Column(nullable = false)
    var checkRunNo: Int = 0
        protected set

    var decidedBy: String? = null
        protected set

    var decisionReason: String? = null
        protected set

    var decidedAt: Instant? = null
        protected set

    /** 승인된 권한이 끝나는 시각. 만료 배치가 이 시각이 지난 권한을 회수한다. */
    var expiresAt: Instant? = null
        protected set

    var submittedAt: Instant? = null
        protected set

    @Column(nullable = false)
    val createdAt: Instant = Instant.now()

    @Column(nullable = false)
    var updatedAt: Instant = Instant.now()
        protected set

    /** null 이면 Spring Data 가 새 엔티티로 보고 persist 한다(id 를 직접 만들어도 불필요한 SELECT/merge 가 없음). */
    @Version
    var version: Long? = null
        protected set

    fun transitionTo(target: RequestStatus) {
        if (!status.canTransitionTo(target)) throw InvalidStateTransitionException(status, target)
        status = target
        touch()
    }

    fun submit() {
        transitionTo(RequestStatus.SUBMITTED)
        checkRunNo += 1
        submittedAt = Instant.now()
        decidedBy = null
        decisionReason = null
    }

    fun decide(target: RequestStatus, actor: String, reason: String?) {
        transitionTo(target)
        decidedBy = actor
        decisionReason = reason
        if (target == RequestStatus.APPROVED || target == RequestStatus.REJECTED) {
            val now = Instant.now()
            decidedAt = now
            if (target == RequestStatus.APPROVED) expiresAt = now.plus(Duration.ofDays(requestedDays.toLong()))
        }
    }

    /** 제출 전이나 재제출 요청을 받은 뒤에만 신청 내용을 고칠 수 있다. */
    fun revise(newDays: Int?, newReason: String?) {
        if (status != RequestStatus.DRAFT && status != RequestStatus.RESUBMISSION_REQUIRED) {
            throw ConflictException("현재 상태($status)에서는 신청 내용을 고칠 수 없습니다.")
        }
        newDays?.let { requestedDays = it }
        newReason?.let { reason = it }
        touch()
    }

    fun recordRisk(score: Int) {
        riskScore = score
        riskLevel = RiskLevel.of(score)
    }

    fun expire() {
        transitionTo(RequestStatus.EXPIRED)
    }

    fun touch() {
        updatedAt = Instant.now()
    }
}

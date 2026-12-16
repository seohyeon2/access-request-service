package com.portfolio.access.domain

/** 권한을 신청할 수 있는 사내 시스템. sensitivity 가 높을수록 고객 정보나 자금 이동에 가깝다. */
enum class TargetSystem(val label: String, val sensitivity: Int) {
    LOG_VIEWER("운영 로그 조회", 1),
    DEPLOY_PIPELINE("배포 파이프라인", 2),
    CUSTOMER_DB("고객 정보 DB", 3),
    TRANSFER_EXECUTE("송금 실행 콘솔", 3),
    TRANSFER_APPROVE("송금 승인 콘솔", 3),
}

/** 권한 수준별 최대 사용 기간(권한 최소화 원칙). */
enum class PermissionLevel(val label: String, val maxDays: Int, val weight: Int) {
    READ("조회", 180, 0),
    WRITE("변경", 90, 1),
    ADMIN("관리자", 30, 2),
}

enum class RequestStatus {
    DRAFT,
    SUBMITTED,
    CHECKING,
    PENDING_REVIEW,
    RESUBMISSION_REQUIRED,
    APPROVED,
    REJECTED,
    EXPIRED,
    ;

    fun canTransitionTo(target: RequestStatus): Boolean = target in (TRANSITIONS[this] ?: emptySet())

    /** 결정이 끝나 더 이상 심사하지 않는 상태 */
    val isClosed: Boolean get() = this == APPROVED || this == REJECTED || this == EXPIRED

    companion object {
        private val TRANSITIONS: Map<RequestStatus, Set<RequestStatus>> = mapOf(
            DRAFT to setOf(SUBMITTED),
            SUBMITTED to setOf(CHECKING),
            CHECKING to setOf(PENDING_REVIEW, APPROVED, RESUBMISSION_REQUIRED),
            PENDING_REVIEW to setOf(APPROVED, REJECTED, RESUBMISSION_REQUIRED),
            RESUBMISSION_REQUIRED to setOf(SUBMITTED),
            APPROVED to setOf(EXPIRED),
            REJECTED to emptySet(),
            EXPIRED to emptySet(),
        )
    }
}

enum class CheckType {
    DURATION_LIMIT,
    SEGREGATION_OF_DUTIES,
    DUPLICATE_GRANT,
    EVIDENCE,
    RISK_ASSESSMENT,
}

enum class CheckResult { PASS, WARN, FAIL, ERROR }

enum class RiskLevel {
    LOW, MEDIUM, HIGH;

    companion object {
        fun of(score: Int): RiskLevel = when {
            score >= 50 -> HIGH
            score >= 25 -> MEDIUM
            else -> LOW
        }
    }
}

enum class Decision(val target: RequestStatus) {
    APPROVE(RequestStatus.APPROVED),
    REJECT(RequestStatus.REJECTED),
    REQUEST_RESUBMISSION(RequestStatus.RESUBMISSION_REQUIRED),
}

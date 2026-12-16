package com.portfolio.access.check

import com.portfolio.access.domain.AccessRequest
import com.portfolio.access.domain.Attachment
import com.portfolio.access.domain.CheckResult
import com.portfolio.access.domain.CheckType

/**
 * 정책 검사 하나 = 구현체 하나. 새 정책(예: 퇴사 예정자 차단)은 이 인터페이스를 구현해 빈으로 등록하고
 * PolicyRegistry 의 검사 목록에 추가하면 된다. 흐름, 저장, API 코드는 바뀌지 않는다.
 */
interface PolicyCheck {
    val type: CheckType
    fun run(ctx: CheckContext): CheckOutcome
}

class CheckContext(
    val request: AccessRequest,
    /** 이 신청에 첨부된 증빙 파일(없으면 null) */
    val attachment: Attachment?,
    /** 신청자가 지금 가지고 있는(승인되어 아직 만료되지 않은) 다른 권한들 */
    val activeGrants: List<AccessRequest>,
) {
    /** 앞선 검사 결과. 위험평가처럼 다른 검사 결과를 입력으로 쓰는 검사가 참조한다. */
    val results: MutableMap<CheckType, CheckOutcome> = linkedMapOf()
}

/** detail 은 신청자와 담당자 모두에게 보여 주는 문장이다. 신청자가 바로 고칠 수 있게 구체적으로 쓴다. */
data class CheckOutcome(val result: CheckResult, val score: Double?, val detail: String) {
    companion object {
        fun pass(detail: String, score: Double? = null) = CheckOutcome(CheckResult.PASS, score, detail)
        fun warn(detail: String, score: Double? = null) = CheckOutcome(CheckResult.WARN, score, detail)
        fun fail(detail: String, score: Double? = null) = CheckOutcome(CheckResult.FAIL, score, detail)
        fun error(detail: String) = CheckOutcome(CheckResult.ERROR, null, detail)
    }
}

/**
 * 검사 순서. 위험평가는 앞선 검사 결과를 사용하므로 마지막에 둔다.
 * 모든 검사가 PASS(= 저위험)일 때만 자동 승인하고, 그 외에는 보안 담당자가 검토한다.
 */
object PolicyRegistry {
    val checks: List<CheckType> = listOf(
        CheckType.DURATION_LIMIT,
        CheckType.SEGREGATION_OF_DUTIES,
        CheckType.DUPLICATE_GRANT,
        CheckType.EVIDENCE,
        CheckType.RISK_ASSESSMENT,
    )
}

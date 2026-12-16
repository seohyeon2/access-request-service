package com.portfolio.access.check

import com.portfolio.access.domain.CheckResult
import com.portfolio.access.domain.CheckType
import com.portfolio.access.domain.PermissionLevel
import com.portfolio.access.domain.RiskLevel
import com.portfolio.access.domain.TargetSystem
import org.springframework.stereotype.Component

/** 1) 권한 최소화: 권한 수준별 최대 기간을 넘지 않는지 */
@Component
class DurationLimitCheck : PolicyCheck {
    override val type = CheckType.DURATION_LIMIT

    override fun run(ctx: CheckContext): CheckOutcome {
        val level = ctx.request.permissionLevel
        val days = ctx.request.requestedDays
        return if (days > level.maxDays) {
            CheckOutcome.fail("${level.label} 권한은 최대 ${level.maxDays}일까지 신청할 수 있습니다. (신청 ${days}일)", days.toDouble())
        } else {
            CheckOutcome.pass("신청 기간 ${days}일, ${level.label} 권한 기준(${level.maxDays}일) 이내", days.toDouble())
        }
    }
}

/**
 * 2) 직무 분리: 같은 사람이 서로 견제해야 하는 두 권한을 함께 갖지 않게 한다.
 * 예: 송금을 실행하는 사람이 송금 승인 권한까지 가지면 혼자서 실행과 승인을 모두 할 수 있다.
 */
@Component
class SegregationOfDutiesCheck : PolicyCheck {
    override val type = CheckType.SEGREGATION_OF_DUTIES

    override fun run(ctx: CheckContext): CheckOutcome {
        val requested = ctx.request.targetSystem
        if (ctx.request.permissionLevel == PermissionLevel.READ) return CheckOutcome.pass("조회 권한은 직무 분리 대상이 아님")
        val conflicts = CONFLICTS[requested] ?: return CheckOutcome.pass("직무 분리 대상 시스템이 아님")
        val held = ctx.activeGrants.firstOrNull { it.targetSystem in conflicts && it.permissionLevel != PermissionLevel.READ }
            ?: return CheckOutcome.pass("충돌하는 권한 없음")
        return CheckOutcome.fail(
            "'${held.targetSystem.label}' ${held.permissionLevel.label} 권한을 이미 보유하고 있어 '${requested.label}' 권한을 함께 가질 수 없습니다. 기존 권한을 반납한 뒤 신청해 주세요.",
        )
    }

    companion object {
        val CONFLICTS: Map<TargetSystem, Set<TargetSystem>> = mapOf(
            TargetSystem.TRANSFER_EXECUTE to setOf(TargetSystem.TRANSFER_APPROVE),
            TargetSystem.TRANSFER_APPROVE to setOf(TargetSystem.TRANSFER_EXECUTE),
        )
    }
}

/** 3) 중복 신청: 같은 시스템에 같거나 더 높은 권한을 이미 가지고 있는지 */
@Component
class DuplicateGrantCheck : PolicyCheck {
    override val type = CheckType.DUPLICATE_GRANT

    override fun run(ctx: CheckContext): CheckOutcome {
        val req = ctx.request
        val held = ctx.activeGrants.firstOrNull {
            it.targetSystem == req.targetSystem && it.permissionLevel.ordinal >= req.permissionLevel.ordinal
        } ?: return CheckOutcome.pass("같은 권한 보유 이력 없음")
        return CheckOutcome.warn(
            "'${held.targetSystem.label}' ${held.permissionLevel.label} 권한을 이미 가지고 있습니다(만료 ${held.expiresAt?.toString()?.take(10)}). 기간 연장이 목적이라면 사유에 적어 주세요.",
        )
    }
}

/** 4) 증빙: 관리자 권한이거나 민감한 시스템이면 증빙 파일(보안 서약서, 업무 지시 근거 등)이 필요하다 */
@Component
class EvidenceCheck : PolicyCheck {
    override val type = CheckType.EVIDENCE

    override fun run(ctx: CheckContext): CheckOutcome {
        val req = ctx.request
        val required = req.permissionLevel == PermissionLevel.ADMIN || req.targetSystem.sensitivity >= 3
        return when {
            !required -> CheckOutcome.pass("증빙 파일이 필요하지 않은 신청")
            ctx.attachment == null -> CheckOutcome.fail("'${req.targetSystem.label}' ${req.permissionLevel.label} 권한은 증빙 파일이 필요합니다. 업무 근거 문서를 첨부해 다시 제출해 주세요.")
            else -> CheckOutcome.pass("증빙 파일 첨부됨")
        }
    }
}

/** 5) 위험평가: 시스템 민감도, 권한 수준, 기간, 앞선 검사 결과로 점수를 매긴다. 저위험만 자동 승인된다. */
@Component
class RiskAssessmentCheck : PolicyCheck {
    override val type = CheckType.RISK_ASSESSMENT

    override fun run(ctx: CheckContext): CheckOutcome {
        val req = ctx.request
        val reasons = mutableListOf<String>()
        var score = 0

        fun add(points: Int, reason: String) {
            if (points <= 0) return
            score += points
            reasons += "$reason(+$points)"
        }

        add(req.targetSystem.sensitivity * 10, "시스템 민감도")
        add(req.permissionLevel.weight * 15, "권한 수준 ${req.permissionLevel.label}")
        if (req.requestedDays > 30) add(10, "30일 초과 사용")
        if (ctx.results[CheckType.DUPLICATE_GRANT]?.result == CheckResult.WARN) add(5, "중복 보유")

        val level = RiskLevel.of(score)
        val detail = "위험도 $level (점수 $score): ${reasons.joinToString()}"
        return when (level) {
            RiskLevel.LOW -> CheckOutcome.pass(detail, score.toDouble())
            RiskLevel.MEDIUM -> CheckOutcome.warn("$detail → 보안 담당자 검토", score.toDouble())
            RiskLevel.HIGH -> CheckOutcome.warn("$detail → 보안 담당자 검토(고위험)", score.toDouble())
        }
    }
}

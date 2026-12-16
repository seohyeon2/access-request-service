package com.portfolio.access.web

import com.portfolio.access.domain.AccessRequest
import com.portfolio.access.domain.Attachment
import com.portfolio.access.domain.AuditLog
import com.portfolio.access.domain.CheckRecord
import com.portfolio.access.domain.CheckResult
import com.portfolio.access.domain.CheckType
import com.portfolio.access.domain.Decision
import com.portfolio.access.domain.PermissionLevel
import com.portfolio.access.domain.RequestStatus
import com.portfolio.access.domain.RiskLevel
import com.portfolio.access.domain.TargetSystem
import com.fasterxml.jackson.annotation.JsonInclude
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.data.domain.Page
import java.time.Instant

// ---------- 요청 ----------

data class CreateAccessRequest(
    val targetSystem: TargetSystem,
    val permissionLevel: PermissionLevel,
    @field:NotBlank @field:Size(max = 500)
    val reason: String,
    /** 정책 최대치(권한 수준별 30~180일)를 넘는 값도 받아 두고, 검사에서 이유와 함께 보류한다. */
    @field:Min(1) @field:Max(365)
    val requestedDays: Int,
)

data class ReviseAccessRequest(
    @field:Min(1) @field:Max(365)
    val requestedDays: Int? = null,
    @field:Size(min = 1, max = 500)
    val reason: String? = null,
)

data class DecisionRequest(
    val decision: Decision,
    @field:Size(max = 500)
    val reason: String? = null,
    /** 담당자가 화면에서 본 버전. 그사이 바뀌었으면 409 */
    val expectedVersion: Long,
)

// ---------- 신청자용 응답 ----------

data class RequestStatusResponse(
    val requestId: String,
    val targetSystem: TargetSystem,
    val permissionLevel: PermissionLevel,
    val requestedDays: Int,
    val status: RequestStatus,
    /**
     * 보류되거나 재제출을 요청받았을 때, 신청자가 바로 고칠 수 있도록 걸린 이유를 담는다.
     * 단건 조회에서만 채운다(목록에서 건마다 검사 결과를 읽지 않도록). 채우지 않은 응답에서는 필드를 빼서 "이유 없음"과 구분한다.
     */
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    val holdReasons: List<String>?,
    /** 재제출 요청 시 담당자가 남긴 사유 */
    val reviewerComment: String?,
    val expiresAt: Instant?,
    val createdAt: Instant,
    val submittedAt: Instant?,
) {
    companion object {
        fun from(r: AccessRequest, holdReasons: List<String>? = null) = RequestStatusResponse(
            requestId = r.id,
            targetSystem = r.targetSystem,
            permissionLevel = r.permissionLevel,
            requestedDays = r.requestedDays,
            status = r.status,
            holdReasons = holdReasons,
            reviewerComment = r.decisionReason.takeIf { r.status == RequestStatus.RESUBMISSION_REQUIRED || r.status == RequestStatus.REJECTED },
            expiresAt = r.expiresAt,
            createdAt = r.createdAt,
            submittedAt = r.submittedAt,
        )
    }
}

data class AttachmentResponse(val attachmentId: String, val contentType: String, val sizeBytes: Long, val uploadedAt: Instant) {
    companion object {
        fun from(a: Attachment) = AttachmentResponse(a.id, a.contentType, a.sizeBytes, a.uploadedAt)
    }
}

// ---------- 보안 담당자용 응답 ----------

data class ReviewSummary(
    val requestId: String,
    val requesterId: String,
    val targetSystem: TargetSystem,
    val permissionLevel: PermissionLevel,
    val requestedDays: Int,
    val status: RequestStatus,
    val riskLevel: RiskLevel?,
    val submittedAt: Instant?,
) {
    companion object {
        fun from(r: AccessRequest) = ReviewSummary(
            r.id, r.requesterId, r.targetSystem, r.permissionLevel, r.requestedDays, r.status, r.riskLevel, r.submittedAt,
        )
    }
}

data class CheckView(val checkType: CheckType, val result: CheckResult, val score: Double?, val detail: String)

data class AuditView(val at: Instant, val actor: String, val action: String, val fromStatus: RequestStatus?, val toStatus: RequestStatus?, val detail: String?)

data class AttachmentMeta(val attachmentId: String, val contentType: String, val sizeBytes: Long, val uploadedAt: Instant, val purged: Boolean)

data class ReviewDetail(
    val requestId: String,
    val version: Long?,
    val requesterId: String,
    val targetSystem: TargetSystem,
    val permissionLevel: PermissionLevel,
    val requestedDays: Int,
    val reason: String,
    val status: RequestStatus,
    val riskLevel: RiskLevel?,
    val riskScore: Int?,
    val checkRunNo: Int,
    val attachment: AttachmentMeta?,
    val checks: List<CheckView>,
    val decidedBy: String?,
    val decisionReason: String?,
    val decidedAt: Instant?,
    val expiresAt: Instant?,
    val auditLogs: List<AuditView>,
) {
    companion object {
        fun from(request: AccessRequest, attachment: Attachment?, checks: List<CheckRecord>, auditLogs: List<AuditLog>) = ReviewDetail(
            requestId = request.id,
            version = request.version,
            requesterId = request.requesterId,
            targetSystem = request.targetSystem,
            permissionLevel = request.permissionLevel,
            requestedDays = request.requestedDays,
            reason = request.reason,
            status = request.status,
            riskLevel = request.riskLevel,
            riskScore = request.riskScore,
            checkRunNo = request.checkRunNo,
            attachment = attachment?.let { AttachmentMeta(it.id, it.contentType, it.sizeBytes, it.uploadedAt, it.purgedAt != null) },
            checks = checks.map { CheckView(it.checkType, it.result, it.score, it.detail) },
            decidedBy = request.decidedBy,
            decisionReason = request.decisionReason,
            decidedAt = request.decidedAt,
            expiresAt = request.expiresAt,
            auditLogs = auditLogs.map { AuditView(it.createdAt, it.actor, it.action, it.fromStatus, it.toStatus, it.detail) },
        )
    }
}

data class PageResponse<T>(val content: List<T>, val page: Int, val size: Int, val totalElements: Long, val totalPages: Int) {
    companion object {
        fun <T> of(page: Page<T>) = PageResponse(page.content, page.number, page.size, page.totalElements, page.totalPages)
    }
}

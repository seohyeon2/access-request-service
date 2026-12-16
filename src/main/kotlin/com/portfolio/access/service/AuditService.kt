package com.portfolio.access.service

import com.portfolio.access.domain.AuditLog
import com.portfolio.access.domain.AuditLogRepository
import com.portfolio.access.domain.RequestStatus
import org.springframework.stereotype.Service

@Service
class AuditService(private val auditLogs: AuditLogRepository) {

    /** 호출한 쪽 트랜잭션에 함께 묶인다: 상태 변경이 롤백되면 감사 로그도 남지 않는다. */
    fun record(
        requestId: String,
        actor: String,
        action: String,
        from: RequestStatus? = null,
        to: RequestStatus? = null,
        detail: String? = null,
    ) {
        auditLogs.save(AuditLog(requestId = requestId, actor = actor, action = action, fromStatus = from, toStatus = to, detail = detail?.take(1000)))
    }

    companion object {
        const val SYSTEM = "SYSTEM"
    }
}

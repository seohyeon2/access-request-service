package com.portfolio.access.domain

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

interface AccessRequestRepository : JpaRepository<AccessRequest, String> {
    fun findByRequesterIdAndIdempotencyKey(requesterId: String, idempotencyKey: String): AccessRequest?

    fun findByRequesterIdOrderByCreatedAtDesc(requesterId: String): List<AccessRequest>

    fun findByRequesterIdAndStatus(requesterId: String, status: RequestStatus): List<AccessRequest>

    fun findByStatus(status: RequestStatus, pageable: Pageable): Page<AccessRequest>

    fun findByStatusInAndUpdatedAtBefore(statuses: Collection<RequestStatus>, before: Instant): List<AccessRequest>

    fun findByStatusInAndDecidedAtBefore(statuses: Collection<RequestStatus>, before: Instant): List<AccessRequest>

    fun findByStatusAndExpiresAtBefore(status: RequestStatus, before: Instant): List<AccessRequest>
}

interface AttachmentRepository : JpaRepository<Attachment, String> {
    fun findFirstByRequestIdAndActiveTrue(requestId: String): Attachment?

    fun findByRequestIdAndActiveTrue(requestId: String): List<Attachment>

    fun findByRequestIdAndPurgedAtIsNull(requestId: String): List<Attachment>
}

interface CheckRecordRepository : JpaRepository<CheckRecord, String> {
    fun findByRequestIdAndRunNoOrderByCreatedAtAsc(requestId: String, runNo: Int): List<CheckRecord>
}

interface AuditLogRepository : JpaRepository<AuditLog, String> {
    fun findByRequestIdOrderByCreatedAtAsc(requestId: String): List<AuditLog>
}

package com.portfolio.access.domain

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import java.time.Instant

interface AccessRequestRepository : JpaRepository<AccessRequest, String> {
    fun findByRequesterIdAndIdempotencyKey(requesterId: String, idempotencyKey: String): AccessRequest?

    fun findByRequesterIdOrderByCreatedAtDesc(requesterId: String): List<AccessRequest>

    fun findByRequesterIdAndStatus(requesterId: String, status: RequestStatus): List<AccessRequest>

    /**
     * 한 신청자의 신청 행을 모두 잠근다(SELECT ... FOR UPDATE).
     * 같은 신청자에 대한 승인 결정을 한 줄로 세워, 동시에 승인해도 직무 분리 재확인이 서로의 결과를 보게 한다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from AccessRequest r where r.requesterId = :requesterId")
    fun lockAllOfRequester(requesterId: String): List<AccessRequest>

    fun findFirstByRequesterIdAndTargetSystemAndPermissionLevelAndStatusIn(
        requesterId: String,
        targetSystem: TargetSystem,
        permissionLevel: PermissionLevel,
        statuses: Collection<RequestStatus>,
    ): AccessRequest?

    fun findByStatus(status: RequestStatus, pageable: Pageable): Page<AccessRequest>

    /** 배치는 한 번에 정해진 건수만 읽는다(건수가 늘어도 메모리와 트랜잭션 크기가 일정하도록). */
    fun findByStatusInAndUpdatedAtBefore(statuses: Collection<RequestStatus>, before: Instant, pageable: Pageable): List<AccessRequest>

    fun findByStatusAndExpiresAtBefore(status: RequestStatus, before: Instant, pageable: Pageable): List<AccessRequest>
}

interface AttachmentRepository : JpaRepository<Attachment, String> {
    fun findFirstByRequestIdAndActiveTrue(requestId: String): Attachment?

    fun findByRequestIdAndActiveTrue(requestId: String): List<Attachment>

    /** 권한이 끝난(statuses) 지 cutoff 가 지난 신청의, 아직 지우지 않은 증빙 */
    @Query(
        """
        select a from Attachment a, AccessRequest r
        where a.requestId = r.id and a.purgedAt is null
          and r.status in :statuses and r.updatedAt < :cutoff
        order by a.uploadedAt
        """,
    )
    fun findPurgeTargets(statuses: Collection<RequestStatus>, cutoff: Instant, pageable: Pageable): List<Attachment>
}

interface CheckRecordRepository : JpaRepository<CheckRecord, String> {
    fun findByRequestIdAndRunNoOrderByCreatedAtAsc(requestId: String, runNo: Int): List<CheckRecord>
}

interface AuditLogRepository : JpaRepository<AuditLog, String> {
    fun findByRequestIdOrderByCreatedAtAsc(requestId: String): List<AuditLog>
}

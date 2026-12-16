package com.portfolio.access.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * 고위험 권한 신청 때 내는 증빙 파일(보안 서약서, 업무 지시 근거 등)의 메타데이터.
 * 원본은 암호화 파일로 따로 저장하고(storageKey), 보존기간이 지나면 원본만 지운다.
 */
@Entity
@Table(name = "attachment")
class Attachment(
    @Id
    val id: String = UUID.randomUUID().toString(),

    @Column(nullable = false)
    val requestId: String,

    @Column(nullable = false)
    val contentType: String,

    @Column(nullable = false)
    val sizeBytes: Long,

    @Column(nullable = false)
    val sha256: String,

    var storageKey: String?,
) {
    @Column(nullable = false)
    var active: Boolean = true

    @Column(nullable = false)
    val uploadedAt: Instant = Instant.now()

    var purgedAt: Instant? = null

    fun purge() {
        storageKey = null
        purgedAt = Instant.now()
    }
}

@Entity
@Table(name = "check_record")
class CheckRecord(
    @Id
    val id: String = UUID.randomUUID().toString(),

    @Column(nullable = false)
    val requestId: String,

    @Column(nullable = false)
    val runNo: Int,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val checkType: CheckType,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val result: CheckResult,

    val score: Double?,

    @Column(nullable = false)
    val detail: String,
) {
    @Column(nullable = false)
    val createdAt: Instant = Instant.now()
}

/** 누가 언제 어떤 신청을 보고/바꿨는지 남기는 추가 전용(append-only) 감사 로그 */
@Entity
@Table(name = "audit_log")
class AuditLog(
    @Id
    val id: String = UUID.randomUUID().toString(),

    @Column(nullable = false)
    val requestId: String,

    @Column(nullable = false)
    val actor: String,

    @Column(nullable = false)
    val action: String,

    @Enumerated(EnumType.STRING)
    val fromStatus: RequestStatus?,

    @Enumerated(EnumType.STRING)
    val toStatus: RequestStatus?,

    val detail: String?,
) {
    @Column(nullable = false)
    val createdAt: Instant = Instant.now()
}

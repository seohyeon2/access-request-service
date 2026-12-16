package com.portfolio.access

import com.portfolio.access.check.CheckContext
import com.portfolio.access.check.DurationLimitCheck
import com.portfolio.access.check.EvidenceCheck
import com.portfolio.access.check.RiskAssessmentCheck
import com.portfolio.access.domain.AccessRequest
import com.portfolio.access.domain.CheckResult
import com.portfolio.access.domain.PermissionLevel
import com.portfolio.access.domain.RequestStatus
import com.portfolio.access.domain.RiskLevel
import com.portfolio.access.domain.TargetSystem
import com.portfolio.access.storage.AesGcmCipher
import com.portfolio.access.support.InvalidStateTransitionException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Base64
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UnitTests {

    private fun request(system: TargetSystem, level: PermissionLevel, days: Int) = AccessRequest(
        requesterId = "u", idempotencyKey = "k", requestHash = "h",
        targetSystem = system, permissionLevel = level, reason = "r", requestedDays = days,
    )

    @Test
    fun `상태 전이 - 허용된 전이만 가능하다`() {
        assertTrue(RequestStatus.DRAFT.canTransitionTo(RequestStatus.SUBMITTED))
        assertTrue(RequestStatus.CHECKING.canTransitionTo(RequestStatus.RESUBMISSION_REQUIRED))
        assertFalse(RequestStatus.DRAFT.canTransitionTo(RequestStatus.APPROVED))
        assertFalse(RequestStatus.REJECTED.canTransitionTo(RequestStatus.SUBMITTED))
        assertThrows<InvalidStateTransitionException> { request(TargetSystem.LOG_VIEWER, PermissionLevel.READ, 1).expire() }
    }

    @Test
    fun `기간 검사 - 권한 수준별 최대 기간을 넘으면 고칠 수 있는 이유와 함께 FAIL`() {
        val out = DurationLimitCheck().run(CheckContext(request(TargetSystem.DEPLOY_PIPELINE, PermissionLevel.ADMIN, 31), null, emptyList()))
        assertEquals(CheckResult.FAIL, out.result)
        assertEquals("관리자 권한은 최대 30일까지 신청할 수 있습니다. (신청 31일)", out.detail)
        val ok = DurationLimitCheck().run(CheckContext(request(TargetSystem.DEPLOY_PIPELINE, PermissionLevel.ADMIN, 30), null, emptyList()))
        assertEquals(CheckResult.PASS, ok.result)
    }

    @Test
    fun `증빙 검사 - 관리자 권한이나 민감 시스템은 증빙이 없으면 FAIL`() {
        assertEquals(CheckResult.FAIL, EvidenceCheck().run(CheckContext(request(TargetSystem.LOG_VIEWER, PermissionLevel.ADMIN, 5), null, emptyList())).result)
        assertEquals(CheckResult.FAIL, EvidenceCheck().run(CheckContext(request(TargetSystem.CUSTOMER_DB, PermissionLevel.READ, 5), null, emptyList())).result)
        assertEquals(CheckResult.PASS, EvidenceCheck().run(CheckContext(request(TargetSystem.LOG_VIEWER, PermissionLevel.READ, 5), null, emptyList())).result)
    }

    @Test
    fun `위험평가 - 점수 구간별 등급`() {
        assertEquals(RiskLevel.LOW, RiskLevel.of(20))
        assertEquals(RiskLevel.MEDIUM, RiskLevel.of(25))
        assertEquals(RiskLevel.HIGH, RiskLevel.of(50))
        val low = RiskAssessmentCheck().run(CheckContext(request(TargetSystem.LOG_VIEWER, PermissionLevel.READ, 30), null, emptyList()))
        assertEquals(CheckResult.PASS, low.result)
        val high = RiskAssessmentCheck().run(CheckContext(request(TargetSystem.TRANSFER_APPROVE, PermissionLevel.ADMIN, 30), null, emptyList()))
        assertEquals(CheckResult.WARN, high.result)
        assertEquals(60.0, high.score)
    }

    @Test
    fun `암호화 저장 - 복호화하면 원본과 같고, 한 바이트라도 바뀌면 실패한다`() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        val cipher = AesGcmCipher(key)
        val plain = "evidence".toByteArray()
        val enc = cipher.encrypt(plain)
        assertContentEquals(plain, cipher.decrypt(enc))
        enc[enc.size - 1] = (enc[enc.size - 1].toInt() xor 1).toByte()
        assertThrows<Exception> { cipher.decrypt(enc) }
    }
}

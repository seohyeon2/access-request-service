package com.portfolio.access

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.portfolio.access.domain.AccessRequestRepository
import com.portfolio.access.domain.RequestStatus
import com.portfolio.access.job.AccessExpiryJob
import com.portfolio.access.job.AttachmentRetentionJob
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.repository.findByIdOrNull
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccessRequestFlowIntegrationTest {

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var mapper: ObjectMapper
    @Autowired lateinit var requests: AccessRequestRepository
    @Autowired lateinit var expiryJob: AccessExpiryJob
    @Autowired lateinit var retentionJob: AttachmentRetentionJob
    @Autowired lateinit var jdbc: JdbcTemplate

    /** 테스트끼리 데이터(보유 권한 등)가 섞여 실행 순서에 따라 결과가 바뀌지 않도록 매번 비운다. */
    @BeforeEach
    fun cleanDatabase() {
        listOf("audit_log", "check_record", "attachment", "access_request").forEach { jdbc.update("DELETE FROM $it") }
    }

    private val emp = httpBasic("emp1001", "emp-pass")
    private val other = httpBasic("emp1002", "emp-pass")
    private val security = httpBasic("sec-reviewer1", "sec-pass")
    private val security2 = httpBasic("sec-reviewer2", "sec-pass")

    // ---------------- 시나리오 ----------------

    @Test
    fun `저위험 신청은 모든 정책을 통과해 자동 승인되고 만료일이 정해진다`() {
        val id = create(emp, body("LOG_VIEWER", "READ", 30))
        submit(emp, id)

        assertEquals(RequestStatus.APPROVED, awaitChecked(id))
        val view = json(mvc.perform(get("/api/v1/access-requests/$id").with(emp)).andExpect(status().isOk))
        assertEquals(0, view["holdReasons"].size())
        assertTrue(!view["expiresAt"].isNull)
    }

    @Test
    fun `멱등키 - 같은 요청은 같은 신청을 200 으로, 내용이 다르면 422`() {
        val key = UUID.randomUUID().toString()
        val first = json(createRaw(emp, body("LOG_VIEWER", "READ", 7), key).andExpect(status().isCreated))
        val second = json(createRaw(emp, body("LOG_VIEWER", "READ", 7), key).andExpect(status().isOk))
        assertEquals(first["requestId"].asText(), second["requestId"].asText())

        createRaw(emp, body("LOG_VIEWER", "READ", 8), key).andExpect(status().isUnprocessableEntity)
    }

    @Test
    fun `보류 사유 - 신청자가 바로 고칠 수 있는 이유를 돌려받고, 고쳐서 다시 내면 승인까지 간다`() {
        // 관리자 권한 90일 + 증빙 없음 → 기간 초과, 증빙 누락 두 가지로 바로 돌려보낸다
        val id = create(emp, body("DEPLOY_PIPELINE", "ADMIN", 90))
        submit(emp, id)
        assertEquals(RequestStatus.RESUBMISSION_REQUIRED, awaitChecked(id))

        val held = json(mvc.perform(get("/api/v1/access-requests/$id").with(emp)).andExpect(status().isOk))
        val reasons = held["holdReasons"].map { it.asText() }
        assertTrue(reasons.first().startsWith("관리자 권한은 최대 30일까지 신청할 수 있습니다"), reasons.toString())
        assertTrue(reasons.any { it.contains("증빙 파일이 필요합니다") }, reasons.toString())

        // 신청자가 기간을 줄이고 증빙을 붙여 다시 제출 → 고위험이라 보안 담당자 검토로
        mvc.perform(
            patch("/api/v1/access-requests/$id").with(emp)
                .contentType(MediaType.APPLICATION_JSON).content("""{"requestedDays":14}"""),
        ).andExpect(status().isOk)
        upload(emp, id, pdf())
        submit(emp, id)
        assertEquals(RequestStatus.PENDING_REVIEW, awaitChecked(id))

        val detail = reviewDetail(id)
        assertEquals("HIGH", detail["riskLevel"].asText())
        decide(security, id, "APPROVE", null, detail["version"].asLong()).andExpect(status().isOk)

        val approved = requests.findByIdOrNull(id)!!
        assertEquals(RequestStatus.APPROVED, approved.status)
        val days = Duration.between(approved.decidedAt, approved.expiresAt).toDays()
        assertEquals(14, days)
    }

    @Test
    fun `직무 분리 - 송금 실행 권한이 있으면 송금 승인 권한은 이유와 함께 돌려보낸다`() {
        val exec = create(other, body("TRANSFER_EXECUTE", "WRITE", 30))
        upload(other, exec, pdf())
        submit(other, exec)
        assertEquals(RequestStatus.PENDING_REVIEW, awaitChecked(exec))
        decide(security, exec, "APPROVE", null, reviewDetail(exec)["version"].asLong()).andExpect(status().isOk)

        val approve = create(other, body("TRANSFER_APPROVE", "WRITE", 30))
        upload(other, approve, pdf())
        submit(other, approve)
        assertEquals(RequestStatus.RESUBMISSION_REQUIRED, awaitChecked(approve))
        val reasons = json(mvc.perform(get("/api/v1/access-requests/$approve").with(other)))["holdReasons"].map { it.asText() }
        assertTrue(reasons.first().contains("함께 가질 수 없습니다"), reasons.toString())
    }

    @Test
    fun `동시 결정 - 두 담당자가 같은 버전으로 결정하면 늦은 쪽은 409, 반려된 증빙은 보존기간 뒤 삭제`() {
        val id = create(emp, body("CUSTOMER_DB", "READ", 30))
        upload(emp, id, pdf())
        submit(emp, id)
        assertEquals(RequestStatus.PENDING_REVIEW, awaitChecked(id))

        val version = reviewDetail(id)["version"].asLong()
        decide(security, id, "REJECT", "업무 근거가 부족합니다.", version).andExpect(status().isOk)
        decide(security2, id, "APPROVE", null, version).andExpect(status().isConflict)
        assertEquals(RequestStatus.REJECTED, requests.findByIdOrNull(id)!!.status)

        // 보존기간이 지나면 증빙 원본은 지워지고 410 을 돌려준다(메타데이터와 감사 로그는 남음)
        mvc.perform(get("/api/v1/review/access-requests/$id/attachment").with(security))
            .andExpect(status().isOk)
            .andExpect(header().string("Cache-Control", "no-store"))
        assertTrue(retentionJob.purgeClosedBefore(Instant.now().plusSeconds(60)) >= 1)
        mvc.perform(get("/api/v1/review/access-requests/$id/attachment").with(security)).andExpect(status().isGone)
        val actions = reviewDetail(id)["auditLogs"].map { it["action"].asText() }
        assertTrue(actions.containsAll(listOf("ATTACHMENT_VIEWED", "DECISION_REJECT", "ATTACHMENT_PURGED")), actions.toString())
    }

    @Test
    fun `보존 - 아직 사용 중인 권한의 증빙은 보존기간 배치가 지우지 않는다`() {
        val id = create(other, body("CUSTOMER_DB", "READ", 30))
        upload(other, id, pdf())
        submit(other, id)
        assertEquals(RequestStatus.PENDING_REVIEW, awaitChecked(id))
        decide(security, id, "APPROVE", null, reviewDetail(id)["version"].asLong()).andExpect(status().isOk)

        retentionJob.purgeClosedBefore(Instant.now().plusSeconds(60))
        mvc.perform(get("/api/v1/review/access-requests/$id/attachment").with(security)).andExpect(status().isOk)
    }

    @Test
    fun `만료 - 사용 기간이 끝난 권한은 배치가 EXPIRED 로 회수한다`() {
        val id = create(other, body("DEPLOY_PIPELINE", "READ", 7))
        submit(other, id)
        assertEquals(RequestStatus.APPROVED, awaitChecked(id))

        assertTrue(expiryJob.expireBefore(Instant.now().plus(Duration.ofDays(8))) >= 1)
        assertEquals(RequestStatus.EXPIRED, requests.findByIdOrNull(id)!!.status)
    }

    @Test
    fun `직무 분리 - 둘 다 검토 대기 중이어도 하나를 승인하면 나머지 승인은 이유와 함께 409`() {
        // 제출 시점에는 서로 보유 권한이 없어 둘 다 검사를 통과해 검토 대기로 간다
        val exec = create(emp, body("TRANSFER_EXECUTE", "WRITE", 20))
        upload(emp, exec, pdf())
        submit(emp, exec)
        val approve = create(emp, body("TRANSFER_APPROVE", "WRITE", 20))
        upload(emp, approve, pdf())
        submit(emp, approve)
        assertEquals(RequestStatus.PENDING_REVIEW, awaitChecked(exec))
        assertEquals(RequestStatus.PENDING_REVIEW, awaitChecked(approve))

        decide(security, exec, "APPROVE", null, reviewDetail(exec)["version"].asLong()).andExpect(status().isOk)
        val res = json(decide(security, approve, "APPROVE", null, reviewDetail(approve)["version"].asLong()).andExpect(status().isConflict))
        assertTrue(res["detail"].asText().contains("함께 가질 수 없습니다"), res.toString())
        assertEquals(RequestStatus.PENDING_REVIEW, requests.findByIdOrNull(approve)!!.status)
    }

    @Test
    fun `중복 신청 - 같은 권한으로 진행 중인 신청이 있으면 새 신청은 409, 끝난 뒤에는 다시 신청할 수 있다`() {
        val first = create(emp, body("LOG_VIEWER", "READ", 7))
        val res = json(createRaw(emp, body("LOG_VIEWER", "READ", 14), UUID.randomUUID().toString()).andExpect(status().isConflict))
        assertTrue(res["detail"].asText().contains(first), res.toString())

        submit(emp, first)
        assertEquals(RequestStatus.APPROVED, awaitChecked(first))
        create(emp, body("LOG_VIEWER", "READ", 14)) // 승인으로 끝났으므로 새 신청(연장 등)은 받는다
    }

    @Test
    fun `중복 신청 - 서비스 검사를 지나쳐도 진행 중인 같은 권한은 DB 제약이 막는다`() {
        val sql = "INSERT INTO access_request (id, requester_id, idempotency_key, request_hash, target_system, permission_level, reason, " +
            "requested_days, status, check_run_no, created_at, updated_at, version) VALUES (?, 'race-user', ?, 'h', 'LOG_VIEWER', 'READ', 'r', 7, 'DRAFT', 0, NOW(), NOW(), 0)"
        jdbc.update(sql, UUID.randomUUID().toString(), "k1")
        assertFailsWith<org.springframework.dao.DataIntegrityViolationException> { jdbc.update(sql, UUID.randomUUID().toString(), "k2") }
        // 끝난 신청은 여러 개여도 된다
        jdbc.update("UPDATE access_request SET status = 'REJECTED' WHERE requester_id = 'race-user'")
        jdbc.update(sql, UUID.randomUUID().toString(), "k3")
    }

    @Test
    fun `배치 잠금 - ShedLock 잠금 테이블이 마이그레이션으로 만들어진다`() {
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM shedlock WHERE name = 'accessExpiry'", Int::class.java))
    }

    // ---------------- 운영 ----------------

    @Test
    fun `요청 ID - 응답 헤더와 오류 본문에 같은 ID 가 실리고, 받은 ID 는 그대로 이어 쓴다`() {
        val res = mvc.perform(get("/api/v1/access-requests/not-exists").with(emp).header("X-Request-Id", "gw-abc-123"))
            .andExpect(status().isNotFound)
            .andExpect(header().string("X-Request-Id", "gw-abc-123"))
        assertEquals("gw-abc-123", json(res)["requestId"].asText())

        // 형식이 맞지 않는 값(로그 주입 시도)은 버리고 새로 만든다
        val generated = mvc.perform(get("/api/v1/access-requests").header("X-Request-Id", "bad\nvalue"))
            .andExpect(status().isUnauthorized)
            .andReturn().response.getHeader("X-Request-Id")
        assertTrue(generated != null && generated != "bad\nvalue")
    }

    @Test
    fun `상태 점검 - health 는 인증 없이 열리고 상세 정보는 숨긴다`() {
        val res = json(mvc.perform(get("/actuator/health")).andExpect(status().isOk))
        assertEquals("UP", res["status"].asText())
        assertTrue(res["components"] == null)
        mvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized)
        mvc.perform(get("/actuator/metrics").with(emp)).andExpect(status().isForbidden)
    }

    // ---------------- 입력 검증 ----------------

    @Test
    fun `업로드 크기 - 5MB 를 넘으면 권한 오류가 아니라 이유를 담은 413`() {
        val id = create(emp, body("CUSTOMER_DB", "WRITE", 10))
        val big = MockMultipartFile("file", "big.pdf", "application/pdf", ByteArray(5 * 1024 * 1024 + 1))
        val res = json(
            mvc.perform(multipart("/api/v1/access-requests/$id/attachments").file(big).with(emp))
                .andExpect(status().isPayloadTooLarge),
        )
        assertTrue(res["detail"].asText().contains("5MB 이하로 줄여서"), res.toString())
    }

    @Test
    fun `파일 형식 - 허용하지 않는 형식이나 내용이 위조된 PDF 는 400`() {
        val id = create(emp, body("CUSTOMER_DB", "WRITE", 10))
        val txt = MockMultipartFile("file", "a.txt", "text/plain", "hello".toByteArray())
        mvc.perform(multipart("/api/v1/access-requests/$id/attachments").file(txt).with(emp)).andExpect(status().isBadRequest)
        val fake = MockMultipartFile("file", "a.pdf", "application/pdf", "not a pdf".toByteArray())
        mvc.perform(multipart("/api/v1/access-requests/$id/attachments").file(fake).with(emp)).andExpect(status().isBadRequest)
    }

    @Test
    fun `정책 최대치를 넘는 기간도 접수는 하되, 365일 초과 같은 잘못된 값은 400`() {
        createRaw(emp, body("LOG_VIEWER", "READ", 400), UUID.randomUUID().toString()).andExpect(status().isBadRequest)
        mvc.perform(post("/api/v1/access-requests").with(emp).contentType(MediaType.APPLICATION_JSON).content(body("LOG_VIEWER", "READ", 7)))
            .andExpect(status().isBadRequest) // Idempotency-Key 누락
    }

    @Test
    fun `압축 폭탄 - 파일은 작아도 해상도가 지나치게 큰 이미지는 풀지 않고 400`() {
        val id = create(emp, body("CUSTOMER_DB", "WRITE", 10))
        val png = MockMultipartFile("file", "bomb.png", "image/png", pngHeader(width = 20_000, height = 20_000))
        val res = json(mvc.perform(multipart("/api/v1/access-requests/$id/attachments").file(png).with(emp)).andExpect(status().isBadRequest))
        assertTrue(res["detail"].asText().contains("해상도가 너무 큽니다"), res.toString())
    }

    @Test
    fun `등록되지 않은 경로는 인증된 사용자여도 막는다`() {
        mvc.perform(get("/api/v1/unknown").with(emp)).andExpect(status().isForbidden)
    }

    @Test
    fun `목록 조회의 상태 값이 잘못되면 500 이 아니라 400`() {
        mvc.perform(get("/api/v1/review/access-requests").param("status", "UNKNOWN").with(security))
            .andExpect(status().isBadRequest)
    }

    // ---------------- 인증과 권한 ----------------

    @Test
    fun `인증 없으면 401, 임직원이 검토 API 를 부르면 403, 남의 신청은 404`() {
        mvc.perform(get("/api/v1/access-requests")).andExpect(status().isUnauthorized)
        mvc.perform(get("/api/v1/review/access-requests").with(emp)).andExpect(status().isForbidden)
        mvc.perform(get("/api/v1/access-requests").with(security)).andExpect(status().isForbidden)

        val id = create(emp, body("LOG_VIEWER", "READ", 3))
        mvc.perform(get("/api/v1/access-requests/$id").with(other)).andExpect(status().isNotFound)
    }

    // ---------------- 도우미 ----------------

    private fun body(system: String, level: String, days: Int) =
        """{"targetSystem":"$system","permissionLevel":"$level","reason":"업무 처리를 위해 필요합니다.","requestedDays":$days}"""

    private fun createRaw(user: org.springframework.test.web.servlet.request.RequestPostProcessor, body: String, key: String) = mvc.perform(
        post("/api/v1/access-requests").with(user).header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content(body),
    )

    private fun create(user: org.springframework.test.web.servlet.request.RequestPostProcessor, body: String): String =
        json(createRaw(user, body, UUID.randomUUID().toString()).andExpect(status().isCreated))["requestId"].asText()

    private fun upload(user: org.springframework.test.web.servlet.request.RequestPostProcessor, id: String, file: MockMultipartFile) {
        mvc.perform(multipart("/api/v1/access-requests/$id/attachments").file(file).with(user)).andExpect(status().isCreated)
    }

    private fun submit(user: org.springframework.test.web.servlet.request.RequestPostProcessor, id: String) {
        mvc.perform(post("/api/v1/access-requests/$id/submit").with(user)).andExpect(status().isAccepted)
    }

    private fun decide(user: org.springframework.test.web.servlet.request.RequestPostProcessor, id: String, decision: String, reason: String?, version: Long) =
        mvc.perform(
            post("/api/v1/review/access-requests/$id/decision").with(user)
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(mapOf("decision" to decision, "reason" to reason, "expectedVersion" to version))),
        )

    private fun reviewDetail(id: String): JsonNode =
        json(mvc.perform(get("/api/v1/review/access-requests/$id").with(security)).andExpect(status().isOk))

    private fun pdf() = MockMultipartFile(
        "file", "evidence.pdf", "application/pdf",
        "%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\ntrailer << /Root 1 0 R >>\n%%EOF\n".toByteArray(),
    )

    /** 헤더(IHDR)만 있는 PNG: 가로세로만 크게 적고 픽셀 데이터는 거의 없다(압축 폭탄 흉내). */
    private fun pngHeader(width: Int, height: Int): ByteArray {
        val ihdr = java.nio.ByteBuffer.allocate(13).putInt(width).putInt(height)
            .put(8).put(2).put(0).put(0).put(0).array()
        val chunkType = "IHDR".toByteArray()
        val crc = java.util.zip.CRC32().apply { update(chunkType); update(ihdr) }.value.toInt()
        return java.io.ByteArrayOutputStream().apply {
            write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            write(java.nio.ByteBuffer.allocate(4).putInt(13).array())
            write(chunkType)
            write(ihdr)
            write(java.nio.ByteBuffer.allocate(4).putInt(crc).array())
        }.toByteArray()
    }

    /** 검사는 비동기라서 SUBMITTED/CHECKING 을 벗어날 때까지 기다린다. */
    private fun awaitChecked(id: String): RequestStatus {
        repeat(100) {
            val s = requests.findByIdOrNull(id)!!.status
            if (s != RequestStatus.SUBMITTED && s != RequestStatus.CHECKING) return s
            Thread.sleep(100)
        }
        fail("10초 안에 검사가 끝나지 않음")
    }

    private fun json(result: ResultActions): JsonNode =
        mapper.readTree(result.andReturn().response.getContentAsString(Charsets.UTF_8)).also { assertNotNull(it) }
}

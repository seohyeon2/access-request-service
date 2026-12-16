package com.portfolio.access

import com.portfolio.access.domain.AccessRequest
import com.portfolio.access.domain.AccessRequestRepository
import com.portfolio.access.domain.PermissionLevel
import com.portfolio.access.domain.TargetSystem
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.test.context.ActiveProfiles
import org.springframework.data.repository.findByIdOrNull
import org.testcontainers.containers.MySQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 다른 테스트는 빠른 실행을 위해 H2(MySQL 모드)를 쓴다. H2 와 실제 MySQL 은 다르게 동작하는 부분이 있어,
 * Flyway 스키마와 유니크 제약(멱등성의 마지막 방어선)은 실제 MySQL 8 컨테이너로 한 번 더 확인한다.
 * Docker 가 없는 환경에서는 건너뛰고, CI(GitHub Actions)에서는 항상 실행된다.
 */
@SpringBootTest
@ActiveProfiles("local") // 데모 키와 계정만 쓰고, DB 접속 정보는 컨테이너(@ServiceConnection)가 덮어쓴다
@Testcontainers(disabledWithoutDocker = true)
class MySqlMigrationTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val mysql: MySQLContainer<*> = MySQLContainer("mysql:8.0")
    }

    @Autowired lateinit var requests: AccessRequestRepository

    private fun newRequest(key: String, requester: String = "mysql-${UUID.randomUUID()}") = AccessRequest(
        requesterId = requester,
        idempotencyKey = key,
        requestHash = "0".repeat(64),
        targetSystem = TargetSystem.LOG_VIEWER,
        permissionLevel = PermissionLevel.READ,
        reason = "MySQL 확인",
        requestedDays = 7,
    )

    @Test
    fun `Flyway 스키마로 저장과 조회가 되고, 같은 멱등키는 DB 제약이 막는다`() {
        val saved = requests.saveAndFlush(newRequest("k-1"))
        assertEquals(7, requests.findByIdOrNull(saved.id)!!.requestedDays)

        val key = UUID.randomUUID().toString()
        requests.saveAndFlush(newRequest(key, requester = "mysql-idem"))
        assertFailsWith<DataIntegrityViolationException> { requests.saveAndFlush(newRequest(key, requester = "mysql-idem")) }
    }

    @Test
    fun `같은 권한의 진행 중 신청은 다른 멱등키여도 DB 가 하나만 허용한다`() {
        requests.saveAndFlush(newRequest(UUID.randomUUID().toString(), requester = "mysql-dup"))
        assertFailsWith<DataIntegrityViolationException> {
            requests.saveAndFlush(newRequest(UUID.randomUUID().toString(), requester = "mysql-dup"))
        }
    }
}

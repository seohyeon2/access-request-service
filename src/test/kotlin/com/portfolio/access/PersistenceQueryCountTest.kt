package com.portfolio.access

import com.portfolio.access.domain.AccessRequest
import com.portfolio.access.domain.AccessRequestRepository
import com.portfolio.access.domain.PermissionLevel
import com.portfolio.access.domain.TargetSystem
import jakarta.persistence.EntityManagerFactory
import org.hibernate.SessionFactory
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import java.util.UUID
import kotlin.test.assertEquals

/**
 * 새 신청을 저장할 때 SQL 이 INSERT 한 번만 나가는지 확인한다(회귀 방지).
 * id(UUID)를 직접 만드는 엔티티는 Spring Data 가 "이미 있는 엔티티"로 잘못 보고 merge 하면
 * INSERT 전에 SELECT 가 한 번 더 나간다. version 을 Long? = null 로 두어 새 엔티티로 판단되게 했다.
 */
@SpringBootTest
@ActiveProfiles("test")
class PersistenceQueryCountTest {

    @Autowired lateinit var emf: EntityManagerFactory
    @Autowired lateinit var requests: AccessRequestRepository

    @Test
    fun `새 신청 저장은 SELECT 없이 INSERT 한 번만 실행한다`() {
        val stats = emf.unwrap(SessionFactory::class.java).statistics
        stats.isStatisticsEnabled = true
        stats.clear()

        requests.saveAndFlush(
            AccessRequest(
                requesterId = "query-count-test",
                idempotencyKey = UUID.randomUUID().toString(),
                requestHash = "0".repeat(64),
                targetSystem = TargetSystem.LOG_VIEWER,
                permissionLevel = PermissionLevel.READ,
                reason = "테스트",
                requestedDays = 7,
            ),
        )

        assertEquals(1L, stats.entityInsertCount, "INSERT 문 수")
        assertEquals(1L, stats.prepareStatementCount, "실행된 SQL 문 수 (SELECT 가 섞이면 2)")
    }
}

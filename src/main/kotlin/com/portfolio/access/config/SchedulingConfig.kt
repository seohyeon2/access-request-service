package com.portfolio.access.config

import net.javacrumbs.shedlock.core.LockProvider
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.util.TimeZone
import javax.sql.DataSource

/**
 * 배치 잠금과 시간 출처.
 * - ShedLock: 서버가 여러 대여도 같은 배치는 한 대에서만 돈다. 잠금은 DB(shedlock 테이블)에 둔다.
 *   서버가 잠금을 쥔 채 죽어도 lockAtMostFor 가 지나면 풀린다.
 * - Clock: 서비스와 배치가 "지금"을 이 빈에서 얻는다. 테스트에서 고정 시각으로 바꿔 끼울 수 있다.
 */
@Configuration
@EnableSchedulerLock(defaultLockAtMostFor = "PT10M")
class SchedulingConfig {

    @Bean
    fun lockProvider(dataSource: DataSource): LockProvider = JdbcTemplateLockProvider(
        JdbcTemplateLockProvider.Configuration.builder()
            .withJdbcTemplate(JdbcTemplate(dataSource))
            .withTimeZone(TimeZone.getTimeZone("UTC"))
            .build(),
    )

    @Bean
    fun clock(): Clock = Clock.systemUTC()
}

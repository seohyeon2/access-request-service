package com.portfolio.access.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties(prefix = "access")
data class AccessProperties(
    val storage: Storage,
    val upload: Upload,
    val retention: Retention,
    val recovery: Recovery,
    /** 배치가 한 트랜잭션에서 처리하는 건수 */
    val batchSize: Int = 100,
    val security: SecurityProps = SecurityProps(emptyList()),
) {
    /** 증빙 파일 저장 위치와 AES-256 키(Base64). 운영에서는 KMS/Secret Manager 에서 주입한다. */
    data class Storage(val dir: String, val encryptionKey: String)

    /** 앱이 정한 업로드 한도. 서버 전체 한도(spring.servlet.multipart)보다 작게 두어, 넘으면 이유를 담은 413 을 돌려준다. */
    data class Upload(val maxBytes: Long)

    data class Retention(val days: Long, val cron: String)

    data class Recovery(val stuckAfter: Duration, val fixedDelayMs: Long)

    data class SecurityProps(val users: List<UserProps>)

    data class UserProps(val username: String, val password: String, val role: String)
}

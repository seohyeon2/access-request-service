package com.portfolio.access.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.Customizer
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.crypto.factory.PasswordEncoderFactories
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.provisioning.InMemoryUserDetailsManager
import org.springframework.security.web.SecurityFilterChain

/**
 * 역할
 * - EMPLOYEE : 권한을 신청하는 임직원 (사번 = 사용자명)
 * - SECURITY : 신청을 검토하고 승인/반려하는 보안 담당자
 *
 * 포트폴리오 범위에서는 HTTP Basic + 인메모리 계정으로 단순화했다. 운영에서는 사내 SSO 로 교체한다.
 */
@Configuration
@EnableWebSecurity
class SecurityConfig {

    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        http
            .csrf { it.disable() } // 세션/쿠키를 쓰지 않는 무상태 API
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests {
                // 오류 응답 경로는 인증 없이 열어 둔다. 막아 두면 원래 오류(413, 500 등)가 401/403 으로 바뀌어 원인이 가려진다.
                it.requestMatchers("/error").permitAll()
                    // 로드밸런서와 모니터링이 인증 없이 확인하는 상태 점검. 상세 정보는 노출하지 않는다.
                    .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                    // 지표 등 나머지 운영 정보는 보안 담당자만 (운영 전용 역할이 생기면 그쪽으로 옮긴다)
                    .requestMatchers("/actuator/**").hasRole("SECURITY")
                    .requestMatchers("/api/v1/review/**").hasRole("SECURITY")
                    .requestMatchers("/api/v1/access-requests/**").hasRole("EMPLOYEE")
                    // 규칙에 없는 경로는 막는다. 새 API 를 추가할 때 접근 규칙을 빠뜨리면 열리는 대신 막히게 하기 위해서다.
                    .anyRequest().denyAll()
            }
            .httpBasic(Customizer.withDefaults())
        return http.build()
    }

    @Bean
    fun passwordEncoder(): PasswordEncoder = PasswordEncoderFactories.createDelegatingPasswordEncoder()

    @Bean
    fun userDetailsService(props: AccessProperties, encoder: PasswordEncoder): UserDetailsService =
        InMemoryUserDetailsManager(
            props.security.users.map {
                User.withUsername(it.username)
                    .password(encoder.encode(it.password))
                    .roles(it.role)
                    .build()
            },
        )
}

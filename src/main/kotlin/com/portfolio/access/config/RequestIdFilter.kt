package com.portfolio.access.config

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.core.task.TaskDecorator
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

/**
 * 요청마다 ID 를 정해 로그(MDC), 응답 헤더, 오류 응답 본문에 함께 싣는다.
 * 사용자가 오류 화면의 ID 를 알려 주면, 그 요청이 인증, 컨트롤러, 비동기 검사까지 어떤 경로를 지났는지 로그로 따라갈 수 있다.
 * 인증 실패(401/403)에도 ID 가 붙도록 Spring Security 보다 먼저 실행한다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestIdFilter : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        // 앞단(게이트웨이)이 준 ID 를 이어 쓰되, 로그 주입을 막기 위해 형식이 맞을 때만 받는다.
        val requestId = request.getHeader(HEADER)?.takeIf { VALID.matches(it) } ?: UUID.randomUUID().toString()
        MDC.put(MDC_KEY, requestId)
        response.setHeader(HEADER, requestId)
        try {
            chain.doFilter(request, response)
        } finally {
            MDC.remove(MDC_KEY)
        }
    }

    companion object {
        const val HEADER = "X-Request-Id"
        const val MDC_KEY = "requestId"
        private val VALID = Regex("^[A-Za-z0-9._-]{1,64}$")
    }
}

@Configuration
class AsyncMdcConfig {
    /** @Async 검사 스레드에도 요청 ID 를 넘겨, 제출 요청과 그 뒤의 자동 검사 로그를 하나로 묶는다. */
    @Bean
    fun mdcTaskDecorator(): TaskDecorator = TaskDecorator { task ->
        val context = MDC.getCopyOfContextMap()
        Runnable {
            val previous = MDC.getCopyOfContextMap()
            if (context != null) MDC.setContextMap(context) else MDC.clear()
            try {
                task.run()
            } finally {
                if (previous != null) MDC.setContextMap(previous) else MDC.clear()
            }
        }
    }
}

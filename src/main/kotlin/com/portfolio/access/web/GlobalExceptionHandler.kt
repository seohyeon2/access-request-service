package com.portfolio.access.web

import com.portfolio.access.support.BadRequestException
import com.portfolio.access.support.ConflictException
import com.portfolio.access.support.GoneException
import com.portfolio.access.support.IdempotencyConflictException
import com.portfolio.access.support.InvalidStateTransitionException
import com.portfolio.access.support.AccessException
import com.portfolio.access.support.NotFoundException
import com.portfolio.access.support.PayloadTooLargeException
import com.portfolio.access.config.RequestIdFilter
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatusCode
import org.springframework.http.ResponseEntity
import org.springframework.web.context.request.WebRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

/**
 * 에러 응답은 RFC 9457 ProblemDetail 형식으로 통일한다.
 * 검증 실패·헤더 누락·파일 크기 초과 같은 Spring MVC 기본 예외는 부모 클래스가 처리한다.
 */
@RestControllerAdvice
class GlobalExceptionHandler : ResponseEntityExceptionHandler() {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(AccessException::class)
    fun handleDomain(e: AccessException): ProblemDetail {
        val status = when (e) {
            is NotFoundException -> HttpStatus.NOT_FOUND
            is BadRequestException -> HttpStatus.BAD_REQUEST
            is IdempotencyConflictException -> HttpStatus.UNPROCESSABLE_ENTITY
            is InvalidStateTransitionException, is ConflictException -> HttpStatus.CONFLICT
            is GoneException -> HttpStatus.GONE
            is PayloadTooLargeException -> HttpStatus.PAYLOAD_TOO_LARGE
            else -> HttpStatus.BAD_REQUEST
        }
        return problem(status, e.message ?: status.reasonPhrase)
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException::class)
    fun handleOptimisticLock(e: ObjectOptimisticLockingFailureException): ProblemDetail =
        problem(HttpStatus.CONFLICT, "다른 요청이 먼저 처리되었습니다. 다시 조회 후 시도하세요.")

    /** 행 잠금 대기 시간 초과나 교착(deadlock)으로 DB 가 한쪽을 되돌린 경우. 다시 시도하면 되는 상황이라 500 이 아니라 409 로 알린다. */
    @ExceptionHandler(PessimisticLockingFailureException::class)
    fun handlePessimisticLock(e: PessimisticLockingFailureException): ProblemDetail {
        log.warn("잠금 충돌로 요청을 되돌림: {}", e.javaClass.simpleName)
        return problem(HttpStatus.CONFLICT, "같은 신청자에 대한 다른 처리가 진행 중입니다. 잠시 후 다시 시도하세요.")
    }

    /** 내부 오류 내용(스택, SQL)은 응답에 싣지 않고 로그로만 남긴다. */
    @ExceptionHandler(Exception::class)
    fun handleUnexpected(e: Exception): ProblemDetail {
        log.error("처리하지 못한 예외", e)
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "일시적인 오류가 발생했습니다. 문의할 때 requestId 를 함께 알려 주세요.")
    }

    /** 검증 실패, 헤더 누락 등 Spring MVC 기본 예외의 응답에도 requestId 를 붙인다. */
    override fun createResponseEntity(
        body: Any?, headers: HttpHeaders, statusCode: HttpStatusCode, request: WebRequest,
    ): ResponseEntity<Any> {
        (body as? ProblemDetail)?.let(::withRequestId)
        return super.createResponseEntity(body, headers, statusCode, request)
    }

    private fun problem(status: HttpStatus, detail: String): ProblemDetail =
        withRequestId(ProblemDetail.forStatusAndDetail(status, detail))

    private fun withRequestId(problem: ProblemDetail): ProblemDetail = problem.apply {
        MDC.get(RequestIdFilter.MDC_KEY)?.let { setProperty("requestId", it) }
    }
}

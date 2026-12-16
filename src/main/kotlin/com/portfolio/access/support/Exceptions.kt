package com.portfolio.access.support

import com.portfolio.access.domain.RequestStatus

open class AccessException(message: String) : RuntimeException(message)

class NotFoundException(message: String) : AccessException(message)

class BadRequestException(message: String) : AccessException(message)

class ConflictException(message: String) : AccessException(message)

class GoneException(message: String) : AccessException(message)

class PayloadTooLargeException(message: String) : AccessException(message)

class IdempotencyConflictException :
    AccessException("같은 Idempotency-Key 로 다른 내용의 요청이 들어왔습니다. 새 요청이면 새 키를 사용하세요.")

class InvalidStateTransitionException(val from: RequestStatus, val to: RequestStatus) :
    AccessException("현재 상태($from)에서는 $to 로 변경할 수 없습니다.")

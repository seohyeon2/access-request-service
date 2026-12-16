package com.portfolio.access.web

import com.portfolio.access.domain.RequestStatus
import com.portfolio.access.service.AccessRequestService
import com.portfolio.access.service.ReviewService
import com.portfolio.access.support.BadRequestException
import jakarta.validation.Valid
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.security.Principal

/** 임직원용 권한 신청 API */
@RestController
@RequestMapping("/api/v1/access-requests")
class AccessRequestController(private val service: AccessRequestService) {

    /** 같은 Idempotency-Key 재요청이면 기존 신청을 200 으로, 새로 만들었으면 201 로 돌려준다. */
    @PostMapping
    fun create(
        principal: Principal,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @Valid @RequestBody body: CreateAccessRequest,
    ): ResponseEntity<RequestStatusResponse> {
        if (idempotencyKey.isBlank() || idempotencyKey.length > 64) {
            throw BadRequestException("Idempotency-Key 는 1~64자여야 합니다.")
        }
        val result = service.create(principal.name, idempotencyKey, body)
        val status = if (result.created) HttpStatus.CREATED else HttpStatus.OK
        return ResponseEntity.status(status).body(RequestStatusResponse.from(result.request, emptyList()))
    }

    @PatchMapping("/{requestId}")
    fun revise(
        principal: Principal,
        @PathVariable requestId: String,
        @Valid @RequestBody body: ReviseAccessRequest,
    ): RequestStatusResponse = RequestStatusResponse.from(service.revise(principal.name, requestId, body), emptyList())

    @PostMapping("/{requestId}/attachments", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    fun upload(
        principal: Principal,
        @PathVariable requestId: String,
        @RequestPart("file") file: MultipartFile,
    ): AttachmentResponse = AttachmentResponse.from(service.uploadAttachment(principal.name, requestId, file))

    /** 검사는 비동기로 돌기 때문에 202 Accepted. 결과는 GET 으로 확인한다. */
    @PostMapping("/{requestId}/submit")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun submit(principal: Principal, @PathVariable requestId: String): RequestStatusResponse =
        RequestStatusResponse.from(service.submit(principal.name, requestId), emptyList())

    @GetMapping("/{requestId}")
    fun get(principal: Principal, @PathVariable requestId: String): RequestStatusResponse {
        val request = service.get(principal.name, requestId)
        return RequestStatusResponse.from(request, service.holdReasons(request))
    }

    @GetMapping
    fun listMine(principal: Principal): List<RequestStatusResponse> =
        service.listMine(principal.name).map { RequestStatusResponse.from(it, emptyList()) }
}

/** 보안 담당자용 검토 API */
@RestController
@RequestMapping("/api/v1/review/access-requests")
class ReviewController(private val reviewService: ReviewService) {

    @GetMapping
    fun list(
        @RequestParam(defaultValue = "PENDING_REVIEW") status: RequestStatus,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): PageResponse<ReviewSummary> = reviewService.list(status, page, size)

    @GetMapping("/{requestId}")
    fun detail(principal: Principal, @PathVariable requestId: String): ReviewDetail =
        reviewService.detail(requestId, principal.name)

    /** 증빙 파일은 브라우저/프록시에 캐시되지 않게 no-store */
    @GetMapping("/{requestId}/attachment")
    fun attachment(principal: Principal, @PathVariable requestId: String): ResponseEntity<ByteArray> {
        val content = reviewService.attachment(requestId, principal.name)
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(content.contentType))
            .cacheControl(CacheControl.noStore())
            .body(content.bytes)
    }

    @PostMapping("/{requestId}/decision")
    fun decide(
        principal: Principal,
        @PathVariable requestId: String,
        @Valid @RequestBody body: DecisionRequest,
    ): ReviewSummary = ReviewSummary.from(reviewService.decide(requestId, principal.name, body))
}

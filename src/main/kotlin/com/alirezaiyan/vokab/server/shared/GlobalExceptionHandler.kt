package com.alirezaiyan.vokab.server.shared

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.core.AuthenticationException
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.validation.FieldError
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.ErrorResponse as SpringErrorResponse

private val logger = KotlinLogging.logger {}

/** Classes whose exception messages were written by us (tests included), not by a library. */
private const val APP_PACKAGE_PREFIX = "com.alirezaiyan.vokab."

private const val IN_PROGRESS_RETRY_SECONDS = "3"

@RestControllerAdvice
class GlobalExceptionHandler {

    /**
     * 400. The message reaches the client only when our own code created the exception (a
     * `require(...) { "msg" }` or an explicit throw): those messages are written for callers. One
     * raised inside a library or the JDK (a bad UUID, number or enum name, ...) can carry internal
     * detail, so the client gets a generic message and the log keeps the real one.
     */
    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgumentException(ex: IllegalArgumentException): ResponseEntity<ApiResponse<Unit>> {
        val origin = ex.stackTrace.firstOrNull()?.className
        logger.warn { "IllegalArgumentException from $origin: ${ex.message}" }
        val message = if (origin?.startsWith(APP_PACKAGE_PREFIX) == true) {
            ex.message ?: "Invalid argument"
        } else {
            "Invalid request"
        }
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiResponse(success = false, message = message))
    }

    @ExceptionHandler(UserFacingException::class)
    fun handleUserFacingException(ex: UserFacingException): ResponseEntity<ApiResponse<Unit>> {
        logger.warn(ex.cause) { "UserFacingException: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiResponse(success = false, message = ex.message))
    }

    @ExceptionHandler(InsufficientCreditsException::class)
    fun handleInsufficientCreditsException(ex: InsufficientCreditsException): ResponseEntity<ApiResponse<Unit>> {
        logger.info { "InsufficientCreditsException: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.PAYMENT_REQUIRED)
            .body(ApiResponse(success = false, message = ex.message, code = ApiErrorCode.INSUFFICIENT_CREDITS))
    }

    @ExceptionHandler(ConversationExpiredException::class)
    fun handleConversationExpiredException(ex: ConversationExpiredException): ResponseEntity<ApiResponse<Unit>> =
        ResponseEntity
            .status(HttpStatus.GONE)
            .body(ApiResponse(success = false, message = ex.message, code = ApiErrorCode.CONVERSATION_EXPIRED))

    @ExceptionHandler(ConversationBlockUsedUpException::class)
    fun handleConversationBlockUsedUpException(ex: ConversationBlockUsedUpException): ResponseEntity<ApiResponse<Unit>> =
        ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(ApiResponse(success = false, message = ex.message, code = ApiErrorCode.CONVERSATION_BLOCK_USED_UP))

    @ExceptionHandler(RequestInProgressException::class)
    fun handleRequestInProgressException(ex: RequestInProgressException): ResponseEntity<ApiResponse<Unit>> =
        ResponseEntity
            .status(HttpStatus.CONFLICT)
            .header(HttpHeaders.RETRY_AFTER, IN_PROGRESS_RETRY_SECONDS)
            .body(ApiResponse(success = false, message = ex.message, code = ApiErrorCode.REQUEST_IN_PROGRESS))

    @ExceptionHandler(IdempotencyKeyReusedException::class)
    fun handleIdempotencyKeyReusedException(ex: IdempotencyKeyReusedException): ResponseEntity<ApiResponse<Unit>> {
        logger.warn { "IdempotencyKeyReusedException: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.UNPROCESSABLE_CONTENT)
            .body(ApiResponse(success = false, message = ex.message, code = ApiErrorCode.IDEMPOTENCY_KEY_REUSED))
    }

    @ExceptionHandler(RateLimitExceededException::class)
    fun handleRateLimitExceededException(ex: RateLimitExceededException): ResponseEntity<ApiResponse<Unit>> {
        logger.warn { "RateLimitExceededException: ${ex.message}" }
        val response = ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
        ex.retryAfterSeconds?.let { response.header(HttpHeaders.RETRY_AFTER, it.toString()) }
        return response.body(ApiResponse(success = false, message = ex.message, code = ApiErrorCode.RATE_LIMITED))
    }

    @ExceptionHandler(UpstreamServiceException::class)
    fun handleUpstreamServiceException(ex: UpstreamServiceException): ResponseEntity<ApiResponse<Unit>> {
        logger.error { "UpstreamServiceException: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.BAD_GATEWAY)
            .body(ApiResponse(
                success = false,
                message = "A service we depend on is unavailable. Please try again shortly.",
                code = ApiErrorCode.UPSTREAM_UNAVAILABLE,
            ))
    }

    @ExceptionHandler(AuthRejectedException::class)
    fun handleAuthRejectedException(ex: AuthRejectedException): ResponseEntity<ApiResponse<Unit>> {
        logger.warn { "AuthRejectedException: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.UNAUTHORIZED)
            .body(ApiResponse(success = false, message = ex.message))
    }

    @ExceptionHandler(AuthenticationException::class)
    fun handleAuthenticationException(ex: AuthenticationException): ResponseEntity<ApiResponse<Unit>> {
        logger.warn { "AuthenticationException: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.UNAUTHORIZED)
            .body(ApiResponse(success = false, message = "Authentication failed"))
    }

    @ExceptionHandler(BadCredentialsException::class)
    fun handleBadCredentialsException(ex: BadCredentialsException): ResponseEntity<ApiResponse<Unit>> {
        logger.warn { "BadCredentialsException: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.UNAUTHORIZED)
            .body(ApiResponse(success = false, message = "Invalid credentials"))
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidationException(ex: MethodArgumentNotValidException): ResponseEntity<ApiResponse<Unit>> {
        val errors = ex.bindingResult.allErrors.joinToString(", ") { error ->
            val fieldName = (error as? FieldError)?.field ?: "unknown"
            val errorMessage = error.defaultMessage ?: "Invalid value"
            "$fieldName: $errorMessage"
        }
        logger.warn { "Validation error: $errors" }
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiResponse(success = false, message = "Validation failed: $errors"))
    }

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleHttpMessageNotReadableException(ex: HttpMessageNotReadableException): ResponseEntity<ApiResponse<Unit>> {
        logger.warn { "HttpMessageNotReadableException: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiResponse(success = false, message = "Invalid request body"))
    }

    @ExceptionHandler(NoSuchElementException::class)
    fun handleNoSuchElementException(ex: NoSuchElementException): ResponseEntity<ApiResponse<Unit>> {
        logger.warn { "NoSuchElementException: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiResponse(success = false, message = "Resource not found"))
    }

    @ExceptionHandler(DataIntegrityViolationException::class)
    fun handleDataIntegrityViolationException(ex: DataIntegrityViolationException): ResponseEntity<ApiResponse<Unit>> {
        logger.warn { "DataIntegrityViolationException: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(ApiResponse(success = false, message = "Resource already exists"))
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleTypeMismatchException(ex: MethodArgumentTypeMismatchException): ResponseEntity<ApiResponse<Unit>> {
        logger.warn { "Type mismatch for parameter '${ex.name}': ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiResponse(success = false, message = "Invalid value for parameter '${ex.name}'"))
    }

    @ExceptionHandler(Exception::class)
    fun handleGenericException(ex: Exception): ResponseEntity<ApiResponse<Unit>> {
        // Spring MVC request errors (unknown route, missing parameter, wrong method, unsupported
        // media type, ...) carry their own status; they are client errors, not server failures.
        if (ex is SpringErrorResponse) {
            logger.warn { "${ex.javaClass.simpleName}: ${ex.message}" }
            val message = ex.body.detail ?: HttpStatus.resolve(ex.statusCode.value())?.reasonPhrase ?: "Request failed"
            return ResponseEntity
                .status(ex.statusCode)
                .headers(ex.headers)
                .body(ApiResponse(success = false, message = message))
        }
        logger.error(ex) { "Unhandled exception: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(ApiResponse(
                success = false,
                message = "An unexpected error occurred"
            ))
    }

    @ExceptionHandler(org.hibernate.LazyInitializationException::class)
    fun handleLazyInitializationException(ex: org.hibernate.LazyInitializationException): ResponseEntity<ApiResponse<Unit>> {
        logger.error(ex) { "LazyInitializationException - entity not properly mapped to DTO" }
        return ResponseEntity
            .status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(ApiResponse(
                success = false,
                message = "Internal server error - data mapping issue"
            ))
    }
}

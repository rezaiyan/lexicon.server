package com.alirezaiyan.vokab.server.conversation

import com.alirezaiyan.vokab.server.shared.ApiResponse
import com.alirezaiyan.vokab.server.shared.AuthUser
import com.alirezaiyan.vokab.server.shared.RateLimitConfig
import com.alirezaiyan.vokab.server.shared.consumeOrThrow
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

private val logger = KotlinLogging.logger {}

/** Voice conversation partner: the app sends transcribed text, gets the partner's spoken replies. */
@RestController
@RequestMapping("/api/v1/conversations")
class ConversationController(
    private val conversationService: ConversationService,
    private val memoryService: LearnerMemoryService,
    private val rateLimitConfig: RateLimitConfig,
) {

    /** What the partner remembers about the learner in [language]. */
    @GetMapping("/memory")
    fun memory(
        @AuthenticationPrincipal user: AuthUser,
        @RequestParam language: String,
    ): ResponseEntity<ApiResponse<LearnerMemoryDto>> =
        ResponseEntity.ok(ApiResponse(success = true, data = memoryService.get(user.id, language)
            .copy(firstConversationFree = conversationService.isFirstConversation(user.id))))

    @PostMapping("/memory/forget")
    fun forget(
        @AuthenticationPrincipal user: AuthUser,
        @Valid @RequestBody request: ForgetMemoryRequest,
    ): ResponseEntity<ApiResponse<LearnerMemoryDto>> =
        ResponseEntity.ok(ApiResponse(success = true, data = memoryService.forget(user.id, request)))

    @DeleteMapping("/memory")
    fun clearMemory(
        @AuthenticationPrincipal user: AuthUser,
        @RequestParam language: String,
    ): ResponseEntity<ApiResponse<Unit>> {
        memoryService.clear(user.id, language)
        return ResponseEntity.ok(ApiResponse(success = true))
    }

    @PostMapping
    fun start(
        @AuthenticationPrincipal user: AuthUser,
        @Valid @RequestBody request: StartConversationRequest,
    ): ResponseEntity<ApiResponse<StartConversationResponse>> {
        consumeRateLimit(user)
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse(success = true, data = conversationService.start(user.id, request)))
    }

    /** The conversation the learner left open, if any; continue it with `/{id}/turns`. */
    @GetMapping("/current")
    fun current(@AuthenticationPrincipal user: AuthUser): ResponseEntity<ApiResponse<CurrentConversationResponse>> =
        ResponseEntity.ok(ApiResponse(success = true, data = conversationService.current(user.id)))

    @PostMapping("/{id}/turns")
    fun turn(
        @AuthenticationPrincipal user: AuthUser,
        @PathVariable id: Long,
        @Valid @RequestBody request: ConversationTurnRequest,
    ): ResponseEntity<ApiResponse<PartnerReplyDto>> {
        consumeRateLimit(user)
        return ResponseEntity.ok(ApiResponse(success = true, data = conversationService.turn(user.id, id, request)))
    }

    @PostMapping("/{id}/end")
    fun end(
        @AuthenticationPrincipal user: AuthUser,
        @PathVariable id: Long,
    ): ResponseEntity<ApiResponse<EndConversationResponse>> {
        consumeRateLimit(user)
        return ResponseEntity.ok(ApiResponse(success = true, data = conversationService.end(user.id, id)))
    }

    private fun consumeRateLimit(user: AuthUser) = rateLimitConfig.getConversationBucket(user.id)
        .consumeOrThrow { logger.warn { "Rate limit exceeded for userId=${user.id} on conversations" } }
}

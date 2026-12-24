package com.alirezaiyan.vokab.server.analytics

import com.alirezaiyan.vokab.server.shared.AuthUser
import com.alirezaiyan.vokab.server.shared.ApiResponse
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*

private val logger = KotlinLogging.logger {}

@RestController
@RequestMapping("/api/v1/events")
class EventController(
    private val eventService: EventService,
) {
    @PostMapping
    fun trackEvent(
        @AuthenticationPrincipal user: AuthUser,
        @Valid @RequestBody request: TrackEventRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        return try {
            eventService.track(user.id, request)
            ResponseEntity.ok(ApiResponse(success = true, message = "Event tracked"))
        } catch (e: Exception) {
            // Analytics must never break the client — absorb all errors silently
            logger.warn(e) { "Failed to track event '${request.eventName}' for user ${user.id}" }
            ResponseEntity.ok(ApiResponse(success = true, message = "Event accepted"))
        }
    }

    /** [EventService.track] absorbs its own failures, so one bad row never makes the app send the batch again. */
    @PostMapping("/batch")
    fun trackEvents(
        @AuthenticationPrincipal user: AuthUser,
        @Valid @RequestBody request: TrackEventsRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        request.events.forEach { eventService.track(user.id, it) }
        return ResponseEntity.ok(ApiResponse(success = true))
    }
}

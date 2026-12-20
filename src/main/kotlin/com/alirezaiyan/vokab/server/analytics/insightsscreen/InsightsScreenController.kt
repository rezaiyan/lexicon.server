package com.alirezaiyan.vokab.server.analytics.insightsscreen

import com.alirezaiyan.vokab.server.shared.ApiResponse
import com.alirezaiyan.vokab.server.shared.AuthUser
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.ZoneId
import java.util.Locale
import java.time.ZoneOffset

@RestController
@RequestMapping("/api/v1/analytics")
class InsightsScreenController(private val service: InsightsScreenService) {

    @GetMapping("/insights-screen")
    fun getInsightsScreen(
        @AuthenticationPrincipal user: AuthUser,
        @RequestParam(required = false) tz: String?,
        @RequestHeader(HttpHeaders.ACCEPT_LANGUAGE, required = false) acceptLanguage: String?,
    ): ResponseEntity<ApiResponse<InsightsScreenResponse>> = ResponseEntity.ok(
        ApiResponse(success = true, data = service.build(user.id, parseZone(tz), parseLocale(acceptLanguage)))
    )
}

internal fun parseZone(tz: String?): ZoneId =
    tz?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC

/** The best supported language in an Accept-Language header; English when absent (apps before 2026-12) or unsupported. */
internal fun parseLocale(acceptLanguage: String?): Locale =
    acceptLanguage
        ?.let { runCatching { Locale.LanguageRange.parse(it) }.getOrNull() }
        ?.let { Locale.lookup(it, InsightsText.SUPPORTED) }
        ?: Locale.ENGLISH

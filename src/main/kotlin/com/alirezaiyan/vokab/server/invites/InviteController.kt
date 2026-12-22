package com.alirezaiyan.vokab.server.invites

import com.alirezaiyan.vokab.server.shared.ApiResponse
import com.alirezaiyan.vokab.server.shared.AuthUser
import com.alirezaiyan.vokab.server.shared.PublicPage
import com.alirezaiyan.vokab.server.shared.RateLimitConfig
import com.alirezaiyan.vokab.server.shared.clientAddress
import com.alirezaiyan.vokab.server.shared.consumeOrThrow
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
class InviteController(
    private val inviteService: InviteService,
    private val rateLimits: RateLimitConfig,
    private val page: PublicPage,
) {
    /** The caller's invite link and how it is doing; `enabled = false` hides invites in the app. */
    @GetMapping("/api/v1/invites")
    fun overview(@AuthenticationPrincipal user: AuthUser): ResponseEntity<ApiResponse<InviteOverviewDto>> =
        ResponseEntity.ok(ApiResponse(success = true, data = inviteService.overview(user.id)))

    /** Called after sign-in with the code of the link the learner came through. */
    @PostMapping("/api/v1/invites/accept")
    fun accept(
        @AuthenticationPrincipal user: AuthUser,
        @Valid @RequestBody request: AcceptInviteRequest,
    ): ResponseEntity<ApiResponse<AcceptInviteResponse>> {
        rateLimits.getPublicLinkBucket("user_${user.id}").consumeOrThrow()
        val accepted = inviteService.accept(user.id, request.code)
        return ResponseEntity.ok(ApiResponse(success = true, data = AcceptInviteResponse(accepted)))
    }

    /** Public web page behind an invite link. */
    @GetMapping("$INVITE_PATH/{code}")
    fun page(@PathVariable code: String, request: HttpServletRequest): ResponseEntity<String> {
        rateLimits.getPublicLinkBucket(request.clientAddress()).consumeOrThrow()
        val credits = inviteService.creditsFor(code) ?: return page.notFound(request)
        return page.render(
            request,
            PublicPage.Content(
                titleKey = "invite.title",
                subtitleKey = "invite.text",
                subtitleArg = credits,
                actionKey = "invite.accept",
                path = "$INVITE_PATH/$code",
                campaign = "invite",
            ),
        )
    }
}

data class AcceptInviteRequest(
    @field:NotBlank
    @field:Size(max = 16)
    val code: String,
)

data class AcceptInviteResponse(val accepted: Boolean)

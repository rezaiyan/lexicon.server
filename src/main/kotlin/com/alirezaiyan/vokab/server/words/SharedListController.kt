package com.alirezaiyan.vokab.server.words

import com.alirezaiyan.vokab.server.shared.ApiResponse
import com.alirezaiyan.vokab.server.shared.AuthUser
import com.alirezaiyan.vokab.server.shared.PublicPage
import com.alirezaiyan.vokab.server.shared.RateLimitConfig
import com.alirezaiyan.vokab.server.shared.clientAddress
import com.alirezaiyan.vokab.server.shared.consumeOrThrow
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class SharedListController(
    private val sharedLists: SharedListService,
    private val rateLimits: RateLimitConfig,
    private val page: PublicPage,
) {
    /** The tag's link, or no data when it isn't shared. */
    @GetMapping("/api/v1/tags/{id}/share")
    fun link(
        @AuthenticationPrincipal user: AuthUser,
        @PathVariable id: Long,
    ): ResponseEntity<ApiResponse<ShareLinkDto>> =
        ResponseEntity.ok(ApiResponse(success = true, data = sharedLists.link(user.id, id)))

    /** Shares the tag as it is now. An existing link stays the same and shows the current words. */
    @PostMapping("/api/v1/tags/{id}/share")
    fun share(
        @AuthenticationPrincipal user: AuthUser,
        @PathVariable id: Long,
    ): ResponseEntity<ApiResponse<ShareLinkDto>> =
        ResponseEntity.ok(ApiResponse(success = true, data = sharedLists.share(user.id, id)))

    @DeleteMapping("/api/v1/tags/{id}/share")
    fun stopSharing(@AuthenticationPrincipal user: AuthUser, @PathVariable id: Long): ResponseEntity<Unit> {
        sharedLists.stopSharing(user.id, id)
        return ResponseEntity.noContent().build()
    }

    /** Public: what the app shows before adding a shared list. */
    @GetMapping("/api/v1/shared-lists/{token}")
    fun open(@PathVariable token: String, request: HttpServletRequest): ResponseEntity<ApiResponse<SharedListDto>> {
        rateLimits.getPublicLinkBucket(request.clientAddress()).consumeOrThrow()
        val list = sharedLists.open(token) ?: throw NoSuchElementException("This list is no longer shared")
        return ResponseEntity.ok(ApiResponse(success = true, data = list))
    }

    /** Public web page behind the link, for people without the app. */
    @GetMapping("$SHARED_LIST_PATH/{token}")
    fun page(@PathVariable token: String, request: HttpServletRequest): ResponseEntity<String> {
        rateLimits.getPublicLinkBucket(request.clientAddress()).consumeOrThrow()
        val list = sharedLists.open(token) ?: return page.notFound(request)
        return page.render(
            request,
            PublicPage.Content(
                title = list.name,
                subtitleKey = if (list.words.size == 1) "list.words.one" else "list.words.other",
                subtitleArg = list.words.size,
                hintKey = "list.tap",
                cards = list.words.take(PAGE_CARDS).map {
                    PublicPage.Card(it.originalWord, it.targetLanguage, it.translation, it.sourceLanguage)
                },
                more = list.words.size - PAGE_CARDS,
                actionKey = "list.open",
                path = "$SHARED_LIST_PATH/$token",
                campaign = "shared_list",
            ),
        )
    }

    private companion object {
        /** A taste of the list; the rest waits in the app. */
        const val PAGE_CARDS = 6
    }
}

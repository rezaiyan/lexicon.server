package com.alirezaiyan.vokab.server.auth

import com.alirezaiyan.vokab.server.shared.AppProperties
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The files that let the Lexicon apps use passkeys for the RP ID. Caddy routes both paths here from
 * the RP ID's host, so the trusted apps and the accepted origins ([com.alirezaiyan.vokab.server.shared.PasskeyConfig.originSet])
 * come from the same config.
 */
@RestController
@RequestMapping("/.well-known")
class PasskeyWellKnownController(
    private val appProperties: AppProperties,
) {
    private val config get() = appProperties.passkey

    /** Android: the app package and signing keys allowed to use passkeys and to open the links (Digital Asset Links). */
    @GetMapping("/assetlinks.json", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun assetLinks(): List<Map<String, Any>> = listOf(
        mapOf(
            "relation" to listOf(
                "delegate_permission/common.get_login_creds",
                "delegate_permission/common.handle_all_urls",
            ),
            "target" to mapOf(
                "namespace" to "android_app",
                "package_name" to config.androidPackage,
                "sha256_cert_fingerprints" to config.androidFingerprintList,
            ),
        ),
    )

    /** iOS: the apps whose `webcredentials:` and `applinks:` associated domain is the RP ID, and the links they open. */
    @GetMapping("/apple-app-site-association", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun appleAppSiteAssociation(): Map<String, Any> =
        mapOf(
            "webcredentials" to mapOf("apps" to config.iosAppIdList),
            "applinks" to mapOf(
                "details" to listOf(
                    mapOf("appIDs" to config.iosAppIdList, "components" to APP_LINK_PATHS.map { mapOf("/" to it) }),
                ),
            ),
        )

    private companion object {
        /** Web addresses the apps open themselves; the Android app lists the same ones in its manifest. */
        val APP_LINK_PATHS = listOf("/l/*", "/i/*", "/today", "/practice", "/words", "/you", "/review", "/add")
    }
}

package com.alirezaiyan.vokab.server.mcp

import com.alirezaiyan.vokab.server.shared.McpConfig
import jakarta.servlet.http.HttpServletRequest
import org.springframework.security.web.util.UrlUtils
import java.net.URI

/**
 * The public addresses `/mcp` answers on. Each one is a complete authorization server under its own
 * name (metadata, tokens, sign-in), because clients check that the names match the address they were
 * given. Tokens issued under any of them work on all of them, so apps connected before a rename stay connected.
 */
internal class McpIssuers(config: McpConfig) {
    private val primary = config.issuer.trimEnd('/')
    val all: List<String> = (listOf(primary) + config.previousIssuers.map { it.trimEnd('/') }).distinct()
    val resources: List<String> = all.map(::resourceOf)

    /** The address [request] came in on; the primary one for a host we don't know. */
    fun of(request: HttpServletRequest): String {
        val origin = UrlUtils.buildFullRequestUrl(request.scheme, request.serverName, request.serverPort, "", null)
        return origin.takeIf { it in all } ?: primary
    }

    fun resourceMetadataUrl(request: HttpServletRequest): String =
        of(request) + McpAuthorizationServerConfig.PROTECTED_RESOURCE_METADATA_PATH +
            McpAuthorizationServerConfig.MCP_PATH

    /** Google sign-in must run on the login page's own host: its CSP and the browser block the other one. */
    fun authDomain(request: HttpServletRequest, configured: String): String =
        if (all.any { URI(it).host == configured }) URI(of(request)).host else configured

    companion object {
        fun resourceOf(issuer: String) = issuer + McpAuthorizationServerConfig.MCP_PATH
    }
}

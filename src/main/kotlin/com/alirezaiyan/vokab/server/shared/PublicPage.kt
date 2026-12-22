package com.alirezaiyan.vokab.server.shared

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils
import java.net.URLEncoder
import java.util.Locale
import java.util.ResourceBundle

/**
 * The web page behind a link shared from the app, for people who don't have Lexicon yet. Plain HTML
 * without scripts: the text on it comes from learners, so everything is escaped and the CSP allows
 * nothing but the inline style and the app icon.
 *
 * The button opens the app where it is installed and its store page otherwise. A link to the page's own
 * address would not do: browsers keep same-site links to themselves.
 */
@Component
class PublicPage(private val appProperties: AppProperties) {

    data class Card(val front: String, val frontLanguage: String, val back: String, val backLanguage: String)

    data class Content(
        /** The learner's own title, or null to use [titleKey]. */
        val title: String? = null,
        val titleKey: String = "page.title",
        val subtitleKey: String,
        val subtitleArg: Int = 0,
        val hintKey: String? = null,
        val cards: List<Card> = emptyList(),
        val more: Int = 0,
        val actionKey: String,
        /** The link itself, which the app understands. */
        val path: String,
        /** Tells installs from this kind of link apart in the store consoles. */
        val campaign: String,
    )

    fun render(request: HttpServletRequest, content: Content): ResponseEntity<String> {
        val locale = localeOf(request)
        val title = content.title ?: text(locale, content.titleKey)
        val subtitle = text(locale, content.subtitleKey, content.subtitleArg)
        val body = buildString {
            append("<h1 dir=\"auto\">${escape(title)}</h1><p>${escape(subtitle)}</p>")
            if (content.cards.isNotEmpty()) {
                content.hintKey?.let { append("<p class=\"hint\">${escape(text(locale, it))}</p>") }
                append("<div class=\"cards\">")
                content.cards.forEach { append(it.html()) }
                append("</div>")
                if (content.more > 0) append("<p>${escape(text(locale, "list.more", content.more))}</p>")
            }
            append(button(request, text(locale, content.actionKey), content))
            append("<p class=\"about\">${escape(text(locale, "page.about"))}</p>")
        }
        return respond(HttpStatus.OK, locale, title, subtitle, body, "${appProperties.links.baseUrl}${content.path}")
    }

    fun notFound(request: HttpServletRequest): ResponseEntity<String> {
        val locale = localeOf(request)
        val title = text(locale, "gone.title")
        val subtitle = text(locale, "gone.text")
        val body = "<h1>${escape(title)}</h1><p>${escape(subtitle)}</p>" +
            "<a class=\"button\" href=\"$SITE\">${escape(text(locale, "gone.action"))}</a>"
        return respond(HttpStatus.NOT_FOUND, locale, title, subtitle, body, url = null)
    }

    private fun Card.html(): String =
        "<details><summary lang=\"${escape(frontLanguage)}\" dir=\"auto\">${escape(front)}</summary>" +
            "<div lang=\"${escape(backLanguage)}\" dir=\"auto\">${escape(back)}</div></details>"

    private fun button(request: HttpServletRequest, label: String, content: Content): String {
        val agent = request.getHeader(HttpHeaders.USER_AGENT).orEmpty()
        val web = "${appProperties.links.baseUrl}/?open=${encode(content.path)}"
        val href = when {
            "Android" in agent -> androidIntent(content)
            "iPhone" in agent || "iPad" in agent -> "$APP_STORE?ct=${content.campaign}"
            else -> web
        }
        return "<a class=\"button\" href=\"${escape(href)}\">${escape(label)}</a>"
    }

    /** Opens the app on this link, or Google Play when it isn't installed. */
    private fun androidIntent(content: Content): String {
        val appId = appProperties.passkey.androidPackage
        val store = "https://play.google.com/store/apps/details?id=$appId&referrer=" +
            encode("utm_source=lexicon&utm_medium=link&utm_campaign=${content.campaign}")
        val host = appProperties.links.baseUrl.substringAfter("://")
        return "intent://$host${content.path}#Intent;scheme=https;package=$appId;" +
            "S.browser_fallback_url=${encode(store)};end"
    }

    private fun respond(
        status: HttpStatus,
        locale: Locale,
        title: String,
        description: String,
        body: String,
        url: String?,
    ): ResponseEntity<String> {
        // iOS shows its own banner, which opens the installed app on this very link
        val appBanner = url?.let {
            "<meta name=\"apple-itunes-app\" content=\"app-id=$APP_STORE_ID, app-argument=${escape(it)}\">"
        }
        val html = document(
            language = locale.language,
            banner = appBanner.orEmpty(),
            title = escape(title),
            description = escape(description),
            body = body,
            report = escape(text(locale, "page.report")),
        )
        return ResponseEntity.status(status)
            .contentType(MediaType("text", "html", Charsets.UTF_8))
            .cacheControl(CacheControl.noStore())
            .header("Content-Security-Policy", CSP)
            .header("Referrer-Policy", "no-referrer")
            .header("X-Robots-Tag", "noindex")
            .body(html)
    }

    private fun localeOf(request: HttpServletRequest): Locale =
        request.locales.asSequence()
            .firstNotNullOfOrNull { wanted -> SUPPORTED.find { it.language == wanted.language } }
            ?: Locale.ENGLISH

    private fun text(locale: Locale, key: String, arg: Int? = null): String {
        val pattern = ResourceBundle.getBundle("i18n/links", locale, bundleControl).getString(key)
        return if (arg == null) pattern else pattern.replace("{0}", arg.toString())
    }

    private companion object {
        const val APP_STORE_ID = "6753774009"
        const val APP_STORE = "https://apps.apple.com/app/id$APP_STORE_ID"
        const val SITE = "https://alirezaiyan.com/lexicon"
        const val CSP = "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'; " +
            "base-uri 'none'; form-action 'none'; frame-ancestors 'none'"

        val SUPPORTED: List<Locale> =
            listOf("en", "de", "es", "fa", "fr", "ja", "ko", "pl", "zh").map(Locale::forLanguageTag)
        val bundleControl: ResourceBundle.Control =
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES)

        fun escape(value: String): String = HtmlUtils.htmlEscape(value, Charsets.UTF_8.name())
        fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)

        /** Every value is HTML already: callers escape learners' text. */
        @Suppress("LongParameterList") // the blanks of one page
        fun document(
            language: String,
            banner: String,
            title: String,
            description: String,
            body: String,
            report: String,
        ): String = """
<!doctype html>
<html lang="$language" dir="${if (language == "fa") "rtl" else "ltr"}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex">
$banner
<title>$title · Lexicon</title>
<meta name="description" content="$description">
<meta property="og:title" content="$title">
<meta property="og:description" content="$description">
<meta property="og:site_name" content="Lexicon">
<link rel="icon" href="/icon-192.png">
<style>
  :root { --bg: #f7f5fb; --card: #ffffff; --text: #1d1b20; --muted: #625b71; --accent: #6750a4; --on: #ffffff; --line: #e7e0ec; }
  @media (prefers-color-scheme: dark) {
    :root { --bg: #141218; --card: #1d1b20; --text: #e6e0e9; --muted: #cac4d0; --accent: #d0bcff; --on: #381e72; --line: #49454f; }
  }
  * { box-sizing: border-box; }
  body { margin: 0; min-height: 100vh; display: grid; place-items: center; padding: 24px 16px;
         background: var(--bg); color: var(--text); font: 16px/1.5 system-ui, -apple-system, sans-serif; }
  main { width: 100%; max-width: 440px; text-align: center; }
  .icon { width: 56px; height: 56px; border-radius: 14px; }
  h1 { font: 600 32px/1.2 Georgia, "Times New Roman", serif; margin: 16px 0 4px; overflow-wrap: anywhere; }
  p { color: var(--muted); margin: 0 0 16px; overflow-wrap: anywhere; }
  .hint { margin-top: 24px; margin-bottom: 8px; font-size: 14px; }
  .cards { display: grid; gap: 8px; margin-bottom: 16px; }
  details { background: var(--card); border: 1px solid var(--line); border-radius: 16px; overflow-wrap: anywhere; }
  summary { padding: 16px; min-height: 56px; cursor: pointer; list-style: none; font: 600 20px/1.3 Georgia, "Times New Roman", serif; }
  summary::-webkit-details-marker { display: none; }
  details div { padding: 0 16px 16px; color: var(--muted); }
  .button { display: block; background: var(--accent); color: var(--on); text-decoration: none; font-weight: 600;
            padding: 16px; border-radius: 999px; margin: 24px 0 12px; }
  summary:focus-visible, a:focus-visible { outline: 3px solid var(--accent); outline-offset: 2px; }
  .about, .report { font-size: 14px; }
  .report { color: var(--muted); }
</style>
</head>
<body>
<main>
  <img class="icon" src="/icon-192.png" alt="Lexicon">
  $body
  <a class="report" href="https://alirezaiyan.com/lexicon/support">$report</a>
</main>
</body>
</html>
""".trimStart()
    }
}

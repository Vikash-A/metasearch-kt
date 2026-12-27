package com.github.vikasha.metasearch.engines

import com.github.vikasha.metasearch.SafeSearch
import com.github.vikasha.metasearch.SearchCategory
import com.github.vikasha.metasearch.SearchRequest
import com.github.vikasha.metasearch.engine.EngineExecutionContext
import com.github.vikasha.metasearch.engine.RawEngineHit
import com.github.vikasha.metasearch.engine.SearchEngineAdapter
import com.github.vikasha.metasearch.http.HttpMethod
import com.github.vikasha.metasearch.http.HttpRequest
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * Full organic web search adapter for Bing (`GET https://www.bing.com/search`), parsing
 * server-rendered `li.b_algo` results and unwrapping Bing's `/ck/a` Base64-URL click trackers
 * (`u=a1...`) directly to their clean destination URLs without following tracking redirects.
 */
public class BingWebEngine(
    override val weight: Double = DEFAULT_WEIGHT
) : SearchEngineAdapter {

    override val id: String = "bing_web"
    override val displayName: String = "Bing Web"
    override val categories: Set<SearchCategory> = setOf(SearchCategory.GENERAL)
    override val supportsSiteFilter: Boolean = true
    override val indexFamily: String = "bing"

    override suspend fun search(
        request: SearchRequest,
        context: EngineExecutionContext
    ): List<RawEngineHit> {
        val effectiveQuery = context.buildSiteScopedQuery(request.query, request.siteFilters)
        val encoded = URLEncoder.encode(effectiveQuery, "UTF-8").replace("+", "%20")
        val safeParam = when (request.safeSearch) {
            SafeSearch.STRICT -> "&adlt=strict"
            SafeSearch.MODERATE -> ""
            SafeSearch.OFF -> "&adlt=off"
        }
        val url = "$BASE_URL?q=$encoded$safeParam"
        val response = context.httpClient.execute(
            HttpRequest(
                url = url,
                method = HttpMethod.GET,
                headers = mapOf(
                    "User-Agent" to DESKTOP_INTEROP_UA,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "${request.locale},en-US;q=0.9,en;q=0.8"
                ),
                readTimeoutMillis = request.perEngineTimeoutMillis.toInt()
            )
        )
        return parseHtml(response.body)
    }

    internal fun parseHtml(html: String): List<RawEngineHit> {
        val doc = Jsoup.parse(html, BASE_URL)
        return doc.select("li.b_algo").mapNotNull { card ->
            val titleAnchor = card.selectFirst("h2 a[href]") ?: return@mapNotNull null
            val title = titleAnchor.text().trim()
            if (title.isEmpty()) return@mapNotNull null

            val targetUrl = unwrapBingUrl(titleAnchor.attr("href").trim())
            if (targetUrl.isEmpty() || isInternalBingUrl(targetUrl)) return@mapNotNull null

            val captionNode = card.selectFirst(
                ".b_caption p, p.b_lineclamp2, p.b_lineclamp3, p.b_lineclamp4, .b_algoSlug"
            )
            val snippet = captionNode?.clone()?.apply {
                select("a.b_algoReadMore, span.algoSlug_icon").remove()
            }?.text()?.trim().orEmpty()

            RawEngineHit(
                title = title,
                url = targetUrl,
                snippet = snippet
            )
        }
    }

    internal fun unwrapBingUrl(rawHref: String): String {
        val uri = runCatching { URI(rawHref) }.getOrNull() ?: return rawHref
        val host = uri.host?.lowercase(Locale.ROOT) ?: return rawHref
        if ((host == "bing.com" || host.endsWith(".bing.com")) &&
            uri.rawPath?.startsWith("/ck/a") == true
        ) {
            val encodedTarget = uri.rawQuery.orEmpty()
                .split('&')
                .firstOrNull { it.startsWith("u=") }
                ?.substringAfter("u=")
                ?: return ""
            if (encodedTarget.startsWith("a1")) {
                val b64 = encodedTarget.removePrefix("a1")
                val padded = b64 + "=".repeat((4 - b64.length % 4) % 4)
                val decoded = runCatching {
                    String(Base64.getUrlDecoder().decode(padded), StandardCharsets.UTF_8)
                }.getOrNull()
                if (!decoded.isNullOrBlank()) return decoded
            }
            return ""
        }
        return rawHref
    }

    private fun isInternalBingUrl(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return true
        return host == "bing.com" || host.endsWith(".bing.com")
    }

    public companion object {
        public const val BASE_URL: String = "https://www.bing.com/search"
        public const val DEFAULT_WEIGHT: Double = 1.25
        private const val DESKTOP_INTEROP_UA: String =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0"
    }
}

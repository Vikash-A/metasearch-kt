package com.github.vikasha.metasearch.engines

import com.github.vikasha.metasearch.SafeSearch
import com.github.vikasha.metasearch.SearchCategory
import com.github.vikasha.metasearch.SearchRequest
import com.github.vikasha.metasearch.engine.EngineExecutionContext
import com.github.vikasha.metasearch.engine.RawEngineHit
import com.github.vikasha.metasearch.engine.SearchEngineAdapter
import com.github.vikasha.metasearch.http.HttpMethod
import com.github.vikasha.metasearch.http.HttpRequest
import com.github.vikasha.metasearch.http.MetaSearchException
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/**
 * Web search adapter for Brave Search's independent web index (`GET /search`).
 */
public class BraveSearchEngine(
    override val weight: Double = DEFAULT_WEIGHT
) : SearchEngineAdapter {

    override val id: String = "brave"
    override val displayName: String = "Brave Search"
    override val categories: Set<SearchCategory> = setOf(SearchCategory.GENERAL)
    override val supportsSiteFilter: Boolean = true

    override suspend fun search(
        request: SearchRequest,
        context: EngineExecutionContext
    ): List<RawEngineHit> {
        val effectiveQuery = context.buildSiteScopedQuery(request.query, request.siteFilters)
        val encodedQuery = URLEncoder.encode(effectiveQuery, "UTF-8").replace("+", "%20")
        val safeParam = when (request.safeSearch) {
            SafeSearch.OFF -> "off"
            SafeSearch.MODERATE -> "moderate"
            SafeSearch.STRICT -> "strict"
        }
        val url = "$BASE_URL?q=$encodedQuery&source=web&safesearch=$safeParam"
        val response = context.httpClient.execute(
            HttpRequest(
                url = url,
                method = HttpMethod.GET,
                headers = mapOf(
                    "User-Agent" to context.config.htmlFrontendPolicy.headerValue(),
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "${request.locale},en;q=0.8"
                ),
                readTimeoutMillis = request.perEngineTimeoutMillis.toInt()
            )
        )
        return parseHtml(response.body)
    }

    internal fun parseHtml(html: String): List<RawEngineHit> {
        val doc = Jsoup.parse(html, BASE_URL)
        val cards = doc.select("#results .snippet[data-type=web], #results div.snippet")
        if (cards.isEmpty()) {
            val lower = html.lowercase(Locale.ROOT)
            if ("pow-captcha" in lower ||
                "please verify you are a human" in lower ||
                "torproject.org/security-settings" in lower
            ) {
                throw MetaSearchException.EngineChallengeException("Brave Search served a human-verification challenge.")
            }
        }
        return cards.mapNotNull { card ->
            val anchor = card.select("a[href]").firstOrNull { a ->
                val href = a.attr("href")
                href.startsWith("https://") && !isInternalBraveHost(href)
            } ?: return@mapNotNull null

            val titleNode = card.selectFirst(".title, .snippet-title") ?: anchor
            val title = titleNode.text().trim()
            if (title.isEmpty()) return@mapNotNull null

            val snippet = card.selectFirst(".snippet-description, .snippet-content, p.description")
                ?.text()
                ?.trim()
                .orEmpty()
            RawEngineHit(
                title = title,
                url = anchor.attr("href").trim(),
                snippet = snippet
            )
        }
    }

    private fun isInternalBraveHost(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return true
        return host == "brave.com" || host.endsWith(".brave.com")
    }

    public companion object {
        public const val BASE_URL: String = "https://search.brave.com/search"
        public const val DEFAULT_WEIGHT: Double = 1.15
    }
}

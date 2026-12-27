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
import java.net.URLDecoder
import java.util.Locale

/**
 * Web search adapter targeting DuckDuckGo's non-JavaScript HTML endpoint (`POST /html/`).
 *
 * Uses form `POST` semantics (mirroring SearXNG's DuckDuckGo adapter), unwraps `uddg` redirect
 * URLs when present, and raises [MetaSearchException.EngineChallengeException] if a bot challenge
 * page is served so the circuit breaker backs off respectfully.
 */
public class DuckDuckGoHtmlEngine(
    override val weight: Double = DEFAULT_WEIGHT
) : SearchEngineAdapter {

    override val id: String = "duckduckgo"
    override val displayName: String = "DuckDuckGo"
    override val categories: Set<SearchCategory> = setOf(SearchCategory.GENERAL)
    override val supportsSiteFilter: Boolean = true

    override suspend fun search(
        request: SearchRequest,
        context: EngineExecutionContext
    ): List<RawEngineHit> {
        val effectiveQuery = context.buildSiteScopedQuery(request.query, request.siteFilters)
        val safeSearchParam = when (request.safeSearch) {
            SafeSearch.STRICT -> "1"
            SafeSearch.MODERATE -> "-1"
            SafeSearch.OFF -> "-2"
        }

        val response = context.httpClient.execute(
            HttpRequest(
                url = ENDPOINT_URL,
                method = HttpMethod.POST_FORM,
                headers = mapOf(
                    "User-Agent" to context.config.htmlFrontendPolicy.headerValue(),
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "${request.locale},en;q=0.8",
                    "Origin" to "https://html.duckduckgo.com",
                    "Referer" to ENDPOINT_URL
                ),
                formFields = mapOf(
                    "q" to effectiveQuery,
                    "b" to "",
                    "kl" to mapRegionCode(request.locale),
                    "kp" to safeSearchParam
                ),
                readTimeoutMillis = request.perEngineTimeoutMillis.toInt()
            )
        )

        return parseHtml(response.body)
    }

    internal fun parseHtml(html: String): List<RawEngineHit> {
        if (isChallengePage(html)) {
            throw MetaSearchException.EngineChallengeException("DuckDuckGo served a bot challenge.")
        }
        val doc = Jsoup.parse(html, ENDPOINT_URL)
        return doc.select(".result").mapNotNull { card ->
            if (card.hasClass("result--ad")) return@mapNotNull null
            val anchor = card.selectFirst("a.result__a") ?: return@mapNotNull null
            val title = anchor.text().trim()
            if (title.isEmpty()) return@mapNotNull null
            val targetUrl = unwrapRedirect(anchor.attr("href"))
            if (targetUrl.isEmpty()) return@mapNotNull null
            val snippet = card.selectFirst(".result__snippet")?.text()?.trim().orEmpty()
            RawEngineHit(title = title, url = targetUrl, snippet = snippet)
        }
    }

    internal fun isChallengePage(html: String): Boolean {
        val lower = html.lowercase(Locale.ROOT)
        return "anomaly-modal" in lower ||
            "cc=botnet" in lower ||
            "unfortunately, bots use duckduckgo" in lower
    }

    private fun unwrapRedirect(rawHref: String): String {
        val resolved = runCatching { URI(ENDPOINT_URL).resolve(rawHref) }.getOrNull() ?: return rawHref
        val host = resolved.host?.lowercase(Locale.ROOT)
        if (host !in DDG_HOSTS) return resolved.toString()
        val uddg = resolved.rawQuery.orEmpty()
            .split('&')
            .firstOrNull { it.startsWith("uddg=") }
            ?.substringAfter('=')
            ?: return ""
        return runCatching { URLDecoder.decode(uddg, "UTF-8") }.getOrDefault("")
    }

    private fun mapRegionCode(locale: String): String {
        val normalized = locale.replace('_', '-').lowercase(Locale.ROOT)
        return when {
            normalized.endsWith("-in") -> "in-en"
            normalized.endsWith("-gb") || normalized.endsWith("-uk") -> "uk-en"
            normalized.endsWith("-us") -> "us-en"
            else -> "wt-wt"
        }
    }

    public companion object {
        public const val ENDPOINT_URL: String = "https://html.duckduckgo.com/html/"
        public const val DEFAULT_WEIGHT: Double = 1.10
        private val DDG_HOSTS: Set<String> = setOf(
            "duckduckgo.com",
            "www.duckduckgo.com",
            "html.duckduckgo.com"
        )
    }
}

package com.github.vikasha.metasearch.engines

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
import java.util.Locale

/**
 * Web search adapter for Startpage (`POST /sp/search`), providing privacy-syndicated Google web
 * search results via server-rendered HTML.
 */
public class StartpageEngine(
    override val weight: Double = DEFAULT_WEIGHT
) : SearchEngineAdapter {

    override val id: String = "startpage"
    override val displayName: String = "Startpage"
    override val categories: Set<SearchCategory> = setOf(SearchCategory.GENERAL)
    override val supportsSiteFilter: Boolean = true

    override suspend fun search(
        request: SearchRequest,
        context: EngineExecutionContext
    ): List<RawEngineHit> {
        val effectiveQuery = context.buildSiteScopedQuery(request.query, request.siteFilters)
        val response = context.httpClient.execute(
            HttpRequest(
                url = ENDPOINT_URL,
                method = HttpMethod.POST_FORM,
                headers = mapOf(
                    "User-Agent" to context.config.htmlFrontendPolicy.headerValue(),
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "${request.locale},en;q=0.8",
                    "Origin" to "https://www.startpage.com",
                    "Referer" to "https://www.startpage.com/"
                ),
                formFields = mapOf(
                    "query" to effectiveQuery,
                    "cat" to "web",
                    "language" to "english"
                ),
                readTimeoutMillis = request.perEngineTimeoutMillis.toInt()
            )
        )
        if ("/sp/captcha" in response.finalUrl.lowercase(Locale.ROOT)) {
            throw MetaSearchException.EngineChallengeException("Startpage redirected to CAPTCHA.")
        }
        return parseHtml(response.body)
    }

    internal fun parseHtml(html: String): List<RawEngineHit> {
        val lower = html.lowercase(Locale.ROOT)
        if ("anubis_challenge" in lower ||
            ("/sp/captcha" in lower && "w-gl__result" !in lower && "result-link" !in lower)
        ) {
            throw MetaSearchException.EngineChallengeException("Startpage served a bot/CAPTCHA challenge.")
        }
        val doc = Jsoup.parse(html, ENDPOINT_URL)
        val cards = doc.select(".w-gl__result, div.result")
        return cards.mapNotNull { card ->
            val titleAnchor = card.selectFirst(
                "a.w-gl__result-title, a.result-title, a.result-link, h2 a, h3 a"
            ) ?: return@mapNotNull null
            val href = titleAnchor.attr("href").trim()
            if (href.isEmpty() || isInternalStartpageUrl(href)) return@mapNotNull null
            val titleElement = titleAnchor.selectFirst("h2, h3") ?: titleAnchor
            val title = titleElement.text().trim()
            if (title.isEmpty()) return@mapNotNull null
            val snippet = card.selectFirst("p.w-gl__description, p.result-description, .description")
                ?.text()
                ?.trim()
                .orEmpty()
            RawEngineHit(title = title, url = href, snippet = snippet)
        }
    }

    private fun isInternalStartpageUrl(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return true
        return host == "startpage.com" || host.endsWith(".startpage.com")
    }

    public companion object {
        public const val ENDPOINT_URL: String = "https://www.startpage.com/sp/search"
        public const val DEFAULT_WEIGHT: Double = 1.20
    }
}

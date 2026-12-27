package com.github.vikasha.metasearch.engines

import com.github.vikasha.metasearch.SearchCategory
import com.github.vikasha.metasearch.SearchRequest
import com.github.vikasha.metasearch.engine.EngineExecutionContext
import com.github.vikasha.metasearch.engine.RawEngineHit
import com.github.vikasha.metasearch.engine.SearchEngineAdapter
import com.github.vikasha.metasearch.http.HttpMethod
import com.github.vikasha.metasearch.http.HttpRequest
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URLEncoder

/**
 * Lightweight XML RSS web search adapter (`https://www.bing.com/search?format=rss`).
 *
 * Particularly reliable for `site:`-scoped domain searches without HTML DOM churn.
 */
public class BingRssEngine(
    override val weight: Double = DEFAULT_WEIGHT
) : SearchEngineAdapter {

    override val id: String = "bing_rss"
    override val displayName: String = "Bing RSS"
    override val categories: Set<SearchCategory> = setOf(SearchCategory.GENERAL)
    override val supportsSiteFilter: Boolean = true
    override val indexFamily: String = "bing"

    override suspend fun search(
        request: SearchRequest,
        context: EngineExecutionContext
    ): List<RawEngineHit> {
        val effectiveQuery = context.buildSiteScopedQuery(request.query, request.siteFilters)
        val encoded = URLEncoder.encode(effectiveQuery, "UTF-8").replace("+", "%20")
        val url = "https://www.bing.com/search?q=$encoded&format=rss"
        val response = context.httpClient.execute(
            HttpRequest(
                url = url,
                method = HttpMethod.GET,
                headers = mapOf(
                    "User-Agent" to context.config.applicationIdentity.headerValue(),
                    "Accept" to "application/rss+xml, application/xml;q=0.9, text/xml;q=0.8"
                ),
                readTimeoutMillis = request.perEngineTimeoutMillis.toInt()
            )
        )
        return parseRss(response.body)
    }

    internal fun parseRss(xml: String): List<RawEngineHit> {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        return doc.select("item").mapNotNull { item ->
            val title = item.selectFirst("title")?.text()?.trim().orEmpty()
            val link = item.selectFirst("link")?.text()?.trim().orEmpty()
            if (title.isEmpty() || link.isEmpty()) return@mapNotNull null
            val rawDescription = item.selectFirst("description")?.text().orEmpty()
            val snippet = Jsoup.parseBodyFragment(rawDescription).text().trim()
            val pubDate = item.selectFirst("pubDate")?.text()?.trim()?.takeIf(String::isNotEmpty)
            RawEngineHit(
                title = title,
                url = link,
                snippet = snippet,
                publishedAt = pubDate
            )
        }
    }

    public companion object {
        public const val DEFAULT_WEIGHT: Double = 0.95
    }
}

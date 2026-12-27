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
import java.util.Locale

/**
 * News and live-events adapter backed by Google News' public RSS feed (`news.google.com/rss/search`).
 */
public class GoogleNewsRssEngine(
    override val weight: Double = DEFAULT_WEIGHT
) : SearchEngineAdapter {

    override val id: String = "google_news"
    override val displayName: String = "Google News"
    override val categories: Set<SearchCategory> = setOf(SearchCategory.NEWS)
    override val supportsSiteFilter: Boolean = true

    override suspend fun search(
        request: SearchRequest,
        context: EngineExecutionContext
    ): List<RawEngineHit> {
        val effectiveQuery = context.buildSiteScopedQuery(request.query, request.siteFilters)
        val encoded = URLEncoder.encode(effectiveQuery, "UTF-8").replace("+", "%20")
        val (lang, country) = splitLocale(request.locale)
        val url =
            "https://news.google.com/rss/search?q=$encoded&hl=$lang-$country&gl=$country&ceid=$country:$lang"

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
            val rawTitle = item.selectFirst("title")?.text()?.trim().orEmpty()
            val link = item.selectFirst("link")?.text()?.trim().orEmpty()
            if (rawTitle.isEmpty() || link.isEmpty()) return@mapNotNull null

            val publisherName = item.selectFirst("source")?.text()?.trim().orEmpty()
            val descriptionHtml = item.selectFirst("description")?.text().orEmpty()
            val descriptionText = Jsoup.parseBodyFragment(descriptionHtml).text().trim()
            val snippet = when {
                descriptionText.isNotEmpty() && publisherName.isNotEmpty() &&
                    !descriptionText.contains(publisherName, ignoreCase = true) ->
                    "$publisherName — $descriptionText"
                descriptionText.isNotEmpty() -> descriptionText
                publisherName.isNotEmpty() -> "Published by $publisherName"
                else -> ""
            }
            val pubDate = item.selectFirst("pubDate")?.text()?.trim()?.takeIf(String::isNotEmpty)
            RawEngineHit(
                title = rawTitle,
                url = link,
                snippet = snippet,
                publishedAt = pubDate
            )
        }
    }

    private fun splitLocale(locale: String): Pair<String, String> {
        val parts = locale.replace('_', '-').split('-')
        val lang = parts.getOrNull(0)?.lowercase(Locale.ROOT)?.takeIf { it.length == 2 } ?: "en"
        val country = parts.getOrNull(1)?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 } ?: "US"
        return lang to country
    }

    public companion object {
        public const val DEFAULT_WEIGHT: Double = 1.05
    }
}

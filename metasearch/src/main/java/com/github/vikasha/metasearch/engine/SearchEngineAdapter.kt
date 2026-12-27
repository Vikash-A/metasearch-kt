package com.github.vikasha.metasearch.engine

import com.github.vikasha.metasearch.MetaSearchConfig
import com.github.vikasha.metasearch.SearchCategory
import com.github.vikasha.metasearch.SearchRequest
import com.github.vikasha.metasearch.http.MetaSearchHttpClient
import com.github.vikasha.metasearch.url.UrlCanonicalizer

/**
 * Unranked result emitted by a single [SearchEngineAdapter] prior to URL canonicalization and
 * Reciprocal Rank Fusion.
 */
public data class RawEngineHit(
    public val title: String,
    public val url: String,
    public val snippet: String,
    public val publishedAt: String? = null
)

/**
 * Execution context supplied to [SearchEngineAdapter.search].
 */
public class EngineExecutionContext(
    public val httpClient: MetaSearchHttpClient,
    public val config: MetaSearchConfig
) {
    /**
     * Builds a `site:`-scoped query string when [siteHosts] is non-empty and fits within
     * [SearchRequest.MAX_QUERY_LENGTH]; otherwise returns the trimmed base query.
     */
    public fun buildSiteScopedQuery(baseQuery: String, siteHosts: List<String>): String {
        val trimmed = baseQuery.trim()
        val normalizedHosts = siteHosts.mapNotNull(UrlCanonicalizer::normalizeSiteFilterHost).distinct()
        if (normalizedHosts.isEmpty()) return trimmed
        val clause = if (normalizedHosts.size == 1) {
            "site:${normalizedHosts.single()}"
        } else {
            normalizedHosts.joinToString(
                separator = " OR ",
                prefix = "(",
                postfix = ")"
            ) { "site:$it" }
        }
        val candidate = "$trimmed $clause"
        return if (candidate.length <= SearchRequest.MAX_QUERY_LENGTH) candidate else trimmed
    }
}

/**
 * Service Provider Interface (SPI) for individual search engine adapters.
 *
 * Implement this interface to plug custom public APIs, RSS feeds, or domain-specific search
 * providers into `MetaSearchClient`.
 */
public interface SearchEngineAdapter {
    /** Stable machine identifier (e.g. `"wikipedia"`, `"duckduckgo"`, `"brave"`). */
    public val id: String

    /** Human-readable provider name (e.g. `"Wikipedia"`, `"DuckDuckGo"`). */
    public val displayName: String

    /** Categories served by this engine. */
    public val categories: Set<SearchCategory>

    /** Whether the upstream query syntax honors `site:example.com` domain scoping. */
    public val supportsSiteFilter: Boolean
        get() = true

    /** Relative authority weight used during Reciprocal Rank Fusion (`> 0.0`). */
    public val weight: Double
        get() = 1.0

    /**
     * Identifier of the underlying search index family (defaults to [id]).
     *
     * Multiple adapters backed by the same upstream index (for example HTML and RSS views of the
     * same engine) share an [indexFamily] so Reciprocal Rank Fusion takes their best rank rather
     * than double-counting them as independent consensus votes.
     */
    public val indexFamily: String
        get() = id

    /**
     * Executes [request] against the upstream source and returns ordered [RawEngineHit]s.
     */
    public suspend fun search(
        request: SearchRequest,
        context: EngineExecutionContext
    ): List<RawEngineHit>
}

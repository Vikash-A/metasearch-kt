package com.github.vikasha.metasearch

/**
 * High-level search verticals used to route a [SearchRequest] to appropriate engine adapters.
 */
public enum class SearchCategory {
    /** Broad web search across HTML and RSS search engines. */
    GENERAL,

    /** Current events, headlines, and live updates. */
    NEWS,

    /** Reference and encyclopedic knowledge sources such as Wikipedia. */
    ENCYCLOPEDIA
}

/**
 * Content safety preference forwarded to engines that support safe-search filtering.
 */
public enum class SafeSearch {
    OFF,
    MODERATE,
    STRICT
}

/**
 * Immutable search query specification executed by [MetaSearchClient].
 *
 * @property query Natural-language or keyword search string (1..[MAX_QUERY_LENGTH] characters).
 * @property limit Maximum number of fused results to return (1..[MAX_LIMIT]).
 * @property categories Engine categories to query in parallel.
 * @property siteFilters Optional domain names or HTTPS URLs (e.g. `"espncricinfo.com"`) used to
 *   scope or boost trusted sources.
 * @property strictSiteFilter When `true` and [siteFilters] is non-empty, results outside
 *   [siteFilters] are excluded. When `false`, matching domains are boosted while keeping general
 *   discovery results.
 * @property locale BCP-47 language tag (e.g. `"en-US"`, `"hi-IN"`) used for language/region hints.
 * @property safeSearch Safe-search level passed to supporting upstream engines.
 * @property perEngineTimeoutMillis Maximum wall-clock budget allotted to each upstream engine call.
 */
public data class SearchRequest(
    public val query: String,
    public val limit: Int = DEFAULT_LIMIT,
    public val categories: Set<SearchCategory> = setOf(SearchCategory.GENERAL, SearchCategory.ENCYCLOPEDIA),
    public val siteFilters: List<String> = emptyList(),
    public val strictSiteFilter: Boolean = false,
    public val locale: String = DEFAULT_LOCALE,
    public val safeSearch: SafeSearch = SafeSearch.MODERATE,
    public val perEngineTimeoutMillis: Long = DEFAULT_ENGINE_TIMEOUT_MILLIS
) {
    init {
        require(query.isNotBlank()) { "SearchRequest.query must not be blank." }
        require(query.length <= MAX_QUERY_LENGTH) {
            "SearchRequest.query length (${query.length}) exceeds maximum ($MAX_QUERY_LENGTH)."
        }
        require(limit in 1..MAX_LIMIT) {
            "SearchRequest.limit ($limit) must be between 1 and $MAX_LIMIT."
        }
        require(categories.isNotEmpty()) { "SearchRequest.categories must not be empty." }
        require(perEngineTimeoutMillis > 0L) { "SearchRequest.perEngineTimeoutMillis must be positive." }
    }

    public companion object {
        public const val DEFAULT_LIMIT: Int = 5
        public const val MAX_LIMIT: Int = 20
        public const val MAX_QUERY_LENGTH: Int = 400
        public const val DEFAULT_LOCALE: String = "en-US"
        public const val DEFAULT_ENGINE_TIMEOUT_MILLIS: Long = 3_200L
    }
}

/**
 * A deduplicated, privacy-cleaned, consensus-ranked search result.
 *
 * @property title Cleaned document title.
 * @property url Validated public `https://` URL with tracking query parameters stripped.
 * @property canonicalUrl Normalized deduplication key derived from [url].
 * @property snippet Richest cleaned text excerpt across corroborating engines.
 * @property sources Ordered IDs of all engines that returned this result.
 * @property score Combined Reciprocal Rank Fusion + lexical + domain affinity score.
 * @property matchedSiteFilter `true` if [url] belongs to one of [SearchRequest.siteFilters].
 * @property publishedAt Optional publication timestamp string reported by an upstream feed/API.
 */
public data class SearchHit(
    public val title: String,
    public val url: String,
    public val canonicalUrl: String,
    public val snippet: String,
    public val sources: List<String>,
    public val score: Double,
    public val matchedSiteFilter: Boolean = false,
    public val publishedAt: String? = null
)

/**
 * Structured reason explaining why an individual upstream engine did not contribute results.
 */
public enum class FailureReason {
    TIMEOUT,
    RATE_LIMITED,
    CHALLENGE_DETECTED,
    HTTP_ERROR,
    NETWORK_ERROR,
    PARSE_ERROR,
    CIRCUIT_OPEN
}

/**
 * Diagnostic record for an engine that failed or was skipped during a [SearchRequest].
 */
public data class EngineFailure(
    public val engineId: String,
    public val reason: FailureReason,
    public val message: String
)

/**
 * Aggregated outcome of a parallel metasearch execution.
 */
public data class SearchResponse(
    public val query: String,
    public val results: List<SearchHit>,
    public val respondingEngines: List<String>,
    public val failedEngines: List<EngineFailure>,
    public val elapsedMillis: Long
)

/**
 * Snapshot of an upstream engine's circuit-breaker health state.
 */
public data class EngineHealth(
    public val engineId: String,
    public val isAvailable: Boolean,
    public val consecutiveFailures: Int,
    public val cooldownUntilEpochMillis: Long?,
    public val lastFailureReason: FailureReason?
)

/**
 * User-Agent identification policy governing outbound HTTP requests.
 *
 * Open-source public APIs such as Wikimedia explicitly require client identification via
 * [IdentifyApplication], whereas HTML search frontends may require standard browser headers via
 * [BrowserInterop].
 */
public sealed interface UserAgentPolicy {
    public fun headerValue(): String

    /**
     * RFC 9110 / Wikimedia-compliant descriptive application User-Agent.
     */
    public data class IdentifyApplication(
        public val appName: String,
        public val appVersion: String,
        public val contactUrlOrEmail: String
    ) : UserAgentPolicy {
        init {
            require(appName.isNotBlank()) { "appName must not be blank." }
            require(appVersion.isNotBlank()) { "appVersion must not be blank." }
            require(contactUrlOrEmail.isNotBlank()) { "contactUrlOrEmail must not be blank." }
        }

        override fun headerValue(): String =
            "$appName/$appVersion ($contactUrlOrEmail) metasearch-kt/$LIBRARY_VERSION"
    }

    /**
     * Browser-interoperable User-Agent for HTML search frontends.
     */
    public data class BrowserInterop(
        public val userAgent: String = DEFAULT_BROWSER_USER_AGENT
    ) : UserAgentPolicy {
        init {
            require(userAgent.isNotBlank()) { "userAgent must not be blank." }
        }

        override fun headerValue(): String = userAgent
    }

    public companion object {
        public const val LIBRARY_VERSION: String = "0.1.0"
        public const val DEFAULT_BROWSER_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}

/**
 * Runtime configuration for [MetaSearchClient].
 */
public data class MetaSearchConfig(
    public val applicationIdentity: UserAgentPolicy.IdentifyApplication =
        UserAgentPolicy.IdentifyApplication(
            appName = "MetaSearchKtClient",
            appVersion = UserAgentPolicy.LIBRARY_VERSION,
            contactUrlOrEmail = "https://github.com/vikash-a/metasearch-kt"
        ),
    public val htmlFrontendPolicy: UserAgentPolicy = UserAgentPolicy.BrowserInterop(),
    public val maxConcurrentEngines: Int = 5,
    public val rrfConstantK: Int = 60,
    public val defaultCooldownMillis: Long = 300_000L,
    public val maxCooldownMillis: Long = 1_800_000L
) {
    init {
        require(maxConcurrentEngines >= 1) { "maxConcurrentEngines must be >= 1." }
        require(rrfConstantK >= 1) { "rrfConstantK must be >= 1." }
        require(defaultCooldownMillis >= 0L) { "defaultCooldownMillis must be >= 0." }
        require(maxCooldownMillis >= defaultCooldownMillis) {
            "maxCooldownMillis must be >= defaultCooldownMillis."
        }
    }
}

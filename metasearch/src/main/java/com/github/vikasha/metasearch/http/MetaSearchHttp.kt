package com.github.vikasha.metasearch.http

/**
 * HTTP methods supported by [MetaSearchHttpClient].
 */
public enum class HttpMethod {
    GET,
    POST_FORM
}

/**
 * Outbound HTTP request descriptor passed to [MetaSearchHttpClient].
 */
public data class HttpRequest(
    public val url: String,
    public val method: HttpMethod = HttpMethod.GET,
    public val headers: Map<String, String> = emptyMap(),
    public val formFields: Map<String, String> = emptyMap(),
    public val connectTimeoutMillis: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    public val readTimeoutMillis: Int = DEFAULT_READ_TIMEOUT_MS,
    public val maxBodyBytes: Int = DEFAULT_MAX_BODY_BYTES
) {
    public companion object {
        public const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 2_500
        public const val DEFAULT_READ_TIMEOUT_MS: Int = 3_000
        public const val DEFAULT_MAX_BODY_BYTES: Int = 1_572_864 // 1.5 MiB
    }
}

/**
 * Decoded HTTP response returned by [MetaSearchHttpClient].
 */
public data class HttpResponse(
    public val statusCode: Int,
    public val body: String,
    public val headers: Map<String, List<String>> = emptyMap(),
    public val finalUrl: String = ""
) {
    /**
     * Looks up the first value of an HTTP header case-insensitively.
     */
    public fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value
            ?.firstOrNull()

    /**
     * Parses a numeric `Retry-After` delta-seconds header (RFC 9110 §10.2.3) into milliseconds.
     */
    public fun retryAfterMillis(): Long? {
        val raw = header("Retry-After")?.trim() ?: return null
        val seconds = raw.toLongOrNull() ?: return null
        return if (seconds >= 0L) seconds * 1_000L else null
    }
}

/**
 * Pluggable HTTP transport SPI so consumers can use the built-in [UrlConnectionHttpClient] or
 * bridge to OkHttp / Ktor.
 */
public fun interface MetaSearchHttpClient {
    public suspend fun execute(request: HttpRequest): HttpResponse
}

/**
 * Base exception hierarchy for transport and upstream engine failures.
 */
public sealed class MetaSearchException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause) {

    /** Network I/O failure (DNS, socket timeout, offline connectivity, TLS error). */
    public class NetworkException(
        message: String,
        cause: Throwable? = null
    ) : MetaSearchException(message, cause)

    /** Upstream responded with HTTP 429 or explicit rate-limit signal. */
    public class RateLimitException(
        message: String,
        public val retryAfterMillis: Long? = null
    ) : MetaSearchException(message)

    /** Upstream returned a CAPTCHA, anomaly modal, or proof-of-work bot challenge. */
    public class EngineChallengeException(
        message: String
    ) : MetaSearchException(message)

    /** Upstream returned a non-2xx HTTP status code. */
    public class HttpStatusException(
        public val statusCode: Int,
        message: String
    ) : MetaSearchException(message)

    /** Upstream payload could not be parsed as expected HTML/JSON/XML. */
    public class ParseException(
        message: String,
        cause: Throwable? = null
    ) : MetaSearchException(message, cause)
}

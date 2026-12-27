package com.github.vikasha.metasearch.url

import java.net.URI
import java.util.Locale

/**
 * Privacy-preserving, SSRF-safe URL sanitizer and canonicalization utility.
 *
 * Enforces standard-port (`443`) `https://` URLs, blocks loopback/private/link-local targets,
 * strips common advertising/analytics tracking query parameters, and produces deterministic
 * deduplication keys across search engines.
 */
public object UrlCanonicalizer {

    private val TRACKING_PARAM_EXACT: Set<String> = setOf(
        "fbclid", "gclid", "dclid", "msclkid", "twclid", "igshid", "yclid",
        "mc_cid", "mc_eid", "_hsenc", "_hsmi", "mkt_tok", "oly_anon_id",
        "oly_enc_id", "vero_id", "ref_src", "ref_url", "spm", "si"
    )

    private val TRACKING_PARAM_PREFIXES: List<String> = listOf(
        "utm_"
    )

    /**
     * Validates that [rawUrl] is a safe public `https://` URL and strips known tracking query
     * parameters and fragments. Returns `null` if the URL is malformed, non-HTTPS, uses a
     * non-standard port, embeds credentials, or points to a private/local network host.
     */
    public fun sanitizePublicHttpsUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.any(Char::isISOControl)) return null
        val uri = runCatching { URI(trimmed).normalize() }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.rawUserInfo != null) return null
        if (uri.port !in listOf(-1, 443)) return null

        val rawHost = uri.host?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (!isPublicHost(rawHost)) return null

        val cleanedQuery = stripTrackingQuery(uri.rawQuery)
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        return buildString {
            append("https://")
            append(rawHost)
            append(path)
            if (!cleanedQuery.isNullOrEmpty()) {
                append('?')
                append(cleanedQuery)
            }
        }
    }

    /**
     * Produces a canonical deduplication key from a previously sanitized URL by removing a leading
     * `www.` host prefix and normalizing trailing slashes.
     */
    public fun canonicalKey(sanitizedUrl: String): String {
        val uri = runCatching { URI(sanitizedUrl) }.getOrNull() ?: return sanitizedUrl
        val host = (uri.host ?: "").lowercase(Locale.ROOT).removePrefix("www.")
        val rawPath = uri.rawPath.orEmpty()
        val normalizedPath = if (rawPath.length > 1) rawPath.trimEnd('/') else ""
        val query = uri.rawQuery?.takeIf { it.isNotEmpty() }
        return buildString {
            append(host)
            append(normalizedPath)
            if (query != null) {
                append('?')
                append(query)
            }
        }
    }

    /**
     * Extracts a clean domain filter token from a bare hostname or HTTPS URL (e.g.
     * `"https://www.amazon.in/"` -> `"amazon.in"`). Returns `null` if invalid or private.
     */
    public fun normalizeSiteFilterHost(hostOrUrl: String): String? {
        val trimmed = hostOrUrl.trim()
        if (trimmed.isEmpty()) return null
        val candidateHost = if ("://" in trimmed) {
            runCatching { URI(trimmed).host }.getOrNull()
        } else {
            trimmed.substringBefore('/').substringBefore(':')
        }?.trim()?.lowercase(Locale.ROOT)?.removePrefix("www.")?.trim('.') ?: return null

        return candidateHost.takeIf { isPublicHost(it) && '.' in it }
    }

    /**
     * Returns `true` if [url] belongs to any of [normalizedFilterHosts] or their subdomains.
     */
    public fun matchesHostFilter(url: String, normalizedFilterHosts: Collection<String>): Boolean {
        if (normalizedFilterHosts.isEmpty()) return false
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }
            .getOrNull() ?: return false
        return normalizedFilterHosts.any { filterHost ->
            val cleanFilter = filterHost.lowercase(Locale.ROOT).removePrefix("www.")
            host == cleanFilter || host.endsWith(".$cleanFilter")
        }
    }

    internal fun isPublicHost(host: String): Boolean {
        if (host.isBlank()) return false
        val unwrapped = host.removeSurrounding("[", "]")
        if (unwrapped == "localhost" ||
            unwrapped.endsWith(".localhost") ||
            unwrapped.endsWith(".local") ||
            unwrapped.endsWith(".internal") ||
            unwrapped == "0.0.0.0" ||
            unwrapped == "::1" ||
            unwrapped == "0:0:0:0:0:0:0:1"
        ) {
            return false
        }
        // IPv6 Unique Local (fc00::/7) & Link-Local (fe80::/10)
        if (':' in unwrapped) {
            val lower = unwrapped.lowercase(Locale.ROOT)
            return !(
                lower.startsWith("fc") || lower.startsWith("fd") ||
                    lower.startsWith("fe8") || lower.startsWith("fe9") ||
                    lower.startsWith("fea") || lower.startsWith("feb")
                )
        }
        // IPv4 literal check
        val ipv4Parts = unwrapped.split('.')
        if (ipv4Parts.size == 4 && ipv4Parts.all { it.toIntOrNull() in 0..255 }) {
            val o1 = ipv4Parts[0].toInt()
            val o2 = ipv4Parts[1].toInt()
            if (o1 == 10 || o1 == 127 || o1 == 0) return false
            if (o1 == 169 && o2 == 254) return false
            if (o1 == 192 && o2 == 168) return false
            if (o1 == 172 && o2 in 16..31) return false
            if (o1 == 100 && o2 in 64..127) return false // CGNAT RFC 6598
        }
        return '.' in unwrapped
    }

    private fun stripTrackingQuery(rawQuery: String?): String? {
        if (rawQuery.isNullOrBlank()) return null
        val kept = rawQuery.split('&').filter { pair ->
            if (pair.isBlank()) return@filter false
            val key = pair.substringBefore('=').lowercase(Locale.ROOT)
            key !in TRACKING_PARAM_EXACT &&
                TRACKING_PARAM_PREFIXES.none { prefix -> key.startsWith(prefix) }
        }
        return kept.takeIf { it.isNotEmpty() }?.joinToString("&")
    }
}

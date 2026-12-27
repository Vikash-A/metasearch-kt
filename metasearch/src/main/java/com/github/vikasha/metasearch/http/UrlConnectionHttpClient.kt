package com.github.vikasha.metasearch.http

import com.github.vikasha.metasearch.url.UrlCanonicalizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

/**
 * Default [MetaSearchHttpClient] backed by Android/JDK [HttpURLConnection].
 *
 * Security & reliability guarantees:
 * - Enforces public `https://` targets and validates every redirect hop against SSRF.
 * - Transparently decompresses `gzip` and `deflate` streams.
 * - Caps response body reads to [HttpRequest.maxBodyBytes] to prevent memory exhaustion.
 * - Maps HTTP `429` into [MetaSearchException.RateLimitException] with parsed `Retry-After`.
 */
public class UrlConnectionHttpClient(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxRedirects: Int = DEFAULT_MAX_REDIRECTS
) : MetaSearchHttpClient {

    override suspend fun execute(request: HttpRequest): HttpResponse = withContext(ioDispatcher) {
        var currentUrl = UrlCanonicalizer.sanitizePublicHttpsUrl(request.url)
            ?: throw MetaSearchException.HttpStatusException(400, "Disallowed or non-HTTPS URL: ${request.url}")
        var currentMethod = request.method
        var formFields = request.formFields
        var redirects = 0

        while (true) {
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = request.connectTimeoutMillis
                readTimeout = request.readTimeoutMillis
                requestMethod = when (currentMethod) {
                    HttpMethod.GET -> "GET"
                    HttpMethod.POST_FORM -> "POST"
                }
                setRequestProperty("Accept-Encoding", "gzip, deflate")
                request.headers.forEach { (key, value) ->
                    setRequestProperty(key, value)
                }
            }

            try {
                if (currentMethod == HttpMethod.POST_FORM) {
                    val encodedBody = encodeFormFields(formFields)
                    connection.doOutput = true
                    connection.setRequestProperty(
                        "Content-Type",
                        "application/x-www-form-urlencoded; charset=UTF-8"
                    )
                    connection.outputStream.use { out ->
                        out.write(encodedBody.toByteArray(StandardCharsets.UTF_8))
                    }
                }

                val status = connection.responseCode
                val responseHeaders = connection.headerFields
                    ?.filterKeys { it != null }
                    ?.mapKeys { it.key!! }
                    .orEmpty()

                if (status in REDIRECT_CODES) {
                    if (redirects >= maxRedirects) {
                        throw MetaSearchException.HttpStatusException(status, "Too many redirects from $currentUrl")
                    }
                    val location = responseHeaders.entries
                        .firstOrNull { it.key.equals("Location", ignoreCase = true) }
                        ?.value?.firstOrNull()
                        ?: throw MetaSearchException.HttpStatusException(status, "Redirect missing Location header")
                    val resolved = runCatching { URI(currentUrl).resolve(location).toString() }.getOrNull()
                        ?: throw MetaSearchException.HttpStatusException(status, "Invalid redirect target")
                    currentUrl = UrlCanonicalizer.sanitizePublicHttpsUrl(resolved)
                        ?: throw MetaSearchException.HttpStatusException(status, "Blocked unsafe redirect target")
                    if (status != 307 && status != 308 && currentMethod == HttpMethod.POST_FORM) {
                        currentMethod = HttpMethod.GET
                        formFields = emptyMap()
                    }
                    redirects++
                    continue
                }

                val rawStream = if (status in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }
                val body = rawStream?.use { stream ->
                    val decoded = wrapDecodedStream(stream, connection.contentEncoding)
                    readBoundedUtf8(decoded, request.maxBodyBytes)
                }.orEmpty()

                val response = HttpResponse(
                    statusCode = status,
                    body = body,
                    headers = responseHeaders,
                    finalUrl = currentUrl
                )

                if (status == 429) {
                    throw MetaSearchException.RateLimitException(
                        message = "HTTP 429 Too Many Requests from $currentUrl",
                        retryAfterMillis = response.retryAfterMillis()
                    )
                }
                if (status !in 200..299) {
                    throw MetaSearchException.HttpStatusException(
                        statusCode = status,
                        message = "HTTP $status from $currentUrl"
                    )
                }
                return@withContext response
            } catch (error: MetaSearchException) {
                throw error
            } catch (error: IOException) {
                throw MetaSearchException.NetworkException(
                    message = "Network error communicating with $currentUrl: ${error.message}",
                    cause = error
                )
            } finally {
                connection.disconnect()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private fun wrapDecodedStream(stream: InputStream, encoding: String?): InputStream =
        when (encoding?.lowercase(Locale.ROOT)?.trim()) {
            "gzip", "x-gzip" -> GZIPInputStream(stream)
            "deflate" -> InflaterInputStream(stream)
            else -> stream
        }

    private fun readBoundedUtf8(stream: InputStream, maxBytes: Int): String {
        val buffer = ByteArray(8_192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buffer.size, maxBytes - total)
            val read = stream.read(buffer, 0, toRead)
            if (read == -1) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun encodeFormFields(fields: Map<String, String>): String =
        fields.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }

    public companion object {
        public const val DEFAULT_MAX_REDIRECTS: Int = 3
        private val REDIRECT_CODES: Set<Int> = setOf(301, 302, 303, 307, 308)
    }
}

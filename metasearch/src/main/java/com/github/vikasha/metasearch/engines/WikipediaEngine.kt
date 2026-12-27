package com.github.vikasha.metasearch.engines

import com.github.vikasha.metasearch.SearchCategory
import com.github.vikasha.metasearch.SearchRequest
import com.github.vikasha.metasearch.engine.EngineExecutionContext
import com.github.vikasha.metasearch.engine.RawEngineHit
import com.github.vikasha.metasearch.engine.SearchEngineAdapter
import com.github.vikasha.metasearch.http.HttpMethod
import com.github.vikasha.metasearch.http.HttpRequest
import com.github.vikasha.metasearch.http.MetaSearchException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.Locale

/**
 * Encyclopedic search adapter backed by the official Wikimedia / MediaWiki Action JSON API.
 *
 * Complies strictly with the Wikimedia User-Agent Policy by sending both `User-Agent` and
 * `Api-User-Agent` from [com.github.vikasha.metasearch.MetaSearchConfig.applicationIdentity].
 * Distills conversational question prefixes (e.g. `"why are"`, `"what is"`) so natural-language
 * questions match relevant reference articles rather than unrelated pop-culture titles.
 */
public class WikipediaEngine(
    override val weight: Double = DEFAULT_WEIGHT
) : SearchEngineAdapter {

    override val id: String = "wikipedia"
    override val displayName: String = "Wikipedia"
    override val categories: Set<SearchCategory> =
        setOf(SearchCategory.ENCYCLOPEDIA, SearchCategory.GENERAL)
    override val supportsSiteFilter: Boolean = false

    private val json: Json = Json { ignoreUnknownKeys = true }

    override suspend fun search(
        request: SearchRequest,
        context: EngineExecutionContext
    ): List<RawEngineHit> {
        val lang = extractLanguageSubtag(request.locale)
        val distilledQuery = distillSearchTerms(request.query)
        val encodedQuery = URLEncoder.encode(distilledQuery, "UTF-8").replace("+", "%20")
        val limit = (request.limit + 2).coerceIn(1, 10)
        val endpoint =
            "https://$lang.wikipedia.org/w/api.php?action=query&list=search" +
                "&srsearch=$encodedQuery&srlimit=$limit&srprop=snippet%7Ctimestamp&utf8=1&format=json"

        val ua = context.config.applicationIdentity.headerValue()
        val response = context.httpClient.execute(
            HttpRequest(
                url = endpoint,
                method = HttpMethod.GET,
                headers = mapOf(
                    "User-Agent" to ua,
                    "Api-User-Agent" to ua,
                    "Accept" to "application/json"
                ),
                readTimeoutMillis = request.perEngineTimeoutMillis.toInt()
            )
        )

        val root = try {
            json.parseToJsonElement(response.body) as? JsonObject
                ?: throw MetaSearchException.ParseException("Wikipedia payload is not a JSON object.")
        } catch (error: MetaSearchException) {
            throw error
        } catch (error: Exception) {
            throw MetaSearchException.ParseException("Invalid JSON from Wikipedia API.", error)
        }

        val items = root["query"]?.jsonObject?.get("search")?.jsonArray ?: return emptyList()
        val requiredTerms = meaningfulRoots(distilledQuery)
        val minOverlap = when {
            requiredTerms.size <= 1 -> 1
            requiredTerms.size == 2 -> 1
            else -> 2
        }

        return items.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val title = obj["title"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (title.isEmpty()) return@mapNotNull null
            val rawSnippetHtml = obj["snippet"]?.jsonPrimitive?.content.orEmpty()
            val cleanSnippet = Jsoup.parseBodyFragment(rawSnippetHtml).text().trim()
            if (requiredTerms.isNotEmpty()) {
                val combinedRoots = meaningfulRoots("$title $cleanSnippet").toSet()
                val overlap = requiredTerms.count { it in combinedRoots }
                if (overlap < minOverlap) return@mapNotNull null
            }
            val timestamp = obj["timestamp"]?.jsonPrimitive?.content?.trim()
            val articleSlug = URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
                .replace("%2F", "/")
                .replace("%3A", ":")
            RawEngineHit(
                title = title,
                url = "https://$lang.wikipedia.org/wiki/$articleSlug",
                snippet = cleanSnippet,
                publishedAt = timestamp
            )
        }.take(request.limit)
    }

    internal fun distillSearchTerms(rawQuery: String): String {
        val tokens = WORD_REGEX.findAll(rawQuery).map { it.value }.toList()
        if (tokens.size <= 2) return rawQuery.trim()
        val filtered = tokens.filter { it.lowercase(Locale.ROOT) !in QUESTION_STOP_WORDS }
        return if (filtered.isNotEmpty()) filtered.joinToString(" ") else rawQuery.trim()
    }

    private fun meaningfulRoots(text: String): List<String> =
        WORD_REGEX.findAll(text.lowercase(Locale.ROOT))
            .map { it.value }
            .filter { it.length >= 3 && it !in QUESTION_STOP_WORDS }
            .map { token ->
                when {
                    token.length >= 6 && token.endsWith("er") -> token.dropLast(2)
                    token.length >= 5 && token.endsWith("s") && !token.endsWith("ss") -> token.dropLast(1)
                    else -> token
                }
            }
            .distinct()
            .toList()

    private fun extractLanguageSubtag(locale: String): String {
        val primary = locale.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
        return if (primary.length in 2..3 && primary.all { it in 'a'..'z' }) primary else "en"
    }

    public companion object {
        public const val DEFAULT_WEIGHT: Double = 1.05
        private val WORD_REGEX: Regex = Regex("[\\p{L}\\p{N}]+")
        private val QUESTION_STOP_WORDS: Set<String> = setOf(
            "a", "an", "and", "are", "as", "at", "be", "can", "could", "did", "do", "does",
            "explain", "for", "from", "how", "in", "is", "it", "of", "on", "or", "please",
            "tell", "the", "to", "was", "were", "what", "when", "where", "which", "who", "why"
        )
    }
}

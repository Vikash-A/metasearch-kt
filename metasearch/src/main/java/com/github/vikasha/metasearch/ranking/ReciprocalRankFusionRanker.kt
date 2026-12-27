package com.github.vikasha.metasearch.ranking

import com.github.vikasha.metasearch.SearchHit
import com.github.vikasha.metasearch.engine.RawEngineHit
import com.github.vikasha.metasearch.url.UrlCanonicalizer
import java.util.Locale

/**
 * Input batch of raw results emitted by one engine run.
 */
public data class EngineResultBatch(
    public val engineId: String,
    public val engineWeight: Double,
    public val hits: List<RawEngineHit>,
    public val indexFamily: String = engineId
)

/**
 * Merges, deduplicates, and ranks multi-engine search hits using Reciprocal Rank Fusion (RRF),
 * stem-normalized lexical coverage, and trusted site-filter affinity.
 *
 * For each unique canonical URL $u$ returned across independent index families $F$:
 * $$\text{score}(u) = \sum_{f \in F} \max_{e \in f} \frac{w_e}{k + \text{rank}_e(u)} + \text{lexicalScore}(u) + \text{siteBonus}(u)$$
 */
public class ReciprocalRankFusionRanker(
    private val rrfConstantK: Int = 60
) {
    private data class Accumulator(
        val canonicalUrl: String,
        var bestUrl: String,
        var bestTitle: String,
        var bestSnippet: String,
        var publishedAt: String?,
        val familyContributions: LinkedHashMap<String, Double> = linkedMapOf(),
        val sources: LinkedHashSet<String> = linkedSetOf()
    ) {
        val rrfScore: Double
            get() = familyContributions.values.sum()
    }

    public fun fuseAndRank(
        query: String,
        batches: List<EngineResultBatch>,
        siteFilters: List<String> = emptyList(),
        strictSiteFilter: Boolean = false,
        limit: Int = 5
    ): List<SearchHit> {
        val normalizedSites = siteFilters.mapNotNull(UrlCanonicalizer::normalizeSiteFilterHost).distinct()
        val accumulators = LinkedHashMap<String, Accumulator>()

        for (batch in batches) {
            var rankWithinEngine = 0
            val seenInBatch = HashSet<String>()
            for (raw in batch.hits) {
                val sanitizedUrl = UrlCanonicalizer.sanitizePublicHttpsUrl(raw.url) ?: continue
                val cleanTitle = normalizeText(raw.title, MAX_TITLE_CHARS)
                if (cleanTitle.isEmpty()) continue
                val canonicalKey = UrlCanonicalizer.canonicalKey(sanitizedUrl)
                if (!seenInBatch.add(canonicalKey)) continue
                rankWithinEngine++

                val cleanSnippet = normalizeText(raw.snippet, MAX_SNIPPET_CHARS)
                val rrfContribution = batch.engineWeight / (rrfConstantK + rankWithinEngine).toDouble()

                val acc = accumulators.getOrPut(canonicalKey) {
                    Accumulator(
                        canonicalUrl = canonicalKey,
                        bestUrl = sanitizedUrl,
                        bestTitle = cleanTitle,
                        bestSnippet = cleanSnippet,
                        publishedAt = raw.publishedAt?.trim()?.takeIf(String::isNotEmpty)
                    )
                }
                val prevFamilyBest = acc.familyContributions[batch.indexFamily] ?: 0.0
                if (rrfContribution > prevFamilyBest) {
                    acc.familyContributions[batch.indexFamily] = rrfContribution
                }
                acc.sources.add(batch.engineId)
                if (cleanSnippet.length > acc.bestSnippet.length) {
                    acc.bestSnippet = cleanSnippet
                }
                if (cleanTitle.length > acc.bestTitle.length && acc.bestTitle.length < 24) {
                    acc.bestTitle = cleanTitle
                }
                if (acc.publishedAt == null && !raw.publishedAt.isNullOrBlank()) {
                    acc.publishedAt = raw.publishedAt.trim()
                }
            }
        }

        val queryStems = queryStems(query)

        return accumulators.values
            .mapNotNull { acc ->
                val matchedSite = UrlCanonicalizer.matchesHostFilter(acc.bestUrl, normalizedSites)
                if (strictSiteFilter && normalizedSites.isNotEmpty() && !matchedSite) {
                    return@mapNotNull null
                }
                val lexicalBonus = computeLexicalBonus(queryStems, acc.bestTitle, acc.bestSnippet)
                val siteBonus = if (matchedSite) SITE_FILTER_BONUS else 0.0
                val totalScore = acc.rrfScore + lexicalBonus + siteBonus
                SearchHit(
                    title = acc.bestTitle,
                    url = acc.bestUrl,
                    canonicalUrl = acc.canonicalUrl,
                    snippet = acc.bestSnippet,
                    sources = acc.sources.toList(),
                    score = totalScore,
                    matchedSiteFilter = matchedSite,
                    publishedAt = acc.publishedAt
                )
            }
            .sortedByDescending(SearchHit::score)
            .take(limit)
    }

    private fun computeLexicalBonus(
        queryStems: List<String>,
        title: String,
        snippet: String
    ): Double {
        if (queryStems.isEmpty()) return 0.0
        val titleStems = tokenStems(title)
        val snippetStems = tokenStems(snippet)
        val combinedStems = titleStems + snippetStems
        val titleHits = queryStems.count { it in titleStems }
        val combinedHits = queryStems.count { it in combinedStems }
        val titleRatio = titleHits.toDouble() / queryStems.size.toDouble()
        val coverageRatio = combinedHits.toDouble() / queryStems.size.toDouble()
        return titleRatio * 0.022 + coverageRatio * 0.018
    }

    private fun queryStems(query: String): List<String> =
        tokenize(query)
            .filter { it.length >= MIN_TERM_LENGTH && it !in STOP_WORDS }
            .map(::lightStem)
            .distinct()
            .toList()

    private fun tokenStems(text: String): Set<String> =
        tokenize(text).map(::lightStem).toSet()

    private fun tokenize(text: String): Sequence<String> =
        TOKEN_REGEX.findAll(text.lowercase(Locale.ROOT)).map { it.value }

    private fun lightStem(token: String): String {
        if (token.length < 5) return token
        return when {
            token.endsWith("ing") && token.length >= 6 -> token.dropLast(3)
            token.endsWith("est") && token.length >= 6 -> token.dropLast(3)
            token.endsWith("ies") -> token.dropLast(3) + "y"
            token.endsWith("er") && token.length >= 6 -> token.dropLast(2)
            token.endsWith("ed") && token.length >= 6 -> token.dropLast(2)
            token.endsWith("ly") && token.length >= 6 -> token.dropLast(2)
            token.endsWith("es") -> token.dropLast(2)
            token.endsWith("s") && !token.endsWith("ss") -> token.dropLast(1)
            else -> token
        }
    }

    private fun normalizeText(raw: String, maxChars: Int): String =
        raw.replace(WHITESPACE_REGEX, " ")
            .filter { !it.isISOControl() }
            .trim()
            .take(maxChars)

    private companion object {
        const val MAX_TITLE_CHARS: Int = 200
        const val MAX_SNIPPET_CHARS: Int = 500
        const val MIN_TERM_LENGTH: Int = 3
        const val SITE_FILTER_BONUS: Double = 0.035
        val TOKEN_REGEX: Regex = Regex("[\\p{L}\\p{N}]+")
        val WHITESPACE_REGEX: Regex = Regex("\\s+")
        val STOP_WORDS: Set<String> = setOf(
            "a", "an", "and", "are", "as", "at", "be", "by", "for", "from", "how", "in",
            "into", "is", "it", "latest", "now", "of", "on", "online", "or", "please",
            "search", "the", "this", "to", "today", "web", "what", "when", "where",
            "which", "who", "why", "with"
        )
    }
}

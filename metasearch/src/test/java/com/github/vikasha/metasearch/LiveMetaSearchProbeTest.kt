package com.github.vikasha.metasearch

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in live network verification suite (`-PmetasearchLive=true`) exercising the full fused
 * [MetaSearchClient] across diverse real-world queries.
 */
class LiveMetaSearchProbeTest {

    @Test
    fun `verifies live multi-engine consensus and answer quality`() = runBlocking {
        assumeTrue(
            "Enable with -PmetasearchLive=true",
            System.getProperty("metasearch.live") == "true"
        )

        val client = MetaSearchClient.create(
            config = MetaSearchConfig(
                applicationIdentity = UserAgentPolicy.IdentifyApplication(
                    appName = "MetaSearchKtLiveVerify",
                    appVersion = "0.1.0",
                    contactUrlOrEmail = "https://github.com/vikash-a/metasearch-kt"
                )
            )
        )

        val queries = listOf(
            SearchRequest(
                query = "why are days shorter in winter",
                limit = 5,
                categories = setOf(SearchCategory.GENERAL, SearchCategory.ENCYCLOPEDIA),
                perEngineTimeoutMillis = 5_000L
            ),
            SearchRequest(
                query = "India cricket match news",
                limit = 5,
                categories = setOf(SearchCategory.GENERAL, SearchCategory.NEWS),
                siteFilters = listOf("espncricinfo.com"),
                perEngineTimeoutMillis = 5_000L
            )
        )

        for (request in queries) {
            val response = client.search(request)
            println(
                "LIVE_QUERY='${request.query}' responding=${response.respondingEngines} " +
                    "elapsedMs=${response.elapsedMillis} failed=${response.failedEngines.map { it.engineId to it.reason }}"
            )
            response.results.forEachIndexed { idx, hit ->
                println("  #${idx + 1} [${hit.sources.joinToString(",")}] ${hit.title} -> ${hit.url}")
                println("     snippet=${hit.snippet.take(150)}")
            }
            assertTrue("Expected live results for '${request.query}'", response.results.isNotEmpty())
            assertTrue(
                "Expected >= 2 responding engines for '${request.query}', got ${response.respondingEngines}",
                response.respondingEngines.size >= 2
            )
        }
    }
}

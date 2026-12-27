package com.github.vikasha.metasearch

import com.github.vikasha.metasearch.engine.EngineExecutionContext
import com.github.vikasha.metasearch.engine.RawEngineHit
import com.github.vikasha.metasearch.engine.SearchEngineAdapter
import com.github.vikasha.metasearch.http.HttpResponse
import com.github.vikasha.metasearch.http.MetaSearchException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultMetaSearchClientTest {

    @Test
    fun `isolates slow and challenged engines while fusing healthy engines in parallel`() = runTest {
        var now = 1_000L

        val healthyFastA = fakeEngine("startpage", weight = 1.2) { req ->
            listOf(
                RawEngineHit(
                    title = "Earth Axial Tilt — ${req.query}",
                    url = "https://www.nasa.gov/earth/seasons?utm_source=sp",
                    snippet = "Brief snippet."
                )
            )
        }
        val healthyFastB = fakeEngine("wikipedia", weight = 1.15, supportsSite = false) { _ ->
            listOf(
                RawEngineHit(
                    title = "Earth Axial Tilt",
                    url = "https://nasa.gov/earth/seasons/",
                    snippet = "Detailed encyclopedic explanation of Earth's 23.5-degree axial tilt causing shorter winter days."
                )
            )
        }
        val challengedEngine = fakeEngine("duckduckgo") { _ ->
            throw MetaSearchException.EngineChallengeException("anomaly-modal")
        }
        val hangingEngine = fakeEngine("slow_engine") { _ ->
            delay(10_000L)
            emptyList()
        }

        val client = DefaultMetaSearchClient(
            config = MetaSearchConfig(defaultCooldownMillis = 120_000L),
            engines = listOf(healthyFastA, healthyFastB, challengedEngine, hangingEngine),
            httpClient = { HttpResponse(200, "") },
            clock = { now }
        )

        val response = client.search(
            SearchRequest(
                query = "why are days shorter in winter",
                perEngineTimeoutMillis = 500L
            )
        )

        assertEquals(1, response.results.size)
        val top = response.results.single()
        assertEquals(listOf("startpage", "wikipedia"), top.sources)
        assertTrue(top.snippet.contains("23.5-degree axial tilt"))
        assertEquals(setOf("startpage", "wikipedia"), response.respondingEngines.toSet())
        assertTrue(response.failedEngines.any {
            it.engineId == "duckduckgo" && it.reason == FailureReason.CHALLENGE_DETECTED
        })
        assertTrue(response.failedEngines.any {
            it.engineId == "slow_engine" && it.reason == FailureReason.TIMEOUT
        })

        // Challenged engine must now be suspended by the circuit breaker on the next request.
        assertFalse(client.engineHealth().getValue("duckduckgo").isAvailable)
    }

    @Test
    fun `runs companion site-scoped task in non-strict siteFilters mode`() = runTest {
        val observedSiteFilters = mutableListOf<List<String>>()
        val engine = fakeEngine("bing_rss", supportsSite = true) { req ->
            synchronized(observedSiteFilters) {
                observedSiteFilters += req.siteFilters
            }
            if (req.siteFilters.isNotEmpty()) {
                listOf(
                    RawEngineHit(
                        title = "Amazon Galaxy S24 Listing",
                        url = "https://www.amazon.in/dp/B0CS24",
                        snippet = "Listed price INR 64,999 in stock"
                    )
                )
            } else {
                listOf(
                    RawEngineHit(
                        title = "Galaxy S24 Long-Term Review",
                        url = "https://www.gsmarena.com/galaxy_s24-review.php",
                        snippet = "Display and camera benchmark review"
                    )
                )
            }
        }

        val client = DefaultMetaSearchClient(
            engines = listOf(engine),
            httpClient = { HttpResponse(200, "") }
        )

        val response = client.search(
            SearchRequest(
                query = "Samsung Galaxy S24 price",
                siteFilters = listOf("https://www.amazon.in/"),
                strictSiteFilter = false
            )
        )

        assertEquals(2, observedSiteFilters.size)
        assertTrue(observedSiteFilters.any { it.isEmpty() })
        assertTrue(observedSiteFilters.any { it == listOf("amazon.in") })
        assertEquals("https://www.amazon.in/dp/B0CS24", response.results.first().url)
        assertTrue(response.results.first().matchedSiteFilter)
    }

    private fun fakeEngine(
        id: String,
        weight: Double = 1.0,
        supportsSite: Boolean = true,
        block: suspend (SearchRequest) -> List<RawEngineHit>
    ): SearchEngineAdapter = object : SearchEngineAdapter {
        override val id: String = id
        override val displayName: String = id
        override val categories: Set<SearchCategory> = setOf(SearchCategory.GENERAL)
        override val supportsSiteFilter: Boolean = supportsSite
        override val weight: Double = weight
        override suspend fun search(
            request: SearchRequest,
            context: EngineExecutionContext
        ): List<RawEngineHit> = block(request)
    }
}

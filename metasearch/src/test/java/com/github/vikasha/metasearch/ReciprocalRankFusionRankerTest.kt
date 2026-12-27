package com.github.vikasha.metasearch

import com.github.vikasha.metasearch.engine.RawEngineHit
import com.github.vikasha.metasearch.ranking.EngineResultBatch
import com.github.vikasha.metasearch.ranking.ReciprocalRankFusionRanker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReciprocalRankFusionRankerTest {

    private val ranker = ReciprocalRankFusionRanker(rrfConstantK = 60)

    @Test
    fun `boosts consensus URLs found by multiple engines and selects richest snippet`() {
        val batches = listOf(
            EngineResultBatch(
                engineId = "startpage",
                engineWeight = 1.2,
                hits = listOf(
                    RawEngineHit(
                        title = "Single Engine Blog",
                        url = "https://blog.example.com/winter",
                        snippet = "Winter days."
                    ),
                    RawEngineHit(
                        title = "Earth's Axial Tilt and Seasons",
                        url = "https://www.nasa.gov/axial-tilt?utm_source=sp",
                        snippet = "Short summary."
                    )
                )
            ),
            EngineResultBatch(
                engineId = "brave",
                engineWeight = 1.15,
                hits = listOf(
                    RawEngineHit(
                        title = "Earth's Axial Tilt and Seasons",
                        url = "https://nasa.gov/axial-tilt/",
                        snippet = "Days are shorter in winter because Earth's 23.5-degree axial tilt angles the hemisphere away from the Sun."
                    )
                )
            ),
            EngineResultBatch(
                engineId = "wikipedia",
                engineWeight = 1.15,
                hits = listOf(
                    RawEngineHit(
                        title = "Axial tilt",
                        url = "https://nasa.gov/axial-tilt",
                        snippet = "Medium NASA reference."
                    )
                )
            )
        )

        val results = ranker.fuseAndRank(
            query = "why are days shorter in winter",
            batches = batches,
            limit = 5
        )

        assertEquals(2, results.size)
        val top = results.first()
        assertEquals("nasa.gov/axial-tilt", top.canonicalUrl)
        assertEquals(listOf("startpage", "brave", "wikipedia"), top.sources)
        assertTrue(top.snippet.contains("23.5-degree axial tilt"))
    }

    @Test
    fun `applies strictSiteFilter and non-strict site domain boost`() {
        val batches = listOf(
            EngineResultBatch(
                engineId = "brave",
                engineWeight = 1.15,
                hits = listOf(
                    RawEngineHit(
                        title = "Generic Cricket Blog",
                        url = "https://cricketfan.example/ind-vs-nz",
                        snippet = "India vs New Zealand match preview"
                    ),
                    RawEngineHit(
                        title = "Official Fixture Schedule",
                        url = "https://www.espncricinfo.com/series/ind-vs-nz",
                        snippet = "India vs New Zealand match schedule and venue"
                    )
                )
            )
        )

        val boosted = ranker.fuseAndRank(
            query = "India vs New Zealand match schedule",
            batches = batches,
            siteFilters = listOf("https://www.espncricinfo.com/"),
            strictSiteFilter = false
        )
        assertEquals("https://www.espncricinfo.com/series/ind-vs-nz", boosted.first().url)
        assertTrue(boosted.first().matchedSiteFilter)
        assertEquals(2, boosted.size)

        val strict = ranker.fuseAndRank(
            query = "India vs New Zealand match schedule",
            batches = batches,
            siteFilters = listOf("espncricinfo.com"),
            strictSiteFilter = true
        )
        assertEquals(1, strict.size)
        assertEquals("https://www.espncricinfo.com/series/ind-vs-nz", strict.single().url)
    }
}

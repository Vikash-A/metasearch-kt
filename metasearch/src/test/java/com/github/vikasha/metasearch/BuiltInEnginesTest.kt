package com.github.vikasha.metasearch

import com.github.vikasha.metasearch.engine.EngineExecutionContext
import com.github.vikasha.metasearch.engines.BingRssEngine
import com.github.vikasha.metasearch.engines.BraveSearchEngine
import com.github.vikasha.metasearch.engines.DuckDuckGoHtmlEngine
import com.github.vikasha.metasearch.engines.GoogleNewsRssEngine
import com.github.vikasha.metasearch.engines.StartpageEngine
import com.github.vikasha.metasearch.engines.WikipediaEngine
import com.github.vikasha.metasearch.http.HttpMethod
import com.github.vikasha.metasearch.http.HttpRequest
import com.github.vikasha.metasearch.http.HttpResponse
import com.github.vikasha.metasearch.http.MetaSearchException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInEnginesTest {

    private val config = MetaSearchConfig(
        applicationIdentity = UserAgentPolicy.IdentifyApplication(
            appName = "HermitTest",
            appVersion = "1.0.0",
            contactUrlOrEmail = "https://github.com/vikasha/sahayak"
        )
    )

    @Test
    fun `WikipediaEngine sends Wikimedia compliant User-Agent and strips HTML tags`() = runTest {
        var capturedRequest: HttpRequest? = null
        val context = EngineExecutionContext(
            config = config,
            httpClient = { req ->
                capturedRequest = req
                HttpResponse(
                    statusCode = 200,
                    body = """
                        {
                          "query": {
                            "search": [
                              {
                                "title": "Winter solstice",
                                "snippet": "The <span class=\"searchmatch\">winter</span> solstice occurs when one of Earth's poles has its maximum tilt away from the Sun.",
                                "timestamp": "2026-12-01T10:00:00Z"
                              }
                            ]
                          }
                        }
                    """.trimIndent()
                )
            }
        )

        val hits = WikipediaEngine().search(SearchRequest(query = "winter solstice"), context)

        assertNotNull(capturedRequest)
        assertTrue(capturedRequest!!.headers["Api-User-Agent"]!!.startsWith("HermitTest/1.0.0"))
        assertEquals(1, hits.size)
        assertEquals("https://en.wikipedia.org/wiki/Winter_solstice", hits.single().url)
        assertEquals(
            "The winter solstice occurs when one of Earth's poles has its maximum tilt away from the Sun.",
            hits.single().snippet
        )
    }

    @Test
    fun `DuckDuckGoHtmlEngine posts form data unwraps uddg and detects challenge modal`() = runTest {
        var capturedRequest: HttpRequest? = null
        val engine = DuckDuckGoHtmlEngine()
        val context = EngineExecutionContext(
            config = config,
            httpClient = { req ->
                capturedRequest = req
                HttpResponse(
                    statusCode = 200,
                    body = """
                        <html><body>
                          <div class="result">
                            <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fscience.nasa.gov%2Fearth%2Fseasons%2F&amp;rut=abc">Why Do We Have Seasons?</a>
                            <a class="result__snippet">Earth's tilted axis causes the seasons and shorter winter daylight.</a>
                          </div>
                        </body></html>
                    """.trimIndent()
                )
            }
        )

        val hits = engine.search(SearchRequest(query = "why shorter winter daylight"), context)

        assertEquals(HttpMethod.POST_FORM, capturedRequest?.method)
        assertEquals("why shorter winter daylight", capturedRequest?.formFields?.get("q"))
        assertEquals("https://science.nasa.gov/earth/seasons/", hits.single().url)

        var threwChallenge = false
        try {
            engine.parseHtml("<html><body><div class='anomaly-modal'>captcha</div></body></html>")
        } catch (_: MetaSearchException.EngineChallengeException) {
            threwChallenge = true
        }
        assertTrue(threwChallenge)
    }

    @Test
    fun `StartpageEngine and BraveSearchEngine extract organic web results and ignore internal links`() {
        val startpageHtml = """
            <html><body>
              <div class="w-gl__result">
                <a class="w-gl__result-title" href="https://www.timeanddate.com/astronomy/seasons-causes.html">
                  <h3>Seasons: Meteorological and Astronomical</h3>
                </a>
                <p class="w-gl__description">Earth's axial tilt explains why winter days have fewer daylight hours.</p>
              </div>
              <div class="w-gl__result">
                <a class="w-gl__result-title" href="https://www.startpage.com/en/privacy-policy">Internal</a>
              </div>
            </body></html>
        """.trimIndent()

        val spHits = StartpageEngine().parseHtml(startpageHtml)
        assertEquals(1, spHits.size)
        assertEquals("https://www.timeanddate.com/astronomy/seasons-causes.html", spHits.single().url)

        val braveHtml = """
            <html><body><div id="results">
              <div class="snippet" data-type="web">
                <a href="https://www.britannica.com/science/winter-solstice">
                  <div class="title">Winter solstice | Definition &amp; Facts</div>
                </a>
                <div class="snippet-description">Shortest day of the year in the Northern Hemisphere.</div>
              </div>
            </div></body></html>
        """.trimIndent()

        val braveHits = BraveSearchEngine().parseHtml(braveHtml)
        assertEquals(1, braveHits.size)
        assertEquals("https://www.britannica.com/science/winter-solstice", braveHits.single().url)
        assertEquals("Shortest day of the year in the Northern Hemisphere.", braveHits.single().snippet)
    }

    @Test
    fun `BingRssEngine and GoogleNewsRssEngine parse XML feeds cleanly`() {
        val bingXml = """
            <rss version="2.0"><channel>
              <item>
                <title>Kotlin Coroutines Guide</title>
                <link>https://kotlinlang.org/docs/coroutines-guide.html</link>
                <description>Asynchronous programming in Kotlin.</description>
                <pubDate>Sun, 27 Dec 2026 10:00:00 GMT</pubDate>
              </item>
            </channel></rss>
        """.trimIndent()

        val bingHits = BingRssEngine().parseRss(bingXml)
        assertEquals("https://kotlinlang.org/docs/coroutines-guide.html", bingHits.single().url)

        val gnewsXml = """
            <rss version="2.0"><channel>
              <item>
                <title>India clinches Test series victory</title>
                <link>https://news.google.com/rss/articles/CBMi123</link>
                <description>&lt;a href="https://example.com"&gt;Match report and scorecard highlights&lt;/a&gt;</description>
                <source url="https://www.espncricinfo.com">ESPNcricinfo</source>
              </item>
            </channel></rss>
        """.trimIndent()

        val newsHits = GoogleNewsRssEngine().parseRss(gnewsXml)
        assertEquals(1, newsHits.size)
        assertTrue(newsHits.single().snippet.contains("ESPNcricinfo"))
    }

    @Test
    fun `BingWebEngine unwraps Base64-URL click trackers and strips Read more chrome`() {
        val target = "https://science.nasa.gov/earth/seasons/"
        val b64 = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(target.toByteArray(Charsets.UTF_8))
        val bingHtml = """
            <html><body><ol id="b_results">
              <li class="b_algo">
                <h2><a href="https://www.bing.com/ck/a?!&amp;&amp;p=abc&amp;u=a1$b64&amp;ntb=1">Why Do We Have Seasons? - NASA Science</a></h2>
                <div class="b_caption">
                  <p class="b_lineclamp2">Earth's tilted axis causes shorter daylight in winter.<a class="b_algoReadMore" href="https://www.bing.com/ck/a">Read more</a></p>
                </div>
              </li>
            </ol></body></html>
        """.trimIndent()

        val hits = com.github.vikasha.metasearch.engines.BingWebEngine().parseHtml(bingHtml)
        assertEquals(1, hits.size)
        assertEquals(target, hits.single().url)
        assertEquals("Why Do We Have Seasons? - NASA Science", hits.single().title)
        assertEquals("Earth's tilted axis causes shorter daylight in winter.", hits.single().snippet)
    }
}

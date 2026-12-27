package com.github.vikasha.metasearch

import com.github.vikasha.metasearch.url.UrlCanonicalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlCanonicalizerTest {

    @Test
    fun `strips tracking parameters and fragments while preserving semantic query params`() {
        val raw =
            "https://www.Example.com/articles/axial-tilt?id=42&utm_source=twitter&utm_medium=social&fbclid=abc123&lang=en#section-2"

        val sanitized = UrlCanonicalizer.sanitizePublicHttpsUrl(raw)

        assertEquals("https://www.example.com/articles/axial-tilt?id=42&lang=en", sanitized)
        assertEquals(
            "example.com/articles/axial-tilt?id=42&lang=en",
            UrlCanonicalizer.canonicalKey(sanitized!!)
        )
    }

    @Test
    fun `canonicalKey unifies www and trailing slash variants across engines`() {
        val first = UrlCanonicalizer.sanitizePublicHttpsUrl("https://www.espncricinfo.com/series/ind-vs-aus/")!!
        val second = UrlCanonicalizer.sanitizePublicHttpsUrl("https://espncricinfo.com/series/ind-vs-aus?gclid=xyz")!!

        assertEquals(UrlCanonicalizer.canonicalKey(first), UrlCanonicalizer.canonicalKey(second))
    }

    @Test
    fun `rejects non-https credentials non-standard ports and private SSRF targets`() {
        val unsafeUrls = listOf(
            "http://example.com/insecure",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "https://user:secret@example.com/path",
            "https://example.com:8443/custom-port",
            "https://localhost/admin",
            "https://127.0.0.1/healthz",
            "https://10.0.2.2/emulator",
            "https://192.168.1.6/router",
            "https://172.20.0.5/internal",
            "https://169.254.169.254/latest/meta-data/",
            "https://[::1]/loopback",
            "https://[fe80::1]/link-local",
            "https://printer.local/status"
        )

        for (unsafe in unsafeUrls) {
            assertNull("Expected $unsafe to be rejected", UrlCanonicalizer.sanitizePublicHttpsUrl(unsafe))
        }
    }

    @Test
    fun `normalizes site filter hosts and matches subdomains`() {
        val normalized = listOf("https://www.Amazon.in/", "bcci.tv")
            .mapNotNull(UrlCanonicalizer::normalizeSiteFilterHost)

        assertEquals(listOf("amazon.in", "bcci.tv"), normalized)
        assertTrue(UrlCanonicalizer.matchesHostFilter("https://www.amazon.in/dp/B0123", normalized))
        assertTrue(UrlCanonicalizer.matchesHostFilter("https://shop.bcci.tv/tickets", normalized))
        assertFalse(UrlCanonicalizer.matchesHostFilter("https://fakeamazon.in/dp/B0123", normalized))
    }
}

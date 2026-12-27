package com.github.vikasha.metasearch

import com.github.vikasha.metasearch.engine.EngineCircuitBreaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineCircuitBreakerTest {

    @Test
    fun `honors upstream Retry-After duration on rate limit and recovers after expiry`() {
        var now = 1_000L
        val breaker = EngineCircuitBreaker(
            baseCooldownMillis = 300_000L,
            maxCooldownMillis = 1_800_000L,
            clock = { now }
        )

        breaker.recordFailure(
            engineId = "brave",
            reason = FailureReason.RATE_LIMITED,
            retryAfterMillis = 45_000L
        )

        assertFalse(breaker.allowRequest("brave"))
        assertEquals(46_000L, breaker.healthOf("brave").cooldownUntilEpochMillis)

        now = 45_999L
        assertFalse(breaker.allowRequest("brave"))

        now = 46_000L
        assertTrue(breaker.allowRequest("brave"))
    }

    @Test
    fun `applies exponential backoff on repeated bot challenges and resets on success`() {
        var now = 10_000L
        val breaker = EngineCircuitBreaker(
            baseCooldownMillis = 60_000L,
            maxCooldownMillis = 300_000L,
            clock = { now }
        )

        breaker.recordFailure("duckduckgo", FailureReason.CHALLENGE_DETECTED)
        assertEquals(70_000L, breaker.healthOf("duckduckgo").cooldownUntilEpochMillis)

        now = 70_000L
        breaker.recordFailure("duckduckgo", FailureReason.CHALLENGE_DETECTED)
        assertEquals(70_000L + 120_000L, breaker.healthOf("duckduckgo").cooldownUntilEpochMillis)

        now = 200_000L
        breaker.recordSuccess("duckduckgo")
        assertTrue(breaker.healthOf("duckduckgo").isAvailable)
        assertEquals(0, breaker.healthOf("duckduckgo").consecutiveFailures)
    }

    @Test
    fun `does not lock out engines on transient client network loss`() {
        val breaker = EngineCircuitBreaker(baseCooldownMillis = 300_000L, clock = { 5_000L })

        repeat(4) {
            breaker.recordFailure("wikipedia", FailureReason.NETWORK_ERROR)
        }

        assertTrue(breaker.allowRequest("wikipedia"))
        assertTrue(breaker.healthOf("wikipedia").isAvailable)
    }
}

package com.github.vikasha.metasearch.engine

import com.github.vikasha.metasearch.EngineHealth
import com.github.vikasha.metasearch.FailureReason
import java.util.concurrent.ConcurrentHashMap

/**
 * Monotonic/wall-clock time source abstracted for deterministic unit testing.
 */
public fun interface Clock {
    public fun nowMillis(): Long

    public companion object {
        public val SYSTEM: Clock = Clock { System.currentTimeMillis() }
    }
}

/**
 * Thread-safe per-engine circuit breaker enforcing respectful upstream backoff.
 *
 * - Honors explicit HTTP `Retry-After` durations when reported by an upstream server.
 * - Suspends engines returning CAPTCHA challenges or HTTP 429/403/503 responses with bounded
 *   exponential backoff (`baseCooldownMillis * 2^(failures - 1)` up to [maxCooldownMillis]).
 * - Does **not** trip long cooldowns on transient client-side [FailureReason.NETWORK_ERROR]s so
 *   mobile devices recovering from offline mode can search immediately.
 */
public class EngineCircuitBreaker(
    private val baseCooldownMillis: Long = 300_000L,
    private val maxCooldownMillis: Long = 1_800_000L,
    private val clock: Clock = Clock.SYSTEM
) {
    private data class State(
        val consecutiveFailures: Int = 0,
        val cooldownUntilMillis: Long? = null,
        val lastFailureReason: FailureReason? = null
    )

    private val states = ConcurrentHashMap<String, State>()

    /**
     * Returns `true` if [engineId] is currently eligible to receive outbound requests.
     */
    public fun allowRequest(engineId: String): Boolean {
        val state = states[engineId] ?: return true
        val until = state.cooldownUntilMillis ?: return true
        return clock.nowMillis() >= until
    }

    /**
     * Resets failure counters after a successful upstream response.
     */
    public fun recordSuccess(engineId: String) {
        states.remove(engineId)
    }

    /**
     * Records an upstream failure and computes cooldown window if appropriate.
     */
    public fun recordFailure(
        engineId: String,
        reason: FailureReason,
        retryAfterMillis: Long? = null
    ) {
        val now = clock.nowMillis()
        states.compute(engineId) { _, previous ->
            val failures = (previous?.consecutiveFailures ?: 0) + 1
            val shouldTripCooldown = when (reason) {
                FailureReason.RATE_LIMITED,
                FailureReason.CHALLENGE_DETECTED -> true
                FailureReason.HTTP_ERROR -> failures >= 2
                FailureReason.TIMEOUT,
                FailureReason.PARSE_ERROR -> failures >= 3
                FailureReason.NETWORK_ERROR,
                FailureReason.CIRCUIT_OPEN -> false
            }
            val cooldownDuration = when {
                !shouldTripCooldown || baseCooldownMillis == 0L -> null
                retryAfterMillis != null && retryAfterMillis > 0L ->
                    retryAfterMillis.coerceAtMost(maxCooldownMillis)
                else -> {
                    val shift = (failures - 1).coerceIn(0, 10)
                    (baseCooldownMillis * (1L shl shift)).coerceAtMost(maxCooldownMillis)
                }
            }
            State(
                consecutiveFailures = failures,
                cooldownUntilMillis = cooldownDuration?.let { now + it },
                lastFailureReason = reason
            )
        }
    }

    /**
     * Returns the current [EngineHealth] snapshot for [engineId].
     */
    public fun healthOf(engineId: String): EngineHealth {
        val now = clock.nowMillis()
        val state = states[engineId]
        val activeCooldown = state?.cooldownUntilMillis?.takeIf { it > now }
        return EngineHealth(
            engineId = engineId,
            isAvailable = activeCooldown == null,
            consecutiveFailures = state?.consecutiveFailures ?: 0,
            cooldownUntilEpochMillis = activeCooldown,
            lastFailureReason = state?.lastFailureReason
        )
    }
}

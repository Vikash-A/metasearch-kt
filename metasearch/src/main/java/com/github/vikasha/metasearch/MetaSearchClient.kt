package com.github.vikasha.metasearch

import com.github.vikasha.metasearch.engine.Clock
import com.github.vikasha.metasearch.engine.EngineCircuitBreaker
import com.github.vikasha.metasearch.engine.EngineExecutionContext
import com.github.vikasha.metasearch.engine.SearchEngineAdapter
import com.github.vikasha.metasearch.engines.BingRssEngine
import com.github.vikasha.metasearch.engines.BraveSearchEngine
import com.github.vikasha.metasearch.engines.DuckDuckGoHtmlEngine
import com.github.vikasha.metasearch.engines.GoogleNewsRssEngine
import com.github.vikasha.metasearch.engines.StartpageEngine
import com.github.vikasha.metasearch.engines.WikipediaEngine
import com.github.vikasha.metasearch.http.MetaSearchException
import com.github.vikasha.metasearch.http.MetaSearchHttpClient
import com.github.vikasha.metasearch.http.UrlConnectionHttpClient
import com.github.vikasha.metasearch.ranking.EngineResultBatch
import com.github.vikasha.metasearch.ranking.ReciprocalRankFusionRanker
import com.github.vikasha.metasearch.url.UrlCanonicalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/**
 * High-level serverless metasearch client that queries multiple open web sources in parallel,
 * isolates failures with a per-engine circuit breaker, and fuses results via Reciprocal Rank
 * Fusion (RRF).
 */
public interface MetaSearchClient {

    /**
     * Executes [request] concurrently across eligible healthy engines and returns consensus-ranked
     * [SearchHit]s.
     */
    public suspend fun search(request: SearchRequest): SearchResponse

    /**
     * Convenience overload for executing a simple general + encyclopedic search.
     */
    public suspend fun search(
        query: String,
        limit: Int = SearchRequest.DEFAULT_LIMIT
    ): SearchResponse = search(SearchRequest(query = query, limit = limit))

    /**
     * Returns current circuit-breaker health snapshots keyed by [SearchEngineAdapter.id].
     */
    public fun engineHealth(): Map<String, EngineHealth>

    public companion object {
        /**
         * Returns the default curated set of built-in open web search adapters.
         */
        public fun defaultEngines(): List<SearchEngineAdapter> = listOf(
            com.github.vikasha.metasearch.engines.BingWebEngine(),
            StartpageEngine(),
            BraveSearchEngine(),
            DuckDuckGoHtmlEngine(),
            WikipediaEngine(),
            BingRssEngine(),
            GoogleNewsRssEngine()
        )

        /**
         * Creates a production-ready [MetaSearchClient] instance.
         */
        public fun create(
            config: MetaSearchConfig = MetaSearchConfig(),
            engines: List<SearchEngineAdapter> = defaultEngines(),
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            httpClient: MetaSearchHttpClient = UrlConnectionHttpClient(ioDispatcher = ioDispatcher),
            clock: Clock = Clock.SYSTEM
        ): MetaSearchClient = DefaultMetaSearchClient(
            config = config,
            engines = engines,
            httpClient = httpClient,
            clock = clock
        )
    }
}

/**
 * Default coroutine-native [MetaSearchClient] implementation.
 */
public class DefaultMetaSearchClient(
    private val config: MetaSearchConfig = MetaSearchConfig(),
    private val engines: List<SearchEngineAdapter> = MetaSearchClient.defaultEngines(),
    private val httpClient: MetaSearchHttpClient = UrlConnectionHttpClient(),
    private val clock: Clock = Clock.SYSTEM
) : MetaSearchClient {

    init {
        require(engines.isNotEmpty()) { "At least one SearchEngineAdapter must be configured." }
    }

    private val circuitBreaker = EngineCircuitBreaker(
        baseCooldownMillis = config.defaultCooldownMillis,
        maxCooldownMillis = config.maxCooldownMillis,
        clock = clock
    )
    private val ranker = ReciprocalRankFusionRanker(rrfConstantK = config.rrfConstantK)
    private val executionContext = EngineExecutionContext(httpClient = httpClient, config = config)

    private sealed interface TaskOutcome {
        data class Success(val batch: EngineResultBatch) : TaskOutcome
        data class Failure(val failure: EngineFailure) : TaskOutcome
    }

    private data class EngineTask(
        val engine: SearchEngineAdapter,
        val effectiveRequest: SearchRequest
    )

    override suspend fun search(request: SearchRequest): SearchResponse {
        val startedAt = clock.nowMillis()
        val normalizedSites = request.siteFilters
            .mapNotNull(UrlCanonicalizer::normalizeSiteFilterHost)
            .distinct()

        val candidateEngines = engines.filter { engine ->
            engine.categories.any { it in request.categories } &&
                (!request.strictSiteFilter || normalizedSites.isEmpty() || engine.supportsSiteFilter)
        }

        val immediateFailures = mutableListOf<EngineFailure>()
        val activeEngines = candidateEngines.filter { engine ->
            if (circuitBreaker.allowRequest(engine.id)) {
                true
            } else {
                immediateFailures += EngineFailure(
                    engineId = engine.id,
                    reason = FailureReason.CIRCUIT_OPEN,
                    message = "${engine.displayName} is cooling down."
                )
                false
            }
        }

        val tasks = buildTasks(request, normalizedSites, activeEngines)
        val semaphore = Semaphore(config.maxConcurrentEngines)

        val outcomes: List<TaskOutcome> = supervisorScope {
            tasks.map { task ->
                async {
                    semaphore.withPermit {
                        runSingleTask(task)
                    }
                }
            }.awaitAll()
        }

        val batches = mutableListOf<EngineResultBatch>()
        val respondingEngines = linkedSetOf<String>()
        val allFailures = mutableListOf<EngineFailure>().apply { addAll(immediateFailures) }

        for (outcome in outcomes) {
            when (outcome) {
                is TaskOutcome.Success -> {
                    batches += outcome.batch
                    if (outcome.batch.hits.isNotEmpty()) {
                        respondingEngines += outcome.batch.engineId
                    }
                }
                is TaskOutcome.Failure -> allFailures += outcome.failure
            }
        }

        val fusedResults = ranker.fuseAndRank(
            query = request.query,
            batches = batches,
            siteFilters = normalizedSites,
            strictSiteFilter = request.strictSiteFilter,
            limit = request.limit
        )

        val elapsed = (clock.nowMillis() - startedAt).coerceAtLeast(0L)
        return SearchResponse(
            query = request.query,
            results = fusedResults,
            respondingEngines = respondingEngines.toList(),
            failedEngines = allFailures.distinctBy { it.engineId to it.reason },
            elapsedMillis = elapsed
        )
    }

    override fun engineHealth(): Map<String, EngineHealth> =
        engines.associate { engine -> engine.id to circuitBreaker.healthOf(engine.id) }

    /**
     * When [normalizedSites] are provided in non-strict mode (`strictSiteFilter = false`),
     * executes open discovery across all active engines **and** a concurrent site-scoped pass on
     * site-capable engines so authoritative domain hits and broad discovery hits fuse together.
     */
    private fun buildTasks(
        request: SearchRequest,
        normalizedSites: List<String>,
        activeEngines: List<SearchEngineAdapter>
    ): List<EngineTask> {
        if (normalizedSites.isEmpty()) {
            return activeEngines.map { EngineTask(it, request) }
        }
        if (request.strictSiteFilter) {
            val scopedRequest = request.copy(siteFilters = normalizedSites)
            return activeEngines.map { EngineTask(it, scopedRequest) }
        }
        val discoveryRequest = request.copy(siteFilters = emptyList())
        val discoveryTasks = activeEngines.map { EngineTask(it, discoveryRequest) }
        val scopedRequest = request.copy(siteFilters = normalizedSites)
        val scopedTasks = activeEngines
            .filter(SearchEngineAdapter::supportsSiteFilter)
            .take(MAX_SCOPED_COMPANION_ENGINES)
            .map { EngineTask(it, scopedRequest) }
        return discoveryTasks + scopedTasks
    }

    private suspend fun runSingleTask(task: EngineTask): TaskOutcome {
        val engine = task.engine
        return try {
            val hits = withTimeoutOrNull(task.effectiveRequest.perEngineTimeoutMillis.milliseconds) {
                engine.search(task.effectiveRequest, executionContext)
            }
            if (hits == null) {
                circuitBreaker.recordFailure(engine.id, FailureReason.TIMEOUT)
                TaskOutcome.Failure(
                    EngineFailure(
                        engineId = engine.id,
                        reason = FailureReason.TIMEOUT,
                        message = "${engine.displayName} timed out after ${task.effectiveRequest.perEngineTimeoutMillis}ms."
                    )
                )
            } else {
                circuitBreaker.recordSuccess(engine.id)
                TaskOutcome.Success(
                    EngineResultBatch(
                        engineId = engine.id,
                        engineWeight = engine.weight,
                        hits = hits,
                        indexFamily = engine.indexFamily
                    )
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (rateLimited: MetaSearchException.RateLimitException) {
            circuitBreaker.recordFailure(
                engineId = engine.id,
                reason = FailureReason.RATE_LIMITED,
                retryAfterMillis = rateLimited.retryAfterMillis
            )
            TaskOutcome.Failure(
                EngineFailure(
                    engineId = engine.id,
                    reason = FailureReason.RATE_LIMITED,
                    message = rateLimited.message ?: "Rate limited"
                )
            )
        } catch (challenge: MetaSearchException.EngineChallengeException) {
            circuitBreaker.recordFailure(engine.id, FailureReason.CHALLENGE_DETECTED)
            TaskOutcome.Failure(
                EngineFailure(
                    engineId = engine.id,
                    reason = FailureReason.CHALLENGE_DETECTED,
                    message = challenge.message ?: "Bot challenge detected"
                )
            )
        } catch (httpError: MetaSearchException.HttpStatusException) {
            val reason = if (httpError.statusCode == 403 || httpError.statusCode == 503) {
                FailureReason.RATE_LIMITED
            } else {
                FailureReason.HTTP_ERROR
            }
            circuitBreaker.recordFailure(engine.id, reason)
            TaskOutcome.Failure(
                EngineFailure(
                    engineId = engine.id,
                    reason = reason,
                    message = httpError.message ?: "HTTP ${httpError.statusCode}"
                )
            )
        } catch (networkError: MetaSearchException.NetworkException) {
            circuitBreaker.recordFailure(engine.id, FailureReason.NETWORK_ERROR)
            TaskOutcome.Failure(
                EngineFailure(
                    engineId = engine.id,
                    reason = FailureReason.NETWORK_ERROR,
                    message = networkError.message ?: "Network error"
                )
            )
        } catch (parseError: MetaSearchException.ParseException) {
            circuitBreaker.recordFailure(engine.id, FailureReason.PARSE_ERROR)
            TaskOutcome.Failure(
                EngineFailure(
                    engineId = engine.id,
                    reason = FailureReason.PARSE_ERROR,
                    message = parseError.message ?: "Parse error"
                )
            )
        } catch (unexpected: Exception) {
            circuitBreaker.recordFailure(engine.id, FailureReason.PARSE_ERROR)
            TaskOutcome.Failure(
                EngineFailure(
                    engineId = engine.id,
                    reason = FailureReason.PARSE_ERROR,
                    message = unexpected.message ?: unexpected.javaClass.simpleName
                )
            )
        }
    }

    private companion object {
        const val MAX_SCOPED_COMPANION_ENGINES: Int = 2
    }
}

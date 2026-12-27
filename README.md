# metasearch-kt

[![CI](https://github.com/Vikash-A/metasearch-kt/actions/workflows/ci.yml/badge.svg)](https://github.com/Vikash-A/metasearch-kt/actions/workflows/ci.yml)
[![JitPack](https://jitpack.io/v/Vikash-A/metasearch-kt.svg)](https://jitpack.io/#Vikash-A/metasearch-kt)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](./LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1%2B-7F52FF.svg)](https://kotlinlang.org)
[![Platform](https://img.shields.io/badge/Android-API%2026%2B-3DDC84.svg)](https://developer.android.com)

**Serverless, privacy-preserving Kotlin metasearch engine for Android.**

`metasearch-kt` brings SearXNG-style parallel multi-engine aggregation, index-family-aware Reciprocal Rank Fusion (RRF), and SSRF-safe URL canonicalization directly to Android in pure Kotlin—requiring **zero backend servers**, **zero API keys**, and minimal binary footprint.

---

## Architecture

```mermaid
flowchart LR
    Q["SearchRequest"] --> C["DefaultMetaSearchClient"]
    C --> CB["EngineCircuitBreaker\n(Retry-After + Backoff)"]
    CB --> E1["BingWebEngine\n(HTML + Base64 Tracker Unwrap)"]
    CB --> E2["WikipediaEngine\n(MediaWiki JSON API)"]
    CB --> E3["GoogleNewsRssEngine\n(XML RSS)"]
    CB --> E4["BingRssEngine\n(XML RSS + site: scoping)"]
    CB --> E5["Startpage / Brave / DDG\n(HTML POST/GET)"]
    E1 & E2 & E3 & E4 & E5 --> U["UrlCanonicalizer\n(HTTPS + SSRF Guard + Strip utm_*/fbclid)"]
    U --> R["ReciprocalRankFusionRanker\n(Index-Family RRF + Stem Lexical + Site Boost)"]
    R --> H["SearchResponse (List<SearchHit>)"]
```

---

## Key Features

- **Parallel Multi-Engine Fan-Out:** Queries complementary open web indexes, public JSON APIs, and XML RSS feeds concurrently with bounded concurrency (`Semaphore`) and per-engine `Duration` timeouts:
  - `BingWebEngine` (organic HTML parsing with local Base64-URL `/ck/a` click-tracker unwrapping—no tracking redirect hops)
  - `WikipediaEngine` (MediaWiki Action JSON API with conversational question distillation)
  - `GoogleNewsRssEngine` (XML RSS for breaking news, sports, and live headlines)
  - `BingRssEngine` (lightweight XML RSS resilient for `site:` domain queries)
  - `StartpageEngine`, `BraveSearchEngine`, and `DuckDuckGoHtmlEngine` (privacy HTML search adapters with automatic challenge detection)
- **Index-Family-Aware Reciprocal Rank Fusion (RRF):**
  - Deduplicates canonical URLs across engines and picks the richest clean snippet.
  - Groups adapters sharing an upstream index (`indexFamily = "bing"`) so consensus boosts reflect genuinely independent search indexes rather than double-counting HTML + RSS views of the same engine.
  - Combines RRF consensus with stem-normalized lexical coverage and `siteFilters` domain affinity.
- **Ethical Open-Source Web Citizenship:**
  - Honors upstream HTTP `Retry-After` headers and trips exponential cooldowns via `EngineCircuitBreaker` on HTTP `429`/`403`/`503` or bot challenges, without locking out transient offline mobile network recoveries.
  - Strictly complies with the [Wikimedia User-Agent Policy](https://foundation.wikimedia.org/wiki/Policy:Wikimedia_Foundation_User-Agent_Policy) (`User-Agent` + `Api-User-Agent`) via `UserAgentPolicy.IdentifyApplication`.
- **Security & Privacy by Default:**
  - Enforces standard-port (`443`) public `https://` result URLs and validates every HTTP redirect hop against SSRF (loopback, RFC 1918 private, link-local, CGNAT, and IPv6 ULA/link-local addresses).
  - Strips 20+ tracking query parameters (`utm_*`, `fbclid`, `gclid`, `msclkid`, `igshid`, etc.).
  - Strict Kotlin `explicitApi()` public surface with pluggable `SearchEngineAdapter` and `MetaSearchHttpClient` SPIs.

---

## Installation

### JitPack

Add JitPack to your `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

Add the dependency:

```kotlin
dependencies {
    implementation("com.github.Vikash-A:metasearch-kt:v0.1.0")
}
```

---

## Usage

### Basic Parallel Search

```kotlin
val client = MetaSearchClient.create(
    config = MetaSearchConfig(
        applicationIdentity = UserAgentPolicy.IdentifyApplication(
            appName = "MyApp",
            appVersion = "1.0.0",
            contactUrlOrEmail = "https://github.com/Vikash-A/metasearch-kt"
        )
    )
)

val response = client.search(
    SearchRequest(
        query = "why are days shorter in winter",
        limit = 5,
        categories = setOf(SearchCategory.GENERAL, SearchCategory.ENCYCLOPEDIA)
    )
)

response.results.forEach { hit ->
    println("${hit.title} [${hit.sources.joinToString()}] -> ${hit.url}")
    println("  ${hit.snippet}")
}
```

### Trusted Domain Scoping (`siteFilters`)

```kotlin
val sportsResponse = client.search(
    SearchRequest(
        query = "India cricket match schedule",
        categories = setOf(SearchCategory.GENERAL, SearchCategory.NEWS),
        siteFilters = listOf("espncricinfo.com", "bcci.tv"),
        strictSiteFilter = false // fuses trusted-domain hits with broad discovery
    )
)
```

### Custom Search Engine Adapter SPI

```kotlin
class ArxivEngine : SearchEngineAdapter {
    override val id: String = "arxiv"
    override val displayName: String = "arXiv"
    override val categories: Set<SearchCategory> = setOf(SearchCategory.ENCYCLOPEDIA)
    override val supportsSiteFilter: Boolean = false

    override suspend fun search(
        request: SearchRequest,
        context: EngineExecutionContext
    ): List<RawEngineHit> {
        // Fetch & parse https://export.arxiv.org/api/query?...
        return emptyList()
    }
}
```

Swap the built-in `UrlConnectionHttpClient` for OkHttp or Ktor by passing a `MetaSearchHttpClient` lambda to `MetaSearchClient.create(httpClient = ...)`.

---

## Running Tests

```bash
# Deterministic offline unit tests
./gradlew :metasearch:testDebugUnitTest

# Opt-in live internet multi-engine verification probe
./gradlew :metasearch:testDebugUnitTest -PmetasearchLive=true
```

---

## Contributing

Contributions are welcome! Please read [CONTRIBUTING.md](./CONTRIBUTING.md) before submitting a pull request.

---

## License

Licensed under the [Apache License, Version 2.0](./LICENSE).

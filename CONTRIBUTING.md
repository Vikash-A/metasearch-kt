# Contributing to metasearch-kt

Thank you for contributing to `metasearch-kt`!

## Guiding Principles

1. **Ethical Web Citizenship:**
   - Every `SearchEngineAdapter` must respect upstream HTTP `429` / `503` responses and `Retry-After` headers via `EngineCircuitBreaker`.
   - Never bypass CAPTCHAs, Proof-of-Work challenges, or authentication walls. Detect challenge pages cleanly and throw `EngineHttpException(..., isChallenge = true)` so the circuit breaker backs off respectfully.
   - Public APIs (such as Wikimedia / MediaWiki) must receive an honest, policy-compliant `User-Agent` / `Api-User-Agent` header.
2. **Security & Privacy First:**
   - All emitted URLs must pass through `UrlCanonicalizer` (`https://` on port `443`, SSRF blocklist enforced on every redirect hop, tracking query parameters stripped).
   - Zero telemetry, zero analytics, and minimal runtime dependencies (`kotlinx-coroutines`, `kotlinx-serialization-json`, `jsoup`).
3. **Explicit & Tested Public API:**
   - Kotlin `explicitApi()` is enforced across the library.
   - Every new `SearchEngineAdapter` must include offline fixture unit tests in `src/test/` covering normal parsing, tracker/redirect unwrapping, and challenge/rate-limit handling.

## Running Verification Locally

```bash
# Run deterministic offline unit tests and assemble release AAR
./gradlew :metasearch:testDebugUnitTest :metasearch:assembleRelease

# Optional: run live network multi-engine smoke probe
./gradlew :metasearch:testDebugUnitTest -PmetasearchLive=true
```

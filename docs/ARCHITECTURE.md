# Architecture

Current multiplatform app + backend. Data-source licensing, partner onboarding, deep-link
boundary: [`DATA_SOURCES.md`](DATA_SOURCES.md).

## App layers

App migrating incrementally to Kotlin Multiplatform. `shared` owns platform-neutral
models/contracts for Android and future iOS code; `app` remains the Android host:
Android-specific UI, persistence, networking implementations, DI.

```text
shared/core/model        Normalized domain models and pure calculation/value objects
shared/data/remote       Source identifiers and CarOfferSource contract
shared/data/repository   Shared repository contracts and cross-platform cache policies
app/core/util            Small Android-side utility/result helpers
app/data/access          Cloudflare Access session, token store, backend Access view model
app/data/local           Room database, DAO, entities and mappers
app/data/remote          Backend, NBP and official NHTSA vPIC API implementations plus debug MockCarOfferSource
app/data/repository      Android repository implementations for cached offers, rates, source health, VIN and indexed previews
app/data/imports         Import-service catalogue and backend/default fallback
app/data/settings        App-wide Preferences DataStore settings and lightweight saved-search snapshots
app/feature/listings     Search, filters and result list
app/feature/detail       Cache-backed offer detail and inline US import estimate
app/feature/importcalc   Standalone USA -> Poland import calculator
app/feature/vin          Provider-independent VIN decoding through NHTSA vPIC
app/feature/map          Offer locations and map interaction
app/feature/sourcehealth Public-safe backend source diagnostics
app/feature/external     Marketplace deep-links, indexed-search UI and import-service UI
app/di                   Hilt modules and source/repository bindings
app/ui                   Theme, navigation host and shared Android components
```

- Android consumes one backend catalogue source, plus the optional debug mock source.
- Per-marketplace aggregation happens server-side: adding a real marketplace means adding
  a backend ingestion adapter, not another Android `CarOfferSource`.
- Anything producing catalogue `CarOffer` data goes through the backend. Marketplace
  hand-offs that only produce URLs stay in `feature/external`.
- VIN decoding stays outside the catalogue model: explicit user-requested lookup against
  the official NHTSA vPIC API, returns a separate `VinDecodeResult`.
- Maintained catalogue policy and partner checklist: [`DATA_SOURCES.md`](DATA_SOURCES.md).

## Backend boundary

- Android calls the backend for the catalogue (`GET /offers`), import-service directory
  and public-safe `GET /sources` health metadata.
- Offer details in the Android UI are not fetched through the backend's single-offer
  endpoint: `OfferDetailViewModel` observes the selected offer from the Room-backed
  `CarOfferRepository`, keeping detail consistent with the cached catalogue. The backend
  still exposes `GET /offers/:id`, but the current Android `BackendApi` does not consume
  it.
- Offer model in `backend/src/lib/types.ts` mirrors the shared `CarOffer` model and
  should change in lockstep.
- `/sources` exposes enabled state, offer count and latest completed-ingest metadata
  without sending raw provider errors to the device.
- Android deliberately does not invent its own provider-specific freshness thresholds; a
  future stale/degraded state should be driven by explicit backend cadence/failure
  metadata.
- Android backend URL: `BACKEND_BASE_URL` build config field in `app/build.gradle.kts`.
  Debug points at emulator loopback for local `wrangler dev`; release points at the
  deployed Worker.
- Offer images may be cached in R2 and returned as backend `/images/...` URLs.
- Worker endpoints, ingestion behavior, local deployment:
  [`backend/README.md`](../backend/README.md).

## Offer cache and failure isolation

- Room is the Android catalogue source of truth.
- Successful refreshes **upsert** returned offers into the local cache rather than
  treating every response as an authoritative replacement.
- Only a successful full-catalogue refresh from every active transport may run global
  age-based cleanup (removes cache rows older than seven days); filtered refreshes do not
  expire unrelated cached offers.
- Disabled transport rows are removed explicitly.
- A failed remote source does not wipe previously cached offers; source failures are
  isolated so healthy sources can still update the cache.
- Backend ingestion has separate snapshot semantics: a failed complete-snapshot fetch
  does not delete the previous successful snapshot, while a successful snapshot may
  expire source rows that disappeared from that authoritative feed.
- Every enabled backend adapter must explicitly declare snapshot vs delta semantics
  before its cleanup behavior can be trusted.

## US import cost

- `shared/src/commonMain/kotlin/com/autka/core/model/ImportCostEstimate.kt` estimates
  landed cost into Poland using shipping, EU customs duty, Polish excise and VAT.
- Excise is drivetrain- and engine-capacity-aware; EV and hydrogen paths are modeled
  separately.
- Calculator available both from offer details and as a standalone tool; both paths
  reuse the same calculation logic, defaults and localized numeric parsing.
- Missing engine capacity for a non-exempt drivetrain uses the deliberately conservative
  fallback described in the UI rather than silently assuming a lower excise rate.
- Duty, VAT edge cases, customs classification/origin relief and shipping defaults remain
  indicative inputs. Result is an estimate, not a customs quote.

## VIN decoding

- Standalone VIN helper accepts a full 17-character VIN; user-triggered lookup against
  NHTSA's public vPIC `DecodeVinValues` endpoint.
- Input normalized locally; letters I, O and Q rejected before any request is made.
  Requests never fired while the user is merely typing.
- Decoded VIN data stays separate from `CarOffer` and is not persisted as history.
- UI shows only fields returned by vPIC and keeps NHTSA decoder warnings visible
  alongside any partial result.
- A missing decoded field is treated as missing NHTSA data, not proof that the vehicle
  lacks that feature.

## Currency and local preferences

- Offers may arrive in PLN, EUR or USD. `ExchangeRates` converts through a PLN base so
  price filtering and sorting can compare mixed-currency results in the user's selected
  display currency.
- `ExchangeRateRepository` is offline-first: can seed from persisted or built-in rates
  and refreshes from the NBP public API. Cached/fallback rates remain marked stale until
  a fresh NBP request succeeds.
- Preferences DataStore persists the selected display currency plus small local
  saved-search snapshots. A saved search includes the complete `SearchFilter` and its
  display currency so numeric price bounds retain their meaning when restored.
- Snapshots remain separate from the Room offer cache and contain no marketplace listing
  data.
- Large live catalogues will eventually need server-side normalized prices and cursor
  pagination; until then Android requests one atomic complete set and performs price
  conversion/filtering locally. Tracked in [`TODO.md`](TODO.md).

## Map

- Offers carry optional latitude/longitude.
- Map screen uses osmdroid with OpenStreetMap tiles and opens the corresponding offer
  when a marker is selected; the map remains a direct action in the listings toolbar.
- Real ingestion adapters are responsible for supplying or deriving usable coordinates.
  Sample/debug data includes coordinates for development.

## De-duplication

- The same vehicle may appear through more than one source.
- Backend computes a heuristic `dedup_key`, collapses matching offers in normal `/offers`
  responses and annotates the result with listing/source counts.
- `?dedup=false` returns raw rows for diagnostics.

## Source-health diagnostics

- Source-status screen reads `GET /sources`: public-safe state such as enabled status,
  offer count, latest completed ingest.
- Singleton repository keeps the last successful response in memory for up to five
  minutes.
- A new screen instance renders that snapshot immediately while starting a real network
  refresh; manual refresh always hits the backend.
- If a refresh fails, the visible snapshot is preserved alongside the error state.
- Cache is deliberately process-local, time-bounded and never persisted as source-health
  history.
- Explicit backend health-availability/cadence fields remain possible follow-ups in
  [`TODO.md`](TODO.md).

## Localization

- UI resources under `res/values/` with Polish mirrors under `res/values-pl/`.
- Feature-specific XML files preferred over one giant strings file when they improve
  ownership, provided resource names remain unique and both locales stay in sync.
- Numeric input uses locale-aware parsing; formatting visible in a localized screen
  should use the active UI locale rather than assuming the system locale.

## Toolchain and dependency versions

Do not duplicate exact dependency versions in documentation. Maintained sources of truth:

- `gradle/libs.versions.toml` for Android/Kotlin libraries and plugins;
- `shared/build.gradle.kts` for shared Android/iOS targets and common dependencies;
- `app/build.gradle.kts` for Android SDK levels, app version and build-type configuration;
- `backend/package.json` for Worker dependencies.

Dependabot and CI move these frequently; hard-coded doc version tables stale faster than
they become useful.

## CI/CD

- `.github/workflows/android-ci.yml`: Android lint, debug assembly, unit tests + shared
  Android-host test suite. Unit suites cover import calculations and parsing, VIN
  input/response handling, listings behavior, repository failure isolation, exchange-rate
  paths and source-health refresh semantics.
- `.github/workflows/shared-ios-ci.yml`: links the shared framework for iOS devices and
  both ARM64 and x64 simulators. ARM64 tests run on every iOS CI run; Intel tests run for
  shared Kotlin/Gradle/checkout-rule changes and manual runs. Main compares against the
  last successful CI run; unknown baselines retain Intel tests.
- `.github/workflows/backend-ci.yml`: on pull requests, regenerates Wrangler
  configuration types, runs TypeScript checking, executes backend tests; on pushes to
  `main`, additionally applies remote D1 migrations and deploys the Worker.
- `.github/workflows/release.yml` (workflow `小车`): triggered only via `workflow_call`
  (Android CI `rolling-release` job on `main` pushes, after build + emulator smoke) or
  manual dispatch on `main`. Validates release signing inputs, builds signed APK/AAB
  artifacts, replaces assets on the rolling `autka-latest` release. See
  [`RELEASING.md`](RELEASING.md).
- Dependabot covers Gradle/Kotlin, backend packages, GitHub Actions; dependency
  submission feeds the GitHub dependency graph for alerts.

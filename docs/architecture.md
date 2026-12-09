# Architecture and clean-code guardrails

This document describes how Morganite is structured, the layering it enforces, and
the checks that keep it moving in that direction. Every check is a ratchet: every
detekt baseline is empty, new code cannot introduce violations, and the Konsist
architecture tests fail both on new violations and on stale allow-list entries.

## Modules

```
:app                  Android app: Compose UI, ViewModels, Ktor cache & Blossom servers, Room, Arti Tor
:architecture-tests   Konsist rules enforcing layering and invariants (test-only)
:detekt-rules         Morganite's custom detekt rules (`NoComments`, build-only)
:unused-code          Cross-module unused declaration & unused catch parameter checker (build-only)
```

## Layering

```
ui/        Composables + ViewModels: render state, send user events
  ↓
data/      Narrow interfaces (`SettingsStore`, `LogRepository`, `ServerController`, `BlobRepository`)
  ↓
servers & storage   `CustomHttpServer` (port 24242), `BlossomServer` (port 24243),
                    `TorHttpClients`, `AuthorServerLookup`, `BlobFetcher`,
                    `BlossomStorage`, `BlossomMirrorHandlers`, `BlossomReportHandler`,
                    `AndroidFileStore`, `UploadStore`, `BlossomDatabase`, `LogDatabase`, `TorManager`
```

### Dependency container

`Morganite` is the `Application` class and dependency container. There is no static
`Morganite.instance` accessor:

- Non-UI services take narrow dependencies through constructors (`SettingsStore`,
  `FileStore`, `PortInUseNotifier`, `CoroutineScope`) or one-time startup wiring
  (`MorganiteLog.install`, `TorManager.install`).
- Android entry points (`MainActivity`) read the container from their context via
  `Context.morganite` and provide narrow interfaces to Compose through
  `ui/AppDependencies.kt` (`LocalSettingsStore`, `LocalLogRepository`,
  `LocalServerController`, `LocalBlobRepository`).
- Each top-level screen (`HomeScreen`, `FilesScreen`, `SettingsScreen`, `LogsScreen`)
  uses its own `*ViewModel` created via a `ViewModelProvider.Factory` taking those
  interfaces, and delegates rendering to a content composable that takes state and
  callbacks without ViewModel or repository dependencies.
- Manual constructor injection is used instead of Hilt to keep builds simple and
  reproducible.

### Server decomposition

- **Local Blossom cache (port 24242):**
  - `CustomHttpServer` owns Ktor lifecycle, routing, and `serveBlob` / `headBlob`.
  - `TorHttpClients` owns OkHttp client lifecycles, fail-closed Tor SOCKS proxy
    switching, `ensureTorReady`, and attaches `PrivateAddressGuard` (SSRF guard) to
    all blob fetch clients.
  - `AuthorServerLookup` queries NIP-65 inbox relays and BUD-03 kind-10063 author
    server lists, disconnecting `NostrClient` once the last lookup completes.
  - `BlobFetcher` handles timeout retries, streaming/caching, ranged background fills,
    and size-bounded downloads.
- **Blossom server (port 24243):**
  - `BlossomServer` owns Ktor lifecycle, BUD-01 CORS/OPTIONS/405 routing, auth
    verification (`BlossomAuth`), and upload/check/list/delete endpoints.
  - `BlossomStorage` handles size-bounded body reads with streaming SHA-256 hashing,
    MIME resolution, URL/descriptor generation, and owner persistence.
  - `BlossomMirrorHandlers` handles BUD-13 `POST /<sha256>` and legacy BUD-04 `PUT /mirror`.
  - `BlossomReportHandler` handles BUD-09 `PUT /report` (NIP-56 kind-1984 reports).
  - `BlossomDatabase` separates `UploadDao` (uploads table) and `ReportDao` (reports table).

## Guardrails

- **Kotlin & Android Lint warnings are errors:**
  `allWarningsAsErrors = true` in the root `build.gradle.kts`, and
  `warningsAsErrors = true` in `app/build.gradle.kts` (`app/lint.xml` holds narrow
  per-path exemptions).
- **ktlint:**
  `./gradlew ktlintCheck` / `./gradlew ktlintFormat` enforce `android_studio` style
  (`.editorconfig`).
- **detekt + Compose rules + `NoComments` + `unusedCode`:**
  `./gradlew detektAll` runs type-resolving detekt across `:app` and all tool modules
  with `config/detekt/detekt.yml` (complexity, size, unused private declarations,
  forbidden locale-sensitive case conversions), `config/detekt/compose.yml`
  (Compose rules), `config/detekt/morganite.yml` (`NoComments`), and `./gradlew unusedCode`
  (cross-module unused non-private declarations and unused catch parameters).
  Every module's `detekt-baseline.xml` is empty; never add entries by hand.
- **Architecture tests (Konsist):**
  `./gradlew :architecture-tests:test` (also part of `./gradlew test`) enforces:
  - `ui/` does not import or call Room databases, DAOs, or entities.
  - `Morganite.instance` is absent and `Context.morganite` is restricted to `MainActivity.kt`.
  - Non-UI files (everything outside `ui/` and `MainActivity.kt`) do not import
    Compose UI (`androidx.compose.ui.*` except `androidx.compose.ui.text.*`).
  - All `ViewModel` subclasses are named `*ViewModel`.
  - Production `OkHttpClient` construction and `.newBuilder()` stay in
    `TorHttpClients.kt`, unfiltered `relayClient()` is restricted to
    `AuthorServerLookup.kt`, and `blobFetchClient` attaches `PrivateAddressGuard`.
- **Coverage (Kover):**
  `./gradlew koverXmlReport koverHtmlReport` builds a merged report (generated code
  excluded) under `build/reports/kover`, and `./gradlew :app:koverVerify` enforces
  the minimum line-coverage ratchet in `app/build.gradle.kts`.

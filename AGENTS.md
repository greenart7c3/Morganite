# Morganite

Android app providing a local Blossom cache (port `24242`), a Blossom server (port `24243`), a built-in Arti Tor client/onion service, and a file browser for cached and uploaded blobs.

Modules: `:app` (Android app) plus three build/test tool modules: `:architecture-tests` (Konsist layering rules), `:detekt-rules` (`NoComments` rule), and `:unused-code` (cross-module unused declaration & catch-parameter checker). See `docs/architecture.md` for layering and guardrails.

## Build & Checks

- `./gradlew ktlintCheck` — Kotlin style check (auto-fix with `./gradlew ktlintFormat`).
- `./gradlew detektAll` — type-resolving detekt (complexity, Compose rules, `NoComments`) across `:app` and all tool modules, plus `./gradlew unusedCode`. Every module's `detekt-baseline.xml` is empty: fix findings in code rather than grandfathering them (`./gradlew detektBaselineAll` regenerates baselines).
- **No comments** (`NoComments` in `tools/detekt-rules`): express intent through names, types, and structure. Allowed: license headers, tool directives (`noinspection`, `ktlint-disable`, `@formatter:`, `language=`), and links to issues, RFCs, NIPs, or Blossom BUDs. Put external platform/protocol constraints under `@Suppress("NoComments")`.
- Kotlin compiler warnings (`allWarningsAsErrors`) and Android Lint warnings (`warningsAsErrors`) fail the build (`./gradlew lint`).
- `./gradlew test` — JVM unit tests for `:app`, `:architecture-tests`, `:detekt-rules`, and `:unused-code`.
- `./gradlew koverXmlReport koverHtmlReport :app:koverVerify` — coverage report (`build/reports/kover`) and minimum line-coverage ratchet (`minBound` in `app/build.gradle.kts`; raise when coverage grows, never lower).
- Unsigned release APKs: `./gradlew assembleRelease`
- Signed release APKs (requires `keystore.properties` in the repo root): `SIGN_RELEASE=1 ./gradlew assembleRelease`
- Required order before pushing: `ktlintCheck` -> `detektAll` -> `lint` -> `test` -> build.
- Git hooks (`git-hooks/pre-commit`, `git-hooks/pre-push`) are installed automatically by `:installGitHook`.

## Translations

Translations are maintained directly in the repository (no Crowdin) under `app/src/main/res/values-<locale>/strings.xml`. Morganite ships the same 14 languages as Amber, plus default English in `app/src/main/res/values/strings.xml`:

- `values-de` — German
- `values-en-rGB` — English (UK)
- `values-es` — Spanish
- `values-fr` — French
- `values-in` — Indonesian (Android resource qualifier for `id`)
- `values-it` — Italian
- `values-ja` — Japanese
- `values-ko` — Korean
- `values-pt-rBR` — Portuguese (Brazil)
- `values-ru` — Russian
- `values-th` — Thai
- `values-tr` — Turkish
- `values-vi` — Vietnamese
- `values-zh` — Chinese (Simplified)

Rules for translating the APK:

- **Translate strings in the same change.** Whenever you add, change, or remove a `<string>` or `<plurals>` entry in `app/src/main/res/values/strings.xml`, update all 14 `app/src/main/res/values-*/strings.xml` files in the same change before reporting the work as done. Never leave new strings English-only and never copy English text into a non-English locale file — write real translations matching the tone and register of each file.
- **Keep the locale set fixed.** Do not add other `values-*` directories unless explicitly asked; keep the 14 locales above in sync with `values/strings.xml`.
- **Follow Android XML resource syntax.** Escape apostrophes as `\'` and quotes as `\"`, escape XML entities (`&amp;`, `&lt;`), and preserve positional format placeholders (`%1$s`, `%1$d`, `%2$s`) verbatim.
- **Use language-appropriate plural quantities.** Keep `one`/`other` for English/German/Turkish, `one`/`many`/`other` for Spanish/French/Italian/Portuguese (`values-es`, `values-fr`, `values-it`, `values-pt-rBR`), `one`/`few`/`many`/`other` for Russian (`values-ru`), and `other` for Japanese, Korean, Chinese, Thai, Vietnamese, and Indonesian.
- **Keep proper nouns and technical identifiers intact.** Do not translate `Morganite`, `Morganite Debug`, `Blossom`, `Tor`, `SHA-256`, `npub`, or example URLs (`https://blossom.example.com`).
- **Verify resources compile.** Run `./gradlew testDebugUnitTest lint` or `./gradlew assembleRelease` after editing translations so `aapt2` and Android Lint validate every XML file.

## Collaboration

For repository collaboration, use `ngit` and follow `.agents/skills/ngit/SKILL.md` (mirrored at `.claude/skills/ngit/SKILL.md`).

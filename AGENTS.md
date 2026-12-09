# Morganite

Android app providing a local Blossom cache (port `24242`), a Blossom server (port `24243`), a built-in Arti Tor client/onion service, and a file browser for cached and uploaded blobs.

## Build & Checks

- Unit tests and ktlint: `./gradlew testDebugUnitTest ktlintCheck`
- Format Kotlin code: `./gradlew ktlintFormat`
- Unsigned release APKs: `./gradlew assembleRelease`
- Signed release APKs (requires `keystore.properties` in the repo root): `SIGN_RELEASE=1 ./gradlew assembleRelease`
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
- **Use language-appropriate plural quantities.** Keep `one`/`other` for languages that distinguish singular and plural, `one`/`few`/`many`/`other` for Russian (`values-ru`), and `other` for Japanese, Korean, Chinese, Thai, Vietnamese, and Indonesian.
- **Keep proper nouns and technical identifiers intact.** Do not translate `Morganite`, `Morganite Debug`, `Blossom`, `Tor`, `SHA-256`, `npub`, or example URLs (`https://blossom.example.com`).
- **Verify resources compile.** Run `./gradlew testDebugUnitTest` or `./gradlew assembleRelease` after editing translations so `aapt2` validates every XML file.

## Collaboration

For repository collaboration, use `ngit` and follow `.agents/skills/ngit/SKILL.md` (mirrored at `.claude/skills/ngit/SKILL.md`).

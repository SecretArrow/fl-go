# Flop Native (fl-go) — Contribution & Development Policy

This repo contains **one pure-Kotlin Android app** (no Rust, no JNI):

| Layer | Engine |
| --- | --- |
| `app/` | Kotlin + Jetpack Compose (Navigation 3, Material 3, Hilt, WorkManager, Room, OkHttp) |
| `app/.../core/crypto/` | Pure-Kotlin wallet cryptography, vector-validated |

## Non-negotiable rules

1. **Android is the only shipped front-end.** Feature logic lives in `core/`
   packages and reaches Compose through repositories and ViewModels; UI-only
   logic stays in `feature/`.
2. **No local builds. Ever.** All builds, tests and releases happen through
   GitHub Actions (`.github/workflows/`). Reason: reproducibility + signing.
   You may run `ktlint` locally if you have it, but the pipeline is the source
   of truth.
3. **Every feature ships with tests** — unit tests (and Robolectric Compose UI
   tests on Android) at minimum. CI fails without them.
4. **UI rules (Android):** never use snackbars, toasts, or floating text popups;
   use `InlineBanner`. Never overlap the status bar or gesture nav bar — consume
   `innerPadding` / `safeDrawingPadding` on every screen. Dark-first Material 3.
   All UI text in English.
5. **Crypto changes must keep vectors green.** Any change to `core/crypto/` must
   preserve the sp-core sr25519, RFC 8032, RFC 9496, twox128, SS58 and PBKDF2
   test vectors byte-exactly. If a vector must change, the whole pipeline is
   wrong — stop and re-derive against the reference implementation instead.
6. **Security rules:** seed phrases / DID secrets / API keys only through
   `CryptoVault`; never log sensitive values; never transmit key material off
   device; no transaction signing without an explicit, reviewed user flow (there
   is currently none by design).
7. **Content rules:** `docs/content/` is the source for the bundled assets. Only
   verified, live-checked FLOP facts go in; speculation must be labeled. Never
   fabricate campaigns, rewards, dates or eligibility rules.

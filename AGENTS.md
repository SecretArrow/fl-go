# FL GO (fl-go) — Contribution & Development Policy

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

## FL GO module map

The binding contract for all modules is
[`docs/architecture-delta.md`](docs/architecture-delta.md) (Architecture Delta
v2, mirrored from the upstream `research/ARCHITECTURE_DELTA.md`). Read it
before any cross-module work — it defines the data models, the faucet claim
protocol, the sr25519 signing contract and the CI/CD pipeline.

Wave / module ownership summary:

| Module | Scope |
| --- | --- |
| A | sr25519 signing stack in `core/crypto/` (Keccak-F1600, STROBE-128, Merlin, `Sr25519Sign`) — polkadot.js-compatible, vectors must stay byte-exact |
| B | Faucet v2 signed claims (`core/chain/FaucetClientV2`, `FaucetRepositoryImpl`, `FaucetRetryScheduler`) |
| C | Multi-wallet store, ≤1000 wallets (`WalletRepositoryImpl` rework, batch-create logic) |
| D | AI tools (`core/ai/AiTools.kt`, `AiClient` tools param, `AiRepositoryImpl`) |
| E | Campaigns + announcements (`CampaignRepositoryImpl`, `AnnouncementClient/RepositoryImpl`, `docs/content/*.json`) |
| F | Background services (`work/*` workers, `SyncScheduler`, notification extensions) |
| G | UI/UX (wallet list/switcher/batch create/detail, airdrop v2, home faucet card, theme modes) |
| H | Security/persistence (`BackupExporter` v2, `network_security_config.xml`, `SecureReveal`) |
| I | QA (cross-module Robolectric tests, `app/src/androidTest` E2E additions) |
| J | Knowledge base + docs (`docs/content/guide.json` / `tasks.json` / `campaigns.json`, `README.md`, `AGENTS.md`) |

Shared files (`Models.kt`, `Repos.kt`, `FlDatabase.kt`, `AppModule.kt`,
`FlNav.kt`, `strings.xml`, `KotlinFlCore.kt`) are integrator-owned; module
agents own their feature files listed in the delta. Module J additionally
keeps the bundled copies in `app/src/main/assets/` byte-identical to their
`docs/content/` sources.

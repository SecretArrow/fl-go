# Flop Native (fl-go) — FLOP Network Airdrop Toolkit for Android

A native Android companion for the **FLOP Network genesis airdrop** (testnet activity
now; activity snapshot expected ~late February 2027, genesis Q1 2027). The app helps
you run honest testnet participation: wallet setup, disciplined faucet use, on-chain
activity tracking, task completion and AI-assisted research — nothing more, and
never anything that breaks the anti-sybil rules.

**Flop Native** is the pure-Kotlin edition of the toolkit: no Rust, no JNI. The
wallet cryptography, Substrate RPC, faucet client, stats client, AI client and DID
module are implemented in Kotlin and validated byte-exactly against the same test
vectors the Rust core (`fl`) asserted.

> Flop Native is an independent community helper, **not** an official FLOP Labs
> product. No FLOP token is on sale anywhere; anyone asking for your seed phrase is
> scamming you. The app never promises eligibility or rewards.

## Features

- **Wallet** — create/import sr25519 wallets (BIP-39, 12/24 words), SS58 addresses
  (format 42), encrypted seed storage (Android Keystore envelope encryption),
  hold-to-reveal, QR, balances and nonce via Substrate JSON-RPC, explorer links.
- **Per-account DID keys** — every wallet owns an Ed25519 `did:key` identity,
  encrypted like the seed: sign messages locally, build signed technocore chat URLs,
  verify signatures. The secret never leaves the vault.
- **Wallet activity log** — balance polling detects on-chain changes (nonce/balance
  deltas) and records them into a Room database, powering offline activity panels
  and participation statistics.
- **Faucet** — live status from `faucet.flop.network/limits` (24h cooldown, daily
  caps, refill mechanics), captcha-aware claim path with web-faucet fallback,
  reminders on a configurable cadence.
- **Network stats** — flopmesh indexers (head block, fee multiplier, ready miners)
  + the community miner leaderboard + the GPU market snapshot (H100e), with a
  bundled offline fallback.
- **Airdrop center** — the genesis campaign card with snapshot countdown, 16
  tracked tasks (Setup/Daily/Advanced/Safety), anti-sybil rules, honest reward and
  referral notes (there is no official referral or points program — say no to
  "FLOP points" scams), AI opportunity insights.
- **FL Assistant** — OpenAI-compatible chat (OpenRouter, NVIDIA NIM, custom
  endpoints) with an airdrop-aware system prompt, encrypted API keys, conversation
  history in Room, and an opt-in background agent that suggests the next best
  participation action.
- **Background services** — WorkManager syncs (balances, stats, faucet cadence,
  daily reminder, AI opportunity watch) with quiet hours and configurable
  frequency; all periodic work is unique so restarts never stack jobs.

## Architecture

| Path | Contents |
| --- | --- |
| `app/src/main/java/com/secretarrow/fl/core/crypto/` | Pure-Kotlin crypto: BIP-39 (+ embedded English wordlist), PBKDF2-HMAC-SHA512 (binary-password exact), sr25519 (schnorrkel Ed25519 expansion), ristretto255/Edwards25519 arithmetic, Ed25519, SS58, Base58, Blake2b, XXH64, did:key |
| `app/src/main/java/com/secretarrow/fl/core/chain/` | Verified FLOP endpoints, tolerant JSON accessors, planck formatting, Substrate JSON-RPC (System.Account storage), faucet client, stats client |
| `app/src/main/java/com/secretarrow/fl/core/ai/` | OpenAI-compatible chat client (provider presets, model picker) |
| `app/src/main/java/com/secretarrow/fl/core/net/` | Shared OkHttp plumbing: Chrome UA, 10s/60s timeouts, one transport retry |
| `app/src/main/java/com/secretarrow/fl/core/data/` | Models, repositories, Room database (task state, chat sessions, activity events), DataStore settings |
| `app/src/main/java/com/secretarrow/fl/core/notifications/` | Channels, quiet-hours timing, deep-link notifications |
| `app/src/main/java/com/secretarrow/fl/feature/` | Compose screens per feature (home, wallet, airdrop, stats, ai, guide, settings) |
| `app/src/main/java/com/secretarrow/fl/work/` | Hilt workers + central WorkManager scheduling |
| `docs/content/` | Source of the bundled knowledge base (`guide.json`, `tasks.json`, `stats_fallback.json`) |

**Wire contract.** `core/FlCoreBridge.kt` is the seam between features and the
core: production binds `KotlinFlCore` (pure Kotlin), tests inject fakes. All
crypto and network clients are separately unit-tested against the sp-core sr25519
vectors, RFC 8032/9496 vectors, the famous twox128 prefixes and the live-validated
FLOP endpoints (2026-12-07).

## Security

- Seed phrases and DID secrets: envelope-encrypted (AES-256-GCM data key wrapped
  by an AndroidKeyStore master key), never plain text, never logged, never sent
  anywhere.
- AI API keys: encrypted with the same vault; masked in the UI.
- The AI assistant receives read-only context (guide facts, task progress,
  balances). It never sees seed phrases, never signs anything, and cannot move
  funds. There is deliberately **no transaction signing** in the app: the FLOP
  testnet's airdrop-relevant activity (faucet claims, inference spending) happens
  through the faucet and the model endpoints, and the on-chain trail is verifiable
  on the explorer.
- No hardcoded credentials. Release signing material ships as a password-protected
  archive (`signing/key-sign-apk.zip`); the passwords live only in GitHub Actions
  secrets and the owner's offline copy. Raw keystores are git-ignored.

## Build & test (CI only — no local builds)

All builds, tests, signing and releases run through GitHub Actions
(`.github/workflows/`):

- `android-ci.yml` — ktlint, detekt, Android Lint, unit + Robolectric tests,
  `assembleDebug`; plus a dependencies job (Gradle wrapper validation + full
  dependency resolution).
- `android-e2e.yml` — instrumented tests on an API 35 arm64 emulator (macOS runner).
- `auto-fix.yml` — daily `ktlint -F` commit.
- `release.yml` — on tag `vX.Y.Z`: unzip the keystore archive (password from the
  `FL_KEYSIGN_ZIP_PASSWORD` secret), build + sign per-ABI APK splits
  (arm64-v8a, armeabi-v7a, x86_64 + universal), verify signatures with apksigner,
  publish the GitHub Release with SHA-256 checksums.

Release secrets: `FL_KEYSIGN_ZIP_PASSWORD`, `FL_STORE_PASSWORD`, `FL_KEY_ALIAS`,
`FL_KEY_PASSWORD`.

## FLOP Network endpoints (verified live 2026-12-07)

- RPC: `https://testnet.flop.network/` (FLOP Testnet, ss58Format 42, 18 decimals)
- Faucet: `https://faucet.flop.network` (GET `/limits`, POST `/v1/testnet/agent-claims`,
  captcha-gated with web fallback)
- Indexers: `https://flopmesh.com/api/miners`, `https://flopmesh.com/live`
- GPU market: `https://gpus.flop.finance/api/snapshot.csv`
- Explorer: `https://testnet.flopscan.io`
- Official channels: `https://flop.finance/official`, `https://docs.flop.network`,
  X `@flop_labs`

## License

MIT — see [LICENSE](LICENSE).

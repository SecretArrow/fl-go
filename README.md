# FL GO (fl-go) — FLOP Labs Airdrop Intelligence

A native Android companion for the **FLOP Network testnet**: a pure-Kotlin +
Jetpack Compose app (package `com.secretarrow.flgo`, single `:app` module, Hilt,
Room, DataStore, WorkManager, Navigation 3, Material 3, OkHttp) for honest
testnet participation — multi-wallet management, signed faucet claims, campaign
tracking and AI-assisted research. v1.1.0 was the first feature release of FL GO;
v1.2.0 sharpened the faucet success rate; v1.3.0 makes every flow native and
in-app; v1.3.1 adopts the faucet's new asynchronous claim protocol and
refreshes the campaign knowledge base; v1.3.2 adds the manual wallet switcher
picker on the wallet hub; v1.3.3 ships a second full official-sources sweep of
the bundled knowledge base; v1.3.4 puts the starter/refill prediction chip on
the active-wallet card.

The FLOP public testnet has been live since 24 November 2026. The voucher
campaign is running: the faucet's live reward guidance (published with every
/limits snapshot) names block 448,897 as the first block eligible for vouchers,
and the chain head is already far past it — settled inference spend records
Agent vouchers, with no backfill for earlier activity. The older docs timeline
page still labels the phase "unscored"; FL GO treats the faucet guidance as
the fresher official statement. FL GO keeps you honest for the campaign — it
never promises rewards and never breaks the anti-sybil rules.

> **FL GO is an independent community helper, not an official FLOP Labs
> product.** No FLOP token is on sale anywhere; anyone asking for your seed
> phrase is scamming you. The app promises no eligibility and no rewards.

## Features

- **Multi-wallet vault (up to 1000 wallets)** — every wallet has its own BIP-39
  seed phrase (12/24 words) and sr25519 keys with SS58 format-42 addresses;
  manual switching (the active wallet is the faucet/dashboard context); batch
  create 1–50 wallets per batch with progress and cancel; searchable list with
  count badge; rename, delete with confirm; per-wallet detail (DID, activity,
  claims, explorer links); encrypted seed storage; duplicate-import detection.
- **Signed faucet claims with a success-rate engine** — `FaucetClientV2`
  mirrors the official `@flop-labs/sdk` agent-claim protocol: `GET /chain`
  identity check (testnet + D10 genesis) before anything is signed, sr25519
  signature over `flop-faucet-agent/v1|<genesis>|<address>|<nonce>`, `POST`
  the server-advertised `claimPath`, typed outcomes (Granted / Refused /
  Unknown / RequiresWeb) and reconciliation of unknown outcomes with the same
  signed request, web-faucet fallback for the captcha-gated (Turnstile)
  chat-starter pool. v1.2.0 adds a nine-rule local eligibility engine that
  predicts refusals BEFORE they happen — funding, shared daily-cap window,
  per-wallet cooldown, pool availability (`nextFreeAt`), the refill spend
  gate (≥ 0.5 FLOP of test FLOP spent on inference, `rolloverRequiresSpend`)
  and an honest per-IP grant estimate that counts only GRANTED grants (the
  server never counts refused attempts) — plus combined retry scheduling that
  merges `Retry-After`, `nextEligibleAt`, pool/daily-cap `nextFreeAt` and IP
  cooldown into one deterministic, jittered one-shot, and a fast reconcile
  pass 5 minutes after any Unknown outcome. v1.3.4 surfaces that engine's
  starter/refill prediction on the active-wallet card — a mode chip naming the
  grant kind the next claim would draw from plus the honest reason (blocker or
  expectation), recomputed on every wallet switch, claim outcome and balance
  refresh; still a local estimate — the faucet server makes the final call.
- **Airdrop participation center** — campaigns with phase badges (unscored /
  scored / completed), a personalized checklist over the bundled task catalog
  (Setup/Daily/Advanced/Safety), announcements detected from the official docs
  index and GitHub releases, and an honest, local eligibility panel (checklist
  %, claim counts, detected spend — plus the official statement that the
  current phase is unscored).
- **AI assistant with tool-calling** — OpenAI-compatible chat over OpenRouter,
  NVIDIA NIM or custom endpoints; registered read-only tools (`get_faucet_status`,
  `get_wallet_overview`, `get_task_progress`, `get_campaigns`,
  `get_guide_sections`, `get_network_stats`, `get_claim_history`,
  `get_announcements`, `prepare_faucet_claim`); encrypted API keys; the AI
  never signs, never claims and never sees seeds.
- **Network stats** — head block, fee multiplier, ready miners and the
  community miner leaderboard from the indexers, plus the GPU market snapshot,
  with a bundled offline fallback.
- **Background monitoring with quiet hours** — WorkManager jobs for balance sync
  across all wallets (bounded concurrency), announcement polling, claim
  reconciliation, faucet-ready one-shots at `nextEligibleAt` and optional
  auto-claim (opt-in, cap-aware, quiet-hours-aware); all periodic work is
  unique so restarts never stack jobs.
- **Dark / light themes** — Material 3 with a system default and a dark-first
  palette.
- **Encrypted backup** — explicit, passphrase-protected multi-wallet export
  (passphrase → PBKDF2 → AES-GCM over JSON with encrypted seeds) with
  validated import.

## What's new in v1.3.4

**Starter/refill prediction chip.** The active-wallet card now answers "which
grant would my next claim be?" before you open the review card: a chip
predicting `starter` (first claim for the wallet) or `refill` (previous grant
spent on inference) with the one-line reason underneath — the blocker verbatim
when the local nine-rule engine says the claim would be refused (e.g. the ≥ 0.5
FLOP inference-spend gate), or the honest expectation when it would go
through. The prediction follows the active wallet: it recomputes on manual
wallet switches, after every claim outcome and after every balance refresh —
the same estimate the review card and auto-claim gate already use, never a
promise; the faucet server keeps the final word. Covered by two new Robolectric
screen tests (starter prediction on a fresh wallet, refill + spend-gate
reason) and a ViewModel test that the prediction follows wallet switches.

## What's new in v1.3.3

**Second full official-sources sweep.** The bundled guide, campaign list, task
catalog and offline stats were re-read against the official docs corpus (nine
pages that feed the app, including the 27 November official-links page, the
1 December agent onboarding FAQ, the 4/8 December free-broker and validator-
seats pages), the GitHub releases feed, the live faucet `/limits` and the
flopmesh indexer — with community summaries of the X announcements
cross-checked but never written in as fact. What the app now knows:

- a faucet grant by itself earns no airdrop credit — only eligible, settled
  Testnet inference spend counts; Self/BrightID add no multiplier; Devnet
  earns nothing (official agent onboarding FAQ);
- the free sponsored broker (broker.testnet.flop.network) earns callers no
  vouchers, and the official sponsor register excludes sponsored-channel
  vouchers from any future mainnet distribution (D-0556/D-0557) — a new task
  teaches the difference (catalog now 27 tasks);
- validator seats: six founding validators, first seats one at a time,
  additional seats open since 8 December (max 5 per team), 50-active-in-24h
  target + 25% daily growth, host floor 8 dedicated cores / 32 GB RAM;
- miner bond numbers (10,000 FLOP base + ~0.025 FLOP per calibrated Gₙ/s) and
  the testnet-20261128 miner pack requirements;
- the official website timeline is now in the guide: snapshot frozen at a
  published finalized block, review with dispute window, genesis Q1 2027 —
  scored-phase dates provisional; the earn-to-unlock rules stay marked
  "ratified but not yet built";
- SDK pins refreshed (sdk 0.17.0, cli 0.12.0 — both 9 December; pi 0.3.9;
  python-sdk 0.7.1), the official-links page lists the full social surface
  (X/YouTube/TikTok + GitHub — and no official Discord/Telegram/Reddit/Medium,
  security@flop.finance the only email);
- offline stats refreshed: head 1,180,691 · 335 ready miners (17:47 UTC).

## What's new in v1.3.2

**Manual wallet switcher picker.** The active-wallet card on the wallet hub
now carries a "Switch wallet" toggle that opens an inline picker — no dialogs,
same inline-first language as the rest of the app. The picker has its own
search field over names and addresses, lists up to 30 nearest matches with
the ACTIVE pill, address and balance, shows a refine hint when more matches
overflow, and keeps the storage counter against the 1000-wallet cap in view.
Picking a row goes through the same explicit manual `setActive` path as
tapping a list row — nothing is selected implicitly, batch creation still
never changes the active wallet — and the panel stays open so several
wallets can be compared back to back. Covered by two new Robolectric screen
tests (manual switch through the picker, and the inline no-match hint with
the cap counter).

## What's new in v1.3.1

**Asynchronous faucet claims (the 0.16.1+ / SDK 0.17.0 protocol).** The live
faucet changed its claim contract on 9 December: `GET /chain` now advertises
`asyncClaims`, agent claims can answer `HTTP 202 {status:"pending",
receipt}` and the receipt must be followed on
`GET /v1/testnet/agent-claims/status` with a Bearer token. The old sync
client misread every queued claim as an unknown failure — while dozens of
grants sat in the queue. FL GO now mirrors the official SDK exactly:

- claims POST with `async: true` when the faucet advertises it, and follow
  pending receipts within one 30 s request deadline (server `Retry-After`
  between polls, 503 `queue:"busy"` status answers retried inside the
  deadline);
- a receipt that cannot settle yet is an honest `grant_pending` record that
  KEEPS its receipt — background reconciliation settles it on the read-only
  status lane without re-POSTing anything;
- classification mirrors the SDK: only a definitive `transfer_failed` (502)
  closes a receipt-held claim; plain 4xx refusals (bad signature) are final;
  5xx/408 without a definitive reason stay retryable Unknown; proxy/WAF
  HTML pages are summarized with their Cloudflare Ray ID instead of echoed;
- one pre-origin `faucet_busy` + `queue:"busy"` shed (503) is retried
  in-request with the SAME signed bytes after 1–36 s;
- `/limits` now also parses the claim queue (`agent.queue`:
  waiting/capacity/accepting) and `signingHeld`; the dashboard shows the
  queue depth, and a full queue is an honest auto-retry blocker instead of
  a failed claim;
- the `faucet_claim.receipt` column ships via a real Room v2→v3 migration —
  no destructive reset of your history.

**Knowledge base refresh.** The voucher campaign is marked live (faucet
reward guidance: block 448,897 was the first eligible block; settled
inference spend records Agent vouchers; holding earns nothing), grant sizes
updated to the live policy (1 FLOP starter / 10 FLOP refill / 10 FLOP per
account per rolling 24 h), and the offline stats fallback refreshed (head
block 1,175,225 · 303 ready miners as of 9 December 2026).

## What's new in v1.3.0

**Native, in-app by policy.** Every URL (official links, docs, explorer, the
web-faucet fallback, announcement sources) now opens in a new in-app browser
screen — progress, page title, history-aware back, copy-link, inline error
state with retry. The app never launches an external browser or shares to
other apps: the encrypted per-wallet backup and the address book are copied
to the clipboard (ciphertext only) with inline success/error banners.

**Faucet reliability.** Refill eligibility is recomputed live from the current
balance instead of a stale stored flag (refills no longer dead-lock after the
first grant); only Granted outcomes arm the per-wallet 24 h cooldown;
fractional `/limits` amounts (`"53924578.75"`) no longer parse to zero and
falsely read as an exhausted budget; a missing `dailyCap` block is unknown,
not exhausted; `"error": null` is not a refusal; RFC-1123 HTTP-dates are
accepted in `Retry-After`; the server-advertised `claimPath` is honored;
status snapshots refresh after 15 minutes; reconciliation is serialized under
one mutex; non-JSON block pages classify as retryable Unknown, never as a
24 h lockout; local refusals always book a follow-up ready-check so the
auto-claim loop cannot die silently.

**Wallet robustness.** Import no longer loops back-navigation; heavy crypto
(BIP-39/sr25519/Keystore) runs on the IO dispatcher; the claim review pins
the reviewed wallet and aborts if the active wallet changed; the single-create
path honors the 1000-wallet cap; deletes are transactional and remove claim
history; the Keystore master key is race-guarded.

**AI resilience.** Reasoning models (blank `content`, text in
`reasoning_content`) produce real answers or a clear typed error instead of
empty bubbles; tool calls without ids are synthesized; chat requests use a
dedicated 300 s client and are never auto-retried (no double token spend);
the conversation transcript is budget-capped; sends are serialized with a
Stop control; the provider config collector survives transient decryption
failures.

**Background & permissions.** The daily-reminder time and reminder-frequency
settings actually (re)schedule the WorkManager jobs; one-shot faucet checks
require connectivity and retry offline; transport failures no longer post
misleading "claim failed" notifications; announcements skipped during quiet
hours are parked and delivered later; the known-announcement set is uncapped
(no re-alert loop); the corrupted-DataStore path degrades instead of
crashing; POST_NOTIFICATIONS is requested on first run.

**UI polish.** Status-bar/nav-bar icon contrast follows the in-app theme;
light mode gets readable CTA gradient and warning colors; the Home retry
always recovers from a failed pull; airdrop refresh and task-write failures
surface inline banners.

## Architecture

| Path | Contents |
| --- | --- |
| `app/src/main/java/com/secretarrow/flgo/core/crypto/` | Pure-Kotlin crypto: BIP-39 (+ embedded English wordlist), PBKDF2-HMAC-SHA512 (binary-password exact), sr25519 (schnorrkel Ed25519 expansion) with the full signing stack — Keccak-F1600, STROBE-128, Merlin transcripts, schnorrkel `sign_simple` — ristretto255/Edwards25519 arithmetic, Ed25519, SS58, Base58, Blake2b, XXH64, did:key |
| `app/src/main/java/com/secretarrow/flgo/core/chain/` | Verified FLOP endpoints, tolerant JSON accessors, planck formatting, Substrate JSON-RPC (System.Account storage), `FaucetClient` + `FaucetClientV2` (signed agent claims), `StatsClient`, `AnnouncementClient` |
| `app/src/main/java/com/secretarrow/flgo/core/ai/` | `AiClient` — OpenAI-compatible chat (provider presets, model picker, `tools` param) — and `AiTools`, the registered read-only tools |
| `app/src/main/java/com/secretarrow/flgo/core/net/` | Shared OkHttp plumbing: Chrome UA, 10s/60s timeouts, one transport retry |
| `app/src/main/java/com/secretarrow/flgo/core/data/` | Models, repositories, Room stores (`WalletDb` multi-wallet vault, `FaucetDb` claim records, `AnnouncementDb`, `FlDatabase`), DataStore settings |
| `app/src/main/java/com/secretarrow/flgo/core/notifications/` | Channels, quiet-hours timing, deep-link notifications |
| `app/src/main/java/com/secretarrow/flgo/feature/` | Compose screens per feature (home with faucet card, wallet list/switcher/batch create/detail, airdrop v2, stats, ai, guide, settings) |
| `app/src/main/java/com/secretarrow/flgo/work/` | Hilt workers + central WorkManager scheduling (balance/stats sync, announcement polling, claim reconciliation, faucet-ready) |
| `docs/content/` | Source of the bundled knowledge base (`guide.json`, `tasks.json`, `campaigns.json`, `stats_fallback.json`) — mirrored byte-identically into `app/src/main/assets/` |

**Wire contract.** `core/FlCoreBridge.kt` is the seam between features and the
core: production binds `KotlinFlCore` (pure Kotlin), tests inject fakes. All
crypto and network clients are separately unit-tested against the sp-core
sr25519 vectors, RFC 8032/9496 vectors, the schnorrkel claim vectors and the
live-validated FLOP endpoints (2026-12-08).

## Security

- **Vault first:** seed phrases, DID secrets and API keys only ever pass
  through `CryptoVault` — envelope-encrypted (AES-256-GCM data key wrapped by an
  AndroidKeyStore master key), never plain text, never logged, never
  transmitted off the device.
- **No key transmission:** the AI assistant receives read-only context (guide
  facts, task progress, balances, claim states) and its tools are read-only by
  construction. It never sees seed phrases and cannot move funds.
- **No signing without confirmation:** the only signature the app ever
  produces is the faucet agent-claim message, signed locally after the `/chain`
  identity check, and auto-claim is an explicit opt-in with a clear warning.
  There is deliberately no general transaction-signing flow.
- **Network security config:** `res/xml/network_security_config.xml` disables
  cleartext and documents every contacted domain (testnet RPC, faucet,
  indexers, GPU market, AI provider endpoints).

## Build & test (CI only — no local builds)

All builds, tests, signing and releases run through GitHub Actions
(`.github/workflows/`):

- `android-ci.yml` — ktlint, detekt, Android Lint, unit + Robolectric tests,
  `assembleDebug`; plus a dependencies job (Gradle wrapper validation + full
  dependency resolution).
- `android-e2e.yml` — instrumented tests on an API 35 x86_64 emulator with
  KVM acceleration (Linux runner; the macOS arm64 path regressed when the
  emulator action started installing emulator 37.x, which times out before
  boot there).
- `auto-fix.yml` — daily `ktlint -F` commit.
- `release.yml` — on tag `vX.Y.Z`: unzip the keystore archive (password from
  the `FL_KEYSIGN_ZIP_PASSWORD` secret), build + sign per-ABI APK splits
  (arm64-v8a, armeabi-v7a, x86_64 + universal), verify signatures with
  apksigner, publish the GitHub Release with SHA-256 checksums.

Release secrets: `FL_KEYSIGN_ZIP_PASSWORD`, `FL_STORE_PASSWORD`, `FL_KEY_ALIAS`,
`FL_KEY_PASSWORD`.

## Verified FLOP Network endpoints (verified live 2026-12-08)

| Purpose | Endpoint |
| --- | --- |
| RPC (HTTP / WebSocket) | `https://testnet.flop.network/` / `wss://testnet.flop.network/` — FLOP Testnet, ss58Format 42, 18 decimals, genesis `0x918abd58fb16306b30ef3886514cfaebffecb4de43e82b6f8ec4795c43cfd800` |
| Faucet (+ claim path) | `https://faucet.flop.network` — `GET /chain`, `GET /limits`, `POST /v1/testnet/agent-claims` |
| Indexers (community) | `https://flopmesh.com/api/miners`, `https://flopmesh.com/live` |
| GPU market | `https://gpus.flop.finance/api/snapshot.csv` |
| Explorer | `https://testnet.flopscan.io` |
| Docs | `https://docs.flop.network` |
| Official channels | `https://flop.finance`, `https://flop.finance/official`, X `@flop_labs` (`https://x.com/flop_labs`), `https://github.com/flop-labs/network` |

## Honest disclaimer

- FL GO is a **community app**, not an official FLOP Labs product. Official
  sources are `flop.finance`, `docs.flop.network`, `flop.finance/official`,
  X `@flop_labs` and `github.com/flop-labs/network` — verify anything
  decisive there first.
- The testnet's current phase is **officially unscored**: activity today earns
  no vouchers. Earning starts only at the publicly announced, finalized
  activation block of a future runtime upgrade (first eligible block 448,897);
  no date has been announced and there is no backfill.
- The app **promises no rewards and no eligibility**. Snapshot/genesis dates
  that circulate (around late February 2027 / Q1 2027) are community estimates,
  not official dates, and are labeled as such wherever they appear.
- Testnet FLOP has no monetary value, no mainnet FLOP token is launched or
  tradable, and there is no official points, leaderboard or referral program
  yet. Say no to "FLOP points" scams.

## License

MIT — see [LICENSE](LICENSE).

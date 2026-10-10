# Roadmap gates S4–S10

Vertical slice S0–S3 land Companion handshake, VaultBridge, currency rewards, and mailbox. Later gates below are **entry criteria**, not vague wishlists. Each gate fails closed: missing proof keeps the feature disabled.

## S4 — Discord hub (required link + bidirectional chat)

**In scope:** DiscordSRV-backed account link (mandatory for join after opt-in window policy), bidirectional Minecraft↔Discord chat, presence cache for TAB, redacted catch-up stubs without media upload.

**Gates**
- Identity binding: Minecraft UUID ↔ Discord user ID maps to exactly one active `person_id` via identity registry revision; conflicts tombstone and revoke sessions.
- No Discord body sent to external AI until no-training / retention contract confirmed; otherwise extractive/self-hosted catch-up only.
- Chat path never blocks Paper main thread on HTTP; circuit breaker opens without stopping gameplay chat fallback.
- Privacy: invisible treated as offline; private VC / custom status off by default.
- Image upload remains **out of scope** (I-005 / media milestone).

**Evidence:** link/deny matrix logs, dual-chat latency sample, registry revision adopt proof.

## S5 — Jobs Reborn + AxMinions (no seller)

**In scope:** `FuguJobsBridge` intercepts `JobsPaymentEvent` MONEY→0 and posts SOURCE via Core async API; Jobs XP/points stay in Jobs; AxMinions basic place/work without auto-sell.

**Gates**
- CMILib + Paper 26.2 + Jobs simultaneous smoke (Q-057).
- Vault money path unused for Jobs payouts; only Fugu ledger posts currency.
- Minion work does **not** double-pay Jobs by default.
- AxMinions seller / advanced economy hooks disabled until dedicated bridge design.
- Artifact SHA-256 pinned in `artifacts.lock.json` (no `UNVERIFIED_PLACEHOLDER` in production BOM).

**Evidence:** payment event traces showing MONEY=0 + Core operation id; minion/Jobs non-double-pay case matrix.

## S6 — Market / QuickShop (or chest-shop substitute)

**In scope:** QuickShop-Hikari spike → `FuguQuickShopBridge`, or in-house sign/chest shop if API unfit.

**Gates**
- Escrow / hold-capture via Core; no direct inventory↔Vault sync writes on main thread waiting COMMIT.
- Quote identity + expiry; cancel/refund paths with operation status replay.
- Price oracle reads are projections only; not ledger truth.
- Partial JAR rollback forbidden; shop schema classified on platform manifest.

**Evidence:** buy/sell/cancel golden paths; stale epoch reject; restore rehearsal for shop plugin DB in backup epoch.

## S7 — Gacha / casino

**In scope:** Typed gacha pulls and casino wagers with mailbox delivery; no client-side RNG authority.

**Gates**
- Stake COMMIT before resolution; `casino_wager_status` requires stake/result/payout operation proofs.
- Unknown COMMIT outcome → `UNKNOWN`/`MANUAL_REVIEW`, never blind retry to `PAID`.
- SOURCE caps for tickets/tokens; composite rewards use single idempotency key.
- High-value repair/quarantine requires D-019 step-up (dual approval when policy demands).

**Evidence:** crash-before-commit / duplicate-submit harness runs; wager status transition table.

## S8 — RPG progression

**In scope:** Lifetime / day-scaled difficulty hooks, skill XP separation from Jobs XP unless Q-072 decides otherwise, bags/minion progression alignment.

**Gates**
- Progression writes go through versioned Core/entitlement APIs; no parallel shadow XP ledger for currency.
- Difficulty day counter survives restart with control fence; maintenance does not auto-ACTIVE.
- Creative/admin/cancelled events excluded from progress counters.

**Evidence:** day rollover tests; Jobs XP inclusion decision recorded; bag capacity entitlement claim path.

## S9 — Media gateway

**In scope:** External `MediaGateway` process for HTTPS upload/download, MIME/magic checks, re-encode, EXIF strip, scan, TTL assets; Companion receives metadata + short-lived tokens only.

**Gates**
- No image binary on plugin messaging channels.
- Paper never decodes untrusted media on-heap; sandbox quotas and circuit breakers enforced.
- Signed tokens bind `deployment_id` / audience / expiry; replay rejected.
- Discord image preview remains behind I-005 acceptance.

**Evidence:** malware/oversized reject fixtures; token expiry tests; gateway kill → gameplay continues.

## S10 — AI workers (proposal-only)

**In scope:** `EconomyProposalWorker` and optional catch-up summarizer as separate OS processes; proposals only, no game-state write credentials.

**Gates**
- Workers receive anonymous aggregates or redacted fragments only; no Fugu DB credentials.
- Core validates `worker_job_status` authenticity before any policy apply; humans approve economic changes per D-019.
- Queue overflow drops low-priority presence/preview first; never drops financial events.
- Training/retention contract still required before third-party LLM Discord content.

**Evidence:** worker kill/rejoin; forged result rejection; dual-approval apply path for a sample proposal.

## Cross-cutting (every gate)

- Bridges depend on `:fugu-core-api` only for stateful work; no SQLite imports in bridge modules.
- `deployment_id` vs `client_contract_id` remain distinct; Companion rejects contract mismatch, not deployment-only drift.
- Backup epochs include Fugu DB, world/playerdata, manifest, controller store, and stateful plugin data declared for that release.

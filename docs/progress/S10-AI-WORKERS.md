# S10 — AI workers（proposal-only）

更新: 2026-10-10  
状態: **S10-3 LIVE PASS（S10 縦スライス完了）**。経済モデルは **2026-10-10 Jev に変更**（[B-058 CLOSED](../batches/B-058-JEV-PRICE.md)）  
親ロードマップ: [S5-S10-IMPLEMENTATION.md](S5-S10-IMPLEMENTATION.md)  
ゲート原文: [ROADMAP-S4-S10.md](../ROADMAP-S4-S10.md) §S10  
設計: [plans/05-ECONOMY-GOVERNOR.md](../../plans/05-ECONOMY-GOVERNOR.md) §10 / D-013 / D-019 / D-047 / D-051

## Outcome

経済 AI は **別 OS プロセス**の `EconomyProposalWorker` が匿名 aggregate だけを見て **proposal document** を返す。Paper / Core は schema・署名・deployment を検証し、**DB credential も残高 write も worker に渡さない**。適用は人間承認（D-019）経路のみ。

## Entry

| 条件 | 状態 |
|------|------|
| S9 Media 境界（外部 process）の前例 | **PASS** |
| D-019 dual approval フル | **deferred（D-022）** — S10-0 は OP 2名 stub |
| Jev API キー | **任意** — `typesafe-api-key.txt` / `TYPESAFE_API_KEY`。未設定時は heuristic フォールバック。2026-08 の Kimi キー経路は経済 worker から外した |
| training/retention 契約 | **deferred** — 第三者 LLM へ Discord 生文は送らない（経済は匿名 aggregate のみ） |

## Exit（S10 全体・本番有効化）

- worker に Fugu DB / Paper API / Currency Core 資格情報なし
- 匿名 aggregate または redact 断片のみ入力
- Core が result authenticity 検証後だけ `worker_job_status` 前進
- 経済変更は D-019 risk tier + human approval
- worker kill → ゲーム継続（AI 提案だけ停止）

## Deferred

- Catch-up summarizer worker（別キー）
- フル dual approval / step-up（D-022）— S10-3 は dual stub → Oracle
- `worker_job_status` durable coordinator 全面
- shop/村人への Oracle 購読配線（消費側）— **村人 + shop LIVE PASS** → [VILLAGER-ORACLE.md](VILLAGER-ORACLE.md) / [S6-F-SIGN-SHOP.md](../ops/S6-F-SIGN-SHOP.md)

## フェーズ

| ID | 内容 | 状態 |
|----|------|------|
| **S10-0** | 契約/threat + Worker stub（fixture）+ Paper 検証/偽造拒否/kill 耐性 + 承認 stub | **LIVE PASS（2026-08-09）** — dual approve → ACCEPTED_STUB |
| **S10-1** | 匿名 aggregate export（Core）→ worker | **LIVE PASS（2026-08-09）** — export+pull live obs |
| **S10-2** | 外部モデル接続 + schema strict（±3% / forbidden） | **LIVE PASS（2026-08-09）** — 当時 kimi=true。**2026-10-10 Jev に変更** |
| **S10-3** | guardrail 内 Oracle 適用（dual stub 後） | **LIVE PASS（2026-08-09）** — diamond 100→102 / iron 10→10.2 |

## S10-0〜S10-3 成果物

| 部品 | 役割 |
|------|------|
| `AnonymousAggregateService`（Core API） | PII なし snapshot |
| `PriceOracleService`（Core API） | version 付き価格カタログ（残高非接触） |
| `ProposalSchemaValidator` | 決定論 schema + 価格 ±3% |
| `fugu-economy-proposal-worker` | Jev または heuristic → 署名付き proposal |
| `fugu-proposal-bridge` | export / pull / dual → Oracle apply |
| `/fuguai prices` | Oracle カタログ表示 |

**境界:** worker に DB 資格情報なし。Bridge は ServicesManager 経由のみ。残高 write なし。guardrail 外は適用しない。フル D-019 step-up は後続。

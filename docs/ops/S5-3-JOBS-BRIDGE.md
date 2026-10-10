# S5-3 LIVE — FuguJobsBridge

親: [S5-JOBS-AXMINIONS.md](../progress/S5-JOBS-AXMINIONS.md)

## 起動前

1. `/stop`（サーバ停止）
2. `plugins/FuguSpikeJobs.jar` が残っていたら削除（Bridge に置き換え済み）
3. `start.bat`

起動ログで `FuguJobsBridge enabled` と `Registered ControlPlaneService` を確認。

> **ClassLoader 注意（2026-08-06 修正）**: Bridge は `fugu-core-api` を shade しない。`DROP missing-services` は旧 fat jar の症状。thin jar を stage し直してから再起動すること。

## 手順

```text
/plugins
/fugu balance
（Woodcutter 等で作業）
/fugujobs
/fugu balance
```

## 期待

| チェック | 期待 |
|----------|------|
| plugins | `FuguJobsBridge` 緑、`FuguSpikeJobs` なし |
| `/fugujobs` | `OK player=... minor=... operation=...` |
| balance | 作業前より **増える**（Core SOURCE） |
| ログ | `[FuguJobsBridge] jobs_pay OK ...` |

結果をくれれば S5-3 をクローズする。

## LIVE 結果（2026-08-07）

**PASS** — 友達 `poterian0818` / Spike なし

- `/fugujobs`: `OK` minor=300 + 100、operation 2件
- balance: **1.00 → 5.00**
- `DROP missing-services`: なし
- 証拠: `distribution/spikes/evidence/s5-jobs-axminions/s5-3-live-2026-08-07.json`

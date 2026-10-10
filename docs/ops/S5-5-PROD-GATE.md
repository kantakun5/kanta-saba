# S5-5 — 統合・復旧・本番 gate

親: [S5-JOBS-AXMINIONS.md](../progress/S5-JOBS-AXMINIONS.md)  
ゲート原文: [ROADMAP-S4-S10.md](../ROADMAP-S4-S10.md) §S5

## Exit 対応表

| Exit 条件 | 証拠 / 状態 |
|-----------|-------------|
| Jobs MONEY → Fugu SOURCE + operation id | S5-3 LIVE PASS |
| seller 無効・Jobs 非二重 | S5-4 LIVE PASS |
| main thread で COMMIT/Future 待ちしない | S5-2 unit + LIVE `/fugu asyncreward` |
| artifact SHA pin（UNVERIFIED なし） | `artifacts.lock.json` — Jobs/CMILib/AxMinions/LuckPerms 再検証 OK |
| restart | **LIVE**（下の R1） |
| backpressure | unit `CurrencyCoreAsyncPostingTest.asyncQueueFullFailsClosed…` PASS |
| 依存停止 | **LIVE**（下の R2） |
| backup·restore 分類 | パス記録済み（下の Backup） |

## LIVE（短時間・友達可）

### R1 — restart 生存

1. `/fugu balance` をメモ
2. lumber ミニオンが置いてあることを確認
3. `/stop` → `start.bat`
4. 参加して:
   - 残高が同じ（または login-reward のみ差）
   - ミニオンが残っている
   - 木を切ると `/fugujobs` に `OK … operation=`
   - seller 設置は拒否されたまま

### R2 — JobsBridge 依存停止（fail-closed）

1. `/stop`
2. `plugins/FuguJobsBridge.jar` を一時リネーム（例: `.off`）
3. 起動 → ジョブ作業
4. 期待: **残高が増えない**（Vault sync は D-017 拒否。Bridge 無しでは台帳に載らない）
5. jar を戻して再起動 → 給料が再び載る

※ 本番では Bridge を止めない。gate 証跡用の一時テスト。

## LIVE 結果（2026-08-08）

**PASS** — 運用確認（R2 の before/after 数値は未記録）

- R1: 再起動後も `jobs_pay OK` + seller 拒否
- R2: Bridge 無しで給料が入らないこと・復帰を運用者が確認
- 証拠: `distribution/spikes/evidence/s5-jobs-axminions/s5-5-live-2026-08-08.json`

## Backup epoch（分類）

| Store | Path | 参加 |
|-------|------|------|
| FuguCore | `plugins/FuguCore/fugu-core.db` | 必須 |
| Jobs | `plugins/Jobs/jobs.sqlite.db` | 必須（irreversible） |
| AxMinions | `plugins/AxMinions/data.mv.db` | 必須（irreversible） |
| LuckPerms | `plugins/LuckPerms/` | 推奨 |
| controller | `controller/desired-state.json` | 必須 |

Restore は上記を**一式**で戻す（部分 jar だけ戻さない）。

## BOM 本番プラグイン（S5）

`FuguCore`, `FuguJobsBridge`, `FuguDiscordHub`(任意), `Jobs`, `CMILib`, `AxMinions`, `LuckPerms`, `Vault`, `PlaceholderAPI`, `TAB`, `DiscordSRV`(任意)

**載せない:** `FuguSpikeJobs`

## Deferred（S5 有効化後も別相談）

seller / ミニオン課金 Bridge、金額・税率・Governor、offline simulation

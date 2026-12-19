# B-243a Gate 2B（Wave 3B）独立パトロール＆静的検証記録

- 実施日: 2026-12-15
- ブランチ: `feat/b243-legacy-plugins`
- 対象: 独立隔離サンドボックス検証ハーネス・Node.js 5 シナリオ・DNS ガード・台帳・`stage-prod-26.2.ps1`・`fugu-qol` Step 4-4 観測フック
- 実施範囲: 静的構文検査・C# コンパイル検査・`:fugu-qol:test :fugu-qol:jar`・完全読取専用独立パトロール（実機起動・シード読取・WFP/FW 操作・本番/`slot-1..3` 接触はすべて未実施）

## 1. 変更・新規ファイル

- `distribution/scripts/stage-prod-26.2.ps1`（`$StageNext` 3 箇所へ `FuguQoL` 追加のみ）
- `distribution/scripts/verify-b243a-sandbox.ps1`（新規・純 7-bit ASCII・PS 5.1 互換・非動的 WFP / Job Object / LogKillWatcher / Step 4-1〜4-4 全工程）
- `distribution/live-test/sandbox-dns-guard.mjs`（新規・ESM/CJS 両系 `--import` DNS ガード・fail-loud＋自己検証）
- `distribution/live-test/scenarios/b243a-load-baseline.mjs`（新規・負荷比較 B・実ボット負荷・60s＋独立 1,200 tick 窓）
- `distribution/live-test/scenarios/b243a-qol.mjs`（新規・非 OP 2-Bot 17 ステップ・E-01/E-02/Q-01〜Q-23・`DIAG-METRICS-GATE`）
- `distribution/live-test/scenarios/b243a-q22-claim.mjs`（新規・再起動後 Q-22 claim 2 ステップ）
- `distribution/live-test/scenarios/b243a-qol-op.mjs`（新規・隔離 OP `fugubot3` 単体 4 ステップ）
- `distribution/live-test/scenarios/b243a-dragon-kill.mjs`（新規・Step 4-4 ①-B 専用エンドラ討伐ドライバ 4 ステップ）
- `distribution/live-test/scenarios/b243a-expected-cases.json`（新規・5 シナリオ 31 ケース 1:1 同期台帳＆3 系統分離定義）
- `fugu-qol` 観測フック追加（`QolCommand.java` `/qol dragon status` 同期 RCON 返却＆`/qol ops resolve` `CONFIRMED_PAID`/`CONFIRMED_UNPAID_VOID` 互換、`DragonRewardsService.java`、`FuelChunkLoaderService.java`・`ConcreteMixerService.java` `[QOL-LIFECYCLE]` ログ＋単体テスト）

## 2. 静的検証結果

| 対象 | 検証手段 | 結果 |
|---|---|---|
| `stage-prod-26.2.ps1` | PowerShell Parser (`ParseFile`) | **PASS** (`errors=0`) |
| `verify-b243a-sandbox.ps1` | PowerShell Parser (`ParseFile`) / 非 ASCII 検査 / インライン C# 3 ブロック `Add-Type` コンパイルのみ / 純粋関数検証 | **PASS** (`errors=0`, 非 ASCII `0 bytes`, C# `3/3 errors=0`) |
| Node.js 6 `.mjs` + 台帳 | `node --check` / 台帳 1:1 整合（5 シナリオ 31 ケース＋`budgetMs`） / `compactDetail` ＆ DNS ガード単体プローブ / `run.mjs` SHA-256 無改変確認 | **PASS**（全件合格、`run.mjs` 無改変、人間 OP 5 名参照 0） |
| `fugu-qol` | `:fugu-qol:test :fugu-qol:jar --no-daemon` | **PASS** (`BUILD SUCCESSFUL`, failures=0) |

## 3. 独立パトロール結果（完全読取専用）

### 初回パトロール（Wave 3B）
- **Patrol H1（Muse Ember 1.1）**: `HOLD`（`P0=4 / P1=13 / P2=16`）— ローカル Windows SDK ヘッダ実照合で WFP 定数 3 件・`LogKillWatcher` CS0266 等を事前捕捉
- **Patrol H2（Muse Ember 1.1）**: `HOLD`（`P0=0 / P1=17 / P2=12`）— シナリオ偽陽性 PASS・ハードコード `true`・負荷 RCON 代替等を捕捉
- **Patrol H3（SubQ Savant 1.4）**: `HOLD`（`P0=0 / P1=13 / P2=18`）— `FWPM_FILTER0` 16-byte union ずれ・台帳/SPI/`process_start_ms`/`ops.json` 契約・`/qol dragon status`・`[QOL-LIFECYCLE]` 欠落を捕捉

### 是正後・最終サインオフパトロール
- **Final Patrol H1（Muse Ember 1.1）**: **`PASS`（`P0=0 / P1=0 / P2=5`）**
- **Sign-off Patrol A（Muse Ember 1.1）**: **`PASS`（`P0=0 / P1=0 / P2=0`）**
- **Sign-off Patrol B（SubQ Savant 1.4 横断レッドチーム）**: **`PASS`（`P0=0 / P1=0 / P2=0`）**

## 4. 判定

**Gate 2B 合格（`P0=0 / P1=0`）**。次はユーザーの Gate 3 個別承認（不変シード読取・単回 UAC による非動的 WFP 遮断・独立隔離実機実行）を得てから Step 4-1〜4-4 を実行する。

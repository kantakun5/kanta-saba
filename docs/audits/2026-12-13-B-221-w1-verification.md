# B-221 Wave 1（G1）検証証跡

## メタデータ（§5.3 必須項目）

| 項目 | 値 |
|---|---|
| **ゲート** | `G1 Wave 1`（`B-221a` バックアップ/復元基盤 ＋ `B-221e` 秘密管理/プリフライト） |
| **検証日時 (UTC / JST)** | `2026-12-14T19:13:48Z` – `2026-12-14T19:17:49Z`（`2026-12-15 04:13–04:17 JST`） |
| **`planSha256`** | `45ACEC48947968DB08530E379E4ACE1873F79BC8153E6272D075FBDCEC2F4484`（`docs/batches/B-221-IMPL-INFRA-FOUNDATION.md` 凍結原本・不変確認済み） |
| **`masterPlanSha256`** | `764920A51091F5788AC407DDD0BEE657D8BEF0A08A16168F2FA15412BEA85246`（`docs/ops/INFRASTRUCTURE-MASTER-PLAN.md` 凍結原本・不変確認済み） |
| **`commitSha`（基線）** | `8f756b6ddd9fa69cb69b860b9e4efb4e591ee41a`（ブランチ `feat/b221-infra-impl`、worktree `wt-b221-infra-impl`） |
| **`runId`** | `g1-slot3-b1` / `g1-slot3-r1` / `g1-slot3-gs1` / `g1-slot3-b2` / `g1-slot3-r2` / `g1-slot3-gs2` / `g1-fresh-r3` / `g1-fresh-gs3` |
| **`coordLeaseId`** | `lease-f9e0cde01362`（owner=`ses-b221-infra`, resource=`verify-server`, slot=`slot-3`, port=`1125/25577`、開始前〜全 3 Run 完了まで 5 時点で継続所有を実測確認後、解放済み） |
| **`targetClass`** | 合成データ専用（`slot-3` 既存ディレクトリは一時リネーム退避し非合成源を一切参照せず、検証後に原状復帰；`FRESH_INIT` 隔離一時先） |
| **`preState` → `postState`** | Run 1: `MANAGED → MANAGED` / Run 2: `MANAGED → MANAGED` / Run 3: `FRESH_INIT → MANAGED` |
| **復元完了判定** | **PASS（2 回連続 `COMPLETE_COLD` 一式復元 ＋ `FRESH_INIT` `archiveEpoch > committedEpoch` 単調進行実証）** |
| **本番・`slot-1` 非接触** | 確認済み（`C:\Users\12100f\Desktop\26.2 - コピー`、`C:\Users\12100f\Desktop\26.2`、`pins.json`、本番 Gateway・playit すべて未接触） |

---

## 1. 自動テスト・静的ゲート証拠（G1 ①〜④）

| # | 検証項目 | コマンド | 結果 |
|---|---|---|---|
| ① | ProposalBridge 秘密境界単体テスト | `.\gradlew.bat :fugu-proposal-bridge:test --rerun-tasks --no-daemon` | **BUILD SUCCESSFUL（0 fail）**（実パス封じ込め・junction 脱出拒否・`InvalidPathException` 捕捉・旧 1 引数コンストラクタ除去・dev/プレースホルダ大小文字統一） |
| ②-a | `.gitignore` 14 パターン＋`!*.example` | `git check-ignore -v ...` | **PASS**（全 14 パターン保護、`.gitignore:98:!*.example` で `foo.secret.example` / `.env.example` / `proposal-secret.txt.example` の非無視を確認） |
| ②-b | 既追跡秘密/DB ゼロ検査 | `git ls-files` 正規表現監査（`*.example` 除外） | **PASS（0 件）** |
| ③ | バックアップ/復元・排他・負対照スイート | `node distribution/scripts/test-b221a-backup-restore.mjs` | **54/54 PASS（0 fail）**（SQLite 11 種＋H2 1 種・非 DB 63 件・Cooking 8/5・4 区分完全真理表・Step 0〜4 クラッシュ再開・`evacuation-complete`・CRLF/LF 保持・制御パス拒否・ReparsePoint 非作用・`HWM_RECOVERY`・カナリア非露出） |
| ④ | プリフライト Read-Only 監査スイート | `node distribution/scripts/test-b221e-preflight.mjs` | **375/375 PASS（0 fail）**（2 プロファイル×正規 11 系統＋`SEC_MAP_GW` 集約・bat `set` 変数展開・制御セグメント拒否・Reparse/読取不能 Fail-Closed・Map `production=true`＆モック両立禁止・`CONFIG_ID` 実効値ハッシュ・秘密/長さ/指紋/フルパス非露出） |

---

## 2. 5 種証拠の分離記録（§5.2 準拠）

### 証拠① `VerifyOnly`（非起動完全性・負対照）
- `test-b221a-backup-restore.mjs` にて以下をすべて独立に実証済み：
  - DB 未完了 0 件かつ保全・独立照合なしの Cooking ジャーナル空/不在を `COOKING_JOURNAL_EMPTY_UNVERIFIED` で拒否
  - 外部 HWM のみ残存／別予約証跡のみ残存の中断で値を再利用せず焼却下限を適用
  - 破損 manifest・`HOT_DIAGNOSTIC` アーカイブ・未知余剰ファイル・制御セグメント迂回・ReparsePoint・`slot-1`/本番ターゲットへの無書込拒否
  - WAL 事前 `PRAGMA journal_mode` 判定・`(busy, log, checkpointed)` 負値/不一致拒否

### 証拠② 復元起動（単調 `controlEpoch` ＋ `Invoke-FuguGuardedStart`）

予約済み `slot-3`（`lease-f9e0cde01362` 継続所有）および `FRESH_INIT` 隔離先での合成 `COMPLETE_COLD` 一式復元 2 回連続＋初回隔離復元結果：

| Run | 対象 | `preState` → `postState` | `captureId` | `archiveEpoch` → `restoredEpoch` | `generationId` (先頭 16 桁) | `Invoke-FuguGuardedStart` | 枠所有確認 |
|---|---|---|---|---|---|---|---|
| **Run 1** | `slot-3` | `MANAGED → MANAGED` | `capture-20261214191355-dd34a3c1` | `1 → 2`（単調増加） | `21fc0d67c85e11be...` | **PASS**（`registrationVerified=true`・マーカー実在） | `before-rename` / `run1-before-backup` / `run1-after-restore` OK |
| **Run 2** | `slot-3` | `MANAGED → MANAGED` | `capture-20261214191531-82f73ef5` | `2 → 3`（単調増加） | `21fc0d67c85e11be...` | **PASS**（`registrationVerified=true`・マーカー実在） | `run2-after-restore` OK |
| **Run 3** | `FRESH_INIT` 隔離先 | `FRESH_INIT → MANAGED` | `capture-20261214191531-82f73ef5` | `2 → 3`（`archiveEpoch > committedEpoch(0)`） | `21fc0d67c85e11be...` | **PASS**（`registrationVerified=true`・マーカー実在） | `run3-after-fresh-restore` OK |

### 証拠③ パック有効とクライアント配信/適用
- **未検証（Wave 1 スコープ外）**: 配布 ZIP・JAR・実クライアント適用および 3 パック系統個別確認は Wave 2（G2A）で別途検証する。

### 証拠④ 残高・インベントリ/装備現物・未決済台帳・DB・ワールドの 3 者実照合表

各 Run で「取得前（Before）」「アーカイブ内実体（Archive）」「破壊→復元＆起動後（Restored）」の 3 者を実測照合し、全項目で完全一致を確認：

| Run | 資産区分 | 取得前（Before） | アーカイブ（Archive） | 復元・起動後（Restored） | 判定 |
|---|---|---|---|---|---|
| **Run 1** | 残高 DB（`fugu-core.db` `player_marker.balance_cents`） | `125000` | `125000` | `125000` | **一致** |
| **Run 1** | 装備 DB（`fugu-core.db` `player_marker.inventory_json`） | `["sword-125000"]` | `["sword-125000"]` | `["sword-125000"]` | **一致** |
| **Run 1** | バッグ現物（`plugins/FuguBags/bags.yml` SHA-256） | `6e9ac041...f60ab53` | `6e9ac041...f60ab53` | `6e9ac041...f60ab53` | **一致** |
| **Run 1** | プレイヤー現物（`world/playerdata/<uuid>.dat` SHA-256） | `c2fbc540...4515fd8` | `c2fbc540...4515fd8` | `c2fbc540...4515fd8` | **一致** |
| **Run 1** | 未決済 DB（`cooking.db` `pending_deliveries.coins_paid`） | `450` | `450` | `450` | **一致** |
| **Run 1** | 未決済台帳（`FuguTrade/pending-items.yml` SHA-256） | `58a31d70...27c8fa3` | `58a31d70...27c8fa3` | `58a31d70...27c8fa3` | **一致** |
| **Run 1** | 料理ジャーナル（`cooking-durability-journal.jsonl` SHA-256） | `a4043268...69fd4d8` | `a4043268...69fd4d8` | `a4043268...69fd4d8` | **一致** |
| **Run 1** | ワールド（`world/level.dat` SHA-256） | `a4906a4d...138822c` | `a4906a4d...138822c` | `a4906a4d...138822c` | **一致** |
| **Run 2 / Run 3** | 残高 DB（`fugu-core.db`） | `250000` | `250000` | `250000` | **一致** |
| **Run 2 / Run 3** | 装備 DB（`fugu-core.db`） | `["sword-250000"]` | `["sword-250000"]` | `["sword-250000"]` | **一致** |
| **Run 2 / Run 3** | バッグ現物（`bags.yml` SHA-256） | `81450087...42ad352` | `81450087...42ad352` | `81450087...42ad352` | **一致** |
| **Run 2 / Run 3** | プレイヤー現物（`playerdata/<uuid>.dat` SHA-256） | `d10056cc...fd983f4` | `d10056cc...fd983f4` | `d10056cc...fd983f4` | **一致** |
| **Run 2 / Run 3** | 未決済 DB（`cooking.db`） | `900` | `900` | `900` | **一致** |
| **Run 2 / Run 3** | 未決済台帳（`FuguTrade/pending-items.yml` SHA-256） | `ba0de78c...28d3331` | `ba0de78c...28d3331` | `ba0de78c...28d3331` | **一致** |
| **Run 2 / Run 3** | 料理ジャーナル（`cooking-durability-journal.jsonl` SHA-256） | `69ea5663...1924b44` | `69ea5663...1924b44` | `69ea5663...1924b44` | **一致** |
| **Run 2 / Run 3** | ワールド（`world/level.dat` SHA-256） | `744fdacd...7d7cbdc` | `744fdacd...7d7cbdc` | `744fdacd...7d7cbdc` | **一致** |

### 秘密再供給分類結果（`secret-resupply.ps1` → `prod-preflight-check.ps1 -Profile prod-readiness`）

全 3 Run にて外部ファイル 10 種＋インライン必須 3 キー（`rcon.password` / `daily-challenge-secret` / `BotToken`）を合成再供給後、`prod-preflight-check.ps1 -Profile prod-readiness` を実行し全項目 PASS（秘密値・長さ・指紋・フルパス・カナリア文字列の非露出を確認）：
- `PROFILE=prod-readiness` / `OVERALL=PASS` / `CONFIG_ID=fc6e96b8c6a43a2b1c66c513a3eab2614226ad4d4f5b56196d08170df8786e32`
- 正規 11 系統（`SEC_MEDIA_GW`, `SEC_PROPOSAL`, `SEC_KIMI`, `SEC_TYPESAFE`, `SEC_SARASHINA`, `SEC_COOK_VISUAL`, `SEC_SOUNDBOARD`, `SEC_MEDIA_WEBHOOK`, `SEC_MAP_INTERNAL`, `SEC_MAP_WEB`, `SEC_CORE_MISC`）＋集約表示 `SEC_MAP_GW`：すべて `PASS OK`
- `UNRESUPPLIED_PLACEHOLDER`：0 件

### 証拠⑤ 独立パトロール判定者記録
- 独立パトロール記録: [2026-12-13-B-221-w1-patrol.md](2026-12-13-B-221-w1-patrol.md)（独立 3 並列 `Muse Ember 1.1` ＋異モデル単独探索 `SubQ Savant 1.4` すべて **`VERDICT: PASS / P0=0 / P1=0`**）

# 独立パトロール監査レポート: T-DOCS-REFRESH

- **監査日**: 2026-12-05
- **監査対象ブランチ / worktree**: `feat/docs-onboarding-refresh`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\docs-refresh`）
- **監査担当**: 独立パトロール（Gemini 4 Neon / 対象 14 ファイル無変更・本レポートのみ作成）
- **最終判定**: **`PASS`**（**P0: 0 件 / P1: 0 件 / P2: 2 件**）

---

## 1. 監査対象（全 14 ファイル）と実測サイズ（観点 6）

| # | ファイル | サイズ (Bytes) | サイズ (KB) | 上限目標 | 判定 |
|---:|---|---:|---:|---|---|
| 1 | `AGENTS.md` | 4,477 | 4.37 KB | ~4 KB | OK |
| 2 | `docs/NEXT-CONTEXT.md` | 8,128 | 7.94 KB | **<= 10 KB** | **PASS** |
| 3 | `docs/OPENCODE-HANDOFF.md` | 12,226 | 11.94 KB | **<= 14 KB** | **PASS** |
| 4 | `docs/STATUS.md` | 23,045 | 22.50 KB | **<= 28 KB** | **PASS** |
| 5 | `docs/progress/STATUS-ARCHIVE-2026-08-11.md` | 58,157 | 56.79 KB | 無損失退避 | **PASS** |
| 6 | `README.md` | 8,688 | 8.48 KB | — | OK |
| 7 | `docs/README.md` | 5,951 | 5.81 KB | — | OK |
| 8 | `.cursor/rules/work-batch-plans.mdc` | 2,395 | 2.34 KB | — | OK |
| 9 | `docs/batches/README.md` | 1,825 | 1.78 KB | — | OK |
| 10 | `docs/ops/LIVE-TEST.md` | 17,001 | 16.60 KB | — | OK |
| 11 | `docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md` | 9,806 | 9.58 KB | — | OK |
| 12 | `docs/ops/VISUAL-CHECKS.md` | 16,557 | 16.17 KB | — | OK |
| 13 | `docs/ops/SERVER-SHOP-SMOKE.md` | 3,009 | 2.94 KB | — | OK |
| 14 | `docs/batches/T-DOCS-REFRESH.md` | 8,029 | 7.84 KB | — | OK |

---

## 2. 6 観点の機械検証・通読監査結果

### 観点 1: 相対 Markdown リンク全件検証 — **PASS**

- 全 14 ファイルの相対 Markdown リンク **計 281 件**（アンカー付きリンク: 0 件）を PowerShell スクリプトで全件検査。
- worktree 内で未存在と判定されたリンクは **6 件**のみで、すべて `docs/progress/STATUS-ARCHIVE-2026-08-11.md` 内の `.gitignore` 対象過去証拠ファイル（`../../distribution/spikes/evidence/...`、L236×2・L251×3・L286×1）。
- メインリポジトリ `C:\fugu-work` 側で全 6 件の存在を実測したところ **6/6 すべて実在（`main=True`）**しており、`docs/progress/` からの相対パス階層（`../`→`../../` 補正）も 100% 正確。
- したがって実質的なリンク切れは **0 件**。

### 観点 2: リポジトリ実態との事実整合性 — **PASS**

1. **40 モジュール一覧の機械突合**:
   - `settings.gradle.kts`（40 件）vs `README.md`（40 件・重複 0）vs `docs/STATUS.md`（40 件・重複 0）を比較し、**漏れ・余分・名称誤り 0 件（100% 一致）**。
   - `docs/OPENCODE-HANDOFF.md` L55 も「40 モジュール、`settings.gradle.kts`」と整合。
2. **廃止済み `fugu-server-shop`**:
   - 現役モジュール扱い **0 件**。すべての言及が「`B-142` で `fugu-villager-bridge` へ完全統合・廃止済み」または歴史記録注記（`SERVER-SHOP-SMOKE.md` 冒頭 `[!WARNING]` 含む）。
3. **旧情報・残骸の除去**:
   - アーカイブ除く現役 13 ファイルから `7596c9e` / `MiniMax` / 旧 1 台検証制約 / 旧エージェント構成（Grok・Composer・Haiku）/ 完了済みの古い「次は B-132〜135・B-121c 未着手・B-098 から」を機械検索し、**残骸 0 件**を確認（`LIVE-TEST.md` L5 の `T-LIVE-HARNESS.md` は初期ハーネス設計への参照注記として適切）。
4. **実スクリプト `param(...)`・スロットポートとの整合**:
   - ポート・優先度: `slot-1`（`1123`/`25575`/`8165-8167`, `priority=9`）、`slot-2`（`1124`/`25576`/`8265-8267`, `priority=1`）、`slot-3`（`1125`/`25577`/`8365-8367`, `priority=2`）が `fugu-coord.ps1`・`verify-slots-init.ps1` の定義と完全一致。
   - `fugu-coord.ps1`（`status` / `check-main-clean` / `lane-register` / `lane-done` / `reserve` / `acquire` / `release` / `block`）、`live-test.ps1`（`-Scenario` / `-Target "auto"` / `-Stage` / `-KeepServer` / `-NoShots` / `-Owner` / `-ReservationId` / `-EstimateMinutes 8 (+5)` / `-NoCoord` / `-CoordDir`、`ai-price`・`holdings`・`item-flows` 自動 `verify-server,media-gw` 確保）、`real-client-test.ps1`（`-Scenario` / `-Target "auto"` / `-BotUser fugubot1..3` / `-TimeoutSec 180` / `verify-server,gui-client`）、`stage-prod-26.2.ps1`（`-Target auto` / `-StageNext` 等 / `-SkipCoord` / `-ResetCoreConfig` / `-ApplyLevelledMobsRules` / `FuguServerShop.jar` 自動削除）、`verify-slots-init.ps1`（`-Refresh` / `FuguRpg` `hunt.model-pack-port` 分離）、`rollback-26.2.ps1`（`-Target` / `-BackupDir` / `-AllowProduction` / `-DryRun` / SHA-256 照合 / epoch 安全前進）すべて実コードと完全一致。
5. **ランタイム・ピン値 & `B-136`/`B-145` 目視項目**:
   - ピン（Paper `26.2-87` / VaultUnlocked `2.20.2` / DiscordSRV `1.30.5` / LuckPerms `5.5.65` / Jobs `5.2.6.6` / CMILib `1.5.9.6` / AxMinions `1.0.20` / LevelledMobs `4.5.3.2-b159` / ViaVersion・ViaBackwards `5.12.1` / `FuguCompanion-0.1.6-S9.jar` / `companion-required=false` / MediaGateway `http://practically-terrier.tun.ply.gg:58136` / 本番 `26.2 - コピー`・`25565`・`atoms-buy.tun.ply.gg`）は `distribution/artifacts.lock.json` および実環境と完全一致。
   - `USER-REAL-CLIENT-TEST-CHECKLIST.md` のコマンド・商人名（`/runes`・`/passives`・`/combat runexp <combat|life|job> <amount>`・458 ノード・74 キーストーン・ズーム `0.14x〜1.80x`・魂 4 流派名・`/shop` 別名 `servershop`/`ssho`・`/shop classic`・`/fuguvillager spawn general|blackmarket|potion`・`/fuguprice reset-to-table`・全 9 商人名/ID）は `plugin.yml` / `traders.yml` / `RuneTreeRegistry.java` / `CombatRuneTreeState.java` と完全一致。

### 観点 3: 禁止ルール・鉄則の無欠損（`T-DOCS-REFRESH.md` §2 ＆ `HEAD` 比較）— **PASS**

| 必須ルール / 鉄則 | 確認箇所 | 判定 |
|---|---|---|
| デザイン非介入（見た目・`docs/design/*-COPY.md`・サイト・素材・`refero-design`・仮文ルール） | `AGENTS.md` L15 / `OPENCODE-HANDOFF.md` L29-42 / `NEXT-CONTEXT.md` L73 | PASS |
| 計画書先行（`docs/batches/`、`.cursor/plans/` 非正本） | `AGENTS.md` L16 / `OPENCODE-HANDOFF.md` L130 / `.cursor/rules/work-batch-plans.mdc` L8-15 | PASS |
| 秘密保護（5 種・非閲覧/非出力/非コミット・サイズ/ハッシュのみ・`Copy-Item` のみ） | `AGENTS.md` L17 / `OPENCODE-HANDOFF.md` L118 / `NEXT-CONTEXT.md` L71 | PASS |
| 本番 `26.2 - コピー` 保護（その会話の明示 OK 時のみ・過去会話/計画書不可・Target 明示） | `AGENTS.md` L18 / `OPENCODE-HANDOFF.md` L119 / `NEXT-CONTEXT.md` L41-42, L70 / `STATUS.md` L96 | PASS |
| プレイヤー DB・`playerdata`・`bags.yml` 非コピー・非上書き・非移行 | `AGENTS.md` L19 / `OPENCODE-HANDOFF.md` L120 / `NEXT-CONTEXT.md` L72 / `STATUS.md` L96 | PASS |
| ボット `fugubot1`〜`fugubot3` 限定＆人の OP 名 5 名（`kanntakun05`/`poterian0818`/`kantatest`/`sato`/`ttmhs417`）禁止・`offline-mode` `127.0.0.1` 限定 | `AGENTS.md` L20 / `OPENCODE-HANDOFF.md` L121 / `LIVE-TEST.md` L74, L180 | PASS |
| `distribution/resourcepack/FuguGachaTickets.zip` 毎回除外＆無断 push 禁止 | `AGENTS.md` L21 / `OPENCODE-HANDOFF.md` L112 / `NEXT-CONTEXT.md` L77 | PASS |
| UAC（管理者昇格）絶対禁止・必須時は `NEEDS-ADMIN.md` 記録停止 | `AGENTS.md` L22 / `OPENCODE-HANDOFF.md` L124 / `NEXT-CONTEXT.md` L78 | PASS |
| 証拠なしの虚偽報告禁止（スクショ・実測ログ付きのみ「検証済み」） | `AGENTS.md` L23 / `OPENCODE-HANDOFF.md` L132 | PASS |
| Companion 鉄則（`gui.setScreen` のみ・`setScreenAndShow` 禁止・描画スレッド非ブロック・例外捕捉・`extractBackground` 1F 1 回・テクスチャ解放・稼働中 `.minecraft/mods` 上書き禁止・`src/clientBot/` 完全隔離） | `OPENCODE-HANDOFF.md` L147-155 / `NEXT-CONTEXT.md` L47, L76 / `LIVE-TEST.md` L165 | PASS |
| 凍結プロトコル 10 種（`HelloC2S 0.1.0` / `fugu:media_*` v1 / `FCS1` / `FCI1` / `FCM1` / `FCA1` / `FCT1` / `FCR1` / `FSH1` / `FSA1`） | `OPENCODE-HANDOFF.md` L156-165 / `NEXT-CONTEXT.md` L74 / `STATUS.md` L130 | PASS |
| `D-066` 停止 / `D-022` 後回し / `companion-required=false` 維持 | `OPENCODE-HANDOFF.md` L63, L99, L123 / `NEXT-CONTEXT.md` L42, L61 / `STATUS.md` L19, L78-79, L104 | PASS |

### 観点 4: 無損失退避の突合 — **PASS**

- `git show HEAD:docs/STATUS.md`（562 行）の退避対象 3 領域（2026-08〜11-07 完了ログ L58-197＋工程 15 残り L200-204、S0〜S10 検証サマリ L248-351、8/10 以降の積み上げ L402-562）を `docs/progress/STATUS-ARCHIVE-2026-08-11.md`（426 行）と UTF-8 で機械突合し、**欠落行 0 件**を確認（正規化後の差分 4 行は、見出し番号整形 1 件と `docs/progress/` 配下への相対リンク調整 3 件のみ）。
- `docs/STATUS.md` 本体からアーカイブへの導線を 4 箇所（L10 / L18 / L32 / L59）で明記。
- `git diff HEAD -- docs/ops/VISUAL-CHECKS.md` は冒頭 `[!NOTE]` 追加のみ（`+3 / -0`）、`git diff HEAD -- docs/ops/SERVER-SHOP-SMOKE.md` は冒頭 `[!WARNING]` 追加のみ（`+4 / -0`）であり、既存履歴の削除は **0 行**。

### 観点 5: スコープ逸脱・機密混入・フォーマット検査 — **PASS**

- `git status --short` / `git diff --stat`: 変更は対象 14 ファイルおよびテストログ `docs/audits/2026-12-05-T-DOCS-REFRESH-tests.log` のみ（`12 files changed, 558 insertions(+), 1188 deletions(-)` + 新規 3 ファイル）。`docs/design/`・Java/Gradle/PowerShell ソースコード・秘密ファイル・`distribution/resourcepack/FuguGachaTickets.zip` への変更は **0 件**。
- 秘密文字列検査（Discord Webhook URL / `sk-` / `ghp_` / `AIza` / `Bearer` トークン）: 全 14 ファイルで **0 件**。
- UTF-8 厳格デコード（`U+FFFD` 置換文字・NUL バイト含む）・未閉じコードフェンス検査: 全 14 ファイルで **異常 0 件**。
- Markdown テーブル列数整合検査: 現役 13 ファイルで **異常 0 件**（`STATUS-ARCHIVE-2026-08-11.md` L246 の `` `/media session|complete` `` は旧 `HEAD:docs/STATUS.md` 由来を無損失退避した既存表記）。

---

## 3. 指摘一覧（P0 / P1 / P2）

### P0（重大・マージ不可）

- なし（0 件）

### P1（要修正・マージ前解消）

- なし（0 件）

### P2（軽微・任意改善メモ／マージ可）

1. **`docs/STATUS.md` L44（`T-PARALLEL-COORD` 行の「Gradle 41 モジュール」表記）**
   - **根拠**: `docs/audits/2026-12-05-T-PARALLEL-COORD-gradle-test.log` を確認すると、`T-PARALLEL-COORD` 実行時は `B-142` マージ前のブランチであったため旧 `fugu-server-shop` を含む 41 サブプロジェクトが実際に実行されており、過去検証記録自体は事実。ただし同ファイル L115 の「現行モジュール一覧（40 モジュール）」と 1 つ違って見える。
   - **修正案（任意）**: `Gradle 41 モジュール（当時）` と補記すると初見の読み手の誤読を防げる。
2. **`docs/OPENCODE-HANDOFF.md` L154（Companion 既定キー表記の補足余地）**
   - **根拠**: 旧 `OPENCODE-HANDOFF.md` からの継承として `既定キー: ファイル送信 J（O はバニラフレンド）、クリップボード U、職スキル R / G` が維持されているが、`B-131` 以降は `G` キーが生活↔戦闘モード切替にも使われている（`USER-REAL-CLIENT-TEST-CHECKLIST.md` L21, L27）。
   - **修正案（任意）**: 次回更新時に `戦闘モード切替 G` や戦闘画面 `I` の位置づけを併記するとより明瞭。

---

## 4. 総合判定

- **P0**: 0 件
- **P1**: 0 件
- **P2**: 2 件
- **最終判定**: **`PASS`**

---

## 5. 追記: P2 反映後 最終差分確認（PASS / P0: 0 / P1: 0 / P2: 0）

- **確認日**: 2026-12-05
- **監査対象（4 ファイル）**:
  1. `docs/STATUS.md` L44: `Gradle 41 モジュール（当時）＆Patrol PASS` を確認。サイズ **23,057 B (22.52 KB)** <= 28 KB、相対リンク切れ 0 件。
  2. `docs/OPENCODE-HANDOFF.md` L154: 既定キー表記（ファイル送信 `J`、クリップボード `U`、職スキル `R`/`H`、戦闘モード切替 `G`、戦闘画面 `I`、スキル `Q`/`E`/`R`/`Z`/`X`、回避 `F`、ウルト `V`、マクロ `C`、視点 `K`/`L`）が `FuguCompanionClient.java` および `CombatKeyBindings.java` の全キー定義と 100% 一致。サイズ **12,370 B (12.08 KB)** <= 14 KB、相対リンク切れ 0 件。
  3. `docs/audits/2026-12-05-T-DOCS-REFRESH-verification.md`: 実測バイト数・合計（更新 12 ファイル `113,264 B` / Tier 1 `48,032 B` / アーカイブ `58,157 B`）、テストログ実測（`test-parallel-coord.ps1` `18/18`・`test-stage-epoch-rollback.mjs` `15/15`・`gradlew` `BUILD SUCCESSFUL`）、リンク監査結果、未検証範囲（§3）の明記すべて事実と一致、相対リンク切れ 0 件。
  4. `docs/batches/T-DOCS-REFRESH.md`: `CLOSED PASS` 化および DoD・監査資料リンク 3 件（`patrol.md` / `verification.md` / `tests.log`）すべて実在、相対リンク切れ 0 件（4 ファイル合計 76 リンク中 0 件）。
- **最終差分判定**: **`PASS`**（**P0: 0 件 / P1: 0 件 / P2: 0 件**、スコープ外変更なし）

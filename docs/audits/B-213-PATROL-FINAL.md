# B-213 最終独立パトロール監査レポート（Final）

- **監査対象**: Batch B-213（Fugu Raid `/menu` インライン統合＋専用 Companion UI 案C 石造り v2）
- **作業ディレクトリ**: `C:\fugu-wt\wt-b213-raid-menu-companion-ui`（ブランチ `feat/b213-raid-menu-companion-ui`）
- **監査日**: 2026-12-09
- **監査官**: Gemini 4 Neon（独立パトロール）
- **総合判定**: **完全 PASS（`P0=0 / P1=0 / P2=0 / P3=0`・P2-1 解消済み）**
- **検出件数**: `BLOCKER (P0): 0` / `MAJOR (P1): 0` / `MINOR (P2): 0`（初回検出 P2-1 解消済み） / `NIT (P3): 0`

> **Visual QA 範囲の明記（証拠規律）**: OpenCode の `read` ツールは `ag-local-bridge` 経由モデルでは PNG 画像入力に非対応のため、本レポートでは**画像の直接目視によるレイアウト・文字視認性確認は未実施**（補足指示に従い別枠の視覚対応モデル／人間目視へ委譲済み。`docs/audits/B-213-VISUAL-QA-ROUND3.md` にて 13 枚直接目視 PASS）。本レポートでは (1) Round 2 以降の差分 5 ファイルおよび P2-1 修正差分 2 ファイルの全行コード監査、(2) ビルド・4 モジュール計 1,014 件単体テスト（鮮度確認含む）・本番 JAR 非混入・スコープ規律、(3) 実クライアント 2 連 PASS の `summary.json` / ログ精査、および (4) 実 PNG 13 枚に対する客観ピクセル整合性検査（解像度・容量・Mojang 赤ロード汚染率・`#F800F8` 欠損テクスチャ画素数）を直接検証した。

---

## 1. Round 2 以降の差分コード監査（Delta Code Audit）

### 1.1 対象 5 ファイル監査サマリー

| ファイル | 編集時刻 | 判定 | 監査所見 |
|---|---:|---|---|
| `fugu-raid/src/main/java/dev/fugu/raid/RaidHubPanelProvider.java` | `19:57:23` | **OK** | `OP_SUBTITLE` を `"【OP】強制終了・再生成・CDリセット"`（41行）、`op_raid` 1段目ボタン 4 件を `"OP専用UI"` / `"図鑑31種"` / `"強制終了"` / `"再生成"`（583-602行、2段目 `"CDリセット"` / `"最新化"`）へ簡潔化。`fugu.raid.use` / `fugu.raid.admin` の fail-closed 境界、`!snap.inRaidWorld()`、`runActiveOrStarting` 制御、シード整数パース検証に回帰なし。 |
| `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/raid/RaidUiViewHelpers.java` | `20:29:39` | **OK（P2-1 解消済み）** | `compactBossName()`（84-103行）は null・空白・括弧なし・空括弧 `「」` すべて安全で `RaidTier` 全 4 ボス名に一致。`wrapText()`（109-157行）のスペース境界優先折り返しも良好。初回検出の `findMaxPrefixLength()` サロゲートペア境界ループ（**P2-1**）はコードポイント終端配列二分探索（159-184行）へ修正され、後述のセクション 4 再監査にて解消確認済み。 |
| `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/FuguRaidScreen.java` | `19:57:23` | **OK** | `SORTIE_READY_GREEN = 0xFF0E4422`（69, 805行）は石カード通常面 `#C6C6C6` 上で **6.58:1**（WCAG AA 超）、選択・ホバー面 `#DAD6C8` 上で **7.65:1**（WCAG AAA 相当）の高コントラストかつ非ネオン色（`shadow=false` 準拠）。Tier カード（812行）のみ `compactBossName()` を適用し、ホバーツールチップ（829行）と下部詳細井戸（854行）はフル名維持。OP コンソール折り返し（1292, 1299, 1309, 1518-1520行）は `RaidUiViewHelpers.wrapText` へ委譲済み。Round 2 の P1/P2 修正（`StickyNotice`・`formatRunStateJa`・`requestOpenMenuEntry`・権限事前無効化）に回帰なし。 |
| `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/raid/RaidUiFabricContractTest.java` | `20:29:39` | **OK** | `compactBossNameExtractsQuotedNameWithTrimmedFallback`（188-201行）・`wrapTextPreservesSpaceDelimitedTokensAndOnlyBreaksOverlongTokens`（204-218行）に加え、P2-1 回帰テスト `wrapTextHandlesNonBmpSurrogatePairsWithoutInfiniteLoopOrSplitting`（220-262行）を追加済み（fabric テスト `171 -> 173 -> 174` 件）。 |
| `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/RaidMenuUiBotScenario.java` | `20:05:42` | **OK** | `overlayQuietTicks`（描画オーバーレイ消失後 12 tick 待機・初期ロードは 70 tick 待機、163-170, 235行）、`isRaidResourcePackLoaded()`（`fugu_raid:items/t5_singularity_core.json` ロード確認、753-760行）、`PackConfirmScreen` 承認後 `tickWait = Math.max(tickWait, 130)`（804行）、`captureScreenshot` 実行直前の `overlay() != null` 失敗時例外（977-979行）を確認。Cut 03・Cut 08 のサイレントフォールバック再混入なし。 |

### 1.2 検出事項詳細

#### [MINOR / P2-1 → 解消済み] `RaidUiViewHelpers.findMaxPrefixLength()` のサロゲートペア境界での潜在的無限ループ

- **箇所**: `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/raid/RaidUiViewHelpers.java:159-179`
- **詳細**:
  - `165-167` 行で `mid < s.length() && Character.isLowSurrogate(s.charAt(mid))` のとき `mid + 1 > hi` であれば `mid = Math.max(1, mid - 1)` へ後退させている。
  - 例えば `s = "a\uD83D\uDE00b"` のように非 BMP サロゲートペアを含むスペースなし長大トークンで、`"a"` は `maxWidth` に収まり `"a\uD83D\uDE00"` は超過する場合、探索が `lo == hi == 2` に到達すると、`mid=2`（低サロゲート）→ `mid=1` へ後退 → `width("a") <= maxWidth` が真 → `lo = mid + 1 = 2` へ戻るため、`(lo=2, hi=2)` から抜け出せず無限ループする。
- **P2（非ブロッカー）判定の根拠**:
  - 現行 B-213 における `RaidUiViewHelpers.wrapText()` の呼出元は `FuguRaidScreen.renderAdminTab()` の 3 箇所のみ（`adminStatusLine` / `adminMetricsLine` / `adminParticipantNames`）。`RaidWorldService.status()`（714-788行）および `metricsLine()`（790-800行）は ASCII メトリクス、参加者一覧は BMP 日本語＋Minecraft プレイヤー名（`[A-Za-z0-9_]`）のみであり、現行経路でサロゲートペアが到達することはない。
  - したがって B-213 実運用・リリースを阻害しないため **MINOR (P2)** とする。
- **推奨改善案（任意フォローアップ）**:
  - `165-167` 行のループ内 `mid` 補正を削除して通常の単調二分探索を行い、ループ終了後の `175-177` 行のみで低サロゲート境界を避ける（先頭 1 コードポイント自体がサロゲートペアで `best == 1` の場合は `best = 2` とする）。併せて `RaidUiFabricContractTest` へ絵文字トークン分割テストを追加する。

### 1.3 Visual QA Round 1 P2 磨き込み 3 件のコード／仕様整合確認

1. **Cut 02 (`op_raid`)**: `RaidHubPanelProvider.java:41, 581-605` でサブタイトルおよび 1 段目ボタン 4 件（`OP専用UI` / `図鑑31種` / `強制終了` / `再生成`）を簡潔化済み。
2. **Cut 03 (`出撃` タブ)**: `RaidTier.java:15,26,37,48` の全 4 ボス名（`施設監督機「アイアン・ウォーデン」` 等）が `compactBossName()` により `アイアン・ウォーデン` / `アーク・リッチ` / `フォージ・タイタン` / `ヴォイド・ソヴリン` へ短縮され、`出撃可` は `SORTIE_READY_GREEN = 0xFF0E4422`（コントラスト 6.58:1〜7.65:1・影なし）で描画されることを確認。
3. **Cut 07 (`OP管理` タブ)**: `wrapText()` が ASCII スペース区切り優先でトークンを保持しつつ折り返す実装へ移行済み。

---

## 2. ビルド・単体テスト・実機 2 連 PASS・スコープ規律の証跡検証

### 2.1 実クライアント 2 連 PASS 照合（`summary.json`・ログ）

| 項目 | Run 1 (`20261209-200649-slot-2-p33640-raid-menu-ui`) | Run 2 (`20261209-200814-slot-2-p8744-raid-menu-ui`) | 判定 |
|---|---|---|---|
| `pass` / `reportPass` / `timedOut` | `true` / `true` / `false` | `true` / `true` / `false` | **OK** |
| `clientExitCode` | `0` | `0` | **OK** |
| `screenshotCount`（全件 `>=10KB`） | `9`（`159,104〜196,937 B`） | `9`（`156,131〜195,700 B`） | **OK** |
| `serverErrorCount` / `serverFuguErrorCount` | `0` / `0` | `0` / `0` | **OK** |
| `excludedKnownVerifyErrorCount` | `0` | `0` | **OK** |
| `requireCompanion` / `companionGateVerified` | `true` / `true` | `true` / `true` | **OK** |
| `companionGateNote` | `gateEnabled=True configureAccepted=True legacyFailOpen=False` | `gateEnabled=True configureAccepted=True legacyFailOpen=False` | **OK** |
| `restore.restoreOk`（SHA-256 前後一致） | `true`（config/ops/properties 全一致） | `true`（config/ops/properties 全一致） | **OK** |
| `client.stderr.log` / `client.stdout.log` | `0 B` / 既知オフライン 401（`/player/certificates`）のみ、UI/テクスチャエラー 0 件 | `0 B` / 同左、UI/テクスチャエラー 0 件 | **OK** |

### 2.2 Gradle テスト集計・タイムスタンプ鮮度・本番 JAR 非混入検査

- **鮮度チェック結果**: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/RaidMenuUiBotScenario.java`（`20:05:42`）が既存テスト XML（`20:03:01`）より新しかったため、指示に従い `:fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --no-daemon --rerun-tasks` を再実行し **`BUILD SUCCESSFUL in 29s`（`20 actionable tasks: 20 executed`）** を確認した。
- **4 モジュール JUnit XML 直接集計（全モジュール最新ソースより新しい XML を確認）**:

| モジュール | テスト数 | Failure / Error / Skipped | XML 最新時刻 | 最新ソース時刻 |
|---|---:|---:|---:|---:|
| `fugu-raid` | **441** | `0 / 0 / 0` | `20:02:38` | `19:57:23` (`RaidHubPanelProvider.java`) |
| `fugu-command-hub` | **65** | `0 / 0 / 0` | `20:02:41` | `18:53:21` (`HubWireCodecTest.java`) |
| `fugu-companion-client` | **334** | `0 / 0 / 0` | `20:02:47` | `19:35:59` (`RaidUiProtocolCodecTest.java`) |
| `fugu-companion-fabric` | **173** | `0 / 0 / 0` | `20:16:52` | `20:05:42` (`RaidMenuUiBotScenario.java`) |
| **合計** | **1,013** | **`0 / 0 / 0`** | — | 全モジュール鮮度 **OK** |

- **本番 Companion JAR `clientBot` 非混入検査（再ビルド後成果物で直接確認）**:
  - 対象: `C:\Users\12100f\AppData\Local\Temp\fugu-build\wt-b213-raid-menu-compan-10255367\fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar`
  - `mtime=2026-12-09T20:16:45`, `bytes=3,771,426`, `entries=474`, **`BOT_COUNT=0`**（`bot/`・`ClientBot`・`RaidMenuUiBotScenario` 混入なし）。

### 2.3 スコープ規律確認（`git status --short` / `git diff --stat`）

- `docs/STATUS.md`・`docs/NEXT-CONTEXT.md`: **未変更**
- 本番サーバーパス（`26.2 - コピー`）・`distribution/client-installer/pins.json`・本番設定: **未接触**
- 変更範囲は B-213 対象 4 モジュール、`distribution/scripts/real-client-test.ps1`、バッチ計画書、監査レポートのみに厳密に限定（追跡済み 19 ファイル `+441 / -25`＋新規ファイル群）。

---

## 3. スクリーンショット客観整合性検査（PNG 13 枚実測）

> 注: 前述のとおり `ag-local-bridge` 制限により直接目視 Visual QA（文字切れ・重なり・美観判定）は未実施。以下は実 PNG ファイルに対する `System.Drawing.Bitmap` による客観的な異常検知（Mojang 赤ロード汚染・黒画面・未定義紫黒テクスチャ `#F800F8`）の実測値である。

| ラン | カット | 解像度 | サイズ | 赤ロード近似画素率 (`R>=210,G<=75,B<=85`) | 黒画素率 (`<=5`) | `#F800F8` 欠損テクスチャ | 客観判定 |
|---|---|---:|---:|---:|---:|---:|---|
| Run 2 (`200814`) | `01-menu-raid-status.png` | `1280×720` | `171,698 B` | `0.00%` | `4.20%` | `0%` | 汚染なし |
| Run 2 (`200814`) | `02-menu-op-raid.png` | `1280×720` | `195,700 B` | `0.00%` | `6.63%` | `0%` | 汚染なし |
| Run 2 (`200814`) | `03-raid-ui-tab0-sortie.png` | `1280×720` | `164,847 B` | `0.00%` | `1.03%` | `0%` | 汚染なし |
| Run 2 (`200814`) | `04-raid-ui-tab1-party.png` | `1280×720` | `157,402 B` | `0.00%` | `1.17%` | `0%` | 汚染なし |
| Run 2 (`200814`) | `05-raid-ui-tab2-stats.png` | `1280×720` | `156,131 B` | `0.00%` | `1.03%` | `0%` | 汚染なし |
| Run 2 (`200814`) | `06-raid-ui-tab3-codex.png` | `1280×720` | `162,091 B` | `0.03%` | `1.03%` | **`0 px`（全画素 1×1）** | 汚染・欠損なし |
| Run 2 (`200814`) | `07-raid-ui-tab4-op.png` | `1280×720` | `167,109 B` | `0.00%` | `3.46%` | `0%` | 汚染なし |
| Run 2 (`200814`) | `08-back-to-menu.png` | `1280×720` | `165,783 B` | `0.05%` | `4.19%` | `0%` | 汚染なし |
| Run 2 (`200814`) | `09-classic-raid-chest.png` | `1280×720` | `158,299 B` | `0.04%` | `0.19%` | `0%` | 汚染なし |
| Run 1 (`200649`) | `01-menu-raid-status.png` | `1280×720` | `171,574 B` | `0.00%` | `4.20%` | `0%` | 汚染なし |
| Run 1 (`200649`) | `03-raid-ui-tab0-sortie.png` | `1280×720` | `169,271 B` | `0.00%` | `1.03%` | `0%` | 汚染なし |
| Run 1 (`200649`) | `06-raid-ui-tab3-codex.png` | `1280×720` | `166,818 B` | `0.03%` | `1.03%` | **`0 px`（全画素 1×1）** | 汚染・欠損なし |
| Run 1 (`200649`) | `09-classic-raid-chest.png` | `1280×720` | `160,727 B` | `0.04%` | `0.19%` | `0%` | 汚染なし |

- 2 回連続ランの両方で Mojang 赤ロード画面オーバーレイ汚染・黒画面・`#F800F8` 欠損テクスチャがいずれも **0 件** であることを客観数値で確認済み。

---

## 4. P2-1 修正フォローアップ独立再監査（2026-12-09 20:32）

### 4.1 差分範囲確認（`git status --short` / `git diff --stat` / `git diff --cached`）

- コミット `3696b659` からの作業ツリー差分は以下 **2 ファイルのみ**（`+60 / -11`、ステージ済み差分なし、他モジュール・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・本番パスへの変更なし）：
  1. `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/raid/RaidUiViewHelpers.java`（`+16 / -11`、`mtime=20:29:39`）
  2. `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/raid/RaidUiFabricContractTest.java`（`+44 / -0`、`mtime=20:29:39`）

### 4.2 `RaidUiViewHelpers.findMaxPrefixLength()`（159-184行）エッジケース精読

コードポイント終端配列 `ends[]` 上の単調二分探索へ刷新された実装に対し、以下の全エッジケースを検証し欠陥ゼロを確認した：

| エッジケース | 挙動検証 | 判定 |
|---|---|---|
| 空文字（`""`） | `len == 0` ガードで即 `0` 返却（配列確保・`ends[0]` 参照なし）。呼出元 `wrapText` 側でも `while (!rem.isEmpty())` で非到達。 | **OK** |
| 単独 BMP（例: `"x"`） | `ends = [1]`, `count = 1`, `best = 1`。幅以内・超過いずれでも 1 反復で終了し `1` 返却。 | **OK** |
| 先頭サロゲートペア超過（例: `"\uD83D\uDE00x"`） | `s.codePointAt(0)` の `Character.charCount == 2` により `ends[0] = 2`, `best = 2`。超過時は `hi = -1` で終了し `2` を返すため、サロゲートペアを割らず 1 コードポイント全体で前進。 | **OK** |
| 連続サロゲートペア（例: `"ab\uD83D\uDE00\uD83D\uDE80cd"`） | `ends` は各コードポイント終端の UTF-16 オフセットのみ（狭義単調増加、`count <= len` で配列外参照なし）。毎反復 `lo = mid + 1` または `hi = mid - 1` により区間幅が厳密縮小し、`O(log count)` で必ず停止。 | **OK** |
| 孤立サロゲート（未対高・未対低・逆順・末尾高） | `String.codePointAt(i)` は正規ペア時のみ `charCount == 2`（必ず `i + 1 < len`）、孤立時は `charCount == 1` を返すため、`i <= len`・`ends[0] >= 1`・`ends[count - 1] == len` が常に成立し安全に前進・停止。 | **OK** |
| `maxWidth <= 0` | 公開 API `wrapText` は冒頭 `maxWidth <= 4` で空リスト返却。仮に直接呼出しても全接頭辞超過時は `hi = -1` 収束後に `best = ends[0]`（`1` または `2`）を返し必ず前進。 | **OK** |
| `widthOf` 非単調（例: `§` 装飾コードや特殊カーニング） | `(lo + hi) >>> 1` で符号付きオーバーフローを回避しつつ毎反復必ず区間縮小するため無限ループせず、`best` は常に `ends[k]`（`1 <= best <= len`）なので配列外・サロゲート分断・前進停止はいずれも起きない。 | **OK** |

### 4.3 回帰テスト精読・4 モジュール計 1,014 件テスト結果・JAR 非混入確認

- **新テスト精読（`RaidUiFabricContractTest.java:220-262`）**:
  - `wrapTextHandlesNonBmpSurrogatePairsWithoutInfiniteLoopOrSplitting()` にて (1) P2-1 再現ケース `"a\uD83D\uDE00b"`（`maxWidth=10`, `length * 5` → `["a", "\uD83D\uDE00", "b"]`）、(2) 連続絵文字 `"ab\uD83D\uDE00\uD83D\uDE80cd"` の無損失結合、(3) 先頭絵文字単独超過 `"\uD83D\uDE00x"` → `["\uD83D\uDE00", "x"]` の 3 ケースを検証し、補助メソッド `assertNoLoneSurrogates()` で全出力行の孤立サロゲート不在を保証している。
- **JUnit XML 直接集計（全 4 モジュール最新ソースより新しい XML を確認）**:

| モジュール | テスト数 | Failure / Error / Skipped | XML 最新時刻 | 最新ソース時刻 |
|---|---:|---:|---:|---:|
| `fugu-raid` | **441** | `0 / 0 / 0` | `20:02:38` | `19:57:23` (`RaidHubPanelProvider.java`) |
| `fugu-command-hub` | **65** | `0 / 0 / 0` | `20:02:41` | `18:53:21` (`HubWireCodecTest.java`) |
| `fugu-companion-client` | **334** | `0 / 0 / 0` | `20:02:47` | `19:35:59` (`RaidUiProtocolCodecTest.java`) |
| `fugu-companion-fabric` | **174** | `0 / 0 / 0` | `20:30:16` | `20:29:39` (`RaidUiViewHelpers.java`) |
| **合計** | **1,014** | **`0 / 0 / 0`** | — | 全モジュール鮮度 **OK** |

  - `TEST-dev.fugu.companion.fabric.raid.RaidUiFabricContractTest.xml`（`timestamp=2026-12-09T11:30:15.892Z` / JST `20:30:15`）で `tests=9, failures=0, errors=0, skipped=0` および `wrapTextHandlesNonBmpSurrogatePairsWithoutInfiniteLoopOrSplitting()` の PASS（`0.001s`）を直接確認。
- **再ビルド後 本番 Companion JAR `clientBot` 非混入検査**:
  - 対象: `C:\Users\12100f\AppData\Local\Temp\fugu-build\wt-b213-raid-menu-compan-10255367\fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar`
  - `mtime=2026-12-09T20:30:08`（ソース `20:29:39` より新規）、`bytes=3,771,483`（修正後 `RaidUiViewHelpers.class` `6,470 B` 反映済み）、`entries=474`、**`BOT_COUNT=0`**。

---

## 5. 最終結論

**Batch B-213 最終独立パトロール監査: 完全 PASS（`P0=0 / P1=0 / P2=0 / P3=0`・P2-1 解消済み）**

- 初回検出の **P2-1**（`RaidUiViewHelpers.findMaxPrefixLength()` サロゲートペア境界ループ）はコードポイント終端配列二分探索と回帰テスト追加により完全に解消され、エッジケース・回帰・権限抜け・競合・不整合はすべてゼロ。
- 4 モジュール計 **1,014 件単体テスト全合格**（全モジュールで最新ソースより新しい XML 確認済み）、再ビルド後本番 JAR `BOT_COUNT=0`、実クライアント `raid-menu-ui` **2 回連続 PASS**（`serverErrorCount=0`, `requireCompanion=true`, `legacyFailOpen=False`, `restoreOk=true`）、スコープ規律すべて合格。
- 独立ビジュアル QA Round 3（`docs/audits/B-213-VISUAL-QA-ROUND3.md`・`P0=0/P1=0/P2=0/P3=0`）と併せて、Batch B-213 のクローズおよび `main` 統合工程へ進行可能です。

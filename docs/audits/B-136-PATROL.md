# B-136 独立パトロール監査報告（Gemini 4 Neon agy）

- 監査日: 2026-12-03
- 監査担当: Gemini 4 Neon（agy / 実装担当 Gemini 4 Hydrogen から独立）
- 対象ワークツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`
- 対象計画書: `docs/batches/B-136-COMPANION-CLIENT-GAMETEST.md`
- 参照ログ:
  - `docs/audits/b136-client-gametest.log`（`BUILD SUCCESSFUL in 52s`）
  - `docs/audits/b136-gradle-test.log`（`BUILD SUCCESSFUL in 18s` / 18 tasks executed）
  - `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\run\clientGameTest\logs\debug.log`（2,461 行）

---

## Round 1 総合判定

- **判定: NO-GO**
- 指摘件数: **P0: 0 件 / P1: 0 件 / P2: 2 件**（計 2 件）
- 要約:
  - 本番 JAR 非混入・本番 UI 挙動非破壊・隔離ランタイム・既存 90 JUnit テスト PASS・実クライアントログ健全性・撮影済み PNG 7 枚の実描画品質（紫黒欠損 0 px、赤バッジ `681 -> 0 px`、`mailbox_pending.png` 固有赤ドット `48 -> 0 px`、52 エントリ完全一致、`git diff --check` EXIT=0）は**すべて PASS**。
  - 一方、計画書完了条件「GO（P0=0 / P1=0 / P2=0）」および自動テストの形骸化防止観点において、`FuguCompanionUiGameTest.java` に **P2 指摘 2 件**を検出した。
    1. `B136-R1-001` [P2]: `verifyScreenshots()` の `02` vs `03` 差分アサーションが全画面 `diffPixels > 0` のみであり、4 tick の 3D 空色ドリフト（フレーム外だけで **166,015 px** 変化）により UI 切替が壊れても常に PASS してしまう形骸化状態。
    2. `B136-R1-002` [P2]: 全角空白 `\u3000` 入力状態の描画フレーム検証が、同一 `runOnClient` 内で `該当なしテストxyz` へ即上書きされるため 1 フレームも描画されずにスキップされている。

---

## 1. 本番成果物非混入・挙動非破壊の独立検証

### 1-1. 本番 JAR (`FuguCompanion-0.1.7-S9.jar`) 非混入確認（`jar tf` 実測）

- 対象 JAR: `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\libs\FuguCompanion-0.1.7-S9.jar`
  - サイズ: `1,068,273 B` / 更新日時: `2026-12-03T11:24:53+09:00` / 総エントリ数: `169`
- `gametest` / `fugu-companion-test` / `FuguCompanionUiGameTest` / `client-gametest` 一致件数: **0 件（完全非混入・PASS）**
- JAR 内 `fabric.mod.json` 確認:
  - `id="fugu-companion"`, `version="0.1.7-S9"`, `entrypoints.client=["dev.fugu.companion.fabric.client.FuguCompanionClient"]` のみ。`fabric-client-gametest` エントリポイントやテスト用 MOD メタデータの混入なし（**PASS**）。
- JAR 内差分メールテクスチャ SHA-256（実測）:
  - `assets/fugu-companion/textures/gui/hub/mailbox.png`（241 B）: `7596BFEF7053446C79872356BA66ABDB29A88AC648F48DF8B8C109C800FC2812`（基準と完全一致）
  - `assets/fugu-companion/textures/gui/hub/mailbox_pending.png`（286 B）: `CA8D2A89EBD596EDC7BD5F062E68D56F032E3D27A6DCCE0D471E3BEE2E034889`（基準と完全一致）

### 1-2. `HubMenuScreen.java` テスト用メソッドの副作用・安全性精査

- 対象箇所: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubMenuScreen.java` L130–155, L620–632
- `selectTabForTest(String tabId)`:
  - `HubClientMod.state().setActiveTab(tabId)` を呼び、`searchBox` が非空なら `searchBox.setValue("")`（`EditBox` の responder 経由で `state.setSearchQuery("")`・`gridScroll = 0`・`ensureValidSelection()` が動作）、空または `null` なら `state.setSearchQuery("")` を実行したうえで `gridScroll = 0`・`ensureValidSelection()` を呼ぶ。
  - 通常クリック（`mouseClicked` L628）と完全同一の処理経路であり、既存のクリック・検索・描画挙動の破壊なし。コマンド送信・C2S パケット送出・権限昇格等のセキュリティリスクもゼロ（**PASS**）。
- `setSearchQueryForTest(String query)` / `searchBoxTextForTest()`:
  - `EditBox` と `HubMenuState` のクライアント UI 状態のみ操作・参照。副作用・セキュリティリスクなし（**PASS**）。
- ※参考所見（非ブロッカー）: 本番の `mouseClicked()` L628 から `selectTabForTest(tabId)` を直接呼んでいるため、将来の誤削除や混乱を防ぐ観点では共通メソッドを `selectTab(String tabId)` 等に改名（または `selectTabForTest` から `selectTab` へ委譲）するとより明確になる。

### 1-3. `build.gradle.kts` 隔離性・既存 JUnit 高速実行・リポジトリ無汚染

- `fabricApi.configureTests`（`fugu-companion-fabric/build.gradle.kts` L22–36）:
  - `createSourceSet = true`, `modId = "fugu-companion-test"`, `enableGameTests = false`, `enableClientGameTests = true`, `eula = true`, `clearRunDirectory = true`, `username = "fugubot1"`（許可ボット `fugubot1` 準拠）。
  - `loom.runs.named("clientGameTest") { runDirectory.set(layout.buildDirectory.dir("run/clientGameTest")) }` により、実行ディレクトリはルート `build.gradle.kts` の外部ビルド領域 `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\run\clientGameTest` に完全隔離。
  - 実ログ確認（`b136-client-gametest.log` L111, L113）: `fugu-jukebox-cache`、`config/fugu-companion-hub.properties`、`eula.txt`、`saves/New World`、`logs/` すべて上記隔離ディレクトリ配下に生成。
- `%APPDATA%\.minecraft` 未接触確認:
  - 最終更新日時 `2026-11-15T19:58:16+09:00`、`2026-12-03 11:20` 以降の更新ファイル **0 件**（**PASS**）。
- リポジトリ内無汚染確認:
  - `fugu-companion-fabric/run/resources` に空ディレクトリが 1 件存在する（Loom 既定の `configureClientLaunch` 起因）が、`.gitignore` L64 `**/run/` により git 追跡対象外であり、`git status` への未追跡ファイル混入ゼロ（**PASS**）。
- 既存 JUnit テスト高速実行確認（`docs/audits/b136-gradle-test.log` + JUnit XML 実測）:
  - `:fugu-companion-fabric:test :fugu-companion-fabric:jar` が `BUILD SUCCESSFUL in 18s` で完走、`runClientGameTest` は起動せず。
  - `test-results/test/TEST-*.xml` 全 22 クラス集計: **90 テスト全 PASS（fail=0 / err=0 / skip=0）**（**PASS**）。
- `git diff --check`: **EXIT=0**（空白・コンフリクトマーカーエラーなし・**PASS**）。

---

## 2. 実クライアントログ・カタログ突合・実スクショ 7 枚の独立検証

### 2-1. 実クライアント実行ログ精査

- 対象: `docs/audits/b136-client-gametest.log`（242 行）および `run/clientGameTest/logs/debug.log`（2,461 行）
- 実行環境確認:
  - `Minecraft 26.2` / `Fabric Loader 0.19.3` / `fabric-client-gametest-api-v1 6.0.0+515ac5339e` / `fugu-companion 0.1.7-S9` / `fugu-companion-test 1.0.0`
  - ユーザー名: `fugubot1`、GPU: `AMD Radeon RX 5700 XT (OpenGL 3.3.0 Core Profile)`、正常終了（`Stopping!` → `BUILD SUCCESSFUL in 52s`）。
- テクスチャ読込失敗・MOD 例外確認:
  - `fugu-companion:textures/gui/hub/mailbox.png` / `mailbox_pending.png`、バニラ進捗背景 5 種（`stone` / `husbandry` / `adventure` / `nether` / `end`）の読込失敗・欠損警告: **0 件**。
  - `FuguCompanion` / `fugu-hub` / `fugu-jukebox` 起因の `WARN`・`ERROR`・例外: **0 件**（`debug.log` に `hub HELLO_ACK serverVersion=1` 正常記録あり）。
  - ※オフライン GameTest 起動に伴う Mojang 認証 401（`/player/attributes`, `/player/certificates`, Realms SignedJWT）および `Illegal option value 0 for Anisotropic Filtering` はバニラ/Fabric 側の標準ログであり MOD 起因ではない。

### 2-2. サーバーカタログ・ワイヤースキーマ 100% 突合

- `fugu-command-hub/src/main/java/dev/fugu/hub/HubCatalog.java` / `HubWireCodec.java` と `FuguCompanionUiGameTest.java` の UTF-8 機械突合結果:
  - カテゴリ定義: **9 件 / 全 6 フィールド一致（差分 0 件）**
  - エントリ定義: **52 件 / 全 11 送信フィールド一致（差分 0 件）**
  - `HELLO_ACK` / `OPEN_MENU` / `STATE_UPDATE` キー構造: `HubWireCodec` と 100% 一致し、実クライアント上で `HubClientMod.onS2cBytes` → `HubProtocolClient.decodeS2c` を通過。

### 2-3. 撮影スクショ 7 枚 (`docs/audits/b136-shots/*.png`) 独立ピクセル計測

| ファイル | 解像度 | サイズ | SHA-256 | 欠損紫黒 (`magenta`) | 赤バッジ (`#D93838`) | 金線 (`#E8B84B`) | 緑実行 (`#2D6E49`) |
| --- | :---: | ---: | --- | ---: | ---: | ---: | ---: |
| `01-companion-hub-home-unread.png` | `1280×720` | 177,380 B | `67D0445DCD7A32B258CBEE239198579E14FCE69CC96C32B44D7352C477DC0AE3` | **0** | 454 px (2箇所) | 4,944 px | 2,768 px |
| `02-companion-hub-rewards-unread.png` | `1280×720` | 170,043 B | `351EA4A7E8062C38781A378EF8E3FBB7F508B897E564F6ADD2FAC194D516B0F1` | **0** | **681 px (3箇所)** | 4,944 px | 2,768 px |
| `03-companion-hub-rewards-claimed.png` | `1280×720` | 169,189 B | `E7AC6F5D496B588F88C4010645B76B379ADFAE8041AACF758DE4C449346B932E` | **0** | **0 px (全消失)** | 4,944 px | 2,768 px |
| `04-companion-hub-combat-nether.png` | `1280×720` | 187,228 B | `E1C8E4EED5D9ACDDD5CB98FDCFBAB3A340D8C8B7E233C72755AE061C6C84155E` | **0** | 0 px | 4,944 px | 2,768 px |
| `05-companion-hub-casino-end.png` | `1280×720` | 170,061 B | `001287ABA3E3BE954F2248CD6139418429D357F00046658777250C79254EB9AC` | **0** | 0 px | 4,944 px | 2,768 px |
| `06-companion-hub-search-hiragana.png` | `1280×720` | 160,901 B | `A50310873EF5C8DCA4A82E18B2A99CEE0CCCB7AD868DD659C4C99E962DBD6536` | **0** | 0 px | 4,944 px | 2,768 px |
| `07-companion-hub-small-window.png` | `640×360` | 77,014 B | `3D1EE1E59B2E61DB66E0F99192D69BFA24A43B659AB71E6D67DAE6ACCA9467C7` | **0** | 0 px | 1,236 px | 673 px |

- **レイアウト幾何整合**:
  - `01`〜`06`（`1280×720` / GUI scale 2）外枠 `0xFF6B7382`: `(70,48)-(1209,671)`（`1140×624`）— `HubLayoutMath.compute(640, 360)` の ×2 と 1px 単位で一致。
  - `07`（`640×360` / GUI scale 1 自動クランプ）外枠 `0xFF6B7382`: `(35,24)-(604,335)`（`570×312`）— `HubLayoutMath.compute(640, 360)` と 1px 単位で一致、枠外はみ出し・クリッピングなし。
- **タブ背景・検索 UI 確認**:
  - グリッド背景サンプリング `(100,480)`: `rewards(husbandry)=(43,37,35)` / `combat(nether)=(26,28,35)` / `casino(end)=(53,58,51)` で進捗背景の切替を確認。
  - 検索クリアボタンのアクティブ枠色 `#6B4848`: `shot02=0 px` → `shot06=288 px`（`ゆうびん` 入力の同期描画を確認）。
- **`02`（未受取） vs `03`（既読）詳細差分（実測）**:
  - フレーム内部 `(70,48)-(1209,671)` 差分: **6,330 px**（大差分 `|ΔR|+|ΔG|+|ΔB| >= 30` が **5,384 px**; 内訳: header `4,776 px`, grid `994 px`, detail `256 px`, tab(NETHER_STAR glint) `304 px`, search `0 px`）。
  - 赤バッジ (`#D93838`): `02=681 px`（3 箇所×227 px） → `03=0 px`。
  - ヘッダー未受取郵便枠 (`#FF7A45`): `02=472 px` → `03=0 px`、同背景 (`#3E1F1A`): `02=1,918 px` → `03=0 px`。
  - `mailbox_pending.png` 固有赤ドット色（12 テクスチャ px × GUI scale 2 = 48 画面 px、ヘッダー郵便アイコン上）: **`02=48 px` → `03=0 px`**（差分テクスチャの切替描画を物理確認）。
  - 一方、フレーム外の半透明 3D ワールド領域でも **166,015 px** が 4 tick 経過による空色変化で差分を生じている（`B136-R1-001` の根拠）。

---

## 3. 検出指摘一覧（Round 1）

### B136-R1-001 [P2] `verifyScreenshots()` の `02` vs `03` 差分アサーションがフレーム外 3D 背景ドリフトで常に PASS し形骸化している

- **該当箇所**: `fugu-companion-fabric/src/gametest/java/dev/fugu/companion/fabric/gametest/FuguCompanionUiGameTest.java` L213–241
- **事象・原因**:
  - `verifyScreenshots()` は `02-companion-hub-rewards-unread.png` と `03-companion-hub-rewards-claimed.png` の**全画面（`1280×720`）**を比較し、`!Arrays.equals(unreadBytes, claimedBytes)` および `diffPixels > 0` のみを確認している。
  - 実測したところ、4 tick 間のシングルプレイ空色変化により（例: `(5,5)` が `(25,30,40)` → `(26,31,42)`、左上 30×30 の `900/900 px` が変化）、`HubMenuScreen` フレーム外だけで **166,015 px** が変化している（さらにフレーム内タブバーでも `NETHER_STAR` のエンチャント輝きにより `304 px` 変化する）。
  - このため、仮に将来の変更で `STATE_UPDATE` による `mailbox_pending.png` → `mailbox.png` 切替や赤バッジ消去・ヘッダー色反転が完全に壊れて UI 描画が一切変わらなくなっても、本テストは `diffPixels >= 166,015` で常に PASS してしまい、回帰検出として機能しない。
- **修正案**:
  1. `HubLayoutMath.compute(unreadImg.getWidth() / scale, unreadImg.getHeight() / scale)` で `HubMenuScreen` の不透明フレーム内部（特に `header`・`grid`・`detail` の 3 領域）を算出し、フレーム外 3D 背景や `tabBar` の `NETHER_STAR` 輝きを除外した上で差分を比較する。
  2. 上記フレーム内部において、未受取 UI 固有ピクセルが `02` → `03` で実際に消失したことを明示アサートする:
     - 赤バッジ色 `0xFFD93838`: `02` で `> 0`、`03` で `== 0`
     - ヘッダー未受取郵便枠 `0xFFFF7A45`（または背景 `0xFF3E1F1A`）: `02` で `> 0`、`03` で `== 0`
     - `mailbox_pending.png` 固有の赤通知ドット色（`#B53030` / `#F04C4C` / `#FF9D9D`）: `02` で `> 0`、`03` で `== 0`
  3. あわせて全 7 枚に対し、欠損テクスチャのマゼンタ色（`R >= 245 && G <= 10 && B >= 245`）が `0 px` であることを自動アサートに追加すると盤石。

---

### B136-R1-002 [P2] 全角空白 `\u3000` 入力状態の描画フレーム検証が同一 `runOnClient` 内で上書きされスキップされている

- **該当箇所**: `fugu-companion-fabric/src/gametest/java/dev/fugu/companion/fabric/gametest/FuguCompanionUiGameTest.java` L158–170
- **事象・原因**:
  - L161 で `screen.setSearchQueryForTest("\u3000")` を設定して `!state.isSearching()` 等を検証した直後、クライアント描画ティックを挟まず同一 `runOnClient` ブロック内の L165 で `screen.setSearchQueryForTest("該当なしテストxyz")` へ上書きしてから `context.waitTicks(1)` している。
  - これにより状態層（`setSearchQuery` / `ensureValidSelection`）の非クラッシュは検証されているものの、`EditBox` に `\u3000` が入力された状態での実フレーム描画（`extractRenderState` / `renderSearchClearButton` / `renderGrid`）は一度も実行されないまま次状態へ遷移している。
- **修正案**:
  - L161–163 の `\u3000` 検証の直後に `context.waitTicks(1);` を挿入し、次の `context.runOnClient(...)` で `"該当なしテストxyz"` の 0 件検索検証＋`context.waitTicks(1);` を行うよう 2 ステップに分離する。

---

## Round 2 独立再監査（2026-12-03）

### Round 2 総合判定

- **最終判定: GO（P0=0 / P1=0 / P2=0）**
- Round 1 指摘 2 件: **全 2 件 CLOSED**（REOPEN: 0 件）
- 新規指摘: **0 件**（副作用・取りこぼし・新規バグなし）
- 実行ログ・ビルド確認:
  - `docs/audits/b136-client-gametest.log`: `BUILD SUCCESSFUL in 28s`（`deleteGameTestRunDir` 実実行・`Stopping!` クリーン終了・MOD/テクスチャエラー 0 件、`debug.log` 2,460 行も異常なし）
  - `docs/audits/b136-gradle-test.log`: `BUILD SUCCESSFUL in 18s`（18 tasks executed / `--rerun-tasks`、JUnit XML 実測 **22 クラス 90 テスト全 PASS / fail=0 / err=0 / skip=0**）
  - `git diff --check`: **EXIT=0**

### Round 1 指摘 2 件＋参考所見の再検証結果

| ID | 重大度 | ステータス | 検証エビデンス（実コード・再実行結果） |
| --- | :---: | :---: | --- |
| `B136-R1-001` | P2 | **CLOSED** | `FuguCompanionUiGameTest.java` L206–330 で全 7 枚の PNG デコード＋欠損マゼンタ（`r>=240, g<=15, b>=240`）`0 px` アサートを追加。さらに `HubLayoutMath.compute(...)` 基準で `header`・`grid`・`detail` の 3 パネル領域のみに限定（フレーム外 3D 空色ドリフトと `tabBar` の `NETHER_STAR` 輝きを除外）し、`panelDiffPixels > 0` に加えて赤バッジ `#D93838`（`>0 -> 0`）、ヘッダー未受取枠 `#FF7A45`（`>0 -> 0`）、`mailbox_pending.png` 固有赤ドット色（`#B53030`/`#F04C4C`/`#FF9D9D`、`>0 -> 0`）を明示アサート済み。実機再実行で全通過を確認。 |
| `B136-R1-002` | P2 | **CLOSED** | `FuguCompanionUiGameTest.java` L159–176 で `"\u3000"` 入力・検証の直後に `context.waitTicks(1);` を挟み、別 `context.runOnClient(...)` で `"該当なしテストxyz"` の 0 件検索検証＋`context.waitTicks(1);` を実行するよう分離済み。両エッジケースとも実クライアント描画フレームを通過。 |
| 命名衛生メモ | 参考 | **解消** | `HubMenuScreen.java` L130–145, L632 で共通実装 `private void selectTab(String tabId)` を抽出し、本番 `mouseClicked()` は `selectTab(tabId)` を呼び出し、`selectTabForTest(String tabId)` は `selectTab(tabId)` へ委譲する構成へ整理済み。 |

### 再ビルド済み JAR・最新スクショ 7 枚の独立検証結果（実測）

- **再ビルド済み JAR**: `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\libs\FuguCompanion-0.1.7-S9.jar`（`1,068,301 B` / `2026-12-03T11:36:27+09:00` / 総エントリ 169 件）
  - `gametest` / `fugu-companion-test` 混入: **0 件**
  - `assets/fugu-companion/textures/gui/hub/mailbox.png`（241 B）: `7596BFEF7053446C79872356BA66ABDB29A88AC648F48DF8B8C109C800FC2812`（完全一致）
  - `assets/fugu-companion/textures/gui/hub/mailbox_pending.png`（286 B）: `CA8D2A89EBD596EDC7BD5F062E68D56F032E3D27A6DCCE0D471E3BEE2E034889`（完全一致）
- **最新スクショ 7 枚 (`docs/audits/b136-shots/*.png`, `11:36:11`–`11:36:13`)**:

| ファイル | 解像度 | サイズ | SHA-256 | 欠損紫黒 | 赤バッジ (`#D93838`) | ヘッダー枠 (`#FF7A45`) | 未受取赤ドット |
| --- | :---: | ---: | --- | ---: | ---: | ---: | ---: |
| `01-companion-hub-home-unread.png` | `1280×720` | 178,021 B | `0D22E0A070E9C0E6247E733EB51B7C3F04AA52300452E420D0208DF0BB6C07AB` | **0** | 454 px | 472 px | 48 px |
| `02-companion-hub-rewards-unread.png` | `1280×720` | 169,948 B | `D0D4EE7E5A2FF97843245F3A65035A509E65C0F93B2E34780B06006F23F2DD8A` | **0** | **681 px** | **472 px** | **48 px** |
| `03-companion-hub-rewards-claimed.png` | `1280×720` | 169,190 B | `2CA432E7DDA85535457E150E9FD8B6F4D85A9D72A8DEC3E56368FCCFDC5B757F` | **0** | **0 px** | **0 px** | **0 px** |
| `04-companion-hub-combat-nether.png` | `1280×720` | 187,291 B | `69CA3748395B46FDD62AB0E040684830E449A993352D6C3AC23ACFD865111779` | **0** | 0 px | 0 px | 0 px |
| `05-companion-hub-casino-end.png` | `1280×720` | 169,978 B | `F02A7E8EDB70075F7AFE72FBBFA2027A77F3C92EDFE1DD4644DF4952C237B0AE` | **0** | 0 px | 0 px | 0 px |
| `06-companion-hub-search-hiragana.png` | `1280×720` | 161,209 B | `87C4B51DC2896ABB35CD7A9A2F7CEB6C2DF84853BD1B2E4D395F4B5EA951AC87` | **0** | 0 px | 0 px | 0 px |
| `07-companion-hub-small-window.png` | `640×360` | 77,110 B | `2BE9866E710D27201607B90744B854CE64B7ECEA4FDDFD2D3F1BE3B83BACAAEA` | **0** | 0 px | 0 px | 0 px |

- `02` vs `03` フレーム内差分実測: **6,335 px**（赤バッジ `681 -> 0 px`、ヘッダー未受取枠 `472 -> 0 px`、`mailbox_pending.png` 固有赤ドット `48 -> 0 px`）。


# B-242j: Fugu Map UI 最終仕上げ（HUD エディタ極低解像度配置・Web 文言トーン／囁き表記統一・診断整合）

- **作成日**: 2026-12-18
- **状態**: `CLOSED PASS`（2026-12-18 完了・監査ログ: [パトロール](2026-12-18-B-242j-patrol.md) / [テスト・検証結果](../audits/2026-12-18-B-242j-test-results.md)）
- **親計画書**: [B-242-FUGU-MAP-UNIFIED-SYSTEM.md](B-242-FUGU-MAP-UNIFIED-SYSTEM.md)
- **関連計画書**: [B-242h-MAP-UI-DESIGN-POLISH.md](B-242h-MAP-UI-DESIGN-POLISH.md) / [B-242i-MAP-UI-POLISH-FOLLOWUP.md](B-242i-MAP-UI-POLISH-FOLLOWUP.md)（両バッチの非ブロッキング P2 残件を最終仕上げ）
- **ブランチ / Worktree**: `feat/b242j-map-ui-final-polish` / `wt-b242j-map-ui-final-polish`（`779a04/b242j-map-ui-final-polish`）
- **レーン ID**: `ses-b242j-map-ui-final-polish`
- **対象モジュール**: `fugu-companion-fabric`, `fugu-map-gateway`（Web 静的資産＋テストのみ）, `distribution`, `docs`
- **非接触対象**: 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`docs/design/**`・`fugu-companion-client`・`fugu-map-core`・`fugu-map`・`fugu-map-gateway` Java ロジック・`secrets/`・人の OP 名 5 名

---

## 1. ゴール（ユーザー確定: B-242i 次の一手 B）

B-242h / B-242i の独立パトロール・Visual QA で非ブロッキング P2 として残った以下 3 系統を、新機能・仕様変更なしの最終仕上げとして整える。

### 1.1 Companion（`fugu-companion-fabric`）
| ID | 対象 | 実装仕様 |
|---|---|---|
| **C1 (P2)** | HUD エディタ ツールバー配置（`CombatHudLayoutScreen`） | 1) 配置判定を **純粋関数**（例 `dev.fugu.companion.fabric.client.HudToolbarPlacement`）へ抽出し、実装とテストで共有（テストの式複製を廃止）。2) `MINIMAP_HUD` 選択時は固定下部ではなく **選択中ミニマッププレビュー実測矩形**（`CombatHudLayout.computeRect(width,height,112,114, CombatClientSettings.get().hudLayout(MINIMAP_HUD))` を選択枠±2px 拡張）と候補 Y（上部 `TOOLBAR_Y=6` → 下部 `height-toolbarH-16` → `height-toolbarH-8` → `height-toolbarH-4`）の非交差を評価: 上から順に非交差かつ画面内の候補を採用。全候補交差時は **交差面積最小** の候補を採用（同面積は下部優先）。他パーツの既存下部退避（MAP_NAV_HUD/TARGET_BAR/RAID_BANNER/RAID_HUD）は維持。→ 640×360 は上部（横方向非交差）、542×360・480×270 は下部、ユーザーがミニマップを下部へ移動した設定では上部、384×240 は下部（margin 8）で非交差、384×216 は最小重なり（既知制約: 論理高 < 約 236 はスペース不足のため完全分離不可、計画書に明記）。3) ヘルパー帯は下に収まらなければ上（プレビュー非交差時）、それも不可なら描画省略（画面外はみ出しゼロ）。4) `MapUiBotScenario` cut06 は下部配置検証に加え、**可視ボタン（Row3 4 設定・アクション行含む）の最小 Y が画面下半分**であることと、選択中ミニマップのピル表示は自動アサート対象外とし、スクリーンショット＋独立 Visual QA で確認する。5) 契約テスト: 上記解像度/移動設定の配置結果、ツールバー/選択枠/ピル/ヘルパー帯の非交差、`resolve` を実装が呼ぶこと（ソース契約）。 |

### 1.2 Web マップ UI（`fugu-map-gateway/src/main/resources/web/**` ＋テスト・シナリオのみ）
| ID | 対象 | 実装仕様 |
|---|---|---|
| **W1 (P2)** | 情報カード「マップの見方」の文言トーン統一 | 1 行目へ `id="map-guide-drag"` を付与し、**モード連動文言**へ: 3D=`ドラッグで回転、ホイールで拡大・縮小します。`、2D=`ドラッグで移動、ホイールで拡大・縮小します。`（フッターの `ドラッグ: 回転 / ホイール: 拡大縮小` 等と語を統一。初期 HTML は 3D 文言）。`app.js` の `setViewMode` で同期更新（要素参照 `els.mapGuideDrag`）。既存他 3 箇条は不変。 |
| **W2 (P2)** | 「囁き／ウィスパー」表記統一（**「囁き」系へ統一**） | `index.html`: チャットパネル見出し `チャット / ウィスパー` → `チャット / 囁き`、モード切替ボタン `個別 /w` → `囁き /w`。`app.js`: バナー `ウィスパーの宛先 MC 名を入力してください。` → `囁きの宛先 MC 名を入力してください。`。既存の `[囁き]` バッジ・プレイヤー一覧 `囁き` ボタン・`囁き送信` はそのまま（表記ゆれゼロ）。`WebBundleIntegrityTest`・シナリオの該当検証を追随。 |
| **W3 (P2)** | 診断属性 `data-sections` の整合 | `updateWorldControls()` 冒頭で `els.renderStats.setAttribute('data-sections','0')` にリセット（2D 切替・ワールド切替時に前回 3D 件数が残らず、07 復帰待機が新鮮なメッシュ取得を証明する）。3D 時は r3d `onReadout` が直後に実件数へ更新。`WebBundleIntegrityTest` にリセット契約、シナリオ 05c で 2D 時 `data-sections==="0"` を検証追加。 |
| **T1** | テスト・シナリオ追随 | `WebBundleIntegrityTest` を新文言（見出し・ボタン・バナー・情報カード 3D/2D 同期・`data-sections` リセット）へ更新／追加。`b242-fugu-map.mjs` に W1 カード文言（3D `回転` / 2D `移動`）・W2 見出し/切替ボタン文言・W3 05c `data-sections=0` の検証を追加（8 カット・5 ステップ・既存待機/タイムアウト不変）。 |

### 非ゴール
- B-242h の絵文字ピッカー 2 行クランプ（単語途中改行は許容仕様として維持）、`05b-web-map-2d-nether.png` の既存撮影内容（Nether 3D Y スライス）・ファイル名、その他 P2/P3、旧 HUD 非ネオン化。
- プロトコル・Paper/gateway Java ロジック・CSP/認証・外部依存/CDN 追加、本番配備。

---

## 2. ロックした判断（不変契約）

1. **対象は Companion HUD エディタ配置の純粋関数化＋Web 文言/診断のみ**。`fugu-companion-client`・`fugu-map*` Java・gateway Java は不変。`MapClientSettings` 4 設定・HUD 11 パーツ・キー・プロトコル不変。
2. **確定文言**: Web 見出し `チャット / 囁き`、切替 `囁き /w`、バナー `囁きの宛先 MC 名を入力してください。`、カード 3D `ドラッグで回転、ホイールで拡大・縮小します。` / 2D `ドラッグで移動、ホイールで拡大・縮小します。`。既存 `[囁き]`/`囁き`/`囁き送信` 維持。
3. **確定数値**: ツールバー下部余白候補 16 → 8 → 4、選択枠拡張 ±2px、ヘルパー帯高 11＋上下余白 2、`TOOLBAR_Y=6`。論理高 240 で非交差（既定ミニマップ位置）、240 未満は最小重なりを許容する既知制約として監査ログへ記録。
4. **MC UI v2 / Web 契約**: 既存 `McUiPalette`/`McGuiChrome`・既存 CSS 変数のみ、新規トークン/依存/CDN なし。既存 DOM id/class（`#coords-readout`/`#render-stats`/`map-guide-drag` 追加のみ）・CSP・`[hidden]`/`inert`/`tabpanel`/`loading="lazy"` 維持。
5. **品質ゲート**: Gradle 全 PASS＋`BOT_HITS=0`/`MAP_CORE_JIJ=1`、独立パトロール 4 体（Ember ×3 ＋ SubQ Savant ×1）P0/P1=0、実クライアント 2 回連続 PASS（`slot-2`）、Web ライブテスト 2 回連続 PASS（`slot-3`・実行直前に最新 Gateway JAR を再コピー）、独立 Visual QA PASS。

---

## 3. 手順

1. 計画書作成（本書・worktree 上）。
2. **実装（Ember 1 係）**: C1（`HudToolbarPlacement` 新設・`CombatHudLayoutScreen`・`MapUiBotScenario`・契約テスト）、W1/W2/W3/T1（`index.html`・`app.js`・`WebBundleIntegrityTest`・`b242-fugu-map.mjs`）。
3. **Gradle 品質ゲート**: `:fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar :fugu-map-gateway:test :fugu-map-gateway:jar --rerun-tasks --no-daemon`、`BOT_HITS=0`・`MAP_CORE_JIJ=1`、`node --check`。
4. **独立パトロール 4 体（異種混成・Read-Only）**: ① C1 Companion、② W1〜W3 Web、③ T1 テスト/シナリオ、④ 横断（SubQ Savant）。P0/P1=0 まで是正＋差分再確認。
5. **隔離検証**: 実クライアント `fugu-map-ui -RequireCompanion` 2 回連続 PASS、Web `b242-fugu-map` 2 回連続 PASS、独立マルチモーダル Visual QA PASS（実機 7 枚＋Web 主要カット）。
6. **監査ログ・コミット・`main` 統合・片付け**: `docs/audits/2026-12-18-B-242j-*` 作成、本書 `CLOSED PASS`、メイン取り込み→Gradle 再確認（必要時）→`merge` リース→`main` 統合→`lane-done`・worktree 削除。

---

## 4. 完了条件

- [x] C1: 純粋配置関数＋動的回避（640×360 上部 / 542×360・480×270 下部16 / 384×240 下部8・ヘルパー省略 / 384×216 最小重なり記録 / 下部移動ミニマップは上部）、ヘルパー実幅矩形の画面内・プレビュー非交差、cut06 幅分岐強化（`editor.width < 600` 下部／それ以外上部）・Row3/アクション行下半分検証、契約テスト共有
- [x] W1: 情報カード 1 行目モード連動（3D `回転` / 2D `移動`、`#map-guide-drag`）、初期 HTML 3D
- [x] W2: 「囁き」表記統一（見出し `チャット / 囁き`・`囁き /w`・バナー `囁きの宛先 MC 名を入力してください。`）
- [x] W3: `updateWorldControls` で `data-sections=0` リセット＋`onReadout` の 3D ガード、2D 時 0 をテスト/シナリオ検証
- [x] Gradle 単体テスト全 PASS（`fabric` 58 クラス / 380 テスト・`gateway` 18 クラス / 138 テスト・`BOT_HITS=0`・`MAP_CORE_JIJ=1`）、`node --check` OK
- [x] 独立パトロール 4 体全 PASS（P0=0/P1=0、P2 是正後の差分再確認 3 班も PASS）
- [x] 実クライアント `fugu-map-ui` 2 回連続 PASS（7 カット・`fuguErrors=0`：`20261218-223342` / `20261218-223456`）
- [x] Web `b242-fugu-map` 2 回連続 PASS（8 カット・5 ステップ・`fuguVia=0`：`20261218-234020` / `20261218-234158`）
- [x] 独立 Visual QA PASS（実機 7 枚 `0/0/0`・Web 4 枚 `0/0/0`）
- [x] 監査ログ・計画書 `CLOSED PASS`・`main` 統合・片付け・非接触確認

---

## 6. 完了実績メモ（2026-12-18 CLOSED PASS）

- **C1**: 新規 `HudToolbarPlacement`（純粋 static `resolve`。上部→下部余白16→8→4 の順で非交差候補を採用、全交差時は最小交差面積・下部優先。ヘルパーは実幅矩形で下→上→省略 `-1`）。`CombatHudLayoutScreen` は `toolbarX` 式・`minimapPreviewRect`（`computeRect`＋BASE 112×114＋`CombatClientSettings.hudLayout(MINIMAP_HUD)`）・ヘルパー実幅・`excl` 包囲矩形・ピル fallback を同配置に同期。`forceBottom` は既存 4 パーツのみ。`MapUiBotScenario` cut06 は論理幅 `<600` で下部＋Row3/アクション行下半分、それ以外は `assertToolbarAtTop`（7 カット・ファイル名不変）。
- **W1**: `index.html` 情報カード 1 行目を `<li id="map-guide-drag">ドラッグで回転、ホイールで拡大・縮小します。</li>`（初期 3D）とし、`app.js` `setViewMode` で 2D=`ドラッグで移動、ホイールで拡大・縮小します。` に同期。
- **W2**: `チャット / ウィスパー`→`チャット / 囁き`、`個別 /w`→`囁き /w`、バナー→`囁きの宛先 MC 名を入力してください。`（可視の「ウィスパー」「個別」ゼロ、既存 `[囁き]`/`囁き`/`囁き送信`/`/w` 維持）。
- **W3**: `updateWorldControls()` 先頭で `data-sections='0'` リセット、`onReadout` 冒頭に `if (state.mode !== '3D') return;` ガード（自動 2D 切替同一フレームの上書き防止）。
- **検証**: [2026-12-18-B-242j-test-results.md](../audits/2026-12-18-B-242j-test-results.md) / パトロール [2026-12-18-B-242j-patrol.md](../audits/2026-12-18-B-242j-patrol.md) / 証跡 [2026-12-18-B-242j-evidence/](../audits/2026-12-18-B-242j-evidence/)。
- **環境メモ**: 検証中に C: 容量枯渇・共有スロット競合・外部回線断・既知の非同期待ち揺らぎが発生したが、自レーン生成物整理・回線復旧待ち・`slot-2` 自動リトライで最終 2 回連続 PASS を取得（詳細はテスト結果 §4 参照）。
- **非接触**: 本番・`pins.json`・`secrets/`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`fugu-companion-client`・`fugu-map*` Java・gateway Java ロジック・`docs/design/**` 未接触。

---

## 5. 実装係への依頼文（要点）

- 作業ディレクトリ worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\b242j-map-ui-final-polish`。`git commit` しない。
- 変更可: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatHudLayoutScreen.java`、同パッケージ新規 `HudToolbarPlacement.java`、`fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/MapUiBotScenario.java`、`fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/**`、`fugu-map-gateway/src/main/resources/web/index.html`、`fugu-map-gateway/src/main/resources/web/assets/app.js`（必要なら `map.css`）、`fugu-map-gateway/src/test/java/dev/fugu/map/gateway/web/WebBundleIntegrityTest.java`、`distribution/live-test/scenarios/b242-fugu-map.mjs` のみ。
- gateway Java・他モジュール・docs・本番・`secrets` は触らない。既存 DOM/CSP/非ネオン/等倍日本語維持。完了報告は変更ファイル・要点・懸念を簡潔に。

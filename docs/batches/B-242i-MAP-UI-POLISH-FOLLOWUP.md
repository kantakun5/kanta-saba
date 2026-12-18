# B-242i: Fugu Map UI デザインポリッシュ補完（HUD エディタ重なり解消・Web 文言整理）

- **作成日**: 2026-12-18
- **状態**: `CLOSED PASS`（2026-12-18 完了・監査ログ: [パトロール](2026-12-18-B-242i-patrol.md) / [テスト・検証結果](../audits/2026-12-18-B-242i-test-results.md)）
- **親計画書**: [B-242-FUGU-MAP-UNIFIED-SYSTEM.md](B-242-FUGU-MAP-UNIFIED-SYSTEM.md)
- **関連計画書**: [B-242h-MAP-UI-DESIGN-POLISH.md](B-242h-MAP-UI-DESIGN-POLISH.md)（本バッチは B-242h で既知 P2／P3 送りとした残件の小さな追加修正）
- **ブランチ / Worktree**: `feat/b242i-map-ui-followup` / `wt-b242i-map-ui-followup`（`779a04/b242i-map-ui-followup`）
- **レーン ID**: `ses-b242i-map-ui-followup`
- **対象モジュール**: `fugu-companion-fabric`, `fugu-map-gateway`（Web 静的資産＋テストのみ）, `distribution`, `docs`
- **非接触対象**: 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`docs/design/**`・`fugu-companion-client`・`fugu-map-core`・`fugu-map`・`fugu-map-gateway` Java ロジック・`secrets/`・人の OP 名 5 名

---

## 1. ゴール（ユーザー確定: B-242h 次の一手 2）

B-242h の独立 Visual QA／パトロールで非ブロッキング残件として記録した以下を、**新機能・仕様変更なしの小さな追加修正**で解消する。

### 1.1 Companion（`fugu-companion-fabric` のみ）
| ID | 対象 | 実装仕様 |
|---|---|---|
| **C1 (P2 残件)** | HUD エディタ `CombatHudLayoutScreen` | 選択中 `MINIMAP_HUD` プレビュー（右上、論理 542×360 では rect 約 419..531・選択金枠含む 417..533）と上部ツールバー（幅 348 中央寄せ = 97..445、高さ 104）が約 28px 重なる。`toolbarY()` の下部退避条件に **`HudPart.MINIMAP_HUD` を追加**し、`MAP_NAV_HUD` 等と同じく下部配置へ自動退避（`height - toolbarHeight() - 16`）。Row 3 のミニマップ 4 設定・全パーツボタン・ヘルパー帯・ピル表示・`assertNoOverlappingWidgets` は維持。下部配置後はミニマッププレビュー矩形・金枠（±2px）・選択ピルと交差しないこと（論理 542×360・640×360 で幾何検証）。`MapUiBotScenario` cut 06 の `assertToolbarAtTop` を `assertToolbarAtBottom` へ更新（7 カット構成・ファイル名は不変）。 |

### 1.2 Web マップ UI（`fugu-map-gateway/src/main/resources/web/**` ＋テスト・シナリオのみ）
| ID | 対象 | 実装仕様 |
|---|---|---|
| **W1 (P3)** | 上部座標リードアウト `#coords-readout` | 3D は `視点 X: … Y: … Z: …`、2D は **`カーソル X: … Z: …`**（2D のダミー `Y: 64` を表示しない）。`setViewMode('2D')` 切替直後は `r2d.getCenter()` の X/Z で `カーソル X: … Z: …` を即時表示し、3D 切替後は次の `onReadout` で `視点 …` に更新。`id="coords-readout"`・`.mono-pill` は不変。 |
| **W2 (P3)** | 左下ステータス `#render-stats` | 開発者向け表示 `セクション: N / モード: 3D` を廃止し、**プレイヤー向け操作ヒント**へ変更: 3D=`ドラッグ: 回転 / ホイール: 拡大縮小`、2D=`ドラッグ: 移動 / ホイール: 拡大縮小`。診断値は同一要素の属性 `data-mode="3D|2D"`・`data-sections="<件数>"` に保持（表示文言に `セクション:`/`モード:` を出さない）。`id="render-stats"`・`.mono-caption`・`viewport-footer` 配置は不変。 |
| **T1** | テスト・シナリオ追随 | `WebBundleIntegrityTest` に新文言・data 属性・開発者語の可視文言不在・2D で `Y:` 非表示の契約検証を追加／既存想定を更新。`distribution/live-test/scenarios/b242-fugu-map.mjs` の `#render-stats` 読み取りを `data-sections`/`data-mode` 属性へ置換（待機条件・8 カット・5 ステップは不変）し、モード別ヒント文言と座標ラベル（3D `視点` / 2D `カーソル`）の追加検証を入れる。 |

### 非ゴール
- 全体マップ右パネルの石板テクスチャ／羊皮紙見出し化などのその他 P3、旧 HUD の非ネオン化（別バッチ候補）。
- プロトコル・Paper プラグイン・gateway Java ロジック・CSP/認証・数値仕様変更、外部依存/CDN 追加、本番配備。

---

## 2. ロックした判断（不変契約）

1. **対象は Companion の HUD エディタ下部退避＋Web 文言/属性のみ**。`fugu-companion-client`・`fugu-map*` Java・gateway Java は不変。既存メッセージ/チャンネル/設定（`MapClientSettings` 4 設定・HUD パーツ構成・キー割当）不変。
2. **配色・書式**: MC UI v2（`McUiPalette`/`McGuiChrome` 既存トークンのみ）。Web は既存 CSS 変数・DOM id/class・CSP（`default-src 'self'`）・`[hidden]`/`inert`/`tabpanel`/`loading="lazy"` 契約不変。
3. **確定文言**: 3D 座標=`視点`、2D 座標=`カーソル`（X/Z のみ）、3D ヒント=`ドラッグ: 回転 / ホイール: 拡大縮小`、2D ヒント=`ドラッグ: 移動 / ホイール: 拡大縮小`、診断属性=`data-mode`/`data-sections`。
4. **品質ゲート**: 独立パトロール 4 体（Ember ×3 ＋ SubQ Savant ×1）→ 実クライアント `fugu-map-ui` 2 回連続 PASS → Web `b242-fugu-map` 2 回連続 PASS → 独立 Visual QA PASS。B-242h で得た検証環境知見（`slot-2` の旧 Gateway JAR・Web プッシュ系の不安定、`slot-3` の整備済み状態）を踏まえ、実機は `slot-2`、Web ライブは必要に応じ `slot-3` を使う。

---

## 3. 手順

1. 計画書作成（本書・worktree 上）。
2. **実装（Ember 1 係）**: C1（`CombatHudLayoutScreen`・`MapUiBotScenario`・契約テスト）／W1・W2・T1（`index.html`・`app.js`・`WebBundleIntegrityTest`・`b242-fugu-map.mjs`）。
3. **Gradle 品質ゲート**: `:fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar :fugu-map-gateway:test :fugu-map-gateway:jar --rerun-tasks --no-daemon`、`BOT_HITS=0`・`MAP_CORE_JIJ=1`、`node --check`。
4. **独立パトロール 4 体（異種混成・Read-Only）**: ① HUD エディタ C1、② Web W1/W2、③ テスト/シナリオ T1、④ 横断（SubQ Savant）。P0/P1=0 まで是正＋差分再確認。
5. **隔離検証**: 実クライアント `fugu-map-ui -RequireCompanion` 2 回連続 PASS、Web `b242-fugu-map` 2 回連続 PASS、独立マルチモーダル Visual QA PASS（06/07 と Web カット）。
6. **監査ログ・コミット・`main` 統合・片付け**: `docs/audits/2026-12-18-B-242i-*` 作成、本書 `CLOSED PASS`、`merge` リースで `main` 統合、`lane-done`・worktree 削除。

---

## 4. 完了条件

- [x] C1: `MINIMAP_HUD` 選択時ツールバー下部退避・ミニマッププレビュー／金枠／ピルと非交差、`MapUiBotScenario` cut06 更新・7 カット維持
- [x] W1/W2/T1: 座標ラベル（`視点`/`カーソル`・2D Y 非表示）、モード別操作ヒント、`data-mode`/`data-sections` 診断属性、テスト・シナリオ追随
- [x] Gradle 単体テスト全 PASS（`fabric` 58 クラス / 376 テスト・`gateway` 18 クラス / 137 テスト・`BOT_HITS=0`・`MAP_CORE_JIJ=1`）、`node --check` OK
- [x] 独立パトロール 4 体全 PASS（P0=0/P1=0・P2 のみ。Patrol-4 再実行も PASS）
- [x] 実クライアント `fugu-map-ui` 2 回連続 PASS（7 カット・`fuguErrors=0`：`20261218-182058` / `20261218-182205`）
- [x] Web `b242-fugu-map` 2 回連続 PASS（8 カット・5 ステップ・`fuguVia=0`：`20261218-184540` / `20261218-184709`）
- [x] 独立 Visual QA PASS（実機 7 枚 `0/0/0`・Web 4 枚 `0/0/4 P2 のみ`）
- [x] 監査ログ・計画書 `CLOSED PASS`・`main` 統合・片付け・非接触確認

---

## 6. 完了実績メモ（2026-12-18 CLOSED PASS）

- **C1**: `CombatHudLayoutScreen.toolbarY()` の下部退避条件に `HudPart.MINIMAP_HUD` を追加（下部配置で右上ミニマップ＋選択金枠±2px＋ピルと非交差）。`MapUiBotScenario` cut06 を `assertToolbarAtBottom` へ更新（11 パーツ表記へ追随・7 カット不変）。幾何/ソース契約テスト追加。
- **W1/W2**: `#coords-readout` を 3D=`視点 X: … Y: … Z: …` / 2D=`カーソル X: … Z: …`（ダミー Y 非表示・2D 切替直後に中心で即時表示）へ明確化。`#render-stats` 可視文言をモード別操作ヒント（3D=`ドラッグ: 回転 / ホイール: 拡大縮小`、2D=`ドラッグ: 移動 / ホイール: 拡大縮小`）へ変更し、診断値は `data-mode`/`data-sections` 属性へ移設（`セクション:`/`モード:` の可視残存なし）。`WebBundleIntegrityTest`・`b242-fugu-map.mjs`・`MapUiDesignPolishContractTest` 追随。
- **検証**: [2026-12-18-B-242i-test-results.md](../audits/2026-12-18-B-242i-test-results.md) / パトロール [2026-12-18-B-242i-patrol.md](../audits/2026-12-18-B-242i-patrol.md) / 証跡 [2026-12-18-B-242i-evidence/](../audits/2026-12-18-B-242i-evidence/)。
- **非接触**: 本番・`pins.json`・`secrets/`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`fugu-companion-client`・`fugu-map*` Java・gateway Java ロジック・`docs/design/**` 未接触。

---

## 5. 実装係への依頼文（要点）

- 作業ディレクトリは worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\b242i-map-ui-followup`。`git commit` しない。
- 変更してよいのは `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatHudLayoutScreen.java`、`fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/MapUiBotScenario.java`、`fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/**`、`fugu-map-gateway/src/main/resources/web/index.html`、`web/assets/app.js`（必要なら `map.css`）、`fugu-map-gateway/src/test/java/dev/fugu/map/gateway/web/WebBundleIntegrityTest.java`、`distribution/live-test/scenarios/b242-fugu-map.mjs` のみ。
- gateway Java・他モジュール・docs は触らない。日本語・MC UI v2 非ネオン・既存 DOM/CSP 契約維持。完了報告は変更ファイル・要点・懸念を簡潔に。

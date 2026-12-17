# B-242h: Fugu Map UI デザインポリッシュ（実機/Web 目視レビュー P1＋P2 是正）

- **作成日**: 2026-12-16
- **状態**: `CLOSED PASS`（2026-12-18 完了・監査ログ: [パトロール](2026-12-18-B-242h-patrol.md) / [テスト・検証結果](../audits/2026-12-18-B-242h-test-results.md)）
- **親計画書**: [B-242-FUGU-MAP-UNIFIED-SYSTEM.md](B-242-FUGU-MAP-UNIFIED-SYSTEM.md)
- **関連計画書**: [B-242c-MAP-COMPANION-MINIMAP-HUD.md](B-242c-MAP-COMPANION-MINIMAP-HUD.md) / [B-242f-MAP-WEB-UI-V2.md](B-242f-MAP-WEB-UI-V2.md) / [B-242g-MAP-WEB-IBM-FONT.md](B-242g-MAP-WEB-IBM-FONT.md)
- **ブランチ / Worktree**: `feat/b242h-map-design-polish` / `wt-b242h-map-design-polish`（`779a04/b242h-map-design-polish`）
- **レーン ID**: `ses-b242h-map-design-polish`
- **対象モジュール**: `fugu-companion-fabric`, `fugu-map-gateway`（`web/` 静的資産＋テスト）, `distribution`, `docs`
- **非接触対象**: 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`docs/design/**`・`fugu-companion-client`・`fugu-map-core`・`fugu-map`・`fugu-map-gateway` Java ロジック（認証/CSP/プロキシ/ゲートウェイ設定）・`secrets/`・人の OP 名 5 名

---

## 1. ゴール（ユーザー確定: 2026-12-16 実機 7 枚＋Web 3 枚の目視レビューから P1＋P2 を採用）

2026-12-14 実機スクリーンショット 7 枚＋Web スクリーンショット 3 枚の目視レビュー（独立マルチモーダルレビュー併用）で抽出した **P1 4 件＋P2 8 件**を、MC UI v2（`/menu` 準拠・石目/羊皮紙/非ネオン・1.0x 日本語）に沿って改善する。**新機能追加・ゲーム挙動/プロトコル/数値仕様の変更は行わない**（見た目・情報設計・文言・操作性のみ）。

### 1.1 Companion ゲーム内 UI（`fugu-companion-fabric` のみ）

| ID | 画面 | 実装仕様（確定） |
|---|---|---|
| **C1 (P1)** | 全体マップ 右パネル（ピン/死亡/イベント一覧） | 座標が常に末尾切れ（`10019,150,1…`）→ **座標を `省略記号なしでフル表示`**（`10019, 150, 10019`）。行レイアウトを「名前/状態行」＋「座標行（カード内フル幅）」またはボタン小型化で収め、`font.width` 実測で切れゼロを保証。マーカー・カード構造・ホバー・既存ボタン動作は維持 |
| **C2 (P1)** | 全体マップ パーティタブ | 名前未解決メンバーが UUID 先頭 8 桁（`00000000`）→ フォールバックを **`メンバー #<UUID 末尾 4 桁>`**（例 `メンバー #0302`）に変更し個体識別可能に。リーダー行も同じ表記。**「位置公開」選択状態をボタン枠外の金アンダーラインから枠内スタイルへ**（選択中ボタン面を `#DAD4C2` 系ハイライト＋内側 1px `CREATIVE_TAB_GOLD` ＋文字 `INK_AMBER`、非選択は現行）。`おおよそ` 等の文字がボタン内に余白を持って収まるようボタン幅/内余白を調整（ラベル短縮は不可） |
| **C3 (P1)** | HUD エディタ（`CombatHudLayoutScreen`） | ① ツールバー/設定行の **黒紺＋蛍光シアン枠（ネオン）を MC UI v2 石パネルへ**（`McGuildChrome`/`McUiPalette` の石面・凹み井戸・暖色オーク金選択線・既存ボタン類。ネオンシアン枠・紺背景を除去）。② 各パーツの `100% 95%` ラベルは **選択中パーツ＋ホバー中パーツのみ表示**（通常は重なりゼロ）。③ 数値ラベルを **`拡大100% 透明95%`** の意味が分かる表記へ。④ 選択パーツ枠を暖色オーク金 `#E0A838` 系に統一。ツールバー下部自動退避・10 パーツ構成・設定操作・`MapUiBotScenario` の既存アサーション（ボタン名/配置）は不変（ラベル名を変える場合はシナリオ側も追随） |
| **C4 (P2)** | ミニマップ HUD（`MinimapHudOverlay`） | ① 固定木製ヘッダ「ミニマップ」を廃止して縦を地図へ（`BASE_HEIGHT 128 → 114`、`MAP_Y` を 4 へ、地図枠・座標ストリップは最下段維持）。② **円形（`Shape.CIRCLE`）時は真円マスク＋円形ベゼル**（四隅の透過は現行どおり）、四角時は角丸なしの石枠。③ 北固定時は地図上端中央に小さな **方位バッジ「N」**（追従時は出さない）。④ 縮小時のチラつき低減として `MapTileAtlas` に **blocksPerPixel ≥ 2 のとき 2×2 ブロック面積平均**を導入（未知セル `#373737` は平均に混ぜない）。⑤ マーカーは縁取りを 1px 暗色に抑えサイズを微調整（主張を抑える）。`MapClientSettings` 4 設定・`measureBaseSize` 連動・`CombatHudLayout` の計算は不変 |
| **C5 (P2)** | 上部コンパス案内バー（`MapNavHudOverlay`） | ① 中央の白ケアレットと `N` 文字の重なりを解消（ケアレットはトラック下辺、方位文字は上寄せ）。② 目盛り（15°/30° 程度の細チック）と **N/E/S/W の識別**を追加（`N` は `DARK_CORAL_RED`、他は `DARK_TEXT_MUTED`）。③ 左の目的地ラベルを `TEXT_PRIMARY` に強め、**ピン色ドット**（対象ピンの染料色、死亡は珊瑚赤、プレイヤーは青系）を先頭に付与。距離は現行の等倍太字維持。④ 別ディメンション/非アクティブの挙動・6m 到着・BossBar 退避は不変 |
| **C6 (P2)** | 全体マップ キャンバス/画面枠 | ① 初期ズーム `blocksPerPixel 2.0 → 1.0`（既知領域のキャンバス占有率を約 2 倍に）。② 未探索/未ロード領域に **薄い方眼グリッド**（暗石上に低コントラスト線）＋キャンバス四辺 2px の内側ビネット。③ パネル占有率 `94% → 92%`（浮遊感）＋背後 HUD を沈める追加暗幕（1 段 `0x38101010` 程度）。④ ヘッダ右の操作ボタン群は `[−][+]` と `[中心へ][地上][HUD設定]` の間隔を整理し視線グルーピング。⑤ 縮尺 `1px ≒ 1.0m` 表記・北バッジ・操作ヒントは維持 |
| **C7 (P2)** | 全体マップ マーカー/危険操作 | ① ピン/死亡/プレイヤー/イベントのマーカーが近接時に重ならないよう **簡易衝突回避オフセット**（同位置 ±6px 内は 4px ずつ段階ずらし）＋一覧行ホバー時に対応マーカーを金枠強調。② 破壊的操作（ピン削除・パーティ解散・追放・離脱）に **控えめな危険アクセント**（`TEXT_DANGER` 系文字 or 1px 赤系内枠）＋**2 段階クリック確認**（1 回目でボタン表示を `確認` 系に変更、3 秒無操作または他操作で復帰、2 回目押下で従来どおり送信）。送信ペイロード・条件ガードは不変。既存 `案内`/`+ 現在地にピン`/死亡確認等の非破壊操作は 1 クリック即時のまま |

### 1.2 Web マップ UI（`fugu-map-gateway/src/main/resources/web/**` ＋テストのみ）

| ID | 画面 | 実装仕様（確定） |
|---|---|---|
| **W1 (P1)** | 2D マップ（`renderer2d.js`） | 近接プレイヤー名が重なり `fugubot21` と読める → **ラベル衝突回避**（同名近接時は縦/左右オフセットで重なりゼロ、至近で同一座標に重なる場合は距離併記クラスタ表記のいずれか実装し視認性を確保）。LAN/モバイル幅でもはみ出し・クリップなし |
| **W2 (P2)** | 3D ビュー（`renderer3d.js`/`renderer2d.js`） | ① 未ロード/空領域の完全黒を落ち着いた暗紺（MC UI v2 の暗石系 `#1F1E1C` 目安）＋遠景フォグへ変更し、黒穴のコントラストを緩和。② 2D モード時は **`1P`/`3P` ボタンを無効化**（`disabled`＋理由ツールチップ「3D 表示で利用可」等）。③ 右パネルのプレイヤー一覧下の大きな空き地を活用（ワールド情報/凡例/操作方法の **静的情報カード** を追加。ゲーム新機能や API 追加はしない）。パネル高さ調整でも可 |
| **W3 (P2)** | チャット/絵文字（`index.html`/`map.css`/`app.js`） | ① 絵文字ピッカーの名称切れ（`:valorant…`）→ **ラベルは省略せずホバー/フォーカスでフル名表示（`title`/カスタムツールチップ）＋高さを抑えた 2 行クランプ**。② `:00_maptest:` 等の読み込み失敗は `?` だけにせず控えめな「未対応」プレースホルダ＋名称表示。③ チャット内 `[囁き]`/`[Discord]` 紫系文字のコントラストを WCAG AA（4.5:1）以上へ引き上げ。④ 個別（囁き）モード時の送信ボタン文言を **`囁き送信`** に切替（通常は `送信` のまま）。モード切替・API・`allowedMentions` 不変 |

### 非ゴール（今回やらない・P3 等）
- P3: Web 上部座標の小ラベル・左下 `セクション/モード` のプレイヤー向け文言置換、右パネルの羊皮紙/石目テクスチャ刷新。
- 旧 HUD（スキルバー・`[生活][G]`・ATM 表示等）の非ネオン化（別バッチ候補）。
- プロトコル（FMP1/FMT1/FMW1）・`fugu-map-core`・`fugu-map`・gateway Java 実装・認証/CSRF/CSP・依存追加（外部 CDN/ライブラリ追加禁止）。
- 本番配備・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`（main 統合時に別途）。

---

## 2. ロックした判断（不変契約）

1. **モジュール境界**: `fugu-companion-fabric` と `fugu-map-gateway/web/` のみ変更。`fugu-companion-client` は他レーン（B-245c）と共有のため非接触。`MapClientSettings` 4 設定・HUD 10 パーツ・26 キー割当・`CombatHudLayout` 計算式は不変。
2. **非ネオン/配色**: 既存 `McUiPalette` トークンのみ使用（新規色追加なし）。暖色オーク金 `CREATIVE_TAB_GOLD #E0A838`、危険 `TEXT_DANGER #680D0D`/`BAR_LOW`、暗面 `COUNTER_BG #1A1A1C`、石面 `PANEL_BG #C6C6C6`。Web は既存 CSS 変数・`stone-panel`/`spruce-header` テクスチャを再利用。
3. **数値固定（ユーザー承認済み）**: 全マップ初期 `blocksPerPixel=1.0`、パネル占有率 `92%`、ミニマップ `BASE_HEIGHT=114`（ヘッダ廃止）。その他既存値は不変。
4. **安全・証跡規律**: 各変更は `docs/audits/2026-12-16-B-242h-*.md` へ記録。ゲーム内/Web は 2 回連続検証 PASS＋独立 Visual QA PASS までを完了条件とする。実装は `meta/muse-ember-1.1#max` へ委譲し、検証は独立パトロール（異種混成 4 体）が行う。

---

## 3. 手順 / レーン分割

1. **計画書**: 本書を作成（worktree ブランチ上）。
2. **実装（並列 2 係・ファイル非重複）**:
   - 係 A (`fugu-companion-fabric`): C1〜C7（`map/FuguMapScreen.java`, `map/MinimapHudOverlay.java`, `map/MapNavHudOverlay.java`, `map/MapTileAtlas.java`, `CombatHudLayoutScreen.java`, 必要なら `clientBot/MapUiBotScenario.java`・`src/test/**` の契約テスト追加）。
   - 係 B (`fugu-map-gateway` + distribution web シナリオ): W1〜W3（`web/assets/renderer2d.js`, `renderer3d.js`, `app.js`, `map.css`, `web/index.html`, `src/test/**/WebBundleIntegrityTest.java`）。
3. **Gradle 品質ゲート（指揮官）**:
   - `.\gradlew.bat :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar :fugu-map-gateway:test :fugu-map-gateway:jar --rerun-tasks --no-daemon`
   - 単体テスト全 PASS・`BOT_HITS=0`・`MAP_CORE_JIJ` 維持。
4. **独立パトロール（異種混成 4 体・Read-Only）**:
   - `meta/muse-ember-1.1#max` × 3（① Companion 画面/描画 C1〜C3、② Companion マップ HUD/地図 C4〜C7、③ Web UI/テスト）＋ `opencode-go/subq-savant-1.4-free#max` × 1（横断: 非ネオン/MC UI v2・保護ルール・回帰・プロトコル不変）。
   - P0/P1=0 まで是正→差分再パトロール。
5. **隔離検証（`slot-2`・予約キュー経由）**:
   - Companion: `real-client-test.ps1 -Scenario fugu-map-ui -Target %LOCALAPPDATA%\fugu-verify\slot-2 -RequireCompanion` を **2 回連続 PASS**（`EXIT 0`/`reportPass=True`/`screenshots=7`/`fuguErrors=0`/SHA-256 復元一致）。
   - Web: `live-test.ps1 -Scenario b242-fugu-map` を **2 回連続 PASS**（Playwright 実ブラウザ 8 カット・`fuguVia=0`・SHA-256 復元一致）。
6. **独立マルチモーダル Visual QA（`gemini-4-neon`）**: 新実機 7 枚＋Web 8 枚を目視。P0/P1=0 まで修正。
7. **監査ログ・コミット・統合**: `docs/audits/2026-12-16-B-242h-*` 作成、計画書 `CLOSED PASS`、ブランチコミット → `merge` リース → `check-main-clean` → `main` マージ → `lane-done`・worktree 削除。

---

## 4. 完了条件

- [x] C1〜C7 / W1〜W3 の実装と契約テスト追加、`fugu-companion-fabric`（51 クラス / 312 テスト）・`fugu-map-gateway`（18 クラス / 136 テスト）単体テスト全 PASS、`BOT_HITS=0`・`MAP_CORE_JIJ=1` 維持
- [x] 独立パトロール 4 体（Ember ×3 ＋ SubQ Savant ×1）全 PASS（Round 1 の Web P1 2 件是正 → Round 2 / 追加差分再確認 / 最終 blit 修正再確認まで P0=0/P1=0）
- [x] `slot-2` 実クライアント `fugu-map-ui` 2 回連続 PASS（証跡 7 枚＋`fuguErrors=0`：`20261218-001442` / `20261218-001553`）
- [x] Web `b242-fugu-map` 2 回連続 PASS（`slot-3`・証跡 8 枚：`20261218-004603` / `20261218-004726`）
- [x] 独立マルチモーダル Visual QA PASS（初回 P1 円形ミニマップはみ出しを 13 引数 blit 修正し再判定 `P0=0 / P1=0 / P2=1 既知非ブロッキング`）
- [x] 監査ログ `docs/audits/2026-12-18-B-242h-*.md` 作成、計画書 `CLOSED PASS`、`main` 統合・片付け
- [x] 本番・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`fugu-companion-client` 非接触

---

## 6. 完了実績・確定変更メモ（2026-12-18 CLOSED PASS）

- **確定変更の追記（計画書 §2.3 補足）**:
  - 実機 Run 目視で論理幅 542（1084×720）の狭幅省略（タブ `パー...`・`メンバー #...`・`保管中 ...`）を検出したため、**地図/サイド比率を `68/32` → `64/36`** へ変更し、タブ幅をラベル実測の比例配分（`layoutTabWidths`）、未解決メンバー名を `メンバー #末尾4桁`→収まらなければ `#末尾4桁`、死亡状態行を幅実測で `ドロップ 残5`→`ドロップ5` にフォールバックするよう調整（`…` 不使用）。パネル占有率 92%・初期 bpp 1.0・ミニマップ BASE_HEIGHT 114・確認 3000ms・15°/30°チックは計画どおり。
  - Visual QA 検出の円形ミニマップはみ出しは、`gui.blit` を **13 引数版**（dest と UV ソース領域を分離）に修正し 128×128 テクスチャ全体を 100×100 へ正しく縮小（`MinimapHudOverlay` / `MapTileAtlas`）＋回帰契約テストを追加。
  - シナリオ `b242-fugu-map.mjs` は B-242h 新規アサーション（2D 時 1P/3P 無効化・3D 復帰再有効化・囁き送信ラベル切替/復帰）＋失敗時 wsTrace 診断のみ追加（既存 8 カット・ステップ不変）。
- **品質ゲート**: `fugu-companion-fabric` 51 クラス / **312 テスト** PASS、`fugu-map-gateway` 18 クラス / **136 テスト** PASS、`BOT_HITS=0`・`MAP_CORE_JIJ=1`（main 取り込み後は B-245c 追加分を含め **58 クラス / 374 テスト** PASS）。
- **独立パトロール**: 異種混成 4 体（Ember 1.1 max ×3 ＋ SubQ Savant 1.4 max ×1）＋差分再パトロール＋最終 blit 再確認まで **P0=0 / P1=0**（詳細: [2026-12-18-B-242h-patrol.md](../audits/2026-12-18-B-242h-patrol.md)）。
- **実クライアント（`slot-2`・`-RequireCompanion`）**: 2 回連続 PASS（`20261218-001442` / `20261218-001553`・各 7 枚・`fuguErrors=0`・SHA-256 復元一致）。
- **Visual QA（`gemini-4-neon-high`）**: 初回 FAIL P1 → 修正後 **PASS（P0=0/P1=0/P2=1 既知非ブロッキング）**。
- **Web ライブテスト（`slot-3`）**: 2 回連続 PASS（`20261218-004603` / `20261218-004726`・各 8 カット・`steps=5/5`・`fuguVia=0`）。検証環境メモは [テスト結果](../audits/2026-12-18-B-242h-test-results.md) §4 参照。
- **証跡**: [2026-12-18-B-242h-evidence/](../audits/2026-12-18-B-242h-evidence/)（実機 7 枚＋Web 8 枚＋各 JSON）。
- **非接触**: 本番サーバー・`pins.json`・`secrets/`・人の OP 名 5 名・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`fugu-companion-client`・`fugu-map-core`・`fugu-map`・gateway Java ロジックは未接触。

---

## 5. 実装係への依頼文（要点）

- 作業ディレクトリは worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\b242h-map-design-polish`。`git commit` はしない。
- 担当ファイル以外を変更しない。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`fugu-companion-client`・`fugu-map-core`・`fugu-map`・Java ロジック・外部依存は禁止。
- MC UI v2（`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`）・非ネオン・等倍 1.0x 日本語を厳守。色は `McUiPalette` 既存トークンのみ。
- 既存の `MapUiBotScenario`（実機 7 カット）と Web の既存テスト/シナリオが壊れないこと。新規契約テストを追加し、完了時に変更ファイル・要点・残課題を簡潔に報告すること。

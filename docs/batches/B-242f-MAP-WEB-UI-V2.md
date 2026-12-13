# B-242f: Fugu Map Web UI v2 全面刷新（MC UI v2 石造り・実マイクラ素材テクスチャ・浮遊ドック＆全 5 上端クリエイティブタブ）

- **作成日**: 2026-12-13
- **状態**: `CLOSED PASS`（2026-12-14 完了・単体 18 クラス 129/129 PASS・並列 3 体パトロール全 4 ラウンド最終 PASS `0/0/0`・`slot-2` `b242-fugu-map` 2 回連続 5/5 PASS・独立 Vision Visual QA R2 全 8 枚 PASS `0/0/0`）
- **証跡**: [パトロール＆Visual QA](../audits/2026-12-14-B-242f-patrol.md) / [テスト結果](../audits/2026-12-14-B-242f-test-results.md) / [確定版 8 枚](../audits/2026-12-14-B-242f-evidence/)
- **親バッチ**: `B-242`（[B-242-FUGU-MAP-UNIFIED-SYSTEM.md](B-242-FUGU-MAP-UNIFIED-SYSTEM.md) / `B-242d`・`B-242e` 統合済み `main 1189582b`）
- **デザイン正本**: [docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)（v2 案C `/menu` 準拠・非ネオン・`McUiPalette` / `McGuiChrome`）
- **ブランチ / Worktree**: `feat/b242f-map-web-uiv2` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b242f-map-web-uiv2`
- **レーン ID**: `ses-b242f-map-web-uiv2`
- **対象モジュール**: `fugu-map-gateway`, `distribution`（`b242-fugu-map.mjs` のみ）, `docs`（本計画書と `docs/audits/2026-12-13-B-242f-*` のみ。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチ非編集）

---

## 1. ユーザー確定要件（2026-12-13 確認済み）

1. **UIv2 系統と適用範囲**: **MC UI v2 全面適用** — `MINECRAFT-UI-DESIGN-SYSTEM.md` v2（石目 `#C6C6C6`・トウヒ木見出し帯・羊皮紙 `#ECE4D0`・凹み井戸 `#8B8B8B`・上端一体型クリエイティブ式タブ・ピクセル立体ベベル・非ネオン・WCAG AA ≥ 4.5:1）を **ログイン画面（`login.html` / `login.css`）およびマップ本体（`index.html` / `map.css` / `app.js`）へ全面適用** する。
2. **マップ画面レイアウト**: **浮遊ドック＋全 5 タブ完全切替** — 3D/2D マップをビューポート全面へ広げ、右側に開閉できる浮遊石造りドックを配置し、チャット含む全 5 セクション（`プレイヤー` / `パーティ` / `イベント` / `音楽` / `チャット`）を上端クリエイティブ式タブで完全切替する。
3. **素材テクスチャ＆3D/2D レンダラ範囲**: **UI 実テクスチャのみ導入** — Minecraft 26.2 Client JAR 由来の実素材（未配置時は決定論ピクセルアート PNG フォールバック）を UI の石目・木目・スロット・アイコンへ適用する。3D/2D レンダラ（`renderer3d.js` / `renderer2d.js`）および `VanillaTextureArrayPacker.java` は現行維持（非改変）。

---

## 2. ゴール / 非ゴール

### ゴール
1. **サーバー側 UI 実テクスチャ配信（`UiTexturePack`）**:
   - `dev.fugu.map.gateway.proxy.UiTexturePack` を新設し、ローカル Minecraft 26.2 クライアント JAR（`config.minecraftClientJarPath()` または未指定時は既定 `.minecraft/versions/26.2/26.2.jar` を自動検出）から以下の純正素材を抽出し、`McGuiChrome` と同一の合成/乗算レシピで PNG バイト列をインメモリ構築する（JAR 不在時は決定論的 16×16 / 18×18 ピクセルアート代替 PNG を生成、Mojang 素材はリポジトリ非コミット）。
   - 固定許可リスト（10 キー）:
     - `stone-panel.png` (16×16): `#C6C6C6` 下地＋`stone.png` α 11%（`0x1C / 255`）合成
     - `stone-tab-inactive.png` (16×16): `#A6A6A6` 下地＋`stone.png` α 11% 合成
     - `stone-well.png` (16×16): `#8B8B8B` 下地＋`stone.png` α 8% 合成
     - `spruce-header.png` (16×16): `spruce_planks.png` × `WOOD_HEADER_TINT` (`#A4968A`)
     - `dark-oak-wall.png` (16×16): `dark_oak_planks.png` × `STALL_WALL_TINT` (`#8A8075`)
     - `oak-counter.png` (16×16): `oak_planks.png` × `STALL_COUNTER_TINT` (`#C7B8A8`)
     - `slot.png` (18×18): `gui/sprites/container/slot.png`
     - `emerald.png` (16×16): `item/emerald.png`
     - `compass.png` (16×16): `item/compass_16.png`
     - `lantern.png` (16×16): `item/lantern.png`
   - `MapHttpRouter` の未認証許可リストへ `GET|HEAD /map/assets/ui/{name}`（固定許可マップ参照のみ・未知キーは 404 JSON・`Content-Type: image/png`・`Cache-Control: private, max-age=3600`・既存セキュリティヘッダ＆厳格 CSP 適用）を追加し、`/map/login` と `/map` の両方から読み込めるようにする。
2. **ログイン画面（`login.html` / `login.css`）の MC UI v2 全面刷新**:
   - `dark-oak-wall.png`＋控えめ暗幕背景、`stone-panel.png`＋ピクセルベベル浮遊石コンテナ、`spruce-header.png` 木製ヘッダー（`3px #247870` 染料リボン＋`slot.png` 枠内 `compass.png` エンブレム）、`#ECE4D0` 書見台羊皮紙リード文、`#8B8B8B` 凹み井戸内ポリシーカード、立体ベベル暖金 CTA ボタン、高コントラスト臙脂エラーバナー。
3. **マップ本体（`index.html` / `map.css` / `app.js`）の MC UI v2 全面刷新＋浮遊ドック＆全 5 上端クリエイティブタブ**:
   - `.viewport-stage` を画面全体へ広げ、上部にトウヒ木製浮遊ツールバー（`spruce-header.png`＋`#3A7D44` 染料リボン＋暗凹み `#1A1A1C` 座標/WS 状態/ユーザーピル＋デスクトップ/モバイル両対応のドック開閉ボタン `#btn-panel-toggle`）を配置。
   - 右側に折りたたみ可能な浮遊石パネルドック（`#side-panel`）を配置し、上端一体型クリエイティブ式 5 タブ（`#tab-players` / `#tab-party` / `#tab-events` / `#tab-jukebox` / `#tab-chat`、`role="tab"`、`aria-selected`、選択タブは `#C6C6C6` 本体とシームレス融合＋上端 2px `#E0A838` オーク金ライン）で 5 パネル（`#pane-players` / `#pane-party` / `#pane-events` / `#pane-jukebox` / `#pane-chat`）を完全切替。
   - 初期タブは `players` とする。他タブ表示中に新着チャット/ウィスパーが届いた場合は `#tab-chat` に未読バッジ（`#chat-unread-badge`）を表示し、`チャット` タブを開くとクリアする。
   - プレイヤー一覧の「囁き」ボタンまたはチャット内「返信」ボタン押下時は、ドックを展開して自動で `チャット` タブへ切り替え、宛先入力済み状態で `#chat-input` へフォーカスする。
   - 絵文字ピッカー（`#emoji-picker-popover`）は MC UI v2 石パネル＋`#8B8B8B` 凹み井戸＋高密度スロットタイル（`#B6B6B6` / ホバー `#DAD4C2`・`24×24px`・欠損時 `?` 薄石・1 行省略ラベル）へ刷新。
   - チャットログ（`#chat-log`）はマイクラ純正チャットと統一感のある暗凹み井戸（`#1A1A1C`＋影あり白/純正 `ChatFormatting` バッジ）とし、空状態ノート・通知バナー（`#hud-banner`）・Jukebox 曲情報カードは `#ECE4D0` 書見台羊皮紙（影なし濃インク `#2B241B`）へ統一。
   - 無効ボタンは `McLightDisabledButton` 準拠（`#A8A8A8` 薄石＋`#4A4A4A` 影なし文字、`opacity: 1`）。
4. **自動検証＆Visual QA**:
   - `UiTexturePackTest`、`MapHttpRouterTest`、`WebBundleIntegrityTest` を拡張し、既存テスト含め全 PASS を確認。
   - `distribution/live-test/scenarios/b242-fugu-map.mjs` へ UI テクスチャ HTTP 200 検証・5 タブ切替検証・ドック開閉検証・`チャット` タブ切替後の絵文字＆ウィスパー検証を追加し、隔離 `slot-2` で 2 回連続 PASS＋独立 Vision Visual QA 全カット PASS を取得する。

### 非ゴール
- `renderer3d.js` / `renderer2d.js` / `VanillaTextureArrayPacker.java` の変更（3D 空色・フォグ・2D 描画は現行維持）
- `fugu-map` / `fugu-core-api` / `fugu-discord-hub` / `fugu-companion-*` の変更
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番 Gateway・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` への接触

---

## 3. ロックした判断（契約・互換性制約）

1. **厳格 CSP / XSS ゼロ維持**: `MapHttpRouter.CSP_VALUE`（`default-src 'self'; img-src 'self' data: blob:; script-src 'self'; style-src 'self'; ...`）を変更しない。インライン `<style>` / `style="..."` / `innerHTML` / 外部 CDN / `https?://` を HTML/CSS/JS に一切入れない。
2. **既存 DOM ID・関数契約の完全維持**: `#world-select`, `#btn-mode-3d`, `#btn-mode-2d`, `#nether-slice-wrap`, `#nether-y-slider`, `#coords-readout`, `#ws-status`, `#viewer-name`, `#btn-panel-toggle`, `#btn-logout`, `#viewport-3d`, `#viewport-2d`, `#hud-banner`, `#pov-hud`, `#pov-label`, `#btn-pov-exit`, `#render-stats`, `#side-panel`, `#player-count`, `#player-list`, `#party-summary`, `#party-list`, `#event-filter`, `#event-list`, `#jukebox-*`, `#btn-chat-mode`, `#btn-whisper-mode`, `#chat-log`, `#chat-form`, `#whisper-target-wrap`, `#whisper-target`, `#whisper-target-list`, `#btn-emoji-picker`, `#chat-input`, `#btn-chat-send`, `#emoji-picker-popover`, `#emoji-search`, `#emoji-grid`、および `WebBundleIntegrityTest` が検証する `app.js` / `map.css` の既存構造をすべて維持する。
3. **`[hidden] { display: none !important; }` 最優先ルール維持**: `map.css` / `login.css` の先頭付近に配置し、`.dock-pane`・`.viewport-layer`・`.pov-hud`・`.control-group`・`.emoji-picker-popover` のいずれよりも前に置く。
4. **Mojang アセット非コミット**: 実テクスチャは実行時にローカル `26.2.jar` から読み出し、JAR 不在時はコード生成の決定論フォールバック PNG を返す。
5. **コンストラクタ後方互換**: `MapHttpRouter` の既存 10 引数パッケージプライベートコンストラクタを維持（既定 `UiTexturePack.fallback()`）し、新規オーバーロードで `UiTexturePack` を注入する。

---

## 4. レーン分割（ファイル非重複・`meta/muse-ember-1.1#max` 並列実装）

| 班 | 担当モデル | 担当ファイル（非重複） | 役割 |
|---|---|---|---|
| **Team 1** | `meta/muse-ember-1.1#max` | `UiTexturePack.java`（新規）, `MapHttpRouter.java`, `MapGatewayMain.java`, `UiTexturePackTest.java`（新規）, `MapHttpRouterTest.java` | Client JAR 抽出＋`McGuiChrome` 合成レシピ＋決定論フォールバック PNG＋`/map/assets/ui/{name}` 未認証許可ルート＆単体テスト |
| **Team 2** | `meta/muse-ember-1.1#max` | `web/login.html`, `web/assets/login.css`, `web/index.html`, `web/assets/map.css`, `web/assets/app.js`, `WebBundleIntegrityTest.java` | MC UI v2 全面刷新（Login＋Map 浮遊ドック＋全 5 上端クリエイティブタブ＋未読バッジ＋囁き時自動チャットタブ遷移）＆整合テスト |
| **Team 3** | `meta/muse-ember-1.1#max` | `distribution/live-test/scenarios/b242-fugu-map.mjs` | UI テクスチャ HTTP 200 検証・5 タブ切替検証・ドック開閉検証・`05d` 撮影・`07` チャットタブ切替対応 |

---

## 5. 完了条件（品質ゲート）

1. `:fugu-map-gateway:test :fugu-map-gateway:jar --rerun-tasks --no-daemon` 全件 PASS（0 fail / 0 skip）
2. 独立 Read-Only コードパトロール（`meta/muse-ember-1.1#max` × 並列 3 体・観点分割）全班 PASS（`P0=0 / P1=0`）
3. 隔離検証スロット（`slot-2`）へステージ配備後、`live-test.ps1 -Scenario b242-fugu-map` **2 回連続 PASS（`fuguVia=0`・`consoleAppErrors=0`・`pageErrors=0`・`http5xx=0`・SHA-256 復元）**
4. 独立マルチモーダル Visual QA（画像入力対応モデル）にて確定版全 8 カット（`04` / `04b` / `05` / `05c` / `05b` / `05d` / `06` / `07`）を目視監査し **`PASS`（`P0=0 / P1=0`・MC UI v2 準拠確認）**
5. 証跡ログ（`docs/audits/2026-12-13-B-242f-*`）作成、本計画書 `CLOSED` 化、`main` へ安全マージ＆worktree/レーン片付け完了

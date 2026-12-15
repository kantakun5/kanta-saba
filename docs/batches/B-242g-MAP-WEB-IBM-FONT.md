# B-242g: Fugu Map Web UI v2 への IBM Plex Sans JP / IBM Plex Mono セルフホスト導入

- **ステータス**: `CLOSED PASS`（2026-12-14）
- **ブランチ**: `feat/b242g-map-web-ibm-font`
- **担当モジュール**: `fugu-map-gateway`, `distribution`, `docs`
- **前提**: `B-242f`（MC UI v2 刷新、`e0b0548e`）完了済み。実ブラウザのフォント比較プレビューにてユーザーより **IBM Plex Sans JP + IBM Plex Mono** 採用の明示確定を受領（2026-12-14）。

## 1. ゴール
- Fugu Map Web UI（ログイン画面 `/map/login` およびマップ本体 `/map`）の標準書体を `knt5.com` と統一された **IBM Plex Sans JP**（本文・見出し・ボタン・入力）＋ **IBM Plex Mono**（座標・HUD・ステータス・時刻）へ切り替える。
- **ゼロ CDN・厳格 CSP（`default-src 'self'`）を維持**するため、SIL Open Font License 1.1 の `@fontsource/ibm-plex-sans-jp` / `@fontsource/ibm-plex-mono` 由来 WOFF2（8 ファイル・合計約 2.86 MB）を `fugu-map-gateway` JAR 内にセルフホスト同梱する。
- 未認証のログイン画面でも確実にフォントが適用されるよう、`MapHttpRouter` の未認証許可リストへ `/map/assets/fonts.css` および固定 8 ファイル許可リスト方式の `/map/assets/fonts/{name}`（`GET`/`HEAD` のみ）を追加する。

## 2. 非ゴール
- `renderer3d.js` / `renderer2d.js` / `VanillaTextureArrayPacker.java` / `UiTexturePack.java` の変更
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` への接触
- Google Fonts 等の外部 CDN 参照追加（厳格禁止）

## 3. 設計仕様
### 3.1 セルフホストフォント同梱（SIL OFL-1.1）
配置先: `fugu-map-gateway/src/main/resources/web/assets/fonts/`
1. `ibm-plex-sans-jp-japanese-400-normal.woff2`
2. `ibm-plex-sans-jp-japanese-600-normal.woff2`
3. `ibm-plex-sans-jp-japanese-700-normal.woff2`
4. `ibm-plex-sans-jp-latin-400-normal.woff2`
5. `ibm-plex-sans-jp-latin-600-normal.woff2`
6. `ibm-plex-sans-jp-latin-700-normal.woff2`
7. `ibm-plex-mono-latin-400-normal.woff2`
8. `ibm-plex-mono-latin-500-normal.woff2`
- 同梱ライセンス表記: `fugu-map-gateway/src/main/resources/web/assets/fonts/OFL-IBM-PLEX.txt`（HTTP 未認証許可リストには含めない）

### 3.2 ルーティング＆MIME（`StaticAssetRegistry` / `MapHttpRouter`）
- `StaticAssetRegistry.CONTENT_TYPES` へ `".woff2" -> "font/woff2"` を追加。
- `MapHttpRouter` 未認証許可リスト（認証ゲート前、`GET`/`HEAD` のみ）:
  - `/map/assets/fonts.css` → `serveStaticAsset("assets/fonts.css", "private, max-age=3600")`
  - `/map/assets/fonts/*` → `serveFontAsset(name)`: 固定 8 ファイル名 `Set` に完全一致する場合のみ `serveStaticAsset("assets/fonts/" + name, "private, max-age=86400")` を返す。`/`・`\`・`%`・`..`・NUL・未知ファイル・`OFL-IBM-PLEX.txt` はすべて `404 not_found`（`Cache-Control: no-store`）JSON で拒否。
- `POST` 等は未認証時 401（認証ゲートへフォールスルー）。
- 厳格 CSP（`default-src 'self'; ...`）および `X-Content-Type-Options: nosniff` をそのまま維持。

### 3.3 Web CSS / HTML
- 新規 `web/assets/fonts.css`: 上記 8 ファイルへの `@font-face`（`font-display: swap`、`src: url("/map/assets/fonts/...") format("woff2")`、`latin` へ標準 Latin `unicode-range` を付与し、`japanese` が全日本語・記号をカバー）。
- `web/login.html` / `web/index.html`: `<link rel="stylesheet" href="/map/assets/fonts.css">` を既存 CSS `<link>` の直前に追加。
- `web/assets/login.css` / `web/assets/map.css`:
  - `--font-sans: "IBM Plex Sans JP", "Hiragino Sans", "Yu Gothic", "Meiryo", system-ui, -apple-system, sans-serif;`
  - `--font-mono: "IBM Plex Mono", ui-monospace, "Cascadia Code", "SFMono-Regular", Consolas, monospace;`
  - `map.css` の実クラス（`.mono-readout` / `.mono-pill` / `.mono-caption` / `.status-pill` / `.viewer-pill` / `.count-badge` / `.chat-source-badge` / `.chat-webonly-badge` / `.tab-unread-badge` / `.list-row-sub`）に `font-family: var(--font-mono)` を適用。

## 4. 実装体制（ファイル非重複・3 班並列）
- **Team 1（`meta/muse-ember-1.1#max`）**: フォント 8 ファイル＋OFL ライセンス配置、`StaticAssetRegistry.java`、`MapHttpRouter.java`、`MapHttpRouterTest.java`
- **Team 2（`meta/muse-ember-1.1#max`）**: `fonts.css`、`login.html`、`index.html`、`login.css`、`map.css`、`WebBundleIntegrityTest.java`
- **Team 3（`meta/muse-ember-1.1#max`）**: `distribution/live-test/scenarios/b242-fugu-map.mjs`（未認証 `fonts.css` / WOFF2 HTTP 200＋`wOF2` マジック＋未知 404 検証、ログイン後 `document.fonts` の `IBM Plex Sans JP` ロード確認＆computed `fontFamily` 検証）

## 5. 品質ゲート・完了条件
1. `:fugu-map-gateway:test :fugu-map-gateway:jar --rerun-tasks --no-daemon` 全 PASS（0 fail / 0 error / 0 skip）
2. 独立 Read-Only パトロール（`meta/muse-ember-1.1#max` × 並列 3 体）全班 PASS（`P0=0 / P1=0`）
3. 隔離 `slot-2` の `b242-fugu-map` ライブテスト **2 回連続 PASS**（`EXIT 0`・`fuguVia=0`・エラー 0・SHA-256 復元）
4. 独立マルチモーダル Visual QA（Vision 目視）にて主要スクリーンショットで IBM Plex Sans JP / Mono 描画＆崩れゼロ PASS
5. `main` へ安全に統合し、worktree／レーンを片付ける

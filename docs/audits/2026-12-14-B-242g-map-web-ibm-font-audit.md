# B-242g 監査・検証ログ（Fugu Map Web UI v2 IBM Plex フォント セルフホスト導入）

- **日付**: 2026-12-14
- **対象バッチ**: `B-242g`（計画書: `docs/batches/B-242g-MAP-WEB-IBM-FONT.md`）
- **ブランチ**: `feat/b242g-map-web-ibm-font`
- **総合判定**: **CLOSED PASS**

## 1. 実装サマリー
- **セルフホスト WOFF2 同梱（SIL OFL-1.1・ゼロ CDN）**:
  - `fugu-map-gateway/src/main/resources/web/assets/fonts/` に `@fontsource/ibm-plex-sans-jp@5.3.2`（japanese/latin 400/600/700）および `@fontsource/ibm-plex-mono@5.3.2`（latin 400/500）の計 8 ファイル（合計 2,864,312 bytes・全件 `wOF2` マジック検証済み）＋ `OFL-IBM-PLEX.txt` を配置。
- **MIME・未認証固定許可リスト**:
  - `StaticAssetRegistry.java`: `".woff2" -> "font/woff2"` 追加。
  - `MapHttpRouter.java`: 認証ゲート前（`GET`/`HEAD` のみ）へ `/map/assets/fonts.css`（`private, max-age=3600`）および固定 8 ファイル `Set` 一致限定の `/map/assets/fonts/{name}`（`private, max-age=86400`）を追加。未知ファイル・`OFL-IBM-PLEX.txt`・パストラバーサルは `404 not_found` + `Cache-Control: no-store`、`POST` 等は `401`。厳格 CSP（`default-src 'self'`）不変。
- **Web HTML / CSS**:
  - `web/assets/fonts.css` 新設、`login.html` / `index.html` の先頭スタイルシートとして読み込み、`login.css` / `map.css` の `--font-sans`（IBM Plex Sans JP）と `--font-mono`（IBM Plex Mono）および座標・ピル・バッジ等価クラスへ適用。

## 2. 品質ゲート実績
1. **単体テスト一式**: `:fugu-map-gateway:test :fugu-map-gateway:jar --rerun-tasks --no-daemon` — **BUILD SUCCESSFUL（18 クラス 134/134 PASS・0 fail / 0 error / 0 skip）**
2. **独立 Read-Only パトロール（`meta/muse-ember-1.1#max` × 並列 3 体）**:
   - Patrol-1（allowlist/MIME/CSP/MapHttpRouterTest/WOFF2実体）: **PASS（P0=0 / P1=0 / P2=0）**
   - Patrol-2（fonts.css/HTML/CSS/ゼロCDN/WebBundleIntegrityTest）: **PASS（P0=0 / P1=0 / P2=3 非ブロッキング、P2-1 の計画書クラス名表記は反映済み）**
   - Patrol-3（b242-fugu-map.mjs/スコープ隔離/秘匿スキャン）: **PASS（P0=0 / P1=0 / P2=0）**
3. **隔離 `slot-2` ライブテスト（`b242-fugu-map`）2 回連続 PASS**:
   - Run 1: `docs/audits/2026-12-14-B-242g-evidence/run1-b242-fugu-map.json`（`pass=true steps=5 fuguVia=0 EXIT 0`、SHA-256 復元一致）
   - Run 2: `docs/audits/2026-12-14-B-242g-evidence/run2-b242-fugu-map.json`（`pass=true steps=5 fuguVia=0 EXIT 0`、SHA-256 復元一致）
   - 両回とも未認証 `fonts.css` / WOFF2（200 / `font/woff2` / `wOF2` / 404）および実ブラウザ `document.fonts` ロード検証（`IBM Plex Sans JP` / `IBM Plex Mono`）を PASS。
4. **独立マルチモーダル Visual QA（Vision 実画像全 8 枚）**:
   - 対象: `docs/audits/2026-12-14-B-242g-evidence/*.png`（全 8 枚）
   - 判定: **PASS（P0=0 / P1=0 / P2=0）** — IBM Plex Sans JP / ドット付きゼロの IBM Plex Mono 鮮明描画、5 タブ 1 行維持、B-242f R1 修正 4 点すべて維持、文字切れ・豆腐・溢れゼロ。

## 3. 非接触・安全確認
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・人の OP 名 5 名・秘密情報はすべて非接触。

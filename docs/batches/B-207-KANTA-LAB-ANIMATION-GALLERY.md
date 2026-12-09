# Batch B-207: KantaLab 3D アニメーション一覧（全 108 技リアルタイム 3D ビューア）＆ B-193 戦闘刷新ショーケース反映

- **Status**: `CLOSED`
- **Date**: 2026-12-07
- **Scope**:
  1. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`）読み取り専用 108 モーション API＆B-193 キュレーション:
     - `src/mc_live_hub/catalog/animations.py`: `distribution/combat-studio/motions/*.json`（全 6 職 × 18 技 = **108 クリップ**、`<= 256 KiB`・`repo_root` 境界検証・`sounds` 除外・SHA-256 16 桁不透明 ID・日本語ハイライト/種別自動生成）および VFX PNG アトラス 4 枚（`particle`/`trail`/`decal`/`glow`・PNG マジックバイト・`<= 4 MiB`）を安全収集し、全クリップおよびカタログ全体に Fail-Closed `assert_public_safe()` を強制。
     - `src/mc_live_hub/routers/public.py`: 厳格 GET 専用エンドポイント `GET /api/lab/animations`・`GET /api/lab/animations/atlas/{atlas_key}`・`GET /api/lab/animations/{anim_id}` を追加（全ルート `X-Content-Type-Options: nosniff`・非 GET `405`・不正/パストラバーサル `404`）。
     - `src/mc_live_hub/catalog/collector.py` / `watcher.py` / `schemas.py`: B-193 戦闘モーション＆技エフェクト全面刷新をキュレーション機能 `feat-combat-v2-motions-and-vfx`（`2026-12-07`・証跡 PNG 6 枚・関連コマンド `/class`/`/js1`/`/js2`）および `rate-combat-v2-motions` として登録し、モーション/アトラス変更時の自動リフレッシュ（異常時は直前安全スナップショット保持）を統合。
     - `src/mc_live_hub/routers/pages.py` & `src/mc_live_hub/web/`: 固定版 Three.js（`three.module.js` / `OrbitControls.js`、外部 CDN ゼロ）を `_ALLOWED_ASSETS` フラット許可リストへ追加。
  2. `mc-live-hub` フロントエンド（`web/anim-eval.js`, `web/anim-viewer.js`, `web/lab.js`, `web/lab.css`）:
     - 5 番目のビュータブ **`アニメーション一覧`（`108` バッジ・`?view=animations` / `#animations` ディープリンク対応）** と、注目機能カード／ドロワーからの直通ボタン `▶ 108技を3Dアニメーション一覧で見る` を新設。
     - 遅延ロード型・読み取り専用 1:1 3D WebGL ビューア（Engine V2 13 ボーン・17 イージング・分割防具 ON/OFF・二刀流/浮遊武器 `space="root"`/スミア・4 アトラス VFX V4・奥義カットインレターボックス＋ルート追従シネマティックカメラ・再生/一時停止/スクラブ/速度/カメラ 4 プリセット/前後の技/`💬 この技に意見を送る` 事前入力・`prefers-reduced-motion` ピーク静止・タブ切替時の完全 WebGL `dispose()`・WebGL 非対応フォールバック）を実装。
     - 職（6 職）・種別・キーワード絞り込みと 108 枚カードグリッド（デスクトップ `1440×900` ファーストビューに 1 行目 4 枚を表示、モバイル `390×844` 横スクロール 0）、さらに下部にペット・動物・3D ボス等の既存メディアを横断閲覧できる **`その他のモーション・動画（ペット・ボス・演出）`**（97 件）セクションを追加。
  3. `tests/test_animations.py`, `tests/test_frontend_routes.py`, `tests/test_collector.py`: 全 108 クリップ実リポ検証・公開安全・非 GET `405`・トラバーサル `404`・XSS/CSS/禁止語準拠・自動リフレッシュ Fail-Closed テストを追加。
- **Out of Scope / Guardrails**:
  - ローカル書き込み可能な `combat-studio`（`127.0.0.1:4173`）の公開・プロキシは一切行わず、すべて `mc-live-hub`（`:8002`）内の読み取り専用 API と静的アセットで完結。
  - 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・`distribution/resourcepack/FuguGachaTickets.zip`・`.env`・`secrets/` への非接触。
  - サーバープラグイン JAR・Fabric Companion MOD の変更なし。
  - KantaLab 公開文面およびフロントエンドコードに `innerHTML`/`outerHTML`/`insertAdjacentHTML`/`document.write`、`!important`、CSS `-gradient(`、`box-shadow`、開発内部語（バッチ ID・パス・モデル名等）を一切含めない。
- **Verification Plan**:
  1. `node --check`（`lab.js` / `anim-eval.js` / `anim-viewer.js`）および `mc-live-hub` 全 `pytest` スイート 100% PASS。
  2. 独立 Read-Only コードパトロールでセキュリティ・サニタイザ・WebGL 破棄・テスト網羅の `P0=0 / P1=0` 確認。
  3. `mc-live-hub`（`:8002`）のみ安全再起動（他 Platform サービス非接触）し、ローカル `:8002` および公開 `https://knt5.com/progress/`・`/api/lab/animations`・アセット/アトラスの HTTP 200 確認。
  4. 実 Chromium Playwright E2E（デスクトップ `1440×900`・モバイル `390×844`、エラー 0・横溢れ 0）および独立マルチモーダル Visual QA（`gemini-4-neon-high`）で全 5 枚 `PASS（P0=0 / P1=0 / P2=0）` 確認。

## Verification Results (2026-12-07)
- **Syntax & Pytest (`mc-live-hub`)**: `node --check` 全 3 JS ファイル PASS、`pytest` **177/177 PASS**（0 fail / 0 skip・全 108 クリップ＋4 アトラス＋B-193 6 枚＋XSS/CSS/禁止語/ナビロック全検証）。
- **Independent Read-Only Code Patrol**: **PASS (`P0: 0 / P1: 0 / P2: 3`)** — Round 2 で P2 全件（`/api/lab/animations` への `X-Content-Type-Options: nosniff` 追加、`isScrubbing` 解除強化、カテゴリ切替時の WebGL 維持、破棄後テクスチャ `onLoad` 解放ガード）も解消済み。
- **Live Service & Public URL Verification**:
  - `mc-live-hub` のみ安全再起動（uvicorn listener PID `34024` / `127.0.0.1:8002`、他サービス無停止）。
  - `GET http://127.0.0.1:8002/health` → `200 ok`、`GET https://knt5.com/api/lab/animations` → `200`（`X-Content-Type-Options: nosniff`, `total=108`, `new_count=12`）、`/progress/`・全 JS/CSS・VFX アトラス 4 枚・詳細 JSON すべて公開 `200` 確認。
- **Real Chromium Playwright E2E**: `console.error = 0`、`pageerror = 0`、`HTTP >= 400 = 0`、横スクロール溢れ 0（`1440×900`・`390×844`）、WebGL 3D 描画・108 枚グリッド・職フィルタ 18 件・奥義カットイン・意見事前入力・97 件その他メディア・タブ切替 WebGL 破棄を確認。
- **Independent Multimodal Visual QA (`gemini-4-neon-high`)**:
  - Round 1: `NEEDS_TUNE` (`P0: 0 / P1: 2 / P2: 2` — 1440×900 ファーストビューにカード行表示、演出カメラカットイン頭/浮遊武器見切れ、モバイル `職` ラベル配置、モバイルヒント文言)。
  - Round 2 → Final (Shot 01 再撮影含む): **全 5/5 枚 PASS (`P0: 0 / P1: 0 / P2: 0`)**。
  - 証跡ギャラリー: [`docs/audits/2026-12-07-B-207-evidence-shots/`](../audits/2026-12-07-B-207-evidence-shots/)
    1. `01-kantalab-combat-feature-card.png`（注目カード＋5 タブバー `アニメーション一覧 108`＋直通 CTA）
    2. `02-kantalab-anim-gallery-warrior.png`（1440×900 戦士 `兜割り` 3D ステージ＋1 行目 4 カード）
    3. `03-kantalab-anim-gallery-assassin-cutin.png`（1440×900 アサシン奥義 `絶影・百花繚乱斬` 演出カメラ＆カットイン全身・浮遊双剣フレーム内収まり）
    4. `04-kantalab-anim-mobile.png`（390×844 モバイル縦積みフィルタ・横溢れ 0）
    5. `05-kantalab-other-media-strip.png`（1440×900 その他モーション・動画 97 件ギャラリー）
- **Protected Assets Untouched**: `C:\Users\12100f\Desktop\26.2 - コピー` 最終更新 `2026-10-24`、`pins.json`・`FuguGachaTickets.zip`・`.env`・`secrets/` すべて無変更確認済み。

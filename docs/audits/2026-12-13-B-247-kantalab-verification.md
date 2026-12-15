# Batch B-247 検証記録: グルメ料理＆Wave 6 AI 3D 試作品 実機追加撮影＆KantaLab ショーケース反映

- **実施日**: 2026-12-13
- **状態**: **CLOSED PASS**
- **対象バッチ**: [B-247](../batches/B-247-KANTALAB-COOKING-SHOWCASE.md)（対象機能: B-185 / B-240 / B-246）
- **対象ブランチ / 統合先**: `feat/b247-kantalab-cooking` → `main`（`93a73b92` ＋ 最終検証ドキュメント統合）
- **外部反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（公開 URL: `https://knt5.com/progress/` / ローカル `127.0.0.1:8002`）

---

## 1. 実機 Minecraft 26.2 OpenGL（`1280×720`）追加撮影＆回帰結果

- **試作品シード**: B-246 Wave 6 Final 視覚監査合格の 5 試作品（`ai:b247_ramen` 41p/726q・`ai:b247_parfait` 37p/978q・`ai:b247_hamburg` 40p/576q・`ai:b247_pizza` 39p/522q・`ai:b247_sushi` 42p/600q）＋ 24×24 アイコン＆定番発見 18 種を検証 `slot-1` へ一時シードし、撮影終了後 SHA-256 照合で完全復元（`cooking.db`・`server.properties`・`ops.json` 全一致）。
- **ショーケース実機撮影（`FUGU_BOT_COOKING_SHOWCASE=1` / `real-client-test.ps1 -Scenario cooking-ui`）**:
  - `CLIENT exit=0`, `reportPass=True`, `screenshots=45`（静止画 9 枚＋360°回転 36 フレーム）, `fuguErrors=0`, `EXIT 0`
  - 36 フレームを `ffmpeg`（`libwebp_anim`, `scale=960:-2:flags=lanczos`, `12fps`, `-loop 0`, `-q:v 78`）で `04-ui-studio-rotate.webp`（`183,826 B`, `RIFF`/`WEBP`/`VP8X`/`ANIM` 確認済み）へエンコード。
  - 保存先: [`docs/audits/2026-12-13-B-247-evidence-shots/`](./2026-12-13-B-247-evidence-shots/)（全 10 メディア: `01-world-kitchen-6stations-feast.png`〜`10-menu-cooking-panel.png`）
- **実機 13 枚（9 PNG ＋ 360° 回転 4 キーフレーム）独立マルチモーダル Visual QA**:
  - 結果: **PASS（`P0=0 / P1=0`）** → [2026-12-13-B-247-evidence-visual-qa.md](./2026-12-13-B-247-evidence-visual-qa.md)
  - Mojang 赤ロード画面混入 `0/13`、全 6 器具＋「魔王のフルコース」大皿、Wave 6 AI 3D 試作品 5 品食卓＆壁面額縁展示、手持ち 3D ラーメン＋ドロップ 3D パフェ＋ホットバー 5 アイコン、日本語食材表示、定番 18/40 発見済み図鑑、360° 全 4 方位滑らか回転を確認。
- **通常モード非破壊回帰＆本番 JAR 汚染ゼロ確認**:
  - `:fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:test --no-daemon`: **BUILD SUCCESSFUL（231 tests PASS）**
  - `FUGU_BOT_COOKING_SHOWCASE` 未設定の通常 `real-client-test.ps1 -Scenario cooking-ui`（`slot-1`）: **`reportPass=True`, `screenshots=10`, `fuguErrors=0`, `EXIT 0`**
  - `:fugu-companion-fabric:jar` 出力 `FuguCompanion-0.1.6-S9.jar`（`4,592,611 B`）: **`BOT_HITS=0`**
  - 独立コードパトロール（R1〜R3）: **PASS（最終 R3 `P0=0 / P1=0 / P2=0`）** → [2026-12-13-B-247-patrol-clientbot-r3.md](./2026-12-13-B-247-patrol-clientbot-r3.md)

---

## 2. KantaLab（`mc-live-hub`）反映・単独再起動・ライブ検証結果

- **変更ファイル（`C:\Users\12100f\Desktop\Platform\services\mc-live-hub`）**:
  - `src/mc_live_hub/catalog/collector.py`: `_CURATED_BATCH_FEATURES` 最上位へ `"B-246"`（`feat-gourmet-cooking-and-ai-3d`）、`_COMMAND_GLOSSARY["/cook"]`（`chef`/`recipes` 整合）、10 メディア定義、2 レートカード（`rate-gourmet-cooking-utensils-and-dishes` / `rate-gourmet-cooking-ai-3d-visual`）を追加。
  - `src/mc_live_hub/services/ai_search.py`: グルメ料理・6 大器具・AI 3D・見た目スタジオ・シェア食卓・マロン等の同義語＆ひらがな正規化（`りょうり`・`くんせい`・`だいざら`）を追加。
  - `src/mc_live_hub/web/lab.js`: `SHOWCASE_MEDIA_FEATURE_IDS` 先頭に `"feat-gourmet-cooking-and-ai-3d"` を追加。
  - `tests/test_collector.py` / `tests/test_ai_search.py`: 新規 B-246/B-247 回帰テスト追加。
- **単体・静的・コードパトロール**:
  - `node --check lab.js`: **exit 0**
  - `pytest -q`: **224 passed**
  - 独立コードパトロール: **PASS（`P0=0 / P1=0`、検出 P2 表現＆`/cook` usage も追加修正済み）** → [2026-12-13-B-247-patrol-kantalab.md](./2026-12-13-B-247-patrol-kantalab.md)
- **単独安全再起動（`:8002` のみ）**:
  - `mc-live-hub`（`127.0.0.1:8002`）のみ停止→`start-platform.ps1` で再起動し `HEALTHY` 確認。
  - 他 Platform サービス（`:8000`/`:8001`/`:8003`/`:8780`/`discord_bridge`）PID 全 9 件の前後完全一致を確認（無停止）。
- **公開ライブ API 検証（`https://knt5.com`）**:
  - `GET /api/lab/catalog`: HTTP 200、`features[0].id == "feat-gourmet-cooking-and-ai-3d"`（全 60 件最上位）、`screenshots=10`
  - 全 10 メディア URL（`image/png` ×9 ＋ `image/webp` ×1）: 全件 **HTTP 200**、`X-Content-Type-Options: nosniff`、4 番目 WebP に `RIFF`/`WEBP`/`VP8X`/`ANIM` 確認。
  - `/cook` コマンド（`chef`/`recipes` 入り）＆2 グルメ料理レートカード確認。
  - `POST /api/lab/ai-search`（`グルメ料理 AI 3D`・`/cook`）: 双方 **HTTP 200**。
- **実 Chromium Playwright E2E（Desktop `1440×900` & Mobile `390×844`）**:
  - コンソールエラー `0`・ページエラー `0`・HTTP `>=400` エラー `0`・横スクロール溢れ `0px`（Desktop/Mobile/ドロワー全 0）・壊れ画像 `0`。
  - 注目トップ表示・詳細ドロワー（全 10 サムネイル）・ライトボックス（Wave 6 試作品 5 品＆360° 回転 WebP `960×540`）・`/cook` コマンド・2 確率カード・AI 検索・アニメーション一覧先頭 360° WebP カード全項目 PASS。
  - 保存先: [`docs/audits/2026-12-13-B-247-kantalab-shots/`](./2026-12-13-B-247-kantalab-shots/)（全 11 枚）
- **KantaLab 実画面 11 枚 独立マルチモーダル Visual QA**:
  - 結果: **PASS（`P0=0 / P1=0 / P2=1`、検出 P2 の要約文 `3D露店` → `3Dプレビュー` 誤変換も直後に修正＆`:8002` 反映済み）** → [2026-12-13-B-247-kantalab-visual-qa.md](./2026-12-13-B-247-kantalab-visual-qa.md)

---

## 3. 安全境界チェック

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・`.env`・`secrets/`・Minecraft 本番プラグイン/クライアントコード（`src/main`・`src/client`）: **一切未接触**。

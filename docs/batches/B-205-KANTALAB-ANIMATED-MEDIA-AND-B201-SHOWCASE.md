# Batch B-205: KantaLab アニメーションメディア対応（Animated WebP / MP4）＆ B-201 動画ショーケース掲載

- **Status**: `CLOSED`
- **Date**: 2026-12-07
- **Scope**:
  1. `fugu-companion-fabric` (`src/clientBot` のみ・本番JAR不混入): `PetUiBotScenario` にオプトイン録画モード（`FUGU_BOT_B201_ANIM=1` / `-Dfugu.bot.b201Anim=true`）を追加し、B-201 の 3P「わしわし→180°お腹ゴロン＋4足パタパタ」連続モーション（70フレーム@20fps）と 1P「両素手わしわし＋照準ゲージ」モーション（46フレーム@20fps）を実機OpenGLフレーム連番で撮影、ローカル `ffmpeg`（`libwebp_anim`）で高画質・軽量なループ Animated WebP 2本へエンコードして `docs/audits/2026-12-07-B-201-evidence-shots/real-client/` へ保存する。
  2. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`）:
     - `schemas.py`: `CatalogScreenshot` に後方互換の `kind: Literal["image", "animation", "video"] = "image"` を追加。
     - `catalog/collector.py`: `.png` に加え `.webp`（RIFF/WEBP + `ANIM` チャンク検出で `kind="animation"`）・`.mp4`（`kind="video"`）を厳格バリデーション（安全パス・禁止語・12 MiB 上限）付きで許可し、`_hash_repo_sources` でも監視。
     - `catalog/collector.py`: **B-201（ペット ビルド＆スキル・★0→★5覚醒・性格6種・アクセサリ8種・両手わしわし＆お腹ゴロン撫でモーション・非破壊アーカイブ）** をプレイヤー向け日本語で最上位登録（Animated WebP 2本＋UI PNG 4枚＝計6件＋`/pet` レートカード）。
     - `routers/public.py`: `/api/lab/media/{media_id}` を `.png` (`image/png`) / `.webp` (`image/webp`) / `.mp4` (`video/mp4`) に対応させ、`FileResponse`（HTTP Range 206 ストリーミング・`Cache-Control`・`X-Content-Type-Options: nosniff`）で配信。
     - `web/lab.js` / `web/lab.css`: Animated WebP（自動ループ `<img>`）および MP4（`<video muted loop playsinline autoplay preload="metadata">`、ライトボックスは `controls` 付き、`prefers-reduced-motion: reduce` 配慮）を描画し、`▶ アニメ` / `▶ 動画` バッジをカード・ギャラリー・ライトボックスに表示。
- **Out of Scope / Guardrails**:
  - 本番サーバー（`26.2 - コピー`）・`pins.json`・`secrets/` への非接触。
  - サーバー側プラグイン JAR の変更なし（`FuguCompanion-0.1.6-S9.jar` も `BOT_HITS=0 / JIJ_BOT_HITS=0` を維持）。
  - Discord 投稿は行わない。
  - KantaLab 公開文面に開発内部語・バッチID・パス・秘密情報を一切含めない（`sanitizer.py` 全ゲート通過）。
- **Verification Plan**:
  1. `:fugu-companion-fabric:compileClientBotJava` + `real-client-test.ps1 -Scenario pet-ui`（`FUGU_BOT_B201_ANIM=1` で連番撮影＆WebP化、および通常モード回帰 PASS）。
  2. `ffmpeg` 生成 WebP の開始・中盤・終盤キーフレームを抽出し、マルチモーダル Visual QA（`gemini-4-neon-high`）でモーション遷移・破綻ゼロを確認。
  3. `mc-live-hub` 全 pytest テスト（新規アニメーション WebP / MP4 / Range 206 / B-201 テスト含む）100% PASS。
  4. 独立 Code Patrol（READ-ONLY サブエージェント）で `P0=0 / P1=0` 確認。
  5. `main` マージ後、`mc-live-hub`（ポート 8002）を安全再起動し、実サイト（デスクトップ＋モバイル実表示）の HTTP 200 / `image/webp` / Playwright スクショ Visual QA で `P0=0 / P1=0` 確認。

## Verification Results (2026-12-07)
- **Real-client B-201 Animation Capture (`slot-3`, `FUGU_BOT_B201_ANIM=1`)**: `CLIENT exit=0 reportPass=True screenshots=133 fuguErrors=0` → `01-b201-3p-petting-belly-up.webp` (70F@20fps, 968.9 KB, VP8X `0x12`) & `02-b201-1p-dual-hands.webp` (46F@20fps, 903.0 KB, VP8X `0x12`).
- **Normal Regression (`slot-3`, default mode)**: `CLIENT exit=0 reportPass=True screenshots=17 fuguErrors=0`.
- **Multimodal Visual QA (`gemini-4-neon-high` R2, 7 key frames)**: **PASS (`P0=0 / P1=0 / P2=3`)** — 3P player-to-wolf facing reach & seamless 180° belly-up + 4-paw paddle, 1P wolf full face centered above HUD + alternating bare hands.
- **KantaLab (`mc-live-hub`) pytest**: **170/170 PASS** (incl. Animated WebP, MP4 HTTP 206 Range streaming, RFC 9649 VP8X check, repo containment, B-201 6-item curated catalog).
- **Independent READ-ONLY Code Patrol R2**: **PASS (`P0=0 / P1=0 / P2=3`)**.

# B-269: Web 3D リアルタイムマップのモーション検証アニメーション撮影 ＆ KantaLab Web 3D 焦点ショーケース反映

- **状態**: `CLOSED PASS`
- **作成日**: 2026-12-19
- **完了日**: 2026-12-19
- **関連**: [B-242-FUGU-MAP-UNIFIED-SYSTEM.md](./B-242-FUGU-MAP-UNIFIED-SYSTEM.md) / [B-242f-MAP-WEB-UI-V2.md](./B-242f-MAP-WEB-UI-V2.md) / [B-264-KANTALAB-FUGU-MAP-SHOWCASE.md](./B-264-KANTALAB-FUGU-MAP-SHOWCASE.md) / [B-267-KANTALAB-CROPS-AND-COOKING-ANIMATIONS.md](./B-267-KANTALAB-CROPS-AND-COOKING-ANIMATIONS.md)
- **担当モジュール**: `distribution`（ライブ検証シナリオのオプトイン撮影フック・メディア変換）／`docs`（計画・証跡・監査）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab。git 管理外のため直接反映）
- **作業ブランチ / worktree**: `feat/b269-kantalab-web3d-motion` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b269-kantalab-web3d-motion`
- **保護境界**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体コード・リソースパック・`fugu-map-gateway` の本番コードは変更しない。

---

## 1. ゴール / 非ゴール

### ゴール
1. **Web 3D モーション反映の実アニメーション検証**: 実ライブ検証環境（Paper＋FuguMapGateway＋実 Chromium の Web 3D マップ）で、プレイヤー（`fugubot1`）を実際に動かし、Web 3D マップ上の 3D プレイヤーモデルが歩行・旋回・手足の動き・向きを反映し、1P/3P 視点が追従する様子をアニメーション（Animated WebP）として撮影・検証する。既存 `b242-fugu-map` シナリオへ **環境変数で有効化するオプトイン撮影フック**（`FUGU_MAP_WEB3D_MOTION_DIR`）を追加し、通常実行時は既存挙動・スクリーンショット 8 枚を一切変えない。
2. **Web 3D に焦点を当てた KantaLab ショーケース**: KantaLab のカタログへ Web 3D リアルタイムマップ専用の新規フィーチャ（`B-269` / `id="feat-fugumap-web3d-realtime-motion"`）を追加し、実機モーション検証アニメーション 2 本（3P 視点歩行・1P 視点移動）＋静止画 2 枚（3P ポスター・既存 3D 地形パネル）を公開する。`web/lab.js` の `SHOWCASE_MEDIA_FEATURE_IDS` に追加しアニメーション一覧にも出す。AI 検索・テストも更新。
3. 独立パトロール 4 体・Visual QA（キーフレーム／アニメーション／KantaLab 実画面）・ローカル/公開 API・実 Chromium E2E を PASS させ、`main` 統合・通常 `.env` で最終確認する。

### 非ゴール
- ゲーム本体（Companion・`fugu-map`・`fugu-map-gateway`）の機能/コード/見た目/数値の変更。Web 3D の不具合修正は本バッチでは行わない（検証とショーケース反映のみ）。
- Fugu Map 以外の未反映バッチの KantaLab 反映。
- 本番・`pins.json`・既存 `.env` の変更、他 Platform サービスの起動/停止。

---

## 2. 実装設計

### 2-1. ライブシナリオのオプトイン撮影フック（`distribution/live-test/scenarios/b242-fugu-map.mjs`）
- 環境変数 `FUGU_MAP_WEB3D_MOTION_DIR` が設定されているときだけ、Step 5「実ブラウザ3D/2D・視点…」の POV 区間で追加撮影を行う（未設定時は完全に従来どおり。既存 5 ステップ・8 スクリーンショット・POV revoke 検証は不変）。
- 撮影条件:
  - 実 Chromium（既存の Playwright `page2`）で BOT1 の **3P POV** と **1P POV** を順に表示。
  - 撮影中だけ CSSOM（`style.setProperty("visibility","hidden","important")`→復元）で `#pov-hud` / `#hud-banner` を非表示（公開メディアにボット名・POV ラベルを写さない）。
  - クリップ矩形は右ドック・上部バーを除外した `(x=0, y=56, width=896, height=504)`（16:9）。
  - BOT1 を実際に歩行・旋回させる（Mineflayer の前進/スプリント＋注視回転、地形・障害物で動けない場合は RCON による円弧移動へフォールバックし、必ず移動量を確認して失敗時は明示エラー）。
  - 連番 PNG を `FUGU_MAP_WEB3D_MOTION_DIR/<3p|1p>/frame-###.png` に保存し、`motion-capture.json` にフレーム数、実測時間、実効 fps、BOT1 の開始/終了位置・変位、yaw/pitch 変化、WS binary 受信数、clip 矩形、地形セクション数、`coordsConfirmed`、`backfillWaitMs` を記録。終了後は BOT1 を元の位置・向きへ復帰。
- **撮影地点の地形表示対策（オプトイン時のみ）**:
  - Step 1 で BOT1/BOT2 を撮影ステージ `(176.5, 73.0, 173.5 / yaw 135°)` へ早期移動し、元位置を `web3dPreStageOriginal` に保存（Step 5 終了時に復帰）。
  - BOT 参加後に RCON `map reload` を実行し、Paper の FuguMap 内部ゲートウェイ再接続（`paperConnected` false→true 待ち）後にオンライン中ボット周辺（radius 2）を地形初期スキャン対象へ含める。スキャンは Step2〜4 の間にバックグラウンド完了。
  - POV 切替後、`#coords-readout` が撮影地点付近（±8）になることを確認し、ゲートウェイの `subscribe_chunks` バックフィル到着のため約 1.4〜1.7 秒待ってから連番撮影を開始。
  - Step 5 冒頭の既存 `#render-stats data-sections>=1` 待ちが空ワールドでタイムアウトしないよう、Step 1 の早期ステージ移動で地形読み込み時間を確保。
- 検証: `node --check distribution/live-test/scenarios/b242-fugu-map.mjs` PASS（差分 `+684 / -0`、既存行変更なし）。

### 2-2. アニメーション変換・証跡（`docs/audits/2026-12-19-B-269-web3d-motion-shots/`）
- `C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe`（`libwebp_anim`）で連番 PNG → **Animated WebP（960×540・`-loop 0`・`VP8X ANIM` ビット・各 12 MiB 未満）** へ変換:
  - `b269-web3d-3p-walk.webp` — 3P 視点でプレイヤーが歩行・旋回しカメラが追従（41F・7.82fps・5.243s・498,468B）
  - `b269-web3d-1p-walk.webp` — 1P 視点で地形・建造物へ歩み寄り向き・上下視点が同期（全 50F 撮影のうち地形が画面に収まる連続先頭 28F・10.76fps・2.602s・317,144B。切り貼り・合成なし、理由を README に明記）
- 静止画・根拠:
  - `b269-web3d-3p-poster.png` — 3P アニメ代表フレーム（frame-025・960×540）
  - `b269-web3d-1p-poster.png` — 1P 補助ポスター（frame-017・KantaLab 未使用）
  - `b269-web3d-3p-frames.png` / `b269-web3d-1p-frames.png` — 6 フレーム抜き出しコンタクトシート
  - `motion-capture-summary.json` — メトリクス・フレーム差分（224×126 グレースケール・等間隔30/27サンプル、全ペア有意差 >0.2）・WebP フレーム数/寸法/ANIM/SHA-256・`liveTest`（撮影実行 J1／未設定回帰 K1）・1P 選択注記
  - `motion-capture.json` — 生メタデータ
  - `README.md` — 撮影・変換手順、出典、ハッシュ、非改変/非合成方針、1P 選択理由、公的安全確認
- 生フレームは `%LOCALAPPDATA%\Temp\opencode\b269-web3d-motion-frames\` に保持し、公開リポジトリには WebP・ポスター・コンタクトシート・サマリのみコミット（サイズ抑制）。

### 2-3. KantaLab 反映（Platform `services/mc-live-hub`）
- `src/mc_live_hub/catalog/collector.py`:
  - `_CURATED_BATCH_FEATURES["B-269"]`: `id="feat-fugumap-web3d-realtime-motion"`, `play="life"`, `stage="テスト公開中"`, `stage_class="is-blue"`。タイトル・summary・detail・specs 4 項目（公開安全な日本語、3P 表現は実装に合わせ「背後から周囲の景色も一緒に確認」に修正、重複表現整理）。
  - `_CURATED_BATCH_DATES["B-269"]="2026-12-19"`、`_CURATED_BATCH_COMMANDS["B-269"]=("/map","/party","/coords","/menu")`、`_CURATED_BATCH_SHOT_SPECS["B-269"]` 4 メディアとキャプション。
  - 並行レーンが B-245c/B-274/B-209/B-257/B-230 等を追加したため、カタログ上の B-269 は上位グループ内（E2E 時点で index 4・70 件中 5 番目）。順序競合は避け、並行レーンのエントリを保持。
- `src/mc_live_hub/web/lab.js`: `SHOWCASE_MEDIA_FEATURE_IDS` に `"feat-fugumap-web3d-realtime-motion"` を追加（アニメーション一覧に 2 アニメ＋2 静止が掲載）。
- `src/mc_live_hub/services/ai_search.py`: `_FUGU_WEB3D_SYNONYMS` を追加。さらに汎用語（`3Dモデル`/`3Dスキン`/`一人称視点`/`三人称視点`）が他ドメイン複合クエリ（例: `ペット 3Dモデル`）で誤爆しないよう、`_FUGU_WEB3D_GENERIC_TRIGGERS`／`_COMPETING_DOMAIN_TERMS` による展開抑制ガードを追加。
- `tests/test_collector.py`: 実カタログ件数に追従、B-269 新規テスト（先頭/ID/日付/主要文言/コマンド/4 メディア順序・キャプション・WebP `kind="animation"`・HTTP 200・`image/webp`・`nosniff`・VP8X ANIM バイト一致・PNG `image`・公開安全・禁止語・ポートなし）、3P 表現断言を更新。
- `tests/test_ai_search.py`: Web3D 固有クエリの一致・公開安全・汎用クエリ/既存機能非破壊・複合クエリでの展開抑制を検証。
- バックアップ: 変更前 Platform ファイルを `%LOCALAPPDATA%\Temp\opencode\b269-kantalab-backup\` へ退避。

### 2-4. 検証・公開反映ゲート（結果）
1. 実装は Ember へ委譲し、撮影フック→ライブ実行→フレーム目視→WebP 変換→KantaLab 実装・テストを実施。
2. ライブ検証（最終シナリオで連続 PASS）:
   - **J1（撮影付き）**: `slot-2`・`FUGU_MAP_WEB3D_MOTION_DIR` 設定・**PASS** exit 0・5 steps・`fuguVia=0`・8 スクリーンショット。3P 41F（変位 14.448・yaw -113.4°・WS binary 1,914）／1P 50F 撮影（変位 11.736・yaw 103.1°・WS binary 1,910）、地形 1114→979 / 883→979、coordsConfirmed=true。証跡 `20261219-114858-slot-2-p9620-b242-fugu-map.json`。
   - **K1（未設定回帰）**: `slot-3`・同 env 未設定・**PASS** exit 0・5 steps・`fuguVia=0`。証跡 `20261219-120644-slot-3-p38204-b242-fugu-map.json`。
   - 両実行のエラーは開発用 `FuguProposalBridge` verify-only 警告 1 件のみ。検証スロットの別レーン残存パーティ／FuguCore claim-proof 台帳はバックアップ後に整理（検証データのみ、本番非接触）。
3. `pytest -q` **254 passed**、`node --check lab.js`／`node --check b242-fugu-map.mjs` PASS。独立パトロール 4 体（Ember×3＋SubQ Savant×1、Read-Only・観点分割）→ **PASS（P0/P1=0）**、P2 指摘（AI 検索誤爆・検証記録・連続 PASS 証跡等）は処置済み。記録: `docs/audits/2026-12-19-B-269-kantalab-web/PATROL-RECORD.md`。
4. KantaLab 検証は専用一時インスタンス（`127.0.0.1:8013`・worktree 参照）で実施し終了後に停止。API/4 メディア HTTP 200（WebP `image/webp`・PNG `image/png`・`nosniff`・SHA 一致・VP8X ANIM）・AI 検索（Web3D 系 1 位／複合クエリ誤爆なし）・実 Chromium E2E（B-269 カード・ドロワー4メディア・アニメーション一覧4カード・ライトボックス1→2・モバイル横溢れ0・エラー0）**PASS**。証跡: `docs/audits/2026-12-19-B-269-kantalab-web/`（`VERIFICATION.md` / `api-media-check.json` / `ai-search-check.json` / `e2e-result.json` / `kantalab-*.png`）。
5. 独立 Visual QA（`gemini-4-neon-high`）: 3P/1P コンタクトシート・ポスター・KantaLab 実画面 9 枚を目視し **PASS（P0/P1=0）**。記録: `VISUAL-QA.md`。
6. `main` 統合（merge commit `506d73e6`）・共有 `:8002` を通常 `.env` で再起動・公開 `https://knt5.com` API/4 メディア/実 Chromium E2E PASS を確認し、計画書を `CLOSED PASS` 化。main には他セッションの既存未コミット 5 件が残るが当方変更パスとは非重複で、これらには未接触。

---

## 3. 完了条件

- [x] `b242-fugu-map.mjs` オプトイン撮影フック（未設定時は完全従来動作）＋`node --check` PASS
- [x] ライブテスト `b242-fugu-map` 実行 PASS（既存 8 スクリーンショット/全 5 ステップ・`fuguVia=0`）＋実ブラウザで BOT1 が実際に移動し Web 3D に反映されたフレームを取得（撮影付き J1 PASS・未設定回帰 K1 PASS の連続 2 回）
- [x] 3P/1P Animated WebP 2 本（960×540・VP8X ANIM・連続フレーム差分/移動量メトリクス）＋ポスター＋コンタクトシート＋サマリ＋README 作成、公開安全（ボット名/内部語なし）
- [x] KantaLab に Web 3D 焦点フィーチャ（`feat-fugumap-web3d-realtime-motion`・4 メディア）追加、`lab.js` アニメーション一覧対応、AI 検索・`pytest` 全 PASS（254 passed・既存他レーン回帰なし）
- [x] 独立パトロール 4 体 PASS（P0=0/P1=0、P2 処置済み）
- [x] 専用一時インスタンスで API・4 メディア HTTP 200/ANIM/SHA 一致・AI 検索・実 Chromium E2E PASS
- [x] 独立 Visual QA PASS
- [x] 検証記録・パトロール記録・Visual QA 記録作成・保護対象非接触
- [x] `main` 統合・共有 `:8002`／公開 `https://knt5.com` 最終確認 PASS・計画書 CLOSED 化・片付け

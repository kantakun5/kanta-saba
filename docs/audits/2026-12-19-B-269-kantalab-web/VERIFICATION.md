# B-269 検証記録（実撮影・KantaLab 検証）

- 対象: [B-269-KANTALAB-WEB3D-MOTION-SHOWCASE.md](../../batches/B-269-KANTALAB-WEB3D-MOTION-SHOWCASE.md)
- 実施日: 2026-12-19
- 判定: **PASS（P0/P1 = 0）**

## 1. ライブ検証（連続 PASS）

| 実行 | スロット | 環境 | 結果 | 主な実測 |
|---|---|---|---|---|
| J1 撮影 | `slot-2` | `FUGU_MAP_WEB3D_MOTION_DIR` 設定 | **PASS** exit 0・steps 5・`fuguVia=0` | 3P 41F/7.82fps/5.243s/変位14.448/yaw -113.4°、1P 50F撮影→28F公開/10.76fps/2.602s/変位11.736/yaw 103.1°、地形 sections 1114→979 / 883→979、`coordsConfirmed=true` |
| K1 未設定回帰 | `slot-3` | 同 env 未設定 | **PASS** exit 0・steps 5・`fuguVia=0` | オプトイン撮影なしで既存 5 ステップ・8 スクリーンショット・POV revoke 検証が従来どおり PASS |

- J1 証跡: `distribution/spikes/evidence/live-test/20261219-114858-slot-2-p9620-b242-fugu-map.json`
- K1 証跡: `distribution/spikes/evidence/live-test/20261219-120644-slot-3-p38204-b242-fugu-map.json`
- 両実行とも `newErrorLines` は開発用 `FuguProposalBridge` の verify-only 警告 1 件のみ（`fuguOrVia=false`、`fuguVia=0`）。`properties`/`ops`/FuguMap・FuguCore `config.yml` の SHA-256 復元一致、Via jar 除去、lease 解放を確認。
- J1 の `web3d motion map reload` note: `sawDisconnect=true reconnected=true`。地形再スキャン＋POV 後バックフィル待ちにより実フレームで 3D 地形・建造物と歩行・旋回・追従を確認。
- 検証スロット補足: 実行前に検証スロット（`slot-2`/`slot-3`）で別レーン実行が残した検証用パーティ行と FuguCore claim-proof 台帳をバックアップ後に整理して再実行した（本番・本番 DB・`pins.json`・`secrets/` は未接触）。

## 2. 単体テスト・構文

- Platform `services/mc-live-hub`: `pytest -q` → **254 passed**（B-269・Web3D AI 検索・他レーン回帰を含む全件）
- `node --check distribution/live-test/scenarios/b242-fugu-map.mjs` → PASS
- `node --check src/mc_live_hub/web/lab.js` → PASS
- B-269 パトロール指摘の複合クエリ誤爆対策として `ai_search.py` に汎用語展開の抑制ガード（`_FUGU_WEB3D_GENERIC_TRIGGERS` / `_COMPETING_DOMAIN_TERMS`）と単体テストを追加し PASS。

## 3. KantaLab API・4 メディア検証（専用 :8013・worktree 参照）

証跡: [`api-media-check.json`](./api-media-check.json)

- `/api/lab/catalog` 200・全 70 機能中 B-269 は index 4（並行レーンの新バッチ追加により上位グループ内 5 番目。当初の「先頭」からは並行追加分だけ後退）。
- 機能 ID `feat-fugumap-web3d-realtime-motion`、`play=life`、`stage=テスト公開中`、`implemented_date=2026-12-19`、関連コマンド `/map` `/party` `/coords` `/menu`。
- 4 メディア（順序・kind）: `animation`（3P WebP）／`animation`（1P WebP）／`image`（3P ポスター）／`image`（B-264 流用 3D 地形）。
  - 3P WebP: HTTP 200・`image/webp`・`nosniff`・498,468 bytes・VP8X ANIM=true・SHA-256 一致
  - 1P WebP: HTTP 200・`image/webp`・`nosniff`・317,144 bytes・VP8X ANIM=true・SHA-256 一致
  - 3P ポスター: HTTP 200・`image/png`・`nosniff`・108,970 bytes・SHA-256 一致
  - 既存 3D 地形: HTTP 200・`image/png`・`nosniff`・250,271 bytes・SHA-256 一致
- 公開文の修正: 3P の過剰な「見回し」表現を「背後から周囲の景色も一緒に確認」に修正、重複表現を整理。3P 表現に対応する単体テスト断言も更新。

## 4. AI 検索（実 API）

証跡: [`ai-search-check.json`](./ai-search-check.json)

- Web3D 系（`Web3D` / `3Dアバター` / `1P視点` / `歩行アニメーション`）は B-269 が 1 位。
- 複合クエリ（`ペット 3Dモデル` / `一人称視点 ペット` / `料理 3Dモデル`）はペット系／料理系が 1 位で B-269 の誤爆なし。
- 全クエリで公開禁止語なし（単体テスト・sanitizer 検査）。

## 5. 実 Chromium E2E（KantaLab）

証跡: [`e2e-result.json`](./e2e-result.json)、スクリーンショット `kantalab-*.png`

- `ok: true`・consoleErrors 0・pageErrors 0・httpErrors 0・failedRequests 0
- B-269 カード（現在 index 4）表示・4 メディア読込・壊れ画像 0
- 詳細ドロワー表示・画像 5（メイン大画像＋サムネイル 4）すべて naturalWidth > 0・壊れ画像 0
- アニメーション一覧（`アニメーション一覧` ビュー）に B-269 メディア 4 カード（`▶ アニメ`×2＋`3D演出`×2）、壊れ画像 0
- ライトボックス 1 枚目 960×540（3P アニメ）→ 2 枚目 960×540（1P アニメ）キャプション切替、次へ動作
- モバイル（390×844）横溢れ 0、デスクトップ横溢れ 0
- 実行後に専用一時インスタンスを停止（共有 :8002 非接触）

## 6. 証跡・品質ゲート

- 独立パトロール 4 体: **PASS（P0/P1 = 0）** → [PATROL-RECORD.md](./PATROL-RECORD.md)
- 独立 Visual QA（`gemini-4-neon-high`）: **PASS** → [VISUAL-QA.md](./VISUAL-QA.md)
- 公開メディア安全性: 撮影時 HUD 非表示（CSSOM）、クリップ `(0,56,896,504)` のみ。公開 4 メディア・コンタクトシート・ポスターにボット名／アカウント名／チャット／デバッグ文字／URL／ポートなし（Visual QA＋サニタイザ検査）。
- 1P 公開アニメは全 50 フレーム撮影のうち、地形が画面に収まる先頭 28 フレーム連続区間を採用（切り貼り・合成なし。理由は [README](../2026-12-19-B-269-web3d-motion-shots/README.md) に明記）。
- 計画書 CLOSED 化・lane/worktree 片付けを実施。

## 7. main 統合・共有／公開最終確認（2026-12-19）

- `feat/b269-kantalab-web3d-motion`（`35e13805`）を `main` へマージ: merge commit `506d73e6`（競合なし）。`main` には他セッションの既存未コミット 5 件（B-260・司令メモ等、当方パスと非重複）が残るが未接触。`check-main-clean` は他セッション分のみで clean=false のまま。
- 共有 `mc-live-hub`（:8002）を通常 `.env`（main 参照）で再起動し `/health` 200。
- 公開 `https://knt5.com`:
  - `/api/lab/catalog` 200・70 機能・B-269 index 4・4 メディア（animation×2 / image×2）。
  - 公開 4 メディア HTTP 200・`nosniff`・サイズ一致（498,468 / 317,144 / 108,970 / 250,271 bytes）・WebP 2 本 RIFF ANIM ビットあり。
  - 実 Chromium E2E **PASS**（`ok=true`・B-269 カード・4 メディア・一覧 4 カード・ライトボックス 960×540→960×540・モバイル横溢れ 0・console/page/http/failed エラー 0）。

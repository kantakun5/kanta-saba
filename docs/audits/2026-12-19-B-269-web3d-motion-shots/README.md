# B-269 Web 3D モーション検証アニメーション（実ブラウザ撮影）

Fugu Map の Web 3D リアルタイムマップ上で、実際に動かしたプレイヤー（3D スキンモデル）の歩行・旋回・手足の動きと、1P/3P 視点のカメラ追従が反映される様子を実ブラウザで連番撮影し、Animated WebP に変換した証跡です。

## 出典（実撮影）

- 実行: `distribution/live-test/scenarios/b242-fugu-map.mjs`（オプトイン撮影フック `FUGU_MAP_WEB3D_MOTION_DIR` 設定時のみ撮影。未設定時は従来どおり）
- ライブ検証（撮影付き・J1）: `live-test.ps1 -Scenario b242-fugu-map -Target ...slot-2` 実行 **PASS**（exit 0・5 steps・`fuguVia=0`）
  - 証跡 JSON: `distribution/spikes/evidence/live-test/20261219-114858-slot-2-p9620-b242-fugu-map.json`
- ライブ検証（未設定時回帰・K1）: `FUGU_MAP_WEB3D_MOTION_DIR` 未設定で `slot-3` 実行 **PASS**（exit 0・5 steps・`fuguVia=0`）
  - 証跡 JSON: `distribution/spikes/evidence/live-test/20261219-120644-slot-3-p38204-b242-fugu-map.json`
- 上記 2 回は同一最終シナリオによる連続 PASS（J1: 11:50 / K1: 12:08）。エラーは両方とも開発用 `FuguProposalBridge` の verify-only 警告 1 件のみ（`fuguVia=0`）。
- 撮影日時: 2026-12-19 11:49〜11:50 JST（`2026-12-19T02:50Z`）
- 環境: 検証スロット `slot-2` の Paper＋FuguMapGateway＋FuguMap、実 Chromium（Playwright）の認証済み Web 3D マップページ
- 撮影クリップ: `(x=0, y=56, width=896, height=504)`（上部バー・右ドックを除外した 16:9）。撮影中だけ CSSOM で `#pov-hud` / `#hud-banner` を非表示にし、終了時に復元

### 地形表示のためのオプトイン処理

- 撮影有効時のみ、Step 1 でボットを撮影ステージ `(176.5, 73.0, 173.5 / yaw 135°)` へ移動した後に RCON `map reload` を実行し、オンライン中ボット周辺を含む地形メッシュを再スキャン（ゲートウェイ再接続を確認）。
- POV 切替後、`#coords-readout` がステージ付近の `視点 X/Y/Z` になるまで待ち、さらに約 1.4〜1.7 秒のバックフィル待ちを入れてから連番撮影を開始（地形到着前の空フレームを防止）。
- 既存の 5 ステップ・8 スクリーンショット・POV revoke 検証・元位置復帰は維持。

## 収録メディア（KantaLab 公開用 4 点のうち本ディレクトリ 3 点）

| ファイル | 種別 | 内容 | サイズ / フレーム |
|---|---|---|---|
| `b269-web3d-3p-walk.webp` | Animated WebP | 3P 視点で BOT1 が実際に歩行・旋回し、3D モデルの手足・向きとカメラが追従 | 498,468 bytes / 960×540 / 41 フレーム / 7.82fps / 5.243 秒 / ループ |
| `b269-web3d-1p-walk.webp` | Animated WebP | 1P 視点で地形・建造物へ歩み寄り、向き・上下視点が同期 | 317,144 bytes / 960×540 / 28 フレーム / 10.76fps / 2.602 秒 / ループ |
| `b269-web3d-3p-poster.png` | 静止画（ポスター） | 3P アニメーション代表フレーム（frame-025） | 108,970 bytes / 960×540 |
| `b269-web3d-1p-poster.png` | 静止画（補助ポスター） | 1P アニメーション代表フレーム（frame-017）。KantaLab 4 メディアには未使用の補助証跡 | 134,132 bytes / 960×540 |

※ 4 点目は既存クリーン画像 `docs/audits/2026-12-19-B-264-kantalab-shots/web-map-3d-pane.png` を流用。

### 1P クリップの連続区間について

1P は撮影自体を全 50 フレーム（4.648 秒）取得しましたが、終盤は旋回で探索済み地形の外（暗幕）を向くため、公開用 WebP は **先頭から連続する 28 フレーム（frame-000〜frame-027、約 2.602 秒）** を採用しています。フレームの切り貼り・合成・描画改変は行っていません（生フレームはローカル `%LOCALAPPDATA%\Temp\opencode\b269-web3d-motion-frames` に保持）。全 50 フレームの撮影メトリクスは `motion-capture-summary.json` の `capturedFrames` / `frames` / `elapsedMs` / `displacement` に保持しています。

## 実測モーション・反映メトリクス

| 項目 | 3P（41 フレーム） | 1P（撮影全 50F → 公開 28F） |
|---|---|---|
| 撮影方式 | `bot-walk`（Mineflayer 前進＋スプリント＋注視回転） | 同左 |
| ステージ | 176.5, 73.0, 173.5 / yaw 135° | 同左 |
| 変位（水平） | 14.448 ブロック | 11.736 ブロック |
| yaw 変化 | -113.4° | 103.1° |
| pitch 範囲 | 17.2° | 17.2° |
| WS バイナリ受信（撮影中） | 1,914 | 1,910 |
| 描画地形セクション数 | 1,114 → 979 | 883 → 979 |
| カメラ座標フォーカス確認 | `coordsConfirmed=true` | `coordsConfirmed=true` |
| 連続フレーム有意差（平均絶対差分） | 16.562（有意ペア 29/29） | 14.386（有意ペア 27/27） |
| 変化ピクセル率（平均） | 34.434% | 34.0% |

- 変位・yaw/pitch・WS 受信は実サーバー・実ブラウザの計測値、フレーム差分は変換前の生 PNG 連番から算出。pitch 範囲は撮影スクリプトの入力スイープ（±0.15rad ≒ 17.2°）由来で、実測 yaw 変化・変位はメタデータから取得。
- 差分メトリクスの定義: 各フレームを 224×126 グレースケールへ縮小し、3P は 41 フレーム・1P は公開 28 フレームの先頭と末尾を含む等間隔 30/27 サンプルについて、連続サンプル間の平均絶対差分（0〜255）と輝度差 >8 の変化ピクセル率を算出。`meaningfulFramePairs` は平均絶対差分 >0.2 のペア数。全サンプルが有意（29/29・27/27）。
- 3P は走行・旋回中の 3D プレイヤーモデル（緑シャツ・肌色の腕・茶色の脚）と、周囲の黄色/灰色/茶色の立体地形・建造物がフレーム間で移動・回転することを確認。
- 1P は視点移動に伴い地形・建造物が画面内で拡大・移動し、上下視点の変化も確認。
- 撮影初期の試行では地形キャッシュ未到達で空フレームになったため、上記の地形再スキャン＋バックフィル待ちを追加し、最終撮影（J1）のフレームを採用。

## 変換・非改変方針

- 生 PNG → Animated WebP は `C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe` の `libwebp_anim` で 960×540 へ Lanczos スケール＋エンコードのみ（`-loop 0`、VP8X ANIM ビットあり）。
- ポスター・コンタクトシートは生フレームの矩形リサイズ・抜き出し合成のみ（内容の描き足し・合成・AI 生成なし）。
- 公開メディアにボット名・テストアカウント名・チャット/デバッグ文字・内部語・URL・ポートは写っていません（HUD 非表示・キャンバス領域のみ）。

## ハッシュ（SHA-256）

- `b269-web3d-3p-walk.webp`: `c8ff27b503ceacbf48623d12cf9b3da15f3057f27697c19ccddcd487834336ed`
- `b269-web3d-1p-walk.webp`: `2a6d716e24e531593793ad87305ec3c499b2a2a2434d59f000dedf316a17d3ee`
- `b269-web3d-3p-poster.png`: `3d7e6eeb8eb821fbb6d8ebc2f5f339036686e015b0ef82fbb055b9c3775a1bb9`
- `b269-web3d-1p-poster.png`: `66b48ff36a549fed7372299e17adc212b857129837068c6cc97c643102f5b819`
- `b269-web3d-3p-frames.png`: `8c210d8339da98a0f57e59d410dc24329bdb433ca2f94a86fc523a7be4a5d1a9`
- `b269-web3d-1p-frames.png`: `7384c01e25f7c952fbc467de09625ec48e2d2cfc38704f293bb3249a73ba5bf9`

詳細メトリクス・フレーム抜粋は `motion-capture-summary.json`、生メタデータは `motion-capture.json` を参照。

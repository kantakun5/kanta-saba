# B-256 メディア経路 実測証跡（Cloudflare `media.knt5.com`）

- 実施: 2026-12-18 22:30〜22:47 JST（指揮官・検証環境）
- 対象: 検証用 MediaGateway（slot-1 `media-gateway/start-gateway.bat` 起動・`127.0.0.1:8787`）＋ Cloudflare トンネル `fugu-media`（`d4559ec6-f4ae-411b-9341-5c9e15812836`）を `start-media-tunnel.ps1 -Ensure` で一時起動し、終了後に `-Stop` とゲートウェイ停止で原状回復。
- 設定: `%USERPROFILE%\.cloudflared\fugu-media.yml`（`docs/ops/cloudflared-media.yml.example` の `<USER>` 置換・.NET UTF-8 no-BOM で配置）。secret/資格情報の中身は未取得・未記録。
- 本番 `26.2 - コピー`・`pins.json`・playit 設定・プレイヤーデータは未変更。検証用ゲートウェイ以外のプロセスには触れていない。

## 1回目（22:32・Jukebox ルール削除前の設定）
生データ: [measure-summary.json](measure-summary.json)、ヘッダ: `*-headers.txt`、ヘルス本文: `health-*.body.json`
- GET `https://media.knt5.com/health` → **200** / total 0.132s / TTFB 0.130s（`Cache-Control: no-store`, `cf-cache-status: DYNAMIC`, Server: cloudflare）
- GET `https://media.knt5.com/packs/FuguUnifiedPack.zip` → **200** 2回
  - 1回目: total **0.859s** / TTFB 0.264s / speed **17,829,045 B/s**（約17.8MB/s） / size 15,321,212 bytes
  - 2回目: total **1.027s** / TTFB 0.158s / speed **14,916,991 B/s**（約14.9MB/s） / size 15,321,212 bytes
  - SHA-256 一致: remote `779705aa803ed2d5ac577ba95dbc8cf608c0f959362306c29fc4b95fe169f77c` = local `26.2/resourcepacks/FuguUnifiedPack.zip` 同一
  - ヘッダ: `Content-Type: application/zip`, `Cache-Control: no-store`, `cf-cache-status: BYPASS`, `x-content-type-options: nosniff`
- Range `-r 0-1023`: **206 Partial Content** / `Content-Length: 1024` / `content-range: bytes 0-1023/15321212`
- 境界（GET ステータス）: `/` 404、`/v1/inspect` 404、`/v1/assets/000.../meta` 404、`/packs/FuguUnifiedPack.zip/extra` 404、`/v1/emoji/catalog` 404、`/packs/..%2Fsecret.zip` 404、`POST /v1/token`（未認証）401
- Jukebox（当時の設定は `/v1/jukebox/...` ルールあり・slot-1 の旧 Gateway jar）: `/v1/jukebox/audio/<64hex>` は **401**（ゲートウェイ認証で拒否。最新 B-221 W2 コードでは 404 JUKEBOX_PATH_ISOLATED だが jar は旧版）
- **playit 旧経路** `http://practically-terrier.tun.ply.gg:58136/health` および `/packs/FuguUnifiedPack.zip`（2回）: すべて `curl (28)` 接続タイムアウト（約21秒）・code=000。**同時比較は実施できず**（B-098 の過去実測 ~206KB/s は参考値であり本測定の比較値ではない）。

## 2回目（22:46・Jukebox ルール削除後＋修正版スクリプト）
- 設定例から `/v1/jukebox/*` ルールを削除（エッジ常時 404 固定）し、`%USERPROFILE%\.cloudflared\fugu-media.yml` を再配置（.NET UTF-8 no-BOM）。
- `start-media-tunnel.ps1 -Ensure` → **exit 0**「接続登録を確認しました（PID 5148）」（ログ: [ensure-r3.out.txt](ensure-r3.out.txt) / [ensure-r3.exit.txt](ensure-r3.exit.txt)）
- 稼働中 `start-media-tunnel.ps1 -Status` → exit 0、tunnel ID 一致、稼働中 PID 5148、**接続登録ログ 2 件**（[ensure-r3.status.txt](ensure-r3.status.txt)）
- GET `https://media.knt5.com/health` → **200** / total 0.138s
- GET `https://media.knt5.com/v1/jukebox/audio/<64hex>` → **404**（Cloudflare エッジで遮断・ingress にルールなし）
- GET `https://media.knt5.com/v1/inspect` → **404**
- `start-media-tunnel.ps1 -Stop` → exit 0、トンネル停止・PID ファイル削除。ゲートウェイ java も停止しポート 8787 解放を確認。

## 3回目（検証最終版・2026-12-18 22:53 頃・修正版スクリプト＋Jukebox ルール削除後）
- `-Ensure` → **exit 0**（接続登録確認）: [ensure-r4.out.txt](ensure-r4.out.txt) / [ensure-r4.exit.txt](ensure-r4.exit.txt)
- 稼働中 `-Status`（生出力を UTF-8 で保存・PID 27368 / 接続登録 3 件を確認）: [ensure-r4.status.txt](ensure-r4.status.txt)
- GET health → **200** / total 0.686s: [health-r4.txt](health-r4.txt)
- GET Jukebox → **404**（エッジ）: [jukebox-r4.txt](jukebox-r4.txt)
- GET inspect → **404**: [inspect-r4.txt](inspect-r4.txt)
- GET パック → **200** / total **1.849s** / TTFB 0.526s / speed **8,284,575 B/s** / size 15,321,212 bytes: [pack-r4.txt](pack-r4.txt) / [pack-r4.headers.txt](pack-r4.headers.txt)
- `-Stop` → **exit 0**: [stop-r4.out.txt](stop-r4.out.txt) / [stop-r4.exit.txt](stop-r4.exit.txt)。ゲートウェイ停止・ポート解放・`media-gw` リース解放済み。
- 速度は回により 8.3〜17.8MB/s（初回 0.86s / 2回目 1.03s / R4 1.85s）。キャッシュは `Cache-Control: no-store` / `cf-cache-status: BYPASS` で、CDN キャッシュヒットには依存しない。

## 補足
- 初回配置で `Get-Content`/`Set-Content -Encoding UTF8`（PS5.1）を使うと日本語コメント付き example が壊れ `yaml: control characters are not allowed` になったため、手順書を .NET UTF-8（BOMなし）読み書きに修正済み。
- 本番の旧配備状態（`26.2 - コピー` は旧設定・B-092 未配備）では URL 切替を実施していない。切替時の設定キーは [media-config-audit.md](../../2026-12-18-B-256-media-config-audit.md) を参照。
- 未実施・未検証: emoji/view の数値 ID ルート許可（`/v1/emoji/<17-20桁>`・`/v1/view/<id>`）は実際の有効 ID での応答実測を行っていない（設定例・テストのみ）。

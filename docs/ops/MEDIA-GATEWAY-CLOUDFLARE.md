# MediaGateway を Cloudflare Tunnel（`https://media.knt5.com`）で公開する

更新: 2026-11-30（B-131 Phase 5）

## 方針

- **Minecraft ゲーム本体（TCP `127.0.0.1:25565`）は `playit`（`atoms-buy.tun.ply.gg`、Tokyo1 11〜18ms）をそのまま維持する**（Cloudflare Tunnel は無料枠で生の Minecraft TCP を通さないため）。
- **HTTP メディア配信（`FuguMediaGateway` `127.0.0.1:8787` — チャット画像・Soundboard パック・Jukebox 音声/カバーアート）** のみを専用 Cloudflare Tunnel（`fugu-media` → `https://media.knt5.com`）へ移行する。
- UAC / 管理者権限不要のユーザー空間実行（`cloudflared.exe`）で完結し、ルーターのポート開放も不要。

## セキュリティ境界（JB-07）

`cloudflared-media.yml` の ingress で公開パスを厳格ホワイトリスト化し、管理系エンドポイント（`/v1/inspect`, `/v1/token/validate`, `/v1/discord/*`, `/v1/assets/*/meta`, `/v1/assets/*/read-token`, `DELETE /v1/assets/*`）は Cloudflare エッジ側で **404** 遮断する:

- `^/health$` → `http://127.0.0.1:8787`
- `^/packs/[A-Za-z0-9._-]+\.zip$` → `http://127.0.0.1:8787`
- `^/v1/token$` → `http://127.0.0.1:8787`（Bearer grant 交換のみ。control secret はトンネル外へ出さない）
- `^/v1/upload$` → `http://127.0.0.1:8787`
- `^/v1/assets/[A-Za-z0-9-]+/bytes$` → `http://127.0.0.1:8787`
- `^/v1/jukebox/(audio|cover)/[a-f0-9]{64}$` → `http://127.0.0.1:8787`（Header-only Bearer 認証＋`Cache-Control: private, no-store`＋`CDN-Cache-Control: no-store`＋`Cloudflare-CDN-Cache-Control: no-store`）
- その他すべて → `http_status:404`

## 検証 `26.2` での起動手順

1. `C:\Users\12100f\Desktop\26.2\media-gateway\start-gateway.bat`（`--jukebox-root "%~dp0..\plugins\FuguJukebox\media"` 付き）を起動。
2. `C:\Users\12100f\Desktop\26.2\media-gateway\start-cloudflare-tunnel.bat`（`fugu-media` トンネル）を起動。
3. `plugins/FuguMediaBridge/config.yml` と `plugins/FuguJukebox/config.yml` の公開 URL は `https://media.knt5.com`（Paper からの制御通信 `control-base-url` は引き続き `http://127.0.0.1:8787`）。
4. 秘密ファイル（`media-gateway.secret`, `discord-webhook.url`, `~/.cloudflared/*.json`, `cert.pem`）は一切コミット・出力しない。

## 実測比較（2026-11-30 検証 `26.2`）

| 項目 | 旧 Singapore playit (`practically-terrier:58136`) | 新 Cloudflare Tunnel (`https://media.knt5.com`) |
|---|---|---|
| 通信暗号化 | 平文 HTTP | 自動 HTTPS (TLS) |
| エッジ地域 | Singapore1（ping 78ms） | 日本エッジ (`KIX`) |
| `/health` ウォーム応答 | 490〜550ms | **60〜71ms（約 8 倍高速）** |
| Jukebox 先頭 64 KiB Range (`206`) | — | **115ms**（即時再生開始） |
| 1 MiB 連続ダウンロード (`206`) | ~206 KB/s（約 5 秒） | **102ms / 10,039 KB/s（約 49 倍高速）** |
| キャッシュ安全性 | — | `CF-Cache-Status: DYNAMIC`, `private, no-store` |
| 管理系 `/v1/inspect` 公開面 | ポート露出 | **404 遮断** |

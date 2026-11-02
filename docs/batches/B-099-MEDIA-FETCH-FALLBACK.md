# B-099 — 画像取得の公開URLフォールバック

状態: **CLOSED（取得フォールバック実クライアント確認済み。1.5MB/HTTPSは任意）**（2026-10-24）  
親: B-097 / B-098 の残り。B-098 の主要目的は CLOSED。

## ゴール

1. loopback 接続でローカル Gateway からサムネ/プレビュー取得に失敗したとき、サーバーが渡した公開 URL にフォールバックする
2. フォールバックするのは **HTTP応答を受け取る前の失敗**（接続拒否、タイムアウト）だけ。`TOKEN_REPLAY` / `OVERSIZED` / `BAD_IMAGE` などは再試行しない
3. 失敗理由をログに出す。トークンや画像の中身はログに出さない
4. 1.5MB画像でも実用速度を測る。東京HTTPS + Caddy は任意の別判断

## 非ゴール

- 本番 `26.2 - コピー`、playit の本番設定、秘密、DB、`playerdata`、`bags.yml`
- プロトコル/握手 `0.1.0` の変更
- B-098 の圧縮・`[画像]`行・サムネの再設計
- 取得トークンの再発行（サーバー側の設計変更）。フォールバックは同じトークンで行う

## 実装

- `MediaPreviewClient.fetchWithFallback` を追加。`MediaGatewayState.fetchOrder` の候補順を使う。
- `MediaPreviewClient.retryable` は `IO` / `TIMEOUT` のみ true。HTTP拒否やトークンエラーは即返す。
- `InlineThumbs`（サムネ、`maxEdge=512`）と `MediaPreviewController`（プレビュー、アニメ可）の両方に適用。
- ログ:
  - `media thumb fetch gateway=<first>`
  - `media thumb fetch fallback next=<public>`
  - `media preview fetch fallback next=<public>`
- テスト: `MediaClientTest.onlyTransportFailuresAreRetriedOnTheNextGateway`、既存の `MediaGatewayStateTest.fetchOrder`。

## 検証

### 1. ローカル Gateway 障害時のフォールバック

1. 検証クライアントを `127.0.0.1:1123` で入る（`localServer=true`）
2. 一時的に `media.properties` の `gateway=` を死んだポート `http://127.0.0.1:8788` にする（終わったら `8787` に戻す）
3. 画像を送り、サムネ/プレビューを開く
4. ログに `media thumb fetch gateway=http://127.0.0.1:8788` → `media thumb fetch fallback next=http://practically-terrier.tun.ply.gg:58136`、成功を確認
5. プレビューも `media preview fetch fallback next=...` で成功
6. `media.properties` を元に戻す

注意: 同じ Gateway の公開 URL にフォールバックするため、Gateway本体が落ちている場合は公開URLも失敗する。このテストは「ローカルURLだけが死んでいる」状態を作る。

### 2. 1.5MB画像

- 1.5MB前後のPNG/JPEGを `192.168.11.12:1123`（`localServer=false`）から送る
- 圧縮後サイズ、`UPLOAD_OK`、サムネ/プレビュー、`[画像]`行の時刻を記録
- 2秒/5秒の目標は厳密に測る。届かなければ圧縮品質・辺を調整する

### 3. 東京HTTPS（任意）

- Playit Premium の `.playit.plus` ドメイン + HTTPS トンネル + Caddy で東京edgeを試す
- 先に Asia の実測で十分か判断する。今回の必須ではない

## 完了条件

- [x] 取得候補順と再試行条件の実装
- [x] `MediaPreviewClient` / `InlineThumbs` / `MediaPreviewController` の適用
- [x] 単体テスト
- [x] 0.1.6-S9 を実クライアントへインストール
- [x] 死んだローカルGatewayからの公開URLフォールバックを実クライアントで確認
- [ ] 1.5MB画像の実測（任意）
- [x] 本番、playit、秘密、DBを触っていない

## 結果

- 2026-10-24: `fetchWithFallback` / `retryable` を実装。`fugu-companion-fabric:test` 成功。`FuguCompanion-0.1.6-S9.jar`（SHA256 `736790A9F210DB164CA1F4A0F05F82BE5FC1D8ACA16073275C24AC004D2E4507`）をビルドし、`.minecraft/mods` と `26.2/client-mods` にインストール。検証サーバー PID 12172、Gateway PID 20544 で再起動。
- 16:23 実クライアント（`127.0.0.1:1123`、`localServer=true`、一時 `gateway=8788`）: upload は `ConnectException` → `fallback next=公開URL` → `UPLOAD_OK`。サムネは `media thumb fetch fallback next=公開URL`、プレビューは 16:24:45 / 16:25:33 に `media preview fetch fallback next=公開URL` を確認。ユーザーが画像を開いて表示を確認。
- テスト後、`media.properties` の `gateway=` は `http://127.0.0.1:8787` に戻した。

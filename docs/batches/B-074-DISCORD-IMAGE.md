# B-074 — Discord 画像をゲーム内で見る / ファイルを選んで送る（I-005 の残り）

状態: **CLOSED**（2026-10-12。検証ライブ 2 回 PASS。本番未配備）

前提: [S9-MEDIA.md](../progress/S9-MEDIA.md) / [I-005-FABRIC-CLIPBOARD.md](../progress/I-005-FABRIC-CLIPBOARD.md) / [plans/01-DISCORD-HUB.md](../../plans/01-DISCORD-HUB.md) §9（D-042）  
親: STATUS は触らない（このバッチの依頼どおり）。配備時の pin 更新は親。

## すでにできていること

- クリップボード画像 → キー **U** → MediaGateway `POST /v1/upload`（Paper はバイトを持たない）
- `/media complete` / `/media discord`（Webhook）/ `/media forget`
- Gateway の magic 検査（png / jpeg / gif / webp）と 2MB 上限、短命トークン、TTL

## ゴール

1. ゲーム内から **ファイルを選んで** 同じ upload 経路で Discord へ送る（パスはサーバーへ送らない）
2. Discord の画像を、クリックした人の Companion だけが **Gateway 経由**で開く（click-to-load）
3. ボットが確認できる範囲のライブシナリオと、目視項目を書く（ライブは回さない）

## 非ゴール

- `fugu-discord-hub` の変更（別エージェントが編集中）
- NSFW 判定器、malware scanner、EXIF 除去の本番パイプライン全体（表示用の PNG 再エンコードだけ行う）
- アニメ GIF の再生（先頭フレームを静止 PNG にする）
- 埋め込み画像・スタンプ・本文中の URL を拾うこと
- Gateway を loopback 以外へ公開すること（HTTPS 本番は S9 の deferred のまま）
- 地図プレビュー、plugin messaging への画像バイト
- ステージ、Paper / クライアント起動、ライブ実行、コミット、`docs/STATUS.md`

## ロックした判断

| 項目 | 判断 |
|------|------|
| バイトの置き場 | 画像バイトは Gateway だけ。Paper は URL・assetId・短命 read token だけ。クライアントは Discord CDN を直接取らない |
| 取り込み URL | `https` かつホストが `cdn.discordapp.com` または `media.discordapp.net` だけ。ポートは 443。userinfo 禁止。リダイレクト先も同じ規則。接続直前に解決先が loopback / private / link-local / CGNAT なら拒否 |
| 種類と大きさ | png / jpeg / gif / webp のみ（magic）。2MB。幅・高さ 8192 以下、総画素 800 万以下。表示用は長い辺 2048 以内の PNG に再エンコード（EXIF は表示側だけ落ちる）。Discord 投稿は今まで通り元バイト |
| 表示 | **自動では開かない**。チャットの「クリックで見る」を押した人にだけ `fugu:media_offer` を送る。NSFW 判定は足さない（S9 は click-to-load のみ） |
| アニメ | GIF は先頭フレームの静止 PNG。webp は保存と Discord 投稿は可、ゲーム内表示は不可（デコーダなし） |
| Discord の入口 | media-bridge が DiscordSRV 1.30.5 の `DiscordGuildMessageReceivedEvent` を `api.subscribe` する（Bukkit の HandlerList は使わない）。MC へ流しているチャンネル（メインまたは game channel 対応）の添付だけ。本文 URL は見ない。自分の Webhook 投稿（本文に `assetId=`）は二重表示しない |
| hub との境目 | 公開 API `DiscordImageOffers.offer(author, cdnUrl, filename, sizeHint)`。discord-hub は呼ばなくてよい。呼ぶならこの API だけにし、独自の画像行は出さない。hub のソースは変更しない |
| ファイル選択 | キー **O**（操作設定で変更可）。AWT のファイルダイアログ。ローカルで拡張子と magic を見てから既存の upload。U のクリップボードはそのまま |
| プロトコル | 共有 Companion protocol は **1 のまま**（定義は `fugu-companion-bridge` にあり、このバッチは触らない）。handshake の mod 版 `0.1.0` も変えない（変えると参加拒否になる）。新しい枠 `fugu:media_offer` の版は **1**。Companion の jar 版は `0.1.1-S9`。hello の feature に `media` を足す（サーバー必須にはしない） |
| 到達性 | Gateway は 127.0.0.1 のまま。離れたクライアントは、届く gateway URL が設定されるまで表示も upload もできない（既存のクリップボードと同じ制限） |

## 枠 `fugu:media_offer`（big-endian、版 1）

`int magic 'FMDA'`、`short version=1`、UTF（unsigned short 長）の assetId / mime / readToken / gatewayUrl、`int byteLength`。文字列は 2048 バイトまで。画像バイトは載せない。read token の audience は `media-read`、jti は 1 回。

## HTTP（Gateway）

| メソッド | 意味 |
|----------|------|
| `POST /v1/discord/import` | `X-Fugu-Media-Secret` + `{"url","sub"}`。許可ホストから取得し inspect して保存。`readToken` を返す。Paper はバイトを受け取らない |
| `POST /v1/assets/{uuid}/read-token` | 既にある asset の read token（クリック毎） |
| `GET /v1/assets/{uuid}/bytes` | `Authorization: Bearer`（media-read）。表示用 PNG。失敗は JSON |

## 並列の分担

| レーン | モジュール | 内容 |
|--------|------------|------|
| G | `fugu-media-gateway` | URL 規則、取得、表示用 PNG、import / read-token / bytes |
| B | `fugu-media-bridge` | クリック行、`/media inbound` と `/media show`、DiscordSRV 購読、offer API、plugin message |
| C | `fugu-companion-fabric` | キー O、表示画面、offer 受信 |

境目（上の HTTP と枠と `DiscordImageOffers.offer`）はこの計画で固定。レーンは同じチャットで順に入れる。

## 手順

1. この計画を書いてから実装する
2. 各モジュールの単体テストと jar（Loom 1.17 に `remapJar` は無い。Companion も `jar`）
3. ライブシナリオ `distribution/live-test/scenarios/discord-image.mjs` を書く（実行しない）
4. `docs/ops/VISUAL-CHECKS.md` に目視行を足す
5. 計画を CLOSED にする。STATUS / ROUTE は親

## 完了条件

- [x] ファイル選択で既存 upload に載る。パスは Paper に行かない
- [x] Discord 添付はクリックした人だけが Gateway 経由で開く。自動表示しない
- [x] 許可外 URL・種類・大きさは Gateway が拒否する。Paper は画像バイトを持たない
- [x] 単体テストが通る。検証ライブ 2 回 PASS。本番ピンは未更新（配備時）

## 結果（2026-10-12）

**足したもの**: キー O のファイル選択（既存 upload）。Discord 添付のクリック行と `fugu:media_offer`。Gateway の `POST /v1/discord/import`、`POST /v1/assets/{uuid}/read-token`、`GET /v1/assets/{uuid}/bytes`。media-bridge が DiscordSRV を自分で購読する。`fugu-discord-hub` は未変更。

単体テスト: gateway 28、bridge 11、companion 5。失敗 0。jar まで。Companion の成果物は `jar`（`remapJar` タスクは Loom 1.17.19 に無い）。

**親が配備前にやること**: Companion の jar 名を `FuguCompanion-0.1.1-S9.jar` に合わせる（`distribution/client-installer/pins.json`、`installer-manifest.json`、`distribution/patchnotes-site/client/latest.json`）。共有 protocol は 1、hello の mod 版は `0.1.0` のまま。枠 `fugu:media_offer` の版は 1。hello の feature に `media` を足した（必須にはしていない）。

ライブシナリオ `distribution/live-test/scenarios/discord-image.mjs` は検証で 2 回 PASS（下）。目視は [VISUAL-CHECKS.md](../ops/VISUAL-CHECKS.md) の「Discord 画像」。

## 実装チャットへの依頼文

B-074 のゴール・非ゴール・ロックした判断だけを実装する。`fugu-discord-hub` と `docs/STATUS.md` は触らない。ライブは回さない。

## 結果

証拠: `20261012-022753-discord-image.json`、`20261012-022915-discord-image.json`（どちらも 7/7、`newErrorCount=0`）。

手順: 参加、許可外ホスト（BAD_HOST）、http（BAD_SCHEME）、クリック id だけ配信（URL は出さない）、表示は URL をエコーせず CDN_HTTP、不明 id は「不明な画像」。

数字: クリック id は `3aded52e` と `6ce1ba1f`。

飛ばしたこと: クライアント描画（VISUAL-CHECKS）。ゲートウェイが止まっていても、バイトを持たず閉じて失敗する想定。

残: メディアゲートウェイ（`start-gateway.bat`）が必要で、`127.0.0.1:8787` に束ねてある。公開するまで離れたプレイヤーは使えない。Companion `0.1.1-S9` のピンは配備時に更新。目視は未。本番未配備。

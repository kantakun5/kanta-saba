# MediaGateway を playit で出す

更新: 2026-10-22（B-098 調査。手順の本体は B-091）。この文書は手順だけ。トンネルは開かない。本番への stage は [B-092](../batches/B-092-PROD-DEPLOY.md)。

ゲーム参加用の TCP（`atoms-buy.tun.ply.gg` → `127.0.0.1:25565`）は触らない。画像用は **別の TCP トンネル**。

## 待受

Gateway はこれまでどおり `127.0.0.1:8787` だけをlistenする。外向きに `0.0.0.0` へは開けない。同じ PC の Playit エージェントが、新しいトンネルのローカル先を `127.0.0.1:8787` にする。

印字だけ（playit は起動しない）:

```powershell
powershell -NoProfile -File docs\ops\media-gateway-playit.ps1
```

## トンネル

1. いまゲームに使っている Playit.gg エージェントを常駐させたままにする
2. [Tunnels](https://playit.gg/account/tunnels) でトンネルを追加する
3. 種別は **TCP**。ローカルアドレス `127.0.0.1`、ローカルポート **8787**
4. 公開された `ホスト:ポート` を控える。`atoms-buy.tun.ply.gg` を書き換えない

## 地域（2026-10-23 更新）

- 現在の媒体トンネル `practically-terrier.tun.ply.gg` は **Asia（Singapore、`209.25.142.16`、ping 78ms）**。ホスト名とポート `58136` は変わらず、A レコードだけ Mumbai から変わった。同じ562KB PNGの upload は 2.73秒（約206KB/s）。
- 2026-10-22 時点は Mumbai（`209.25.143.16`、ping 140ms）だった。ゲーム用 `atoms-buy.tun.ply.gg` は `69.9.190.16`（Tokyo、11〜18ms）。
- **UDP の Japan は使わない。** MediaGateway は HTTP/1.1（TCP）なので、UDP トンネルでは画像を運べない。東京にこだわるなら HTTPS + Caddy。
- 比較手順と実測は [B-098](../batches/B-098-MEDIA-EXTERNAL-SPEED.md)。旧トンネルは新トンネルの検証が終わるまで消さない。

## 合言葉

値はこの文書に書かない。リポジトリに置かない。チャットやログに出さない。

1. Gateway の隣に `media-gateway.secret` を作り、1 行だけ書く（git 対象外）。16 文字以上。例ファイルの `change-me` のままでは本番起動が拒否される
2. `start-gateway.bat` は `--production --secret-file` でそのファイルを渡す。中身は表示しない。ファイルが無いと起動しない
3. `plugins/FuguMediaBridge/config.yml` で `production: true`、`shared-secret-file`（同じファイルへの絶対パスでよい）、`control-base-url: "http://127.0.0.1:8787"`、`public-gateway-url: "http://公開ホスト:公開ポート"` を付ける。`dev-only-change-me` や空は本番ではプラグインが起動しない
4. 開発のまま（`production: false`、ファイル無し）は `allow-dev-secret: true` を明示したときだけ開発用の値が使える。ログに「本番の合言葉ではない」と SEVERE が出る
5. **control secret は公開 URL に送らない。** Paper の制御呼び出しは `control-base-url`（loopback）だけを使う。`public-gateway-url` は Companion に渡す URL で、secret を含まない

Paper と Gateway の合言葉は同じにする。

## プレイヤーから届く URL

`plugins/FuguMediaBridge/config.yml`:

```yaml
control-base-url: "http://127.0.0.1:8787"
public-gateway-url: "http://公開ホスト:公開ポート"
```

パスもユーザー情報も付けない。`public-gateway-url` はクリック表示と Companion のアップロード先に使う。Paper 自身の import / read-token / token / meta は `control-base-url` に送る。**secret は `public-gateway-url` に送らない。**

B-095 以降、アップロード（ファイルは既定キー J、クリップボードは U）の送り先は、入室時に `fugu:media_config` v2 でこの URL と短命 grant を Companion へ渡す。B-108 以降、Companion は grant を `/v1/token` に送って 1 回限りの upload token を得る。grant が無い旧クライアントは upload できない（fail closed）。

サーバーから URL が来ないとき（MediaBridge 無し、旧サーバー、単独ワールド）は `media.properties` の `gateway=` を使う:

```properties
gateway=http://公開ホスト:公開ポート
```

サーバーから届いた URL はメモリだけに置き、`media.properties` は書き換えない。通信は HTTP（TLS なし）。read token は短命で 1 回。画像の中身を判定する仕組みは足していない。

## クライアントの版

jar は `FuguCompanion-0.1.6-S9`（B-095 / B-097 / B-098 / B-099 / B-108）。握手の mod 版は `0.1.0` のまま（変えると参加拒否）。枠 `fugu:media_offer` は版 1、`fugu:media_config` は版 2（v1 も decode 可能）。

表示バイトは、新しい Companion がアニメを要求したときだけ複数フレームになる。古い Companion は今までどおり静止 PNG（webp も先頭フレームの PNG、gif も先頭の 1 枚）。

配備時に親がピンを合わせる（このバッチでは書き換えない）:

- `distribution/client-installer/pins.json` の `companion.filename`
- `distribution/client-installer/installer-manifest.json`
- `distribution/patchnotes-site/client/latest.json` の `companionFilename`

目視は [VISUAL-CHECKS.md](VISUAL-CHECKS.md) の「webp と動く GIF」。

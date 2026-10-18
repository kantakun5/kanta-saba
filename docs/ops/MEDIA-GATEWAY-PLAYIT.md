# MediaGateway を playit で出す

更新: 2026-10-18（B-091）。この文書は手順だけ。トンネルは開かない。本番への stage は [B-092](../batches/B-092-PROD-DEPLOY.md)。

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

## 合言葉

値はこの文書に書かない。リポジトリに置かない。チャットやログに出さない。

1. Gateway の隣に `media-gateway.secret` を作り、1 行だけ書く（git 対象外）。16 文字以上。例ファイルの `change-me` のままでは本番起動が拒否される
2. `start-gateway.bat` は `--production --secret-file` でそのファイルを渡す。中身は表示しない。ファイルが無いと起動しない
3. `plugins/FuguMediaBridge/config.yml` で `production: true` と `shared-secret-file`（同じファイルへの絶対パスでよい）を付ける。`dev-only-change-me` や空は本番ではプラグインが起動しない
4. 開発のまま（`production: false`、ファイル無し）は今までの開発用の値が残る。ログに「本番の合言葉ではない」と出る

Paper と Gateway の合言葉は同じにする。

## プレイヤーから届く URL

`plugins/FuguMediaBridge/config.yml`:

```yaml
gateway-base-url: "http://公開ホスト:公開ポート"
```

パスもユーザー情報も付けない。クリック表示の offer はこの URL を Companion に渡す。Paper 自身もこの URL へ import / read-token を送るので、その PC からこの URL に届くこと。

アップロード（ファイルは既定キー J、クリップボードは U）は各クライアントの `config/fugu-companion/media.properties`:

```properties
gateway=http://公開ホスト:公開ポート
```

通信は HTTP（TLS なし）。read token は短命で 1 回。画像の中身を判定する仕組みは足していない。

## クライアントの版

jar は `FuguCompanion-0.1.2-S9`。握手の mod 版は `0.1.0` のまま（変えると参加拒否）。枠 `fugu:media_offer` は版 1 のまま。

表示バイトは、新しい Companion がアニメを要求したときだけ複数フレームになる。古い Companion は今までどおり静止 PNG（webp も先頭フレームの PNG、gif も先頭の 1 枚）。

配備時に親がピンを合わせる（このバッチでは書き換えない）:

- `distribution/client-installer/pins.json` の `companion.filename`
- `distribution/client-installer/installer-manifest.json`
- `distribution/patchnotes-site/client/latest.json` の `companionFilename`

目視は [VISUAL-CHECKS.md](VISUAL-CHECKS.md) の「webp と動く GIF」。

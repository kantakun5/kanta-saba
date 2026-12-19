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

B-095 以降、アップロード（ファイルは既定キー J、クリップボード画像はチャット入力欄で Ctrl+V。旧 U キーは B-288 で廃止）の送り先は、入室時に `fugu:media_config` v2 でこの URL と短命 grant を Companion へ渡す。B-108 以降、Companion は grant を `/v1/token` に送って 1 回限りの upload token を得る。grant が無い旧クライアントは upload できない（fail closed）。

サーバーから URL が来ないとき（MediaBridge 無し、旧サーバー、単独ワールド）は `media.properties` の `gateway=` を使う:

```properties
gateway=http://公開ホスト:公開ポート
```

サーバーから届いた URL はメモリだけに置き、`media.properties` は書き換えない。通信は HTTP（TLS なし）。read token は短命で 1 回。画像の中身を判定する仕組みは足していない。

## Jukebox 経路の物理分離（B-221 §3.6・B-221b）

Jukebox 音声はメインリスナー `:8787` から分離する。`--production` の有無にかかわらず、メインでは `/v1/jukebox`（末尾スラッシュなし）と `/v1/jukebox/*` を常時 `404 {"ok":false,"code":"JUKEBOX_PATH_ISOLATED"}` で遮断する（`Host` や転送ヘッダの偽装で開かない）。playit のメイン用 TCP トンネル（`:8787`）からも Jukebox は届かない。

`/health` の `jukebox` / `jukeboxMode` は次の 2 状態だけを持つ:

| 状態 | `jukebox` | `jukeboxMode` | 音声の入口 |
|---|---|---|---|
| 既定閉鎖 | `false` | `"disabled"` | なし（メインは常時 404） |
| 専用分離 | `true` | `"split-loopback"` | 専用 `127.0.0.1:<jukeboxPort>` のみ |

旧同居（legacy）共有 Jukebox は製品 JAR に同梱しない。製品 `startServer` に `allowLegacySharedJukeboxForTestOnly=true` が渡された場合は `LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCT` で fail-closed 拒否し、メイン `:8787` で音声を配信する経路は一切残さない（`/health` に legacy の値は出ない）。

専用リスナー（`--jukebox-port <n>` と `--jukebox-root <root>` を同時指定したときだけ起動）は `127.0.0.1` にだけbindし、`GET|HEAD /v1/jukebox/audio/{64hex}` と `/v1/jukebox/cover/{64hex}` だけを提供する（無認証は `401 NO_TOKEN`、不正な hash は `400 BAD_HASH`）。`/v1/jukebox`・`/v1/token`・`/v1/assets/*`・`/packs/*`・`/health` など他全パスは専用側でも `404` で、メイン側の一般転送（`/packs/*`・`/v1/token` 等）の公開範囲は広げない。

製品 CLI は旧同居フラグ `--unsafe-allow-legacy-shared-jukebox-for-test-only` を正式引数として受け付けない。混入時は互換モードへ遷移せず拒否する（凍結 Row10: 製品ビルドへ混入した場合はモード遷移せず Row 2/4/6 相当の拒否理由で起動拒否）。環境変数 `FUGU_REQUIRE_PRODUCTION`（完全一致 `"1"` のみ有効）と引数の組合せで次の理由コードを `stderr` に出して終了コード `1` で拒否する: `PRODUCTION_MODE_REQUIRED`（`FUGU_REQUIRE_PRODUCTION=1` かつ `--production` なし）、`LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCTION`、`INVALID_JUKEBOX_PORT`（`--jukebox-port` の `0`/`-1` 明示やメイン `--port` との衝突を含む。未指定のセンチネル `-1` とは厳格に区別）、`LEGACY_AND_SPLIT_CONFLICT`、`JUKEBOX_ROOT_REQUIRED`、`LEGACY_JUKEBOX_ROOT_REQUIRED`、`JUKEBOX_SPLIT_PORT_REQUIRED`。特に `--jukebox-root` あり・ポートなし・旧同居フラグあり（Row10相当）の混入は `LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCT_CLI` として拒否する（製品CLIに legacy モードは存在しないため、Row 2/4/6 のいずれの条件にも当たらない混入に対する製品側の明示コード）。生成される既定の `start-gateway.bat` は Jukebox 引数を一切含めない（外部音声 OFF）。専用リスナーは `-EnableJukeboxSplitListener` の明示有効化時だけ `--jukebox-port` と `--jukebox-root` を同時付与する。旧シナリオ `b165-jukebox-sync.mjs` は新分離仕様と互換しないため `STANDALONE` モード限定で使う（GATEWAY 分離対応は別バッチ）。

Hunt 動的パック（`FuguRpg` の `HuntModelPack`）について: `hunt.model-pack-enabled=false` のときは仕様どおりミラーも内蔵 HTTP も起動せず `url/zip/sha1` は空になる。ただし既存ミラーファイルは自動削除しない（Gateway の `packs/` に旧ファイルが残るため、不要なら運用者が削除する）。一方で `enabled=true` かつミラー設定が有効な場合に BetterModel が不在／無効なら、fail-closed として既存ミラーを削除し 404 化する（陳腐なバイトを配信し続けない）。

### `jukebox.knt5.com`（コメントアウト済みテンプレート・別承認まで有効化しない）

`distribution/patchnotes-site/cloudflare/config.yml.example` に、末尾の `http_status:404` より前にコメントアウト済みの ingress を置いてある（既存の `knt5.com` / `www.knt5.com` の `/progress`→3847、`/app|…`→8000、`^/map(/.*)?$`→8789、既定→8780 は維持）:

```yaml
  # - hostname: jukebox.knt5.com
  #   path: '^/v1/jukebox/(audio|cover)/[0-9a-f]{64}$'
  #   service: http://127.0.0.1:8786
```

有効化する場合は別承認（G2C/G4）のもとでだけ、①専用リスナーを `--jukebox-port 8786 --jukebox-root <root>` で起動し、②この 3 行のコメントを外して実機の `%USERPROFILE%\.cloudflared\config.yml` へ反映し（その会話での明示 OK が必要。本バッチでは触らない）、③トンネル側に `jukebox.knt5.com` ルートを追加する。パスは音声/カバー本体だけに限定し、メイン `:8787` へは Jukebox を一切流さない。

承認境界: ローカル分離の技術検証（G2A）と配布ピン更新（G2B）、外部公開（G2C/G4）は別々であり、この分離を実装しただけでは外部音声は公開しない。実機の `.cloudflared`・DNS・playit 設定への反映は各回の明示承認まで行わない。

## クライアントの版

jar は `FuguCompanion-0.1.6-S9`（B-095 / B-097 / B-098 / B-099 / B-108）。握手の mod 版は `0.1.0` のまま（変えると参加拒否）。枠 `fugu:media_offer` は版 1、`fugu:media_config` は版 2（v1 も decode 可能）。

表示バイトは、新しい Companion がアニメを要求したときだけ複数フレームになる。古い Companion は今までどおり静止 PNG（webp も先頭フレームの PNG、gif も先頭の 1 枚）。

配備時に親がピンを合わせる（このバッチでは書き換えない）:

- `distribution/client-installer/pins.json` の `companion.filename`
- `distribution/client-installer/installer-manifest.json`
- `distribution/patchnotes-site/client/latest.json` の `companionFilename`

目視は [VISUAL-CHECKS.md](VISUAL-CHECKS.md) の「webp と動く GIF」。

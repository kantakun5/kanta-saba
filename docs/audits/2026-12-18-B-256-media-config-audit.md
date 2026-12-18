# 2026-12-18 B-256 設定キー監査: `https://media.knt5.com` 切替時の正確なキーと推奨値

- 作成: B-256 レーン B（読み取り専用監査）
- 対象コード: `fugu-media-gateway` / `fugu-media-bridge` / `fugu-core-plugin` /
  `fugu-rpg` / `fugu-soundboard` / `fugu-jukebox` / Companion 側クライアント
- 実態確認: slot-1 `C:\Users\12100f\Desktop\26.2\plugins\*\config.yml` と
  本番 `C:\Users\12100f\Desktop\26.2 - コピー\plugins\*\config.yml` は、
  **URL 系キーとファイル更新日時だけ**を確認した（secret 値・webhook・API キーは読まない／出力しない）。
- **本番設定・slot 設定は変更していない。本番は旧状態で `media.knt5.com` 未使用である（§5）。**

## 結論（先に要点）

1. `FuguMediaBridge` は `public-gateway-url`（空なら `gateway-base-url` フォールバック）を
   Companion へ渡す。`https://media.knt5.com` へ切替えるなら、この 2 キーだけを公開値にし、
   `control-base-url` は loopback（`http://127.0.0.1:8787`）のままにする。
2. パック系 3 件（FuguCore 統合パック／FuguRpg Hunt モデル／FuguSoundboard カスタム）は、
   それぞれ構造が違い推奨値が異なる:
   - FuguCore: `unified-resource-pack.public-base-url` = `https://media.knt5.com/packs`
   - FuguRpg: `hunt.model-pack-public-base-url` = `https://media.knt5.com/packs`
     （ただしミラーモード `hunt.model-pack-gateway-path` 必須。従来モードではこのキーは無効）
   - FuguSoundboard: `custom-pack.public-base-url` = `https://media.knt5.com/packs`
3. `FuguJukebox` の `media.gateway-base-url` は **`media.knt5.com` へ切替えない**。
   Jukebox 音声は B-221 W2 でメインリスナーから物理分離されており、専用リスナー
   （`jukebox.knt5.com` → `127.0.0.1:8786`）は別承認まで OFF。外部音声を有効化する場合の
   正しい値は `https://jukebox.knt5.com`（専用オリジン）であり、Bridge の公開 URL とは分ける。
4. Companion の画像アップロード経路は `/v1/token`（Bearer grant → upload token）と
   `/v1/upload`（Bearer token）が必須で、公開 ingress に含める根拠がある（§1）。
   あわせて preview の `/v1/assets/{id}/bytes`、絵文字 `/v1/emoji/{id}`、
   ブラウザ表示 `/v1/view/{id}` も公開 URL 経由のため最小正規表現で許可する。
   制御系（secret 必須の inspect / read-token / meta / discord / emoji catalog 等）と
   loopback 専用（blocks textures）は公開しない。
   Jukebox パスは ingress にルールを置かず、エッジで常時 404 にする（§1）。

---

## 1. MediaGateway の実ルートと公開可否（`MediaGatewayMain.java`）

ingress の allowlist は次の実ルート確認に基づく。Gateway 自身も認証・検証を行うため、
「ingress で通す」≠「無認証で通る」。逆に ingress で通さなければ Gateway まで届かない。

| パス | メソッド／認証 | 外部クライアントの利用 | ingress 判定 | 根拠（ファイル:行） |
|---|---|---|---|---|
| `/health` | GET・認証なし | 死活確認 | **許可** `^/health$` | `MediaGatewayMain.java:1167-1193` |
| `/packs/{name}.zip` | GET・認証なし（IP 単位のレート／同時数制限あり） | MC クライアントのパック取得 | **許可** `^/packs/[A-Za-z0-9._-]+\.zip$` | context `:1194-1204`、名前検証 `:2151-2158`（`[A-Za-z0-9._-]+\.zip`、スラッシュ・ドット始まり不可） |
| `/v1/token` | POST・`X-Fugu-Media-Secret` **または** Bearer grant **または**（dev のみ匿名） | Companion が grant から 1 回限り upload token を発行 | **許可** `^/v1/token$` | Gateway `:1208-1282`（grant 検証 `:1230-1252`、無認証は production で 401 `:1260-1262`）。Companion `MediaUploadClient.java:64-75`（`issueToken` が Bearer grant で POST）。Paper 側の secret 発行は loopback 制御 `GatewayClient.java:116-123` |
| `/v1/upload` | POST・Bearer upload token 必須 | Companion の画像アップロード | **許可** `^/v1/upload$` | Gateway `:1345-1422`（token 検証 `:1367-1386`）。Companion `MediaUploadClient.java:40-47` |
| `/v1/assets/{id}/bytes` | GET・Bearer read token 必須 | Companion のプレビュー取得 | **許可** `^/v1/assets/[A-Za-z0-9-]+/bytes$` | Gateway `:1437-1464`。Companion `MediaPreviewClient.java:161-171` |
| `/v1/assets/{id}/meta` | GET・secret がある場合のみ `sub` 等を追加返却 | Paper の所有者確認のみ | **不許可**（edge 404） | Gateway `:1477-1517`。Paper `GatewayClient.java:147-157`（control へ secret 付き） |
| `/v1/assets/{id}/read-token` | POST・secret 必須 | Paper のみ | **不許可** | Gateway `:1465-1476`。Paper `GatewayClient.java:260-268` |
| `DELETE /v1/assets/{id}` | secret 必須 | Paper のみ | **不許可** | Gateway `:1518-1558`。Paper `GatewayClient.java:208-217` |
| `/v1/view/{assetId}?t=…` | GET・クエリの短命 read token（1 回限り） | ブラウザ表示用クリック URL（非 MOD フォールバック） | **許可** `^/v1/view/[A-Za-z0-9-]+$` | Gateway context `:1574-1580`、`GatewayActions.java:149-152`。URL 生成 `ImageShowCommands.java:191-205`（公開 base から組み立てる。再利用は 401、テスト `MediaGatewayViewEndpointTest.java:97-101`） |
| `/v1/emoji/{id}?anim=…` | GET・Bearer grant 必須 | Companion の Discord 絵文字表示 | **許可** `^/v1/emoji/[0-9]{17,20}$` | Gateway `:1641-1701`（grant 検証 `:1657-1665`）。Companion `DiscordEmojiTextureCache.java:463-482`。ID 形式 `GatewayClient.java:20`（`^\d{17,20}$`） |
| `/v1/emoji/catalog` | POST・secret 必須 | Paper のカタログ同期のみ | **不許可**（数値 ID 正規表現にも入らない） | Gateway `:1611-1640`。Paper `GatewayClient.java:293-300` |
| `/v1/token/validate` | POST・secret 必須 | Paper のみ | **不許可** | Gateway `:1283-1312` |
| `/v1/inspect` | POST・secret 必須 | Paper のみ | **不許可** | Gateway `:1313-1344` |
| `/v1/discord/import` | POST・secret 必須 | Paper のみ | **不許可** | Gateway `:1581-1610` |
| `/v1/discord/post` | POST・secret 必須 | Paper のみ | **不許可** | Gateway `:1702-1803` |
| `/v1/jukebox`・`/v1/jukebox/*`（メイン `:8787`） | 現行 Gateway では常時 `404 JUKEBOX_PATH_ISOLATED` | 音声は配信されない（B-221 W2 分離） | **不許可（ingress にルールなし。エッジで常時 404）** | Gateway `:1804-1810`、`jukeboxIsolated :1980-2000`。専用リスナーは別ポート `:1811-1836`（`docs/ops/MEDIA-GATEWAY-PLAYIT.md:83-95` の `jukebox.knt5.com` コメントテンプレート参照）。指揮官実測（2026-12-18）では slot-1 の旧 jar が未認証で 401 を返し得たため、Gateway 側の 404 に頼らずルール自体を置かない |
| `/v1/blocks/textures/*` | loopback 送信元のみ受理（PUT/DELETE は secret、GET は read token） | サーバー側プロキシが loopback で取得する想定。Companion 直接取得なし | **不許可** | `BlockTextureHandler.java:23-31` 仕様コメント、loopback ゲート `:109-116`。Map Gateway 側 `BlockTextureProxy.java:59`（loopback base から取得） |

補足:

- `/packs/` の Gateway 実装は GET 全量配信（`servePack` の `sendResponseHeaders(200, size)`、
  `MediaGatewayMain.java:2240-2255`）で、Origin 側は `Range` を解釈しない。
  Range 確認は応答の実測（200 全量が返る場合がある）を記録すること（運用手順書に明記）。
- `/v1/token` を ingress で許可しても、production では匿名発行は拒否される
  （`MediaGatewayMain.java:1253-1262`、`allowAnonymousToken` は `--production` と同時指定不可 `:957-961`）。
  外部から必要なのは Bearer grant 経路のみであり、Paper の secret 経路は loopback 制御のまま使う。

## 2. プラグインごとの設定キー・既定値・推奨値

### 2-1. FuguMediaBridge（`fugu-media-bridge`）

| キー | 読取箇所 | コード既定 | jar 内リソース既定 | 意味 |
|---|---|---|---|---|
| `control-base-url` | `GatewayClient.java:35-36` | `http://127.0.0.1:8787` | `config.yml:3` 同値 | Paper → Gateway の制御呼び出し用（下記 secret 付き全経路）。loopback でない場合は `allow-remote-control` が無ければ起動拒否（`:43-46`） |
| `public-gateway-url` | `GatewayClient.java:37` | `""` | `config.yml:7` `""` | 外部クライアント（Companion）へ渡す公開オリジン。有効値は `baseUrl()`（`:504-506`）→ `media_config`（`FuguMediaBridgePlugin.java:45-57`）とブラウザ表示 URL（`ImageShowCommands.java:191-205`）に使われる |
| `gateway-base-url` | `GatewayClient.java:38-40` | （`public-gateway-url` 空時のフォールバック、それも空なら control） | `config.yml:9` `http://127.0.0.1:8787` | レガシー公開フォールバック。`public-gateway-url` が非空なら公開用途では使われない |

- secret 付きで呼ぶ経路はすべて `controlBaseUrl` 側: token 発行 `GatewayClient.java:121`、
  meta `:156`、discord post `:183`・import `:251`、delete `:217`、read-token `:268`、emoji catalog `:300`
  （送信実装 `getWithSecret` / `postJsonStatusWithSecret` `:390-442` も control base 前提）。
- `allow-remote-control` はコード既定 `false`（`:44`）、リソース既定 `false`（`config.yml:5`）。

**切替時の推奨値（control は不変）:**

```yaml
control-base-url: "http://127.0.0.1:8787"      # 変更しない (loopback 維持)
allow-remote-control: false                    # 変更しない
public-gateway-url: "https://media.knt5.com"   # ← 切替先 (パス・末尾スラッシュなしのオリジン)
gateway-base-url: "https://media.knt5.com"     # ← フォールバック側も合わせて公開値にする
```

`gateway-base-url` も合わせて公開値にする理由: `public-gateway-url` を空へ戻した運用者が
loopback フォールバックに気付けない事故を防ぐためと、Jukebox の自動継承
（`JukeboxConfig.java:290-293` が public→legacy の順に読む）や配信前検証
（`prod-preflight-check.ps1` / `stage-prod-26.2.ps1` が両キーを読む）で
「公開値がどれか」を一意にするため。

### 2-2. FuguCore 統合リソースパック（`fugu-core-plugin`）

| キー | 読取箇所 | コード既定 | jar 内リソース既定 | 意味 |
|---|---|---|---|---|
| `unified-resource-pack.public-base-url` | `UnifiedResourcePackHost.java:89` | `""` | `config.yml:142` `""` | 空なら LAN IP＋内蔵 HTTP ポートで組み立て（`:179-182`）。非空ならその base で公開 URL を作る |
| `unified-resource-pack.http-path` | `UnifiedResourcePackHost.java:90` | `/FuguUnifiedPack.zip` | `config.yml:141` 同値 | 公開 URL のパス部分 |
| `unified-resource-pack.gateway-pack-path` | `UnifiedResourcePackHost.java:93` | `""` | `config.yml:143` `""` | 非空なら Gateway の packs 配下へミラー（`mirrorToGateway` `:422-439`）。Cloudflare 経由で実際にバイトを返すのは Gateway 側ファイル |
| `unified-resource-pack.enabled` / `.file` / `.http-port` | `:79` / `:87` / `:88` | `true` / `resourcepacks/FuguUnifiedPack.zip` / `0` | `config.yml:138-140` | 配信の有効化・元ファイル・内蔵 HTTP ポート |

URL の組み立ては `joinUrl(base, httpPath)`（`UnifiedResourcePackHost.java:410-420`）:
末尾 `/` を落とし、`base` が `/packs` 終端で `httpPath` も `/packs/…` なら二重を解消する。

**切替時の推奨値:**

```yaml
unified-resource-pack:
  public-base-url: "https://media.knt5.com/packs"   # ← /packs まで含める
  gateway-pack-path: "media-gateway/packs/FuguUnifiedPack.zip"  # ミラー実体があること (既存配備の値を確認)
```

→ 公開 URL は `https://media.knt5.com/packs/FuguUnifiedPack.zip`。

注意: `https://media.knt5.com`（`/packs` なし）を入れると
`https://media.knt5.com/FuguUnifiedPack.zip` となり、Gateway の packs context
（`MediaGatewayMain.java:1194-1195` の `/packs/`）にも ingress allowlist にも合わない。

### 2-3. FuguRpg Hunt モデルパック（`fugu-rpg`）

| キー | 読取箇所 | コード既定 | jar 内リソース既定 | 意味 |
|---|---|---|---|---|
| `hunt.model-pack-public-base-url` | `HuntModelPack.java:101` | `""` | `config.yml:53-54` `""` | ミラーモード専用の公開 base。末尾 `/` は除去され、basename を連結（`mirrorUrl` `:372-375`） |
| `hunt.model-pack-gateway-path` | `HuntModelPack.java:99` | `""` | `config.yml:52` `""` | 非空でミラーモード確定（`decidePackMode` `:381-393`）。空なら従来モード |
| `hunt.model-pack-enabled` | `HuntModelPack.java:86` | `true` | `config.yml:44` `true` | `false` ではミラーも内蔵 HTTP も起動せず URL は空（`:86-91`） |
| `hunt.model-pack-port` / `hunt.model-pack-url` | `:100` / `:142` | `8166` / `""` | `config.yml:45` / `:47` | 従来モード（内蔵 HTTP）専用。ミラーモード時は無関係 |

失敗時の扱い: ミラーモードで公開 base が空、または gateway-path の解決に失敗すると
`FAIL_CLOSED` となり、陳腐なミラーは削除して 404 化する（`:388-393`、`:279-282`）。
内蔵 HTTP へのフォールバックはしない。

**切替時の推奨値（ミラーモード前提）:**

```yaml
hunt:
  model-pack-gateway-path: "media-gateway/packs/FuguHuntBossPack.zip"  # ← ミラーモード有効化 (実パスは配備側で確認)
  model-pack-public-base-url: "https://media.knt5.com/packs"           # ← 切替先
```

→ 公開 URL は `https://media.knt5.com/packs/<gateway-path の basename>`。

注意: **`model-pack-public-base-url` だけを変えても従来モードでは何も変わらない。**
`model-pack-gateway-path` が空の間は `model-pack-url`（または LAN:8166/`nikillum.zip`）が使われる
（`HuntModelPack.java:142-149`）。Cloudflare へ逃がすにはミラーモードへの切替がセットで必要で、
その可否は BetterModel の `build.zip` 生成を含めて配備時に確認する。

### 2-4. FuguSoundboard カスタムパック（`fugu-soundboard`）

| キー | 読取箇所 | コード既定 | jar 内リソース既定 | 意味 |
|---|---|---|---|---|
| `custom-pack.public-base-url` | `SoundboardPackSettings.java:23`（末尾 `/` を 1 つ除去 `:28-30`） | `""` | `config.yml:48` `""` | 空なら LAN IP＋`custom-pack.http-port`（既定 8167）。非空なら公開 URL として使う |
| `custom-pack.gateway-pack-path` | `SoundboardPackSettings.java:37` | `""` | `config.yml:50` `""` | 非空なら Gateway packs へミラー（`ResourcePackHost.java:152-188` の `mirror`。起動時 `:55` にも呼ばれる） |
| `custom-pack.enabled` / `.http-port` | `SoundboardPackSettings.java:17-18` | `true` / `8167` | `config.yml:45-46` | 内蔵 HTTP の有効化と待受ポート |

公開 URL は `base + HTTP_PATH`（`ResourcePackHost.java:56-60`、`HTTP_PATH = "/FuguSoundboardPack.zip"` `:31`）。

**切替時の推奨値:**

```yaml
custom-pack:
  public-base-url: "https://media.knt5.com/packs"                  # ← 切替先 (末尾スラッシュなし推奨)
  gateway-pack-path: "media-gateway/packs/FuguSoundboardPack.zip"  # ミラー実体があること
```

→ 公開 URL は `https://media.knt5.com/packs/FuguSoundboardPack.zip`。

### 2-5. FuguJukebox（`fugu-jukebox`）— B-221 W2 分離の注意

| キー | 読取箇所 | コード既定 | jar 内リソース既定 | 意味 |
|---|---|---|---|---|
| `media.gateway-base-url` | `JukeboxConfig.java:278` | `""` | `config.yml:43` `""` | **外部（非 loopback）クライアントへ渡すオリジン**。`resolveMediaBaseUrlForClient` の非 loopback 経路（`:407-410`）と `filterRemoteOrigin`（`:413-424`）で、production かつ `allow-insecure-remote-http=false` のとき HTTPS でなければ空（fail-closed） |
| `media.gateway-local-url` | `JukeboxConfig.java:279` | `http://127.0.0.1:8787` | `config.yml:45` 同値 | loopback クライアント専用（`:407-408`）。専用リスナー有効時は `http://127.0.0.1:<jukeboxPort>`（テンプレート 8786）に合わせる |
| `media.mode` | `JukeboxConfig.java:271` | `gateway` | `config.yml:41` `gateway` | `standalone` は別経路（内蔵 HTTP 公開設定 `standalone-public-url` `:328`）。本監査の切替対象外 |
| `media.production` / `media.allow-insecure-remote-http` | `JukeboxConfig.java:273` / `:275` | `false` / `false` | `config.yml:50` / `:53` | HTTPS 必須のゲート。`allow-insecure-remote-http` はレガシー移行用フラグで production では `false` 維持 |

自動継承の罠: `media.gateway-base-url` が空だと、隣の `FuguMediaBridge` の
`public-gateway-url` → `gateway-base-url` を継承する（`JukeboxConfig.java:283-293`）。
Bridge を `https://media.knt5.com` へ切り替えた状態で Jukebox 側を空にすると、
音声 URL のオリジンまで `media.knt5.com`（メイン `:8787`）になり、B-221 分離と衝突する
（配信前検証も「解決後 gateway-base-url は Bridge と host:port 不一致」を要求する想定）。

**推奨値:**

```yaml
media:
  mode: "gateway"
  # 外部音声を有効化する場合のみ、専用オリジンを明示する (本バッチでは有効化しない):
  gateway-base-url: "https://jukebox.knt5.com"        # ← media.knt5.com ではない (別承認まで OFF のまま)
  gateway-local-url: "http://127.0.0.1:8786"          # ← 専用リスナー有効時。無効時は既定 8787 のまま実害なし
  allow-insecure-remote-http: false                   # 変更しない
```

- `media.knt5.com` の ingress には jukebox パス項目を置かないため、`/v1/jukebox/*` は
  エッジで常時 404 になる（現行 Gateway の `JUKEBOX_PATH_ISOLATED` 404 にも、旧 jar の
  未認証 401 にも依存しない。§1 の指揮官実測参照）。Jukebox 外部音声は
  専用リスナー起動＋`jukebox.knt5.com` 側 ingress＋DNS を別承認で揃えたときだけ有効になる。
- 既定閉鎖（専用リスナー無し）の間は `gateway-base-url` の値は音声配信に効かないが、
  空にすると Bridge からの継承で意図せずメインオリジンが選ばれるため、明示値で固定するのが安全。

## 3. 切替値のまとめ（本番適用時のチェックリスト材料・本バッチでは未適用）

| コンポーネント | キー | 推奨値 | セットで要る前提 |
|---|---|---|---|
| FuguMediaBridge | `public-gateway-url` | `https://media.knt5.com` | `control-base-url` は loopback 維持、`allow-remote-control: false` |
| FuguMediaBridge | `gateway-base-url` | `https://media.knt5.com` | フォールバック・検証ツール向けに同値 |
| FuguCore | `unified-resource-pack.public-base-url` | `https://media.knt5.com/packs` | `unified-resource-pack.gateway-pack-path` のミラー実体 |
| FuguRpg | `hunt.model-pack-public-base-url` | `https://media.knt5.com/packs` | `hunt.model-pack-gateway-path`（ミラーモード）必須、単独変更は無効 |
| FuguSoundboard | `custom-pack.public-base-url` | `https://media.knt5.com/packs` | `custom-pack.gateway-pack-path` のミラー実体 |
| FuguJukebox | `media.gateway-base-url` | （`media.knt5.com` へは切替えない）専用有効化時は `https://jukebox.knt5.com` | 専用リスナー・別 ingress・別承認。`gateway-local-url` は専用ポートへ |

## 4. slot-1 の現状（キー確認のみ・2026-12-18）

`C:\Users\12100f\Desktop\26.2\plugins\*\config.yml` の URL 系キーのみを確認した。

| ファイル | 更新日時 | 確認した値 |
|---|---|---|
| `FuguMediaBridge\config.yml` | 2026-12-03 18:27:17 | `control-base-url: http://127.0.0.1:8787`（1行目）、`public-gateway-url: https://media.knt5.com`（2行目）、`gateway-base-url: https://media.knt5.com`（3行目）、`production: true`（6行目）。`allow-remote-control` はファイル内にキーなし＝コード既定 `false` |
| `FuguJukebox\config.yml` | 2026-12-03 18:27:17 | `media.mode: gateway`（34行目）、`media.gateway-base-url: https://media.knt5.com`（35行目）、`media.gateway-local-url: http://127.0.0.1:8787`（36行目）、`media.allow-insecure-remote-http: false`（41行目）、`media.production: true` |
| `FuguSoundboard\config.yml` | 2026-10-24 20:06:35 | `custom-pack.public-base-url: http://practically-terrier.tun.ply.gg:58136/packs`（44行目、playit のまま）、`custom-pack.gateway-pack-path: media-gateway/packs/FuguSoundboardPack.zip`（45行目） |
| `FuguCore\config.yml` | 2026-12-17 23:24:57 | `unified-resource-pack` 配下の `public-base-url` / `gateway-pack-path` は**ファイル内にキーなし**（キー名検索 0 件）＝コード既定 `""` が効く状態。値を入れるにはキー追加が必要 |
| `FuguRpg\config.yml` | 2026-10-18 04:43:00 | `model-pack-*` キーは**ファイル内にキーなし**（キー名検索 0 件）＝コード既定。ミラーモードにも公開 base にも未設定 |

注意（slot-1 の現状値への所見）:

- Bridge と Jukebox が既に `https://media.knt5.com` を向いているのは検証用の先行設定。
  ただし Jukebox の `media.gateway-base-url: https://media.knt5.com` ＋
  `gateway-local-url: http://127.0.0.1:8787` は B-221 分離の専用オリジン条件とは異なる
  （§2-5）。この組み合わせでは外部音声 URL がメインオリジンで組まれ、メインリスナーが
  404 ISOLATED を返すため、音声は配信されない。slot-1 で Jukebox 外部音声を試す場合は
  専用リスナー側の整備が別途必要。
- Soundboard だけ playit のまま残っているため、slot-1 のままでもパック種別ごとに経路が混在する。

## 5. 本番の現状（キー確認のみ・2026-12-18）

`C:\Users\12100f\Desktop\26.2 - コピー\plugins\*\config.yml` の URL 系キーと更新日時だけを確認した
（ファイルを開いての設定変更はしていない。**本番はこの監査では一切変更していない**）。

| ファイル | 更新日時 | 確認した事実 |
|---|---|---|
| `FuguMediaBridge\config.yml` | 2026-08-09 04:35:32 | `gateway-base-url: http://127.0.0.1:8787`（1行目）のみ URL 系として検出。`public-gateway-url` / `control-base-url` はファイル内に確認できず、公開オリジンは loopback フォールバック扱い。`media.knt5.com` 未使用 |
| `FuguJukebox\config.yml` | — | **ファイルが存在しない**（Test-Path false） |
| `FuguSoundboard\config.yml` | — | **ファイルが存在しない**（Test-Path false） |
| `FuguCore\config.yml` | 2026-10-24 18:21:58 | `unified-resource-pack` の `public-base-url` / `gateway-pack-path` はファイル内にキーなし |
| `FuguRpg\config.yml` | 2026-08-21 23:09:22 | `model-pack-*` キーはファイル内にキーなし |

結論: 本番は旧配備状態のままで、`https://media.knt5.com` は未使用。
本バッチでは本番設定を変更しておらず、切替は将来の本番配備（B-092 手順・その会話での明示 OK）で行う。

## 6. 既存 `cloudflared-media.yml`（slot 側）との差異メモ

- 2026-12-18 に実ファイル（`C:\Users\12100f\Desktop\26.2\media-gateway\cloudflared-media.yml`）を
  読んだ範囲では、**既に最小 allowlist 形式**だった（health / packs / token / upload /
  assets bytes / jukebox の各項目＋hostname 404＋catch-all 404）。path なしで全パスを
  `:8787` へ流すエントリは実ファイルには無かった。したがって設定例は「全通しの是正」ではなく、
  リポジトリ側の正本化と、実コード根拠に基づく項目の見直しとして作成した。
- 設定例との主な差分:
  - 資格情報ファイルのパスを実ユーザー名から `<USER>` プレースホルダへ置換（秘密・個人情報の非混入）。
  - `/v1/emoji/{17-20桁}` と `/v1/view/{id}` を、§1 のコード根拠に基づき最小正規表現で追加
    （既存 slot ファイルには無く、公開 URL 経由の絵文字取得・ブラウザ表示は edge 404 になる）。
  - jukebox 項目は既存 slot ファイルにはあったが、2026-12-18 の指揮官実測で slot-1 の旧 jar が
    未認証 401 を返し得ることが判明したため、設定例からは削除し、エッジで常時 404 に固定した（§1・§2-5）。
- 本監査では本番 DNS・トンネルルート・playit 設定には触れていない
  （実トンネルの起動・停止・接続確認の実測は指揮官の検証ステップで実施）。

## 7. 未解決点・次ステップへの申し送り

1. **emoji / view の追加は設定例が先行**。slot 側既存ファイルには無いため、実機検証（レーン C）で
   `https://media.knt5.com/v1/emoji/<id>` と `/v1/view/<id>` の応答を実測し、allowlist への収録可否を確定する。
2. **FuguRpg Hunt はミラーモード切替が前提**。`model-pack-public-base-url` の値変更だけでは
   Cloudflare 経由にならない（§2-3）。BetterModel `build.zip` の生成可能性と gateway-path の実パスを配備時に確認。
3. **FuguCore / FuguRpg の slot・本番 config に該当キー自体が無い**。切替時は「値の変更」ではなく
   「キー追加＋ミラー実体の用意」になる。jar リソース既定への依存を前提にしないこと。
4. **Jukebox 外部音声は別承認**。`jukebox.knt5.com` → `:8786` の専用経路（コメントテンプレート段階）を
   有効化する判断は B-221 の別受入（G2C/G4）に残る。本バッチの media トンネルでは有効化されない。
5. **`/packs/` の Range**。Origin は全量 GET のため 206 は期待できない（§1 補足）。
   Cloudflare 側の応答（`cf-cache-status` 等）と合わせて実測で確定する。
6. **blocks textures は公開しない方針**。将来 Companion から直接取得する設計に変わる場合は、
   loopback ゲート（`BlockTextureHandler.java:109-116`）との整合を含め別設計にする。

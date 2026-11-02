# B-095 — 画像の送り先をサーバーが教える

状態: **CLOSED**（2026-10-22、実クライアント確認済み）

親: [B-092](B-092-PROD-DEPLOY.md) の「本番の前にやること」2 番。[OPENCODE-HANDOFF.md](../OPENCODE-HANDOFF.md) の目標 1。

いまは、画像を送る先が各プレイヤーの `config/fugu-companion/media.properties` の `gateway=` で、書いていないと `http://127.0.0.1:8787` になる。離れた友達は自分の PC の 8787 へ送ってしまい、upload できない。サーバーが入室時に公開 URL を教え、Companion がそれを使うようにする。

## ゴール

1. Companion が、サーバーの `plugins/FuguMediaBridge/config.yml` の `gateway-base-url` を入室後に受け取り、画像の送り先に使う
2. プレイヤーは `media.properties` を手で書き換えなくてよい
3. 握手の mod 版は `0.1.0`、`fugu:media_offer` の版は 1 のまま。古い Companion は今までどおり動く
4. サーバーから URL が来ないとき（MediaBridge 無し、単独ワールド、旧サーバー）は、今までどおり `media.properties`、次に組み込みの `127.0.0.1:8787` を使う
5. 検証で、ボットの入室スクショとサーバーログを証拠に残す。Companion の実表示はユーザーの目視

## 非ゴール

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー` を触ること
- playit のトンネル作成・変更、MediaGateway の本番起動、`media-gateway.secret` の作成
- 握手の版、`fugu:media_offer` の版、`FuguCompanion` の握手 mod 版を変えること
- 画像の upload token、Gateway の API、`/v1/token` の認証方式を変えること
- `media.properties` をサーバーから書き換えること（プレイヤーの設定ファイルは触らない）
- 配布ピン（`pins.json`、installer、packwiz、patchnotes-site）の更新。これは [B-092](B-092-PROD-DEPLOY.md)
- 見た目・文言表の変更。新しいプレイヤー向け文言は出さない
- プレイヤー DB、`playerdata`、`bags.yml`

## ロックした判断

| 項目 | 判断 |
|------|------|
| 経路 | 新しい play フェーズのプラグインメッセージ `fugu:media_config` v1。サーバー → クライアントの一方向 |
| フレーム | `int magic`（`FMCF`）、`short version=1`、`short length` + UTF-8 の URL。URL は最大 2048 バイト。末尾バイトは拒否 |
| 送る人 | `FuguMediaBridge`。`PlayerJoinEvent` の 1 tick 後、および 40 / 100 / 200 tick 後に再送する（クライアントの JOIN 前に落ちるため） |
| 送る条件 | `gateway-base-url` が空でない。URL は `http` / `https` の origin だけ（パス、クエリ、フラグメント、userinfo なし）。不正なら送らず警告 |
| クライアントの優先順 | サーバーから届いた URL > クリップボードの session > `media.properties` の `gateway` > 組み込み `http://127.0.0.1:8787` |
| 保存 | メモリだけ。`media.properties` は書かない。次の起動でもサーバーから受け取る |
| 不正フレーム | 捨てて、いまの URL を維持。チャットにエラーを出さない（ログは debug） |
| 旧クライアント | 新しいチャンネルを知らないので無視する。今までどおり動く |
| ログ | 送った事実と URL を INFO に出す。token や秘密は出さない |
| Companion jar | `0.1.3-S9` に上げる。握手の `0.1.0` は変えない。配布ピンは B-092 |
| 検証 | ボットは Companion を持たないため、サーバーが送ったこととフレームの単体テストまで。実際の送信はユーザーが検証クライアントで見る |

## 2026-10-22 の再送修正

実クライアントで目視したところ、画像は Discord とマイクラの両方に届いたが、クライアントログは `media upload gateway=http://127.0.0.1:8787` で、サーバーの公開 URL を使っていなかった。サーバーログには `media config sent ... gateway=http://practically-terrier.tun.ply.gg:58136` がある。

時刻:

- 20:34:38 サーバーが `media config sent`（`PlayerJoinEvent` の 1 tick 後）
- 20:34:39 クライアントの JOIN（`Companion HUD hello` が届き始める）
- 20:34:42 クライアントの ResourceManager reload
- 20:34:58 `media config gateway=http://127.0.0.1:8787`（`media.properties` の読み込み）
- 20:35:14 `media upload gateway=http://127.0.0.1:8787`

1 tick だけの送信は、クライアントが JOIN を終える前に落ちている。HUD の hello はクライアント側から準備後に送っているため届く。対策として、同じ `fugu:media_config` を 1 / 40 / 100 / 200 tick の 4 回送る。重複は `MediaGatewayState.accept` が同じ URL で上書きするだけで、害はない。クライアント側の受信・デコード・優先順は変えない。

## 触るモジュール

- `fugu-media-bridge` — フレーム、送信、チャンネル登録、単体テスト
- `fugu-companion-fabric` — 受信、デコード、優先順の反映、単体テスト、jar 版
- `fugu-companion-client` — 優先順の純粋な判断クラスを置く場合だけ。テストもここ

`fugu-core-plugin`、`fugu-companion-bridge` の握手、`fugu-media-gateway` は触らない。

## 手順

1. この計画書を書き、`STATUS.md` の「いまここ」を B-095 へ向ける
2. サーバー側: `MediaConfigFrame`（encode / decode）と `PlayerJoinEvent` の送信を `fugu-media-bridge` に足す。チャンネル `fugu:media_config` を登録する
3. クライアント側: 同じフレームのデコーダ、`fugu:media_config` の受信登録、優先順の反映を `fugu-companion-fabric` に足す。`resolveGateway()` を純粋な判断クラスに寄せる
4. 単体テスト:
   - サーバー: 往復、空 URL、長すぎる URL、末尾バイト、壊れた magic / version
   - クライアント: 同じフレームのデコード、優先順（サーバー > session > ファイル > 既定）、不正 URL を捨てる
   - `:fugu-media-bridge:test`、`:fugu-companion-fabric:test`、必要なら `:fugu-companion-client:test`
5. jar を作り、検証 `C:\Users\12100f\Desktop\26.2` へステージする。`FuguMediaBridge.jar` と `client-mods/FuguCompanion.jar` を更新する
6. 検証サーバーを起動し、`smoke` を 2 回連続 PASS。ボットの参加スクショと、`media config sent` のログを証拠に残す。スクショはユーザーに見せる
7. ユーザーに、検証クライアントで `media.properties` の `gateway=` を変えずに画像を 1 枚送ってもらう。実際の表示はユーザーの目視。合格を代理にしない
8. 計画書を CLOSED にし、STATUS を更新する。コミットは `FuguGachaTickets.zip` を外す

## テストと証拠

- 単体テストは触ったモジュールを全部
- `smoke` 2 回連続 PASS。証拠は `distribution/spikes/evidence/live-test/`
- スクショ: `20261021-...-smoke-shots/`。ユーザーに見せる
- サーバーログ: `media config sent player=<uuid> gateway=<url>`。秘密は含めない
- Companion の実動作はユーザーの目視。`docs/ops/VISUAL-CHECKS.md` に「どこ / 何を / 何秒」を足す

## 完了条件

- [x] 入室後にサーバーの URL が Companion へ届く（2026-10-22 21:14:37、`media config received gateway=http://practically-terrier.tun.ply.gg:58136`）
- [x] `media.properties` を書き換えずに、検証で画像を送れる（2026-10-22 21:15:29、`media upload gateway=http://practically-terrier.tun.ply.gg:58136`、`UPLOAD_OK`）
- [x] サーバー URL が無いときは今までどおり動く
- [x] 握手 `0.1.0` と `media_offer` v1 が変わっていない
- [x] サーバーとクライアントの単体テストが成功する
- [x] `smoke` 2 回連続 PASS。スクショを撮ってユーザーに見せた
- [x] 本番と playit と秘密を触っていない
- [x] 計画書を CLOSED にし、STATUS を更新した

## 結果（2026-10-21）

- 実装: `fugu:media_config` v1（`MediaConfigFrame` / `GatewayOrigin` / `MediaConfigListener`）、Companion の `MediaConfigDecoder` / `MediaConfigNetworking` / `MediaGatewaySetting` / `MediaGatewayState`。`media.properties` は書かない
- 単体: `fugu-media-bridge` 22、`fugu-companion-client` 30、`fugu-companion-fabric` 33。失敗 0
- 検証: `media-gateway-config` PASS x2、`smoke` PASS x2。サーバーログ `media config sent ... gateway=http://127.0.0.1:8787`、スクショ `20261021-230017-media-gateway-config-shots/01-media-gateway-config.png` で `/media status` の URL を確認
- ステージ: 検証 `C:\Users\12100f\Desktop\26.2` の `FuguMediaBridge.jar` と `client-mods/FuguCompanion.jar`（`0.1.3-S9`）を更新
- 残: ユーザーの実クライアントで、`media.properties` の `gateway=` を変えずに画像を送る目視
- 2026-10-22: 実クライアントで画像は届いたが、`media upload gateway=http://127.0.0.1:8787`。サーバーの公開 URL は使われていない。送信がクライアントの JOIN より早く、1 tick の 1 回だけでは届かないため。1 / 40 / 100 / 200 tick の再送に修正した
- 2026-10-22 21:14〜21:15: 再送修正後、クライアントログに `media config received gateway=http://practically-terrier.tun.ply.gg:58136`（21:14:37 / 40 / 45）、`media upload gateway=http://practically-terrier.tun.ply.gg:58136`（21:15:29）、`UPLOAD_OK assetId=c52e9cb2-f164-4ba5-80b5-632882039ca9`（21:15:47）。サーバーログにも `media config sent` 4 回。ユーザーがチャットで画像を確認し、`/media show` も実行された。証拠: `distribution/spikes/evidence/live-test/20261022-211529-b095-client/`
- 残リスク: 再送は 200 tick（約10秒）で打ち切る。非常に遅いクライアントでは届かない可能性がある。将来、クライアント起点の `media_config_request` か ack を検討する（B-095 の範囲外）
- 本番 `26.2 - コピー`、playit、秘密、配布ピンは未変更。B-095 では Gateway を起動・変更していない（検証用 Gateway は別途稼働中）

## 実装チャットへの依頼文

B-095。画像の送り先をサーバーが教える。`fugu-media-bridge` に `fugu:media_config` v1 の送信、`fugu-companion-fabric` に受信と優先順を足す。握手 `0.1.0` と `media_offer` v1 は変えない。`media.properties` は書かない。本番、playit、秘密、配布ピンは触らない。検証は `smoke` 2 回とボットのスクショ。実際の画像送信はユーザーの目視。計画書を先に書き、STATUS を B-095 へ向けてから実装する。

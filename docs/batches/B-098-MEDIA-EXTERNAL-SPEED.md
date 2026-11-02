# B-098 — 外部プレイヤーの画像送信・表示を速くする

状態: **CLOSED（主要目的。0.1.5-S9 実クライアント確認済み。1.5MBの厳密計測と東京HTTPSは任意）**（2026-10-23）  
親: B-095 / B-097 の続き。ローカル短絡で速くなったのは loopback 接続だけで、外部プレイヤーは公開 playit URL 経由のまま遅い。

## 症状

- 外部プレイヤーの画像 upload が遅い。1.5MB で約17〜18秒（2026-10-22 の実測、約88 KB/s）。
- その間にチャットが消え、サムネイルが見えない。
- プレビューの全体表示は直ったが、外部では取得に時間がかかる。

## 2026-10-22 の実測（このPCは有線1Gbps、サーバーも同じPC）

| 項目 | 結果 |
|------|------|
| 直接の download（Cloudflare 5MB） | 0.44秒、約11.3 MB/s（約90Mbps） |
| 直接の upload（Cloudflare 2MB） | 0.42秒、約5.0 MB/s（約40Mbps） |
| ゲーム用トンネル `atoms-buy.tun.ply.gg` | `69.9.190.16`（Tokyo1、`data_center_id 16`）、ping 11〜18ms |
| 媒体用トンネル `practically-terrier.tun.ply.gg` | `209.25.143.16`（Mumbai2、`data_center_id 28`）、ping 140ms |
| 媒体用の TCP connect | 141〜156ms |
| 媒体用 `/health`（6回） | connect 146〜279ms、TTFB 0.71〜0.96秒 |
| Playit Asia の ping | `209.25.142.1`（Singapore1、`data_center_id 18`）、90ms |
| Tokyo1 の ping（ゲーム用トンネル） | `69.9.190.16`、11〜18ms |
| Playit India の ping | `209.25.143.1`（Mumbai2）、138ms |
| Playit Global の ping | `147.185.221.1`、10ms |

### いま分かっていること

- **回線・Wi-Fi・サーバーの upload 容量が原因ではない。** 有線1Gbps、直接 upload は約40Mbps出ている。媒体トンネルだけが約0.7Mbps相当まで落ちている。
- **媒体トンネルだけ Mumbai に落ちている。** ゲーム用は Tokyo で 11〜18ms。媒体用は `data_center_id 28`（Mumbai）で、TCP connect も140ms台。
- `/health` の TTFB が0.7〜0.96秒なのは、Japan → Mumbai → Japan の複数往復と整合する。
- ただし、140ms の RTT だけで 88 KB/s まで落ちるかは断定できない。無料トンネルの帯域・輻輳・TCP window も疑う。**東京に変えて実測するまで、改善幅は確定しない。**

## ゴール

1. 外部プレイヤーの 391KB 画像で、送信からサムネイル表示まで **2秒以内**（目標）
2. 1.5MB 画像でも **5秒以内**（目標）。少なくともチャットが消える前に `[画像]` 行を出す
3. プレビューは元画像全体のまま。画質を落とすのはサムネイルと、2MB超の自動圧縮だけ
4. 2MB超の PNG / JPEG は自動圧縮して送れる。GIF / WebP はアニメ・透過を壊さない範囲で扱う
5. ローカル短絡（B-097）と公開 URL 経路の両方を壊さない
6. 変更は検証環境で先に測り、本番は B-092 の明示 OK まで触らない

## 非ゴール

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、本番 playit、秘密、プレイヤー DB、`playerdata`、`bags.yml`
- 握手 `0.1.0`、`fugu:media_offer` v1、`fugu:media_config` v1 の変更
- デザイン、ゲーム内設定画面
- 画像の自動表示（クリックで見る原則は維持）
- 2MB以下を毎回再圧縮すること（2MB超の PNG / JPEG に限定する。GIF / WebP は別判断）

## 仮説

| # | 仮説 | 期待 | 確認方法 |
|---|------|------|----------|
| H1 | 媒体トンネルが Mumbai なのが主因 | 東京にすると RTT 140→10ms、TTFB 0.7→0.1秒台、throughput も数倍 | 新トンネルで ping / `/health` / upload を比較 |
| H2 | 無料トンネルの帯域・輻輳も効いている | 東京でも 88KB/s から大きく改善しない可能性 | 東京トンネルで 391KB / 1.5MB を実測 |
| H3 | 画像バイト数が多すぎる | サムネを小さくすると経路に関係なく速い | `maxEdge=320` のサムネ endpoint を実装して比較 |
| H4 | `[画像]` 行が webhook 待ち | 送信直後に出せば体感が大きく改善 | webhook 完了から切り離して比較 |

## 実験順

### E1. 新しい無料トンネルを1本だけ試す（課金なし）

1. playit ダッシュボードで **TCP** トンネルを追加する。ローカル先は `127.0.0.1:8787`。
2. 既存の媒体トンネルと `atoms-buy` は**消さない**。Gateway も再起動しない。
3. 新ホストの A レコード、ping、TCP connect、`/health` を測る。
4. 東京（10〜30ms）を引けたら、検証サーバーだけで URL を差し替えて実測する。
5. Mumbai や Singapore のままなら、E2 に進む。

注意: 無料枠の残りを確認する。新トンネルは同じ `127.0.0.1:8787` を指せる（Gateway は1プロセスのまま）。無料トンネルは Global Anycast なので、東京を引く保証はない。2026-10-22 時点の playit の画面では generic TCP が Premium 扱いの可能性がある。無料で TCP を追加できない場合は E2 に進む。

#### 2026-10-22 E1 途中結果（`signaling-alley`）

- 新トンネル `signaling-alley.tun.ply.gg` は **Tokyo1 `69.9.190.16`** を引いた（ping 11ms）。SRV `_minecraft._tcp` の公開ポートは **19706**。
- `signaling-alley.tun.ply.gg:19706` への TCP connect は **12ms** で成功。
- しかし `http://signaling-alley.tun.ply.gg:19706/health` は **Connection was reset**。playit ログに新しい `tunnel_id` が出ておらず、既存の3トンネル（Tokyo1 / Singapore1 / Mumbai2）しか見えていない。
- 推定: 新トンネルがこのPCの playit エージェントに登録されていない、または Active になっていない。ローカル先が 8787 になっているか、Agent が同じかをダッシュボードで確認する。
- 必要なら playit エージェントを再起動する（ゲーム用・媒体用トンネルも一時切断されるので、ユーザーの OK を取ってから）。
- 2026-10-22 追記: 旧 Mumbai トンネルを起動したまま新トンネルを作っても、同じ `127.0.0.1:8787` を指す限り競合しない。新トンネルが HTTP reset になった原因は、旧トンネルの併設ではない。旧 Mumbai トンネルは、新トンネルの検証が終わるまで**止めない**（現在の公開 URL が死ぬため）。
- 2026-10-22 再確認: Playit のエージェント画面では `69.9.190.16:19706 => 127.0.0.1:8787` が Active。TCP connect は12ms。それでも `http://signaling-alley...:19706/health` は reset。
- 次の疑い: **Proxy Protocol**。Minecraft Java タイプで Proxy Protocol が有効だと、Gateway の手前に PROXY ヘッダが付き、HTTP として解釈できず reset する可能性がある。ダッシュボードのトンネル設定で **Proxy Protocol を Off / None** にして再テストする。
- 2026-10-23 追記: ダッシュボードで `Proxy Protocol = None`、`Local IP = 127.0.0.1`、`Local Port = 8787`、Agent は v1.0.10 で Active を確認。それでも HTTP は reset。
- 公開 URL を叩いている間、ローカル `127.0.0.1:8787` に **ESTABLISHED / TIME_WAIT の接続が1本も出ない**。HTTP は Gateway に届いていない。Gateway の不具合ではなく、Minecraft Java トンネルが HTTP を通していないと判断する。
- したがって、Minecraft Java の東京1は HTTP 用には使えない。次は **TCP Asia（Singapore）** を試す。東京にこだわるなら HTTPS + Caddy。

### E2. Playit Premium の地域トンネル（東京 / アジア）

- **ユーザーはすでに Premium 契約済み（2026-10-22 確認）。追加課金なしで地域トンネルを作れる。**
- 既存トンネルの地域は変更できない。**新規トンネルを作る**必要がある（公式ドキュメント）。
- 作成画面で **Japan** が選べるなら Tokyo を選ぶ。選べず **Asia** だけなら Singapore（90ms）になる可能性がある。
- 料金は2026-10-22時点で約3 USD/月（€3 表記）。
- 旧トンネルを残したまま新トンネルを併設し、同じ Gateway に向ける。旧トンネルは最後まで残す。
- 変更するのは検証の `26.2/plugins/FuguMediaBridge/config.yml` の `gateway-base-url` 1行。**Paper の再起動が必要**。Gateway の再起動は不要。Companion の再インストールも不要（入室時に新 URL を受け取る）。

#### 2026-10-23 実測: TCP Asia は動く。ただし改善は約1.4倍

- 新トンネル `signaling-exporters.tun.ply.gg:19791`（TCP Asia、Singapore1）は **HTTP 200**。
- ping 78ms、TCP connect 79〜100ms、`/health` TTFB 0.49〜0.55秒。
- 同じ 561,976 bytes の PNG を `/v1/upload` で送った結果:
  - **Asia: 3.22秒、約175 KB/s**
  - **Mumbai: 4.37秒、約129 KB/s**
- Asia は Mumbai より約1.36倍速い。ただし 1.5MB なら約8.6秒で、まだ十分ではない。**地域だけでなく、Playit の帯域/TCP window も効いている**と見る。
- 次の一手: 検証を Asia に切り替えて実クライアントで確認しつつ、**サムネ endpoint + `[画像]` 行の分離**を実装する。東京にこだわるなら HTTPS + Caddy を別途試す。
- 2026-10-23 追記: 既存の `practically-terrier.tun.ply.gg` 自体を Asia に変更できた。**ホスト名とポート `58136` は変わらず、A レコードだけ `209.25.143.16` → `209.25.142.16`（Singapore）に変わった。** 1.1.1.1 / 8.8.8.8 でも同じ。ping 78ms、`/health` 200、同じ562KB PNGの upload は **2.73秒（約206KB/s）**。Mumbai 時代の 4.37秒より約1.6倍速い。サーバー設定 `gateway-base-url` は旧URLのままでよいので、Paper 再起動は不要。`signaling-exporters` は比較用の重複トンネル。
- 2026-10-23 00:30 実クライアント（`192.168.11.12:1123` で入室、`localServer=false`）: 468,605 bytes の画像が Asia 経由で成功。`UPLOAD_OK` は開始から約3秒、Discord OK はさらに約2秒後、サムネ取得は 00:30:23。ユーザー目視でもサムネイルとプレビューが表示され、「結構早くなったかも」と確認。外部相当の経路で動作確認できた。
- 同日、6,029,677 bytes の画像は **2MB上限超過**で `SocketException`。Asia の失敗ではなく、サイズ超過。クライアントが事前に「2MBを超えています」と出さず、ローカルGatewayへ無駄なフォールバックをするのが問題。**preflight サイズ検査と 413 の明確な表示**を E3 に追加する。

#### 2026-10-22 追記: TCP では Japan を選べない

- Playit の **TCP** トンネル作成画面では Japan が選べず、Asia（Singapore1、90ms）だけが選べる。
- 一方、**Minecraft Java** タイプでは Japan（Tokyo1）を選べる。`signaling-alley` はこれで Tokyo1 を引いている。
- Minecraft Java は TCP + SRV のトンネルなので、Active になれば HTTP も通る可能性が高い。まず `signaling-alley` を Active にして `http://signaling-alley.tun.ply.gg:19706/health` を試す。
- **HTTPS** タイプは Premium の `.playit.plus` ドメイン（3個まで）を使えるが、Playit は TLS を終端しない。ローカルに Caddy などを置き、TLS 終端 → `127.0.0.1:8787` の構成が必要。ドメイン購入は必須ではないが、設定が増える。
- したがって優先順は、**TCP Asia（Singapore）を暫定採用 → 軽量化（サムネ/圧縮/`[画像]`行）→ 東京必須なら HTTPS + Caddy**。
- **UDP の Japan は使わない。** 現在の MediaGateway は HTTP/1.1（TCP）で、UDP トンネルでは HTTP を運べない。QUIC/HTTP3 に変えるなら Gateway・Companion・プロトコルの大改修になる。UDP は Minecraft Bedrock やボイスチャット用の別トンネルとして温存する。

### E3. 軽量化（サムネ・`[画像]`行・事前検査）

- Gateway に `?maxEdge=320` 程度のサムネ用 endpoint を足す。プレビューはフルサイズのまま。
- サムネ取得のバイト数を 391KB → 数十KB に減らす。
- チャットの `[画像]` 行を Discord webhook 完了から切り離し、送信直後に出す。
- **2MB 超えを送信前にクライアントで拒否**し、「画像が大きすぎます（上限 2MB）」と出す。HTTP 413 は再試行しない。
- これは playit の地域に関係なく効く。E1/E2 と並行して計画してよい。

### E4. 2MB超の自動圧縮

- **2MB以下は無加工で送る。** 画質・アニメ・透過・メタデータを壊さない。
- 2MB超の **PNG / JPEG** はクライアントの worker で自動圧縮する。
  - 透過なし: 長辺 1920 → 1600 → 1280、JPEG 品質 85 → 82 → 80。目標は 1MB 未満、ハード 2MB 未満。
  - 透過あり: PNG のまま縮小。それでも 2MB 超なら白背景 JPEG にし、「透過は失われます」と表示する。
  - GIF: 2MB 超は**アニメを壊さないため今回は拒否**（「GIFは2MBまで」）。先頭フレームだけの圧縮は将来の判断。
  - WebP: Companion にデコーダが無いため、2MB 超は**拒否**（「WebPは2MBまで」）。必要なら `org.glavo:webp` を Companion に追加する別判断。
- J（ファイル）は既存の `fugu-media-file` worker、U（クリップボード）は `fugu-media-oneshot` workerで圧縮する。U のクリップボード読取/PNG化が Render thread なので、圧縮だけでも worker に逃がす。
- `ImageFileCheck` の 2MB ゲートを「圧縮可能上限（例 25MB / 画素 4000万）」に分離する。`ImagePickScreen` の2MB超グレーアウトも「圧縮して送信」に変える。
- 圧縮後は **拡張子と MIME を合わせる**（`.png` を JPEG にした場合、元のファイル名のままだと `MIME_MISMATCH` になる）。`ImageCompress` の結果 `bytes / mime / note / originalBytes` を upload に渡す。
- Gateway の `PreviewPng` は 2048px の PNG が2MBを超えると 415 になるため、**辺を落として再試行するループ**を追加する。JPEG 運用の必須条件。
- 表示: 「圧縮中… 6.0MB → 0.8MB」→ 既存の「一撃 upload…」。失敗時は理由を形式名だけで出し、例外文字列は出さない。

### E5. それでも足りない場合

- プレビュー用に `maxEdge=1280` 程度の表示用画像を持つ（元画像は保存）。
- Cloudflare Tunnel など東京 edge を持つ別経路も候補。ただしドメイン・TLS・運用の設計が増える。

## 変更が必要な場所（E1/E2 で URL を変える場合）

| 場所 | 変更 | 再起動 |
|------|------|--------|
| `C:\Users\12100f\Desktop\26.2\plugins\FuguMediaBridge\config.yml` の `gateway-base-url` | 検証の新 URL | Paper 再起動 |
| `docs/NEXT-CONTEXT.md` / `STATUS.md` / `OPENCODE-HANDOFF.md` / `VISUAL-CHECKS.md` | 現状値と期待ログ | 不要 |
| `fugu-media-gateway` | 変更なし（`127.0.0.1:8787` のまま） | 不要 |
| Companion / `media.properties` のローカル `gateway=` | 変更なし（ローカル短絡用） | 不要 |

本番 `C:\Users\12100f\Desktop\26.2 - コピー` は B-092 の OK まで触らない。

## 実装（2026-10-23、0.1.5-S9 ステージ済み・未インストール）

- クライアント: `ImageCompress`（2MB以下は無加工、2MB超のPNG/JPEGは最大1920px→JPEG/透過PNG、GIF/WebPは2MBまで）と `ImageCompressTest`。
- クライアント: J/U の両方に preflight + 圧縮を追加。Jの2MB超グレーアウトを「圧縮して送信」に変更。2MB超をSocketExceptionにせず、`GIFは2MBまで` などの明確なメッセージにした。
- Gateway: `PreviewPng` を2048pxで2MBを超えたら辺を落として再試行するループに変更。`/v1/upload` はContent-Length超過を413で返す。
- Gateway: `/v1/assets/{id}/bytes?maxEdge=512` のサムネ取得を追加。`InlineThumbs` が512pxを要求する。
- Bridge: `[画像]` 行を `/media complete` 時点でブロードキャストし、Discord webhook完了を待たないようにした。
- ビルド: `FuguCompanion-0.1.5-S9.jar`（SHA256 `341677E630DF9DC70A49431BF64A6E3DFA85BB030CADC766770C1D3466D1645F`）を `.minecraft/mods` にインストール。Gatewayは新jarで再起動済み（PID 8924、開発モード、Discord有効）。Paper pluginは `FuguMediaBridge.jar` に差し替え、Paperを再起動済み（PID 24796、`FuguMediaBridge enabled gateway=http://practically-terrier.tun.ply.gg:58136`）。
- 2026-10-23 18:38 実クライアント: 3.2MB PNG → 465KB JPEG、476,755 bytes、`UPLOAD_OK` 約3秒、`[画像]`行は即時、Discord投稿も成功。ただしサムネが「画像を表示できません」になった。
- 原因: `PreviewPng.writeScaled` の縮小ループ下限が 640px で、サムネの `maxEdge=512` だと1回も縮小せず `OVERSIZED` を返していた。下限を64pxに下げ、512pxでも縮小できるよう修正。新Gateway（PID 8924）で再起動済み。
- 2026-10-23 18:50 / 18:54 再送: サムネイルとプレビューが表示され、ユーザーが「いいねできてる」と確認。3.2MB→465KB、uploadは約3秒、`[画像]`行は即時、Discordも成功。**主要目的は達成**。
- 残り（任意）: 1.5MB画像の厳密な5秒計測、東京HTTPS + Caddy、GIF/WebPの2MB超の扱い。今回の実測は465KBで約3秒なので、2秒目標は厳密には未達。
- テスト: `:fugu-companion-fabric:test`、`:fugu-media-gateway:test`、`:fugu-media-bridge:compileJava` 成功。Gatewayの全体テストで既知のflaky `TokenServiceTest.rejectsTamper` が1回だけ失敗し、単独再実行で成功。

## 計測方法

- サーバー機: `ping <host>`、`curl -w` で `/health` を10回、TCP connect を5回。
- 外部回線: スマホのテザリングなど、loopback でない端末から検証サーバーへ入る。
- 画像: 391KB と 1.5MB の同じファイルを J / U で送る。
- クライアントログ: `media routing localServer=false`、`media upload gateway=<新URL>`、`media thumb fetch gateway=<新URL>`、`UPLOAD_OK` の時刻。
- サーバーログ: `media config sent ... gateway=<新URL>`、`/media status`。
- 証拠: `distribution/spikes/evidence/live-test/<YYYYMMDD-HHMMSS>-media-tunnel/`（gitignore 対象）。結論だけ docs に残す。

**重要:** このPCから `127.0.0.1:1123` に入ると loopback 判定でローカル Gateway が優先される。新トンネルの速度判定には使えない。必ず外部回線・別端末で測る。

## 完了条件

- [ ] 外部回線で 391KB の送信からサムネ表示まで 2秒以内（目標。465KBで約3秒だったため厳密には未達。ユーザー体感は改善）
- [x] 1.5MB でも 5秒以内、または `[画像]` 行が即時に出てチャットが消えない（`[画像]`行の即時表示を確認。1.5MBの厳密計測は未実施）
- [x] プレビューは元画像全体のまま（ユーザー確認）
- [x] ローカル短絡（B-097）が壊れていない（ログで localServer=false / Asia 経路を確認）
- [x] リモートは公開 URL、loopback はローカル Gateway のまま
- [x] 本番、playit の本番設定、秘密、DB を触っていない
- [x] 検証の設定変更と Paper / Gateway 再起動の記録が残っている

## ユーザーに頼むこと

1. playit ダッシュボードで、既存を消さずに **新しい TCP トンネル**（`127.0.0.1:8787`）を1本作れるか確認する。
2. 作れたら、新ホスト名とポートを教える（公開 URL なので秘密ではない）。
3. 無料枠が足りない、または Tokyo を引けない場合は、Playit Premium の **Japan** が選べるか作成画面で確認する。
4. 外部回線で試すときは、スマホのテザリングなど loopback でない端末を使う。

## 参照

- [Playit Premium（地域トンネル）](https://playit.gg/support/playit-premium/)
- [How to lower ping on playit](https://playit.gg/support/how-to-lower-ping)
- [MEDIA-GATEWAY-PLAYIT.md](../ops/MEDIA-GATEWAY-PLAYIT.md)
- [B-097](B-097-MEDIA-PREVIEW-PERF.md)
- [NEXT-CONTEXT.md](../NEXT-CONTEXT.md)

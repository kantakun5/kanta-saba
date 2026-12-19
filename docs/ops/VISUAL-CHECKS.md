> [!NOTE]
> **最新の実機目視チェック案内（2026-12 以降）**: 戦闘 6 職・HUD 編集・PoE 級 458 ノード放射状ルーンツリー（`B-136`）・ショップ統合＆3D 商人 UI＆AI 自由交渉（`B-140〜B-145`）などの最新実機テスト項目は **[USER-REAL-CLIENT-TEST-CHECKLIST.md](USER-REAL-CLIENT-TEST-CHECKLIST.md)** を参照してください。このファイルは 2026-10 以前の保留・歴史目視項目の記録です。

# ハント目視

自動テストでは判定しない。検証 `C:\Users\12100f\Desktop\26.2` に入って見る。本番 `26.2 - コピー` は触らない。

# B-109 同期DB・表示の目視

- `/menu`: 郵便の件数が「未受取なし」または「未受取 N 件」で出る。DB 待ちでも「確認中」で開ける
- `/shop`: カテゴリを開いたとき価格が即座に出る（旧: 1件ずつ同期DB待ち）
- `/daily`: 歩く・掘る・食べるで進捗が増える。`/daily claim` の金額が config（既定 50.00 / 30.00 coin）と一致する
- `/soundboard`: 48 音が 45 + 3 の 2 ページ。矢印で行き来でき、閉じて開き直しても同じページ
- `/trade`: 税の表示が `plugins/FuguTrade/config.yml` の `tax-percent` と一致する
- `/deathkeep`: 料金の % が `plugins/FuguPlayerUx/config.yml` の `deathkeep-rate` と一致する
- `/loginreward`: 「N% アンコモン」が `plugins/FuguCore/config.yml` の `login-reward-uncommon-chance-percent` と一致する
- `/gacha odds` / 極上ハズレ: 当たり確率が `gokujo.win-chance-percent` と一致する
- 釣り: チケット表示が「ゲート%」ではなく、引いたレアの絶対確率（Lv2048 ダート約11.26%）になる


アリーナは `18000.5 180 18000.5`（`plugins/FuguRpg/hunt-state.yml`）。検証の `hunt.min-players` は 1。`/hunt start` はチョガス、`/hunt start nikillum` はニッキルム。

## チョガスが静止で T ポーズにならない

- どこ: 検証で `/hunt start`
- 何を: 出現したモデルの腕が、横に伸びた T ポーズのまま固まっていないこと
- 何秒: 出現から最初の技が始まるまで。最初の技は開始からおおよそ 4 秒なので、そのあいだ約 5 秒見る

残: [HUNT-CHOGATH](../batches/HUNT-CHOGATH.md)

## のこぎりの 2 振りが 2 回の動きに見える

- どこ: 検証で `/hunt start nikillum`。ボスの近く
- 何を: 1 回ののこぎりで、振りが 2 回に分かれて見えること。判定の時刻は 0.5 秒と 1.25 秒
- 何秒: その 1 技の約 2 秒

残: [HUNT-COMBAT-ALIGN](../batches/HUNT-COMBAT-ALIGN.md)

## ニッキルムの予告と着弾が派手に見える

- どこ: 検証で `/hunt start nikillum`
- 何を: のこぎり、回転、ビーム、コンボの予告と着弾が、パーティクルと音で読めること
- 何秒: 各技を 1 回ずつ。1 技あたり数秒

残: [HUNT-NIKILLUM-FX](../batches/HUNT-NIKILLUM-FX.md)

# FOV ポーション目視

Companion を入れたクライアントで検証に入る。bot は Companion を持たないので、見た目はここでしか確かめられない。ポーションは op で `/fugupotion give <自分> fov_wide 3` と `fov_narrow 3`。

## 広視野・狭視野がなめらかに寄って戻る

- どこ: 検証のどこでも。景色の端が見える開けた場所が分かりやすい
- 何を: 広視野を飲むと視野がなめらかに広がり（約 0.5 秒）、45 秒後になめらかに元へ戻ること。狭視野は逆。効果中に反対の方を飲むと、新しい方へ寄ること。ミルクで即座に元へ戻ること。視野の設定が 110 でも広視野はさらに広がる（110×1.4=154）。30 でも狭視野はさらに狭まる（30×0.6=18）。30〜110 では止めない。ビデオ設定の「視野の変化」が 0% でも掛かる（この設定では避けられない）
- 何秒: 1 本あたり約 50 秒。ミルクの確認は数秒
- 2026-10-18 ユーザー目視: 視野 110 では広視野の見た目が無く、視野 30 では狭視野の見た目が無かった。ミルクは元に戻った。「視野の変化」0% でもポーションは掛かった。判断は上の「何を」のとおり（安全域だけ 1〜179°）

## 演出オフと動きを減らす

- どこ: 設定 → 操作設定 → その他に「FOV演出の切替」と「動きを減らすの切替」がある（既定はキー無し。好きなキーを割り当てる）。設定は `config/fugu-companion/fov.properties`
- 何を: 演出オフ中は飲んでも視野が変わらないこと（チャットの文言と音は出る）。動きを減らすをオンにすると、変化の幅が半分くらいで、寄り方がゆっくりになること
- 何秒: 各 1 本、約 10 秒ずつ

残: [B-064-FOV-POTIONS](../batches/B-064-FOV-POTIONS.md)

# Discord 画像

Companion `0.1.6-S9` を入れたクライアントで検証に入る。握手の mod 版は `0.1.0` のまま。ボットは Companion を持たないので、ファイル選択と画面の表示はここでしか確かめられない。B-095 以降、サーバーが入室時に公開 URL を渡す。B-097 以降、接続先が loopback（`127.0.0.1` など）のときだけ、`config/fugu-companion/media.properties` の `gateway=` を upload と取得に使い、失敗時はサーバーの公開 URL に戻す（B-099）。リモート接続ではサーバーの公開 URL を使う。公開手順は [MEDIA-GATEWAY-PLAYIT.md](MEDIA-GATEWAY-PLAYIT.md)。

## ファイルを選んで送る

- どこ: 検証に入った状態。操作設定 → その他の「Fugu 画像をファイルから送る」（既定は J。O は 26.2 のバニラのフレンド一覧なので使わない）。全画面でも同じ
- 何を: 既定の J でゲーム内の「送る画像を選ぶ」が開く（OS の窓は出さない。O は 26.2 のフレンド一覧。設定で別キーにしていればそのキー）。ピクチャ、ダウンロード、デスクトップ、スクリーンショットを切り替え、新しい順の png / jpg / gif / webp をクリックすると、チャットに `UPLOAD_OK` が出て、続けて Discord へ送る案内（`[画像] … クリックで見る`）が出ること。この画面へ画像をドロップしても送れる。Esc か「閉じる」で「ファイル選択をキャンセルしました」。2MB を超えるファイルは一覧に残るが送られず、「画像が大きすぎます（上限 2MB）」が出ること。exe は一覧に出ず、ドロップしても送られない。選んだパスはチャットに出ないこと。`lwjgl-tinyfd` があるときだけ「OSのファイル選択を開く」が出る。フォルダは `config/fugu-companion/media.properties` の `imageFolders`（`;` 区切り。空なら上の4つ）
- 何秒: 一覧が出るまですぐ。選択から `UPLOAD_OK` まで数秒

## クリックするまで大きな画面は開かない

- どこ: 上の送信のあと、または Discord の連携チャンネルに png / jpg / gif / webp を貼ったあと
- 何を: 大きな閲覧画面は勝手に開かないこと。チャットの行か、その下の小さいサムネをクリックした人だけ画面が開き、Esc か「閉じる」で戻ること。他の人の大きな画面は開かないこと
- 何秒: クリックから表示まで数秒。閉じるのはすぐ

## チャットに小さいサムネが出る

- どこ: 上と同じ。消えた HUD のチャットと、T で開いたチャットの両方。切替は `config/fugu-companion/media.properties` の `inlineThumbnails`（書いていないときと `true` はオン。`false` でオフ）。大きさは同じファイルの `inlineThumbWidthPx`（既定 200、32〜320）と `inlineThumbHeightPx`（既定 72、18〜90）。GUI 単位（GUI スケールを掛ける前の px）。旧 `inlineThumbHeightLines`（2〜10）は新高さキーが無いときだけ。旧既定の 4 は 72 px に移行する。Companion の設定画面は無いので、ファイルを書いて入り直す
- 何を: オンのとき、みんなの「クリックで見る」の下に既定 200×72 GUI px（16:9 で 128×72、旧 4 行 64×36 の 2 倍）の静止画が出ること（縦横比はそのまま。GIF や webp も先頭の1枚）。チャットサムネは大きくなるが、大きな閲覧画面は今までどおり。細かい絵が、GUI スケールを上げたときに前より読めること。出る前の枠に「読み込み中…」、失敗の枠に「画像を表示できません」。サムネを押しても行を押しても、同じ大きな画面が開くこと。オフのあとの新しい行にはサムネが付かないこと。画像が続くと、十秒に数枚ずつ遅れて出る。GUI スケールを変えると、一度消えてから新しい大きさで出直してよい
- 何秒: 1枚は数秒。続けて来た分は間隔を見て、あわせて十数秒

残: [B-074-DISCORD-IMAGE](../batches/B-074-DISCORD-IMAGE.md)。選択画面は [B-094-MEDIA-IN-GAME-PICKER](../batches/B-094-MEDIA-IN-GAME-PICKER.md)

2026-10-22 確認済み: 既定 200×72 とプレビュー全体表示をユーザーが確認。設定変更・GUI スケール・`inlineThumbnails=false`・行間の追加目視は任意（今はやらない）。

# 画像の送り先（B-095 / B-097）

Companion `0.1.6-S9` 以降。サーバーが入室時に `fugu:media_config` で公開 URL を教える。loopback 接続では `config/fugu-companion/media.properties` のローカル `gateway=` を先に使い、失敗時は公開 URL に戻す。リモート接続では公開 URL をそのまま使う。`media.properties` をサーバーが書き換えることはない。握手の mod 版は `0.1.0` のまま。

- どこ: 検証に入った状態。まず通常の `gateway=http://127.0.0.1:8787` で確認する（2026-10-22 の 0.1.3 では公開 URL が選ばれたが、0.1.4 では loopback 短絡が入る）
- 何を: 画像を J で選ぶか、クリップボードの画像をチャット入力欄で Ctrl+V で送る（旧 U キーは B-288 で廃止）。`UPLOAD_OK` が出て、チャットに「クリックで見る」が出ること。クライアントログに `media config received gateway=http://practically-terrier.tun.ply.gg:58136`、`media routing localServer=true`、`media upload gateway=http://127.0.0.1:8787`、`media thumb fetch gateway=http://127.0.0.1:8787` が出ること。送信からサムネ表示まで 2 秒以内が目標。再送は最大 200 tick（約10秒）なので、入室後は少し待つ。`media.properties` の `gateway=` がサーバーから書き換わっていないこと。サーバーログに `media config sent player=... gateway=...` が出ていること
- 公開 URL フォールバック: `media.properties` の `gateway=` を、テストのあいだだけ `http://127.0.0.1:8788` のような死んだポートにする（終わったら元に戻す）。クライアントログに `media upload fallback next=http://practically-terrier.tun.ply.gg:58136` と、そのあとの `UPLOAD_OK` が出ること
- 何秒: 入室から数秒。送信は 1 枚

参照: [B-095-MEDIA-GATEWAY-AUTO](../batches/B-095-MEDIA-GATEWAY-AUTO.md)、[B-097-MEDIA-PREVIEW-PERF](../batches/B-097-MEDIA-PREVIEW-PERF.md)（どちらも CLOSED）

2026-10-22 確認済み: 0.1.4-S9 でプレビュー全体表示とローカル送信の高速化をユーザーが確認。外部接続は公開 URL のままで、ローカル短絡の速さにはならない。2026-10-23、B-098 で Asia 経路・圧縮・即時行・サムネを確認。2026-10-24、B-099 で取得側の公開 URL フォールバックを追加。

# 画像の圧縮・即時行（B-098）

Companion `0.1.6-S9` 以降。2MB以下は無加工、2MB超のPNG/JPEGはクライアントで自動圧縮する。GIF/WebPは2MBまで。`[画像]`行はDiscord webhookを待たず、`/media complete` 時点で出る。

- どこ: 検証に `192.168.11.12:1123` など loopback でないアドレスで入る
- 何を: 2MB超のPNG/JPEGをJで選ぶ。`画像を圧縮しています…` → `圧縮しました X MB → Y MB` → `UPLOAD_OK` → `[画像] ... クリックで見る` の順。Discord投稿は後から完了してよい。サムネイルとプレビューが表示されること。2MB以下は圧縮表示なしで送れること。2MB超のGIF/WebPは `GIFは2MBまでです` / `WebPは2MBまでです` で止まること
- 何秒: 3.2MB PNG → 465KB JPEG で upload 約3秒（2026-10-23 実測）。1.5MBの厳密な5秒計測は未実施
- 確認済み: 2026-10-23、ユーザーが圧縮・`[画像]`即時・サムネ・プレビュー・Discordを確認

参照: [B-098-MEDIA-EXTERNAL-SPEED](../batches/B-098-MEDIA-EXTERNAL-SPEED.md)（主要目的 CLOSED）

# 画像取得フォールバック（B-099）

Companion `0.1.6-S9` 以降。loopback 接続でローカル Gateway が接続拒否/タイムアウトしたときだけ、サーバーの公開 URL へ再試行する。

- どこ: `127.0.0.1:1123` で入り、`media.properties` の `gateway=` を一時的に死んだポート `http://127.0.0.1:8788` にする
- 何を: 画像を送り、サムネとプレビューを開く。`media upload fallback next=公開URL`、`media thumb fetch fallback next=公開URL`、`media preview fetch fallback next=公開URL` が出て、表示できること。終わったら `gateway=http://127.0.0.1:8787` に戻す
- 確認済み: 2026-10-24、upload / サムネ / プレビューのフォールバックをユーザーが確認

参照: [B-099-MEDIA-FETCH-FALLBACK](../batches/B-099-MEDIA-FETCH-FALLBACK.md)（CLOSED）

# 金床の改名

mineflayer の `name_item` は 26.1 のボットを切断しうるので、ライブシナリオは送らない。検証で人が見る。

## 改名しても左側の付加が残る

- どこ: 検証。付加付きの剣を金床の左に置き、名前だけ変えて取り出す
- 何を: レアリティと付加の説明が残ること。右に別の付加付きを置いても、残るのは左だけ
- 何秒: 改名 1 回。右を置いた確認はもう 1 回

残: [B-086-CRAFT-TUNING](../batches/B-086-CRAFT-TUNING.md)

# webp と動く GIF

Companion `0.1.6-S9` と、B-091 の MediaGateway。ライブのサーバー側 `media-webp-gif` は 2026-10-18 に PASS x2（描画は見ない）。目視は本番前にユーザー。

- どこ: 検証に入った状態。小さい png を J で送るか、チャットの「クリックで見る」
- 何を: png は今までどおり静止画で開く。クライアントは落ちない
- 何秒: 数秒

- どこ: アニメーション GIF を J で選ぶ、または Discord に貼ってからクリック
- 何を: チャットが失敗しない。開いた画面の上に「再生中 n/m」が出て、数字が進む（1 枚で止まらない）。Esc で戻る。他の人の画面は開かない
- 何秒: 開いてから 2 周、約 10 秒

- どこ: webp（静止画）を選んでクリック
- 何を: 「表示できません」にならない。絵が見える
- 何秒: 数秒

- どこ: 拡張子だけ gif / webp の壊れたファイル
- 何を: チャットに理由が出る。クライアントが落ちない
- 何秒: 数秒

フレームが 121 枚を超える GIF、または表示用のバイトが 2MB を超えるときは、先頭の 1 枚だけになる（目視では止まって見える）。幅 8192・総画素 800 万・ファイル 2MB を超えるものは、今までどおり送る前か表示前に拒否される。

残: [B-091-MEDIA-WEBP-GIF](../batches/B-091-MEDIA-WEBP-GIF.md)

# 角笛の画面

bot はカスタム楽器の音を判定できない。音量コマンドは `soundboard-volume` で確認済み。音そのものは目視。目視は本番前にユーザー。

- どこ: 検証で `/soundboard`
- 何を: 一覧が開き、クリーパーの点火とガストの叫びがある。自分用と他人用の音量は別で、0 にするとその側は聞こえない
- 何秒: 一覧を開いて音を 1 つ。音量 0 と戻すのは各数秒

残: [B-087-SOUNDBOARD-VOLUME](../batches/B-087-SOUNDBOARD-VOLUME.md)

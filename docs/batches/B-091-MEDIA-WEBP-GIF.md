# B-091 — 画像の webp と動く GIF

状態: **CLOSED**（2026-10-18。検証ライブ `media-webp-gif` 2 回 PASS）。目視は本番前にユーザー。

波: **第2波**（B-088〜B-091）。第1波をコミットしたあと並列。ステージ・ライブ・コミットは親が 1 本ずつ。そのあと B-092。

今の表示は [B-074](B-074-DISCORD-IMAGE.md)。GIF は先頭の静止画。webp はゲーム内で「表示できません」。

## 決定事項

webp と動く GIF をゲーム内で表示できるようにする。

本番用に合言葉を変え、画像の仕組み（gateway）を playit で公開できるよう準備する。合言葉の値はこの計画に書かない。リポジトリに本番の値をコミットしない。

画像の確認は仕組みを作らない。Discord のルールで決める。NSFW 判定のシステムは作らない。

## ゴール

1. Companion が、webp の静止画と、アニメーション GIF をゲーム内で表示する
2. gateway が、その表示に必要なバイトを渡す。検査（種類、大きさ、画素）は残る
3. 合言葉を、リポジトリに直書きした `dev-only-change-me` 以外から読めるようにする。本番の値はファイルから渡す
4. playit で gateway を出す手順とスクリプトが docs にある。このバッチではトンネルを開かない
5. 単体テスト。ライブシナリオのファイルは書く。このチャットでは実行しない

## 非ゴール

- NSFW 判定、画像の内容フィルタ、新しいモデレーションボット
- 本番サーバーへの配備、本番の合言葉をこのチャットで生成して貼ること
- playit のアカウント操作、ゲーム用トンネル（`atoms-buy.tun.ply.gg`）の変更
- png / jpeg の今の静止画表示を壊すこと
- 2MB、幅・高さ 8192、総画素 800 万の上限を緩めること
- ステージ、ライブの実行、コミット、`docs/STATUS.md`
- `secrets/` と `*key*.txt` を読むこと

## 触るモジュール

レーン固定。

- `fugu-media-gateway`
- `fugu-media-bridge`
- `fugu-companion-fabric`

準備の文書とスクリプト:

- gateway 用の playit 手順（`docs/ops/` に 1 ファイル）
- 合言葉をファイルから読むための、stage スクリプトの読み口。本番 Target への適用は B-092

## 変えないもの

- クリックした人だけが開く。他の人の画面は開かない
- Paper は画像バイトを持たない。バイトは gateway
- 短命トークンと TTL
- Discord へ出す元バイトは、今どおり元のファイル
- サイズ上限（2MB、8192、総画素 800 万）
- 合言葉をチャット、ログ、計画書、git に出さない

## ロックした判断

| 項目 | 判断 |
|------|------|
| webp | 静止画として Companion が描画する。アニメーション webp は先頭フレームでよい |
| GIF | 複数フレームを表示する。1 枚目だけで止めない。フレーム数が極端に多いときは、表示側で間引いて落ちないようにする（上限は実装時にテストで固定し、結果の表へ書く） |
| 失敗 | 壊れた webp / GIF は「表示できません」。クライアントを落とさない |
| 合言葉 | 検証の既定文字列は残してよい。本番用は、スクリプトがローカルファイルの中身を引数に渡す。ファイルは git に入れない。値を echo しない |
| playit | gateway の待受（既定ポート 8787）への TCP トンネルの手順。ゲームの TCP とは別。スクリプトはトンネルの作り方を印字するだけで、このバッチでは実行して常駐させない |
| 確認 | 不適切な画像を止めるコードは足さない。見るかどうかは Discord のルール |

## 手順

1. 第1波コミット後。上の 3 モジュールと、ops 1 ファイル、stage の合言葉の読み口だけ
2. プレイヤー DB は触らない。秘密のファイルは開かない
3. `.\gradlew.bat :fugu-media-gateway:test :fugu-media-bridge:test --no-daemon`。Companion は、そのモジュールにテストがあればそれも。無い表示はライブのファイルに書く
4. ライブシナリオのファイルを書く。実行は親。見た目はユーザー（B-092）
5. CLOSED は親

## テスト

- GIF の magic が、先頭フレームだけの静止画扱いで終わらない（フレーム列か、動かすための印が残る）
- webp の magic が、表示不可の即拒否で終わらない
- 上限を超えるバイトは今どおり拒否
- 合言葉を空のまま本番用の起動引数にしない。ファイルが無いときは起動が失敗し、既定の `dev-only-change-me` を本番用とは呼ばない
- テストのログ比較に、秘密のファイルの中身を出さない

## ライブシナリオ

親が検証で 1 本。このチャットでは実行しない。見た目の合否はユーザー。

1. 小さい png が、今までどおりクリックで開く
2. アニメーション GIF を選ぶと、チャットが失敗せず、開いた画面が静止画 1 枚で終わらない（フレームが進むことは目視）
3. webp を選ぶと「表示できません」にならない
4. 壊れたファイルはチャットに理由が出て、クライアントが落ちない

## 完了条件

- [x] webp と動く GIF を渡す経路がある
- [x] 本番の合言葉はファイル経由で、git と計画書に値が無い
- [x] playit で gateway を出す手順とスクリプトがある。トンネルは未開
- [x] NSFW の仕組みが無い
- [x] 上の単体テストが成功する
- [x] レーン外と STATUS は未変更

## 実装チャットへの依頼文

B-091。第1波コミット後。`fugu-media-gateway`、`fugu-media-bridge`、`fugu-companion-fabric`。webp を表示し、GIF を動かす。サイズ上限は維持。合言葉の本番値はファイルから渡し、値を書かない・出さない・`secrets/` を開かない。playit で gateway（TCP 8787）を出す手順とスクリプトを docs に置く。トンネルは開かない。NSFW システムは作らない。stage の本番適用もライブ実行もコミットも STATUS も触らない。

## 結果

| 日付 | 判断 | メモ |
|------|------|------|
| 2026-10-18 | 実装済み。CLOSED は親（ライブ・目視・配備のあと） | 下表。トンネルは開いていない。STATUS は未変更。コミットしていない |
| 2026-10-18 | PASS x2 | 検証 `media-webp-gif`。ボットは Companion を持たないので、Discord 以外の URL が `BAD_HOST` で拒否されることだけ。描画は見ていない。目視は本番前にユーザー。Companion jar は検証の `client-mods/FuguCompanion.jar` が `0.1.2-S9`。ゲートウェイは 8787 が別プロセスで塞がっていて、この検証では起動していない |

表示の上限（テストで固定）:

| 項目 | 値 |
|------|-----|
| フレーム | 120 まで。121 枚目以降は先頭の静止 PNG |
| プレビュー総画素 | 200 万。超えたら長辺を半分ずつ（下限 32）。元画像は拡大しない |
| 表示バイト | 2MB のまま。収まらなければ辺を縮め、それでも駄目なら先頭 PNG |
| 遅延 | 0 は 100ms。それ以外は 20〜60000ms |
| 元ファイル | 2MB、辺 8192、総画素 800 万。変えていない |
| アニメ webp | 収まるときはフレームを再生（先頭だけではない）。壊れた webp は `BAD_IMAGE` |

経路: Gateway が GIF / webp を PNG フレームにする。Companion は `Accept: application/vnd.fugu.anim-png` のときだけ複数フレームを受け、画面で遅延どおり再生する。要求しない古いクライアントは今までどおり静止 PNG（webp も先頭フレームの PNG）。枠 `fugu:media_offer` は版 1。握手の mod 版は `0.1.0`。jar は **`FuguCompanion-0.1.2-S9`**。

依存: `org.glavo:webp:0.2.0`（Apache-2.0。この版の pom。以降の main は MPL-2.0 なので上げない）。推移で `org.jetbrains:annotations:26.1.0`（Apache-2.0）。Gateway の jar に同梱。

合言葉: `--production` または bridge の `production: true` は、空・`dev-only-change-me`・16 文字未満・ファイル無しを拒否する。開発時は今までの値のまま警告だけ。値はログに出さない。`media-gateway.secret` は gitignore。

手順: [MEDIA-GATEWAY-PLAYIT.md](../ops/MEDIA-GATEWAY-PLAYIT.md)、印字だけする `docs/ops/media-gateway-playit.ps1`。stage の `start-gateway.bat` は秘密ファイルを引数に渡すだけで、このチャットでは stage していない。

単体テスト: gateway 40、bridge 14、companion 6。失敗 0。ライブ `distribution/live-test/scenarios/media-webp-gif.mjs` は書いたが、このチャットでは実行していない。目視は [VISUAL-CHECKS.md](../ops/VISUAL-CHECKS.md)。

配備時に親がピンを `FuguCompanion-0.1.2-S9.jar` へ（このチャットでは未変更）: `distribution/client-installer/pins.json`、`installer-manifest.json`、`distribution/patchnotes-site/client/latest.json`。

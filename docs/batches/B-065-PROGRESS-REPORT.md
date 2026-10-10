# B — 開発の進捗を Discord に投稿する（スクショ付き、文は Kimi）

状態: **CLOSED**（2026-10-11。2 チャンネルに本投稿済み）  
前提: ライブテストのスクショは `distribution/spikes/evidence/live-test/<日時>-<シナリオ>-shots/NN-名前.png`、結果は同じ名前の `.json`。Kimi のキーは経済 worker から外した（B-058）が、ユーザーの手元に残っている。

ユーザー判断（2026-10-10）:

- 友達向けと開発ログ向けの **2 チャンネル** に、同じ材料から 2 種類の文を作って投稿する
- 投稿は **手動**。親が計画書を CLOSED にしたときにスクリプトを 1 回叩く
- 送り方は **Webhook**（Bot は使わない）
- Kimi の文は **確認なしで直接投稿** する

## ゴール

1. `distribution/scripts/progress-report.ps1 -Batch B-063 -Scenario potions` の 1 行で、計画書・コミット・ライブテストの結果とスクショを集め、Kimi に 2 種類の文を書かせ、2 つのチャンネルに投稿する
2. 友達向けは「こんなのが増えたよ」というパッチノート寄りの文。内部の名前（計画書番号・モジュール名・パス・AI の名前・op の名前）は出さない
3. 開発ログ向けは計画書番号・テストの成否・失敗・コミットまで正直に書く
4. スクショを添付する（開発ログ 最大 10 枚、友達 最大 4 枚）
5. `-DryRun` で投稿せずに下書きと添付の予定だけを記録できる

## 非ゴール

- 自動投稿（ライブ PASS の直後、毎日など）
- DiscordSRV の Bot を使う投稿、過去の投稿の編集・削除
- Kimi に画像を読ませること（スクショは添付するだけ。文はファイル名とテスト結果から書く）
- Minecraft サーバーからの投稿、本番サーバーへの配備

## ロックした判断

| 項目 | 判断 |
|------|------|
| 置き場所 | `distribution/progress-report/`（Node 24 の ESM。npm の依存は足さない。`fetch` / `FormData` / `Blob` は標準のもの）。入口は `distribution/scripts/progress-report.ps1` |
| 秘密 | リポジトリ直下の `secrets/progress-report/`（`.gitignore` の `secrets/` で除外済み）に `kimi-api-key.txt`、`discord-webhook-friends.url`、`discord-webhook-dev.url`。環境変数 `KIMI_API_KEY` / `FUGU_WEBHOOK_FRIENDS` / `FUGU_WEBHOOK_DEV` があればそちらを優先。**中身はログ・下書き・記録に一切出さない** |
| Kimi | OpenAI 互換 `POST https://api.moonshot.ai/v1/chat/completions`。既定モデル `kimi-k2.7-code`（B-058 で消す前に動いていたもの）。`-Model` / `-KimiBase` で変えられる。タイムアウト **120 秒**（60 秒では B-062 で 2 回とも切れたため 2026-10-10 に変更）、1 回だけ再試行 |
| 文の作り方 | 友達向けと開発ログ向けで **別々に 1 回ずつ** 呼ぶ。システムプロンプトは `distribution/progress-report/prompts/friends.md` と `dev.md`。ユーザーメッセージは下の「材料」の JSON |
| 材料 | `{audience, batch:{id,title,status,goal,result}, commits:[{sha,subject}], runs:[{scenario,pass,steps:[{name,pass,detail}],shots:[name]}]}`。**友達向けには `commits` と `steps[].detail` を渡さない**（内部の言葉が多いため） |
| 計画書の読み方 | `docs/batches/<Batch>-*.md` の 1 行目を題（先頭の `# B — ` のような層の印は外す）、`状態:` 行を状態、`## ゴール` 節を goal、`## 結果` で始まる節（`## 結果（2026-10-10）` など。無ければ空）を result |
| コミット | 既定は `git log --grep=<Batch>` の件名（最大 20）。`-Since <sha>` を渡したらその範囲 |
| ライブの選び方 | `-Scenario` ごとに、`live-test/` で一番新しい `pass: true` の JSON とその `-shots/`。`-Run <json のパス>` で直接指定もできる。何度でも指定可 |
| 漏れ止め（友達向け） | 投稿前に禁止パターンを検査: `B-\d{3}`、`fugu-[a-z]`、ドライブ付きパス、`https?://`、拡張子（`.java` `.mjs` `.ps1` `.md` `.yml` `.json`）、`jev` `typesafe` `kimi` `moonshot`（大文字小文字無視）、op 名（kanntakun05, poterian0818, kantatest, sato, ttmhs417）、`fugubot`（`fugubot1` など後ろに続いても当てる）、`token` `api key`。当たったら理由を添えて 1 回だけ書き直させ、まだ当たれば **友達向けは投稿しない**（開発ログに「友達向けは止めた: 理由」と書く） |
| 漏れ止め（両方） | キーと Webhook URL の文字列そのもの、`sk-` で始まる長い文字列が文に入っていたら、そのチャンネルには投稿しない |
| Discord | `payload_json` に `content`（2000 文字以内。超えたら段落で分けて複数投稿し、添付は最初の投稿）、`username: "Fugu 進捗"`、`allowed_mentions: {"parse": []}`（@everyone を鳴らさない）。添付は `files[0..]`、1 投稿 10 枚まで。`?wait=true` で投稿 ID を受け取る |
| スクショの選び方 | 開発ログは選んだ run の順・番号順に最大 10 枚。友達は最大 4 枚（既定は各 run の先頭から順に。`-FriendsShots 1,3` のように番号で選べる） |
| Kimi が落ちたら | 開発ログには機械的な文（題・テスト成否・コミット件名）で投稿。友達向けは投稿しない |
| 記録 | 毎回 `distribution/spikes/evidence/progress-report/<日時>-<Batch>.json` に、材料・できた文・漏れ止めの結果・添付・投稿 ID・成否を残す（秘密は残さない）。`-DryRun` も同じ記録を作る |
| 終了コード | 開発ログに投稿できたら 0（友達向けを止めても 0 で、標準出力に理由）。開発ログに投稿できなかったら 1 |

## 並列の分担

| レーン | 触る場所 | 担当 | 開始 |
|--------|----------|------|------|
| R1 | `distribution/progress-report/*.mjs`、`distribution/progress-report/test/`、`distribution/scripts/progress-report.ps1` | 実装（Grok 4.7） | すぐ |
| R2 | `distribution/progress-report/prompts/friends.md`、`dev.md` | デザイン（Haiku 5.5） | すぐ |

R1 と R2 の境目は「材料」の JSON の形と、プロンプトのファイル名（ロック済み）。R1 はプロンプトが無いときに読み込みで落ちず、分かる理由で止まること。

B-063 / B-064（`fugu-potions`、Companion、ステージスクリプト）とは触る場所が重ならない。

## 手順

1. R1: 材料集め（計画書・git・ライブ）、Kimi 呼び出し、漏れ止め、Discord 投稿、記録、`-DryRun`。`node --test` で純粋な部分の単体テスト（計画書の節の切り出し、ライブの選び方、スクショの選び方、禁止パターン、2000 文字の分割、multipart の組み立て、秘密が記録に出ないこと）。ネットワークは差し替えてテストする
2. R2: 2 つのプロンプト。友達向けは短く（目安 400〜700 文字）、絵文字は控えめ、箇条書き 3〜5 個、スクショの場面に触れてよい。開発ログ向けは「やったこと / テスト / 残り」の 3 節。両方とも、材料に無いことは書かない
3. 親: `-DryRun` を CLOSED 済みの B-062（`day-mobs`）と B-060（`holdings`）で回し、下書きと漏れ止めを確認
4. 親: ユーザーが秘密の 3 ファイルを置いたら、B-063 / B-064 を閉じるときに本投稿。これを受け入れ試験にする
5. 計画書 CLOSED、STATUS 更新。`docs/README.md` か `distribution/README.md` に使い方を 1 段落

## 完了条件

- [x] `node --test` が通る
- [x] `-DryRun` で 2 種類の下書きと添付の予定が記録され、秘密が記録に無い
- [x] 友達向けの下書きに禁止パターンが無い（当たった場合は書き直しか止める動きが記録にある）
- [x] 本投稿で 2 チャンネルに文とスクショが届き、@everyone が鳴らない
- [x] 本番未変更

## 途中経過（2026-10-10）

- R1（Grok）: `distribution/progress-report/`（`report.mjs` ほか 6 モジュール）と `distribution/scripts/progress-report.ps1`。単体テスト 34 件 PASS
- R2（Haiku）: `prompts/friends.md` と `dev.md`
- 親の手直し: 題の先頭の `B — ` を外す（開発ログで「B-060 B — …」と二重になっていた）、`fugubot1` も漏れ止めに当てる、Kimi のタイムアウトを 120 秒に
- DryRun: B-062 は Kimi が 60 秒で 2 回切れて機械的な文に（直す前）。B-060 は友達向けの最初の下書きに `Jev` が入り、1 回の書き直しで消えた。B-063 は 2 種類とも Kimi の文で、スクショ 2 枚ずつ（Kimi 2 回で約 2 分）
- 本投稿: B-063 を開発ログだけに投稿（`20261010-234105-B-063.json`、スクショ 2 枚、1 メッセージ）。`secrets/progress-report/discord-webhook-friends.url` が空なので友達向けはまだ

## 結果（2026-10-11）

B-064 を 2 チャンネルに本投稿（`20261011-001706-B-064.json`、各スクショ 2 枚、各 1 メッセージ、漏れ止めの当たり 0）。Kimi 2 回で約 3 分。

友達向けの文に 3 つの難があったので、`prompts/friends.md` を直した（投稿済みの文はそのまま）:
- 「Companion が無くても普通に使える」「入れているともっとなめらか」と、材料に無い条件を足していた（実際は Companion が無いと視野は変わらない）→ 条件は材料にそのまま書いてあるときだけ
- 「『演出オフ中』の表示は出なくなった」と作業の中の判断を書いていた → 書かない
- スクショ（小さくなる・大きくなる）が FOV と関係ないのに「縮小と成長の場面」と触れていた → 関係ない場面なら触れない

残り: 1 つの run のスクショを複数の計画書で共有すると、内容と合わない絵が付く。シナリオ側で計画書ごとの場面を撮るか、`-FriendsShots` で選ぶ

## 実装チャットへの依頼文

```
docs/batches/B-065-PROGRESS-REPORT.md の R1 をやって。
distribution/progress-report/ に Node 24 の ESM（npm 依存なし）で、計画書・git・ライブテストの結果とスクショを集めて、
Kimi で友達向けと開発ログ向けの文を作り、2 つの Discord Webhook に投稿するスクリプトを作る。入口は distribution/scripts/progress-report.ps1。
ロックした判断（秘密の置き場所、材料の形、漏れ止め、2000 文字の分割、allowed_mentions、記録、終了コード）は変えない。
秘密の中身は絶対に表示・記録しない。テストは node --test だけ。本投稿はしない（-DryRun まで）。
```

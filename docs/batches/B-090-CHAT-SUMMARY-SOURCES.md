# B-090 — 会話まとめの材料

状態: **CLOSED**（2026-10-18。検証ライブ `chat-summary-sources` 2 回 PASS）

波: **第2波**（B-088〜B-091）。第1波をコミットしたあと並列。ステージ・ライブ・コミットは親が 1 本ずつ。そのあと B-092。

## 決定事項

まとめに入れるもの:

- マイクラのチャット
- つながっている Discord のチャンネル
- VC に付いている文字チャットの発言
- 出来事: チケットの入手、ガチャのレア、実績、オークションの落札、作業台でエピック以上

中身は、その人がいなかった間だけにする。自動で出る条件は「1 時間以上いなくて、10 件以上」にする。

プラグインをまたぐ出来事は、共通の形が要る。形はこの計画で固定し、実装は `fugu-core-api` に足す。

## ゴール

1. いなかった間の材料が、マイクラのチャット、リンク済み Discord、VC の文字チャット、下の出来事になる
2. 自動まとめは、離席 1 時間以上かつ材料 10 件以上
3. 共通の出来事の形が `fugu-core-api` にあり、hub がそれを保存してまとめに入れる
4. 実績は hub が自分で記録できる。チケット・ガチャ・落札・作業台は、固定した形を呼ばれたときに入る
5. 単体テスト。ライブシナリオのファイルは書く。このチャットでは実行しない

## 非ゴール

- 発行側の中身を作り替えること。このチャットの依頼で `fugu-gacha` / `fugu-auction` / `fugu-crafting` は、下の `record` を 1 回呼ぶだけ足した
- 新しい Discord Bot トークン、Kimi のモデル、キーファイルの場所
- いた間の発言をまとめること
- NSFW 判定
- ステージ、ライブの実行、コミット、`docs/STATUS.md`
- 本番へ Kimi のキーを置くこと（B-092。親がコピーし、値は印刷しない）

## 触るモジュール

レーン固定。

- `fugu-discord-hub`
- `fugu-core-api`（下の型だけ。実装の保存先は hub）

`fugu-core-paper` と `fugu-core-plugin` は触らない。B-089 も API を触らないので、第2波でこのモジュールは重ならない。

## 変えないもの

- まとめは、最後に抜けた時刻よりあとだけ
- 手動のまとめコマンドは残す
- Kimi を使うこと。キーは `plugins/FuguDiscordHub/kimi-api-key.txt`。このバッチはキーを読まない、書かない、ログに出さない
- 進捗投稿（`progress-report.ps1`）とは別

## ロックした判断

`fugu-core-api` は Bukkit に依存しない。共通の形は Bukkit イベントにしない。

パッケージ `dev.fugu.api.summary`。

```text
enum LifeKind { TICKET, GACHA_RARE, ACHIEVEMENT, AUCTION_WON, CRAFT_EPIC }

interface PlayerLifeLog {
    void record(UUID playerId, LifeKind kind, String detail, long epochMs);
}
```

`detail` は 1 行の短い日本語（空なら種類名だけ）。hub がこのインターフェースを ServicesManager に登録する。発行側は `Bukkit.getServicesManager().load(PlayerLifeLog.class)` が非 null のときだけ `record` する。失敗してもゲームの処理は続けない、ではなく、例外を出さずに戻る。

| 種類 | 意味 | このバッチ |
|------|------|------------|
| `TICKET` | チケットを 1 枚以上受け取った | 受け口だけ。発行は `fugu-gacha` の次バッチ |
| `GACHA_RARE` | ガチャ結果がレア以上（レア、エピック、レジェンダリー）。コモンは入れない | 受け口だけ |
| `ACHIEVEMENT` | 進捗。レシピ進捗（`minecraft:recipes/`）は除く | hub が `PlayerAdvancementDoneEvent` で記録する |
| `AUCTION_WON` | 落札した人 | 受け口だけ。発行は `fugu-auction` の次バッチ |
| `CRAFT_EPIC` | 作業台のレア度が `epic` か `legendary` | 受け口だけ。発行は `fugu-crafting` の次バッチ |

| 項目 | 判断 |
|------|------|
| チャット | 既存の `mc` を維持。リンク済みチャンネルは `dc`。VC に付いている文字チャットは `vc`。`ChatLog` は `mc` / `dc` / `vc` を受ける |
| Discord の読み方 | 新しい Bot は足さない。絵文字ブリッジが既に使っている DiscordSRV / JDA の接続から、リンク済みテキストチャンネルと、ボイスチャンネルのテキストチャットを読む |
| VC が取れない | 接続から VC の文字を区別できないときは、`vc` をスキップし、起動ログに 1 行理由を出す。`mc` と `dc` は入れる |
| 自動 | 既定を離席 1 時間、材料 10 件に変える（今は 3 時間、20 件）。件数はチャット行と出来事の合計。両方を満たしたときだけ自動 |
| 範囲 | 抜けた時刻より前は捨てる。再入室のあと、その区間はもう一度まとめない |

## 手順

1. 第1波コミット後。`fugu-core-api` に型、`fugu-discord-hub` に保存とまとめ。発行側モジュールは編集しない
2. プレイヤー DB は触らない。キーファイルは開かない
3. `.\gradlew.bat :fugu-core-api:test :fugu-discord-hub:test --no-daemon`
4. ライブシナリオのファイルを書く。出来事のゲーム内発生は inject で代替してよい。実行は親
5. CLOSED は親。発行側を足すフォローは、レーンが空いてから別計画

## テスト

- `PlayerLifeLog` の 5 種類がコンパイルでき、hub の記録が種類と時刻を残す
- 離席 59 分は自動にならない。60 分かつ 9 件はならない。60 分かつ 10 件（チャットと出来事の混在でよい）になる
- 抜けた時刻より前の行は件数に入らない
- レシピ進捗は `ACHIEVEMENT` にならない
- `vc` を拒否していた `ChatLog` が `vc` を保持する

## ライブシナリオ

親が検証で 1 本。このチャットでは実行しない。ファイルは `distribution/live-test/scenarios/chat-summary-sources.mjs`。Kimi のキーが検証に無いときは、9 件で自動にならないところまで見て、要約本文は単体テストに残す。キーファイルは存在とサイズだけ見て、中身は読まない。

1. 不在 0 分、最低 10 件に下げる
2. 退出中のゲーム発言 7 件、`/fugudiscord inject`、`/fugudiscord inject-event ACHIEVEMENT`
3. その 9 件では「不在中の会話」が出ない
4. キーがあるときだけ、もう一度退出して 10 件のあとに見出しが出る。`/matome` は 10 分制限のまま
5. レシピ進捗を除外することは単体テスト。ライブでは inject-event で実績の 1 行を足す

## 完了条件

- [x] 材料が mc / リンク済み Discord / VC の文字 / 5 種類の出来事
- [x] 自動が 1 時間かつ 10 件
- [x] 型が上の `PlayerLifeLog` で、hub が登録している
- [x] 発行側は依頼どおり `record` を呼ぶ。元の「未変更」は結果に書いてある
- [x] 上の単体テストが成功する
- [x] STATUS は未変更。ライブは未実行

## 実装チャットへの依頼文

B-090。第1波コミット後。`fugu-discord-hub` と、型だけの `fugu-core-api`。型は `dev.fugu.api.summary.PlayerLifeLog` と `LifeKind`（TICKET, GACHA_RARE, ACHIEVEMENT, AUCTION_WON, CRAFT_EPIC）。実績は hub が記録し、レシピ進捗は除く。チケット・ガチャレア・落札・作業台エピックの発行側は編集しない。まとめは離席中だけ。自動は 1 時間以上かつ 10 件以上。VC の文字が既存接続から取れなければ理由をログして `vc` だけスキップ。キーファイルは開かない。stage もライブ実行もコミットも STATUS も触らない。

## 結果

| 日付 | 判断 | メモ |
|------|------|------|
| 2026-10-18 | 実装 | 形は計画の `PlayerLifeLog` / `LifeKind` のまま（core-api は Bukkit を持たない）。hub が ServicesManager に登録し、離席より後の mc / dc / vc と出来事を数える。自動は 1 時間かつ 10 件。キャッシュの鍵に範囲の開始を含める。実績はチャットに出るものだけ。レシピ進捗は除く。VC は `summary-voice-text-channel-ids` を `DiscordGuildMessageReceivedEvent`（テキストチャンネル）で見る。届かないボイス文字は起動ログ 1 行で vc だけ飛ばす。キーが無いときは自動は黙り、`/matome` は「会話のまとめはオフです」（単体テスト）。発行側は依頼に含まれたので、gacha / auction / crafting が同じ `record` を呼ぶ。失敗してもゲーム処理は続ける。ライブは書いて未実行。STATUS は未変更 |
| 2026-10-18 | PASS x2 | 検証。キーファイルは存在だけ確認（中身は読んでいない）。9 件では「不在中の会話」が出ず、10 件で見出しが出た。自動まとめは `/matome` の 10 分制限を消費しないので、1 回目の `/matome` は見出し、2 回目が「まとめは10分に1回です」。検証 config のまとめは 1 時間かつ 10 件、出来事トグルはオン |

# B — Jev にサーバー全体の保有量を渡す

状態: **計画**（B-059 のコミット後に着手）  
前提: [B-059-JEV-ITEM-SIGNALS.md](B-059-JEV-ITEM-SIGNALS.md) / 進捗正本: [STATUS.md](../STATUS.md) / 設計: [plans/05-ECONOMY-GOVERNOR.md](../../plans/05-ECONOMY-GOVERNOR.md)

| | パス |
|--|------|
| 検証 | `C:\Users\12100f\Desktop\26.2` |
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー`（**触らない**） |

ユーザー判断（2026-10-10）:
- 保有量も値段の材料にする。数え方は「定期的に数えて Core の内部表に保存し、合計だけ渡す」
- 数える場所は「できればほぼ全て」
- ワールドのチェストは、チャンクの読み込みが外れるときに数える（CoreProtect は使わない。検証・本番とも未導入）
- 看板店（`FuguSignShop.jar`）は検証・本番とも未導入なので専用のレーンは作らない。在庫チェストはワールドのチェストとして数える

## ゴール

Oracle の品目ごとに「サーバー全体でいくつ持たれているか」を集計に足し、Jev の質問に入れる。

| 場所 | 数える係 | 保有者の種類とキー |
|------|----------|--------------------|
| 手持ち（インベントリ、防具、オフハンド、カーソル） | 新モジュール `fugu-holdings` | `player` / プレイヤー UUID |
| エンダーチェスト | `fugu-holdings` | `player` / プレイヤー UUID |
| 上の 2 つに入っているシュルカーボックスの中身（1 段まで） | `fugu-holdings` | `player` / プレイヤー UUID |
| ワールドのチェスト類（チェスト、樽、置かれたシュルカー、ホッパー、ドロッパー、ディスペンサー、かまど類など `Container` の全部）と、その中のシュルカー 1 段 | `fugu-holdings` | `container` / `world:cx:cz`（チャンク単位） |
| バッグ（`bags.yml` の全バッグ） | `fugu-bags` | `bag` / バッグ UUID |

## 非ゴール

- 全チャンクの走査（誰も読み込まないチャンクは数えない）
- エンティティの持ち物（チェスト付きトロッコ、ロバ、額縁、防具立て、落ちているアイテム、AxMinions の内部ストレージ）
- オフラインのプレイヤーデータ（`.dat`）の読み取り
- Jev や worker に、プレイヤーごと・場所ごとの数を渡すこと
- ±3%、クールダウン、署名と検証、Oracle の品目の変更
- 本番への配備

## ロックした判断

| 項目 | 判断 |
|------|------|
| 表 | Core のマイグレーションで `item_holdings(holder_kind, holder_key, target_id, quantity, updated_at_utc)`、主キー `(holder_kind, holder_key, target_id)`。`holder_kind` ∈ `player` / `bag` / `container`。**内部専用**。所持金の表と同じく Core の外には出さない。0 個の行は持たない |
| 報告の形 | 保有者 1 件ぶんを丸ごと差し替える: `report(kind, key, Map<targetId, quantity>)`。その保有者の古い行を消してから入れる。空の Map は「何も持っていない」（行が消える） |
| 数える品目 | Oracle の品目だけ。`trackedIds()` が対象 id の一覧を返す。数える側はそれ以外を無視する |
| API | `fugu-core-api` に `ItemHoldingsService { Set<String> trackedIds(); void report(String kind, String key, Map<String, Long> counts); }`。`ItemTradeLogService` と同じ登録方法。書き込みは単一ライター、失敗は警告だけ。**親が先に置く。形を変えたいレーンは止まって報告** |
| プレイヤー | ログアウト時、ログインの 1 分後、オンライン全員を 10 分ごと。メインスレッドで数え、書き込みは非同期 |
| チェスト類 | `ChunkUnloadEvent` でそのチャンクのブロックエンティティを数えて、チャンク 1 件として報告（壊れたチェストは次の報告で消える）。読み込まれっぱなしのチャンク（スポーン付近や拠点）のために、30 分ごとに読み込み中の全チャンクも数える。1 tick に最大 20 チャンクずつ分けて処理する |
| ラージチェスト | 片側ずつ `getBlockInventory()` で数える（`getInventory()` は両側を返すので二重になる） |
| バッグ | 10 分ごとに全バッグを数える（中身が変わったバッグだけでもよい）。消えたバッグは `report(bag, id, {})` |
| 二重数え | バッグのアイテム自体は Oracle の品目ではないので、バッグの中身はバッグ側だけで数える。シュルカーは中身だけ数え、箱自体は数えない |
| 古い値 | 集計では `updated_at_utc` が 30 日以内の行だけ合計する |
| 集計 | `schemaVersion: 4`。v3 の項目はそのまま。`itemHoldings: [{id, players, bags, containers, holders}]`。`holders` = 1 個以上持っている保有者の数（種類は問わない）。カタログ順、0 も出す |
| worker | 質問の `instructions` に `held_by_players`, `held_in_bags`, `held_in_containers`, `holders` を足す。質問文に「7 日の売買量に比べて大量に持たれていれば供給過多で安く、ほとんど持たれていなければ高くしてよい」を足す。`itemHoldings` が無ければ B-059 の質問のまま |
| 手早く数えさせる | ライブ用に op コマンド `/fuguholdings scan`（オンライン全員と読み込み中の全チャンクをその場で数える）を `fugu-holdings` に置く |

## 並列の分担（モジュールが重ならない）

最初に親が `ItemHoldingsService` のインターフェースだけ `fugu-core-api` に置く。その後 4 本を同時に動かす。

| レーン | モジュール | 中身 |
|--------|------------|------|
| A | `fugu-core-paper`、`fugu-core-plugin`（登録だけ） | マイグレーション、Core 実装、サービスの登録、集計 v4 |
| B | `fugu-bags` | バッグの数え上げと報告 |
| D | `fugu-economy-proposal-worker`、`distribution/live-test/lib/fake-jev.mjs` | 質問への保有量の追加 |
| E | 新モジュール `fugu-holdings`、`settings.gradle.kts`、`stage-prod-26.2.ps1` の StageNext 一覧 | プレイヤーとチェスト類の数え上げ、`/fuguholdings scan` |

各レーンは自分のモジュールの単体テストだけ回す。ライブテストは全レーンがそろってから親が 1 本ずつ流す。

## 手順

1. 親: B-059 をコミットし、インターフェースを置き、4 レーンに渡す
2. 各レーンが実装と単体テストを行う
   - A: 差し替えで古い行が消える、30 日、0 の品目、v3 の項目が変わらない
   - B: 報告の中身、消えたバッグの空報告、対象外の品目を無視
   - D: v4 の質問、v3 の質問が変わらない
   - E: シュルカー 1 段、バッグを数えない、ラージチェストを二重に数えない、対象外の品目を無視、1 tick 20 チャンクの分割
3. 親: まとめてビルドし、検証へステージ（`-StageNext -StageS10`）
4. ライブ
   - bot が骨を 64 個持ち、チェストに丸石を 64 個入れる
   - `/fuguholdings scan` を実行する
   - 集計の `itemHoldings` に、骨の `players >= 64` と丸石の `containers >= 64` が出ることを確かめる（品目は Oracle にあるものを使う）
   - 偽 Jev の質問に `held_by_players` と `held_in_containers` が入ることを確かめる
   - バッグも 1 つ確かめられれば確かめる
   - 設定はバイト一致で復元する
5. 本物の Jev を 1 回（診断 3 回目）。B-059 の診断 2 回目と並べる
6. 設計書の追記（集計 v4）、計画書 CLOSED、STATUS / ROUTE-VS-NOW

## 完了条件

- [ ] 手持ち・エンダー・シュルカー・チェスト類・バッグの数が集計 v4 に出る（ライブで手持ちとチェストを確認。バッグは単体テストかライブ）
- [ ] 表の中身が Core の外に出ていない（集計は合計だけ）
- [ ] 古い行の差し替え、30 日、二重数えなしがテストで固定
- [ ] Jev の質問に保有量が入る。v3 のときは B-059 の質問のまま
- [ ] TPS に目立つ影響がない（ライブ中の `spark` か tick 時間のログで確認）
- [ ] 本番未変更。キーの文字列がどこにも出ていない
- [ ] 設計書追記、計画書 CLOSED、STATUS 一致

## 実装チャットへの依頼文

```text
docs/batches/B-060-JEV-HOLDINGS.md の レーン <A|B|D|E> をやって。触るのは表のモジュールだけ。
ItemHoldingsService のインターフェースは fugu-core-api に置いてある。変えたいときは止まって報告。
単体テストは自分のモジュールだけ。ステージとライブは親がやる。本番には触らない。コミットしない。
```

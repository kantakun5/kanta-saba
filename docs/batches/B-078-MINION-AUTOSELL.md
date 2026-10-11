# B-078 — ミニオンの自動売却（I-070）

状態: **CLOSED**（2026-10-12。検証ライブ 2 回 PASS。本番未配備）

前提: S5 は seller なしで CLOSED。AxMinions 1.0.20 の seller は Vault へお金を出すので、`AxSellerDenyListener` が give / place を止めている。今回は seller を解禁せず、作業ミニオンがリンクしたチェストへ入れた品を、店の買取と同じ単価で Core の台帳へ売る。

## ゴール

1. オーナーがオンにしたミニオンの、リンクしたチェストの中身を、N 分ごと（既定 10）にまとめて売る
2. 単価は、いま `/shop sell` の「なんでも買取」が払う 1 個あたりの買取（Oracle × sell-bps、無ければ店の fallback。エンチャント加算も同じ式）
3. 代金はオーナーへ `postSourceRewardAsync`（理由 `minion_sell`）。操作 ID はバッチごとに 1 つで、再実行は台帳の冪等に乗る
4. 売値がない品、日次上限を超える分はチェストに残す
5. オンラインのオーナーには、バッチにつきチャット 1 行

## 非ゴール

- seller ミニオンの解禁、Vault / AxMinions の `EconomyIntegration` / `PricesIntegration` への登録
- AxMinions 内部フィールドへのリフレクション
- `fugu-server-shop` の編集（価格サービスは足さない）
- `fugu-jobs-bridge` の編集（seller の拒否はそのまま。seller は今も Vault で鋳造する）
- チェストが無く、地面に落ちたドロップの回収
- バッグのカタログ価格、ポーション、ガチャチケット、中身のあるコンテナ、ミニオン頭そのもの（店の特別価格は別クラスローダで読めない。間違った単価では売らない）
- ステージ、Paper 起動、ライブ実行、コミット、`docs/STATUS.md`

## ロックした判断

| 項目 | 判断 |
|------|------|
| フック | 公開 API のみ。`AxMinionsAPI.getINSTANCE().getMinions()`、`getLinkedInventory()` / `getLinkedChest()`、`getOwnerUUID()`、`getType().getName()`。`getInventory()` は呼ぶたびに空の 9 枠を作るだけで貯蔵ではない。`getStorage()` はレベル値（seller の倍率）で、アイテムの山ではない |
| 売る場所 | seller 以外のミニオンがリンクしたチェスト。同じチェストは 1 バッチで 1 回。先に見たオーナーのものとする |
| モジュール | 新規 `fugu-minion-bridge`（`FuguMinionBridge.jar`）。`settings.gradle.kts` に 1 行。`fugu-jobs-bridge` は触らない |
| 価格 | `FuguServerShop` の config（`buy-bps` / `sell-bps` / `currency-scale` / `oracle-fallback-minor` / `enchant-bonus-major-per-level`）と `PriceOracleService`。式は `ShopSpread` と同じ計算をこのモジュールに持つ。店プラグインが無い、scale が 0〜9 の外、ならそのバッチは売らない |
| 売らないもの | 計算した 1 個あたりが 0、バッグ PDC（`fugu:bag_instance`）、チケット（`fugu:gacha_ticket_rarity`）、極端ポーション（`fugupotions:kind`）、中身のあるコンテナ、ミニオン頭（`Keys.MINION_TYPE`） |
| 上限 | 店に売却の日次上限は無い。既定 5000 ふぐコイン/人/日（major。scale 2 なら 500000 minor）。区切りは Jobs と同じ東京 02:00。上限を超える分は残す。1 個が残り枠より高い枠も残す |
| オンオフ | AxMinions に公開の setData は無い。プレイヤー単位でこのプラグインが持つ。既定オフ。`/minionsell` |
| お金 | Vault は使わない。`CurrencyService.postSourceRewardAsync`。Core が ACTIVE のときだけチェストから出す |
| 二重取りしない順 | ① メインスレッドでチェストから減らす ② 減らした分の台帳操作 ID を `pending/` に書いてから flush ③ その ID で入金 ④ COMMITTED（再実行含む）のあと pending を消す。入金前に pending が書けなければ、その場でチェストへ戻し、入金しない。入金失敗や、pending を書いたあとのクラッシュでは戻さない。次の起動が同じ ID で入金する（冪等）。戻すと「品も残ってお金も出る」になる。pending の前にクラッシュすると、品は減ってお金は出ない（損失。二重取りではない） |
| チャット | オンのオーナーがオンラインなら 1 行。`この10分でミニオンが ○○ を売って +○○ ふぐコイン`。種類が複数なら「など」。タイマーで 0 件のときは黙る |
| 文言 | `MinionTexts` に集約 |

## 手順

1. この計画書を書く（STATUS は更新しない）
2. `fugu-minion-bridge` を実装し、単体テスト（スプレッド、上限で割る、東京 02:00、台帳の pending、オンオフの保存、文言）
3. `stage-prod-26.2.ps1` の `-StageNext` に jar を足す（ビルドタスク、`$nextJars`、外す一覧）。スクリプトは実行しない
4. ライブシナリオ `distribution/live-test/scenarios/minion-autosell.mjs` を書く。リンクはスニーク操作なのでボットでは置かない。RCON とボットのチャットで、オンオフ、seller 拒否、誰もオンでない `run` が何も売らないことだけ見る。実行しない
5. 親: ステージ、ライブ、計画書を CLOSED、STATUS / ROUTE-VS-NOW（I-070）

## 完了条件

- [ ] オンのミニオンのリンクチェストだけが、店と同じ単価で台帳に乗る
- [ ] 売値なしと日次上限の超過はチェストに残る
- [ ] クラッシュで「品も残ってお金も出る」にならない（上の順）
- [ ] seller の give / place は今までどおり拒否
- [ ] ライブは親が実行（このチャットでは実行しない）
- [ ] 本番未変更
- [x] 単体テストが成功（18、失敗 0）

## 実装メモ（2026-10-12）

作ったもの: `fugu-minion-bridge`（`FuguMinionBridge.jar`）。リンクチェストを公開 API で読み、店の config と `PriceOracleService` から `ShopSpread` と同じ単価を計算し、`postSourceRewardAsync`（`minion_sell`）する。seller の拒否はそのまま。`fugu-jobs-bridge` と `fugu-server-shop` は編集していない。

単体テスト 18、失敗 0（価格 7、計画 4、日界と間隔 2、文言 3、オンオフ保存 1、pending 1）。

ライブシナリオ `distribution/live-test/scenarios/minion-autosell.mjs` は書いたが実行していない。チェストのリンクはスニーク操作なので、ボットは置かず、オンオフと seller 拒否と、誰もオンでない `minionsell run` だけ見る。

ステージ・Paper・コミットはしていない。STATUS は更新していない。

## 実装チャットへの依頼文

`docs/batches/B-078-MINION-AUTOSELL.md` のゴール・非ゴール・ロックした判断だけを実装する。新モジュール `fugu-minion-bridge`。`fugu-server-shop` と `fugu-jobs-bridge` は編集しない。ステージ、Paper、ライブ、コミット、STATUS はしない。

## 結果

証拠: `20261012-021736-minion-autosell.json`、`20261012-021845-minion-autosell.json`（どちらも 6/6）。スクショなし。

手順: プラグイン有効、既定はオフ、オンしてからオフ、seller の give は拒否、オフのまま `run` は何も売らない。

数字: オフ表示は「今日 0.00 / 5000.00」。オンの文は「つないだチェストの中の売れる物は、自分で入れた物も売れます」。seller は `Fugu MVP: seller minion is disabled`。

飛ばしたこと: 置いたミニオン、リンクしたチェスト、実台帳への入金（リンクはスニーク操作）。

残: リンクチェストはプレイヤーが入れた売れる物も売る（オンにするときに警告を出す）。本番未配備。

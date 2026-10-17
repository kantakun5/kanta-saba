# B-081 — 値段表

状態: **CLOSED**（2026-10-18。検証ライブ `price-table` 2 回 PASS）

波: **第1波**（B-081〜B-087）。ステージ・ライブ・コミットは親が 1 本ずつ。

## 承認

2026-10-18、ユーザーが次を承認した。この承認が、もとの「数字が無いなら止める」「JEV は変えない」「`PriceOracleService` にメソッドを足さない」を上書きする。

## 値段表

基準は Oracle の major。店の買いは 120%（`buy-bps: 12000`）、売りは 80%（`sell-bps: 8000`）。変えない。

変更: `netherite_scrap` 400→2500、`diamond` 100→375、`blaze_rod` 40→250、`ender_pearl` 50→125、`slime_ball` 12→40。

追加: `elytra` 15000、`netherite_ingot` 10000、`mace` 8750、`heavy_core` 7500、`nether_star` 6250、`enchanted_golden_apple` 5000、`conduit` 4000、`netherite_upgrade_smithing_template` 3125、`ancient_debris` 2400、`trident` 1875、`wither_skeleton_skull` 1750、`heart_of_the_sea` 1250、`shulker_shell` 1000、`totem_of_undying` 625、`ghast_tear` 625、`echo_shard` 625、`sponge` 625、`wet_sponge` 625、`golden_apple` 250、`nautilus_shell` 250、`phantom_membrane` 250、`ender_eye` 250、`breeze_rod` 250、`dragon_breath` 125、`rabbit_foot` 40、`prismarine_crystals` 40、`prismarine_shard` 15、`honey_bottle` 15、`honeycomb` 10、`amethyst_shard` 10。

それ以外（原木、食料、鉄 10、金 25、エメラルド 80 など）は据え置き。表は 72 行。`seedOne` は `INSERT OR IGNORE` のままなので、保存済みの行は表で上書きされない。新しい行だけ入る。物価かごのアンカー `ender_pearl` は 50→125（新鮮なカタログの指数が 1.0 のままになる）。

## JEV

- 基準価格からの帯は無し。適用時の ±3% と、品目ごとの 24 時間クールダウンはそのまま。
- レアは、Oracle カタログの現在価格（表が初期値）が 1000 以上。7 日で取引 10 回かつ数量 64 以上のときだけ動く。所持だけの値下げはレアに掛けない。`shulker_shell`（1000）はレア、`totem_of_undying`（625）は普通。普通の品は今までどおり 3 回 / 16 個。CLI の `--min-trades` / `--min-qty` は普通の下限で、レアの下限はそれより下げない。
- AI が落ちたときのヒューリスティック（`ProposalDocument.fromAggregateSigned`）は残す。`itemFlows` があるときは同じ最低取引を満たさない品を飛ばす。1 件も無ければ `few-trades` で、ダイヤ 100 / 鉄 10 の代用品は作らない。`itemFlows` が無い古い集計は今までどおり代用品を使う。
- 信号はサーバー店、看板店、村人に加え、ミニオン自動売却。全部 `item_trade_log` に入り、集計はチャネルを足す。
- 確信度 0.45 と 1 日 12 品はそのまま。
- 起動時に全体を 1 回（今までの初回待ち）。取引があると品目を dirty にし、JEV 呼び出しの間隔は最短 10 分。dirty のうち、品目の 24 時間クールダウンが明けたものだけ送る。約 24 時間のタイマーは安全網として残す（ブートストラップ中は今までどおり 15 分）。`/fuguprice reset-to-table` の停止中は自動実行だけ止める。手動の `/fuguai` pull は止めない。
- リセットは `version` と `updated_epoch` を動かさない。24 時間クールダウンはやり直しにならない。止まるのは次の東京 02:00 まで。今が 02:00 より前なら今日の 02:00、以降なら翌日の 02:00。表に無い id は 0 件で、停止もしない。

## ゴール

1. 承認された値段が `PriceOracleCore` の初期表になる。保存済みの行は `/fuguprice reset-to-table` で表へ戻る
2. Oracle に見積もりが無い物は、サーバー店の売りとミニオンの自動売却で売れない
3. エンチャント上乗せはエンチャントごとに `round(45 * sqrt(レベル))`、合計して 1 個あたり 2000 まで
4. ミニオンの 1 日上限は既定で無し。売却は JEV と同じ取引ログに入る
5. 上の JEV の動き。単体テスト。ライブは親

## 非ゴール

- 看板店、`/trade`、オークション、株、仕事の報酬、原木の値段、バッグの値段のコード変更
- ミニオンの売り方（警告つきで自分の物も売れること）
- 買いのスプレッド（`buy-bps` / `sell-bps`）の変更
- 基準価格からの新しい帯
- 確信度 0.45 と 1 日 12 品の変更
- ステージ、ライブの実行、コミット、`docs/STATUS.md`
- `fugu-market`、`fugu-gacha`、`fugu-jobs-bridge`、`fugu-sign-shop`、`fugu-auction`、`fugu-command-hub`、`fugu-potions`、`fugu-crafting`、`fugu-soundboard`、`fugu-core-plugin`

## 触ったモジュール

- `fugu-core-api`（追加のみ: 表、リセット、dirty）
- `fugu-core-paper`（表、V12、取引ログの minion、dirty）
- `fugu-server-shop`（売り拒否、エンチャント、`/fuguprice`）
- `fugu-minion-bridge`（売り拒否、エンチャント、上限なし、取引ログ）
- `fugu-proposal-contract`（最低取引）
- `fugu-economy-proposal-worker`（レアとヒューリスティック）
- `fugu-proposal-bridge`（起動、dirty、24 時間の安全網）

コマンドは `fugu-core-plugin` がレーン外なので `FuguServerShop` の `/fuguprice`。権限は `fugu.servershop.admin`（既定 op）。op と `fugu.admin` も通す。

## 変えないもの

- 仕事の報酬、原木の値段、バッグの値段（バッグは自分の config 価格）
- 通貨 `fugu_coin`、scale 2
- 店の表示用 `oracle-fallback-minor`（売りには使わない）

## 結果

実装済み。検証ライブ `price-table` は 2026-10-18 に 2 回 PASS。

- ネザライトの欠片の保存価格は 2500。売りは +2000.00（200000 minor）。棒は「このアイテムは値段が決まっていないので売れません」で残高は動かない
- インペリング I のトライデントは +1545.00（エンチャント +45.00）
- ミニオンの石炭 1 個は `item_trade_log` channel `minion`、1.60。状態表示は「上限なし」

- 初期表 72 行。既存 DB 行は seed では上書きしない。`/fuguprice reset-to-table [--all|アイテム]` が保存価格を表で上書きし、次の東京 02:00 まで自動 JEV を止める。
- 店の売りとミニオン自動売却は、見積もりが無い物を買わない。店のメッセージは「このアイテムは値段が決まっていないので売れません」。
- エンチャントは店とミニオンで同じ式。旧「レベル合計×20」（`enchant-bonus-major-per-level`）は読まない。
- ミニオン `daily-cap-coins: 0` は上限なし。1 個が 5000 を超えても、上限が 0 なら拒まない。売却は `item_trade_log` の channel `minion`（V12 で CHECK を付け替え）。
- JEV は起動時の全体、取引後の dirty（最短 10 分、24 時間クールダウン明けだけ）、約 24 時間の安全網。停止中は自動だけスキップする。

設定:

| キー | 既定 | 場所 |
|------|------|------|
| `enchant-bonus-base` | 45 | 店 config。ミニオンは店から読む |
| `enchant-bonus-cap-major` | 2000 | 同上。1 個あたりの major 上限 |
| `enchant-bonus-major-per-level` | 廃止 | 読まない |
| `oracle-fallback-minor` | 100 | 表示だけ。売りには使わない |
| `daily-cap-coins` | 0 | ミニオン。0 は上限なし |
| `jev-min-gap-millis` | 600000 | proposal-bridge。自動 JEV の最短間隔 |
| `jev-poll-ticks` | 1200 | dirty を見る間隔（約 1 分） |
| `schedule-interval-ticks` | 1728000 | 安全網（約 24 時間）。ブートストラップ中は 15 分 |

テスト（2026-10-18、このレーンだけ。成功）: `fugu-core-api`、`fugu-core-paper`、`fugu-server-shop`、`fugu-minion-bridge`、`fugu-proposal-contract`、`fugu-economy-proposal-worker`、`fugu-proposal-bridge`。`fugu-core-plugin` は走らせていない。`fugu-command-hub` は未編集。物価かごの単体テストは Core の表を呼ばず、config の `ender_pearl` fallback は既に 125。`PriceBasketReportTest` の「動いたあと」の見本だけエンドパール 50 のまま（Core とは独立）。ライブ用 `JevClientTest.seedAggregate` の 5 品だけ新しい表に合わせた。新品目 30 はライブ呼び出しに足していない。

親の判断は不要。コマンドの置き場所、レアの判定（カタログの現在価格）、24 時間タイマーを安全網に残したこと、リセットが品目クールダウンをやり直さないことは上に書いた。

## ライブシナリオ

親が検証で 1 本。シナリオは `distribution/live-test/scenarios/price-table.mjs`。2026-10-18 に 2 回 PASS。

1. ネザライトの欠片を 1 個、サーバー店で売る。買取は 2000（表 2500 の 80%）
2. 表に無いブロックを売る。売れず、コインは増えない。チャットは「このアイテムは値段が決まっていないので売れません」
3. エンチャント付きを 1 個売る。上乗せはエンチャントごとに `round(45 * sqrt(レベル))`、合計 2000 まで
4. op で `/fuguprice reset-to-table --all`。保存価格が表に戻り、自動の値段調整は次の東京 02:00 まで止まる

## 完了条件

- [x] 承認済みの数字だけが入っている
- [x] 値段の無い物は店とミニオンで売れない
- [x] 上の単体テストが成功する
- [x] ライブシナリオ `price-table` が 2026-10-18 に 2 回 PASS
- [x] 親がライブ後に CLOSED にした
- [x] STATUS は第1波完了を指す

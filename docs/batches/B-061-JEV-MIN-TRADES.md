# B — 取引が少ない品目は機械的に据え置く

状態: **実装中**（2026-10-10 ユーザー選択）  
前提: [B-060-JEV-HOLDINGS.md](B-060-JEV-HOLDINGS.md) の「気づき」 / 設計: [plans/05-ECONOMY-GOVERNOR.md](../../plans/05-ECONOMY-GOVERNOR.md)

## なぜ

診断 3 で、7 日に 3 個しか買われていない石炭が +0.48% の提案に残った。質問文の「取引が少なければ据え置き」は Jev に十分効かない。数個の売買で値段が動かないよう、worker 側で決まった規則で切る。

## ゴール

`JevAssembly` に、Jev の答えの後で掛ける下限を足す。

| 条件 | 扱い |
|------|------|
| `trades_7d >= 3` かつ `buy_qty_7d + sell_qty_7d >= 16` | 今までどおり（Jev の答えを使う） |
| 上を満たさず、変化が値下げで、保有の合計（players + bags + containers）が 256 以上、かつ `holders >= 2` | 値下げだけ許す。幅は −1% までに丸める |
| それ以外 | 据え置き。診断の理由は `few_trades` |

- 数値は worker の引数で変えられる: `--min-trades 3`、`--min-qty 16`、`--heavy-held 256`、`--heavy-holders 2`、`--heavy-cut-max 1.0`
- `itemFlows` が無い集計（v2）では下限を掛けない（今の動きのまま）
- `itemHoldings` が無い集計（v3）では、保有の例外は使わない

## 非ゴール

- 質問文、7 段階、確信度の式、0.25% / 0.45 / 0.75 のしきい値
- Core、集計、署名と検証、±3%、クールダウン
- 本物の Jev の呼び出し（単体テストだけ。必要なら親が後で 1 回）

## 手順

1. `JevAssembly` に下限と `few_trades` 理由を足す。診断の出力にも出す
2. 単体テスト: 石炭（3 回 3 個）は据え置き、骨（3 回 192 個）は通る、取引 0 で大量保有の値下げは −1% まで、値上げは据え置き、v2 / v3 の扱い、引数の上書き
3. `:fugu-economy-proposal-worker:test :fugu-proposal-contract:test`
4. 親: 診断 3 の集計（`jev-diagnose-3-aggregate.json`）で偽の答えを流すか、保存済みの答えで組み立て直して、石炭が `few_trades` になることを確かめる
5. 設計書の追記、計画書 CLOSED、STATUS

## 完了条件

- [ ] 規則が単体テストで固定され、v2 / v3 の動きが変わらない
- [ ] 診断の出力に `few_trades` が出る
- [ ] 設計書追記、計画書 CLOSED、STATUS 一致

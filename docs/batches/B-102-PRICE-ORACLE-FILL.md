# B-102 — 価格オラクルを全アイテムに埋める

状態: **CLOSED**（2026-10-24。検証DB 1,435行、看板ORACLE店の価格表示を実クライアントで確認。村人取引は同じオラクル経由で未確認・任意）  
親: B-100（本番前の総点検）。ユーザー判断: 2026-10-24「オラクルを埋める」。  
本番DBは触らない。検証DBへの反映も、ドラフトをユーザーが確認してから。

## 目的

`price_oracle_catalog` は現在 **72件** しかなく、看板ORACLE店・村人取引で価格表にないアイテムが `oracle-fallback-minor: 100`（1コイン）になる。  
**入手可能な全アイテムに正の基準価格**を入れ、1コイン搾取の穴を塞ぐ。

## 非ゴール

- Jev の自動価格提案・dual approval・apply FSM（既存の B-0xx / D-022）
- 本番 `26.2 - コピー` の DB 更新（B-092 で行う）
- プレイヤー DB、`playerdata`、`bags.yml` のコピー・上書き
- 価格の完全なバランス調整。まず「全アイテムに説明可能な初期値」を作る

## 方針

1. **レシピから作れる物**は、材料の最安値 × 労働係数（初期値 1.2）で計算する
2. **採掘・ドロップ・構造物などレシピがない物**は、既存の72件 + カテゴリ別の手動テーブルで埋める
3. 既存の72件は**上書きしない**（`INSERT OR IGNORE`、version 0）
4. 出力はまず **CSV**（`distribution/prices/oracle-base.csv`）。DBには入れない
5. 異常値（高すぎ/安すぎ/0以下/未カバー）をレビューしてから、検証DBへシード

## 生成方法

- サーバーjar `26.2/versions/26.2/paper-26.2.jar` から読む（オフライン）
  - `data/minecraft/recipe/*.json`（約1,585件）
  - `data/minecraft/tags/item/*.json`
  - `assets/minecraft/lang/en_us.json`（item/block の一覧）
- 既存の `PriceOracleCore.BASE_TABLE` を Python で読み、基礎価格にする
- 基礎価格を追加（原木、原鉱石、作物、モブドロップ、染料、 etc.）
- レシピ:
  - shaped / shapeless / smelting / blasting / smoking / campfire / stonecutting / smithing
  - 材料はタグなら**最安の具材**を使う
  - 出力数で割る
  - 労働係数 1.2、最小 0.1、小数2桁
  - 同じアイテムに複数レシピがあれば**最安**を採用
- レシピなし:
  - スポーンエッグ 500、音楽ディスク 1,000、防具模様 250、陶器の欠片 100、ポーション 100、エンチャント本 500、 etc.
  - ブロック系は素材ファミリ（石/深層岩/ネザー/エンド/木材/羊毛/コンクリート）で段階付け
- 出力列: `target_id,price,source,note`
  - `source`: `existing`, `crafted`, `manual`, `category`
- 自己チェック:
  - 全 `item.minecraft.*` + 主要 `block.minecraft.*` が正の価格
  - 0以下・NaNなし
  - 既存72件の価格が変わっていない

## 反映方法（レビュー後）

- `PriceOracleCore` に **CSVリソースのシード**を追加する
  - `src/main/resources/prices/oracle-base.csv` を読み、`INSERT OR IGNORE`
  - `version=0`, `updated_by=seed-b102`
  - 既存行は触らない
- 検証サーバーで `/fuguprice` 系の確認、看板ORACLE店と村人取引を実クライアントで確認
- 本番は B-092 で同じ jar / 同じ CSV を使う

## 結果（2026-10-24）

- `distribution/tools/generate-oracle-prices.py` を作成。サーバーjarのレシピ1,585件、itemタグ、クライアントのitemモデル、ガチャの `item-pool.txt`（1,434件）から生成
- `distribution/prices/oracle-base.csv`: **1,434件**、`existing:72 / crafted:649 / manual:144 / category:569`
- 既存72件は価格を変更していない（`minecraft:nether_quartz` → `minecraft:quartz` のID誤りだけ修正）
- 主な修正: `obsidian` / `gold_nugget` / `milk_bucket` などを基礎価格に追加し、beacon・enchanting table・ender chest・cake がレシピから計算できるように
- `fugu-core-paper/src/main/resources/prices/oracle-base.csv` に同梱し、`PriceOracleCore.ensureSeedCatalog` が `INSERT OR IGNORE` でシード
- 検証DB: **1,435行**（既存72 + 新規1,363 + 旧 `nether_quartz` 1）。`minecraft:quartz=6.0`、`grass_block=2.0`、`beacon=7525.2`、`diamond=375.0`（version 2 の既存値を維持）
- バックアップ: `docs/audits/price-oracle-before-b102.csv`（シード前の72行）
- 残り: 看板ORACLE店は実クライアントで確認済み（2026-10-24、`/fugushop create oracle 販売`）。村人取引は同じオラクル経由で未確認・任意。`/fuguai prices` の一覧は1,435行でチャット向けではない

## 完了条件

- [x] `distribution/prices/oracle-base.csv` が全アイテムをカバー
- [x] 既存72件の価格が変わっていない
- [x] 上位/下位/未カバーのレビュー済み
- [x] 検証DBにシードし、`price_oracle_catalog` の件数が全アイテム相当
- [x] 看板ORACLE店で未収録アイテムが1コインにならない（実クライアント）
- [ ] 村人取引がオラクル価格を使う（同じオラクル経由。実クライアント確認は任意）
- [x] テスト成功、本番・秘密・プレイヤーDB未変更

# B — 極端ポーションを /shop と醸造台で手に入れる（I-060 の配布）

状態: **CLOSED**（2026-10-11。検証ライブ `potion-shop` 2 連続 9/9。本番未配備）  
前提: [B-063](B-063-EXTREME-POTIONS.md) / [B-064](B-064-FOV-POTIONS.md) CLOSED（13 種、入手は `/fugupotion give` だけ）。設計 D-052「MVP は command 付与、レシピは後付け」  
ユーザー判断（2026-10-11）: **/shop で売る ＋ 醸造台のレシピ**。値段と材料は親が決め、設定で変えられるようにする。

## ゴール

1. `/shop` に「ポーション」の分類を足し、13 種を **買うだけ**（売れない）で並べる
2. 醸造台で、**奇妙なポーション＋材料 1 つ**から 13 種を作れる
3. 値段・材料・有効無効は `FuguPotions` の `config.yml` で変えられる

## 非ゴール

- ガチャの景品（今回は選ばれていない）
- スプラッシュ・残留ポーション、矢
- Oracle / Jev の価格管理に乗せること（固定価格）
- 本番配備

## ロックした判断

| 項目 | 判断 |
|------|------|
| アイテムを渡す口 | `fugu-potions` が Bukkit サービス `PotionItemService`（`create(String kindId, int amount)`、`kinds()`、`isFuguPotion(ItemStack)`）を登録する。`fugu-server-shop` は既存の `TicketSoftDep` / `BagSoftDep` と同じ形の soft-dep で使い、`FuguPotions` が無ければ分類ごと出さない |
| 値段（コイン、買うだけ） | amplify 300、dealt_up 250、low_gravity 150、grow 150、shrink 150、food_double 150、fov_wide 120、fov_narrow 80、high_gravity 80、taken_up 60、food_half 60、poop_smell 50、poop_slip 50。`/shop` の売値（80%）は付けない |
| 醸造の材料（奇妙なポーション＋） | amplify ← `amethyst_shard`、low_gravity ← `feather`、high_gravity ← `iron_ingot`、shrink ← `brown_mushroom`、grow ← `red_mushroom`、dealt_up ← `flint`、taken_up ← `bone`、food_double ← `bread`、food_half ← `rotten_flesh`、poop_smell ← `cocoa_beans`、poop_slip ← `slime_ball`、fov_wide ← `ender_eye`、fov_narrow ← `spyglass` |
| バニラとの衝突 | 上の材料は、バニラで奇妙なポーションに使わないものから選んだ。Paper の `PotionMix`（`PotionBrewer.addPotionMix`）で登録し、入力は「奇妙なポーション」に限る。**Fugu のポーションに火薬・竜の息・レッドストーン・グロウストーン・発酵したクモの目を入れても変化しない**（バニラの混ぜ物で別物にならない） |
| 醸造で作ったもの | `/fugupotion give` と同じアイテム（PDC の種類 id）。見分けはしない |
| 文言 | 分類名・説明は `docs/design/POTIONS-COPY.md` に追記（デザイン担当）。コードは文言を 1 か所に集める |

## 並列の分担

| レーン | モジュール | 担当 |
|--------|------------|------|
| P1 | `fugu-potions`（サービス、醸造、config）と `fugu-server-shop`（分類と soft-dep） | 実装（Grok 4.7） |
| D | `docs/design/POTIONS-COPY.md` の「ショップと醸造」節 | デザイン（Haiku 5.5、B-067〜B-069 の文言と同じ担当） |

B-067（税）は `fugu-sign-shop` を触るが `fugu-server-shop` は触らない。重ならない。

## 手順

1. P1: サービス、醸造、`/shop` の分類。単体テスト（値段表、材料表、バニラの混ぜ物を拒む判定、サービスが無いときに分類を出さない）
2. 親: ステージ、ライブ（新シナリオ `potion-shop`: bot がコインで 1 本買う → 所持金が値段ぶん減りポーションが 1 本増える／売れない。醸造台に奇妙なポーションと材料を入れて醸造 → Fugu のポーションになる／火薬を入れても変わらない）。スクショ
3. 計画書 CLOSED、STATUS / ROUTE-VS-NOW（I-060）、進捗を Discord へ

## 完了条件

- [x] 13 種が `/shop` で買え、売れない
- [x] 13 種が醸造でき、バニラの混ぜ物で変化しない
- [x] 値段・材料が config で変えられる
- [x] 本番未変更

## 結果（2026-10-11）

**作ったもの**: `fugu-potions` に店と醸造。`PotionItemService`（Bukkit サービス）、`PotionCatalog`（`config.yml` の値段・材料・有効）、`PotionOffers`、`PotionBrews` / `PotionBrewRules` / `PotionBrewListener`。`fugu-server-shop` は `PotionSoftDep` と `ShopPotionRules` で分類「ポーション」（買うだけ。`FuguPotions` が無ければ分類ごと出さない）。

単体テスト（失敗 0）: `fugu-potions` 21（PotionOfferTest 6、PotionLogicTest 14、PotionTextsTest 1）、`fugu-server-shop` 19（ShopPotionRulesTest 6、ほかは既存）。

**ライブ**（`20261011-150347-potion-shop.json` と `20261011-150920-potion-shop.json`、どちらも 9/9 PASS）:

| 確認 | 結果 |
|------|------|
| 分類 | 13 種が並ぶ。low_gravity を 1 本買って −150.00 |
| 売却 | 断られ、所持金はそのまま |
| 醸造 | 羽で low_gravity になる。火薬を入れても変わらない |
| 飲用 | gravity 0.08 → 0.04 |

スクショ: 各 run の `-shots/01-ポーション分類.png`、`02-醸造結果.png`、`03-飲用後.png`。

**見ていないこと**: ライブで買った・醸造したのは low_gravity の 1 種。残り 12 種は一覧の 13 枠と単体テスト。config を変えた状態のライブは無い（既定値のまま）。

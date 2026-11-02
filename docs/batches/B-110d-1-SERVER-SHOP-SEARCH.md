# B-110d-1 サーバーショップ検索・数量・内訳

状態: **CLOSED（2026-11-02）**  
親: [B-110d](B-110c-SHOP-DEPTH.md) の前半。看板店は [B-110d-2] に分離。  
目的: サーバーショップを「探して、数量を指定して、価格の内訳が分かる」形にする。

---

## 1. ゴール

1. **検索**
   - `/shop search <語>` で Material 名・日本語名・カテゴリ名から探せる。
   - 検索結果を既存GUIで表示し、そのまま購入/売却できる。
2. **数量指定**
   - `/shop buy <item> <qty>` / `/shop sell <item> <qty>`。
   - GUIは既存の左1 / Shift16を維持。
3. **価格内訳**
   - 商品loreに `Oracle → 買値（×1.20） / 売値（×0.80）` を出す。
4. **カテゴリ追加**
   - `config.yml` の `categories` に redstone / nether / end を追加。
   - 既存の設定追加だけで増やせる形を維持。

## 2. 非ゴール

- 看板店の公開一覧・売り切れ通知（B-110d-2）。
- 新しいアイコン・画面の作り込み（デザイン）。
- オークション、動的価格、Jobs納品。
- 本番配備、playit、秘密、プレイヤーDB。

## 3. ロックした判断

| 項目 | 値 |
|---|---|
| 検索対象 | Material名、日本語alias、カテゴリ名 |
| 検索結果 | 既存の商品リストGUI。モード切替で売却も可 |
| 数量コマンド | 1〜2304（36×64） |
| 価格内訳 | Oracle単価、買値、売値、倍率 |
| 売却 | Oracle価格がある品のみ |
| カテゴリ追加 | redstone / nether / end（仮） |
| 日本語alias | コード内の既定表。configで追加可能にする |

## 4. 実装

1. `ShopSearch`：検索、Material解決、日本語alias。
2. `ShopPricing`：`buyBps` / `sellBps` の公開。
3. `ShopGui`：`View.SEARCH`、検索結果、価格内訳、ページ。
4. `ShopCommand`：`search` / `buy` / `sell`、タブ補完。
5. `ShopPurchaseService`：コマンド用の購入/売却。既存の決済・ログ・返却を使う。
6. `config.yml`：カテゴリ追加。
7. 単体テスト、ライブ2回連続PASS。
8. docs / STATUS / NEXT-CONTEXT 更新。

## 5. 検証

- 単体
  - `ShopSearch`: Material名、日本語alias、カテゴリ名、存在しない語。
  - `ShopSpread`: 既存の買値/売値テストを維持。
- ライブ
  - `/shop search ダイヤ` でダイヤが出る。
  - `/shop search 鉱石` で鉱石カテゴリの品が出る。
  - `/shop buy diamond 3` で3個購入、残高が3×買値減る。
  - `/shop sell diamond 2` で2個売却、残高が2×売値増える。
  - 商品loreに「内訳」「Oracle」「買値」「売値」が出る。
  - 存在しない語で0件表示。
  - 2回連続PASS。
- 本番、playit、秘密、プレイヤーDBは触らない。

## 7. 実装結果（2026-11-02）

- `ShopSearch`：Material名、日本語alias、カテゴリ名の検索。`/shop buy|sell` のMaterial解決。
- `ShopCommand`：`/shop search <語>`、`/shop buy|sell <item> [qty]`、タブ補完。
- `ShopGui`：検索結果ビュー、ページ、0件表示、価格内訳lore。
- `ShopPurchaseService`：コマンド用の購入/売却。既存のSINK/SOURCE決済、取引ログ、失敗時の返却を再利用。
- 売却はOracle価格がある品のみ（フォールバック価格では買い取らない）。
- 数量は1〜2304。
- `config.yml` に `redstone` / `nether` / `end` カテゴリを追加。
- 既存設定の `NETHER_QUARTZ` は `Material` に存在しないため `QUARTZ` に修正（今まで鉱石カテゴリで抜けていた）。
- 文言は仮。デザイン待ち。

## 8. 検証結果（2026-11-02）

- `:fugu-server-shop:test` **PASS**。
  - `ShopSearchTest`: 日本語alias、Material名、カテゴリ名、0件、Material解決。
  - 既存の `ShopSpread` / `ShopBuyback` / `ShopPotionRules` / `ShopTradeLogDecision` も維持。
- `server-shop-search` **2回連続PASS**。
  - `distribution/spikes/evidence/live-test/20261102-152223-server-shop-search.json`
  - `distribution/spikes/evidence/live-test/20261102-152434-server-shop-search.json`
- 実測:
  - `/shop search ダイヤ` でダイヤ1件。loreに「内訳」「Oracle」「買値」「売値」。
  - `/shop search 鉱石` で11品。
  - `/shop buy diamond 3` で **1,350.00** コイン消費、ダイヤ3個。
  - `/shop sell diamond 2` で **600.00** コイン獲得、ダイヤ2個減。
  - `/shop search 存在しない` で0件。
- 本番、playit、秘密、プレイヤーDBは未変更。

## 9. 完了条件

- [x] `/shop search` で Material名・日本語名・カテゴリ名から探せる。
- [x] `/shop buy|sell <item> <qty>` が動く。
- [x] 商品loreに価格内訳が出る。
- [x] カテゴリを設定で追加できる（redstone / nether / end を追加）。
- [x] 単体テスト・ライブ2回PASS。
- [x] 本番、playit、秘密、プレイヤーDBを触っていない。

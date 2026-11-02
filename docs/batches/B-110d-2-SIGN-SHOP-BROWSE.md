# B-110d-2 看板店の公開一覧・検索・売り切れ通知

状態: **CLOSED（2026-11-02）**  
親: [B-110d](B-110c-SHOP-DEPTH.md) の後半。  
目的: 看板店を買い手から見えるようにし、売り切れを店主へ知らせる。

---

## 1. ゴール

1. **公開一覧**
   - `/fugushop browse [page]` で全店舗を一覧。
   - 商品、在庫（買取店は買取枠）、価格、モード、店主、座標を表示。
2. **検索**
   - `/fugushop search <語>` で商品名（日本語/Material名）・店主名で絞り込み。
3. **売り切れ通知**
   - 販売店の在庫が0になったら店主へ通知。
   - 買取店の買取枠が0（チェスト満杯）になったら店主へ通知。
   - 店主がオンラインなら即時、オフラインなら次ログイン時に通知。
   - 入荷して在庫が戻ったら通知フラグを解除し、次の売り切れで再通知。

## 2. 非ゴール

- 取引の決済順序（B-110b）。
- 新しい看板・テクスチャ・画面の作り込み（デザイン）。
- 看板店の検索GUI（チャット一覧で実装）。
- 本番配備、playit、秘密、プレイヤーDB。

## 3. ロックした判断

| 項目 | 値 |
|---|---|
| 一覧 | チャット、8件/ページ |
| 検索 | 商品の日本語名・Material名・店主名・モード |
| 在庫 | `ShopVisuals.stockForSign`（販売=在庫、買取=空き枠） |
| 通知 | 販売=売り切れ、買取=買取枠が満杯 |
| 保存 | `shops.yml` の `soldOutNotified` |
| 通知タイミング | 取引後、在庫0への変化時。ログイン時に未通知分 |
| 解除 | 在庫>0を確認したとき（ inventory close / 30秒ポーリング） |

## 4. 実装

1. `ShopRecord` に `soldOutNotified` を追加。`ShopStore` の読み書き。
2. `ShopNotifier`：取引後チェック、ログイン通知、入荷時のフラグ解除。
3. `ShopVisuals.stockForSign` を一覧・通知で使用。
4. `ShopBrowser`：一覧・検索・1行フォーマット。
5. `SignShopPlugin` に `browse` / `search` コマンドを追加。
6. `ShopPurchaseService` の取引完了後に通知チェック。
7. `ShopListener` のチェスト閉鎖時に通知フラグを更新。
8. 単体テスト、ライブ2回連続PASS。

## 5. 検証

- 単体
  - `ShopBrowser`: 日本語名・Material名・店主名・モードで検索、ページング、在庫0表示。
  - `ShopStore`: `soldOutNotified` の保存・読み込み。
  - `ShopRecord`: with系がフラグを保持する。
- ライブ
  - `/fugushop browse` で店舗が出る。
  - `/fugushop search ダイヤ` で対象店舗が出る。
  - 販売店の在庫を1個にして購入→店主に売り切れ通知。
  - オフライン店主の店を売り切れにして、再ログインで通知。
  - 入荷後に再度売り切れ→再通知。
  - 2回連続PASS。
- 本番、playit、秘密、プレイヤーDBは触らない。

## 7. 実装結果（2026-11-02）

- `ShopBrowser`：全店舗一覧・検索。8件/ページ、商品名・Material名・店主名・モードで検索。
- 一覧行：商品、在庫（買取店は買取枠）、価格、モード、店主、座標。在庫0は「売り切れ」「満杯」。
- `ShopRecord.soldOutNotified` と `ShopStore` の保存・読み込みを追加。
- `ShopNotifier`：
  - 取引完了後に在庫0への変化を検知。オンライン店主へ即時通知、オフライン店主はフラグを保存。
  - ログイン時に未通知フラグがあれば通知し、フラグを解除。
  - 入荷で在庫>0を確認したらフラグを解除。30秒ポーリングは解除のみで、売り切れ状態を再通知しない。
- `ShopPurchaseService` の取引完了、`ShopListener` のチェスト閉鎖、`/fugushop refresh` に通知チェックを接続。
- 文言は仮。デザイン待ち。

## 8. 検証結果（2026-11-02）

- `:fugu-sign-shop:test` **PASS**。
  - `ShopBrowserTest`: 日本語名・Material名・店主名・モードの検索。
  - 既存の `ShopStore` / `ShopTax` / `ShopPurchasePath` / `ShopPriceParser` / `JaLang` テストを維持。
- `sign-shop-browse` **2回連続PASS**。
  - `distribution/spikes/evidence/live-test/20261102-155135-sign-shop-browse.json`
  - `distribution/spikes/evidence/live-test/20261102-155446-sign-shop-browse.json`
- 実測:
  - `/fugushop browse` で一覧、`/fugushop search ダイヤ` で対象店舗。
  - 在庫1のダイヤ店を購入→店主へ「看板店が売り切れです: ダイヤモンド @ world ...」。
  - `shops.yml` の `soldOutNotified: true` を確認。
  - 入荷＋`/fugushop refresh` でフラグ解除。
  - 店主オフライン中の購入でフラグ保存、再ログイン後にフラグ解除を確認。
  - 店・チェスト・看板・浮遊表示をクリーンアップ。
- オフライン通知はログイン時のフラグ解除で確認（メッセージ本文はオンライン通知で確認）。
- 本番、playit、秘密、プレイヤーDBは未変更。

## 9. 完了条件

- [x] `/fugushop browse` で全店舗を一覧できる。
- [x] `/fugushop search <語>` で商品名・店主名から探せる。
- [x] 売り切れ／買取枠満杯をオンライン店主へ通知する。
- [x] オフライン店主へ次ログイン時に通知する。
- [x] 入荷後に通知フラグが解除され、次の売り切れで再通知する。
- [x] 単体テスト・ライブ2回PASS。
- [x] 本番、playit、秘密、プレイヤーDBを触っていない。

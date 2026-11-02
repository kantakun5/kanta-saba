# B-110b 店取引の整合性（必須）

状態: **CLOSED**（2026-11-02）  
親: [B-110](B-110-HUNT-GATE.md) から分割。深さは [B-110c](B-110c-SHOP-DEPTH.md)。  
目的: 村人・看板店の取引で、決済失敗時にアイテムやコインが増減する穴を塞ぐ。

---

## 1. ゴール

1. **決済とアイテム移動の順序を統一する。**
   - アイテムは `capture`（決済確定）より前に相手へ渡さない。
   - 失敗時は、アイテム・hold・税を1つの補償処理で戻す。
2. **`shops.yml` を壊さない。**
   - アトミック保存、`.bak`、load失敗時のread-only化。
   - 空の状態で既存ファイルを上書きしない。
3. **二重操作を防ぐ。**
   - `inFlight` を非同期コールバック完了まで保持する。
   - 予約（reserve）後に在庫・空きを再確認する。

## 2. 非ゴール

- 村人の買取タブ、サーバーショップの検索、看板店の公開一覧（[B-110c](B-110c-SHOP-DEPTH.md)）。
- デザイン（見た目、`docs/design/`、素材）。
- Hunt（B-110）、B-111、B-092本番配備。
- 価格・税率・上限の変更。

## 3. 監査で確定した穴

| # | 場所 | いまの挙動 | 事故 |
|---|---|---|---|
| 1 | `VillagerPurchaseService.settle` 351〜381行 | アイテム付与 → `captureHoldAsync` | capture失敗でアイテムだけ取得。hold残留 |
| 2 | `ShopPurchaseService.capture` 452〜464行 | `reserveItem` で先に移動。capture失敗時に何も戻さない | 買い手は商品取得、売り手は無一文 |
| 3 | `ShopStore.load/save` 37〜95行 | 直接 `yaml.save(file)`。load失敗時は空マップ | 次の保存で全店舗消失 |
| 4 | `ShopPurchaseService.afterNetHeld` | hold後に税を先にroute | capture失敗時に税だけ取られる |

## 4. ロックした判断

| 項目 | 判断 |
|---|---|
| コミットポイント | `captureHoldAsync` の成功。これより前にアイテムを相手へ渡さない |
| 予約 | 源泉（チェスト／プレイヤー）からメモリへ移す。相手へは渡さない |
| capture失敗 | 予約を源泉へ戻す → holdをrelease → 税は未実行（または返金） |
| deliver失敗 | capture済みなので取引成立。郵便（`item_b64`）または足元ドロップで補償 |
| 税 | capture・deliverの後にroute。失敗はログ＋再試行キュー。取引は巻き戻さない |
| `inFlight` | コールバック完了まで保持。早期returnでは必ず解除 |
| `shops.yml` | tmp → `.bak` → atomic move。load失敗はread-only。空上書き禁止 |
| 本番 | 触らない。検証サーバーのみ |

## 5. 手順

### 5.1 村人（`fugu-villager-bridge`）

1. `settle` を「検証 → 予約 → capture → 付与」に並べ替える。
2. バーターは capture 前に `give` をプレイヤーから予約（取り出し）する。
3. capture成功後に結果を付与。入り切らない分は郵便、郵便不可なら足元ドロップ。
4. capture失敗時は `give` を返却し、holdをreleaseする。
5. `settleItemOnly`（コイン0）も、結果が入らない場合に `give` を戻す。
6. `inFlight` をコールバック完了まで保持する。

### 5.2 看板店（`fugu-sign-shop`）

1. `reserveItem` を「取り出すだけ」に変え、`Reserved` を返す。
2. `afterNetHeld` の順序を「hold → reserve → capture → deliver → tax → finish」にする。
3. capture失敗時は `returnReserved` → `release` → メッセージ。
4. deliver失敗時は郵便／ドロップで補償し、取引は成立させる。
5. 税は capture・deliver 後にroute。失敗時はログに残し、取引は巻き戻さない。
6. `inFlight` を税コールバックまで保持する。

### 5.3 `shops.yml`（`fugu-sign-shop`）

1. `save()` を `shops.yml.tmp` 書き込み → 既存を `.bak` へコピー → atomic move に変更。
2. `save()` は `boolean` を返す。
3. `load()` はローカルマップに読んでから差し替える。失敗時は `.bak` を試す。
4. 両方失敗なら `readOnly=true`。`put/remove` は変更をロールバックして `false`。
5. `put/remove` の呼び出し側（`SignShopPlugin`）で失敗を表示する。
6. 既存ファイルがある状態で空マップを保存しない。

### 5.4 テスト

- `ShopStoreTest`
  - 保存 → `.bak` ができる。
  - 破損YAML → `.bak` から復旧。
  - 破損＋`.bak`なし → read-only、`put` が `false`、元ファイルを上書きしない。
- `ShopTaxTest` / `ShopPurchasePathTest` の回帰。
- 村人の価格・バーター計算テストの回帰。
- ライブ（検証サーバー、2ボット）
  - 村人: 購入・バーター・売り切れ。
  - 看板店: 販売・買取・税。
  - 失敗注入が可能なら、capture失敗でアイテムとコインが戻ることを確認。

## 5.5 実装結果（2026-11-02）

- `fugu-contracts` に `SettlementGuard` を追加。
  - `reserved → captured → delivered` の順序を強制。
  - capture前のdeliver、deliver後のcompensateを例外にする。
  - `SettlementGuardTest` 5件PASS。
- 村人（`VillagerPurchaseService`）
  - バーター材料をcapture前に予約し、結果はcapture成功後に付与。
  - capture失敗時は材料を返却し、holdをrelease。
  - `settleItemOnly` も同じ順序に統一。
  - `inFlight` をコールバック完了まで保持。
- 看板店（`ShopPurchaseService`）
  - `reserveItem` は取り出すだけで、`Reserved` を返す。
  - `hold → reserve → capture → deliver → tax → finish` に変更。
  - capture失敗時は `returnReserved` → `release`。
  - チェスト満杯時は売り手に戻さず、店の前にドロップ（二重取り防止）。
  - 税はdeliver後にroute。失敗はログのみで取引は巻き戻さない。
- `shops.yml`
  - `ShopYamlFile` に tmp → `.bak` → atomic move を分離。
  - `ShopStore` はloadをローカルマップで行い、失敗時は `.bak` → read-only。
  - 0バイトファイルと `shops:` 非セクションを破損扱い。
  - 破損した本体は `shops.yml.corrupt-<timestamp>` に退避。
  - `put/remove` は保存失敗時にメモリをロールバックして `false`。
  - `ShopStoreTest` 5件、`ShopYamlFileTest` 1件PASS。
- 既知の制限
  - reserve後・capture前にサーバーが落ちると、メモリ上の予約アイテムは失われる（永続ジャーナルはB-110c以降）。
  - capture失敗のライブ注入は未実施。順序は `SettlementGuard` の単体テストで、補償はコード経路で確認する。

## 5.6 検証結果（2026-11-02）

- `:fugu-contracts:test` / `:fugu-villager-bridge:test` / `:fugu-sign-shop:test` **PASS**。
- `tax` シナリオ **2回連続PASS**。
  - `distribution/spikes/evidence/live-test/20261102-020940-tax.json`
  - `distribution/spikes/evidence/live-test/20261102-021250-tax.json`
  - 看板店2%: buyer -100.00 / owner +98.00 / treasury +1.00 / sink +1.00。
  - 既存のJobs税・`/trade`もPASS。
- `villager-integrity` シナリオ **2回連続PASS**。
  - `distribution/spikes/evidence/live-test/20261102-021104-villager-integrity.json`
  - `distribution/spikes/evidence/live-test/20261102-021357-villager-integrity.json`
  - ダイヤ購入: 残高 −375.00、ダイヤ +1、uses 1/4。
  - バーター: 石炭64個消費、残高 −247.00、ダイヤ +1、uses 1/4。
- 最終jar（例外経路の保険込み）でも再確認。
  - `distribution/spikes/evidence/live-test/20261102-022004-tax.json` PASS
  - `distribution/spikes/evidence/live-test/20261102-022114-villager-integrity.json` PASS
- `tax.mjs` の起動待ちを修正（プラグインenable行が出るまで最大30秒待つ）。従来は起動直後に判定して落ちることがあった。
- 検証サーバーへ最終jarをステージ済み。`ShopStore` の破損退避は単体テストで確認（取引フローはライブ2回で確認したものと同じ）。

## 6. 完了条件

- [x] 村人・看板店とも、capture成功前にアイテムが相手へ渡らない。
- [x] capture失敗で、アイテム・hold・税が元に戻る（または未実行）。
- [x] `shops.yml` の破損・保存失敗で全店舗が消えない。
- [x] `inFlight` がコールバック完了まで保持される。
- [x] 触ったモジュールの単体テストがPASS。
- [x] 検証サーバーでライブ確認（看板店・村人とも2回連続）。
- [x] 本番、playit、秘密、プレイヤーDBを触っていない。

## 7. 実装チャットへの依頼文

> B-110bを実装してください。計画は `docs/batches/B-110b-TRADE-INTEGRITY.md`。村人と看板店の capture 前アイテム移動を直し、`shops.yml` をアトミック保存＋`.bak`＋read-onlyにしてください。B-110cの深さは触らない。本番は触らない。テストは触ったモジュールだけ。

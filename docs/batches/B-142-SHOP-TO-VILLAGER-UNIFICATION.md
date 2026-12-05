# B-142: 経済全体改修 Wave 2（`fugu-server-shop` → `fugu-villager-bridge` 完全統合）

- **作成日**: 2026-12-05
- **状態**: **実装中**
- **親調査書**: `C:\Users\12100f\.opencode\plan\server-shop-to-villager-migration-research.md` / `economy-full-audit-2026-12-04.md`
- **前提**: [B-140](B-140-ECONOMY-WAVE0-STOPBLEED.md) CLOSED PASS、[B-141](B-141-ECONOMY-WAVE1-CORE.md) CLOSED PASS
- **対象環境**: 検証サーバー `C:\Users\12100f\Desktop\26.2`（ポート 1123）のみ。**本番 `26.2 - コピー`・秘密・プレイヤー DB・`bags.yml`・デザイン領域は一切触らない**。

---

## 1. ゴール / 非ゴール

### ゴール（ユーザー確定方針 2026-12-05）
役割が重複していた `fugu-server-shop` と `fugu-villager-bridge` を、整合性・経済シンク・特殊アイテム・外部依存をすべて維持したうえで **`fugu-villager-bridge` へ完全統合し、`fugu-server-shop` を正式廃止** する。

1. **レーン 2A（`fugu-core-api`, `fugu-core-paper`, `fugu-core-plugin`）**
   - **Core DB V14（`V14__trader_unlock_and_stock.sql`）**:
     - `trader_player_unlock(player_id, trader_id, unlocked_at_utc)` — NPC 訪問による遠隔取引解放状態
     - `trader_global_stock(period_id, trader_id, item_key, used, updated_at_utc)` — 02:00 JST リセットのトレーダー全体在庫（チャンク未ロードに非依存）
   - **`TraderStateService` & `TraderStateCore` 拡張**:
     - `isUnlocked`, `unlockedTraders`, `unlockTrader`, `globalUsed`, `tryReserveGlobalStock`, `releaseGlobalStock`, `resetGlobalStock`, `releasePurchase` を追加（原子予約＋決済失敗時ロールバック）。`addReputation` の `int` オーバーフローも飽和保護。
   - **`/fuguprice` 移設**: `FuguPriceCommand` を `fugu-core-plugin`（`dev.fugu.paper.price.FuguPriceCommand`）へ移設し、`plugin.yml` に登録（権限: `op || fugu.admin || fugu.servershop.admin` 互換維持）。

2. **レーン 2B（`fugu-minion-bridge`）**
   - **`FuguServerShop` 依存完全撤去**: `plugin.yml` の `softdepend` から `FuguServerShop` を削除、`config.yml` に自前レート設定（`currency-scale: 2`, `buy-bps: 12000`, `sell-bps: 8000`, `oracle-fallback-minor: 100`, `enchant-bonus-base: 45`, `enchant-bonus-cap-major: 2000`, `daily-cap-coins: 0` 無制限維持）を独立保持、`ShopRatesReader` が自プラグイン設定を読むよう改修。
   - 併せて監査書 H-6/H-7/M-3 を修正（`DoubleChest` ラージチェスト 2 重スキャン排除、`paying` の `ConcurrentHashMap.newKeySet()` 化、`OwnerBook` 過去日上書き防止、`MinionPriceMath.roomMinor` アンダーフロー防止）。

3. **レーン 2C（`fugu-command-hub`）**
   - `plugin.yml` から `FuguServerShop` を削除。
   - `HubCatalog`（slot 19）のショップ導線を `FuguVillagerBridge` / `fugu.villager.use` / `/shop`（トレーダー一覧・検索ハブ）へ切替、`HubCatalogTest` を更新。

4. **レーン 2D（`fugu-villager-bridge` — Step 2-2）**
   - **受け皿バグ 5 件一掃**:
     - `TraderItem`: `ENCHANTED_BOOK` を `EnchantmentStorageMeta.addStoredEnchant` / `getStoredEnchants` へ修正（金床合成可能な本に）。
     - 固定トレーダーの Oracle 欠落時は通常村人 1 コインフォールバックへ落とさず fail-closed（購入不可表示）。
     - `VillagerTradeGui`: `InventoryHolder`（`TraderGuiHolder`）ベース化＋**ページング（前/次ページ、45 枠＋下段 9 枠バー）** 導入。
     - `VillagerPurchaseService`: 固定トレーダー購入は Core DB 全体在庫（`tryReserveGlobalStock`）＋個人上限（`tryRecordPurchase`）を決済前原子予約＆失敗時ロールバック。
     - `VillagerBarter` & `TraderDeliveryService`: 納品・物々交換をプレーン品限定（`isPlain`＋PDC 空チェック）化し、決済失敗時は実消費スタックのクローンを返却。
     - D-047 往復裁定不変条件ガード（全商品で最大割引後 1 個買値 > 1 個売値）。
   - **通貨フロー 100% SINK 統一**: トレーダー購入および通常村人購入・バーター追加コインを `postSinkChargeAsync`（100% 焼却 SINK）へ統一。決済 `OK` 後に付与（オフライン時は返金）。
   - **9 人目新規トレーダー追加＆特殊品目・不足 25 品目の移設**:
     - 9 人目 **`general`**（仮名 `ポッケ`・ジャンル `旅商人` ※仮名/文言はデザイン待ち）を追加。バックパック 5 段階（25,000 / 80,000 / 250,000 / 800,000 / 2,500,000、空バッグ 80% 買取＋`BagSoftDep.retireIfEmpty`、中身入り拒否）＋実用モブドロップ・素材を担当。
     - 薬屋リラ（`potion`）へ極端ポーション 13 種（`PotionSoftDep`・`FuguPotions/config.yml` 連動・買うだけ・買取拒否・`fugupotions:kind` PDC 直判定）を統合。
     - ガチャ共通チケットは `/gacha` へ一本化。
     - 不足 25 品目のうち実用品を 9 人へ配分（建築士・食料品・鉱石商・薬屋・旅商人）。
   - **基本資材の緩め上限プロファイル**: `traders.yml` に `basic-purchase-limit-base: 5` / `basic-purchase-limit-per-tier: 3` および商品フラグ `basic: true`（在庫 64 等）を追加し、Tier0 基本資材を緩和、上位・レア品は現行 `1 + tier`/日を維持。
   - **闇市ザン（`blackmarket`）へのエンチャント査定買取移植**:
     - 闇市売却タブ開放中の下段プレイヤーインベントリ直接クリック（左=1個 / Shift=スロット全部）でなんでも買取＋エンチャント査定ボーナス（`round(45×√Lv)`・上限 2,000 コイン・`fugu:enchant_true_<name>` 個別キー＆レガシー対応）。
     - `fugu:gacha_prize` は査定ボーナス 0、`fugupotions:kind` / `fugucombat:skill_id` / `fugucombat:training_dummy_item` / `fugu:gacha_ticket_rarity` / 中身入りコンテナ / 停止時 `fugu:bag_instance` は売却拒否。空バッグは 80% 買取＋`retireIfEmpty`。手動売却のコイン上限なし。
   - **NPC 訪問解放 ＋ `/shop` 検索ハブ＆遠隔取引**:
     - NPC 右クリック時に `unlockTrader` で解放記録（初回通知）。
     - `/shop`（別名 `servershop`, `ssho`）で 9 人一覧ハブ GUI を開き、**解放済みトレーダーはクリックでそのまま遠隔取引 GUI（購入/売却/納品）を開ける**。未訪問は案内表示。
     - `/shop search <語>` で日本語 alias・Material・ポーション・バッグ・トレーダー名/ジャンルを全 9 人横断検索し、取扱トレーダー・価格内訳・解放状態を表示。
     - `/fuguvillager unlock <player> <traderId|--all>`（OP 管理・テスト用）を追加。
   - **価格内訳 Lore 整備**: 固定トレーダーから不要なバニラ「エメラルド換算」行を外し、Oracle 単価・倍率・割引の内訳を表示。

5. **Step 2-3（`fugu-server-shop` の正式廃止＆ライブテスト整合）**
   - `settings.gradle.kts`・`distribution/scripts/stage-prod-26.2.ps1`（旧 `FuguServerShop.jar` の自動削除処理を追加）を更新し、`fugu-server-shop` を廃止。
   - 関連ライブシナリオ（`server-shop-search`, `potion-shop`, `potion-tuning`, `price-table`, `item-flows`, `market-sales-signal`, `trader-smoke`, `trader-progression`, `b140-wave0-stopbleed`）を新統合仕様へ整合・新規検証シナリオ追加。

### 非ゴール
- 新規テクスチャ・BetterModel 素材・デザイン文言の本確定（旅商人「ポッケ」や新規 UI 文言は「文言: デザイン待ち」として仮文言で実装）
- `fugu-trade` / `fugu-market` / カジノの残り修正（Wave 3 / B-143）
- `stage-prod-26.2.ps1` の `controlEpoch` 自動増分（Wave 4 / B-144）
- 本番 `26.2 - コピー` 配備

---

## 2. 並列レーン分担

| Step | レーン | 担当 | 対象モジュール |
|---|---|---|---|
| 2-1 | 2A | Gemini 4 Hydrogen (agy) | `fugu-core-api`, `fugu-core-paper`, `fugu-core-plugin` |
| 2-1 | 2B | Gemini 4 Hydrogen (agy) | `fugu-minion-bridge` |
| 2-1 | 2C | Gemini 4 Hydrogen (agy) | `fugu-command-hub` |
| 2-2 | 2D | Gemini 4 Hydrogen (agy) | `fugu-villager-bridge` |
| 2-3 | 廃止・テスト | Gemini 4 Hydrogen (agy) | `settings.gradle.kts`, `stage-prod-26.2.ps1`, `fugu-server-shop` 削除, `distribution/live-test/scenarios/*` |
| 検証 | パトロール | Gemini 4 Neon (agy) | 全レーン独立精査 |

---

## 3. 検証・受け入れ条件

- [ ] 全対象モジュールのクリーン単体テスト PASS（ログ `docs/audits/2026-12-05-B-142-gradle-test.log`）。
- [ ] 独立パトロール（Gemini 4 Neon agy）P0/P1 指摘 0 件で PASS（`docs/audits/2026-12-05-B-142-patrol-*.md`）。
- [ ] 検証サーバー `26.2\plugins\` から `FuguServerShop.jar` を完全除去した状態で Paper 起動・エラー 0（`fuguVia=0`）。
- [ ] 統合実機検証（9 人目旅商人＆バッグ売買・薬屋極端ポーション 13 種・闇市査定買取＆ガチャ景品ボーナス 0・NPC 訪問解放→`/shop` 遠隔取引・`/shop search` 横断検索・`/fuguprice` 移設・ミニオン独立稼働・購入 SINK 焼却確認）を **2 回連続 PASS ＋ スクリーンショット証跡** で確認し `docs/audits/2026-12-05-B-142-verification.md` に記録。
- [ ] 本番 `26.2 - コピー`・秘密・プレイヤー DB 未変更、残留プロセス 0。

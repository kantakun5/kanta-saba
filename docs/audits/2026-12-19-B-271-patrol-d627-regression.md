# B-271 独立パトロール（受付d62765a7対応・回帰）

- 日時: 2026-12-20
- 対象: `fugu-villager-bridge` の今回差分（`VillagerPurchaseJournal.java`、`VillagerPurchaseService.java`、`FuguVillagerBridgePlugin.java` コメント、`VillagerPurchaseJournalTest.java`、`B271PurchaseAcceptanceGateTest.java`、計画書受付d62765a7節・設計§18）
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `unit-tests-d627-targeted-2.log`（villager 294 / failures 0 / errors 0 / skipped 3、当時）

## 判定: P0=0 / P1=0 / P2=2（新規1・残置1）

## 確認済み

- 全6経路＋Companion数量はゲートで副作用前拒否。PREPARED/ACQUISITION系・承認V2/消費台帳/世代照合/WAL清掃維持。
- REFUND_PENDING固定キー/金額→投稿→v5コイン確定（所有者・キー・金額をSQL束縛）→材料保留中は終端拒否しつつコイン確定を分離。v4以前はfail-closed・無移行。旧RETURN_CONFIRMEDは読取のみで終端拒否。
- 新規文言/ログは固定文・例外型のみで識別子なし。skip3はsymlink・ItemStack環境依存で合格扱いしない。

## 指摘・残置

- **新規P2**: Companion V2装備購入は `TraderEquipmentService` 直行で受付ゲート外。「全購入停止」の範囲主張と不整合（装備注文/mailbox耐久のためP1にはしない）。→ `ShopCompanionBridge` ゲート追加・文言/計画整理で解消。
- **残置P2**: `deliverItem` 等は `tryBuy`/`tryCompanionBuy` 先頭ゲートで到達不能（死蔵）。旧ログのorderId/パス、手動照合手段なし、実Bukkit未検証。検証記録§7へ記録。

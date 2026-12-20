# B-271 独立パトロール（受付318939f2対応・回帰）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `VillagerPurchaseService.java` / `FuguVillagerBridgePlugin.java` / 関連テストの今回変更影響
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-3189-final-1.txt`（2,566 tests、villager-bridge 280）

## 判定: P0=0 / P1=0 / P2=3

## 確認済み

- 呼出し漏れなし：旧返却ヘルパーへの参照は消滅し、`RETURN_CONFIRMED`の書込みもない。
- 全6経路ともPREPARED→CHARGE_CONFIRMED→`delivered_at_ms`→COMPLETED→副作用の順序を維持し、REFUND_PENDING固定キー/金額ロックと記録→保持→投稿順序、終端ガード、承認V2・消費台帳・世代照合・WAL清掃、schema v4と旧版fail-closedも維持確認。

## 残置

- P2: 未使用残置（`MATERIAL_RETURN_UNCONFIRMED_MESSAGE`、`canFitAllMaterials`、`markAcquisitionPending`はいずれも本番呼出なし）。
- P2: barter返金は終端拒否で常時UNKNOWN化し「コイン返金済み」表示分岐が本番到達不能（安全側だが実態と不一致）。
- P2: skip3自体は環境制約として妥当も、`B271BagPurchasePreflightTest.materialReturnHoldRetainsFullSnapshotAndGrantsNothing`は末尾ItemStack生成でabortし本体検証ごとskip扱いとなる（skip-breakdownを更新済み、合格に含めない）。`VillagerPurchaseJournalTest`側が全量保持・終端拒否・再起動blockを実SQLiteで非skip固定。
- 残置: 実Bukkit結合・実ItemStack往復・symlink経路は未検証。検証記録§7へ記録。

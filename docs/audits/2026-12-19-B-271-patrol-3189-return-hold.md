# B-271 独立パトロール（受付318939f2対応・返却保留）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseService.java` / `VillagerPurchaseJournal.java` の返却保留方式差分、関連テスト
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-3189-final-1.txt`（2,566 tests、villager-bridge 280）

## 判定: P0=0 / P1=0

## 確認済み

- 対象経路（未課金拒否・offline・村人消失・枠変更）は材料のaddItem・地面drop・残数縮小・RETURN_CONFIRMED更新を行わず、`beginMaterialReturn`がsnapshot列を変更せず全量を保持したまま`ACQUIRED_PENDING_RETURN`＋固定理由`material_return_unconfirmed`で非終端holdする（返金系はREFUND_PENDING記録→hold成功→コインpostingの順）。
- 終端遷移はjournalのmaterial guardで拒否され、再起動後も`listPending`登録でblockし、restoreは読取・検証のみで自動再付与・自動再postingなし。
- 文言はコイン結果と分離し「材料の返却は照合待ち」とのみ述べ、返却完了を主張しない。確定表示も終端記録成功時のみで、barterでは常に保留側。
- JournalにRETURN_CONFIRMED／remainder writerは残存せず、CHECK・enum・`valueOf`で旧PENDING_RETURN／RETURN_CONFIRMED行は読取可能。テストは実SQLiteで全量保持・終端拒否・再起動blockを固定。

## 残置

- P2: 対象外の`TraderDeliveryService.returnItems`はaddItem＋地面dropのままで別受付の要否判断が必要。
- P2: `MATERIAL_RETURN_UNCONFIRMED_MESSAGE`と`canFitAllMaterials`は本番未使用のテスト専用。
- P2: 旧RETURN_CONFIRMED行の直接読取テストはなく、Bukkit実経路は実機未検証。
- いずれも本差分の保全性を壊さない。検証記録§7へ記録。

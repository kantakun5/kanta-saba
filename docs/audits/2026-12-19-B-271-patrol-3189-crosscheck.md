# B-271 独立パトロール（受付318939f2対応・クロスチェック）

- 日時: 2026-12-20
- 対象: `fugu-villager-bridge` の今回変更（`VillagerPurchaseJournal.java`、`VillagerPurchaseService.java`、関連テスト）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照: `bundle-3189-final-1.txt`（2,566 tests、villager-bridge 280）

## 判定: P0=0 / P1=0 / P2=0（新規指摘なし。残置P2/P3は下記）

## 確認済み（受付318939f2の安全側契約）

- 返却経路: 本番に材料返却の在庫付与・地面ドロップなし。旧`returnToPlayer`（addItem/drop）は削除済み。`deliverItem`は購入品のみ（`VillagerPurchaseService.java:2175`）。
- `RETURN_CONFIRMED`書込みはリポジトリ全体でなし。`beginMaterialReturn`はsnapshotを変更せず、残数縮小writerもなし（`VillagerPurchaseJournal.java:2514`）。
- 終端ガード: 材料義務・取得不明時はREJECTED/REFUNDED/COMPLETEDを拒否（:2752-2757）。再起動restoreは登録のみで自動再付与なし（Service:195-228）。
- コイン返金: REFUND_PENDING commit→材料hold→postingの順。hold失敗時はpostingしない。REFUNDEDは材料未確認で拒否され非終端継続。
- コイン0: 除去前PREPARED→no-charge確認→配送→CONSUMED_DELIVERED→COMPLETED。取得前耐久・取得不明holdはテストあり。
- 文言は「材料の返却は照合待ちです」で返却完了を主張しない。

## 残置P2

1. 実Bukkit結合テストなし: 返却経路にaddItemが無いことは静的確認のみ。将来返却経路を再追加しても現行テストは通る。
2. 手動照合・解除コマンドなし: 保留注文は無期限ブロックとなり、材料返却・受領確認の運用手段がない。
3. 保留中の再受付時は「交換処理中です…」のみで照合待ちを伝えない（`MATERIAL_RETURN_UNCONFIRMED_MESSAGE`は本番未使用）。

## 残置P3

- `beginMaterialReturn`/`markMaterialsDelivered`/`markAcquiredPendingReturn`にstateガードがなく、Javadocの「terminal行を変更しない」はSQL未保証（現行書込みでは到達不可）。
- 材料終端ガードは`before.state != newState`時のみで、冪等再試行では再評価しない。
- `canFitAllMaterials`・`markAcquisitionPending`は本番未使用。`afterBarter`の`dropAt`/`consumed`引数も未使用。
- legacy `PENDING_RETURN`/`RETURN_CONFIRMED`の読取はテストなし（v3はfail-closed）。
- ログにorderId・DBパスを含む（固定理由・例外型のみではない）。
- `registerPendingOrder`の「unparseableでもblock」コメントは実態（UUID文字列一致）と不一致。
- 検証記録§7へ記録。

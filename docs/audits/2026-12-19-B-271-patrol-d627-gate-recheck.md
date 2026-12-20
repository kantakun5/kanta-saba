# B-271 独立パトロール（受付d62765a7対応・ゲート修正再確認）

- 日時: 2026-12-20
- 対象: 前回P1（`ShopCompanionBridge` のstrict装備購入・quote発行の迂回）とP2（複数保留時の文言集約）への追加修正
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `unit-tests-d627-targeted-3.log`（villager 303 / failures 0 / errors 0 / skipped 3）

## 判定: P0=0 / P1=0（対象差分内）/ P2=1（軽微・残置）

## 確認済み

- `ShopCompanionBridge` から `EquipmentOrderCoordinator.commitEquipmentPurchaseAsync`/`createEquipmentQuoteAsync` への直接呼びは全削除、残存なし。
- `handleBuy`/`handleEquipmentBuy`/`ensureEquipmentState` は権限・plugin参照前にゲート。`tryBuy`/`tryCompanionBuy` とprivate装備経路 `buyEquipmentClassic`/`buyEquipmentCompanion` も再チェックし二重防御成立。
- 既存保留は復元・保持されジャーナル不変をテスト確認。混在時は確定/不明・取得不明・旧記録を同時表示し「材料の返却は照合待ち」を含む。識別子・パスなし。

## 残置

- **P2**: コイン0次元のみ早期return/優先順位で混在時に隠れ、未テスト。
- 残置: 装備facade自体は無ゲートで他モジュール経路は差分外。strict装備は常時ゲート閉と整合。実Bukkit受領・復旧は未検証。検証記録§7へ記録。

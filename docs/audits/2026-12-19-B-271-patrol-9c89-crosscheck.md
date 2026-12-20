# B-271 独立パトロール（受付9c895062対応・クロスチェック）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `VillagerPurchaseService.java` / 関連テスト
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照: `bundle-9c89-final-1.txt`（2,564 tests、villager-bridge 278）

## 判定: P0=0 / P1=0 / P2=0（新規P0/P1/P2なし、残置P2/P3のみ）

## 確認済み

- (A) 除去前にPREPARED＋ACQUISITION_PENDING耐久化、COMMIT不明なら現物不動。除去後は実consumed snapshot＋ACQUIRED_PENDING_RETURN後に課金、失敗はhold・再起動block・自動返却/再課金なし。空除去のみNOT_ACQUIRED、UNKNOWNは勝手に未取得化しない。コイン0品物のみ交換も同一耐久化＋no-charge確認＋配送＋終端。
- (B) `returnToPlayer`はオンライン＋完全収納＋leftover空のみ成功しドロップなし。部分返却は未確認残数を耐久狭窄し、残数ありで確認記録へ進まずblock・自動再付与なし。
- 再確認: コイン0耐久化・NOT_ACQUIRED終端/上書き防止修正後の再確認もP0=0/P1=0（残置P2のみ）。
- 残置P2: 物理付与後〜RETURN_CONFIRMED/残数書込失敗時は旧snapshot維持で照合時に在庫突合が必要、addItem例外/null leftover/実配線直接テストなし、返却確認済み再試行の二重化防止ガードは現状自動経路なし、返却不能時のコイン返金も保留され自動再開なし、`PENDING_RETURN`v4実質到達不能、v3 DB移行なし。検証記録§7へ。

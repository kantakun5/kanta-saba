# B-271 独立パトロール（受付9c895062対応・取得前耐久化）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseService.java` / `VillagerPurchaseJournal.java` のbarter取得前耐久化差分、関連テスト
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-9c89-final-1.txt`（2,564 tests、villager-bridge 278）

## 判定: P0=0 / P1=0（追加修正後の再確認で P0=0 / P1=0 / P2=0）

## 確認済み

- schema v4（CHECK拡張・table_info/index不変、v3以前fail-closed・無移行）。除去前に計画材料snapshot＋`ACQUISITION_PENDING`のPREPAREDを耐久作成し、記録失敗/COMMIT不明未解決なら現物不動。
- 除去例外は`ACQUISITION_UNKNOWN`保留、明示的空除去のみ`NOT_ACQUIRED`→REJECTED。除去成功後は実consumed snapshot＋`ACQUIRED_PENDING_RETURN`を課金前に耐久更新。失敗/COMMIT不明は課金未送信・hold・再起動後block・自動返却/再課金なし。
- コイン0品物のみ交換`settleItemOnly`も同一順序で耐久化し、no-charge確認→配送→`CONSUMED_DELIVERED`→delivered-pending→COMPLETED成功時のみ副作用。失敗時は材料義務保持でhold・自動返却/返金/再配送なし。
- `markAcquisitionUnknown`はNOT_ACQUIRED/終端行を書き換えず未取得証明を保持。初回P1（coin0耐久化漏れ）・P2（NOT_ACQUIRED上書き）修正後の再確認で **P0=0 / P1=0 / P2=0**。
- 残置P2: 物理付与後〜RETURN_CONFIRMED/残数書込失敗時は旧snapshot維持で照合時に在庫突合が必要（自動再付与なし）、addItem例外/null leftover/実配線の直接テストなし。検証記録§7へ。

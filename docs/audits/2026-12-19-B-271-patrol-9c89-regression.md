# B-271 独立パトロール（受付9c895062対応・回帰）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `VillagerPurchaseService.java` / `FuguVillagerBridgePlugin.java` / 関連テスト
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-9c89-final-1.txt`（2,564 tests、villager-bridge 278）

## 判定: P0=0 / P1=0

## 確認済み

- schema v4はCHECK拡張のみでtable_info/index不変、v3はuser_version/完全SQL照合でfail-closed・移行なし。`PENDING_RETURN`は読取互換のみで新規書込拒否。
- 6課金経路のPREPARED→CHARGE_CONFIRMED→(REFUND_PENDING)→終端、delivered_at_ms、REFUND_PENDING固定キー/金額・記録→解放/返却→投稿→CONFIRMED＋REFUNDED順、barter除去前耐久→除去→実消費→課金、完全収納＋空leftoverのみ返却確認、残数狭窄による二重返却防止、terminalガード、ensurePrepared、承認V2/台帳/世代照合/WAL清掃、lock/rollback/closeに回帰なし。skip3はsymlink不可＋headless ItemStack起因で妥当。
- 残置P2: 返却確認済み再試行の物理返却前ガードなし（自動再経路なし）、物理返却成功・確認記録失敗時は全量snapshot残留、verify成功時checkpointがmode=rw（RO FS起動不可）・WAL掃除TOCTOU。検証記録§7へ。

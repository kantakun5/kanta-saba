# B-271 独立パトロール（受付25e9f50a対応・回帰）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `VillagerPurchaseService.java` / `FuguVillagerBridgePlugin.java` / 関連テストの今回変更影響
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-25e9-final-1.txt`（2,553 tests、villager-bridge 267）

## 判定: P0=0 / P1=0

## 確認済み

- 6課金経路とも記録→課金→確定→配布済み記録→完了→成功副作用の順を維持。状態遷移・終端保護・REFUND_PENDING固定キー/金額・記録→解放/返却→投稿順に回帰なし。
- COMMIT後marker失敗は`JournalCommitUnknownException`を保持扱い、解放・再送・再返却なし。PRE-COMMIT失敗はrollback＋close、COMMIT後はrollbackしない。ロック順は単方向で逆転なし。
- WAL/SHMは入口非存在証明後に自残渣のみ清掃、非空WAL拒否・保全。v2 DBは移行なくfail-closed（未配備前提）。
- 残置P2: 掃除時の競合書込TOCTOU、検証成功時のRW接続により読取専用FSでは起動失敗、初期化時の一時インスタンス未close（接続保持なし）、skip3件（ItemStack 2・symlink 1）は環境制約として妥当。検証記録§7へ。

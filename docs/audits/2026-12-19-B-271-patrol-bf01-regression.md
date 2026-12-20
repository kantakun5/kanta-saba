# B-271 独立パトロール（受付bf019c00対応・村人回帰）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `VillagerPurchaseService.java` / `FuguVillagerBridgePlugin.java` / 関連テスト
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-bf01-final-1.txt`（2,535 tests、villager-bridge 249）

## 判定: P0=0 / P1=0

## 確認済み

- 全6課金経路（固定/ポーション/料理/バニラ/屋台交換/数量コンパニオン）は共通骨格で、PREPARED保存失敗時のみ未送出解放、送出後UNKNOWN保留、OK+COMMITTEDのみ確定。REFUND_PENDING固定キー/金額・記録→解放/返却→投稿順、返金CONFIRMED＋REFUNDED terminalのみ解除、REJECTED確定後解放、delivered_at_ms保留→COMPLETED確定時のみ成功副作用を確認。
- Pluginは承認なし初期化なし・検証失敗時nullで全課金fail-closed、停止時journalを閉じる。Journalは全操作同一接続/トランザクション内で世代検証、commit/rollback/close漏れなく、lock順序逆転なし、mode=rw・WAL・synchronous=FULL整合。既存テストの承認付き初期化更新も確認。
- 残置P2: COMPLETED確定後に成功副作用が例外終了すると残りが恒久欠落（金銭・アイテムの二重化なし）、PREPARED確定直後marker検証失敗で行が残存し再起動後無課金保留、クラッシュwal/shm残存は起動fail-closedのまま自動回復なし。検証記録§7へ。

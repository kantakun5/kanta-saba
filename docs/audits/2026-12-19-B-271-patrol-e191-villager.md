# B-271 独立パトロール（受付e1916442対応・村人永続注文）

- 日時: 2026-12-20
- 対象: 新規 `VillagerPurchaseJournal.java`、`VillagerPurchaseService.java`、`FuguVillagerBridgePlugin.java`、`VillagerPurchaseJournalTest.java`、`B271BagPurchasePreflightTest.java`
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-e191-final-1.txt`（2,511 tests、villager-bridge 225）

## 判定: P0=0 / P1=0（追加P2修正後の再確認で P0=0 / P1=0 / P2=0）

## 確認済み

- 条件付きP1は解消。全6課金経路（固定/ポーション/料理/バニラ/屋台交換/コンパニオン数量）で送出前にPREPAREDが耐久コミットされ、保存失敗時は未送出として安全に解放。起動時はPREPARED/CHARGE_CONFIRMED/REFUND_PENDINGを復元して該当プレイヤーをブロックし、自動再課金・推測返金・自動付与はない。
- `VillagerPurchaseJournal`はSQLite WAL＋`synchronous=FULL`、作成/遷移を耐久commit・再読取検証。terminal状態は不変。
- 課金確定→CHARGE_CONFIRMED記録成功後のみ配送→COMPLETED。未配送返金は元chargeKey由来の固定refundKeyでREFUND_PENDINGを先に記録→解放/材料返却→返金投稿→CONFIRMED＋REFUNDED記録成功時のみ完了・inFlight解除。REJECTED_UNCHARGEDはREJECTED terminal記録後に解放。
- Pluginはenableでジャーナル生成・注入・起動復元、初期化失敗は購入fail-closed、disableでclose。既存機能回帰なし。

## 追加P2修正と再確認

- P2: REFUND_PENDING再書換で別refundKey/金額へ上書き可能、コンパニオン部分返金の固定キー不整合→初回固定キー/金額以外を拒否し、コンパニオンも`-refund-0`＋未配送残額に統一。
- P2: 返金経路で予約解放・材料返却がREFUND_PENDING commitより先行→`runRefundPendingSequence`で記録→解放/返却→投稿の順序に統一（記録失敗時は未解放・未返金で保留）。
- P2: サービス配線テスト不足→純粋ヘルパー・実SQLiteジャーナル・再起動復元・fail-closedの回帰テスト追加（実Bukkitプラグイン必須の直接構築はハーネスなしのため代替と明記）。
- 再確認: **P0=0 / P1=0 / P2=0**。
- 残置: 実Bukkitサービス結合テストなし（純粋ヘルパー/Journalテストで代替）、既存環境の初回注文DB自動作成と破損時運用復旧手順は別承認。検証記録§7へ。

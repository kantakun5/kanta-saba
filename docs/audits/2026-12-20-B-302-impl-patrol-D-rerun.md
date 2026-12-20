# B-302 再パトロール D（横断）— 結果

- 実施: 2026-12-20 / SubQ Savant 1.4 Free (max) 独立パトロール（Read-Only）
- 判定: **GO 可** — P0=0 / P1=0 / P2=1 / P3=1

## 解消確認
- P1-1 受領証明厳密照合（operationId 両方非null一致・payloadSha・itemSha・proofStage、不一致隔離＋否定テスト3件）解消。
- P1-2 正本間復元世代照合（Core restoreLedgerBaseline / Life StoreGenerationQuery / Ax probe+manifest、unknown/古い/不一致は全経路 block、世代ピン連鎖保存、executeRewardGuarded＋baseline.ok 必須）解消。
- P2 群: 隔離自動復帰なし、未終端1件維持、FAILED_DEFINITE 再照会解放、clamp 欠落0テスト、mt 段階再照合、暗黙選択禁止、表示分離、受領アンカー2相を確認。
- 既定 OFF・保護ルール・承認境界（実装＋隔離検証のみ承認）維持。

## P2
- **受領確定が復元ゲート未参照**: `confirmDeliveredAsync`/`applyDeliveryLookup` が `blockReason(ROUTE_DELIVER)` を呼ばず、外部世代不一致中でも DELIVERED_CONFIRMED へ進み得る。修正: 消費前に `blockReasonExcluding(ROUTE_DELIVER, "milestone-deliver:"+key)` を必須化、ブロック時は ISSUED 保持。

## P3
- テスト証跡の鮮度（追跡 summary が修正前 140 件、rerun2 ログは未追跡・ケースID/環境なし）→ 最終再テストで整備。

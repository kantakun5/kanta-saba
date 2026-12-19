# B-302 再パトロール A（L0 Core）— 結果

- 実施: 2026-12-20 / Muse Ember 1.1 (max) 独立パトロール（Read-Only）
- 判定: **GO 可** — P0=0 / P1=0 / P2=1 / P3=3

## 確認
- Companion 互換判定は `{"1","0.1.6-S9"}` 照合で正常 Companion（Fabric module version 0.1.6-S9）を誤判定しない。欠落/不一致は compatible=false・verifyCurrent=false。
- guarded replay 1件/player/type/payload 検証、新規発行キー形式（owner==playerId・stage 1..10）、lookup 例外封じ込め、PRE_GRANT 拒否後も後続一般郵便処理、owner 不一致 status 非漏洩を確認。
- `restoreLedgerBaseline` は未配線/検証失敗/stale で ok=false、TX 内再検証。`executeRewardGuarded` 配線済み、旧 executeReward 不使用。受領確定は operationId/payloadSha/itemSha/proofStage 全一致の FULFILLED_PROVEN のみ。
- guard は非 minion_reward で常に allow、null/例外/Error は deny、LifeStoreGenerationQuery は read-only/fail-closed、L1 は core/life/ax 全 ok＋freshness＋pin 単調必須。
- 既存回帰: 6 モジュールテスト BUILD SUCCESSFUL。

## P2
- **互換集合のハードコードドリフト**: 期待集合 `{"1","0.1.6-S9"}` が固定。将来 Companion 版を上げる（並行ブランチで 0.1.7-S9 化が存在）と正常クライアントが incompatible 化。修正案: build.gradle.kts の版と同期テスト/共通定数化、B-277 系 merge 先行時は集合更新を前提条件に。

## P3
- `"1"` 包含は実送信元なし（レガシー明記 or 削除可）。
- 登録前 HELLO の fallback 台帳と quit 解決先不一致（deny 方向で実害小）。
- `LifeStoreGenerationQuery.query()` の無制限 get()（async 呼出しで fail-closed、timeout 推奨）。

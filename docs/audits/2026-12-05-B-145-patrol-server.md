# B-145 独立パトロール A 監査報告（サーバー側・プロトコル契約 Lane B）

- **監査日**: 2026-12-05
- **対象仕様**: `docs/batches/B-145-SHOP-UI-AI-HAGGLE-TRADER-V2.md`
- **監査範囲**:
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/shop/**`
  - `fugu-villager-bridge/**`
- **Round 1 判定**: FAIL（P0: 0 / P1: 3 / P2: 6）
- **Round 2 判定**: FAIL（P0: 0 / P1: 1 / P2: 0）
- **Round 3 最終判定**: **PASS**（**P0: 0 / P1: 0 / P2: 0**）

> Round 1 指摘（P1: 3 / P2: 6）および Round 2 新規リグレッション（`P1-R2-1`）のすべてについて、ソースコードおよび回帰テスト上の修正完了を直接確認。経済・裁定安全性、並行性・スレッド安全性・永続化、プロトコル互換・凍結チャネル隔離、サーバー権威検証の全 4 領域で残存課題 0 件。

---

## Round 3 最終検証（`P1-R2-1` 修正確認）

| ID | 指摘内容 | 検証結果 | 確認箇所 |
|---|---|---|---|
| P1-R2-1 | `TraderHaggleService` が `inFlight.remove(playerId)` より前に `finish(onComplete, ...)` を呼び、AI 応答後も `aiThinking=true` / `emotion="THINKING"` に張り付く問題 | **FIXED (PASS)** | `TraderHaggleService.java:196-285`（全 3 経路で `outcome` 生成 → `finally { inFlight.remove(playerId); }` → `if (outcome != null) finish(onComplete, outcome);` の順序を確認）、`ShopCompanionBridgeTest.java:193-246`（営業日跨ぎ・通常完了の双方で `onComplete` コールバック**内部**にて `isInFlight == false` を検証済み） |

---

## 全指摘の最終クローズ一覧（Round 1〜3）

| ID | 内容 | 最終状態 | 確認箇所 |
|---|---|---|---|
| P1-1 | `CLOSE`/退出による `inFlight`・cooldown 解除、callback TOCTOU、例外時ロック残留 | **CLOSED** | `ShopCompanionBridge.java:167-169, 197-200`, `TraderHaggleService.java:182-295` |
| P1-2 | 02:00 JST 跨ぎ遅延完了時の `pruneExcept` による新日全データ消失 | **CLOSED** | `TraderHaggleService.java:197-212`, `TraderHaggleStore.java:149-164` |
| P1-3 | `BUY` / `SELL` での `fugu.villager.buy` / `fugu.villager.sell` 権限チェック欠落 | **CLOSED** | `ShopCompanionBridge.java:173-181, 256-269, 310-314` |
| P1-R2-1 | `inFlight.remove` より前に `onComplete` 実行され `aiThinking=true` に張り付く問題 | **CLOSED** | `TraderHaggleService.java:196-285`, `ShopCompanionBridgeTest.java:193-246` |
| P2-1 | `InventoryFit.canFit` が `qty = 1` 分のみ判定 | **CLOSED** | `InventoryFit.java:17-34`, `VillagerPurchaseService.java:1075` |
| P2-2 | `TraderSellService.postSlotSell` 同期失敗時の Companion コールバック未通知 | **CLOSED** | `TraderSellService.java:582, 629` |
| P2-3 | `TraderAiClient` 非同期鍵読込・Semaphore 保護・`saturatedInt`・64KB レスポンス上限 | **CLOSED** | `TraderAiClient.java:79-85, 109-165, 271, 275, 340-363` |
| P2-4 | `ShopWireCodec` / `ShopProtocolCodec` `asInt` の 64bit 整数ラップ拒否 | **CLOSED** | `ShopWireCodec.java:443-463`, `ShopProtocolCodec.java:515-535` |
| P2-5 | `TraderCatalog.validateNoArbitrage` に最大交渉割引（10%）を合算反映 | **CLOSED** | `TraderCatalog.java:736-830` |
| P2-6 | `TraderHaggleStore.load()` `.bak` 復旧 + 重複 `TALK` 時の `aiThinking` 維持 | **CLOSED** | `TraderHaggleStore.java:170-254`, `ShopCompanionBridge.java:398-425` |

---

## チェックリスト別 最終判定

| # | 監査項目 | 結果 | 要約 |
|---|---|---|---|
| 1 | 経済・裁定安全性（CRITICAL） | **PASS**（P0: 0 / P1: 0 / P2: 0） | 全 196 商品＋バッグ 5 種＋極端ポーションで最大 18% 割引でも裁定違反 0 件。表示価格と課金額 100% 一致、100% SINK 焼却維持、`validateNoArbitrage` 合算割引対応済み。プロンプトインジェクション耐性も堅牢。 |
| 2 | 並行性・スレッド安全性・永続化 | **PASS**（P0: 0 / P1: 0 / P2: 0） | HTTP 非メインスレッド実行・`Semaphore` 保護・タイムアウト・64KB 上限・鍵秘匿・ロック解放順序（`finally` → `finish`）・TOCTOU 再検証・02:00 JST 跨ぎ保護・原子的保存＆`.bak` 復旧すべて確認済み。 |
| 3 | プロトコル互換・フォールバック隔離 | **PASS**（P0: 0 / P1: 0 / P2: 0） | `ShopWireCodec` / `ShopProtocolCodec` 完全一致（`FSH1` v1 / `FSA1` v1）＋32bit 整数厳格検証。凍結チャネル完全無変更。非 Companion／mineflayer ボットは現行チェスト GUI へ完全フォールバック。 |
| 4 | サーバー権威アクション検証 | **PASS**（P0: 0 / P1: 0 / P2: 0） | `enabled`・`use`/`buy`/`sell` 権限・未解放トレーダー・ティア不足・スロット範囲（0..35）・数量上限・`InventoryFit.canFit(..., qty)`・同期失敗コールバックすべて正常。 |

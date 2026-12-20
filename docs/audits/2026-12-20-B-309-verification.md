# B-309 検証・独立パトロール記録（村人・3D設備ショップ購入再開＆床落ち全廃・`/shop claim`・Core照合・初回承認発行導線）

- **状態**: `CLOSED PASS`
- **main 統合**: `c10ccf51`（2026-12-20、`merge(B-309): 村人・3D設備ショップ購入再開＆床落ち全廃・/shop claim・Core照合・初回承認発行導線を統合`）
- **検証日**: 2026-12-20
- **バッチ計画書**: [B-309-VILLAGER-PURCHASE-REOPEN.md](../batches/B-309-VILLAGER-PURCHASE-REOPEN.md)
- **設計メモ**: [2026-12-20-B-309-villager-purchase-reopen-design.md](2026-12-20-B-309-villager-purchase-reopen-design.md)
- **起点 `main` HEAD**: `2d11bfca7e58018836b290e3bbae0c60233a639e` / 作業ブランチ: `feat/b309-villager-purchase-reopen`
- **対象リリース段階（B-307 4段階フロー）**: **Stage 1（隔離検証スロット `slot-3` での確認・問題解消＋SHA-256 完全原状回復）**

---

## 1. 保護境界・非接触確認

- **本番サーバー**: `C:\Users\12100f\Desktop\26.2 - コピー` および `distribution/client-installer/`（`pins.json` 含む）一切未接触。
- **実ベータ環境**: `C:\Users\12100f\Desktop\26.2 beta` 一切未接触。
- **人間用検証環境**: `C:\Users\12100f\Desktop\26.2`（`slot-1`）一切未接触。
- **秘密・OP 名保護**: `secrets/`・`*.secret`・`ai-worker/` 非接触、ボットは `fugubot1` のみ使用（人 OP 名 5 名一切不使用）。
- **並列セッション規律**: 作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 未編集。`distribution/` 配下は既存ファイル無編集・新規 2 ファイル（`issue-villager-purchase-init-approval.ps1` / `b309-villager-purchase-reopen.mjs`）追加のみ。
- **DB スキーマ保全**: `VillagerPurchaseJournal.SCHEMA_VERSION = 5` の SQLite DDL・`EXPECTED_TABLE_SQL`・インデックス定義・旧 `RETURN_CONFIRMED` 永久終端拒否契約を 100% 無変更で維持。

---

## 2. 変更ファイル一覧（コード・テスト・スクリプト 16 本）

1. `fugu-villager-bridge/src/main/resources/config.yml`（`purchases-enabled: true` 追加）
2. `fugu-villager-bridge/src/main/resources/plugin.yml`（`/shop` usage に `claim`、`/fuguvillager` usage に `orders` 追記）
3. `fugu-villager-bridge/src/main/java/dev/fugu/villager/VillagerPurchaseJournal.java`（DDL 無変更のまま `DELIVERY_HELD_FOR_CLAIM_REASON` / `hasDeliveryClaimPending()` / `holdDeliveryForClaim` / `markMaterialReturnClaimedSaved` / OP 解決 CAS 3 メソッド追加）
4. `fugu-villager-bridge/src/main/java/dev/fugu/villager/VillagerPurchaseService.java`（設定連動ゲート、`dropItemNaturally` 全廃、`Player::saveData` 耐久保存、Companion 全スタック事前生成、`/shop claim` 付与＋二重付与防止メモリガード、参照カウント式 `activeWireCallCounts`、`lookupSinkChargeAsync` 単一フライト照合＋スケジューラ失敗時 off-main 完了保証、OP `resolveOrderByOperator` 競合/未課金ガード）
5. `fugu-villager-bridge/src/main/java/dev/fugu/villager/EquipmentOrderCoordinator.java`（公開 14 引数 ctor＝既定再開、公開 15 引数 `BooleanSupplier` ctor＝null/例外時 fail-closed、`recoverPendingOnStartupAsync` 非ゲート維持）
6. `fugu-villager-bridge/src/main/java/dev/fugu/villager/ShopCompanionBridge.java`（`B-238` V2 3D設備 quote/commit 配線復元、`plugin == null` / `purchaseService == null` / 停止時 fail-closed 維持）
7. `fugu-villager-bridge/src/main/java/dev/fugu/villager/FuguVillagerBridgePlugin.java`（`EquipmentOrderCoordinator` への `purchases-enabled` 配線、`scheduleEquipmentRecovery()` でのローカル参照捕捉・`isEnabled()` 確認・`reconcilePendingOrdersAsync(null).get(30, TimeUnit.SECONDS)` 接続）
8. `fugu-villager-bridge/src/main/java/dev/fugu/villager/ShopCommand.java`（`/shop claim` サブコマンド＆Tab 補完）
9. `fugu-villager-bridge/src/main/java/dev/fugu/villager/FuguVillagerCommand.java`（`/fuguvillager status` 開閉・保留件数表示、`/fuguvillager orders <list|reconcile|resolve>` 厳格 OP 権限・監査ログ・メインスレッド通知）
10. `fugu-villager-bridge/src/test/java/dev/fugu/villager/B271PurchaseAcceptanceGateTest.java`（既定再開＋停止設定時の `B-271` 固定文言・非識別子・副作用ゼロ契約維持の両検証）
11. `fugu-villager-bridge/src/test/java/dev/fugu/villager/EquipmentOrderCoordinatorTest.java`（公開 14 引数 ctor 再開＋公開 15 引数停止サプライヤ遮断＆起動回復継続検証）
12. `fugu-villager-bridge/src/test/java/dev/fugu/villager/ShopCompanionBridgeTest.java`（未配線 fail-closed＋停止サプライヤ開閉両対応検証）
13. `fugu-villager-bridge/src/test/java/dev/fugu/villager/B309VillagerPurchaseReopenAndClaimTest.java`（新規：全6経路再開・床落ち廃止・溢れ保持・`/shop claim`・Core 照合・バーター `saveData` 失敗時の二重補償防止・OP 解決ガード等の単体テスト一式）
14. `fugu-villager-bridge/src/test/java/dev/fugu/villager/B309EquipmentAndCommandWiringTest.java`（新規：3D設備 V2 quote/commit 復元・`/shop claim`・`/fuguvillager orders` 権限/非同期スレッド安全性テスト）
15. `distribution/scripts/issue-villager-purchase-init-approval.ps1`（新規：純 7-bit ASCII PowerShell 5.1、5ファイル全不在検証＋環境束縛 V2 `purchase-orders.init-approval` 発行＋本番/実ベータ拒否ゲート）
16. `distribution/live-test/scenarios/b309-villager-purchase-reopen.mjs`（新規：RCON ゲート `OPEN`・`orders list/reconcile`・`food` 商人実購入・`/shop claim`・`orders list --all` `COMPLETED` 記録確認シナリオ）

---

## 3. 単体テスト・スクリプト安全性検証

### 3.1 Gradle 単体テスト全件再実行（`--rerun-tasks`）＆ JAR ビルド
- **実行コマンド**: `.\gradlew.bat :fugu-villager-bridge:test :fugu-villager-bridge:jar --rerun-tasks --no-daemon --console=plain`
- **結果**: **`BUILD SUCCESSFUL`** — JUnit XML 実測 **`39 suites / 339 tests / 0 failures / 0 errors / 3 skipped`**（既存スキップ 3 件のみ）
- **証跡ログ**: [unit-tests-b309-final.log](2026-12-20-B-309-evidence/unit-tests-b309-final.log)（`8,822 bytes`, `SHA-256: 7A61A0CC49A3EB7472B956FC1752D23C6FA5160298010A11B59564F5E64AD4AA`）

### 3.2 `issue-villager-purchase-init-approval.ps1` 単体安全性検証
1. **クリーン一時ディレクトリ発行**: `status=ISSUED`（exit 0）、UTF-8 BOM なし（`hasBom=false`）、LF 改行のみ（`hasCr=false`）、4 行 V2 形式（`purpose=purchase-journal-init-v1` / `environment=<exact normalized dbPath>` / `nonce=<UUID>`）確認。
2. **既存台帳ファイル残存時**: `status=JOURNAL_ALREADY_PRESENT`（exit 1）で fail-closed 拒否、ファイル未生成を確認。
3. **本番パス拒否**: `C:\Users\12100f\Desktop\26.2 - コピー` 指定時に `status=PRODUCTION_REFUSED`（exit 2）で即拒否。
4. **実ベータパス拒否**: `C:\Users\12100f\Desktop\26.2 beta` 指定時に `status=BETA_REFUSED`（exit 2）で即拒否。

---

## 4. Stage 1 隔離ライブ検証（`slot-3` 排他リース `lease-d2db3445b289`）＆ SHA-256 完全原状回復

### 4.1 事前バックアップ＆ S0 プリフライト
- `fugu-coord.ps1` 予約 `res-75488494e25a` → 排他リース `lease-d2db3445b289`（`slot-3`、`C:\Users\12100f\AppData\Local\fugu-verify\slot-3`、Paper `1125` / RCON `25577`）取得。
- ステージ前に `slot-3` の `plugins/Fugu*` 全ディレクトリ・`controller`・`.fugu-infra`・`server.properties`・`ops.json`・外部インフラ状態ディレクトリ（計 **2,501 ファイル**）および `plugins/AxMinions`・外部 claim-proof 台帳を SHA-256 マニフェスト付きで退避。
- S0 プリフライト証跡: [preflight-local.json](2026-12-20-B-309-evidence/preflight-local.json)（`SHA-256: 4277AB9197A1E0EE6CEE15B09F9261F1A8E5E43D990EF023B0C8AFA33D450F9D`、`controlEpoch=37`, `desiredState=ACTIVE`）。

### 4.2 ライブテスト 2 シナリオ × 各 2 回連続 PASS（計 4 連続 PASS・全ラン `fuguOrViaErrorCount=0`）

| ラン | シナリオ | 結果 | ステップ | `fuguOrViaErrorCount` | 検証内容と証跡 |
|---|---|---|---|---|---|
| Run 1 | `b309-villager-purchase-reopen` | **PASS** | `7/7` | **`0`** | 初回 `purchase-orders.init-approval` 消費→`purchase-orders.db`（v5）＆`.generation`＆`.init-consumed` 生成、`fuguvillager status` `purchases=OPEN pendingOrders=0`、`orders list/reconcile` 正常、`food` 商人パン×8 実購入（`-2,640` minor、パン `0->8`）、`/shop claim` 空応答、`orders list --all` で新規 `COMPLETED` 注文確認。[live-b309-run1.json](2026-12-20-B-309-evidence/live-b309-run1.json)（`SHA-256: 79BACEA437D102071DD8E67314054ACD92CAF64350E7FF02FA40709522C682D0`） |
| Run 2 | `b309-villager-purchase-reopen` | **PASS** | `7/7` | **`0`** | Paper 再起動後の既存 `purchase-orders.db` `openExisting` 再オープン＋起動時 `reconcilePendingOrdersAsync` 通過、`purchases=OPEN`、2 回目パン×8 実購入、`/shop claim` 空応答、新規 `COMPLETED` 注文追記確認。[live-b309-run2.json](2026-12-20-B-309-evidence/live-b309-run2.json)（`SHA-256: 94A5B7DAA3A88A953F46593A6E94469BD0C687F7ED11D0F161DA9EEB037A2E48`） |
| Run 1 | `villager-integrity` | **PASS** | `6/6` | **`0`** | `/fuguvillager spawn-smoke` バニラ村人に対するコイン購入（`kind=vanilla`、ダイヤモンド付与＆残高減算）およびバーター取引（`kind=barter`、石炭消費＋コイン決済→ダイヤモンド付与＆`CONSUMED_DELIVERED`→`COMPLETED`）の両成立確認。[live-villager-integrity-run1.json](2026-12-20-B-309-evidence/live-villager-integrity-run1.json)（`SHA-256: 682017BCCF7AFCD251EB181CF8ADAA5E04A56D339247385B582D2A77CE5CFA5A`） |
| Run 2 | `villager-integrity` | **PASS** | `6/6` | **`0`** | 同上 2 回目連続 PASS。[live-villager-integrity-run2.json](2026-12-20-B-309-evidence/live-villager-integrity-run2.json)（`SHA-256: B07DD706F81382E0FD1B5F9EBC04F65E88523A560AEDB3168E0B638E7CD9B02E`） |

> **補足（旧 `trader-smoke.mjs` の扱い）**: 当初候補に挙げていた旧 `trader-smoke.mjs`（`B-110c` 作成）を試走したところ、固定商人パン購入自体は成功（`fuguOrViaErrorCount=0`）したものの、同スクリプトが `B-142`（`tryReserveGlobalStock` / `tryRecordPurchase` への在庫管理移行）以前の旧仕様である村人エンティティ NBT `Offers.Recipes[0].uses` 増加を検査していたため現行仕様と乖離していることを確認した（本バッチの非ゴールに従い既存 `distribution/live-test/scenarios/trader-smoke.mjs` は編集せず維持）。固定商人 GUI 購入は `b309-villager-purchase-reopen` 2 回連続 PASS で、バニラ村人コイン購入およびバーター取引（実際に `Offers.Recipes[i].uses` 更新を伴う経路）は現行シナリオ `villager-integrity` 2 回連続 PASS で実機検証した。

### 4.3 `slot-3` ロールバック・SHA-256 完全一致復元・リース解放
- `rollback-26.2.ps1 -Target slot-3`: `ROLLBACK_EXIT=0`（Fugu プラグイン JAR 32 本・`traders.yml`・`desired-state.json` 復元）。
- `plugins/AxMinions` 復元: `AXMINIONS_MISMATCH=0`（ステージ時生成の `axminions-migration/generation-3` も除去）。
- 外部 claim-proof 台帳復元: `EXT_LEDGER_MATCH=True`（`sha256=1983ae1457c312ba9eb2ee8e45a1aaaed88f01d40c17d2eaa56d70af06bc4bff` 完全一致）。
- 追跡 2,501 ファイル SHA-256 復元検証（[slot3-restore-verification.json](2026-12-20-B-309-evidence/slot3-restore-verification.json)、`SHA-256: C77062E3E035D63451108D507C4266DAC5938032CDDA523E390385ED3D4B0D8D`）: **`ok=true` / `entryCount=2501` / `removedStray=76` / `verifyMismatch=0` / `strayAfter=0`**。
- `fugu-coord.ps1 release -LeaseId lease-d2db3445b289`: 正常解放確認（保持リース 0 件）。

---

## 5. 異種混成・独立 Read-Only パトロール 4 体結果

| パトロール | モデル | 担当範囲 | 初回判定 | 最終判定 | 指摘と対応 |
|---|---|---|---|---|---|
| **Patrol A** (`ses_d6d2ea604ffekAKxp5qh52mYoh`) | `opencode-go/muse-ember-1.1#max` | Lane A 前半（設定ゲート・`SCHEMA_VERSION=5` 不変・`dropItemNaturally` 全廃・`saveData()`・`/shop claim` 二重付与防止） | FAIL (`P1=1, P2=4`) | **PASS (`P0=0, P1=0, P2=0, P3=4`)** | バーター `playerDataSaver` 例外時の二重補償防止（`recordBarterDeliveredPendingAfterSaverFailure`＋`inMemoryDeliveredUnrecordedOrders`）、`/shop claim` 台帳リフレッシュ＆付与済みメモリガード、Companion 全スタック事前生成を修正し単体テスト追加・再監査 PASS |
| **Patrol B** (`ses_d6d2ea602ffeEgfO0FVNfa7juP`) | `opencode-go/muse-ember-1.1#max` | Lane A 後半（`activeWireCallCounts`・`lookupSinkChargeAsync` 照合・`reconcilePendingOrdersAsync`・OP `resolve` 安全性） | FAIL (`P1=2, P2=4`) | **PASS (`P0=0, P1=0, P2=1, P3=3`)** | 返金スケジューラ失敗時の future 未完了（off-main 安全完了＋起動時 30 秒タイムアウト）、OP `resolve` の wire/claim/reconcile 競合ガード＆`REJECT_NO_LOSS` 未課金証明条件、`activeWireCallCounts` 参照カウント化を修正し単体テスト追加・再監査 PASS（残 P2 1 件＝JVM クラッシュを跨ぐ `saveData` 完了後・DB 書込前の極小窓は OP `orders list/resolve` 監査対象として設計通り記録） |
| **Patrol C** (`ses_d6d2ea600ffeNFpLkWCTEjQQUm`) | `opencode-go/muse-ember-1.1#max` | Lane B＋Lane C（3D設備 V2 配線・`/shop claim` ＆ `/fuguvillager orders` 権限/スレッド安全性・`init-approval` PS 5.1 7-bit ASCII ＆パス保護） | **PASS (`P0=0, P1=0, P2=2, P3=6`)** | **PASS (`P0=0, P1=0, P2=2, P3=6`)** | P0/P1 なし。残置 P2 2 件（OP `resolve` 引数への確認フラグ追加余地、ジャンクション経由の本番別名パスは人間 OP 専用スクリプトのため運用手順で統制）は現仕様で安全のため記録 |
| **Patrol D** (`ses_d6cff0952ffe01OZ3Hc54ZUe2T`) | `opencode-go/subq-savant-1.4-free` | 異種モデル横断監査（全変更差分・CAS/ゲート/権限境界・JUnit XML 独立再集計・ライブ検証 4 証跡・`slot-3` SHA-256 復元証跡・保護パス非接触） | **PASS (`P0=0, P1=0, P2=1, P3=2`)** | **PASS (`P0=0, P1=0, P2=1, P3=2`)** | P0/P1 なし（`#max` は MCP ブリッジ 240s 上限超過のため同一モデル `#low` で 13 ツール実行完走）。JUnit `39 suites / 339 tests / 0 fail / 0 err`、live 4 JSON 全 `pass=true, fuguOrViaErrorCount=0`、`slot-3` 復元 `verifyMismatch=0, strayAfter=0`、`dropItemNaturally=0`、PS 7-bit ASCII を独立確認。残置 P2 1 件（`/shop claim` はインベントリ操作整合のためメインスレッド同期実行で短時間 I/O を伴う設計）は個人少数件のみ対象のため記録 |

---

## 6. 未検証境界（正直な明記）

1. **実クライアント Companion MOD 画面の人間目視・手触り確認**: Mineflayer ボット＋RCON ライブ検証および単体テスト（339 件）まで完了。Fabric 実クライアントでの `/shop` 3D設備カタログ購入手触り・最終目視はユーザー確認領域。
2. **B-307 Stage 2〜4**:
   - **Stage 2（ベータ統合パック一時出力確認）**: 未実施（次ステップ候補）。
   - **Stage 3（実 `C:\Users\12100f\Desktop\26.2 beta` 反映）**: ユーザー指定タイミング待ち（未接触）。
   - **Stage 4（本番 `C:\Users\12100f\Desktop\26.2 - コピー` 反映）**: その会話での明示 OK まで完全待機（未接触）。

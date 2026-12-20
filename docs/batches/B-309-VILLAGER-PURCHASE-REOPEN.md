# B-309: 村人・3D設備ショップ購入再開＆床落ち全廃・`/shop claim`・Core照合・初回承認発行導線

- **状態**: `CLOSED PASS`（2026-12-20・`main` 統合 `c10ccf51`）
- **作成日**: 2026-12-20
- **起点 `main` HEAD**: `2d11bfca7e58018836b290e3bbae0c60233a639e` / 作業ブランチ: `feat/b309-villager-purchase-reopen` / 専用 worktree: `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b309-villager-purchase-reopen`
- **対象リリース段階（B-307 4段階フロー）**: **Stage 1（検証環境で確認・問題解消）**（検証スロット `slot-3`/`slot-2` は事前バックアップ＋SHA-256 完全原状回復。実ベータ `C:\Users\12100f\Desktop\26.2 beta`・`distribution/client-installer/`・本番 `C:\Users\12100f\Desktop\26.2 - コピー` は一切未接触）
- **関連バッチ**: [B-238](B-238-NAVIGATION-WAVE-C-TRADER-3D-CATALOG-AND-UNLOCK.md) / [B-271](B-271-P0-DATA-PRESERVATION.md) / [B-307](B-307-ENVIRONMENTS-AND-BETA-RELEASE-FLOW.md)
- **設計メモ**: [2026-12-20-B-309-villager-purchase-reopen-design.md](../audits/2026-12-20-B-309-villager-purchase-reopen-design.md)
- **ユーザー確定判断（2026-12-20 18:03 / 18:11 JST）**:
  1. **案 A 採用**: 友達向けの自然な「その場受け取り」の手触りを維持しつつ、`dropItemNaturally`（床落ち）全廃＋`player.saveData()` 耐久保存＋万一の溢れ/切断商品およびバーター返却保留の本人の安全受取＋Core 読取照合＋OP 救済＋初回 `init-approval` 発行導線を整えて **① 3D設備購入（24品）** と **② 通常商品・バーター（全6経路）** を一括再開する。
  2. **並列重複の事前確認済み先行着工**: `B-304`（08:46 以降コード差分 0 の計画段階）および `B-243c-extra/d`（`distribution` 既存検証のみ）とのファイル競合を回避（`distribution` は既存ファイル無編集・新規 `issue-villager-purchase-init-approval.ps1` と新規シナリオ 1 本のみ）し、専用 worktree で先行着工・検証まで進める。
  3. **保留受取・停止スイッチ・OP照合仕様**:
     - 本人受取コマンド **`/shop claim`**（空き枠検証＋全量インベントリ付与＋`player.saveData()` 後に耐久確定・再購入ブロック解除）を追加。
     - `FuguVillagerBridge/config.yml` に緊急停止キー **`purchases-enabled: true`**（既定 `true`、緊急時のみ `false` で `B-271` 固定文言停止）を追加し、3D設備は `FuguCore/config.yml` `equipment-shop.purchases-enabled` 制御＋ `ShopCompanionBridge` V2 quote/commit 配線を復元。
     - 起動時＆OP コマンド **`/fuguvillager orders <list|reconcile|resolve>`** で Core `lookupSinkChargeAsync` 読取照合と手動救済を提供する。

---

## 1. ゴール

1. **購入受付ゲートの設定スイッチ化と V2 3D設備購入配線の復元**:
   - `FuguVillagerBridge/config.yml` に `purchases-enabled: true`（既定 `true`）を追加し、`VillagerPurchaseService.isAcceptanceStopped()` を設定連動へ変更（`false` 設定時は `B-271` の固定・非識別子ブロック文言をバイト一致で維持）。
   - `EquipmentOrderCoordinator` の公開コンストラクタ（14引数＝既定再開、15引数＝`BooleanSupplier purchaseAcceptanceStopSupplier` 注入・例外/null 時 fail-closed）を整備し、起動時回復 `recoverPendingOnStartupAsync()` の非ゲート実行を維持。
   - `ShopCompanionBridge` の `B-238` V2 装備 quote 事前発行（`ensureEquipmentState` / `equipmentTargetsForView` / `addEquipmentTargetsForTrader`）および装備購入確定（`handleEquipmentBuy`）を復元し、`plugin == null` または `purchaseService == null` 時の fail-closed 拒否を維持する。
2. **通常購入・バーター全6経路の床落ち（`dropItemNaturally`）全廃＋`player.saveData()`＋`/shop claim` 本人受取**:
   - `VillagerPurchaseService` から `dropItemNaturally` を完全撤去。Companion 数量購入（`1..16`）はインベントリ変更前に全スタックをメモリ生成（途中生成失敗時はインベントリ未変更のまま全額返金＋予約解放）し、部分配送を防止する。
   - 配送時点でプレイヤーがオンラインかつ `canFitAllMaterials` で全量収納可能な場合は、収納前スナップショット退避→全量 `addItem`（残余 0 確認）→ `player.saveData()` →（バーターは `CONSUMED_DELIVERED`）→ `runDeliveredCompletionSequence`（`delivered_at_ms` → `COMPLETED` → ログ/評判/日次進捗/音/通知）を実行する。
   - 決済確定後にインベントリ溢れ等でその場収納できない非バーター注文は地面ドロップせず、`VillagerPurchaseJournal`（`SCHEMA_VERSION = 5` DDL 完全維持）へ受取待ち商品スナップショット（`reason = "delivery_held_for_claim"`）として耐久保管し、バーター溢れ時はコイン返金（`REFUND_PENDING`）＋消費材料保持（`ACQUIRED_PENDING_RETURN`）へ安全遷移する。
   - プレイヤーコマンド `/shop claim` がオンライン本人の受取可能注文（保管商品および確定済み返却待ちバーター材料）を空き枠検証→全量付与→`player.saveData()`→ジャーナル確定→ブロック解除する（通信中 RPC がある間は競合防止のため待機案内）。
3. **Core 台帳との自動/手動照合と OP 管理コマンド**:
   - 起動時（`scheduleEquipmentRecovery`）および `/fuguvillager orders reconcile [orderId|player]` で Core `CurrencyService.lookupSinkChargeAsync`（単一ライター FIFO 直列読取）と照合し、未課金確定（`NOT_FOUND`）の `PREPARED` 注文は `REJECTED`（材料保持バーターは `/shop claim` 受取可能化）、課金確定（`FOUND + COMMITTED`）の未配送注文や未確認 `REFUND_PENDING` 注文は固定派生 `refundKey` で冪等返金へ収束、`delivered_at_ms != null` の記録未完注文は `COMPLETED` へ収束させる。
   - 自動推測を行わない曖昧状態（`ACQUISITION_PENDING`/`ACQUISITION_UNKNOWN`・旧 `RETURN_CONFIRMED` 等）向けに OP 厳格権限（`adminStrict`）の `/fuguvillager orders <list|reconcile|resolve>` を追加する。
4. **クリーン環境向け初回 `purchase-orders.init-approval` 正規発行スクリプト**:
   - `distribution/scripts/issue-villager-purchase-init-approval.ps1` を新設し、5ファイル（`.db` / `.db.generation` / `.init-consumed` / `-wal` / `-shm`）全不在を厳格確認したうえで環境束縛 V2 承認ファイル（UTF-8 BOM なし・LF 4行・新規 UUID nonce）を発行する。本番 `Desktop\26.2 - コピー` および実ベータ `Desktop\26.2 beta` への誤発行を `-LiteralPath` 完全一致ゲートで遮断する。

## 2. 非ゴール

- 商品価格・税率・交渉割引率・在庫上限・評判閾値・3D設備カタログ内容の変更。
- `VillagerPurchaseJournal` `SCHEMA_VERSION = 5` の SQLite DDL・テーブル/インデックス構造の変更、および旧 v4 以前 DB の自動マイグレーション。
- `TraderDeliveryService`（日次納品クエスト）の仕様変更。
- 実ベータ `C:\Users\12100f\Desktop\26.2 beta`、`distribution/client-installer/`（`pins.json` 含む）、本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`secrets/`、人 OP 名 5 名への接触、および作業ブランチ上での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 編集。

## 3. 仕様変更に伴う既存テスト更新対象と根拠

| テストファイル | 変更内容と根拠 |
|---|---|
| `B271PurchaseAcceptanceGateTest.java` | `B-271` では常時停止ハードコード `isPurchaseAcceptanceStopped() == true` を前提としていたため、既定 `false`（再開）の確認と、テスト用停止指定 `new VillagerPurchaseService(journal, true)`（＝`purchases-enabled: false` 緊急停止相当）での全固定文言・非識別子・副作用ゼロ契約維持の両方を検証するよう更新 |
| `EquipmentOrderCoordinatorTest.java` | 公開 14 引数 ctor が既定再開（Core `ControlContext` 準拠）になったことに合わせ、公開 14 引数 ctor での見積/購入成立と、公開 15 引数 `BooleanSupplier` ctor（`() -> true` / 例外送出）での `PURCHASES_DISABLED` 副作用ゼロ遮断＆起動時回復継続の両方を検証するよう更新 |
| `ShopCompanionBridgeTest.java` | `equipmentPurchaseBlocked()` 静的常時 `true` 前提の 1 件を、`new ShopCompanionBridge(null, null)`（未配線 fail-closed）および停止サプライヤ `true`/`false` 両対応の検証へ更新（既存の `handleBuy`/`handleEquipmentBuy`/`ensureEquipmentState` fail-closed 3 テストはそのまま維持） |

## 4. 手順 / レーン分割（ファイル完全非重複）

1. **Lane A（ジャーナル操作・通常購入/バーター床落ち全廃・`/shop claim`・Core照合 — `opencode-go/muse-ember-1.1#max`）**:
   - `fugu-villager-bridge/src/main/resources/config.yml`
   - `fugu-villager-bridge/src/main/java/dev/fugu/villager/VillagerPurchaseJournal.java`
   - `fugu-villager-bridge/src/main/java/dev/fugu/villager/VillagerPurchaseService.java`
   - `fugu-villager-bridge/src/test/java/dev/fugu/villager/B271PurchaseAcceptanceGateTest.java`
   - `fugu-villager-bridge/src/test/java/dev/fugu/villager/B309VillagerPurchaseReopenAndClaimTest.java`（新規）
2. **Lane B（3D設備 V2 配線復元・プラグイン起動照合・`/shop claim` ＆ `/fuguvillager orders` — `opencode-go/muse-ember-1.1#max`）**:
   - `fugu-villager-bridge/src/main/java/dev/fugu/villager/EquipmentOrderCoordinator.java`
   - `fugu-villager-bridge/src/main/java/dev/fugu/villager/ShopCompanionBridge.java`
   - `fugu-villager-bridge/src/main/java/dev/fugu/villager/FuguVillagerBridgePlugin.java`
   - `fugu-villager-bridge/src/main/java/dev/fugu/villager/ShopCommand.java`
   - `fugu-villager-bridge/src/main/java/dev/fugu/villager/FuguVillagerCommand.java`
   - `fugu-villager-bridge/src/main/resources/plugin.yml`
   - `fugu-villager-bridge/src/test/java/dev/fugu/villager/EquipmentOrderCoordinatorTest.java`
   - `fugu-villager-bridge/src/test/java/dev/fugu/villager/ShopCompanionBridgeTest.java`
   - `fugu-villager-bridge/src/test/java/dev/fugu/villager/B309EquipmentAndCommandWiringTest.java`（新規）
3. **Lane C（初回 `init-approval` 正規発行スクリプト＆ライブ検証シナリオ — `opencode-go/muse-ember-1.1#max`）**:
   - `distribution/scripts/issue-villager-purchase-init-approval.ps1`（新規）
   - `distribution/live-test/scenarios/b309-villager-purchase-reopen.mjs`（新規）

## 5. 完了条件

- [x] `:fugu-villager-bridge:test --rerun-tasks --no-daemon` 全件 PASS（39 suites / 339 tests / 失敗 0・エラー 0）＋ `:fugu-villager-bridge:jar` 成功
- [x] `issue-villager-purchase-init-approval.ps1` の単体検証（5ファイル全不在時の V2 生成＆Java `VillagerPurchaseJournal.initializeNew` 消費確認、既存ファイル存在時の fail-closed 拒否、本番/実ベータパス拒否）PASS
- [x] 予約キュー経由の検証スロット（`slot-3`、`lease-d2db3445b289`）で事前 SHA-256 バックアップ（2,501 ファイル）のうえ、`b309-villager-purchase-reopen` **2 回連続 PASS** ＋ 既存バニラ村人購入＆バーター回帰 `villager-integrity` **2 回連続 PASS**（全 4 ラン `fuguOrViaErrorCount=0`；旧 `trader-smoke.mjs` は `B-142` 以前の村人 NBT `Offers.Recipes[0].uses` 前提であることを確認し非ゴールに従い無編集維持）＋ SHA-256 完全原状回復（`verifyMismatch=0 / strayAfter=0`）＆リース解放
- [x] 異種混成・独立 Read-Only パトロール 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free` × 1）全員 **`P0=0 / P1=0`**
- [x] 検証記録 [2026-12-20-B-309-verification.md](../audits/2026-12-20-B-309-verification.md) 作成、完了後 `merge` リース＋`check-main-clean` 経由で `main` 統合・`CLOSED PASS` 化

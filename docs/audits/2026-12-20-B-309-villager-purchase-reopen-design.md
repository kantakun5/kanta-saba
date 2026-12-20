# B-309 技術設計メモ — 村人・3D設備ショップ購入再開＆床落ち全廃・`/shop claim`・Core照合・初回承認発行導線

作成日: 2026-12-20  
対象バッチ: [B-309-VILLAGER-PURCHASE-REOPEN.md](../batches/B-309-VILLAGER-PURCHASE-REOPEN.md)

---

## 1. レーン間の固定メソッド契約（Lane A ⇄ Lane B 境界）

Lane A と Lane B を完全非重複ファイルで並列実装するため、以下の public / package-private シグネチャを固定契約とする（名前・引数・戻り値を一字一句一致させること）。

### 1.1 `VillagerPurchaseService`（Lane A 実装 → Lane B 参照）

1. **購入受付ゲート**:
   - `public boolean isAcceptanceStopped()`
     - インスタンスの `BooleanSupplier acceptanceStoppedSupplier` を評価する（例外または supplier null は fail-closed で `true`）。
     - 本番コンストラクタ `VillagerPurchaseService(FuguVillagerBridgePlugin)` / `VillagerPurchaseService(FuguVillagerBridgePlugin, VillagerPurchaseJournal)` では `() -> plugin == null || !plugin.getConfig().getBoolean("purchases-enabled", true)` を設定する。
     - テスト専用コンストラクタ `VillagerPurchaseService(VillagerPurchaseJournal journal, boolean gateStoppedTestOnly)` では `() -> gateStoppedTestOnly` を設定する。
   - `static boolean isPurchaseAcceptanceStopped()`
     - 既定値 `false` を返す（`B-271` のハードコード `true` を解除。個別サービスの緊急停止判定はすべてインスタンス `isAcceptanceStopped()` または `BooleanSupplier` を使う）。
   - `String purchaseAcceptanceStoppedMessageForPlayer(UUID playerUuid)`（既存維持: `purchases-enabled: false` 時に使用）。

2. **本人受取 `/shop claim`**:
   - `public record ClaimSummary(int claimedOrders, int claimedStacks, int remainingClaimable, int remainingReconciling, String message) {}`
   - `public ClaimSummary claimPendingForPlayer(Player player)`
     - メインスレッド専用。`player == null || !player.isOnline()` の場合は副作用ゼロで `new ClaimSummary(0, 0, 0, 0, "オンラインのプレイヤーのみ実行できます")`。
     - ジャーナル未初期化（`!isChargeSendAllowed(journal, journalUnavailable)`）時は `"現在購入台帳が利用できないため受け取れません"`。
     - `activeWireCalls.contains(player.getUniqueId())` または `claimingPlayers` CAS 失敗時は `"決済処理の応答待ちです。数秒後にもう一度 /shop claim をお試しください"`。

3. **Core 台帳照合（起動時＆OPコマンド共用）**:
   - `public record ReconcileSummary(int inspected, int resolved, int awaitingClaim, int manualReview, int errors, List<String> details) {}`
   - `public CompletableFuture<ReconcileSummary> reconcilePendingOrdersAsync(String filterOrderIdOrPlayerUuidOrNull)`
     - `filterOrderIdOrPlayerUuidOrNull` が `null` または空文字なら全保留注文（`journal.listPending()`）、指定時は `orderId` 完全一致または `playerUuid` 完全一致（大小無視 UUID 正規化対応）のみを対象とする。
     - ジャーナル未初期化時は即座に `errors=1` の `ReconcileSummary` を completedFuture で返す。

4. **OP 手動解決**:
   - `public enum OperatorResolveAction { COMPLETE_DELIVERED, REJECT_NO_LOSS, ENABLE_MATERIAL_CLAIM, MARK_MATERIAL_RETURNED }`
   - `public record OperatorResolveResult(boolean ok, String message) {}`
   - `public OperatorResolveResult resolveOrderByOperator(String orderId, OperatorResolveAction action, String operatorName, String reason)`

### 1.2 `VillagerPurchaseJournal`（Lane A 実装、`SCHEMA_VERSION = 5` DDL 完全不変）

`purchase_orders`（17列）・`purchase_journal_meta`（6列）・インデックス・`SCHEMA_VERSION = 5`・`EXPECTED_TABLE_SQL` は **1文字も変更しない**。

1. **定数と `OrderRecord` 補助判定**:
   - `public static final String DELIVERY_HELD_FOR_CLAIM_REASON = "delivery_held_for_claim";`
   - `public static final String DELIVERY_CLAIMED_SAVED_REASON = "delivery_claimed_saved";`
   - `public static final String MATERIAL_RETURN_CLAIMED_SAVED_REASON = "material_return_claimed_saved";`
   - `OrderRecord.hasDeliveryClaimPending()`:
     ```java
     public boolean hasDeliveryClaimPending() {
         return state == State.CHARGE_CONFIRMED
                 && deliveredAtMsOrNull == null
                 && !"barter".equals(kind)
                 && materialReturnState == MaterialReturnState.NONE
                 && DELIVERY_HELD_FOR_CLAIM_REASON.equals(reason)
                 && consumedMaterialsSnapshot != null
                 && !consumedMaterialsSnapshot.isBlank();
     }
     ```
   - 旧 `MaterialReturnState.RETURN_CONFIRMED` の `blocksTerminalTransition() == true` および書込元ゼロ契約は **100% 維持**する。

2. **追加するトランザクション遷移メソッド（すべて `inTransaction(true, ...)`＋同一接続読戻し確認）**:
   - `public boolean holdDeliveryForClaim(String orderId, String deliverySnapshot, String reason, long updatedAtMs)`:
     - `deliverySnapshot` 非空必須。`WHERE order_id=? AND state='CHARGE_CONFIRMED' AND delivered_at_ms IS NULL AND kind<>'barter' AND material_return_state='NONE' AND consumed_materials_snapshot=''` で `consumed_materials_snapshot=?, reason=?, updated_at_ms=?` を更新（既に同一 snapshot＋`DELIVERY_HELD_FOR_CLAIM_REASON` が入っていれば冪等 `true`）。
   - `public boolean markMaterialReturnClaimedSaved(String orderId, String playerUuid, String reason, long updatedAtMs)`:
     - 本人 `/shop claim` で全量付与＋`player.saveData()` 成功後に呼ぶ。
     - `WHERE order_id=? AND player_uuid=? AND state IN ('PREPARED','REFUND_PENDING') AND consumed_materials_snapshot<>'' AND material_return_state IN ('ACQUIRED_PENDING_RETURN','PENDING_RETURN')` で `material_return_state='NONE', reason=?, updated_at_ms=?` に更新する（`consumed_materials_snapshot` は監査証跡として消去せず保持。`material_return_state='NONE'` になるため `hasMaterialReturnObligation()` と `blocksTerminalTransition()` が `false` になり、二重受取が不可能かつ直後の `REJECTED`/`REFUNDED` 終端遷移が可能になる）。
   - `public boolean resolveOperatorMaterialReturned(String orderId, String reason, long updatedAtMs)`:
     - OP `MARK_MATERIAL_RETURNED` 用。`WHERE order_id=? AND state IN ('PREPARED','CHARGE_CONFIRMED','REFUND_PENDING') AND material_return_state IN ('ACQUIRED_PENDING_RETURN','PENDING_RETURN','RETURN_CONFIRMED')` で `material_return_state='NONE', reason=?, updated_at_ms=?`。
   - `public boolean resolveOperatorNotAcquired(String orderId, String reason, long updatedAtMs)`:
     - OP `REJECT_NO_LOSS` 用。`WHERE order_id=? AND state='PREPARED' AND material_return_state IN ('ACQUISITION_PENDING','ACQUISITION_UNKNOWN')` で `material_return_state='NOT_ACQUIRED', reason=?, updated_at_ms=?`。
   - `public boolean resolveOperatorEnableMaterialClaim(String orderId, String reason, long updatedAtMs)`:
     - OP `ENABLE_MATERIAL_CLAIM` 用。`WHERE order_id=? AND state='PREPARED' AND consumed_materials_snapshot<>'' AND material_return_state IN ('ACQUISITION_PENDING','ACQUISITION_UNKNOWN')` で `material_return_state='ACQUIRED_PENDING_RETURN', reason=?, updated_at_ms=?`。

---

## 2. 床落ち全廃・`saveData()`・`/shop claim` 詳細フロー（Lane A）

### 2.1 `deliverItem`（`dropItemNaturally`）の全廃
- `VillagerPurchaseService` から `dropItemNaturally` を完全削除する。
- プレイヤーデータ保存フック `Consumer<Player> playerDataSaver`（既定 `Player::saveData`、単体テストで注入・呼出回数検証・例外注入可能）を設ける。
- 非バーター 5 経路（`fixed`, `potion`, `cooking`, `vanilla`, `companion`）の配送:
  1. `tryCompanionBuy` はループ内で 1 個ずつ `deliverItem` せず、先に `qty` 個すべての `ItemStack` を `List<ItemStack> generated` に生成する。もし途中で `give == null` が発生した場合は、まだ 1 個もプレイヤーへ渡していないため `totalPrice` 全額の `refundWithConfirmationJournaled`（`refundIdempotencyKey(idem, 0)`）＋全予約ロールバックを実行して安全終了する。
  2. `attemptImmediateDeliveryOrHold(Player player, String orderId, List<ItemStack> stacks)`:
     - `player != null && player.isOnline()` かつ `canFitAllMaterials(Arrays.asList(player.getInventory().getStorageContents()), stacks)` が `true` の場合:
       - `storageContents` のクローン退避 → `addItem`（万一 `leftover` が非空または例外なら `setStorageContents` で完全巻き戻しして保管分岐へフォールバック）→ `playerDataSaver.accept(player)`。
       - もし `playerDataSaver` が例外を送出した場合、メモリ上のインベントリには既にアイテムが入っているため、巻き戻しや再配布は行わず `markPurchaseDeliveredPending(orderId)` を試みて `DELIVERED_PENDING`（記録照合待ち）として保持する（二重付与ゼロ）。
       - `playerDataSaver` 成功時は `DELIVERED_SAVED` を返し、既存の `runDeliveredCompletionSequence` を実行する。
     - オフラインまたは空き枠不足の場合:
       - `encodeConsumedMaterials(stacks)` でシリアライズし `journal.holdDeliveryForClaim(orderId, snapshot, DELIVERY_HELD_FOR_CLAIM_REASON, now)` を記録（`pendingOrders` 更新）。
       - オンラインなら `"インベントリに空きがないため商品を保管しました。空き枠を作って /shop claim で受け取れます"`（Companion は `finishBuy(notifyOnDone, false, ...)`）を通知し、注文を保留維持する。
- バーター 2 経路（`settleItemOnly` / `afterBarter`）の配送:
  - 配送直前に `player.isOnline()` かつ `canFitAllMaterials(storageContents, List.of(delivered))` を確認する。
  - 収納可能なら退避→`addItem`（残余 0）→`playerDataSaver.accept(player)`→`markPurchaseMaterialsDelivered`→`runDeliveredCompletionSequence`。
  - 収納不可なら地面ドロップせず:
    - 有料バーター（`afterBarter`）: 村人不在時と同じ `refundWithConfirmationJournaled(..., coinMinor, "villager_barter_refund", refundIdempotencyKey(chargeIdempotencyKey, 0), () -> holdMaterialReturnUnconfirmedOrThrow(journalOrderId), ...)` を実行し、コイン返金＋材料 `/shop claim` 保管とする。
    - 0コインバーター（`settleItemOnly`）: `transitionPurchaseOrder(orderId, State.REFUND_PENDING, refundKey, 0L, "item_only_barter_inventory_full")` → `markPurchaseCoinRefundConfirmed(player.getUniqueId(), orderId, refundKey, 0L)` → `beginPurchaseMaterialReturn(orderId)` で `/shop claim` 受取可能状態へ安全遷移する。

### 2.2 通信中 RPC と保留ブロックの分離 & 再購入時の案内文言
- `Set<UUID> activeWireCalls = ConcurrentHashMap.newKeySet()` を追加し、`postSinkChargeAsync` / `postSourceRewardAsync` の送出直前からメインスレッドコールバック完了（または同期送出失敗）までの間だけ `playerUuid` を登録する。
- 通常稼働時（`!isAcceptanceStopped()`）にプレイヤーが新規購入を試みた際、`!activeWireCalls.contains(playerUuid) && hasPendingPurchase(playerUuid)` であれば、単なる `"購入処理中です…"` ではなく:
  - 受取可能な注文（`hasDeliveryClaimPending()` または受取可能バーター材料）がある場合: `"保留中の受取品・返却材料があります。空き枠を作って /shop claim を実行してください"`
  - それ以外の照合待ち注文がある場合: `"前回の取引を照合中です。しばらく待つかスタッフへお知らせください"`
  を返す（注文ID・UUID・パス等の内部識別子は一切含めない）。

### 2.3 `/shop claim` の受取判定条件
`OrderRecord` が本人（`player.getUniqueId().toString().equals(record.playerUuid())`）に属し、以下のいずれかを満たすとき受取対象とする:
1. **保管商品**: `record.hasDeliveryClaimPending()`
   - 空き枠確認 → `addItem` → `playerDataSaver` → `markPurchaseDeliveredPending` → `markPurchaseCompleted(orderId)`。
2. **返却待ちバーター材料**: `record.hasMaterialReturnObligation()` かつ（`record.state() == State.REFUND_PENDING` または `(record.state() == State.PREPARED && MATERIAL_RETURN_UNCONFIRMED_REASON.equals(record.reason()))`）
   - ※ `state == PREPARED` で `reason == "materials_acquired_pending_return"`（課金成否がまだ Core 未照合）の注文は、先に Core 照合で課金有無を確定させるため未照合のままでは返却しない。
   - 空き枠確認 → `addItem` → `playerDataSaver` → `journal.markMaterialReturnClaimedSaved(...)` →
     - `state == PREPARED` なら `transitionPurchaseOrder(orderId, State.REJECTED, null, null, "rejected_uncharged_materials_claimed_saved")`
     - `state == REFUND_PENDING && (record.isCoinRefundConfirmed() || Long.valueOf(0L).equals(record.refundPriceMinorOrNull()))` なら `transitionPurchaseOrder(orderId, State.REFUNDED, null, null, "refund_and_materials_claimed_saved")`
     - コイン返金未確定の `REFUND_PENDING` なら `pendingOrders` を更新してコイン返金照合のみ継続。

---

## 3. Core 照合エンジン（`lookupSinkChargeAsync`）と OP コマンド（Lane A & Lane B）

### 3.1 `kind` → Core `chargeReason` / `refundReason` 決定表
- `fixed`, `potion`, `cooking`, `companion` → charge: `"trader_buy"` / refund: `"trader_buy_refund"`
- `vanilla` → charge: `"villager_oracle_buy"` / refund: `"villager_oracle_buy_refund"`
- `barter` → charge: `"villager_barter"` / refund: `"villager_barter_refund"`

### 3.2 自動照合ルール（`reconcilePendingOrdersAsync`）
`activeWireCalls` に含まれるプレイヤーの注文はスキップする。
1. `PREPARED`:
   - `isMaterialNotAcquired()` → `REJECTED`（`"reconciled_not_acquired"`）。
   - `hasUnresolvedMaterialAcquisition()` → 自動推測禁止（`manualReview++`）。
   - `hasMaterialReturnObligation() && MATERIAL_RETURN_UNCONFIRMED_REASON.equals(reason)` → 本人 `/shop claim` 待ち（`awaitingClaim++`）。
   - `priceMinor <= 0` → `manualReview++`。
   - `priceMinor > 0` → `CurrencyService.lookupSinkChargeAsync(new ChargeLookupRequest(IdempotencyKey(chargeKey), PlayerId(playerUuid), currencyId.value(), UNUSED_SINK.value(), priceMinor, chargeReason))`:
     - `NOT_FOUND`: 未課金確定。`hasMaterialReturnObligation()` なら `beginPurchaseMaterialReturn(orderId)` で `/shop claim` 可能化して `awaitingClaim++`、材料なし（`NONE`）なら `REJECTED`（`"reconciled_uncharged_not_found"`）でブロック解除（`resolved++`）。
     - `FOUND` + `COMMITTED`: 課金済み確定。`markPurchaseChargeConfirmed` → `refundWithConfirmationJournaled`（材料義務ありなら `holdMaterialReturnUnconfirmedOrThrow` 併用）で固定 `refundKey` 返金へ遷移。
     - その他（`PAYLOAD_MISMATCH` / `UNSUPPORTED` / `ERROR` / 非 `COMMITTED`）: fail-closed 保全（`manualReview++` または `errors++`）。
2. `CHARGE_CONFIRMED`:
   - `isDeliveredPending() && !blocksTerminalTransition()` → `COMPLETED`（`"reconciled_delivered_pending"`）でブロック解除（`resolved++`）。
   - `hasDeliveryClaimPending()` → 本人 `/shop claim` 待ち（`awaitingClaim++`）。
   - その他未配送（`deliveredAtMsOrNull == null`） → 固定 `refundKey`・`priceMinor` で `refundWithConfirmationJournaled`（バーター材料ありなら `holdMaterialReturnUnconfirmedOrThrow`）を実行。
3. `REFUND_PENDING`:
   - `!isCoinRefundConfirmed()`: `refundPriceMinor = refundPriceMinorOrNull != null ? refundPriceMinorOrNull : priceMinor` を固定 `refundKey` で `refundWithConfirmation` 再送 → `CONFIRMED` なら `markPurchaseCoinRefundConfirmed` → `!blocksTerminalTransition()` なら `REFUNDED`（`resolved++`）、材料義務残存なら `awaitingClaim++`。
   - `isCoinRefundConfirmed()`:
     - `!blocksTerminalTransition()` → `REFUNDED`（`"reconciled_refund_confirmed"`、`resolved++`）。
     - `hasMaterialReturnObligation()` → 本人 `/shop claim` 待ち（`awaitingClaim++`）。
     - その他（旧 `RETURN_CONFIRMED` 等） → `manualReview++`。

### 3.3 コマンド仕様（Lane B）
- `/shop claim`: `ShopCommand` に追加（Tab補完 `search`, `sell`, `classic`, `claim`）。`plugin.purchaseService().claimPendingForPlayer(player)` を呼び `summary.message()` を送信。
- `/fuguvillager orders <list|reconcile|resolve>`（`adminStrict(sender)` 必須）:
  - `/fuguvillager orders list [player|--all]`: 保留注文（`--all` 時は全注文末尾30件）を一覧表示。
  - `/fuguvillager orders reconcile [orderId|player]`: `reconcilePendingOrdersAsync` を呼び完了時に件数サマリーを送信。
  - `/fuguvillager orders resolve <orderId> <complete-delivered|reject-no-loss|enable-material-claim|mark-material-returned> <reason...>`: `resolveOrderByOperator` を呼び監査ログ出力＋結果送信。
- `/fuguvillager status`: 購入受付状態（`OPEN` / `STOPPED_BY_CONFIG` / `FAIL_CLOSED_NO_JOURNAL`）と保留注文件数を追記。

---

## 4. `EquipmentOrderCoordinator` と `ShopCompanionBridge` の復元契約（Lane B）

- `EquipmentOrderCoordinator`:
  - 公開 14 引数 ctor は `() -> false`（既定再開）へ委譲。
  - 公開 15 引数 ctor `EquipmentOrderCoordinator(..., Logger logger, BooleanSupplier purchaseAcceptanceStopSupplier)` を新設（`FuguVillagerBridgePlugin` は `() -> !getConfig().getBoolean("purchases-enabled", true)` を渡す。supplier が `null` または例外送出時は fail-closed `true`）。
  - テスト互換 package-private 15 引数 `boolean enforceGateForTest` ctor は `enforceGateForTest ? () -> true : () -> false` へ委譲。
- `ShopCompanionBridge`:
  - `ShopCompanionBridge(FuguVillagerBridgePlugin plugin, TraderHaggleService haggleService)` は `() -> plugin == null || plugin.purchaseService() == null || plugin.purchaseService().isAcceptanceStopped()` をゲート条件とする（`plugin == null` の単体テストでは fail-closed `true`、本番起動時は `config.yml` の `purchases-enabled` に追随）。テスト用 package-private ctor `ShopCompanionBridge(FuguVillagerBridgePlugin plugin, TraderHaggleService haggleService, BooleanSupplier purchaseBlockedSupplier)` も用意する。
  - `B-238`（コミット `bdcdd5ab` 時点）の `handleEquipmentBuy`・`ensureEquipmentState`・`equipmentTargetsForView`・`addEquipmentTargetsForTrader` を完全復元し、先頭でインスタンス `isEquipmentPurchaseBlocked()` を検査する。

---

## 5. 初回承認発行スクリプト `issue-villager-purchase-init-approval.ps1`（Lane C）

- パラメータ: `[Parameter(Mandatory=$true)][string]$Target`, `[switch]$AllowBeta`, `[switch]$Json`。
- 保護ゲート（`-LiteralPath` / `[System.IO.Path]::GetFullPath` 完全一致比較、ワイルドカード禁止）:
  - 本番 `C:\Users\12100f\Desktop\26.2 - コピー`（およびその配下）は常時無条件で拒否（exit 2）。
  - 実ベータ `C:\Users\12100f\Desktop\26.2 beta`（およびその配下）は `-AllowBeta` 明示時のみ許可、未指定時は拒否（exit 2）。
- 5ファイル厳格不在チェック:
  - `<Target>\plugins\FuguVillagerBridge` 配下の `purchase-orders.db`, `purchase-orders.db.generation`, `purchase-orders.init-consumed`, `purchase-orders.db-wal`, `purchase-orders.db-shm` がすべて存在しないこと（symlink / directory も含め `Test-Path -LiteralPath` 偽）を確認。1つでも存在すれば一切書き込まず exit 1 で拒否（既設環境の DB 消失を新規環境と誤認させない）。
- V2 ファイル出力:
  - `environment=<GetFullPath of purchase-orders.db>`、`purpose=purchase-journal-init-v1`、`nonce=<小文字UUID v4>` の4行 LF（`\n`）・UTF-8 BOM なしで `purchase-orders.init-approval` を出力する。

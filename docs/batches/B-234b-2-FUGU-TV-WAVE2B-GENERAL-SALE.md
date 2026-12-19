# B-234b-2: Fugu TV Wave 2B — 一般販売・建築士トビ棚統合・`/menu` 公開・FTC1 購入配線・公開履歴最小形

- **作成日**: 2026-12-19
- **状態**: CLOSED（ゲート 1〜2 PASS・ゲート 3 PASS・ゲート 4 main 統合済み `c47341a2`）
- **親計画**: [B-234-FUGU-TV-FIRETV-SYNC-WATCH.md](B-234-FUGU-TV-FIRETV-SYNC-WATCH.md)（Wave 2B）
- **前提**: B-234b Wave 2A 完了済み（`CLOSED`・`main` 統合 `3f2161c8`）
- **分析メモ**: [2026-12-19-B-234b-2-analysis.md](../audits/2026-12-19-B-234b-2-analysis.md)
- **基準 `main`**: `42401da2`（2026-12-19）
- **ブランチ / Worktree**: `feat/b234b2-wave2b` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b234b2-wave2b`
- **レーン ID**: `ses_d8acd3290ffeWQBldAwvYAIPb6`
- **変更予定モジュール**: `fugu-tv`, `fugu-command-hub`, `fugu-core-api`, `fugu-core-plugin`, `fugu-villager-bridge`, `distribution`, `docs`（`fugu-tv-core` は変更なし予定、`settings.gradle.kts` は変更不要）

---

## 0. ユーザー確認済み決定（2026-12-19）

| 論点 | 決定 |
|---|---|
| **2B のスコープ** | **販売＋公開履歴まで**。一般販売・建築士トビ棚統合・FTC1 購入配線・`/menu` 公開・公開履歴最小形を `B-234b-2` に含める。自動返金/郵便再送・管理者無返却削除は別バッチへ分離。管理者発行は仕様確認後に別バッチ。 |
| **購入品の設置トークン** | **注文由来トークン束縛（案A）**。コーディネータが TV 3 安定キーにも注文 ID を渡し、TV プロバイダが注文由来の決定的 `placement_token` を刻印する。 |
| **FTC1 の quoteId 受け渡し** | **サーバ側セッション保持（案ii）**。`RequestQuote` の結果をサーバが `requestId` に紐付けて保持し、`SubmitOrder` はサーバ保持値で照合する。`detailOrEmpty` に quoteId・注文 ID を載せず、既存ワイヤ契約（厳密 20 定数・`TvActionResultFrame` 10 キー）を維持する。 |

### 固定前提（親計画の確定値・変更なし）

- **価格**: 1×1 卓上小型モニター **5,000C** / 3×2 リビングワイド **15,000C** / 4×3 シアター大画面 **30,000C**（全額 100% SINK、scale=2 で 500,000 / 1,500,000 / 3,000,000 minor）。
- **個人上限**: 全サイズ合計 **3 台**（**設置時**判定のまま。購入時には上限を課さない）。
- **`providerId`**: B-238 慣例のハイフン表記 **`fugu-tv`**、所有商人 **`blocks`**、安定キー接頭辞 **`EQ:fugu-tv:`**（`TvFurnitureSpec.PROVIDER_ID="fugu_tv"` は `tv_orders.provider_id` 用の内部値として残す）。
- **検証 JAR / 検証ハーネス**: 存続維持（`VerifyEphemeralPurchaseGate`・`TvVerifyExtension`・`tv_verify_funding_ops`・検証コマンド・検証 2 環境）。検証 JAR では一般販売・公開履歴は設定追随させず、従来どおり検証系のみ。
- **外部カタログ**: 実取得・メタデータ検索は 2B では行わない（設定キー・分類のみ現状維持、Wave 3/4 へ）。
- **公開履歴の既定値**: 既存 `config.yml` の `max-entries: 50` / `retention-days: 30` をそのまま使用（新規の数値追加なし）。

---

## 1. スコープ

### 1.1 含むもの

1. **B-238 共通購入基盤への接続**: `TraderEquipmentProvider` 実装（3 SKU・100% SINK・`buildUnitItemBytes`・`checkEligibility`）と `ServicesManager` 登録、`TraderEquipmentRegistry` allowlist/プラグイン名/表示名、`EquipmentProtectionPolicy` 安定キー、`PaperMailboxItemPayloadVerifier` の固定表 3 品追加。
2. **注文由来トークン束縛（案A）**: `EquipmentOrderCoordinator` のダミー限定 origin 付与を TV 3 安定キーへ拡張し、TV プロバイダが決定的トークンを刻印。設置時発行元解決に B-238 品の `GENERAL_ORDER` 経路を追加（初回設置消費・上限 3 台・ゼロロスト回収は既存維持）。
3. **FTC1 購入配線（サーバ側）**: `TvSubscriptionManager` S3 の Wave 2A 一括拒否を `TvTraderPurchaseBridge` 委譲へ置換。`RequestQuote` / `SubmitOrder` / `QueryOrderStatus` を B-238 `TraderEquipmentService` へ接続。TV 独自 S2C 購入応答 Magic・フレーム拡張は追加しない。クライアント UI は Wave 3 のため 2B はサーバ側＋raw-wire テストで完結。
4. **`/menu` 公開**: `HubCatalog` へ `fugu_tv` エントリ追加（カテゴリ `social`）、`TvHubPanelProvider` を実ビュー化（設置数・トビ解放・3 サイズ価格・見積→確定の 2 段階購入）。
5. **公開履歴（最小形）**: 再生開始時に `TvPublicHistoryPolicy` 適格（`VERIFIED_PUBLIC && !liveHint`）な共有メディアを `tv_public_history` へ記録（単一 writer 経由・重複排除・上限/保持日数剪定）、`QueryHomePage`（`TvCatalogService.homeViews`）へ露出。
6. **一般販売用の実機検証**: 新ライブシナリオ（一般 JAR・`/shop` トビ棚＋FTC1 raw-wire→claim→設置→回収→上限→公開履歴）を 2 回連続 PASS、検証ハーネス回帰 1 回以上 PASS。

### 1.2 含まないもの（封止維持・別バッチ）

- **自動返金 / 中断後郵便自動再送**（`AUTO_REFUND`）: 封止維持。`TvPurchaseService.refundOrderSealed` / `resendSealed`、`TvEconomyBridge.refundApiInvocations=0` は変更しない。B-238 は課金＋郵便権生成が 1-TX のため「課金済み配送失敗」の窓が消え、配送不成立は `MANUAL_REVIEW` / `RECONCILING` の隔離＋手動窓口とする（Core 返金 API 新設を伴うため別バッチ）。
- **管理者無返却削除**（`ADMIN_NO_RETURN` / `--no-return`）: 封止維持。`TvCommand`・`TvFurnitureManager.tryAdminRemoveByConsole` の拒否を残す。`tv_furniture_ops` の CHECK 拡張と `user_version=1→2` 移行が必要なため別バッチ（`B-234b-3` 候補）。
- **管理者発行**（`ADMIN_ISSUE`）: コマンド未実装のまま。解放要否・上限計上・監査仕様を確認後に別バッチ。
- **外部カタログ実取得**（`EXTERNAL_CATALOG`）: 実 DNS/HTTP なし。`TvCatalogService.classify` の現状維持。
- **Wave 3 Companion UI**: Fire TV ホーム・TV 購入 UI クライアント配線。
- **スキーマ移行**: なし（`user_version=1` のまま、新テーブル/列なし）。

---

## 2. 確定設計

### 2.1 Feature 解禁マトリクス

`TvPluginConfig.effectiveEnabled(feature, verifyCompiled)` を次の意味に変更する（`Feature` 列挙・設定キー・定数は不変）:

| Feature | 一般 JAR (`verifyCompiled=false`) | 検証 JAR (`verifyCompiled=true`) |
|---|---|---|
| `PURCHASE` | 設定追随（`purchase.enabled`） | 常時 `false`（検証 JAR は検証専用維持） |
| `PUBLIC_HISTORY` | 設定追随（`public-history.enabled`） | 常時 `false` |
| `VERIFY_HARNESS` | 常時 `false` | 設定追随（ゲート必須は既存どおり） |
| `EXTERNAL_CATALOG` / `ADMIN_ISSUE` / `ADMIN_NO_RETURN` / `AUTO_REFUND` | 常時 `false`（物理封止維持） | 常時 `false` |

- 実コードの直書き封止箇所は、機能ごとに上記へ合わせて撤去・置換する（§2.5 の S3 置換、`TvHubPanelProvider` 実ビュー化）。
- **テンプレート `config.yml` の値は全 `false` のまま**（コメントのみ 2B 仕様へ更新）。有効化は検証 overlay または本番配備時の `config.yml` 差分（明示承認）で行う。
- `TvPluginConfig` へ公開履歴設定の読取を追加:
  - `publicHistoryMaxEntries()`: `public-history.max-entries`（既定 50、0 以下は既定へフォールバック）
  - `publicHistoryRetentionDays()`: `public-history.retention-days`（既定 30、0 以下は既定へフォールバック）
- 検証系（`src/verify/**`・`VerifyEphemeralPurchaseGate`・`TvVerifyExtension`・`TvPurchaseService` の `VERIFY_ORDER` 経路・`tv_verify_funding_ops`）は**変更しない**（回帰維持）。

### 2.2 B-238 プロバイダ（`TvEquipmentProvider` 新規）

- 新規クラス: `fugu-tv/src/main/java/dev/fugu/tv/purchase/TvEquipmentProvider.java`
-  implements `dev.fugu.api.trader.TraderEquipmentProvider`（`fugu-tv` は既に `compileOnly(project(":fugu-core-api"))` 済み）。
- 定数・対応表:

| `TvFurnitureSpec` | `skuId` | `stableKey` | `priceMinor` (scale=2) | `materialKey` | `itemModelOrNull` |
|---|---|---|---|---|---|
| `SMALL_1X1` | `fugu_tv:tv_small_1x1` | `EQ:fugu-tv:tv_small_1x1` | `500_000` | `minecraft:polished_blackstone_slab` | `fugu_tv:tv_small_1x1` |
| `WIDE_3X2` | `fugu_tv:tv_wide_3x2` | `EQ:fugu-tv:tv_wide_3x2` | `1_500_000` | 同上 | `fugu_tv:tv_wide_3x2` |
| `THEATER_4X3` | `fugu_tv:tv_theater_4x3` | `EQ:fugu-tv:tv_theater_4x3` | `3_000_000` | 同上 | `fugu_tv:tv_theater_4x3` |

- 公開定数・静的ヘルパ（レーン間契約として固定）:
  - `PROVIDER_ID = "fugu-tv"`, `TRADER_ID = "blocks"`, `STABLE_KEY_PREFIX = "EQ:fugu-tv:"`
  - `stableKeyFor(TvFurnitureSpec)`, `specForStableKey(String)`（`Optional<TvFurnitureSpec>`）
  - `placementTokenForOrder(String orderId)` = `UUID.nameUUIDFromBytes(("fugu-tv:order:" + orderId).getBytes(UTF_8)).toString()`
- コンストラクタ: `TvEquipmentProvider(Supplier<TvPluginConfig> configSupplier, BooleanSupplier verifyCompiledSupplier, BooleanSupplier operationalGateSupplier)`。
  - `verifyCompiledSupplier` が null/例外 → 購入無効（一般 JAR 扱いで fail-open しない）。
  - `operationalGateSupplier` が null/例外/`false` → 非稼働（§2.5 の稼働ゲート。カタログ空・適格性 `PURCHASES_DISABLED`・アイテム生成は `IllegalStateException`）。
- `providerId()` → `"fugu-tv"`、`traderId()` → `"blocks"`。
- `catalogOffers()`:
  - 非稼働、`PURCHASE` 実効 OFF、または通貨設定が正本（`fugu_coin` / scale `2`）と不一致なら **空リスト**（表示と適格性を一致させ fail-closed）。
  - それ以外は上表 3 件の `EquipmentOffer`（`bundleAmount=1`, `maxOrderQty=1`, `instrumentOptionRequired=false`）を不変リストで返す。
- `checkEligibility(EligibilityRequest)`（同期・DB/ブロッキングなし。コーディネータの単一 worker を止めない）:

| 条件 | 結果 |
|---|---|
| `providerId` 不一致 / 未知 `stableKey` | `CONTRACT_VERSION_MISMATCH` |
| `optionArg` 非空 | `OPTION_ARG_MISMATCH` |
| `PURCHASE` 実効 OFF / 通貨設定不一致 | `PURCHASES_DISABLED` |
| 価格範囲外（`1..MAX`）または `TvFurnitureSpec.priceMinorForScale(2)` とカタログ価格不一致 | `PRICE_OR_GENERATION_MISMATCH` |
| それ以外 | `EligibilityResult.ok()` |

  - **購入時の個人上限チェックは行わない**（`INELIGIBLE_OWNERSHIP_LIMIT` は返さない）。上限 3 台は既存どおり設置時に判定。商人解放はコーディネータが `TraderStateService` で検証する。
- `buildUnitItemBytes(BuildUnitItemRequest)`:
  - `optionArg` 非空は `IllegalArgumentException`（fail-closed）。
  - `originIdOrEmpty` は案A必須: 接頭辞 `"order:"`＋非空の注文 ID でなければ `IllegalArgumentException`（空 origin での代替生成はしない）。
  - 注文 ID から `placementTokenForOrder(orderId)` を生成。
  - アイテム生成: `TvItems.create(spec, token)`（`maxStackSize=1`・ItemModel=`skuId`・表示名 `Fugu TV 1x1` / `3x2` / `4x3` 既存文言・PDC `fugu_tv:place_item`=BYTE 1・`fugu_tv:placement_token`=token・`fugu_tv:equipment_tag`=skuId）に加え、PDC **`fugu:trader_equipment` (STRING) = `stableKey`** を刻印し、`ItemStack.serializeAsBytes()` を返す。
  - `ItemMeta == null`（PDC を刻印できない状態）は素の bytes を返さず `IllegalStateException`（fail-closed）。
  - `fugu:trader_equipment` のキーは `NamespacedKey("fugu", "trader_equipment")`（既存プロバイダ慣例と同一）。

### 2.3 B-238 側の接続（ゲート2・B-251 main 統合後）

1. **`TraderEquipmentRegistry`**（`fugu-villager-bridge`）
   - `PROVIDER_TRADER_ALLOWLIST` へ `"fugu-tv" -> "blocks"` を追加。
   - `PROVIDER_PLUGIN_NAMES` へ `"fugu-tv" -> "FuguTv"` を追加（`plugin.yml` のプラグイン名と一致）。
   - `equipmentDisplayName` switch へ 3 行追加（既存アイテム名と同一文言）:
     - `EQ:fugu-tv:tv_small_1x1` → `"Fugu TV 1x1"`
     - `EQ:fugu-tv:tv_wide_3x2` → `"Fugu TV 3x2"`
     - `EQ:fugu-tv:tv_theater_4x3` → `"Fugu TV 4x3"`
2. **`EquipmentProtectionPolicy`**（`fugu-core-api`）
   - `EQUIPMENT_STABLE_KEYS` へ TV 3 安定キーを追加（正規品判定・保護の両方に必須）。
   - **Table A へ TV の PDC 3 キーも追加**（検証購入品・回収返却品は `TvItems.create` 由来で `fugu:trader_equipment` を持たないため、これが無いと通常スラブとして誤売却されうる）:
     - `fugu_tv:place_item`: `Byte == 1`
     - `fugu_tv:equipment_tag`: `String` かつ 3 `skuId`（`fugu_tv:tv_small_1x1`/`tv_wide_3x2`/`tv_theater_4x3`）のいずれか
     - `fugu_tv:placement_token`: `String` 非空
   - 既存の保護ポリシー/検証器テストの固定件数（21 → 24）を追随。
3. **`PaperMailboxItemPayloadVerifier`**（`fugu-core-plugin`）
   - `IDENTITIES` 固定表へ 3 件追加。`EquipmentIdentity` は次を固定:
     - `stableKey` = 上表、`materialKey = "minecraft:polished_blackstone_slab"`, `itemModelOrNull = skuId`
     - `requiredStringPdc = { "fugu_tv:equipment_tag" -> skuId }`
     - `requiredByteOneKeys = { "fugu_tv:place_item" }`
     - `boardSizeOrNull = null`, `trainingDummy = false`
   - `fugu:trader_equipment == stableKey` は共通検査（既存 `:193`）で検証される。
   - `fugu_tv:placement_token` は注文ごとに一意な動的値のため固定表では検証しない（§6 リスク参照。真正性は Core 検証器を通った凍結品＋設置時消費で担保）。
4. **`EquipmentOrderCoordinator`**（`fugu-villager-bridge`）
   - Phase A の origin 付与を拡張: 現行の `TRAINING_DUMMY_STABLE_KEY` 限定分岐を「ダミー安定キー **または** TV 3 安定キー（`EQ:fugu-tv:` の既知 3 キー）」に変更し、`originIdOrEmpty = "order:" + reservedOrderId` を `buildUnitItemBytes` へ渡す。
   - 他 Phase（quote 照合・注文 INSERT・Core 1-TX 投入・Phase E 復旧）は変更しない。返金・再送 API は追加しない。

### 2.4 設置時発行元解決（`GENERAL_ORDER` 経路）

- 対象: `fugu-tv/src/main/java/dev/fugu/tv/furniture/TvFurnitureManager.java` の `resolveOriginChannel`。
- 解決順:
  1. 既存どおり `tv_orders`（`DELIVERED`/`confirmed_terminal_state='DELIVERED'`）と完了済み回収返却行（`PICKUP`/`ADMIN_REMOVE_RETURN` + `COMPLETED`）から一意解決。複数一致は `null`（拒否）。
  2. 既存解決が `null` の場合、**`tv_orders` に当該トークンの行が 1 件も無く、返却行（`PICKUP`/`ADMIN_REMOVE_RETURN`、全状態）も 1 件も無い**ときに限り、設置対象 `ItemStack` の PDC が B-238 TV 正規品条件をすべて満たせば `GENERAL_ORDER` として解決する（非 DELIVERED 注文行・未完了返却行がある場合はフォールバックしない）:
     - `fugu:trader_equipment`（STRING）が TV 3 安定キーのいずれか
     - `fugu_tv:equipment_tag`（STRING）がその安定キーに対応する `skuId` と一致
     - `fugu_tv:place_item`（BYTE）= `1`
     - `TvItems.placementTokenOf(stack)` が非空かつ `placement_token` と一致し、UUID 形式（`UUID.fromString` 可能）であること
     - 検証 JAR（`setVerifyCompiledSupplier` が true）では `GENERAL_ORDER` フォールバックを行わない。
  3. 解決後は既存の未使用検査をそのまま適用（非 `ROLLED_BACK` の `PLACE` 行なし・`tv_installations` に同トークンなし）。同一トークンの 2 回目設置は拒否（初回設置消費）。
- 上限は既存の設置時判定のまま（一般 3 台 / `fugu.tv.admin` 20 台）。`VERIFY_ORDER` の設置・破壊保護ゲートは不変。
- **スキーマ変更なし**（`origin_channel IN ('VERIFY_ORDER','GENERAL_ORDER')` は既存 DDL 対応済み、`tv_furniture_ops` の `PLACE` CHECK も変更不要）。

### 2.5 FTC1 購入配線（サーバ側・B-238 委譲）

- 新規クラス: `fugu-tv/src/main/java/dev/fugu/tv/purchase/TvTraderPurchaseBridge.java`
  - コンストラクタ: `TvTraderPurchaseBridge(Supplier<TvPluginConfig>, BooleanSupplier verifyCompiledSupplier, BooleanSupplier operationalGateSupplier, Supplier<Optional<ControlContext>>, Supplier<TraderEquipmentService>, Supplier<OperationAuthorizationService>, LongSupplier clockMs)`。
  - `verifyCompiledSupplier` が null/例外 → 購入無効（一般 JAR 扱いで fail-open しない）。`operationalGateSupplier` は「稼働ゲート」: `startupPhase == READY_NORMAL` かつ `DispatchGate` が `RUNNING`・未一時停止・緊急無効化なし、書込み可能モード（read-only/FAIL_CLOSED でない）、`database != null` をすべて満たす場合のみ true（null/例外/false は fail-closed）。
  - `TraderEquipmentService`・`OperationAuthorizationService` は `Bukkit.getServicesManager()` から遅延解決（`@Nullable`、未導入時は fail-closed 拒否）。`ControlContext` は既存 `TvEconomyBridge.adoptedContextIfActive()` を利用。
  - 戻り値の共通内部型: `record PurchaseReply(boolean accepted, TvRejectionCode rejectionCodeOrNull, String detailOrEmpty, String outcomeCodeOrNull)`（`accepted==true` なら `rejectionCodeOrNull==null`、`detailOrEmpty` は表示可能 ASCII のみ・256B 以内・`://` 禁止）。
  - 公開メソッド（FTC1 と Hub で共用、`surfaceId` で区別）:
    - `CompletableFuture<PurchaseReply> requestQuote(UUID playerId, String quoteRequestId, String skuId, int quantity, String currencyId, int currencyScale, long unitPriceMinor, String surfaceId)`
    - `CompletableFuture<PurchaseReply> submitOrder(UUID playerId, String quoteToken, String stableOrderId, String skuId, int quantity, String currencyId, int currencyScale, long unitPriceMinor, String surfaceId)`
    - `CompletableFuture<PurchaseReply> queryOrderStatus(UUID playerId, String stableOrderId)`
    - `void clearPlayer(UUID playerId)`（quit/切断時）
- **セッション保持（案ii）**:
  - サーバ側メモリでプレイヤー UUID ごとに保持（同時に有効な見積は 1 件、新しい見積で置換）。保持項目: `quoteRequestId`（クライアント `RequestQuote.requestId`）, `quoteId`（B-238 発行の実 quoteId・**ワイヤへ出さない**）, `skuId`, `stableKey`, `priceMinor`, `catalogGeneration`, `viewEpoch`, `connectionEpoch`, `expiresAtMs`（B-238 quote TTL 60 秒に対応）, `lastOrderOpId`。
  - `viewEpoch`: プレイヤー/セッション単位の単調増加カウンタ（1 から開始、見積発行ごとに予約採番して `+1`）。quote と commit で同じ保持値を使用。同時 quote の逆順完了で古い viewEpoch が新しい保持を上書きしないこと（保持登録は `viewEpoch` 単調比較）。`clearPlayer` 後もカウンタは単調維持し、世代番号で切断前の遅延完了による復活を防ぐ。
  - `connectionEpoch`: `OperationAuthorizationService.currentConnectionEpoch(playerId)` の値を quote 時に取得・保持し、commit でも同じ値を送る（取得不能・空は早期拒否）。
  - `controlContext`: 呼出直前に `TvEconomyBridge.adoptedContextIfActive()` を取得（空は早期拒否）。
- **`RequestQuote` 処理**:
  1. 稼働ゲート OFF / `PURCHASE` 実効 OFF / config 通貨正本不一致 / config null → `UNSUPPORTED_COMMAND` / `tv:purchase_disabled`。`quoteRequestId` の null/空白 → `INVALID_FRAME` / `tv:invalid_request`。
  2. `buyerUuid` がセッション正本プレイヤー UUID と厳密一致（不一致 → `PERMISSION_DENIED` / `tv:buyer_mismatch`）。
  3. `TvFurnitureSpec.fromSkuId(skuId)` 解決（未知 → `UNSUPPORTED_COMMAND` / `tv:unknown_sku`）。
  4. `quantity == 1`（不一致 → `INVALID_FRAME` / `tv:quantity_must_be_1`）、通貨は `currencyId == "fugu_coin"` かつ **`currencyScale == 2`** を必須とし（`verifyCurrencyAndPrice` は任意スケールを通すため単独では不十分）、単価が正本価格と一致すること（不一致 → `RESYNC_RESUBSCRIBE_REQUIRED` / `equipment:PRICE_OR_GENERATION_MISMATCH`）。
  5. `connectionEpoch`・`controlContext` 取得（不能 → `PERMISSION_DENIED` / `tv:connection_epoch_unavailable` または `tv:control_context_unavailable`）。
  6. `createEquipmentQuoteAsync(new EquipmentQuoteRequest(playerId, "fugu-tv", stableKeyFor(spec), "", surfaceId, connectionEpoch, nextViewEpoch, controlContext))` を呼ぶ。
  7. 成功: `result.priceMinor()` が正本 `spec.priceMinorForScale(2)` と一致しなければ保持せず拒否（不一致/0以下 → `RESYNC_RESUBSCRIBE_REQUIRED` / `equipment:PRICE_OR_GENERATION_MISMATCH`、申告価格へのフォールバック禁止）。一致時のみ上記保持を登録し `accepted=true`, `detail="equipment:QUOTE_ISSUED"`。拒否: §2.5 写像表で `accepted=false`＋`rejectionCode`＋`detail="equipment:<EquipmentRejectReason名>"`。
- **`SubmitOrder` 処理**:
  1. 稼働ゲート/購入有効確認（OFF → `UNSUPPORTED_COMMAND` / `tv:purchase_disabled`）。`buyerUuid` 一致・保持見積の存在・有効期限（`now < expiresAtMs`）を確認。期限切れ/不在は保持を破棄し `RESYNC_RESUBSCRIBE_REQUIRED`（不在時は `tv:quote_required`、期限切れは `equipment:QUOTE_REQUIRED_OR_EXPIRED`）。
  2. クライアントの `quoteId` フィールドは **`RequestQuote` で使った `requestId` をそのまま入れる契約**とする（Wave 3 クライアント向け契約。サーバは `quoteId` フィールドを「quote トークン」として扱い、保持中の `quoteRequestId` と一致した場合のみ対応付け、実 quoteId は保持値を使う。一致しなければ `RESYNC_RESUBSCRIBE_REQUIRED` / `tv:quote_required`）。
  3. `skuId`・`quantity==1`・通貨/スケール/価格（`currencyScale == 2` 必須・正本一致・保持 `priceMinor` 一致）を照合（不一致は `RequestQuote` と同じ写像）。`catalogGeneration`・`termsFingerprint`・`quoteExpiresAtEpochMs` のクライアント申告値は**信用しない**（保持値・サーバ時刻を正とする）。connectionEpoch は保持値と再取得値の一致を確認（変化時は `RESYNC_RESUBSCRIBE_REQUIRED` / `tv:connection_epoch_changed`）。
  4. `stableOrderId` を安定注文キーとし、`orderOpId = "tv:" + stableOrderId`。既に同じ保持見積で別の `stableOrderId` がコミット試行済みなら `RESYNC_RESUBSCRIBE_REQUIRED` / `equipment:EXISTING_ORDER_CONFLICT`。同じ `stableOrderId` の再送は同じ `orderOpId` で再委譲（B-238 の既存注文照会で冪等化）。
  5. `commitEquipmentPurchaseAsync(new EquipmentPurchaseRequest(playerId, heldQuoteId, orderOpId, "", surfaceId, heldPriceMinor, heldCatalogGeneration, heldViewEpoch, heldConnectionEpoch, currentControlContext))` を呼ぶ。
  6. 成功（`ok=true`）: `accepted=true`, `detail="equipment:" + outcomeCode`（例 `COMPLETED`）、`stableOrderId` の結果概要をメモリ保持。拒否: §2.5 写像表。見積保持は有効期限内は残し、期限切れ・置換で破棄。
- **`QueryOrderStatus` 処理**:
  - `buyerUuid` 一致とメモリ保持の `stableOrderId` 結果概要（同一サーバー起動中のみ）を返す。見つかれば `accepted=true`, `detail="equipment:" + outcomeCode`。不在（未注文・再起動後）は `accepted=false`, `RESYNC_RESUBSCRIBE_REQUIRED`, `detail="equipment:ORDER_STATUS_UNAVAILABLE"`（成功に化けさせない。再起動後の照会は Wave 3 で郵便受けフォールバック）。
- **`TvSubscriptionManager` S3 置換**:
  - `handleActionMessage` の `TvPurchaseAction` 分岐（現行 `:490-495`）を、`TvTraderPurchaseBridge` への非同期委譲に置換（`bridge` はオプショナル注入・既存コンストラクタ群の互換維持。bridge null 時は従来の `PURCHASE_WIRE_DISABLED_IN_WAVE2A` 応答を維持）。
  - S1b 登録ゲート・S2 レート/保留は購入でも従来どおり通過。入口プリチェック: `drainingRejected`（既存）・`view.online() && !view.dead()`・`view.hasPermission("fugu.tv.use")`・`!playback.isReadOnly()`。不合格は pendingCount を増やさず拒否（`PERMISSION_DENIED` / `tv:precheck_failed`、read-only/draining は `UNSUPPORTED_COMMAND` / `tv:purchase_disabled` 等）。応答完了時（main executor）にも session 同一性と最新 `PlayerView` の online/dead/`fugu.tv.use` を再確認し、不合格なら無応答。
  - 応答は既存 `TvActionResultFrame`（`tvId=""`、`requestId`＝action の requestId、`accepted`/`rejectionCode`/`detailOrEmpty` のみ使用、購読/再生版は既存 sealed 応答と同形の 0/現在値）。**新規 Magic・新規フレーム・新規キーは追加しない**。
  - `PURCHASE_WIRE_DISABLED_IN_WAVE2A` は厳密 20 定数維持のため列挙に残す（2B 以降は送出しない・コード互換のみ）。
- **quit／切断時クリーンアップ**: `TvSubscriptionManager.onQuit` が `bridge.clearPlayer(player)` と `quitCleanup` コールバック（`setQuitCleanup`）を例外安全に実行する。`FuguTvPlugin` は cleanup で `TvHubPanelProvider.clearPlayer(uuid)` と設置台数キャッシュ除去を行う。`TvHubPanelProvider`・`TvTraderPurchaseBridge` は `clearPlayer(UUID)` を持ち、切断前の遅延完了応答が復活しないよう世代管理する。
- **拒否理由写像表**（`EquipmentRejectReason` → `TvRejectionCode`、`detailOrEmpty = "equipment:" + 理由名`）:

| `EquipmentRejectReason` | `TvRejectionCode` |
|---|---|
| `CONTRACT_VERSION_MISMATCH` | `UNSUPPORTED_COMMAND` |
| `SERVER_CONTRACT_UNSUPPORTED` | `UNSUPPORTED_COMMAND` |
| `QUOTE_REQUIRED_OR_EXPIRED` | `RESYNC_RESUBSCRIBE_REQUIRED` |
| `PRICE_OR_GENERATION_MISMATCH` | `RESYNC_RESUBSCRIBE_REQUIRED` |
| `OPTION_ARG_MISMATCH` | `INVALID_FRAME` |
| `TRADER_LOCKED` | `PERMISSION_DENIED` |
| `PURCHASES_DISABLED` | `UNSUPPORTED_COMMAND` |
| `INELIGIBLE_OWNERSHIP_LIMIT` | `PERMISSION_DENIED` |
| `INSUFFICIENT_FUNDS` | `PERMISSION_DENIED` |
| `EXISTING_ORDER_CONFLICT` | `RESYNC_RESUBSCRIBE_REQUIRED` |

- 例外（future 失敗・null・タイムアウト等）は成功に化けさせず `accepted=false`, `PERMISSION_DENIED`（または `RESYNC_RESUBSCRIBE_REQUIRED`）, `detail="tv:internal_error"` で返す（詳細や ID を漏らさない）。
- `fugu-tv-core` のワイヤ型・プロトコルコードは**変更なし**（`TvPurchaseAction` 3 型・`TvActionResultFrame`・`TvRejectionCode` 20 定数は現行のまま）。

### 2.6 `/menu` 公開

1. **`HubCatalog`**（`fugu-command-hub`）: `social` カテゴリへ 1 件追加（`ENTRIES` の並び順で表示）。
   - `id="fugu_tv"`, `categoryId="social"`, `material="POLISHED_BLACKSTONE_SLAB"`, `iconKind="ITEM"`, `title="Fugu TV"`,
   - `summary="3 サイズのテレビ家具を購入・設置"`,
   - `detail="建築士トビから 1×1（5,000C）・3×2（15,000C）・4×3（30,000C）の TV 家具を購入し、設置・回収できます"`,
   - `keywords="てれび tv ふぃぎゅあ かぐ 5,000 15,000 30,000 そうち かいしゅう"`, `command="tv"`, `plugin="FuguTv"`, `permission="fugu.tv.use"`, `keepOpen=true`, `defaultPinned=false`。
   - `HOME_RECOMMENDED` へは入れない。既存件数固定テストがあれば追随。
2. **`TvHubPanelProvider`**（`fugu-tv`）: `sealedView` を廃止し実ビュー化（`ENTRY_ID="fugu_tv"` 維持）。
   - コンストラクタ: `TvHubPanelProvider(Supplier<TvPluginConfig>, BooleanSupplier verifyCompiledSupplier, BooleanSupplier operationalGateSupplier, TvTraderPurchaseBridge, Function<UUID, CompletableFuture<Boolean>> blocksUnlockedAsync, ToIntFunction<UUID> activeTvCount)`。verify は null/例外で fail-closed、稼働ゲートも null/例外/false で `CLOSED`。解放確認は非同期（`TvTraderUnlockBridge.isBlocksUnlockedAsync`）で Paper メインスレッドの DB ブロックを避ける。
   - `inspect(HubPanelRequest)`（非同期完了可）:
     - `metrics`（≤4）: 設置数 `x/3`（本人 `ACTIVE` 台数）、トビ解放 `解放済み`/`未解放`、一般販売 `有効`/`無効`。
     - `sections`: 「テレビ家具」に 3 行（名称・価格 `5,000 C` 等・`subtext` にサイズ/設置条件、`actionId` は有効時のみ `quote_tv_small_1x1` 等）。未解放または販売無効時は行 actionId 空＋`notice`（「一般販売は現在無効です」/「建築士トビを解放すると購入できます」）。
     - `statusBadge` は `OPEN` / `CLOSED`（非ネオン）、`statusTone` は `ok`/`warn`。
   - `act(HubPanelRequest)`:
     - `HubWireCodec` の有効トークン形式 **`[a-z0-9_]{1,32}`** に適合する actionId を使う（`:` は使用禁止）: `quote_<token>`（例 `quote_tv_small_1x1`）/ `confirm_<token>` / `tv_cancel`。
     - `quote_<token>`: `TvTraderPurchaseBridge.requestQuote(playerId, quoteToken, skuId, 1, "fugu_coin", 2, 正本価格, "tv-menu")` を呼ぶ（`quoteToken` は `"hub:" + token + ":" + 単調連番`）。プレイヤー単位 Pending に `stableOrderId = "hub-" + UUID.randomUUID()` を一度だけ生成して保持（再起動横断で一意・再送で同一）。成功時は確定用 `actions`（`confirm_<token>` primary「購入を確定」/ `tv_cancel` secondary「キャンセル」）と `notice`「見積を取得しました（60 秒以内に確定してください）」。
     - `confirm_<token>`: Pending の quoteToken・固定 stableOrderId で `submitOrder` を呼ぶ。二重クリックは `AtomicBoolean confirmInFlight` で抑止（CAS）。成功時は Pending 除去＋`notice`「購入が完了しました。郵便受けから受け取ってください」、拒否時は理由名から変換した非秘密メッセージ（`tv:purchase_disabled`/`PURCHASES_DISABLED` も「一般販売は現在無効です」へ）。
     - `tv_cancel`: Pending を破棄して inspect 相当へ戻る。
     - 応答ビューは `HubPanelView` の上限（metrics≤4 / sections≤6 / rows≤24 / actions≤8）内。設定・文言は上記の最小限のみ追加し、新規の数値仕様は追加しない。
   - 設置台数は既存の読取（`tv_installations` の `COUNT`）を非書込みで参照し、`tv-db-writer` スレッドで非同期更新してメインスレッドをブロックしない（表示用キャッシュ。上限判定は設置時の writer 側が権威）。テストでは差し替え可能なサプライヤ経由にする。`clearPlayer(UUID)` は Pending のみ除去し連番は単調維持。

### 2.7 公開履歴（最小形）

- **設定**: §2.1 の `publicHistoryMaxEntries()` / `publicHistoryRetentionDays()`（既定 50 / 30 日）。
- **記録**:
  - 新規 `fugu-tv/src/main/java/dev/fugu/tv/catalog/TvPublicHistoryStore.java`（`TvDatabase` 経由の INSERT/DELETE/SELECT、SQL は `tv_public_history` 10 列のみ）。スレッド安全な不変スナップショットキャッシュ（`volatile` 参照差し替え）を持ち、`refreshCache(TvDatabase, int maxEntries)` は writer スレッドで DB から適格行を読み込んでキャッシュを更新、`cachedRecent(query, maxEntries, retentionDays, nowMs)` は DB 非接触で保持期限・適格・query・上限を適用する。
  - `TvPlaybackManager` の再生開始確定時（`play` / `resume` / 自動次再生で `PLAYING` へ遷移し、`currentMedia` が `TvPublicHistoryPolicy.isEligibleForPublicHistory(view)`＝`VERIFIED_PUBLIC && !liveHint` を満たす共有メディアのみ）に記録する。一時停止・シーク・停止では記録しない。
  - 書込みは `tv-db-writer` の単一スレッド上で再生確定後に best-effort 実行（try/catch、履歴書込み失敗で再生確定を巻き戻さない）。
  - 重複排除: 同一 `normalized_id` の既存行を削除してから最新 `recorded_at_ms` で 1 行 INSERT（最新位置へ移動）。
  - 剪定: 同一処理で `recorded_at_ms < now - retentionDays*86_400_000` の行と、新しい順で `maxEntries` 件を超える行を削除。`record` 後にキャッシュを更新。失敗時は旧キャッシュ維持。
- **露出**:
  - `TvCatalogService` の新コンストラクタ: `TvCatalogService(Map<String, Preset>, TvPublicHistoryStore, BooleanSupplier enabled, IntSupplier maxEntries, IntSupplier retentionDays, LongSupplier clockMs)`（既存 2 コンストラクタは履歴なしで互換維持）。
  - `TvCatalogService.homeViews(queryOrEmpty)`: `PUBLIC_HISTORY` 実効 ON のとき、既存の承認済みプリセット結果（従来どおり先頭・query 一致）に続けて、**`store.cachedRecent(...)` のキャッシュのみ**（DB 非接触）から新しい順で query（title / normalized_id の部分一致・大文字小文字無視）に一致する分を追加（プリセットと `normalized_id` が重複する履歴は除外、保持期限切れ・非適格は除外）。`PUBLIC_HISTORY` 実効 OFF なら従来と完全同一の結果。
  - 起動時の既存履歴表示のため、`FuguTvPlugin` が DB オープン成功後に `tv-db-writer` 上で `refreshCache(database, config.publicHistoryMaxEntries())` を例外安全に実行する（外部公開は行わない）。
  - `QueryHomePage` は既存どおり `catalog.homeViews(h.queryOrEmpty())` を呼ぶためワイヤ変更なし（`FTH1` のまま）。
  - 公開履歴は共有ホーム棚のみ（個人視聴履歴のクライアント合成は Wave 3 のまま）。
- **テスト**: `TvCatalogServiceTest`（キャッシュ露出・重複除外・保持期限切れ・OFF 時不変・未温め時プリセットのみ）、`TvPlaybackManagerTest`（再生開始で 1 件・重複更新・非適格/ライブ除外・失敗時再生継続・キャッシュ更新失敗時再生継続・剪定）、`TvConfigAndLaunchTest`（設定読取・フォールバック）。

---

## 3. 実装レーン分割（並列・ファイル非重複）

| レーン | 対象ファイル（完全列挙・非重複） | 成果物 | 依存・順序 |
|---|---|---|---|
| **L1 TV-Provider** | 新規 `fugu-tv/src/main/java/dev/fugu/tv/purchase/TvEquipmentProvider.java`、新規 `fugu-tv/src/test/java/dev/fugu/tv/purchase/TvEquipmentProviderTest.java` | §2.2 プロバイダ＋単体 | なし（並列可） |
| **L2 TV-PurchaseBridge** | 新規 `fugu-tv/src/main/java/dev/fugu/tv/purchase/TvTraderPurchaseBridge.java`、新規テスト `fugu-tv/src/test/java/dev/fugu/tv/purchase/TvTraderPurchaseBridgeTest.java`、`fugu-tv/src/main/java/dev/fugu/tv/config/TvPluginConfig.java`、`fugu-tv/src/main/java/dev/fugu/tv/net/TvSubscriptionManager.java`、`fugu-tv/src/main/java/dev/fugu/tv/purchase/TvTraderUnlockBridge.java`（非同期解放確認）、新規 `fugu-tv/src/test/java/dev/fugu/tv/net/TvTraderPurchaseWireTest.java`、変更 `fugu-tv/src/test/java/dev/fugu/tv/config/TvConfigAndLaunchTest.java` | §2.1 マトリクス・公開履歴設定読取・§2.5 ブリッジ＋S3 置換＋写像＋テスト | なし（並列可・L6 は新 getter を参照） |
| **L3 TV-Hub** | `fugu-tv/src/main/java/dev/fugu/tv/hub/TvHubPanelProvider.java`、変更 `fugu-tv/src/test/java/dev/fugu/tv/hub/TvHubPackBridgeTest.java`、新規 `fugu-tv/src/test/java/dev/fugu/tv/hub/TvHubPanelProviderTest.java` | §2.6 実ビュー＋単体 | ブリッジ公開面は本計画で固定（並列可） |
| **L4 HubCatalog** | `fugu-command-hub/src/main/java/dev/fugu/hub/HubCatalog.java`、`fugu-command-hub/src/main/resources/plugin.yml`（`softdepend: FuguTv`）、対応テスト（`fugu-command-hub/src/test` の既存カタログテスト） | §2.6-1 エントリ＋テスト | なし（並列可） |
| **L5 TV-Install** | `fugu-tv/src/main/java/dev/fugu/tv/furniture/TvFurnitureManager.java`、変更 `fugu-tv/src/test/java/dev/fugu/tv/furniture/TvFurnitureLogicTest.java`（SQLite 統合テスト含む） | §2.4 `GENERAL_ORDER` 解決＋テスト | なし（並列可） |
| **L6 TV-PublicHistory** | 新規 `fugu-tv/src/main/java/dev/fugu/tv/catalog/TvPublicHistoryStore.java`、`fugu-tv/src/main/java/dev/fugu/tv/catalog/TvCatalogService.java`、`fugu-tv/src/main/java/dev/fugu/tv/playback/TvPlaybackManager.java`、変更 `fugu-tv/src/test/java/dev/fugu/tv/catalog/TvCatalogServiceTest.java`、変更 `fugu-tv/src/test/java/dev/fugu/tv/playback/TvPlaybackManagerTest.java` | §2.7 記録・剪定・キャッシュ露出＋テスト | L2 の config getter を利用（並列可・コンパイルは L2 完了後） |
| **L7 TV-PluginWiring** | `fugu-tv/src/main/java/dev/fugu/tv/FuguTvPlugin.java`、`fugu-tv/build.gradle.kts`（検査B対象クラス一覧への新規クラス追随）、`fugu-tv/src/main/resources/config.yml`・`plugin.yml`（コメントのみ）、変更 `fugu-tv/src/test/java/dev/fugu/tv/config/FuguTvPluginWiringTest.java`・`fugu-tv/src/test/java/dev/fugu/tv/FuguTvPluginShutdownTest.java`・`fugu-tv/src/test/java/dev/fugu/tv/purchase/RuntimeClassLoadingInspectionTest.java` | プロバイダ `ServicesManager` 登録解除（`finishStartup` の `READY_NORMAL` 到達後のみ公開）、稼働ゲート、Bridge/Hub/公開履歴の配線、検査追随 | **L1/L2/L3/L6 の公開面確定後**（逐次） |
| **L8 Registry / Verifier** | `fugu-core-api/src/main/java/dev/fugu/api/trader/EquipmentProtectionPolicy.java`、`fugu-core-plugin/src/main/java/dev/fugu/paper/claim/PaperMailboxItemPayloadVerifier.java`、`fugu-villager-bridge/src/main/java/dev/fugu/villager/TraderEquipmentRegistry.java`、`fugu-villager-bridge/src/main/java/dev/fugu/villager/EquipmentOrderCoordinator.java`、各モジュールの対応テスト | §2.3 三点セット（`fugu_tv:*` PDC 3 キーの Table A 追加含む）＋origin 拡張＋テスト | **B-251 の `main` 統合後に着手**（共有モジュール競合回避） |
| **L9 Distribution** | 新規 `distribution/live-test/scenarios/b234b2-fugu-tv-general.mjs`、新規 `distribution/live-test/overlays/b234b2-tv-general-sale.yml`、`distribution/live-test/scenarios/b234-fugu-tv.mjs`（general-on 期待値の Wave2B 整合のみ）、`distribution/scripts/stage-prod-26.2.ps1`（StageNext へ FuguTv JAR ステージ＋初回 config 配置） | 一般販売ライブシナリオ＋overlay＋配置導線 | L7/L8 完了後 |

- 実装は `opencode-go/muse-ember-1.1#max`（並列サブエージェント・ファイル非重複）へ委譲する。検証は独立パトロール（Read-Only・自己検証禁止）へ委譲する。
- **スキーマ・`settings.gradle.kts`・`fugu-tv-core` は変更しない**。

---

## 4. ゲート構成・承認

| ゲート | 内容 | 完了条件 |
|---|---|---|
| **ゲート 0（設計確定）** | 分析メモ＋本計画書作成、ユーザー確認済み決定（§0）を反映 | 本計画コミット済み（本節時点） |
| **ゲート 1（TV 側実装）** | L1〜L6 並列実装 → L7 配線 → 独立パトロール 4 体（変更ファイル＋関連設計節限定） | `:fugu-tv:test`・`:fugu-tv:check`・`:fugu-command-hub:test` PASS（既知環境依存 2 件以外 0 失敗）。`:fugu-tv:check` の検査 A/B 追随確認。独立パトロール PASS |
| **ゲート 2（Registry / Verifier）** | B-251 の `main` 統合を待ち、`main` を取り込み後 L8 実装 → 独立パトロール | `fugu-core-api`・`fugu-core-plugin`・`fugu-villager-bridge` の対象単体テスト PASS（既知 2 件以外 0 失敗）。独立パトロール PASS |
| **ゲート 3（実機検証）** | `fugu-coord.ps1 reserve` 経由で slot-2 / slot-3 を使用（`slot-1` は人間確認用に避ける）。L9 の新シナリオを **2 回連続 PASS**、既存検証ハーネス回帰 1 回以上 PASS | 下記 §5.2 の実測証拠（残高差分・`equipment_orders` 行・`tv_installations`/`tv_furniture_ops`・`tv_public_history`・FTC1 フレーム応答ログ）。スクリーンショット証拠（`/shop` トビ棚の TV 3 品表示・設置状態）。予約キュー経由・終了後解放 |
| **ゲート 4（統合）** | 独立パトロール合格後、**ユーザー明示承認**を得て `merge` リース＋`check-main-clean` で `main` へ直列統合 | `main` クリーン・計画書 `CLOSED` 化・検証記録 `docs/audits/2026-12-19-B-234b-2-verification.md`・`STATUS.md`/`NEXT-CONTEXT.md` 更新（main 側）・統合後テスト PASS |

- 本番配備（`26.2 - コピー`・`pins.json`・本番 `config.yml` 有効化）は**別承認**。ゲート 4 の承認は本番配備を自動許可しない。
- 作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない（`main` 統合時のみ）。

---

### ゲート 1 完了記録（2026-12-19）

- **状態**: ゲート 1 合格（ゲート 2 は B-251 の `main` 統合待ち）。
- **コミット**: `01d3ed3d`（L1〜L7 実装）→ `c8b54a1b`（パトロール初回指摘の P0/P1 修正）→ `d2e25d5a`（再パトロール指摘 P0/P1 修正＝`READY_NORMAL` 到達後のみ公開、P2 修正、計画書更新）。
- **テスト**: `:fugu-tv:test` **295 件 / 失敗0・エラー0**、`:fugu-command-hub:test` **77 件 / 失敗0**、`:fugu-tv:check`・`:fugu-tv:gate1CandidateManifest` 検査 A/B PASS。
- **独立パトロール**: 初回4体（Ember 3＋異種1）→ 指摘修正 → 再パトロール4体 → P0/P1 修正 → 最終パトロール4体（Ember 3＋異種1）すべて **PASS**（P0/P1 なし）。
- **残存 P2（非ブロッキング・申し送り）**: Hub の `clearPlayer` 直後 pending の世代管理・`japaneseReason` の `tv:quote_required` 文言、`hubUnregister` の volatile 化、`TvPublicHistoryStore.recent()` の SQL LIMIT 境界、`TvTraderUnlockBridge` の検査B一覧への追加、`TvEquipmentProvider.buildUnitItemBytes` の多層防御、検証ハーネス `general-on` の期待値更新（L9）。
- **Gate 2 申し送り**: §2.3 の `EquipmentProtectionPolicy` Table A `fugu_tv:*` 3 キー追加を L8 で必ず実施（回収返却品・検証品の売却保護）。

### ゲート 2 完了記録（2026-12-19）

- **状態**: ゲート 2 合格（ゲート 3 実機検証へ進行可）。
- **コミット**: `c019413b`（L8 実装）→ `57e204f5`（L9 シナリオ・overlay・Wave2A ハーネス整合）。
- **テスト**: `:fugu-core-api:test` 199件 / `:fugu-core-plugin:test` 357件（既知 skip 1）/ `:fugu-villager-bridge:test` 190件 / `:fugu-tv:test` 295件 / `:fugu-command-hub:test` 77件 — 合計 **1,118件 / 失敗0・エラー0**。`:fugu-tv:check` PASS。
- **独立パトロール**: 4体（Ember 3＋異種1）すべて **PASS**（P0/P1 なし）。残存 P2: `FuguTvPlugin` の `furnitureManager.setVerifyCompiledSupplier` だけ fail-closed 非対称、`TraderEquipmentRegistry` の `applyRegistration` 単体未到達、`ShopCompanionBridge` の「21 SKUs」コメント残存等（いずれも非ブロッキング）。
- **L9 追加**: `stage-prod-26.2.ps1` の StageNext に FuguTv JAR ステージ＋初回 `config.yml` 配置を追加（設定保持・上書きなし）。ライブ実行はゲート 3 で実施。

### ゲート 3 記録（2026-12-19・一般販売ライブ）

- **一般販売シナリオ 2 回連続 PASS**: `b234b2-fugu-tv-general`（slot-2、各 8/8 ステップ、`fuguVia=0`）— 証跡は `docs/audits/2026-12-19-B-234b-2-evidence/live-test-run1.json` / `live-test-run2.json`（SHA-256 等は [検証記録](../audits/2026-12-19-B-234b-2-verification.md)）。
- **実測**: 棚 3 品価格、FTC1 拒否系 3 種、購入 4 回 -500,000 minor/回、PDC 4 キー、`GENERAL_ORDER` 設置/ゼロロスト回収/再設置、公開履歴行＋FTH1、3 台上限＋4 台目拒否、売却保護 PROTECTED。
- **検証ハーネス回帰（`stage-tv-verify.ps1 -Run`）**: **PASS**（方式 A・5 起動すべて `VERIFIED_PASS`・総時間 1,365.19 秒 / 2,400 秒・firewallRuleCountAfterRemoval=0・アーカイブ `C:\fugu-tv-verify-archive\b234b2-g3-20261219a`）。`b234b-fugu-tv.mjs` の `general-on` 期待値は Wave 2B マトリクスへ更新済み。
- **注意**: `live-test.ps1 -Stage` の既知 op.lock 継承不整合のため「`stage-prod` 直接実行 → `live-test.ps1`」で実施（B-230 と同方式）。slot-2 の旧 claim-proof 台帳は Temp へバックアップ後、新 deployment で再初期化。

### ゲート 4 完了記録（2026-12-19・main 統合）

- **状態**: **CLOSED**（ユーザー明示承認済み。本番配備・`pins.json`・本番 config 有効化は別承認のまま未実施）。
- **統合**: `merge(B-234b-2)` = `c47341a2`（main 側親 `c627cacf`、ブランチ側 `87bd1214`）。merge リース `lease-bd4148fef3d4` 取得後に実施。
- **統合時注意**: main ワークツリーに他セッションの未コミット 7 件（B-260 計画書・B-268 証跡等）があり `check-main-clean` は `clean=false` だったが、ユーザーの明示指示（汚れを無視して merge 実行）に従い、当該未コミットファイルには一切触れずに統合した。
- **統合後テスト**: 統合コミットと同一コード木（作業ツリー ASCII パス）で `:fugu-core-api:test` 199件・`:fugu-core-plugin:test` 357件（既知 skip 1）・`:fugu-villager-bridge:test` 190件・`:fugu-tv:test` 295件・`:fugu-command-hub:test` 77件 = **合計 1,118件 / 失敗0・エラー0**、`:fugu-tv:check` PASS。
- **後続**: `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を main 側で更新済み。Wave 3〜4（Companion 実クライアント・Fire TV ホーム UI・実動画デコード等）は別バッチ。

---

## 5. テスト・検証計画

### 5.1 単体テスト（追加観点）

- **L1**: `catalogOffers` 3 品の価格/素材/モデル/bundle/maxOrderQty/option 制約、稼働ゲート/機能 OFF/verify 判定不能/通貨不一致で空・`PURCHASES_DISABLED`、`checkEligibility` の各拒否理由、`buildUnitItemBytes` の PDC（`fugu:trader_equipment`・`fugu_tv:*`）と決定的トークン・`originId` 必須・非空 optionArg 例外・serialize 往復（ItemStack ブートストラップ制約で単体不能な分はゲート3実機で担保）。
- **L2**: `effectiveEnabled` マトリクス（一般 JAR で `PURCHASE`/`PUBLIC_HISTORY` 設定追随、`VERIFY_HARNESS` は検証 JAR のみ、他 4 機能は両 JAR 常時 OFF）、公開履歴設定読取フォールバック、`RequestQuote`→`SubmitOrder`→`QueryOrderStatus` 正常、`buyerUuid` 不一致・`quantity!=1`・価格/通貨/スケール改ざん（scale 0/3 含む）・期限切れ・quote トークン不一致・機能 OFF/稼働ゲート/verify 判定不能・`TraderEquipmentService` 未提供・拒否理由写像全 10 件・`detailOrEmpty` ASCII/256B 以内・`://` なし・ID 非漏洩、同一 `stableOrderId` 再送で同一 `orderOpId`、逆順 quote 完了、quit 時 `clearPlayer`/cleanup、購入入口プリチェック（offline/dead/権限/readOnly/draining）と完了時 stale 抑制、`isBlocksUnlockedAsync`（同期フォールバックのオフスレッド実行含む）。
- **L3**: `inspect` 実ビュー（台数・解放・価格・上限遵守）、`act` の `quote_*`→`confirm_*`→`tv_cancel`、actionId の `[a-z0-9_]{1,32}` 適合、未解放/無効/通貨不一致時拒否、sealed 表示が残らないこと、stableOrderId の UUID 一意性・再送安定、二重 confirm 抑止、`clearPlayer`。
- **L4**: `HubCatalog` に `fugu_tv` が `social` に存在・プラグイン名 `FuguTv`・権限 `fugu.tv.use`・既存件数テスト追随・`plugin.yml` `softdepend` 追随。
- **L5**: B-238 TV PDC 品の初回設置で `GENERAL_ORDER` 解決、2 回目拒否、PDC 欠落/不一致/非 UUID トークン拒否、既存注文/返却行がある場合のフォールバック禁止、検証 JAR でのフォールバック無効、`VERIFY_ORDER` 経路の回帰不変、4 台目設置拒否（SQLite 統合テスト）。
- **L6**: 再生開始記録・非適格/ライブ除外・重複排除・保持日数/件数剪定・失敗時再生継続、キャッシュ（`refreshCache`/`cachedRecent`）露出・保持期限・上限・未温め時プリセットのみ・プリセット重複除外・OFF 時不変、`QueryHomePage` 回帰。
- **L7**: `READY_NORMAL` 到達後のみ `TraderEquipmentProvider` ServicesManager 登録・ブリッジ付着・`TvHubPanelProvider` 登録、`READY_READONLY`/`FAILED_CLOSED`/FAIL_CLOSED 起動・DB 失敗では未登録、停止時解除（冪等）、稼働ゲート全条件、公開履歴キャッシュ温め、quit cleanup、検査 A/B（`JarIsolationInspectionTest`・`:fugu-tv:check`）。
- **L8**: `PaperMailboxItemPayloadVerifier` の TV 3 品正例・不正例（素材/モデル/PDC 欠落/別 SKU）、`EquipmentProtectionPolicy` 正規品判定・保護（`EQUIPMENT_STABLE_KEYS` 3 キー＋`fugu_tv:*` PDC 3 キー Table A、回収返却品/検証品の保護）、固定件数テスト追随、`TraderEquipmentRegistry` allowlist で snapshot 有効・棚 3 品・表示名、`EquipmentOrderCoordinator` が TV 安定キーへ `order:<id>` を渡すこと（ダミー回帰維持）。

### 5.2 実機検証（ゲート 3）

- **新シナリオ**: `b234b2-fugu-tv-general.mjs`（一般 JAR・overlay `b234b2-tv-general-sale.yml` で `purchase.enabled: true`, `public-history.enabled: true`）。
  1. B-251/B-238 の既存手順で `blocks` 商人を解放（`b238-trader-3d-unlock-catalog.mjs` の方式を流用）。
  2. 起動完了（`READY_NORMAL`）後に `TraderEquipmentProvider` サービスが登録され、`/shop` トビ棚で TV 3 品（`EQ:fugu-tv:*` / 表示名 `Fugu TV 1x1` 等）と価格 `5,000C/15,000C/30,000C` を実測確認（`equipment-orders.db` / スナップショット参照・スクリーンショット証拠）。`/menu` Fugu TV パネルの `inspect` が実ビュー（`OPEN`・3 行）を返すことも確認。
  3. **FTC1 raw-wire**（既存 `b234b-fugu-tv.mjs` のフレーム encode/decode ヘルパを流用）: `RequestQuote` → `SubmitOrder` → `QueryOrderStatus` の 3 往復と、拒否系（`buyerUuid` 不一致・価格/スケール改ざん・期限切れ quote）を確認。
  4. 5,000C 品を購入し、残高がちょうど 5,000C 減ること（100% SINK）・`equipment-orders.db` の `COMPLETED` 行・Core 郵便権生成を実測。`/fugu claim` で受取後、設置 → `Shift+左クリック` ゼロロスト回収 → 再設置を確認。
  5. 15,000C / 30,000C 品（または追加 2 台）で設置 3 台到達後、4 台目の設置拒否を確認（個人上限 3 台）。
  6. 公開履歴: 適格共有メディアの再生開始で `tv_public_history` に 1 行記録され、`FTH1` `QueryHomePage` 応答に反映されることを実測（DB 読取＋raw-wire 応答）。クレーム返却品が `TraderSellService` 等で売却保護されることも確認（L8 の `fugu_tv:*` PDC Table A）。
  7. 検証ハーネス回帰: 既存 `b234b-fugu-tv.mjs` を検証 JAR 用の別手順（`stage-tv-verify.ps1`）で 1 回以上 PASS（一般 JAR シナリオと混在させない）。**注意**: Wave 2A ハーネスの `general-on` ステージは一般 JAR に全 7 フラグ `true` を入れて `b234b-fugu-tv.mjs:3454` が全 `false` を期待するが、Wave 2B では一般 JAR の `PURCHASE`/`PUBLIC_HISTORY` が設定追随になるため期待値の更新（または `general-on` 回帰の切り分け）が必要（L9 で対応）。
- **実行環境注意**:
  - `FUGU_ARTIFACTS_DIR` を ASCII パス（例 `C:\fugu-work\artifacts-verify-b234b2`）へ複製した `distribution/artifacts` に指定して実行（`じさく` 非 ASCII パス問題の既知回避）。`FUGU_BUILD_ROOT` でビルド出力隔離。
  - 既知環境依存 2 件以外は 0 失敗必須: `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`。
  - 他セッションの `java.exe`/`node.exe` 稼働・予約状況を `fugu-coord.ps1 status` で確認してから実行。`media-gw`・`slot-2/3`・`gui-client` の予約と衝突させない。

---

## 6. リスク・既知の落とし穴

1. **`TraderEquipmentRegistry` の無言無視**: allowlist 未追加だと登録が静かに捨てられ棚に何も出ない。単体・実機で「スナップショット有効＋棚 3 品」を必ず確認。
2. **検証器固定表の片肺**: `EquipmentProtectionPolicy`（core-api）と `PaperMailboxItemPayloadVerifier`（core-plugin）の両方へ追加しないと quote が `SERVER_CONTRACT_UNSUPPORTED` で失敗する。両モジュールのテストを必ず回す。
3. **`placement_token` が固定表で検証されない**: プロバイダは必ず決定的 UUID を刻印し、設置時解決で UUID 形式・PDC 整合・未使用（初回消費）を検査する。Core 検証器を通った凍結品のみが市場に出る前提と同じ脅威モデル（サーバー管理者・プラグイン健全性前提）。
4. **`BuildUnitItemRequest` に注文 ID が無い**: 案Aの `originId="order:<id>"` を必須化し、空 origin での代替トークン生成を禁止（fail-closed）。`EquipmentOrderCoordinator` のダミー回帰を維持。
5. **Phase E 後日完了**: 注文由来トークン方式のため TV が完了通知を観測しなくても設置可能在（鏡台帳方式の漏れなし）。`tv_orders` 鏡行は作らない。
6. **単一 worker のブロッキング**: `EquipmentOrderCoordinator` の worker は単一スレッド。プロバイダの `checkEligibility` で TV DB を同期参照しない。購入時上限チェックは行わない。
7. **ワイヤ型不一致・申告値の非信用**: `catalogGeneration`（`long`↔`String`）・`termsFingerprint`（B-238 に無し）・`quoteExpiresAtEpochMs` はクライアント申告を信用せず、サーバ保持 quote と正本価格で照合する。
8. **なりすまし**: `TvPurchaseAction.buyerUuid` は申告値。セッション正本 UUID と厳密一致必須。`quoteId` フィールドは `RequestQuote.requestId` を入れるクライアント契約とし、実 quoteId はワイヤに載せない。
9. **JAR 隔離検査 B**: 新規クラスを `fugu-tv/build.gradle.kts` の検査対象一覧へ追加。`TvEquipmentProvider`・`TvTraderPurchaseBridge` の宣言シグネチャに villager-bridge/core-plugin/command-hub の実装型を露出させない（`fugu-core-api`・`contracts`・Bukkit API のみ、ServicesManager 経由）。
10. **`QueryOrderStatus` はサーバー起動中メモリのみ**: 再起動後は `ORDER_STATUS_UNAVAILABLE` を返し成功に化けさせない（現行 B-238 に注文照会 API・TV 鏡台帳が無いため。Wave 3 で郵便受けフォールバック）。
11. **B-251 との競合**: `fugu-villager-bridge` は他セッションが変更中。ゲート 2 は B-251 の `main` 統合後に main を取り込んでから着手する。それまで L1〜L7 を進める。
12. **テンプレート値**: `config.yml` は既定 `false` のまま（明示有効化なしに本番で販売されない）。本番有効化は配備時差分＋明示承認。
13. **起動直後の登録タイミング**: `TraderEquipmentRegistry` は `ServiceRegisterEvent` で `catalogOffers()` を即時取得してキャッシュする。稼働ゲート false のまま（`READY_NORMAL` 前）に provider を登録すると空カタログが永続キャッシュされ販売不能になるため、登録は必ず `finishStartup` の `READY_NORMAL` 到達後（稼働ゲート true）に行い、`READY_READONLY`/`FAILED_CLOSED` では未登録とする。
14. **HubWireCodec トークン制約**: `/menu` の entry/action ID は `[a-z0-9_]{1,32}` のみ（`:` 禁止）。Hub の actionId は `quote_<token>`/`confirm_<token>`/`tv_cancel` を使い、旧 `tv:quote:` 形式へ戻さない。
15. **メインスレッド DB ブロック**: Hub の解放確認は `isBlocksUnlockedAsync`、設置台数は非同期キャッシュ、公開履歴は `cachedRecent` の volatile スナップショットのみ（`homeViews` から DB を触らない）。`finishStartup` の公開処理は `runOnMain` 内で行う。
16. **回収返却品の売却保護**: `TvItems.create` には `fugu:trader_equipment` が付かないため、Gate2 の `EquipmentProtectionPolicy` Table A へ `fugu_tv:place_item`/`equipment_tag`/`placement_token` を追加しないと回収済み TV が通常アイテム扱いになる。
17. **タスク完了条件への注意**: `TvTraderUnlockBridge` は検査B一覧への追加が望ましい（現状 `FuguTvPlugin` 経由で間接ロードされるのみ。P2）。

---

## 7. 更新ドキュメント

- 本計画書（完了時 `CLOSED` 化・ゲート結果追記）
- 分析メモ: `docs/audits/2026-12-19-B-234b-2-analysis.md`（本計画と同時にコミット）
- 検証記録: `docs/audits/2026-12-19-B-234b-2-verification.md`（ゲート 3 実行後に作成）
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md`: `main` 統合時のみ更新（作業ブランチでは編集しない）

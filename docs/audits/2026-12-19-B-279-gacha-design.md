# B-279 設計メモ: ガチャ周り改修（A: 堅牢化 / B: Companion 画面 / D: 履歴・図鑑・本体整合・再抽選・再現性・台帳再開・履歴通知・設定検証）

- 日付: 2026-12-19
- 基準 main: `1d8c1192`
- worktree / branch: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b279-gacha-overhaul` / `feat/b279-gacha-overhaul`
- 計画書: [B-279-GACHA-OVERHAUL.md](../batches/B-279-GACHA-OVERHAUL.md)
- 候補一覧: [2026-12-19-gacha-improvement-candidates.md](./2026-12-19-gacha-improvement-candidates.md)
- 調査: 現行コード（main `b48249ba`）を 3 観点（サーバー本体 / 台帳・検証 / Companion UI・プロトコル）で並列調査。行番号は現行時点のもの。
- 本書は実装担当・パトロールの契約正本。**§1 の要確認項目はユーザー回答で確定してから実装に着手する**。

---

## 1. 確定仕様（2026-12-19 ユーザー確認済み）と要確認項目

### 1.1 確定

| 項目 | 確定内容 |
|---|---|
| 改修領域 | ガチャ本体の仕様 / Companion UI・見た目 / 既知の不具合修正 / チケット入手経路・券保護 |
| 優先パッケージ | **A（券保護・入力競合・復旧）＋ B（Companion 画面修正）** |
| D 候補 | **D-1〜D-8 すべて実施**（D-6 を除く） |
| 数値・確率・価格・上限（D-6） | **現行維持（変更なし）**: 1 回 100C、本体天井 50 連、主帯 90 / 上振れ 10、Lv2048、日次購入 5 枚、無料+1 3.0%、極上 0.0001%、リロール料金 1500/1000/1000 minor×倍率、入手天井 宝箱10(既定OFF)/シルク10/釣り12〜50/イカれモブ10/スロット35 |
| 共有プロトコル | `fugu-companion-bridge` version 1・hello `0.1.0` 不変。`FGC1`/`FGK1` は **version 1 のまま末尾キー追加**の後方互換拡張 |
| 台帳 | `gacha-ledger.db` の既存テーブル・列・意味は不変。追加は新テーブル/新列のみ（スキーマ v2） |
| D-1 履歴・図鑑 | 保持 **300 件/人**、画面表示は **直近 30 件を 10 件/ページ**。図鑑は (a) レアリティ 11 種のレベル帯・排出説明、(b) 極上景品 4 種の当選済みマーク、(c) 自分が当選したことのあるユニーク景品一覧（実装は HistoryEntry に素材列が無いため景品名×エンチャント名で集計） |
| B-12（EC388 日次境界） | **今回対象外**（東京 02:00 切替を現行仕様として維持） |
| GUX10（幅 320） | **サポート最小 360×226 を維持**し、360 未満は非対応と計画書・コードに明記（320 対応は非ゴール） |
| D-5 自動再開（Q3） | **「さらに広く自動化」**: `PENDING_CHARGE` も Core 照会で自動判定する（Core の照会 API・冪等再送の安全性を追加調査中。結果を §3.3 に反映して確定） |

### 1.2 調査結果（Q3 確定）

- `CurrencyService` には charge の `IdempotencyKey` から読み取り専用照会できる既存 API が無い（`getStatus(OperationId)` は opId 必須だが `PENDING_CHARGE` は `charge_op_id` が NULL、`inspectOperationByIdempotencyKeyAsync` は gacha キー形式に非対応）。一方、同一 `chargeIdemKey`＋同一 payload の再送は `operations.idempotency_key UNIQUE` と `replayIfPresent`（既存 COMMITTED は `replay=true` で既存 opId を返し再課金しない）により二重課金しない（`CurrencyCore.java:688-731, 997-1019`）。ただし未登録キーの再送は新規課金の副作用がある。
- **採用: 案B（Core に読み取り専用照会 API を新設）**。`CurrencyService` に fail-closed default の `lookupSinkChargeAsync(ChargeLookupRequest)` を追加し、`CurrencyCore` で `operations` を read-only 検索して payload hash を検証する。Gacha は起動 recovery の `PENDING_CHARGE` 凍結より前に照会し、`FOUND`(COMMITTED・hash 一致)→`CHARGE_CONFIRMED_PENDING_FULFILL`、`NOT_FOUND`→`CHARGE_REJECTED_DEFINITIVE`（未課金確定キャンセル）、`PAYLOAD_MISMATCH`→`LEDGER_CONTRADICTION_FROZEN`、`UNSUPPORTED`/`ERROR`/タイムアウト→従来どおり `CHARGE_UNKNOWN_FROZEN`。詳細は §3.6。

---

## 2. 現行コード調査（接続点・行番号）

### 2.1 サーバー本体（`fugu-gacha/src/main/java/dev/fugu/gacha/`）

- **A-1 EC105**: `GachaTicketListener.java:32-58`（HIGH・`ignoreCancelled=false`、HAND、AIR/BLOCK 右クリック、`event.setCancelled(true)`→`pullWithTicket`）、`SlotMachineListener.java:32-65`（同じく HIGH・`ignoreCancelled=false`）。Ticket が cancel しても Slot は処理継続。`pullWithTicket`（`GachaPullService.java:2134-2231`）はスロット状態を見ず、`SlotService.spinWithShow`（`SlotService.java:353-399`）はガチャセッションを見ない。登録 `FuguGachaPlugin.java:225`（Ticket）/`:228`（SlotMachine）。
- **A-2 GUX01**: `GachaMenusListener.java:21-54`（優先度・`ignoreCancelled` 指定なし、ClickType 判定なし、`setCancelled(true)` 後に `handleMenu`）、`GachaReelGuiListener.java:20-101`（同様、slot 番号だけで分岐）。
- **A-3 GUX02**: `GachaMenuGui.java:145-153`（「手持ちチケットを最大10連で一括開封」lore のみ）、`GachaMenusListener.java:75`→`gacha open10`、`GachaCommand.java:165-192`（引数なしは `pickBestAutoOpenRarity`）、`GachaPullService.java:3258-3281`（GOKUJO を除く最多所持、同数は `RARITY_LADDER` 先頭）。
- **A-4 CB131**: `GachaChestListener.java:111-122`（`onPlace`: MONITOR/`ignoreCancelled=true`、CHEST/TRAPPED_CHEST に `player_placed_chest` BYTE1 を設定）。**`RegionProbeContext` 参照は fugu-gacha に 0 件**。`fugu-core-api` の `dev.fugu.api.protect.RegionProbeContext`（実パッケージは `dev.fugu.api.protect`）を参照可能（`fugu-gacha/build.gradle.kts:9` compileOnly）。模擬元は `CookingRegionGuard.java:61-78` と `AlchemyRegionGuard.java:75-94`。
- **A-5 EC72**: `GachaSessionStore.java:122-134`（`bindLedger` は `fromRow` が null の行を入れない）、`:213-247`（`fromRow` で prize_bytes デシリアライズ失敗→`prizeRebuilder` null/air で null 返却）、`GachaLedgerDb.java:2696-2718`（`upsertSessionLocked` は `ON CONFLICT(player_uuid) DO UPDATE` で無条件上書き）。新規抽選ゲート: `GachaPullService.java:2022-2025`（pullCommon）、`:2156-2160`（pullWithTicket）、`:2449-2457`（openTicketBatch）、`:2723-2727`（pullCommonForCompanion）、`:2271-2275`（pullGokujoInternal は session ゲートなし）。
- **A-6 EC86**: `GokujoPrizePool.java:23-29`（空リスト例外はあるが）、`:31-67`（`fromConfig` 60-65 で空なら内蔵 4 品フォールバック、45/75 で重み `Math.max(1,…)`）。呼出 `GachaPullService.java:178`（コンストラクタで `fromConfig`）、`:2319`（`rollPrize`）。
- **A-7 EC78**: `GachaPullService.java:2467-2532`（openTicketBatch の GOKUJO 分岐。TX 成否に関わらず 2490-2521 で成功の `PullOutcome`/`BatchPullResult(success=true, "極上当選")` を返す）、`:2309-2329`（`prepareGokujo` はメモリ上で claimId/prize を生成）、`:2335-2374`（`announceGokujoWin`）、`:4254-4256`（`fulfillConsumptionTx` 内で `insertGokujoWinLocked`）。クラシック経路 `:2284-2304` は TX 成功時のみ演出。
- **A-8 EC83**: `fugu-gacha/.../GachaTicketItems.java:105`「同レア9枚→1ランク上 / 1枚→9ランク下」、`fugu-core-plugin/.../paper/ticket/GachaTicketItems.java:48` に同一文言。実処理は `GachaTicketUpgrade.java:39-41,72-89,95-97`（9 枚→1 ランク上、1 枚→1 ランク下×9 枚）。
- **D-2 EC84**: `GachaLevelBands.java:110-139`（`oddsLines` が `Rarity.values()` 全件、GOKUJO も「主帯 1 / 上振れ 2」で出力）。**EC85**: `GachaTicketItems.java`（gacha 91-99 / core 34-42）の極上確率「0.0001%」固定値、`GokujoPrizePool.java:119-141`（`oddsLines` は設定連動）。
- **D-3 EC90**: `GachaPullService.java:4082-4138`（`rerollSession`。ITEM 4100-4103 で enchant 解決 null→`rollEnchant()`、ENCHANT 4106-4110・LEVEL 4114-4118 で material `valueOf` 失敗→`rollItem()`、LEVEL 4119-4122 で enchant null→`rollEnchant()`）。**EC92**: `:3827-3849`（0 円は `prepareZeroCostPayment` 経路で「再抽選中…」・Core 処理をスキップ）、`GachaRerollCosts.java:26-31`（負値のみ 0 クランプ）。**EC398**: `GachaRerollCosts.java:41-48`（FULL の long 加算・上限未検査）、`GachaPullService.java:3832-3833/3852-3853` で `(int) cost` キャスト。
- **D-4 EC395**: `GachaPrizePool.java:115,148`（`enchantKey = enchant.getKey().getKey()` の bare key）、`GachaSessionStore.java:462-481` と `GachaPullService.java:4189-4210`（colon 無しに `minecraft:` 補完＋末尾一致フォールバック）、`GachaPullService.java:4140-4156,4479-4498`。**EC393**: `GachaSessionStore.java:443-460`（`defaultRebuildPrize` が現在の `GachaPrizePool.createDefault()` で再生成）、`toRow` 204行（`config_generation` 常に 0）、プール版の記録なし。
- **D-7 PL235**: `GachaPullService.java:3114-3118`（一括）・`:3139-3141`（単発）が券種 `rarity` だけで `LifeNotes.rareTicket` を判定（upside を見ない）、分類は `:3370-3372`。`LifeNotes.java:12-20`（UNCOMMON は false）。**EC390**: `fulfillTicketPurchase`（`GachaPullService.java:1921-1945`）に `LifeNotes.ticket` 呼出なし。
- **D-8 EC396**: `GachaLevelBands.java:22-32`（片側 0 を許容）。**EC397**: `GachaPullService.java:3728-3730`（`Math.max(0.0, getDouble(...))` のみ、上限・NaN 検査なし。使用 6 箇所: 1299, 1630-1633, 3032-3034, 3579-3580, 4004-4007, 4212-4256）。
- **宝箱天井**: `GachaDropPityPolicy.java:129-148`（`drop-pity.chest.enabled: false` 既定）。今回 **OFF 維持**。
- **他レーン差分**: `feat/b272-actionbar-arbiter` が `CasinoJuice.java`・`CrashService.java`・`GachaPullService.java`（L4469 付近の ActionBar 置換）・`SlotFx.java`・`SlotMachineManager.java` を変更（計 +12/-7）。マージ時は `GachaPullService.java` L4469 付近に注意。

### 2.2 台帳・Bridge・コマンド（`GachaLedgerDb.java` ほか）

- **スキーマ**: `SCHEMA_VERSION=1`（46-47）、19 テーブル（51-71, DDL 84-427、INDEX 429-439）。主なもの: `ticket_consumptions`, `drop_pity_counters/metrics`, `chest_claims`, `drop_attempts`, `delivery_entitlements`, `gacha_upside_pity`, `gacha_sessions`, `payment_attempts`, `refund_attempt_history/evidence`, `companion_request_ledger`, `slot_spins`, `ticket_shop_daily`, `gokujo_wins`, `casino_wager_daily_settled/pending_holds`, `admin_reconcile_audit`。
- **履歴データ源**: 恒久的な抽選結果履歴テーブルは**無い**（`gacha_sessions` は 1 人 1 行、確定で DELETE）。D-1 は新規テーブル追加が必要。
- **起動 recovery** `runStartupRecovery`（1454-1779）: 1TX で stage3a→3b→3c→3d。stage3a（1477-1575）: `ticket_consumptions RESERVED→CONSUMPTION_UNKNOWN_FROZEN`、`delivery_entitlements DELIVERY_DISPATCHED_VERIFYING→DELIVERY_UNKNOWN_FROZEN`、`payment_attempts PENDING_CHARGE→CHARGE_UNKNOWN_FROZEN`、`REFUND_PENDING→REFUND_UNKNOWN_FROZEN`、`CHARGE_CONFIRMED_PENDING_FULFILL→（完了行あり）LEDGER_CONTRADICTION_FROZEN /（無し）CHARGE_CONFIRMED_UNFULFILLED_FROZEN`、slot 各種凍結。stage3b（1577-1674）: `companion_request_ledger PENDING` を導出確定。stage3c（1676-1732）: slot 戦績再駆動。stage3d（1734-1779）: JP 凍結。
- **呼出**: `FuguGachaPlugin.java:110-136`（`runStartupRecovery`）→ `:154-156` で `new GachaPullService`＋`bindLedger`。`onDisable` 385-406 は `pullService.shutdown()`→…→最後に `gachaLedgerDb.close()`。
- **shutdown**: `GachaPullService.java:153-159`（単一 daemon executor）、`:1345-1371`（inFlight 最大 3 秒待ち→`awaitTermination(2s)`→`shutdownNow()`、未開始タスク回収なし）、`:4407-4413`（`dispatchOfflineShutdownTask`）。
- **S2C/C2S**: `GachaWireCodec.java:24-31`（`FGC1` 262,144B / `FGK1` 4,096B、version 1）、`:392-480`（S2C 全キー順序固定・末尾 B-248 拡張）、`:483-572`（requireCore 必須コア 10 キー）、`:610-647`（C2S 全キー）。`GachaCompanionBridge.java`: 受信 208-236、`preGate` 243-338、OPEN 428-454、SELECT_RARITY 455-464、PULL_COIN 465-484（`st.selectedRarity=COMMON` 強制）、OPEN_TICKET 485-502、OPEN_MULTI 503-526、BUY_TICKET 527-561、CLAIM 562-573、RESUME 574-599、CONFIRM_SESSION 616-645、REROLL 646-733、buildSnapshot 788-904、`pendingCount` 807、`playerBalanceMinor` 919-950（失敗時 0L）。
- **管理コマンド**: `GachaCommand.java` 応答 `^OK ...` / `^ERR <CODE> <detail>`（15-23, 45-56）。`admin payments` 626-751、`admin casino` 839-915、`admin ledger reconcile-unknown/resume-delivery` 917-1008。`pity drop ...` 365-509。`targetFrozen` 348-358。タブ補完 1129-1197。
- **券面**: gacha 側 `GachaTicketItems.java`（115行）と core 側 `fugu-core-plugin/.../ticket/GachaTicketItems.java`（76行）は**完全な二重実装**（同一 PDC キー・同一 lore 文言）。core 側は `EntitlementItemPayload.java:158` で使用。
- **設定**: `FuguGachaPlugin.onEnable`（63-330）の順序: core-mail fail-closed(68-73)→schema-version 型(75-80)→`GachaDropPityPolicy.fromConfig`(84)→`GachaLedgerDb`＋`GachaLedgerYamlMigration.startupInitialize`(85-94)→`CasinoStatsStore.open`(106-108)→`runStartupRecovery`(110-136)→`GachaConfigMigration.migrateFile`(137-152)→`new GachaPullService`(154)。設定値の起動時検証はほぼ無い。

### 2.3 Companion UI・プロトコル

- **`GachaSnapshot`**（fugu-companion-client、39 コンポーネント、11-50）、`formatCoins`（345-350: `clamp(scale,0,4)`）、`rarityBandHintJa`（455-473: 固定文言）。`GachaProtocolCodec` 26-44/62-310（サーバー WC とバイト一致ミラー）。`GachaClientState` 58-111（ブートストラップ状態機械）、64-67（seq）、120-134/202-232（inFlight 解放）。
- **画面** `FuguGachaScreen.java`: 関数一覧は §2.3 調査（`init` 183-461、`onSnapshotUpdated` 143-172、`syncWidgets` 478-565、`extractRenderState` 592-656、`mouseClicked` 1977-1993、`keyPressed` 1996-2022、テストフック 2052-2200）。**スクロール実装なし**。タブは `dropPityTabSelected` boolean 1 個、`GachaLayoutMath.gachaTabRect/dropPityTabRect`（82-91）が 2 等分、`tabY/stageY`（158-159）。新規タブは (1) LM タブ矩形の n 等分化、(2) タブ選択 enum、(3) init のウィジェット生成、(4) `renderShowcaseStage` 分岐、(5) ツールチップ、(6) `onSnapshotUpdated` 再構築条件、(7) レイアウトテスト／撮影フック。
- **個別不具合の接続点**:
  - GUX03: SC 736-748・GN 238-240/177-189/191-222・SC 2215-2220/487-488/530/539/544/556/573-576。
  - GUX04: SC 1039-1044（notice 幅超過＋outcomes 非空で「開封完了」に差替）・BR 740-748（失敗時 outcomes/eventId をクリアしない）。
  - GUX05: BR 807（`pullService.pending().size(id)`＝旧 YAML pending）・849・SC 514/515-517/630-637/1806-1814・BR CLAIM 562-573。
  - GUX06: BR 919-950（失敗時 0L）・841・SN 15・SC 706。
  - GUX07: GN 72-95（`AbstractContainerScreen` は閉じて開く、他画面は保持のみ）。
  - GUX09: SC 218-219/246-247/258-259/2008-2009（音先行・戻り値無視）・GN 114-131/191-222。
  - EC87: SC 1249-1255（コイン価格行に選択中チケットの天井）・BR 465-477（PULL_COIN は COMMON 強制）。
  - EC93/EC94: SN 345-350/455-473・SC 1245。
  - GUX10: LM 141-147（`max(360, width-16)` で幅 320 はみ出し）・SC 263-276。
  - EC89: `GachaSessionStore.java:82-90`、`GachaReelGui.java:225-228,285-295`。
  - HNVS21: `GachaPullService.java:3051-3063,3084-3097`。
- **テスト**: client `GachaProtocolAndJuiceTest` / `GachaProtocolCompat4WayTest`、fabric `FuguGachaLayoutTest`、gacha 44 テストファイル（B248 系 6 含む）。clientBot `AuctionGachaUiBotScenario`（`auction-gacha-ui`、01-04 オークション、05-10 ガチャ、入手天井タブ、狭幅 360×226、`real-client-test.ps1` 762-815 の seed 検証）。

### 2.4 検証シナリオ・設定

- ライブ: `distribution/live-test/scenarios/b175-gacha-reborn-core.mjs`（6 ステップ）、`b248-gacha-ticket-pity.mjs`（13 ステップ）。
- 実クライアント: `distribution/scripts/real-client-test.ps1` の `auction-gacha-ui`（§2.3 参照）。証跡は `docs/audits/`。

---

## 3. 実装設計

### 3.1 パッケージ A（サーバー堅牢化）

- **A-1（EC105）入力競合の排他**: `GachaTicketListener` に「スロット着席中／スロットスピン中は券使用を拒否」、`SlotMachineListener` に「ガチャの未確定セッション・スピン（pull）中はスロット操作を拒否」を追加。状態確認は `GachaPullService` の公開照会（新規 `isBusyFor(playerId)`）と `SlotMachineManager`/`SlotSitBridge` の照会を使う。優先順位: 着席中はスロット操作を優先し券クリックはキャンセルのみ。相互参照は `FuguGachaPlugin` の配線で注入（テスト可能な interface 経由）。ユニットテストで「着席中の券右クリック→券不変・メッセージ」「ガチャ進行中のスロット右クリック→課金なし」を検証。
- **A-2（GUX01）旧 GUI の入力限定**: `GachaMenusListener.onClick` と `GachaReelGuiListener.onClick` に `ignoreCancelled = true` を追加。`event.getClickedInventory()` がトップ Inventory であること、`event.getClick()` が `LEFT`/`RIGHT` のみ許可（Shift・数字キー・DROP・SWAP 等は cancel のみで処理しない）。ドラッグは cancel のみ。
- **A-3（GUX02）まとめて開封の明示**: `GachaMenuGui.fill` の open10 ボタン lore を動的生成: `pickBestAutoOpenRarity` と同一ロジックで「対象: <券種日本語名>（所持 N 枚） / 最大 10 枚を開封」を表示。0 枚なら「対象チケットなし」。コマンド `/gacha open10` の引数なし挙動は不変（互換）。
- **A-4（CB131）模擬イベント**: `GachaChestListener.onPlace` 冒頭で `RegionProbeContext.isProbing()` なら return（印を付けない）。ユニットテストで `RegionProbeContext.enter()` 中の模擬 `BlockPlaceEvent` 後に PDC 印が無いことを検証。
- **A-5（EC72）破損セッションの上書き防止**:
  - `GachaSessionStore.bindLedger` で `listSessions()` のうち `fromRow` が null を返した行の player UUID を `corruptSessionPlayers` に記録（ログは行のみ、秘密なし）。
  - `GachaPullService` の全新規抽選入口（2022 / 2156 / 2449 / 2271 / 2723）で「`sessions.get(playerId) != null` または `corruptSessionPlayers.contains(playerId)`」なら拒否。メッセージは既存の「未完了のガチャがあります」に「（要復旧）」を付ける。
  - 管理復旧: `/gacha admin ledger discard-corrupt-session <player|uuid> <evidence>` を追加（`admin_reconcile_audit` 記録、空 evidence は `ERR EMPTY_EVIDENCE`、対象なしは `ERR INVALID_STATE_OR_CAS` 系、成功 `^OK ledger discard-corrupt-session <uuid>`）。**削除前に `GachaSessionStore.isCorruptSession(uuid)` を確認し、健全セッションは `ERR INVALID_STATE_OR_CAS` で拒否**（パトロール B-02 反映）。実行後は `refreshCorruptSessions()` で再読込。破損マーカーの解除は `refreshCorruptSessions()` / 明示 API のみで、`put`/`take` では自動解除しない（A-03 反映）。
- **A-6（EC86）極上の Fail-Closed**: `GokujoPrizePool.fromConfig` の内蔵 4 品フォールバックを撤去し、prizes が空・id/label 空・weight が 0 以下/非数値の場合は例外。`win-chance-percent` は 0〜100 の有限値のみ（範囲外は例外）。`FuguGachaPlugin.onEnable` で GachaPullService 生成前に検証し、設定不備は起動 fail-closed（`delivery.core-mail-transfer-enabled=true` と同様に disable＋明確なログ）。既存テスト `GokujoPrizePoolTest` のフォールバック期待は新仕様に更新。
- **A-7（EC78）極上 Companion の失敗返却**: `openTicketBatch` の GOKUJO 分岐で `fulfillConsumption` の成否を判定し、失敗時は成功結果を返さず失敗メッセージのみ返す（演出・当選通知・「極上当選」を出さない）。クラシック経路と同様に TX 成功時のみ `announceGokujoWin`。さらに、`prepareGokujo` の結果（hit/claimId/prizeId/prizeLabel）を消費 attempt に紐づけて **TX 前に永続化**する: 新テーブル `gokujo_prepare_attempts (attempt_id PK, player_uuid, hit INTEGER, claim_id TEXT, prize_id TEXT, prize_label TEXT, created_ms INTEGER, updated_ms INTEGER)` をスキーマ v2 で追加し、`prepareGokujo` 直後に upsert。TX 成功時は従来どおり `gokujo_wins` へ。（実装注記: upsert 失敗時はログのみで履行 TX を継続する。凍結行と attemptId で追跡は可能だが当選詳細は失われ得る既知の制約。厳格化はパトロール指摘に応じて判断）
- **A-8（EC83）券面誤記**: gacha / core 両方の `GachaTicketItems.java` の非極上 lore を「同レア9枚→1ランク上 / 1枚→1ランク下×9枚」に修正（実処理 `GachaTicketUpgrade` と一致）。極上 lore の「9枚→極上 / 極上1枚→もりもり9」は実装確認のうえ正確な文言へ。両ファイル同期＋単体テストの文言アサーション追加。

### 3.2 パッケージ B（Companion ガチャ画面）

- **B-1（GUX03）切替保留ロック**: `FuguGachaScreen` に `pendingRaritySelection`（nullable）を追加。券種クリックで即 `pendingRaritySelection = 対象` をセットし、`GN.selectRarity` を送信。`onSnapshotUpdated` で `snapshot.selectedRarity()` が pending と一致したら解除。**pending 中は開封・再抽選・購入など有料系アクションを無効化**し、`activeSelectedRarity()` は pending を返す。2 秒のタイムアウトで解除（旧サーバー互換）。サーバー側は既存の SELECT 処理を維持。
- **B-2（GUX04）失敗通知の優先**: SC 1039-1044 の「notice 幅超過＋outcomes 非空→開封完了に差替」を撤去し、失敗 notice はそのまま失敗文言を表示。BR の失敗時は `notice` を設定しつつ結果のクリアはしない（前回結果はホバー用に保持可）。成功時は従来どおり notice を空にし結果を更新。
- **B-3（GUX05）未受取件数の台帳化**: `GachaLedgerDb` に `countPendingDeliveries(playerUuid)`（`delivery_entitlements` の未完了状態: PENDING_DELIVERY / DELIVERY_DISPATCHED_VERIFYING / DELIVERED_INVENTORY_VERIFYING / DELIVERY_UNKNOWN_FROZEN / PARTIAL_DELIVERED_PAUSED を対象）を追加し、`GachaCompanionBridge.buildSnapshot` の `pendingCount` と CLAIM の判定を台帳優先に変更（台帳未オープン時のみ旧 `GachaPendingStore.size` フォールバック）。
- **B-4（GUX06）残高取得成否**: S2C 末尾に `balanceOk`（boolean、旧サーバー時は true 既定）を追加。BR `playerBalanceMinor` を `BalanceResult(ok, minor)` にし、取得失敗・未接続・例外は ok=false。SC は `balanceOk=false` のとき残高表示を「残高取得失敗」にし、0 表示にしない。`GachaSnapshot` に `balanceOk`（旧サーバー時 true）を追加。
- **B-5（GUX07）画面遷移の保留統一**: GN 72-95 で `snap.open()` 受信時、`FuguGachaScreen` 表示中→更新、`active==null || AbstractContainerScreen`→従来どおりコンテナを閉じて開く、それ以外のカスタム画面→`pendingGachaOpen` フラグを保存し、その画面が閉じられた次の機会（`ClientTickEvents` 等の既存パターン）に開く。`open=false` かつガチャ画面表示中は従来どおり閉じる。
- **B-6（GUX09）送信失敗の可視化**: `GachaNetworking.sendAction/sendDurable/sendPlain` の戻り値を結果種別（OK / NOT_ACTIONABLE / LOCKED / INVALID / ERROR）に変更。SC の buy1/buy5/claim/resume/classic クリックは送信成功時のみ操作音を鳴らし、失敗時は画面 notice（日本語）に理由を表示（「応答待ちです」「操作できません」「送信に失敗しました」等）。既存の音・クリック挙動が成功時に変わらないこと。
- **B-7（EC87）コイン価格行の天井表示**: SC のコイン 1 回行から選択中チケットの天井併記を撤去し、「コイン1回: 100C（コモン）」のようにコイン抽選が COMMON 固定であることを明示。選択中チケットの天井はチケット棚・天井メーター側に表示（既存）。必要なら S2C は変更しない（クライアントのみで完結）。
- **B-8（EC93/EC94）桁・レベル案内の設定追従**: SN `formatCoins` の `clamp(scale,0,4)` を実 scale（0..6）対応へ。S2C 末尾に `enchantMaxLevel`（int）と `bandHints[{rarity, mainMin, mainMax, upsideMin, upsideMax}]`（11 件）を追加し、SC の `排出目安` 文言をサーバー実設定から生成。旧サーバー時は既存固定文言へフォールバック。
- **B-9（GUX10）幅 320**: サポート最小 360×226 を維持し、360 未満は非対応と計画書・コードに明記（320 対応は非ゴール）。レイアウトテストの 360 検証は維持。
- **B-10（EC89）上振れ通知**: `GachaSessionStore` / `GachaReelGui` の再抽選後通知を、`upside` 実値（levelRoll.upside()）に基づいて判定するよう修正。天井強制（pityForced）と上振れ（upside）を混同しない。（実装注記: クライアントの `PullOutcome` には upside フラグが無いため、開封演出内の結果別上振れラベルはサーバー生成ロジックが正本。履歴ツールチップは `HistoryEntry.upside` を使用）（実装注記: クライアントの `PullOutcome` には upside フラグが無いため、開封演出内の結果別上振れラベルはサーバー生成ロジックが正本。履歴ツールチップは `HistoryEntry.upside` を使用）
- **B-11（HNVS21）天井ラベル**: `GachaPullService.java:3051-3063,3084-3097` の「天井」ラベルを、実際に天井が発動した結果（pityTriggered 等）のみに付与するよう条件修正。1 枚＋無料分の最高品に誤って付かないことをテスト。
- **B-12（EC388）**: 今回対象外（東京 02:00 切替を現行仕様として維持）。

### 3.3 パッケージ D

- **D-1（新機能）抽選履歴・景品図鑑**:
  - **収集数の最終定義（パトロール C-01/B-07 反映）**: 図鑑タイトルの「収集 N 種」はサーバー `codex` のレアリティ行 `ownedCount`（保持最大 300 件の distinct 集計、GOKUJO レアリティ行は `gokujo_hit=1` のみで、クライアントは合算から除外）＋極上景品行の `won` 数。ユニーク一覧は「直近 30 件の履歴から抽出した収集景品」と見出し・ツールチップで明示分離する。GOKUJO 当選履歴の素材は `NETHER_STAR` 固定のため、GOKUJO レアリティ行を合算すると極上景品行と二重計上になるのを防ぐ。
  - スキーマ v2 で `gacha_pull_history` を新設: `history_id TEXT PK`（UUID）、`player_uuid TEXT NOT NULL`、`created_ms INTEGER NOT NULL`、`source TEXT NOT NULL`（COIN/TICKET/MULTI/FREE/REROLL/GOKUJO/...）、`rarity TEXT NOT NULL`、`material_name TEXT`、`item_name_ja TEXT`、`enchant_key TEXT`（正規キー）、`enchant_name_ja TEXT`、`enchant_level INTEGER`、`tier TEXT`、`upside INTEGER NOT NULL DEFAULT 0`、`pity INTEGER NOT NULL DEFAULT 0`、`free_spin INTEGER NOT NULL DEFAULT 0`、`gokujo_hit INTEGER NOT NULL DEFAULT 0`、`gokujo_prize_label TEXT`。INDEX `(player_uuid, created_ms DESC)`。
  - 記録: 単発・一括・Companion 確定・コイン・無料・再抽選・極上を含む全経路で記録。無料子とセッション確定（finalizeSession/confirmCompanionSession）は確定 TX 内、それ以外は確定 TX 成功直後の独立 TX で INSERT（実装注記: 確定 TX 自体が失敗した場合は履歴が残らない＝欠落側で誤記録なし。完全な同一 TX 化は将来の強化）。保持上限（Q1 回答: **300 件/人**）を超えたら記録 TX 内で最古を DELETE。
  - S2C 末尾追加: `historyPresent`（boolean）、`history`（直近 30 件配列: `rarity, itemNameJa, enchantNameJa, enchantLevel, tier, source, createdMs, upside, pity, freeSpin, gokujoPrizeName`）、`codex`（`rarity, labelJa, mainMin, mainMax, upsideMin, upsideMax, ownedCount` の 11 件＋極上 `gokujoPrizeId, label, won` 4 件＋収集ユニーク数）。
  - UI: 3 タブ目「履歴・図鑑」を追加（`GachaLayoutMath` のタブを n 等分化）。履歴ページ（**10 件/ページ**、前/次）と図鑑ページ（レアリティ帯＋極上当選マーク＋収集数）を切替。スクロールは既存にないためページ送りボタン方式。旧サーバー（`historyPresent` なし）は 3 タブ目非表示。
  - テストフック: `showHistoryTabForTest()` / `showCodexTabForTest()` 等を追加、`auction-gacha-ui` に撮影カットを追加。
- **D-2（EC84/EC85）**: `GachaLevelBands.oddsLines` から GOKUJO（実物抽選・帯不要）を除外し、極上の説明は `GokujoPrizePool.oddsLines` に一本化。極上券面の確率固定値を撤去し「当選確率はサーバー設定に準拠（/gacha odds 参照）」と設定連動文言へ（gacha / core 両方の `GachaTicketItems`）。必要なら core 側にシステムプロパティ等で確率を渡さない（固定値を持たない方針）。`GokujoPrizePool.oddsLines` に実確率・実景品が載ることをテスト。
- **D-3（EC90/EC92/EC398）**:
  - EC90: `rerollSession` のフォールバック（material/enchant 解決失敗時に `rollItem()`/`rollEnchant()` で引き直す）を撤去し、解決不能なら再抽選失敗（エラー通知・課金/返金は既存経路で安全に戻す）。正規キー化（D-4）で解決不能自体を減少させる。
  - EC92: 0 円再抽選でも有料経路と同じ進行メッセージ・完了末処理を通すか、0 円時は送信前に「無料再抽選」経路として表示・通知を統一（「再抽選中…（無料）」）。決済側は `prepareZeroCostPayment` のまま維持。
  - EC398: `GachaRerollCosts.cost` を `Math.addExact` 等でオーバーフロー検査し、`int` 上限超過は例外（設定不正は起動時 fail-closed）。`fromConfig` で負値・上限超過を拒否。
- **D-4（EC393/EC395）**:
  - EC395: `GachaPrizePool.buildPrize` で `enchantKey = enchant.getKey().toString()`（`namespace:path` 正規形）を保存。`GachaSessionStore.resolveEnchant` と `GachaPullService.resolveEnchantByKey`/`enchantComponent` は正規キーの完全一致のみ（末尾一致フォールバック撤去）。旧 bare key の既存セッションのみ `minecraft:<key>` 完全一致で互換解決（他 namespace には解決しない）。`GachaFishingOdds.matchesKey` も正規キー完全一致へ。PDC `fugu:enchant_true_key` の既存形式との互換を確認し、必要なら正規キーで上書き。
  - EC393: `GachaPrizePool` にプール版定数（`POOL_VERSION`、例: 2）を導入。`gacha_sessions` に `prize_pool_version INTEGER NOT NULL DEFAULT 0` を追加し、抽選時に記録。`GachaSessionStore.defaultRebuildPrize` は現在のプールで無条件再生成せず、記録版が現行版と一致する場合のみ列情報から再構築、不一致は再構成不能（null→A-5 の凍結対象）。履歴行にも `pool_version` を記録（任意）。
- **D-5（EC69/EC70/EC73）自動再開**:
  - 起動時 recovery の **stage3a（PENDING_CHARGE 凍結）より前**に Core 照会フェーズを追加（§3.6）。`PENDING_CHARGE` 行ごとに `lookupSinkChargeAsync` を呼び、`FOUND`(COMMITTED・hash 一致)→`CHARGE_CONFIRMED_PENDING_FULFILL`（`charge_op_id` 記録）、`NOT_FOUND`→`CHARGE_REJECTED_DEFINITIVE`、`PAYLOAD_MISMATCH`→`LEDGER_CONTRADICTION_FROZEN`、`UNSUPPORTED`/`ERROR`/タイムアウト（上限 3 秒）→従来どおり `CHARGE_UNKNOWN_FROZEN`。照会は**サービス全体の単一デッドライン（開始時刻＋3 秒）**を Phase1 と recovery フックで共有して同期待機し、期限超過後は照会をエンキューせず即凍結する（行ごと 3 秒の累積なし。パトロール B-01 反映）。
  - 起動時 recovery（stage3a の後、stage3b の前）に「自動再履行」段階を追加（`RecoveryHooks` 経由で `GachaPullService` に委譲）:
    - `payment_attempts.state = CHARGE_CONFIRMED_PENDING_FULFILL` または `CHARGE_CONFIRMED_UNFULFILLED_FROZEN` で、完了行が無いもの → `action_kind` ごとの再履行（実台帳の語彙は `TICKET_BUY / COIN_CLASSIC / COIN_COMPANION_NEW / COIN_COMPANION_LEGACY / REROLL_*`。設計語彙エイリアス BUY_TICKET/PULL_COIN 等も対応。チケット消費系 OPEN_TICKET/OPEN_MULTI は決済 attempt ではなく `ticket_consumptions` 側で `recoverTicketConsumptionOnJoin` が担当）。景品結果が未確定のものは新規に抽選して履行（乱数結果を保存していないため）。同一 TX の完了行存在チェックで二重履行を防止。失敗時は従来の凍結状態を維持（`CHARGE_CONFIRMED_UNFULFILLED_FROZEN` から昇格した行が失敗した場合は `GachaLedgerDb.demoteConfirmedPendingFulfillToFrozen(attemptId)` で凍結状態へ戻す。A-01 反映）。
    - `CHARGE_UNKNOWN_FROZEN` / `REFUND_*` / `LEDGER_CONTRADICTION_FROZEN` / 配送不明 / slot JP は**凍結維持**。
  - ログイン時復旧（`PlayerJoinEvent` 等、既存 `LoginEpochRegistry` の枠組みを利用）: 対象プレイヤーの `ticket_consumptions RESERVED` を `.dat` 指紋再検証し、未消費なら `NOT_CONSUMED` に確定（券は残る）、消費済みなら `CONSUMPTION_UNKNOWN_FROZEN` を経由せず履行 TX を再実行。履行不能なら凍結維持。`CONSUMPTION_UNKNOWN_FROZEN` で消費検証済みのものも同様に再履行を試行。
  - EC70: `shutdown()` の executor 未開始タスクについて、`shutdownNow()` が返した未実行タスクをログ＋（可能なら）attemptId を台帳に残し、上記起動時再履行の対象にする（`payment_attempts` は既に事前記録済みなので、未開始でも行が残ることをテストで確認）。台帳 close 順序（executor→台帳）は現行維持。
  - 管理コマンドは既存のまま。新たに自動再開結果を `RecoveryReport` に件数追加（ログのみ）。
- **D-6**: 現行維持（変更なし）。
- **D-7（PL235/EC390）**:
  - PL235: 一括/単発の `LifeNotes.rareTicket` 判定を、`upside` を含む実効分類（3370-3372 と同じ規則）に基づかせる。`LifeNotes.rareTicket(Rarity, boolean upsideOrTier)` 等の拡張。UNCOMMON 券の上振れ（RARE 相当）で `GACHA_RARE` 履歴が出ることをテスト。
  - EC390: `fulfillTicketPurchase` 成功後に `LifeNotes.ticket` を 1 回発行（既存 `deliverTicket` 経路と二重にならないよう経路確認）。
- **D-8（EC396/EC397）設定検証**:
  - EC396: `GachaLevelBands` ctor で `mainWeight <= 0 || upsideWeight <= 0` を拒否（両方正の整数）。`fromConfig` 不正は onEnable fail-closed。
  - EC397: `free-spin-chance-percent` を 0.0〜100.0 の有限値のみ許可（NaN/Infinity/範囲外は fail-closed）。`GachaPullService.freeSpinChancePercent()` を検証済みフィールドへ。6 箇所すべてが同じ値を参照。各境界の単体テスト。

### 3.4 スキーマ v2・互換

- `GachaLedgerDb.SCHEMA_VERSION` を 1→2。
- 追加: `gacha_pull_history` 新規テーブル、`gacha_sessions.prize_pool_version` 列、`gokujo_prepare_attempts` 新規テーブル。
- 既存 DB の起動時移行: `CREATE TABLE IF NOT EXISTS`＋列存在確認のうえ `ALTER TABLE ADD COLUMN`。トランザクション内で実施し、失敗時は fail-closed（既存 `startupInitialize` の失敗→disable に乗せる）。
- 既存テーブルの列・意味・状態語彙は不変。
- `FGC1`/`FGK1` は version 1 固定。S2C 末尾キー追加（`historyPresent, history, codex, balanceOk, enchantMaxLevel, bandHints`）のみ。旧クライアントは未知キー無視、新クライアントは旧サーバー時に既定値（`historyPresent=false`, `balanceOk=true`, 固定文言）で動作。`requireCore` の必須キーは増やさない（新キーは任意扱い）。`GachaProtocolCompat4WayTest` を新キー対応で拡張。

### 3.5 起動時設定検証（fail-closed 一覧）

| キー | 条件 | 挙動 |
|---|---|---|
| `gokujo.prizes` | 空・id/label 空・weight<=0/非数値 | onEnable disable＋ログ |
| `gokujo.win-chance-percent` | 0..100 の有限値以外 | onEnable disable＋ログ |
| `level-band-main-weight` / `level-band-upside-weight` | どちらか <=0 または非整数 | onEnable disable＋ログ |
| `enchant-max-level` | <1 | 既存どおり例外→disable |
| `free-spin-chance-percent` | 0..100 の有限値以外 | onEnable disable＋ログ |
| `reroll-cost-dirt-*-minor` | 負値・`int` 上限超過・FULL 加算オーバーフロー | onEnable disable＋ログ |

注: 既存 config.yml の値はすべて範囲内。デフォルト値も範囲内。

### 3.6 Core 課金照会 API（Q3 対応・新規）

- **`fugu-core-api`（`dev.fugu.api.currency.CurrencyService`）**: default fail-closed メソッドを追加（既存実装者・他プラグインを壊さない）。
  - `default CompletableFuture<ChargeLookupResult> lookupSinkChargeAsync(ChargeLookupRequest request)` → default は `ChargeLookupResult.unsupported()`。
  - `ChargeLookupRequest(IdempotencyKey idempotencyKey, PlayerId playerId, String sinkAccountId, long amountMinor, String reason)`（`PostingRequest` と同要素。既存の型・パッケージに合わせる）。
  - `ChargeLookupResult(Status status, Optional<OperationId> operationId, Optional<OperationStatus> operationStatus)`、`Status = FOUND | NOT_FOUND | PAYLOAD_MISMATCH | UNSUPPORTED | ERROR`。
- **`fugu-core-paper`（`CurrencyCore`）**: `engine.submit`（writer 直列化）内で `SELECT operation_id, status, payload_hash FROM operations WHERE idempotency_key = ?` を**読み取り専用**で実行。`postSinkChargeTx` と同じ式（`sink|key|player|currency|amount|reason` の SHA-256）で payload hash を再計算して一致検証。一致→`FOUND`＋operationId/status、行なし→`NOT_FOUND`、hash 不一致→`PAYLOAD_MISMATCH`、例外→`ERROR`。**書込・残高変更・新規 operation 作成は一切しない**（`replayIfPresent` は呼ばない）。
- **Gacha 側**: 起動 recovery の前に `PENDING_CHARGE` 行のキー・payload を台帳列（`charge_idem_key`, `amount_minor`, `player_uuid`, `currency_id`, `action_kind`→`chargeReason`）から再構成して照会（§3.3 D-5）。`FOUND` かつ status が COMMITTED の場合のみ課金確定として `CHARGE_CONFIRMED_PENDING_FULFILL` へ（`charge_op_id` 記録、`charge_replay` は 0 のまま）。`FOUND` で COMMITTED 以外は `CHARGE_UNKNOWN_FROZEN` 維持。
- **テスト**: Core 側「未登録キー→`NOT_FOUND`・operations/残高不変」「COMMITTED 登録済み→`FOUND`・同一 opId・残高不変」「payload 改変→`PAYLOAD_MISMATCH`」「default 実装→`UNSUPPORTED`」、Gacha 側「照会結果 5 分岐→状態遷移・再履行／凍結」。
- **失敗時**: `UNSUPPORTED`（Core が未対応版）・`ERROR`・3 秒タイムアウトは従来の `CHARGE_UNKNOWN_FROZEN` にフォールバックし、起動を止めない。

---

## 4. レーン分割（ファイル非重複・並列委譲）

実装は `ember-max`（Muse Ember 1.1 / max）へ委譲し、指揮官は実装しない。自己検証禁止。独立パトロールは Wave 完了後に 4 体並列。

| Wave / レーン | 担当モデル | 対象ファイル（完全非重複） | 内容 |
|---|---|---|---|
| **Wave 0: Lane 0（契約・スキーマ）** | ember-max | fugu-gacha: `GachaLedgerDb.java`（スキーマ v2 DDL・移行・新 API シグネチャ）, `GachaWireCodec.java`（末尾キー契約）, `GachaCompanionBridge.java` の公開シグネチャ部分, `GachaSnapshot.java`（client 側新フィールド）＋ `GachaProtocolCodec.java` 契約, `GachaProtocolAndJuiceTest` / `GachaProtocolCompat4WayTest` の新キー往復テスト, `GachaLayoutMath.java`（n 等分タブ矩形の契約）／`fugu-core-api`: `CurrencyService.java`（`lookupSinkChargeAsync` default メソッド＋`ChargeLookupRequest`/`ChargeLookupResult` 契約、default テスト） | スキーマ v2・S2C 末尾キー・新 API・Core 照会 API の契約固定、両側 codec の往復テスト PASS。以後のレーンはこの契約に従う |
| **Wave 1: Lane S1（サーバー本体）** | ember-max | fugu-gacha: `GachaPullService.java`, `GachaSessionStore.java`, `GokujoPrizePool.java`, `GachaPrizePool.java`, `GachaLevelBands.java`, `GachaRerollCosts.java`, `GachaTicketListener.java`, `SlotMachineListener.java`, `GachaChestListener.java`, `GachaMenusListener.java`, `GachaReelGuiListener.java`, `GachaMenuGui.java`, `GachaTicketItems.java`, `LifeNotes.java`, `GachaFishingOdds.java`, `GachaReelGui.java` ＋ 対応単体テスト（新規含む） | A-1〜A-8, D-2, D-3, D-4, D-7, D-8 のサーバー実装＋単体テスト |
| **Wave 1: Lane CORE（Core 照会実装）** | ember-max | fugu-core-paper: `CurrencyCore.java`（`lookupSinkChargeAsync` の読み取り専用実装・payload hash 検証・5 状態）＋対応単体テスト（`fugu-core-api` は Lane 0 が interface 契約・default テストを担当し、CORE は `fugu-core-paper` のみ） | §3.6 Core 課金照会 API 実装。書込・残高変更・新規 operation 作成を一切しない |
| **Wave 1: Lane S2（台帳・Bridge・コマンド・配線）** | ember-max | fugu-gacha: `GachaLedgerDb.java` 実装, `GachaCompanionBridge.java` 実装, `GachaCommand.java`, `FuguGachaPlugin.java`, 新規 `GachaPullHistory*` / `GokujoPrepareStore*` 等の新クラス, `distribution` 不要（D1 が担当）＋ 対応単体テスト | D-1 履歴記録 API・S2C 履歴/図鑑データ、D-5 自動再開・ログイン復旧・起動時 Core 照会呼出（§3.6）、A-5 管理コマンド、A-7 極上準備永続化、B-3/B-4 スナップショット、設定検証の onEnable 配線、FGC1 契約の最終整合 |
| **Wave 1: Lane C1（Companion 画面）** | ember-max | fugu-companion-fabric: `FuguGachaScreen.java`, `GachaNetworking.java`, `FuguGachaLayoutTest.java`（新規/更新）, `AuctionGachaUiBotScenario.java`＋ fugu-companion-client のクライアント内ヘルパーで Wave 0 が触らないファイル（`GachaSnapshot.java` の formatCoins/rarityBandHintJa 等は Wave 0 契約後に C1 が実装。Wave 0 はフィールド追加まで） | B-1, B-2, B-5, B-6, B-7, B-8, B-10（クライアント表示）, B-11（クライアント表示）, D-1 履歴・図鑑タブ UI、clientBot 撮影カット拡張 |
| **Wave 1: Lane D1（検証・ドキュメント）** | ember-max | distribution: `real-client-test.ps1`（auction-gacha-ui 分岐最小追記）, 必要なら `live-test/scenarios/*` 新規/追記。docs/audits（検証記録は指揮官・パトロールが作成） | 実クライアント撮影手順・ライブシナリオ拡張、検証手順書 |
| **Wave 2: 検証・パトロール** | 指揮官 + patrol 4 体 | 変更ファイル＋設計書該当節 | 単体全実行・パトロール 4 体・修正・再パトロール |
| **Wave 3: 実機検証** | 指揮官統括 | slot-2/slot-3 予約 | 実クライアント OpenGL `auction-gacha-ui -RequireCompanion` 2 回連続、回帰ライブ 2 シナリオ、Visual QA、証跡保存 |

補足:
- Wave 0 と Wave 1 は直列（契約固定が先）。Wave 1 の S1 / S2 / C1 / D1 / CORE はファイル非重複で並列可。ただし S1 と S2 は `GachaPullService` ↔ `GachaLedgerDb` の新 API 呼出で境界を共有するため、Wave 0 のシグネチャに厳密に従う。
- Lane CORE（`fugu-core-paper` の照会実装）は S2 の起動時照会の依存。Wave 0 の `fugu-core-api` `CurrencyService` interface 追加後に並列実装し、S2 は確定シグネチャに従って呼び出す（タイムアウト・UNSUPPORTED・ERROR は凍結へフォールバック）。
- `FuguGachaPlugin.java` は S2 のみが触る（S1 は必要な配線変更を S2 への依頼として設計メモに明記）。ただし S1 が A-1 の相互参照注入に `FuguGachaPlugin` の変更を必要とする場合は、先に Wave 0 で配線用コンストラクタ/セッターのシグネチャを固定し、S2 が配線する。
- `fugu-core-plugin/.../GachaTicketItems.java`（EC83/D-2 の文言）は S1 が触る。対象モジュール登録に `fugu-core-plugin`・`fugu-core-api`・`fugu-core-paper` を追加する（競合レーン `b272` は `FuguCorePlugin.java` 等のみで `GachaTicketItems.java` には触れていないことを確認済み。`CurrencyService` の default メソッド追加は既存実装者を壊さない）。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。

---

## 5. 検証計画

1. **単体テスト（全実行・結果保存）**:
   - `:fugu-gacha:test --rerun-tasks --no-daemon`
   - `:fugu-companion-client:test`
   - `:fugu-companion-fabric:test` ＋ `:fugu-companion-fabric:compileClientBotJava`
   - `:fugu-core-plugin:test`（既知環境依存 1 件 skip は記録）
   - 結果を `docs/audits/2026-12-19-B-279-unit-tests.txt` に保存。`BOT_HITS=0` / `JIJ_BOT_HITS=0`。
2. **独立パトロール 4 体（ember-patrol ×3 ＋ subq-savant ×1、Read-Only・新規）**:
   - A: S1 サーバー本体（A 系・D-2/3/4/7/8 のコードと単体テスト）
   - B: S2 台帳・Bridge・自動再開・スキーマ移行（A-5/A-7/D-1 記録/D-5/B-3/B-4/設定検証）
   - C: C1 Companion UI・プロトコル後方互換・レイアウト・clientBot（B-1〜B-11/D-1 UI）
   - D: Savant 横断（設計書契約との整合・状態遷移・スキーマ移行・4 組互換の抜け穴）
   - 初回 → P0/P1 修正 → 再パトロール → 全員 PASS（P0=0/P1=0）。
3. **実機・実クライアント（予約キュー経由・2 回連続 PASS）**:
   - `slot-2`/`slot-3` を `fugu-coord.ps1 reserve` で予約。
   - 回帰ライブ: `b175-gacha-reborn-core`（6 ステップ）・`b248-gacha-ticket-pity`（13 ステップ、時間予算 30 分）を 2 回連続 PASS。
   - 実クライアント OpenGL: `auction-gacha-ui -RequireCompanion` を拡張し、03 タブ（履歴・図鑑）、券種切替ロック、未受取件数、残高取得失敗表示等を撮影。2 回連続 PASS（`fuguErrors=0`・復元 SHA 一致）。
   - スクリーンショット証跡を `docs/audits/2026-12-19-B-279-evidence/` に保存（検証手順・日時と対応づけ）。
4. **独立 Visual QA**: `harness_bus_call_agy` の `gemini-4-neon-high` で新規スクショを目視、P0=0/P1=0。記録 `docs/audits/2026-12-19-B-279-visual-qa.md`。
5. **検証記録**: `docs/audits/2026-12-19-B-279-verification.md`。ゲーム内検証はスクリーンショット等の証拠付きのみ「検証済み」。証拠なしは未検証と明記。
6. 保護対象（本番・`pins.json`・本番 DB・`secrets/`・人 OP 名）は非接触。

---

## 6. リスク・注意点

1. **`feat/b272-actionbar-arbiter` とのマージ競合**: 同レーンが `GachaPullService.java` の ActionBar 呼出（L4469 付近）と `CasinoJuice/CrashService/SlotFx/SlotMachineManager` を変更済み。B-279 のブランチは main から分岐しているため、統合時に `GachaPullService.java` の該当箇所でコンフリクトし得る。統合時に両方を保持する。
2. **スキーマ v2 の既存 DB 移行**: `gacha-ledger.db` の既存データを壊さない。既存テスト（B248Wave0ContractTest 等）が SCHEMA_VERSION=1 を前提にしている場合は更新が必要。移行テスト（v1 DB→v2 で既存行保持・新テーブル/列追加）を必須にする。
3. **既存テストの仕様変更追従**: A-6（代替 4 品フォールバック撤去）、D-8（片側 0 重み拒否）、EC85（券面確率文言）で既存テストの期待値を更新する必要がある。テストの削除は禁止、新仕様のアサーションへ更新。
4. **4 組互換**: S2C の新キーは末尾追加・任意扱い。`requireCore` の必須キーを増やさない。旧サーバー×新クライアント、新サーバー×旧クライアントのテストを必ず通す。
5. **D-1 履歴のプライバシー**: 履歴は本人のもののみ送信（他プレイヤーの履歴を混ぜない）。景品名・エンチャント名に秘密情報は含まれない。
6. **D-5 自動再開の二重履行防止**: 同一 TX の完了行存在チェックを必ず通す。`PENDING_CHARGE`・配送不明・矛盾凍結は絶対に自動で動かさない。自動再開の対象は設計メモ §3.3 の限定リストのみ。
7. **旧 GUI**: A-2 でクリック種別を制限すると、既存テスト・スクリプトが数字キー等で操作していた場合に影響する。テストを確認して通常クリックへ更新。
8. **日本語/文字コード**: PowerShell でのファイル確認は文字化けし得るため、`read` ツールまたは `-Encoding UTF8` を使う。
9. **Core 照会 API の互換性**: `CurrencyService.lookupSinkChargeAsync` は default fail-closed メソッドとして追加し、既存実装者・他プラグインを壊さない。`CurrencyCore` の照会は `engine.submit` 内の読み取り専用検索のみで、operations/残高を変更しない（`replayIfPresent`・新規課金を呼ばない）。起動時の照会は上限 3 秒待機し、タイムアウト・`UNSUPPORTED`・`ERROR` は `CHARGE_UNKNOWN_FROZEN` にフォールバックして起動を止めない。
10. **`fugu-core-api` / `fugu-core-paper` のレーン重複**: 両モジュールは他レーンも触る。変更は `CurrencyService.java`（default メソッド・record 追加のみ）と `CurrencyCore.java`（照会実装のみ）に限定し、ファイル非重複を保つ。マージ時は他レーンの変更を保持する。

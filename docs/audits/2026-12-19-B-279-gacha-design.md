# B-279 設計メモ: ガチャ周り改修（A: 堅牢化 / B: Companion 画面 / D: 履歴・図鑑・本体整合・再抽選・再現性・台帳再開・履歴通知・設定検証）

- 日付: 2026-12-19
- 基準 main: `1d8c1192`
- worktree / branch: `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b279-audit-fix` / `fix/b279-audit-remediation`（初回実装は `feat/b279-gacha-overhaul`）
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
| 共有プロトコル | version 1 / hello 0.1.0 とC2Sのキー・送信意味は維持。S2Cのみ任意末尾キーを追加。旧接続で確認不能な有料操作を通すための既定値は使わない。 |
| 台帳 | `gacha-ledger.db` の既存テーブル・列・意味は不変。追加は新テーブル/新列のみ（スキーマ v2） |
| D-1 履歴・図鑑 | 保持 **300 件/人**、画面表示は **直近 30 件を 10 件/ページ**。図鑑は (a) レアリティ 11 種のレベル帯・排出説明、(b) 極上景品 4 種の当選済みマーク、(c) 自分が当選したことのあるユニーク景品一覧（実装は HistoryEntry に素材列が無いため景品名×エンチャント名で集計） |
| B-12（EC388 日次境界） | **今回対象外**（東京 02:00 切替を現行仕様として維持） |
| GUX10（幅 320） | **サポート最小 360×226 を維持**し、360 未満は非対応と計画書・コードに明記（320 対応は非ゴール） |
| D-5 自動再開（Q3） | **「さらに広く自動化」**: `PENDING_CHARGE` も Core 照会で自動判定する（Core の照会 API・冪等再送の安全性を追加調査中。結果を §3.3 に反映して確定） |

### 1.2 調査結果（Q3 確定）

- `CurrencyService` には charge の `IdempotencyKey` から読み取り専用照会できる既存 API が無い（`getStatus(OperationId)` は opId 必須だが `PENDING_CHARGE` は `charge_op_id` が NULL、`inspectOperationByIdempotencyKeyAsync` は gacha キー形式に非対応）。一方、同一 `chargeIdemKey`＋同一 payload の再送は `operations.idempotency_key UNIQUE` と `replayIfPresent`（既存 COMMITTED は `replay=true` で既存 opId を返し再課金しない）により二重課金しない（`CurrencyCore.java:688-731, 997-1019`）。ただし未登録キーの再送は新規課金の副作用がある。
- **採用記録**: Core の読み取り専用照会を使う。対象が一致する COMMITTED のみ課金確定。`NOT_FOUND` は照会時不在を表し、§3.6 の未課金確定証拠がなければ `CHARGE_UNKNOWN_FROZEN`。不一致は矛盾保留、その他のエラー等も保留。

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
  - 管理復旧: 破損セッションの原本と関連する支払い・券・景品権利・未確定効果の台帳を保全。根拠IDだけで削除を許可しない。権利の権威照合と責任者の別承認があり対象・世代・版が一致するときのみ、操作監査を残して隔離状態を変更する。健全・変更済み・未解消の行は非破壊で維持。
- **A-6（EC86）極上の Fail-Closed**: `GokujoPrizePool.fromConfig` の内蔵 4 品フォールバックを撤去し、prizes が空・id/label 空・weight が 0 以下/非数値の場合は例外。`win-chance-percent` は 0〜100 の有限値のみ（範囲外は例外）。`FuguGachaPlugin.onEnable` で GachaPullService 生成前に検証し、設定不備は起動 fail-closed（`delivery.core-mail-transfer-enabled=true` と同様に disable＋明確なログ）。既存テスト `GokujoPrizePoolTest` のフォールバック期待は新仕様に更新。
- **A-7（EC78）極上準備**: `gokujo_prepare_attempts` に同一attemptの準備結果を記録し、耐久化と読戻しが確認できたときのみ履行TXを開始。書込・読戻し失敗や不明は保留し、成功・当選通知・再抽選・推測補償なし。既消費や確定済みの可能性は元のattemptで照合する。従来注記の「記録に失敗しても続行」は不適合で、候補で解消するまで合格としない。
- **A-8（EC83）券面誤記**: gacha / core 両方の `GachaTicketItems.java` の非極上 lore を「同レア9枚→1ランク上 / 1枚→1ランク下×9枚」に修正（実処理 `GachaTicketUpgrade` と一致）。極上 lore の「9枚→極上 / 極上1枚→もりもり9」は実装確認のうえ正確な文言へ。両ファイル同期＋単体テストの文言アサーション追加。

### 3.2 パッケージ B（Companion ガチャ画面）

- **B-1（GUX03）切替保留**: 同一接続世代・同一画面の最新選択に因果のある確定応答だけで有料操作を許可する。券種一致だけでは解除しない。2秒期限は再同期または直前の確定選択への明示復帰に使い、対象が未確認なら操作保留。旧サーバーで確認不能な操作は有効化しない。
- **B-2（GUX04）失敗通知の優先**: SC 1039-1044 の「notice 幅超過＋outcomes 非空→開封完了に差替」を撤去し、失敗 notice はそのまま失敗文言を表示。BR の失敗時は `notice` を設定しつつ結果のクリアはしない（前回結果はホバー用に保持可）。成功時は従来どおり notice を空にし結果を更新。
- **B-3（GUX05）件数と操作許可**: 台帳の総未受取件数には凍結・配送確認中も含めるが、受取可能件数と区別し、CLAIMはサーバーの実効許可で判定。台帳未取得を成功や受取可能と扱わない。
- **B-4（GUX06）残高取得成否**: S2C 末尾に `balanceOk`（boolean、旧サーバー時は true 既定）を追加。BR `playerBalanceMinor` を `BalanceResult(ok, minor)` にし、取得失敗・未接続・例外は ok=false。SC は `balanceOk=false` のとき残高表示を「残高取得失敗」にし、0 表示にしない。`GachaSnapshot` に `balanceOk`（旧サーバー時 true）を追加。
- **B-5（GUX07）画面保留**: 同一接続世代の最新の開画面要求のみを保留し、別画面を閉じた時にまだ有効なら表示する。open=false・取消・切断・世代変更で保留破棄、旧応答は無視。確定が不明な耐久操作は同じ受付を照会し別要求を送出しない。
- **B-6（GUX09）送信と確定**: 送信戻り値（OK / NOT_ACTIONABLE / LOCKED / INVALID / ERROR）はローカル受付であり決済・受取成功ではない。受付音と確定演出を分離、失敗・保留は理由を表示する。
- **B-7（EC87）価格と天井**: COMMON 固定を明示し、サーバーの有効価格を表示。100C は既定値であり固定表示しない。価格が確認できなければ有料操作を保留。券種の天井は券棚にだけ表示。
- **B-8（EC93/EC94）桁・レベル案内の設定追従**: SN `formatCoins` の `clamp(scale,0,4)` を実 scale（0..6）対応へ。S2C 末尾に `enchantMaxLevel`（int）と `bandHints[{rarity, mainMin, mainMax, upsideMin, upsideMax}]`（11 件）を追加し、SC の `排出目安` 文言をサーバー実設定から生成。旧サーバー時は既存固定文言へフォールバック。
- **B-9（GUX10）幅 320**: サポート最小 360×226 を維持し、360 未満は非対応と計画書・コードに明記（320 対応は非ゴール）。レイアウトテストの 360 検証は維持。
- **B-10（EC89）上振れ通知**: `GachaSessionStore` / `GachaReelGui` の再抽選後通知を、`upside` 実値（levelRoll.upside()）に基づいて判定するよう修正。天井強制（pityForced）と上振れ（upside）を混同しない。（実装注記: クライアントの `PullOutcome` には upside フラグが無いため、開封演出内の結果別上振れラベルはサーバー生成ロジックが正本。履歴ツールチップは `HistoryEntry.upside` を使用）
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
  - 起動時 recovery の stage3a 前の照会はサービス全体3秒。結果の候補更新には、同じattempt/予約/世代の条件付き照合を要する。COMMITTEDかつ対象・内容一致のみ課金確定。`NOT_FOUND` は §3.6 の立証時のみ確定拒否、それ以外は凍結。不一致は矛盾凍結、エラー・未対応・期限切れは不明凍結。
  - 起動時 recovery（stage3a の後、stage3b の前）に「自動再履行」段階を追加（`RecoveryHooks` 経由で `GachaPullService` に委譲）:
    - 課金確定の再履行対象でも、完了行がないだけでは再履行しない。効果と完了記録を不可分に確定できる経路か、同一attemptで未提供を確証できる場合のみ再履行可。確定済み結果は復元し、未提供を区別できないものや外部配送不明は隔離。失敗後も凍結を維持する。
    - `CHARGE_UNKNOWN_FROZEN` / `REFUND_*` / `LEDGER_CONTRADICTION_FROZEN` / 配送不明 / slot JP は**凍結維持**。
  - ログイン復旧: 同一消費予約・接続世代で券の状態を再照合。未消費確定なら券を保持。消費指紋が一致しても受領や配送の未発生を意味しないため、上記の同一attempt未提供証拠または不可分な経路なしでは保留。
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
- v1→v2は追加のみの起動時取引。失敗時は起動停止し v1 原本が保持されたことを照合。v2書込後の旧版起動は安全性の証拠と別承認なしに行わない。旧バックアップだけを自動上書き復元しない。移行後の履歴・未確定操作・既得権利を正本と突き合わせる別承認の復旧手順を要する。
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
- **Gacha側**: 同じattempt・予約・世代・currencyIdの権威台帳を照合し、一致COMMITTEDのみ課金確定。`NOT_FOUND` は不在観測であり、同じ権威DB・対象・保持範囲、旧送出の停止と未処理なし、再開禁止まで立証した場合のみ未課金確定。それ以外は不明凍結し取消完了通知・再課金なし。非COMMITTEDも不明。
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
   - 回帰ライブは既存設計の6/13ステップと実装担当が報告した7/15ステップを同一視せず、増分と手順版・候補HEAD・配布物SHA・各回ログを突き合わせた同一候補の連続2回のみを数える。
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

### 受付47fd3588：静的監査の未解消ゲート
- 既存ゲーム数値・権利・C2S契約は変更しない。天井の「50連」は閾値と確定回を区別し、B-248適用経路の連続未達50回／次の1回の境界を同じ候補で照合する。
- 履歴の独立取引は結果との原子性を保証しない。履歴・図鑑は保持範囲内の参照表示であり、受領権の判断は権威台帳による。
- 既設移行・復旧、4組互換（旧接続からの応答、順序逆転、取消、非既定価格）、永続化失敗、課金不在と未提供の証拠を必須受入に追加。今回試験・本番・配布物照合は行っていない。ゲームルール等の提出側の承認記録は今回追認しない。

提出側の検証記録194行で実機対象は単独成果物 fa6db178…、192行で統合後成果物は f3a31fb7… と区別。単独版の実機申告、統合版の単体申告、Dot静的判定を別々に記録し、未撮影のB-1/B-2/B-4/B-5/B-6を実機合格としない。 課金照会の要求契約は currencyId を必須とし、照会対象との一致を確認する。受入対象にはCore API/Paperの試験も含め、計画§6と突き合わせる。

---

## 7. 受付47fd3588 監査対応の実装契約（Fix-5）

### 7.1 A-7 極上準備の必須永続化（EC78 改訂）
- `openGokujo` / Companion `openTicketBatch` の GOKUJO 分岐は、`prepareGokujo` の結果を `gokujo_prepare_attempts` に **TX 前に保存し、同一 attempt の読戻し内容（player_uuid / hit / claim_id / prize_id / prize_label）が一致すること**を確認する。保存・読戻しに失敗した場合は `freezeConsumption(attemptId)` のみを行い、履行 TX と当選通知・履歴記録・成功コールバックを行わない。
- `GachaLedgerDb.fulfillConsumptionTx` は `ticket_consumptions.pull_mode='GOKUJO'` のとき、`gokujo_prepare_attempts` に同一 attempt の行が存在し、内容が `ConsumptionFulfillment.gokujoWin` と一致（hit=0 なら null、hit=1 なら player/claim/prize 一致）しなければロールバックして false を返す。通常の非極上消費には影響しない。
- ログイン時復旧 `fulfillRecoveredGokujoConsumption` は保存済み準備行のみから `GokujoPrep` / `GokujoWinRow` を復元し、行が無い・不一致なら再抽選せず凍結維持する。保存済み行がある場合はその内容で履行後に通知する。
- 準備行の保存が成功していれば、履行 TX 失敗後の次回ログイン復旧で同じ結果を再利用できる（新規乱数抽選をしない）。

### 7.2 D-5 未課金確定・再履行・ログイン復旧の証拠条件（EC69/EC70/EC73 改訂）
- `GachaRecoveryService.decisionForResult(NOT_FOUND)` は `UNKNOWN_FREEZE` を返す。Core の `NOT_FOUND` は照会時点の不在観測であり、同じ権威 DB・対象・保持範囲・未処理なし・再開禁止の立証手段が無いため、自動的に `CHARGE_REJECTED_DEFINITIVE` に遷移させない。`PAYLOAD_MISMATCH` は `LEDGER_CONTRADICTION_FROZEN`、`UNSUPPORTED`/`ERROR`/タイムアウト/非 COMMITTED は `CHARGE_UNKNOWN_FROZEN` とする。
- Phase 2 自動再履行の候補は `CHARGE_CONFIRMED_UNFULFILLED_FROZEN` のみとし、`charge_op_id` 非空・`charge_status='COMMITTED'`・許可 action_kind（`TICKET_BUY`, `COIN_CLASSIC`, `COIN_COMPANION_NEW`, `COIN_COMPANION_LEGACY`, `REROLL_*`）に限定する。これらは `fulfillPaymentAttemptTx` が状態 CAS（`CHARGE_CONFIRMED_PENDING_FULFILL`→`FULFILLED`）と業務行（セッション/配送/チケット日次/再抽選）を単一 SQLite TX で確定する経路であり、未完了行の存在しない状態が未履行の証明になる。`hasBusinessCompletionLocked` が true の場合は再履行せずスキップ（矛盾として扱う）。許可外・証拠不足は再履行しない。
- ログイン時消費復旧は、①同一 `ticket_consumptions` 行が `RESERVED`/`CONSUMPTION_UNKNOWN_FROZEN` であること、②`.dat` 指紋と marker が消費を証明すること、③既存の関連業務行（`gacha_sessions.consumption_attempt_id`、`delivery_entitlements`、`gokujo_wins`）が存在しないこと、④単一 TX で `ticket_consumptions` の `RESERVED`→`FULFILLED` と業務行を不可分に確定できること、を確認する。いずれか不成立・曖昧なら凍結維持。GOKUJO はさらに 7.1 の準備行が必須。
- `fulfillConsumptionTx` は消費の業務行が既に存在する場合に false を返してロールバックする（二重履行防止の強化）。

### 7.3 A-5 破損セッション原本・権利保全（EC72 改訂）
- `GachaCommand.executeDiscardCorruptSession` は権限・用法・証拠・対象・破損判定を検証した後、`gacha_sessions` を削除せず失敗応答（`ERR INVALID_STATE_OR_CAS` 系）を返す。`GachaLedgerDb` から破損セッション削除の DELETE 経路を撤去し、原本行・支払い・券・景品権利・配送台帳を変更しない。
- 将来の復旧は原本と関係台帳を保全したオフライン手順・権利照合・別承認で行う（本バッチの自動経路には含めない）。`GachaSessionStore.take` / `put` も破損マーカー付きプレイヤーでは原本を削除・上書きせず no-op/拒否する。

### 7.4 B-1/B-5/B-7 Protocol/UI 防護（GUX03/GUX07/EC87 改訂）
- S2C 末尾キー `selectionEchoRequestId`（文字列、最大64、旧サーバー欠落時 `""`）を追加。サーバーは `SELECT_RARITY` 受信時にその `requestId`（既存 C2S フィールド）を SessionState に記憶し、同接続・同画面のスナップショットに載せる。`OPEN`/切断でクリア。
- クライアント `selectRarityWithRequestId`: 既存 tail の `requestId` に生成 UUID を載せて送信。画面は pending に `requestId`・`pendingEpoch`・`pendingScreenGen`・`selectedRarity` を保存し、受信スナップショットが `selectionEchoRequestId==pendingRequestId` かつ `selectedRarity` 一致 かつ `connectionEpoch/screenGen` が pending と一致するときだけ解除する。旧サーバーは echo を返さないため解除しない。
- 2 秒タイムアウト時は未確認のまま有料操作を解放せず、直前の確定スナップショット `selectedRarity` へ明示復帰して notice を表示する（`GachaClientState` の同接続・同世代が継続している場合のみ）。有料操作は pending 中無効、チケット操作は確定済み rarity を明示送信する。
- `pendingGachaOpen` は `connectionEpoch`・`screenGen`・`seq` を保持し、最新の open スナップショットのみ採用。`open=false`・切断・世代変更・新スナップショット到着で旧 pending を破棄。tick ドレインは `GachaClientState` が actionable かつ現行スナップショットが pending の識別子と完全一致し `open=true` のときだけ実行する。
- 価格表示は `pullCostMinor` を使用し、`snapshot==null || seq<=0 || pullCostMinor<0` は「価格不明」としてコインボタンを無効化する。`GachaNetworking.pullCoin` も同条件で送信を拒否する。

### 7.5 Core 照会契約・天井境界・検証
- `ChargeLookupRequest` は `currencyId` 非空必須（null/空白は例外）。5 引数互換コンストラクタは撤去。`CurrencyCore.lookupSinkChargeAsync` は `currencyId` 空なら `ERROR`、`lookupSinkChargeTx` は明示 `currencyId` 単一候補で hash 再計算し、操作の posting/通貨が一致しない場合は `PAYLOAD_MISMATCH` を返す（保存 posting からの推測フォールバック撤去）。read-only 性は不変。
- 本体天井の `GachaPityStore.shouldForceUpside` について、閾値 50・連続未達 48（次で 49）/49（次の 50 回目で確定）/50（防御的に引き続き強制。確定後は upside で 0 リセット）の境界を単体テストで固定し、値・式は変更しない。
- 履歴は独立取引で結果と原子性を持たず参照表示専用（権利は権威台帳）である旨を計画書・画面ツールチップ・検証記録に明記する。
- 既設 v1→v2 移行（追加のみ・失敗時起動停止・v2 後の旧版起動禁止）は現行実装を維持し、4 組互換テストに新末尾キー・取消/順序逆転/非既定価格のケースを追加する。

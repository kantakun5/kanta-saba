# B-184 独立コードパトロール報告（サーバー班: `fugu-fishing` ＆ `b184-fishing.mjs`）

- 実施日: 2026-12-06
- 監査担当: 独立コードパトロール（Gemini 4 Neon）
- 対象ブランチ / worktree: `feat/b184-fishing-zukan-tank` (`C:\fugu-wt\wt-b184-fishing`)
- 監査対象:
  - `docs/audits/2026-12-06-B-184-design.md` / `docs/batches/B-184-FISHING-TOURNAMENT-ZUKAN-TANK.md`
  - `fugu-fishing/build.gradle.kts` / `plugin.yml` / `config.yml` / 全 32 本の実装クラス・全 10 本の単体テスト
  - `distribution/live-test/scenarios/b184-fishing.mjs`
  - クロスチェック: `fugu-companion-client`（`FishingProtocolCodec` / `FishingSnapshot` / `FishingAction`）、`fugu-companion-fabric`（`FishingNetworking` / `FishingTerminalScreen` / `FishingUiBotScenario`）、`fugu-enchant-bridge`（`EnchantTrueLevels` / `ConsumedEnchantStore` / `RangedEnchantListener`）、`fugu-gacha`（`GachaFishingListener`）、`fugu-combat`（`LifeRuneListener`）、`fugu-market`（`MarketEconomy` / `MarketMath`）、`fugu-core-paper` / `fugu-core-plugin`、`fugu-command-hub`

---

## 総合判定

- **Verdict**: **FAIL**
- **件数**: **P0: 3 件 / P1: 8 件 / P2: 6 件**

---

## 正常確認済み項目（合格箇所）

1. **既存釣り共存＆2048LV 非増殖**:
   - `FishingListener.onPlayerFish` は `@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)` で購読し、`PlayerFishEvent` を一切キャンセルせず `event.getCaught()` の `ItemStack` も改変しない。バニラ魚 4 種（`COD` / `SALMON` / `TROPICAL_FISH` / `PUFFERFISH`）のみを検知して独立付与するため、`GachaFishingListener` / `RangedEnchantListener` / `LifeRuneListener` と安全に共存し、カスタム伝説魚の増殖は構造上発生しない。
   - `FishingRodHelper` の PDC キー（`fugu:enchant_true_level`, `fugu:enchant_true_key`, `fugu:enchant_true_luck_of_the_sea`, `fugu:enchant_true_lure`, `fugu:consumed_luck_of_the_sea`）は `EnchantTrueLevels.java` / `ConsumedEnchantStore.java` の実装と完全一致。
2. **Wire Protocol（`FFI1` / `FFA1` v1）**:
   - `FishingWireCodec` と `FishingProtocolCodec` / `FishingSnapshot` / `FishingAction` をバイト単位・全 JSON キー単位で照合し、チャネル名（`fugu:fishing_s2c` / `fugu:fishing_c2s`）、Magic（`0x46464931` / `0x46464131`）、Version `1`、最大サイズ（`262,144 B` / `4,096 B`）、全 27 トップレベルキー＋全ネスト配列キー＋全 12 アクション型、および `*Minor` フィールドがサーバー／クライアント双方で「コイン整数値」として一致していることを確認。
3. **SQLite 永続化基盤（`FishingDatabase.java`）**:
   - `PRAGMA journal_mode=WAL` / `synchronous=FULL` / `foreign_keys=ON` / `busy_timeout=5000`、起動時 `PRAGMA integrity_check`＋破損時 Fail-Closed（プラグイン自動停止）、`user_version=1`、全 8 テーブル作成、全クエリ `PreparedStatement`＋try-with-resources、`synchronized` 排他、JST `02:00` の `dayKey` 境界計算を確認。
4. **ネザー溶岩釣りの安全納品・リーク防止（`LavaFishingService.java`）**:
   - `setInvulnerable(true)` / `setFireTicks(0)` 維持、`PlayerQuitEvent` / `PlayerChangedWorldEvent`＋2-tick `isValid()` 掃除によるリーク防止、釣獲魚のプレイヤーインベントリ直接納品（満杯時はプレイヤー足元ドロップで溶岩焼失なし）を確認。
5. **Display Entity 孤立 0 ＆ Shift+左クリック競合防止**:
   - 全 Display に `setPersistent(false)`＋`fugu_fishing:display_entity=1`＋`fugu_fishing:display_id`＋`fugu_fishing_display` タグを付与し、`EntitiesLoadEvent` / `ChunkLoadEvent` / `ChunkUnloadEvent` / `WorldLoadEvent` / `onDisable` で孤立掃除と再同期を徹底。`removeDisplay` は `synchronized`＋150ms デバウンスで連打二重回収を防止。
6. **通貨スケール＆マイルストーン冪等性**:
   - `currency: fugu_coin`, `currency-scale: 2`（`100 minor/coin`）は `MarketMath.MINOR_PER_COIN = 100L` と一致。図鑑マイルストーンは `INSERT OR IGNORE`＋`COMMIT_UNKNOWN` 時 Fail-Closed 維持で二重受取なし。
7. **54 枠 Chest GUI クリック遮断＆`ServicesManager` 解除**:
   - `InventoryClickEvent` / `InventoryDragEvent` はトップが `Holder` の間すべて無条件キャンセルし、シフトクリック・ホットバー入替・ドラッグによるアイテム盗難を防止。`FuguFishingPlugin.onDisable()` で `HubPanelProvider` を `ServicesManager` から確実に解除。

---

## P0 指摘事項（ブロッカー・必須修正）

### [P0-1] `b184-fishing.mjs` の日次売却上限 25,000C テストで付与サイズが不足しており、2 匹とも売れてライブテストが 100% 失敗する
- **箇所**: `distribution/live-test/scenarios/b184-fishing.mjs:322-339`
- **詳細**:
  - `fish admin give ${BOT1} starlight_whale 450.0` を 2 匹付与し、「1 匹 15,300 コインなので 1 匹目が売れ、2 匹目が 25,000 上限で手元に残る」と想定して `sellOut.includes("日次上限到達分は手元に残しました")`・`countFishItems(bot1) === 1`・`balAfterSell >= balBefore + 15000` を検証している。
  - しかし `FishCatalog.java:109-125` の `starlight_whale` は `minCm=240, maxCm=450, midCm=345.0, basePriceCoins=8500` であり、`FishCatalog.calculateSellCoins`（`FishCatalog.java:509-515`）に `sizeCm=450.0` を代入すると `round(8500 * (450.0 / 345.0)) = 11,087` コインとなる。
  - 2 匹合計でも `22,174` コイン（`< 25,000`）のため 2 匹とも上限内で売却完了してしまい、上限到達メッセージも残存魚 1 匹も `+15,000` 増額もすべて不成立で必ず失敗する。
- **修正案**: `1.80x` 上限（`15,300` コイン）に達するサイズ `630.0`（`345.0 * 1.80 = 621.0` 以上、かつ `absoluteMaxCm = 652.5` 以下）へ変更する（`fish admin give ${BOT1} starlight_whale 630.0` ×2）。

### [P0-2] `b184-fishing.mjs` が存在しない `/fugu grant` コマンドを実行している
- **箇所**: `distribution/live-test/scenarios/b184-fishing.mjs:249,254`
- **詳細**:
  - 残高不足時に `await rcon("fugu grant ...")` を発行しているが、`FuguCorePlugin.java:940-1028` の `/fugu` コマンドに `grant` サブコマンドは存在せず、`不明なサブコマンド` を返して残高は 0 のままになる。
  - 本リポジトリの他全ライブテスト（`b175-gacha-reborn-core.mjs` / `b167-casino-reborn-core.mjs` / `market.mjs` / `FishingUiBotScenario.java:291` 等）で使われている正しいコマンドは `fugu-jobs-bridge` の `fugujobs grant <player> <coins>` である。
- **修正案**: L249・L254 を `fugujobs grant ${BOT1} 15000` / `fugujobs grant ${BOT2} 5000` へ変更し、コマンド応答にエラーが含まれないことも確認する。

### [P0-3] `/fish admin give` と `FishingUiBotScenario` 間の図鑑登録契約が不一致で実クライアント検証 `fishing-ui` が 100% 失敗する
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishCommand.java:252-287` および `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FishingUiBotScenario.java:292-296,400,417`
- **詳細**:
  - `FishingUiBotScenario.java:292-296` は `fish admin give <user> golden_fugu_king 315` 等 5 匹を付与して初期データを作成し、直後の L400 で `discoveredObserved < 1` なら例外失敗、さらに L417 で `golden_fugu_king` が図鑑発見済みであることを前提にホバー対象を選択している。
  - しかし `FishCommand.handleAdminGive`（`FishCommand.java:252-287`）は魚アイテムをインベントリへ付与するだけで `fish_dex` へ一切記録しない（図鑑登録は `fish admin catch` のみ）。新規状態の検証アカウントでは `discoveredObserved == 0` となり `fishing-ui` シナリオが確実に失敗する。
- **修正案**: `FishCommand.handleAdminCatch`（`FishCommand.java:309-354`）が任意の `[sizeCm]` 引数（例: `/fish admin catch <player> <fish_id> [sizeCm]`）を受け取れるよう拡張し、`FishingUiBotScenario.java:292-296` 側を `fish admin catch` へ統一する（`admin give` が意図せず世界記録を書き換えない責務分離を保てる）。

---

## P1 指摘事項（重要・マージ前必須修正）

### [P1-1] `sellSlot` / `sellAll` で `COMMIT_UNKNOWN` 発生時に魚アイテムが手元に残り通貨増殖が成立する
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishingGameplayService.java:227-240,259-287`
- **詳細**:
  - `sellSlot`・`sellAll` とも `economy.sellFishAtomic(...)` 呼び出し後に `if (outcome.isOk())` の場合だけ `inv.setItem(slot, null)` を実行している。
  - `CurrencyService.postSourceRewardAsync` が Core 台帳側でコミット済みにもかかわらず `COMMIT_UNKNOWN`（タイムアウト/例外）を返した場合、`outcome.isOk()` は `false` となるため、**プレイヤーはコインを受け取りつつ魚アイテムも手元に残存**し、同アイテムを再売却できてしまう。
- **修正案**: 売却前にスロットの `ItemStack` をクローン保持して先に `inv.setItem(slot, null)` で撤去し、`!outcome.isOk() && outcome.errorCode() != FuguErrorCode.COMMIT_UNKNOWN`（確定失敗）時のみ元スロット（または `FishingRodHelper.giveOrDrop`）へ復元する。`COMMIT_UNKNOWN` 時は復元せず `SEVERE` 監査ログ（`operationKey` / `playerUuid` / `fishId` / `totalCoins`）を出力して Fail-Closed とする。

### [P1-2] メインスレッドでの `.join()` 同期ブロック（特に `sellAll` の最大 36 連続 SQLite＋台帳直列待機）
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishingEconomy.java:240`、`FishingGameplayService.java:259-287,318,357`
- **詳細**:
  - `sellSlot` / `sellAll` / `buyShopItem` / `claimMilestone` が Bukkit メインスレッド上で `CompletableFuture.join()` を実行している。
  - 特に `sellAll` はインベントリ内の魚 1 枠ごとに `sellFishAtomic`（`fishing.db` の `synchronous=FULL` コミット＋`FuguCore` single-writer SQLite の `postSourceRewardAsync().join()`）をループ実行するため、36 枠一括売却時に最大 72 回の fsync がメインスレッドを直列ブロックし、サーバー全体の大規模スパイクや `HubPanelService` タイムアウトを招く。
- **修正案**: `sellAll` は日次残枠に収まる売却対象スロットを事前集計し、1 回の `sellFishAtomic`（単一 `IdempotencyKey`＋単一 `reserveDailySell`＋単一 `postSourceRewardAsync`）にバッチ化する。さらに `sellSlot` / `sellAll` / `buyShopItem` / `claimMilestone` を per-player in-flight 排他付き非同期継続へ移行することを推奨する。

### [P1-3] `FishDisplayManager` の保護ブロック管理が単一値マップのため、共有壁・共有床の 2 台目撤去で 1 台目の保護が消失する
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishDisplayManager.java:102,218-221,638-656`
- **詳細**:
  - `protectedBlockToDisplayId` が `Map<BlockPos, String>`（1 ブロック 1 ID）で管理されている。
  - 1 ブロック厚の壁の表裏に 2 枚の魚拓フレームを設置した場合（または床ブロック上面に水槽・側面に魚拓を設置した場合）、`indexRecord`（L644）が背面ブロックのマップ値を 2 台目 ID で上書きする。その後 2 台目を回収すると `unindexRecord`（L654）が背面ブロックをマップから削除し、**残存する 1 台目の背面壁が完全に無保護**（破壊・爆発・ピストン・延焼可）になる。
- **修正案**: 展示本体の占有セル管理 `Map<BlockPos, String> cellToDisplayId` と、保護対象ブロック管理 `Map<BlockPos, Set<String>> protectedBlockToDisplayIds` を分離し、`unindexRecord` では当該 `displayId` を Set から除去して空になったときのみキーを削除する。

### [P1-4] `FishingChestGui` でタブ切替時に `openHolders` から誤削除され、`onDisable` 時に GUI が閉じられない
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishingChestGui.java:157-168,624-629`
- **詳細**:
  - `reopenOrRefresh`（L158-165）はタブ切替時に同一 `Holder` インスタンスを再利用して `player.openInventory(next)` を呼ぶ。この際 Bukkit が旧インベントリに対して `InventoryCloseEvent` を発火し、`onClose`（L627）の `openHolders.remove(holder.playerId, holder)` が**新しい画面の追跡登録まで消去してしまう**。
  - 結果として一度でもタブ切替したプレイヤーは `closeAll()`（`onDisable`）の対象から漏れ、プラグイン無効化／リロード時に保護リスナー不在のまま 54 枠 GUI が開いた状態となり、表示アイテムを取り出せる危険が生じる。
- **修正案**: `onClose` で `if (holder.inventory == event.getInventory())` を検証してから `openHolders.remove(holder.playerId, holder)` を呼ぶ（またはタブ切替ごとに新 `Holder` を生成する）。

### [P1-5] 引き上げミニゲーム中の右クリックで `PlayerInteractEvent` がキャンセルされず、釣り竿再キャスト・周辺ブロック誤操作が起きる
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/PullMinigameService.java:119-133`
- **詳細**:
  - ミニゲーム実行中にプレイヤーが案内に従って釣り竿を持ったまま右クリックすると、`onInteract` が `event.setCancelled(true)` を呼ばないため毎回ロッドが再キャスト／リール回収され、高レベル入れ食い環境での即釣獲スパム・耐久消耗・目の前の水槽やチェストの誤作動を引き起こす。
- **修正案**: `active != null` でミニゲーム入力として処理した際に `event.setCancelled(true)` を設定する。

### [P1-6] 大会入賞時の祝福花火が爆発ダメージを与え、屋内・密集地のプレイヤーやペットを負傷させる
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishingTournamentService.java:533-551`
- **詳細**:
  - `spawnCelebrationFirework` が `FireworkEffect` 付きの通常 `Firework` エンティティをプレイヤー頭上 `+1.5m` に生成しているがダメージ抑止がない。天井の低い釣り小屋や拠点内で入賞すると即起爆してサバイバルプレイヤーや周囲の村人・ペットに実ダメージが発生する。
- **修正案**: 生成した `Firework` へ PDC マーカー（例: `fugu_fishing:celebration_firework`）を付与して `EntityDamageByEntityEvent` でダメージをキャンセルするか、`Particle.FIREWORK`＋効果音のみの安全演出へ変更する。

### [P1-7] 大会賞金非同期コールバックで `plugin.isEnabled()` 未検証＆オフライン時の支払失敗ログ欠如
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishingTournamentService.java:306-319`
- **詳細**:
  - `economy.creditSource(...).thenAccept(...)` 内で `Bukkit.getScheduler().runTask(plugin, ...)` を呼ぶ前に `plugin.isEnabled()` を確認しておらず、停止／リロード中の完了時に `IllegalPluginAccessException` が発生する。
  - また `!res.ok()` 時にプレイヤーがオフラインだと警告ログも残らず賞金付与失敗が追跡不能になる。
- **修正案**: `!res.ok()` 時はオンライン状態に関わらず `plugin.getLogger().warning(...)` を出力し、スケジュール前に `if (!plugin.isEnabled()) return;` を追加する。

### [P1-8] 単体テスト内に人の OP 名（`poterian0818`）が使用されている
- **箇所**: `fugu-fishing/src/test/java/dev/fugu/fishing/FishingWireCodecTest.java:60`
- **詳細**:
  - `AGENTS.md` の安全・保護ルール「人の OP 名 5 名（`kanntakun05` / `poterian0818` / `kantatest` / `sato` / `ttmhs417`）をテストに使わない」に抵触している。
- **修正案**: `"poterian0818"` を `"fugubot2"` 等のテスト専用名へ置換する。

---

## P2 指摘事項（軽微・堅牢化推奨）

### [P2-1] `FishDisplayManager` のピストン引き込み・ブロック設置上書き・他保護プラグイン尊重の補強
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishDisplayManager.java:402-406,516-524`
- **詳細**:
  1. `onPistonRetract` が `isProtectedBlock(b.getRelative(event.getDirection()))` を未確認のため、粘着ピストンで別ブロックを展示セル内へ引き込める。
  2. `BlockPlaceEvent` で展示セル座標へのブロック設置を遮断していないため、展示を固体ブロックで埋め込める。
  3. 設置操作（L402 の `RIGHT_CLICK_BLOCK`）で `event.useInteractedBlock() == Event.Result.DENY` を確認しておらず、スポーン保護等で拒否された領域でも設置できる可能性がある。
- **修正案**: `onPistonRetract` に移動先チェック追加、`BlockPlaceEvent` によるセル保護追加、設置前の `useInteractedBlock() == Event.Result.DENY` 確認を追加する。

### [P2-2] `FishingTournamentService` のログアウト時掃除（`activeVotes` 残留＆BossBar 明示解除）
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishingTournamentService.java:183,442-482`
- **詳細**: `Listener` 未実装のため、投票後ログアウトしたプレイヤーの票が `activeVotes` に残留する。`PlayerQuitEvent` で `activeVotes.remove` と `bossBar.removePlayer` を行うとよりクリーン。

### [P2-3] `FishingHubPanelProvider` 側の `fugu_raid*` 多層防御チェック
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishingHubPanelProvider.java:154-200`
- **詳細**: `fugu-command-hub` の `HubSecurity` は完全一致 `"fugu_raid"` のみ遮断するため、プレフィックス一致の `fugu_raid*` ワールド向けに `FishingHubPanelProvider` 内でも `FishDisplayLogic.isForbiddenWorld(worldName)` を確認して `ACT_SELL_ALL` / `ACT_OPEN_GUI` / `ACT_OPEN_CLASSIC` を遮断すると多層防御になる。

### [P2-4] `FishingRodHelper.readLureLevel` の食べ/飲み込みエンチャント未参照
- **箇所**: `fugu-fishing/src/main/java/dev/fugu/fishing/FishingRodHelper.java:50-57`
- **詳細**: `readLuckOfTheSeaLevel` は `fugu:consumed_luck_of_the_sea` を合算しているが、`readLureLevel` は `fugu:consumed_lure` を参照していない。

### [P2-5] `config.yml` 設定値のハードコード箇所（3 箇所）
- **箇所**:
  - `FishCatalog.java:223-235`（`LUCK_LEVEL_CAP = 2048` 固定、`config.luckLevelCap()` 未使用）
  - `PullMinigameService.java:115`（案内文 `6秒` / `3回` 固定、`config.minigameDurationSec()` / `minigameHitsRequired()` 未使用）
  - `FishDisplayManager.java:979`（ヘッダ `/5匹` 固定、`config.maxFishPerAquarium()` 未使用）

### [P2-6] スタック魚の Companion 売値表示・ミニゲームオフライン残留・`b184-fishing.mjs` の旧ウィンドウクローズ
- **箇所**:
  - `FishingCompanionBridge.java:455`: `InventoryFishEntry.sellPriceMinor` が単価のみでスタック数（`amount > 1`）を乗じておらず、`sellSlot` の実売価（`unitCoins * amount`）と齟齬が出る可能性。
  - `PullMinigameService.java:207`: `player == null || !player.isOnline()` 時に `continue` のみで期限切れセッションを削除しない。
  - `distribution/live-test/scenarios/b184-fishing.mjs:351`: タブ切替で新しいウィンドウが開かれた後も旧 `shopWin` 変数を `closeWindow(shopWin)` しているため、`bot1.closeWindow(bot1.currentWindow)` とするのが安全。

---

## R2 再監査結果

- 実施日: 2026-12-06
- 監査担当: 独立コードパトロール（Gemini 4 Neon）
- **最終判定（Verdict）**: **PASS**
- **残存件数**: **P0: 0 件 / P1: 0 件 / P2: 0 件**

### R1 指摘事項の修正確認（全 17 件解決済み）

| ID | 修正箇所 | 再監査結果 |
|---|---|---|
| **P0-1** | `distribution/live-test/scenarios/b184-fishing.mjs:326-328` | **解決確認**: `starlight_whale 630.0` ×2（`1.80x = 15,300C`／匹）へ変更。1 匹売却・2 匹目上限残存・`+15,000C` 以上増額の全検証条件と完全整合。 |
| **P0-2** | `distribution/live-test/scenarios/b184-fishing.mjs:249-260` | **解決確認**: `fugujobs grant ${BOT1} 15000` / `fugujobs grant ${BOT2} 5000` へ修正し、エラー文言チェック＋残高反映 `waitUntil` を追加。 |
| **P0-3** | `FishCommand.java:309-365`, `FishingUiBotScenario.java:304-308` | **解決確認**: `/fish admin catch <player> [habitat\|fish_id] [sizeCm]` が任意サイズ（有限値検証＋クランプ）に対応し、`FishingUiBotScenario` も `fish admin catch` 呼び出しへ統一され、`fish_dex`・`world_records`・アイテム付与が一致。 |
| **P1-1** | `FishingGameplayService.java:309-503`, `FishingGameplayServiceTest.java` | **解決確認**: `executeSellSlot` / `executeSellAll` とも `CurrencyService` 呼出前にクローン退避＋スロット撤去（部分スタック減算含む）を行い、確定失敗時のみ `restoreOrDrop` / `restoreBatch` で復元、`COMMIT_UNKNOWN` 時は復元せず `operationKey`/`operationId`/プレイヤー/金額付き `WARNING` 監査ログ出力（Fail-Closed）。新規単体テストで検証済み。 |
| **P1-2** | `FishingGameplayService.java:268-307,379-488`, `FishingEconomy.java:206-311` | **解決確認**: `sellAll` を日次残枠内で単一バッチ集計＋1 回の `sellFishAtomic`（単一 `IdempotencyKey`・単一 SQLite 書込・単一台帳呼出）へ統合し、`inFlightPlayers` 排他と `sellFishAtomicAsync` を導入。36 連続直列ブロックを解消。 |
| **P1-3** | `FishDisplayLogic.java:25-97`, `FishDisplayManager.java:105,227,650-689,942-955`, `FishDisplayLogicTest.java:70-107` | **解決確認**: `ProtectionIndex` で占有セル（`occupiedCellToDisplayId`）と保護ブロック参照集合（`protectedBlockToDisplayIds: Map<BlockPos, Set<String>>`）を分離。共有壁の両面魚拓で片方撤去しても残存側の背面保護が維持され、`findTargetedDisplay` も占有セル＋AABB レイキャストで誤爆なし（`FishingUiBotScenario` の水族館・魚拓座標も距離 `<= 5.0m` でヒット確認済み）。 |
| **P1-4** | `FishingChestGui.java:157-174,634-640` | **解決確認**: タブ切替ごとに新規 `Holder` を生成し、`onClose` でも `holder.inventory == event.getInventory()`＋2 引数 `openHolders.remove(playerId, holder)` で旧画面クローズによる誤削除を完全防止。 |
| **P1-5** | `PullMinigameService.java:124-139`, `FuguFishingPlugin.java:72`, `FishDisplayManager.java:112,125-127,401-403` | **解決確認**: ミニゲーム中の `PlayerInteractEvent` を `event.setCancelled(true)` で抑止し、さらに `displayManager.setInteractSuppressed(pullMinigameService::isActive)` で展示誤操作も二重防止。 |
| **P1-6** | `FishingTournamentService.java:44-46,556-561,573-599`, `FuguFishingPlugin.java:87` | **解決確認**: `FishingTournamentService` を `Listener` 登録し、花火へ PDC マーカー `fugu_fishing:tourney_firework=1` を付与＋`EntityDamageByEntityEvent` でダメージを確実にキャンセル。 |
| **P1-7** | `FishingTournamentService.java:316-342` | **解決確認**: `!res.ok()` 時はオフライン有無に関わらず `WARNING` ログ出力し、メインスレッド投入前後双方に `plugin.isEnabled()` ガードを追加。 |
| **P1-8** | `FishingWireCodecTest.java:60` | **解決確認**: `fugubot2` へ置換。`fugu-fishing` 配下全域 grep で人の OP 名 5 名の一致 0 件を確認。 |
| **P2-1** | `FishDisplayManager.java:414-417,531-548` | **解決確認**: `onPistonRetract` の移動先チェック追加、`onBlockPlace` による占有セル埋込遮断、設置時 `useInteractedBlock()/useItemInHand() == DENY` 尊重を実装。 |
| **P2-2** | `FishingTournamentService.java:563-571` | **解決確認**: `onPlayerQuit` で `activeVotes.remove` ＆ `bossBar.removePlayer` を明示実行。 |
| **P2-3** | `FishingHubPanelProvider.java:54-56,167-203,372-376`, `FishingHubPanelProviderTest.java:145-156` | **解決確認**: `FishDisplayLogic.isForbiddenWorld(runtime.worldName(playerId))` で `fugu_raid*` の `open_gui` / `open_classic` / `sell_all` を多層遮断。単体テスト追加済み。 |
| **P2-4** | `FishingRodHelper.java:34-35,52-61,100-106` | **解決確認**: `readLureLevel` に `fugu:consumed_lure` 合算を追加。 |
| **P2-5** | `FishCatalog.java:223-359`, `FishingListener.java:164`, `FishCommand.java:333,356`, `PullMinigameService.java:116-120`, `FishDisplayManager.java:771,999-1002` | **解決確認**: `luckLevelCap`・`minigameDurationSec`/`minigameHitsRequired`・`maxFishPerAquarium` の全 3 箇所を設定値連動化。 |
| **P2-6** | `FishingGameplayService.java:30-39,261-263`, `FishingChestGui.java:323-330`, `PullMinigameService.java:213-218`, `b184-fishing.mjs:355-357` | **解決確認**: `InventoryFishSlot.sellCoins()` をスタック合計化し Companion/Chest GUI 双方の表示と実売価を一致、ミニゲーム `tick()` でオフライン残留掃除、`b184-fishing.mjs` で `bot1.currentWindow` クローズへ修正。 |

### 新規リグレッション・並行性・整合性チェック
- `FishingGameplayService.executeSellAll` のオーバーフロー防止（`Math.multiplyExact` / `Math.addExact`、かつ `batchTotalCoins <= remainingCoins`）、部分スタック分割＆確定失敗時 `restoreBatch` 復元、および `inFlightPlayers` の `try/finally` 解放に欠陥なし。
- `FishDisplayLogic.ProtectionIndex` は書込 `synchronized`＋`ConcurrentHashMap.newKeySet()` でスレッド安全であり、`findTargetedDisplay` の `displayIdAtCell` 変更後も `FishingUiBotScenario`・`b184-fishing.mjs` 双方のレイキャスト距離（`~3.3m` / `~4.2m <= 5.0m`）が正常ヒットすることを確認。
- `FishingChestGui` のタブ切替新 `Holder` 生成・`onClose` 判定・`FishingTournamentService` リスナー登録順序（`FuguFishingPlugin.java:84-90`）・`onDisable` 停止順序ともにリグレッションなし。


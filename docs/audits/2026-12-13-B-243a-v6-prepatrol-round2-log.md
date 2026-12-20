# B-243a V6 提出前レッドチーム事前パトロール Round 2 解消ログ（全 31 件）

- **実施日時**: 2026-12-13 22:22〜22:44 JST
- **パトロール体制**: `meta/muse-ember-1.1#max` 並列 3 体（完全読取専用・自己検証禁止）
- **Round 2 検出合計**: `P0 = 0 / P1 = 10 / P2 = 21`（全 31 件；保全ログ: [2026-12-13-B-243a-v6-prepatrol-r2-findings.md](2026-12-13-B-243a-v6-prepatrol-r2-findings.md)）
- **改訂後 V6 計画書**: [B-243A-ENCHANT-AND-QOL-REBUILD.md](../batches/B-243A-ENCHANT-AND-QOL-REBUILD.md)
- **改訂後 SHA-256**: `182A76E92DE80FFC45CC9D0C5D90A888E8E94A9968C76883B2E7C12AEC71271B`

---

## 全 31 件 個別解消トレース表

### 領域 1（Ember R2 Patrol 1：`N1` / `新N3` / `R3` / `R4` / `R5` / `P2-3` — `P1×2 / P2×7`）

| ID | 種別 | 指摘要点 | 実コード照合＆V6 改訂解消内容 |
|---|---|---|---| 
| **R2-1-P1-1** | P1 | `DeployedPluginInventory` が純 Java ゼロ依存と SnakeYAML/Bukkit 依存・`RuntimeMXBean` の `-jar` 後引数非返却で実働不能 | `fugu-core-api/build.gradle.kts` ゼロ外部依存を維持し、`scan(pluginsDir, addPluginPaths, addPluginArgsKnown, yamlDescriptorParser)` へ改訂（Paper 実行時は Bukkit `YamlConfiguration#loadFromString` ラッパー注入、純 Java 単体テスト用は厳密サブセット YAML パーサ内蔵で範囲外即 `unreadableJars`）。`--add-plugin`/`-P` は `ProcessHandle.current().info().arguments()`→`commandLine()`→`System.getProperty("sun.java.command")` の 3 経路トークン化で抽出し、全不能時は `addPluginArgsKnown=false` として `NOT_INSTALLED` 断定禁止→`UNKNOWN` へ倒す契約を §0・§1.4#1・§1.6 へ固定。 |
| **R2-1-P1-2** | P1 | `Q-05` 走査半径 `8.0m`/`16.0m` 固定が `EnchantBridgeConfig` の設定可変半径と乖離 | `EnchantBridgeConfig.java:404,501`（`sweepingRadius`/`piercingMeters`）を照合し、`MeleeDerivedReach` へ実計算値 `sweepingRadiusMeters`/`piercingMeters` を追加、`Q-05` のハードコードを全面撤去して動的追従（負値/NaN/Infinity/`>64.0m` は安全側 `UNKNOWN` 無動作化）＆§5.3 へ設定拡張ケース（`12.0m`/`24.0m`）を追加。 |
| **R2-1-P2-1** | P2 | `refreshDisplayOnly` の推移的副作用（`EnchantStatLore.java:530-531`→`BindingDeaths.ensureInitialized/remaining`）＆`hasManagedBridgeDisplay` 基準未定義 | §1.4#2 許可ファイルへ `BindingDeaths`（`remainingReadOnly` 追加）と `EnchantStatLore`（`buildAlwaysOnReadOnly` 追加）を追加し、`refreshDisplayOnly` は直接・推移的ともに非表示 PDC 副作用 0 を保証。`hasManagedBridgeDisplay` 基準（`stat_lore_sig` PDC 有または Bridge Lore 1 行以上）を §0・§2.1 へ固定。 |
| **R2-1-P2-2** | P2 | `EnchantLoreListener` 抑止の時点・slot 特定（`onItemDamage` ミラー/`refreshPlayer` 走査） | 全遅延タスクの **翌 tick 実行時再判定**・`BetterMendingListener.isApplyingTarget(uuid, invSlot, fp)`（`0..35`/`36..39`/`40` 写像、`onItemDamage` も実行時スロット特定）で一致スロットのみ抑止・他スロット書換時のみ `playerMutationSeq++` を §1.4#2・§2.1・§5.3 へ明記。 |
| **R2-1-P2-3** | P2 | L178「`EnchantBridgeContract` 専用 PDC 品」の除外集合未定義 | `EnchantBridgeContract.java:52-68,153-170` を照合し、除外集合を `fugubags:*`/`fugucombat:*`/`fugu:bridge_drop_snapshot`/`fugutrade:*` に明示限定、修繕許容＆保全対象（`enchant_true_*`/`gacha_prize`/`unbreaking_base_max`/`binding_deaths_left`/`infinity_uses_used`/`stat_lore_sig`/`fugucrafting:*`）と峻別。 |
| **R2-1-P2-4** | P2 | `Q-17` 着地足セル・`setRespawnLocation` 引数・既定スポーン世界判定式未定義 | 保存座標を `Bed.Part.HEAD` 正規化座標 `(hx,hy,hz)`、既定スポーン世界を `defaultSpawnWorld = Bukkit.getWorlds().getFirst()`、`HEAD` 水平 4 隣接→`FOOT` 残 3 隣接→斜め 4 隣接の決定論的足セル探索＆`event.setRespawnLocation(new Location(candidateWorld, sx+0.5, sy, sz+0.5, 0f, 0f))` を §3.1 `Q-17`・§4.5・§5.3 へ固定。 |
| **R2-1-P2-5** | P2 | `Q-17` 条件 (5)(6) の省略（`planStrip` 引数・スキップ vs 打切り境界） | `RaidRunService.java:2479-2481` そのままの `captureSlots(player, "__none__", false)`＋`RaidSettlementPlanner.planStrip("recovery", inputs, null)` を完全明記し、確定不適格スキップ（`candidateWorld==null`/除外/`!isBedWorks`/ロード済不適格）と即打切り（`!isChunkLoaded` または SPI `UNKNOWN`）を完全列挙統一。 |
| **R2-1-P2-6** | P2 | 4 ストアのレガシー省略可能キー表・実行時 mutation 手段・`Placed` `amount>1` 正規化 | 4 ストア実コード全照合のうえ正規空形式＋レガシー省略可能キー表（`Placed` の B-109b 以前 `amount>1` 正規化含む）と、単一ロック下／`volatile` 参照スワップによる実行時 mutate 可能マップ（`ConcurrentHashMap`/`synchronized LinkedHashMap`）切替を §0・§1.4 へ明記。 |
| **R2-1-P2-7** | P2 | `fugu-enchant-bridge` `LinkageError` 隔離の非露出分離文言欠落 | §1.4#2・§2.1 へプラグイン/リスナー本体・静的初期化子への `dev.fugu.api.qol.*` 非露出と `EnchantInputClaimAdapter` 遅延隔離・`FuguCore` 未導入時退避を明記。 |

### 領域 2（Ember R2 Patrol 2：`R06` / `R07a` / `R07b` / `R7c` / `R08` — `P1×7 / P2×10`）

| ID | 種別 | 指摘要点 | 実コード照合＆V6 改訂解消内容 |
|---|---|---|---| 
| **R2-2-P1-1** | P1 | 保存点 2 解禁述語が OR で lodestone 残存＋PDC 欠落を取りこぼす | §0・§1.3・§4.1・§4.3・§4.5・§5.3 全箇所で **厳密 AND 述語**（対象座標が `minecraft:lodestone` でない **かつ** `ChunkBukkitValues` に `fuguqol:loader_id` 不在）へ統一、lodestone 残存（PDC 有無不問）または PDC 残存は無条件 `REVIEW_REQUIRED` 隔離。 |
| **R2-2-P1-2** | P1 | `loader_id` PDC 担体が「チャンク/ブロック PDC」と曖昧 | チャンク PDC キー `fuguqol:loader_id`（STRING）＆`fuguqol:loader_pos`（STRING＝`"<x>,<y>,<z>"`）（`ChunkBukkitValues` 一本化・TileState 不使用）へ全箇所統一。 |
| **R2-2-P1-3** | P1 | Stage A `.mca` 復号仕様（省略全 AIR セクション・`4=LZ4` フレーム・`xPos/zPos` 一致）＆§5.3 3 フィクスチャ欠落 | §4.1 (2.4) へ `xPos/zPos` 一致検証、チャンク `Status=full` 下での省略全 AIR セクション vs 破損区分、`4=LZ4` の `LZ4BlockInputStream` 21B ヘッダ＋xxHash32 仕様を明記し、§5.3 `Q-22` へ 3 フィクスチャ（ZLIB / LZ4 / 単一パレット＋省略全 AIR＋外部 `.mcc`＋座標不一致破損）を追加。 |
| **R2-2-P1-4** | P1 | `Q-12` シール土台 `ChunkPopulateEvent` が repo 未使用・スレッド未検証 | 一次トリガを実績ある `ChunkLoadEvent(isNewChunk)` へ昇格（`Populate` 補助）、両ハンドラ `Bukkit.isPrimaryThread()` アサート＋発火カウンタ 4 指標を `/qol diag metrics` へ追加し、§5.3 `Q-12` へ実機前提ケース（`new_chunk_load > 0 && non_main_thread == 0 && sealed > 0`）を明記。 |
| **R2-2-P1-5** | P1 | `actual == active + activating` 過渡矛盾＆「復帰 4 チャンク/tick」未写像 | 非同期ロード中 `activating_pending_async_count` とチケット発行済み `activating_ticketed_count` を分離し、常時成立する不変式 `actual_plugin_tickets == active_loader_tickets + activating_ticketed_count <= 24` へ再定義。§4.3 へ 1 tick 最大 `4` 件の再開制限キューを明記。 |
| **R2-2-P1-6** | P1 | ローダー設置・給油・撤去の入口イベント表未定義 | §4.3 へ入口イベント・優先度・取消・`RESERVED` 生成/消費契約表を新設（保護 `HIGH`、設置 `BlockPlaceEvent HIGHEST` 先キャンセル→`RESERVED`→DB 応答後消費＆設置、給油 `PlayerInteractEvent HIGHEST`、撤去 `BlockBreakEvent HIGHEST` バニラドロップ 0）。 |
| **R2-2-P1-7** | P1 | `Q-12` 捕獲予約 TTL 競合・部分 UNIQUE 欠落・パス 1 不合格終端未定義 | 点 2 で `backedByApplyingOp=true` により TTL 除外、`creeper_restore_cells` へ部分 UNIQUE `idx_creeper_active_cell` 追加、パス 1 不合格終端を全セル `SKIPPED_CONFLICT`＋予約解放＋`qol_ops = FAILED_ROLLED_BACK (NOT_APPLICABLE)` へ固定。 |
| **R2-2-P2-1** | P2 | `onDisable` 残時間負値例外＆Step 5 単一 5 秒期限超過 | 全残時間を `Math.max(0L, ...)` クランプ統一し、Step 2〜4 上限 `drainDeadlineNanos = shutdownDeadlineNanos - 500ms`＋Step 5 残 `500ms` 枠配分で総待機 `<= 5,000ms` を厳守。 |
| **R2-2-P2-2** | P2 | `.dat` 解決矛盾（§0 vs §4.1）＆`BukkitValues` op 区分表未定義 | §0 L61 を実コード `PlayerdataPaths.java:32-36`（`players/` 存在時は `modern` のみ・`legacy` 無視）へ統一し、§4.1 (4)・§4.5 へ操作印刻印対象 op（必須）と非 `.dat` op（非要求）の区分を固定。 |
| **R2-2-P2-3** | P2 | `Q-10` アレイ回収述語曖昧（`getEntity==null` のアンロード混同） | `ALLAY_OR_DIRECT_CONSUME` 確定は `EntityRemoveEvent(PLUGIN)`＋`concrete_track_op_id` PDC＋オーナー近傍回収観測をトリガとし、直後のオーナー `.dat` コンクリート増分 `== delta`＋`BukkitValues` 一致の両立時のみ `VERIFIED`、`getEntity==null` 単独は確定禁止へ厳密化。 |
| **R2-2-P2-4** | P2 | `Q-10 HOLDING` 再起動後フラグ再適用＆投げ込み着地トリガ未定義 | Stage B ロード済みチャンク＆以降の `EntitiesLoadEvent(MONITOR)` で保護フラグ即時再適用を明記。投げ込み着地は `trackedThrownPowders`（1 人最大 32 件・寿命 200t）のみを 1t 周期で `WATER_CAULDRON` 着地検知（全ワールド走査禁止）に固定。 |
| **R2-2-P2-5** | P2 | `Q-12`「自然 24 素材」未列挙 | §4.2 へ非重力・非流体・非 TileEntity の完全固体 24 素材を全列挙固定。 |
| **R2-2-P2-6** | P2 | `Q-12` コマンド失効検出範囲未固定（`/trigger`・コマンドブロック・`minecraft:`） | `ServerCommandEvent`（`BlockCommandSender`/`CommandMinecart` 含む）＋`PlayerCommandPreprocessEvent` で先頭 `/` 除去＆`minecraft:` 名前空間正規化し `/trigger`・`/function`・`/reload`・`execute`・ブロック書換系を全検出。 |
| **R2-2-P2-7** | P2 | `Q-12` シール 4ms 予算に増分打切りなし | 64 セル処理ごとに `System.nanoTime() - startNanos > 4_000_000L` を増分チェックし超過時点で即時途中打切り＆破棄。 |
| **R2-2-P2-8** | P2 | Stage A マトリクス未分岐既定規則・処理順・op 単位例外継続未定義 | `ORDER BY created_ms ASC, op_id ASC` 優先順・op 単位 `try/catch` 隔離継続・マトリクス表外未分岐は既定「無条件 `REVIEW_REQUIRED`」を §4.1 (2.4) へ明記。 |
| **R2-2-P2-9** | P2 | `Q-10 BAG` 確定証拠が `BagStore` 例外握り潰し下で `previous_clean_shutdown` 代理のみ | `concrete_mix_drop_events` へ `bag_instance_uuid` 列を追加し、Stage A 静止ディスクで `plugins/FuguBags/bags.yml` 直接読取＆YAML 厳密パース成功・`bags.<bag_instance_uuid>` 実在・`mtime >= event.created_ms`（かつ `previous_clean_shutdown==1`）を実照合（破損/未更新/不在は即 `REVIEW_REQUIRED`）。 |
| **R2-2-P2-10** | P2 | `Q-22 claim` 残燃料扱い/通知＆30s チェックポイント CAS 直列化未定義 | 撤去時残燃料消滅（`remaining_ms=0`）と裸の本体 1 個返却の通知文言（撤去時・`/chunkloader info`・再起動後案内）を明記し、30s チェックポイントをローダー ID 単位メイン直列排他へ組込み応答前の他 CAS を保留直列化。 |

### 領域 3（Ember R2 Patrol 3：`R09`〜`R13` / `P2-1` / `P2-2` / 基線 — `P1×1 / P2×4`）

| ID | 種別 | 指摘要点 | 実コード照合＆V6 改訂解消内容 |
|---|---|---|---| 
| **R2-3-P1-1** | P1 | `Q-16` 幻プレイヤー UUID 最小が Java `UUID.compareTo` 符号付き MSB 比較で破綻 | 全箇所でタイブレークを **UUID 正規文字列表記（小文字ハイフン付き 36 文字）の辞書順昇順 `a.toString().compareTo(b.toString())`**（`UUID#compareTo` 禁止）へ固定し、幻 `00000000-...` の数学的最小性を保証。§5.3 `Q-16` へ先頭 hex `8`-`f`（負 MSB）参加者との同点境界単体テストを追加。 |
| **R2-3-P2-1** | P2 | `expected-ownership.json` の `boot_id`/`boot_gen` 期待スキーマ未定義 | §5.2 (2) へ固定スキーマ `{common:{pid,process_start_ms,server_dir_hash}, enchant:{boot_id,boot_gen}, qol:{boot_id,boot_gen}}` を明記し、`common` 双方一致＋各プラグイン個別キー 1 対 1 一致（相互 `boot_gen` 一致非要求）へ改字。 |
| **R2-3-P2-2** | P2 | `Q-16` `postSourceRewardAsync` 例外完了分岐未定義（`thenAcceptAsync` のみ） | `whenCompleteAsync((res, ex) -> ..., qolAsyncVerifierExecutor)` へ改訂し、`ex != null` 時は検証 executor 上で厳密 CAS により即 `UNKNOWN_NEEDS_REVIEW`＋`qol_ops = REVIEW_REQUIRED` 隔離（再送 0）。§5.3 へ例外完了統合テストを追加。 |
| **R2-3-P2-3** | P2 | §7 Gate 1 注記の「21:01 純読取観測」表現が受領事実と矛盾 | §7 L609 を「21:01 に `fugu-coord status` を 1 回実行済み［清掃書換の有無は不明。以後 V6 策定中は状態書換系コマンド未実行］」へ事実どおり訂正。 |
| **R2-3-P2-4** | P2 | Java 側閉域プローブ発火手段＆Step 4-4 ①-B ログ監視検知手段/遅延予算未固定 | §5.2 (2) へ runDir 一時単一ソース `SandboxNetProbe.java` の同一 `isolated-java.exe`/Job Object/`hosts.sandbox` 実行（本番非混入・試験後削除）を固定し、§5.2 (3) ①-B へ `FileSystemWatcher`＋`<= 10ms` 非共有ストリーム尾行＆`detect_to_kill_ms` 実測証拠化を明記。 |

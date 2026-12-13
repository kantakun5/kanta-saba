# B-242b（Wave 2 Lane B1）詳細設計メモ ＆ 4 班並列実装分担表

- **作成日**: 2026-12-13
- **親計画書**: `docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md`（v3）
- **作業ブランチ / Worktree**: `feat/b242b-map-paper` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b242b-map-paper`
- **レーン ID**: `ses-b242b-map-paper`
- **対象モジュール**: `fugu-map`（新設）, `fugu-companion-bridge`, `fugu-core-plugin`, `fugu-player-ux`, `settings.gradle.kts`
- **実装体制**: 爆速実装係 `opencode/muse-ember-1.1-free` × 4 並列（ファイル完全非重複・Gradle/git は 4 班完了後に指揮官が一括実行）

---

## 1. ファイル所有権（4 班完全非重複・絶対厳守）

| 班 | 専任ファイル・ディレクトリ | 接触禁止 |
|---|---|---|
| **班 1（既存 3 モジュール連携）** | `fugu-companion-bridge/**`, `fugu-core-plugin/**`, `fugu-player-ux/**` | `settings.gradle.kts`, `fugu-map/**`, `docs/**` |
| **班 2（`fugu-map` 基盤・設定・DB・Party・Pin・Event）** | `settings.gradle.kts`, `fugu-map/build.gradle.kts`, `fugu-map/src/main/resources/**`, `fugu-map/src/{main,test}/java/dev/fugu/map/{config,db,party,pin,event}/**` | `fugu-map/.../{death,mesh,visibility,gateway,net,command,whisper}/**`, `FuguMapPlugin.java`, 班 1 範囲 |
| **班 3（`fugu-map` 死亡追跡・メッシャー・可視性/ナビ）** | `fugu-map/src/{main,test}/java/dev/fugu/map/{death,mesh,visibility}/**` | `settings.gradle.kts`, `fugu-map/build.gradle.kts`, 班 1/2/4 範囲 |
| **班 4（`fugu-map` 8790 内部ストリーム・Companion 通信・`/w`/`/r`・`/map`・Plugin 本体）** | `fugu-map/src/{main,test}/java/dev/fugu/map/{gateway,net,command,whisper}/**`, `fugu-map/src/main/java/dev/fugu/map/FuguMapPlugin.java` | `settings.gradle.kts`, `fugu-map/build.gradle.kts`, 班 1/2/3 範囲 |

---

## 2. クロス班パブリック契約（正確なシグネチャ — 4 班完全統一必須）

### 2.1 `fugu-companion-bridge` 追加契約（班 1 実装 → 班 3/4 参照）
`dev.fugu.companion.bridge.CoordinateShareService`:
- `parseVisibility("party")` → `Optional.of(Visibility.PARTY)`
- `tabCoordinates(String playerId)`: `APPROXIMATE` 時は `dev.fugu.map.core.visibility.ApproximateCoordinateObfuscator` と同一計算で `snapX`/`snapZ` を返し **`y = Double.NaN`**（Y 非公開）とする。日次ソルトはコンストラクタ注入（デフォルトコンストラクタは安全ランダム 32B ソルト＋`Clock.systemUTC()`）。
- 追加リスナー＆メソッド：
  - `public interface VisibilityChangeListener { void onVisibilityChanged(String playerId, Visibility before, Visibility after); }`
  - `public interface CoordinateSharedListener { void onCoordinateShared(String playerId, String rawWorldName, String displayWorldName, double x, double y, double z, long sharedAtMs); }`
  - `public void addVisibilityChangeListener(VisibilityChangeListener listener)` / `removeVisibilityChangeListener(VisibilityChangeListener listener)`
  - `public void addCoordinateSharedListener(CoordinateSharedListener listener)` / `removeCoordinateSharedListener(CoordinateSharedListener listener)`
  - `public void notifyCoordinateShared(String playerId, String rawWorldName, String displayWorldName, double x, double y, double z, long sharedAtMs)`
  - `public byte[] dailySalt()`（コピー返却、`FuguMap` 側 `ApproximateCoordinateObfuscator` と同一ソルト共有用！）

### 2.2 班 2 公開クラス＆メソッド（班 3 / 班 4 が参照）
1. `dev.fugu.map.config.FuguMapConfig`:
   - `public static FuguMapConfig fromConfig(org.bukkit.configuration.ConfigurationSection cfg)`
   - `public static FuguMapConfig defaults()`
   - `public Set<String> mappedWorlds()` / `public boolean isMappedWorld(String worldName)`（空設定でも既定 `world, world_nether, world_the_end` ホワイトリスト Fail-Closed）
   - `public String gatewayHost()`（既定 `"127.0.0.1"`）
   - `public int gatewayInternalPort()`（既定 `8790`）
   - `public String deploymentId()`（既定 `"dev"`）
   - `public String gatewaySecretFile()`（既定 `"map-gateway.secret"`）
   - `public boolean production()`（既定 `false`）
   - `public int mesherMaxChunksPerTick()`（既定 `2`） / `public int mesherQueueCapacity()`（既定 `256`） / `public long mesherDebounceMs()`（既定 `1000L`） / `public double mesherMinTps()`（既定 `19.5`） / `public int mesherInitialScanMaxConcurrent()`（既定 `16`） / `public int mesherInitialScanChunksPerSec()`（既定 `10`）
   - `public long sharedCoordPinTtlMs()`（既定 `180_000L`）
2. `dev.fugu.map.db.MapDatabase implements AutoCloseable`:
   - `public static final int CURRENT_SCHEMA_VERSION = 1;`（DB `schema_meta.version > CURRENT_SCHEMA_VERSION` 時は `IllegalStateException` で Fail-Closed）
   - `public MapDatabase(java.nio.file.Path dbPath)`（単一接続＋非同期単一ライター Executor、`busy_timeout=5000` → `journal_mode=WAL` → `synchronous=NORMAL` → `foreign_keys=ON`、全 9 テーブル＆7 明示インデックス作成）
   - レコード型（`dev.fugu.map.db.MapDbModels` または `MapDatabase` 内ネスト record）:
     - `PlayerProfileRow(UUID mcUuid, String mcName, String discordName, String skinUrl, String skinModel, long updatedAtMs)`
     - `PersonalPinRow(UUID pinId, UUID ownerUuid, String world, double x, double y, double z, String name, String icon, String dyeColorId, long createdAtMs, long updatedAtMs)`
     - `PartyPinRow(UUID pinId, UUID partyId, UUID ownerUuid, String world, double x, double y, double z, String label, String dyeColorId, long createdAtMs)`
     - `DeathRecordRow(UUID deathId, UUID playerUuid, String world, double x, double y, double z, String cause, String state, UUID escrowId, Long escrowExpiresAtMs, int totalStacks, int remainingStacks, int remainingItems, int recoveredStacks, int lostStacks, String keyItemsJson, int despawnRemainingTicks, boolean chunkLoaded, long diedAtMs, long updatedAtMs)`
     - `AdminEventRow(String eventId, String title, String description, String category, String world, double x, double y, double z, double radius, long startsAtMs, long expiresAtMs, String createdBy)`
   - 同期読取＆非同期/同期書込メソッド：
     - `upsertPlayerProfile(PlayerProfileRow row)` / `Optional<PlayerProfileRow> findPlayerProfile(UUID mcUuid)` / `List<PlayerProfileRow> loadAllPlayerProfiles()`
     - `saveParty(UUID partyId, UUID leaderUuid, long createdAtMs)` / `deleteParty(UUID partyId)` / `upsertPartyMember(UUID partyId, UUID playerUuid, long joinedAtMs)` / `deletePartyMember(UUID playerUuid)` / `updatePartyLeader(UUID partyId, UUID newLeaderUuid)` / `List<PartyService.PartySnapshot> loadAllParties()`
     - `upsertPartyPin(PartyPinRow row)` / `deletePartyPin(UUID pinId)` / `deletePartyPinsByParty(UUID partyId)` / `List<PartyPinRow> loadAllPartyPins()`
     - `boolean insertPersonalPinIfUnderLimit(PersonalPinRow row, int maxPins)` / `boolean updatePersonalPin(UUID pinId, UUID ownerUuid, String name, String icon, String dyeColorId, long updatedAtMs)` / `boolean deletePersonalPin(UUID pinId, UUID ownerUuid)` / `List<PersonalPinRow> loadPersonalPins(UUID ownerUuid)` / `List<PersonalPinRow> loadAllPersonalPins()`
     - `upsertDeathRecord(DeathRecordRow row)` / `deleteDeathRecord(UUID deathId)` / `batchUpdateDespawnTicks(Map<UUID, DespawnSnapshot> updates)`（`record DespawnSnapshot(int remainingTicks, boolean chunkLoaded, long updatedAtMs)`） / `List<DeathRecordRow> loadDeathRecords(UUID playerUuid)` / `List<DeathRecordRow> loadAllActiveDeathRecords()`
     - `upsertAdminEvent(AdminEventRow row)` / `boolean deleteAdminEvent(String eventId)` / `List<AdminEventRow> loadActiveAdminEvents(long nowMs)`
     - `long incrementChunkRevision(String world, int chunkX, int chunkZ, long updatedAtMs)` / `Map<String, Long> loadAllChunkRevisions()`
     - `void checkpointWal()` / `void flush()` / `void close()`
3. `dev.fugu.map.party.FuguPartyManager implements dev.fugu.api.party.PartyService`:
   - `public FuguPartyManager(MapDatabase database)`（起動時 `loadAllParties()` から `PartyRulesEngine` を復元）
   - `public List<PartyService.PartySnapshot> allParties()`
4. `dev.fugu.map.pin.MapPinService`:
   - `record SharedCoordPin(UUID pinId, UUID sharerUuid, String sharerName, String world, double x, double y, double z, long createdAtMs, long expiresAtMs)`
   - `record PinOpResult(boolean ok, String errorCode, String message, UUID pinId)`
   - `public MapPinService(MapDatabase database, FuguPartyManager partyManager, FuguMapConfig config)`
   - `PinOpResult createQuickPersonalPin(UUID ownerUuid, String world, double x, double y, double z, long nowMs)`（`B` キー即作成：`ピン #N` 自動採番、既定 `forest_green` / `pin`）
   - `PinOpResult createPersonalPin(UUID ownerUuid, String world, double x, double y, double z, String name, String icon, String dyeColorId, long nowMs)`
   - `PinOpResult updatePersonalPin(UUID ownerUuid, UUID pinId, String name, String icon, String dyeColorId, long nowMs)`
   - `PinOpResult deletePersonalPin(UUID ownerUuid, UUID pinId)`
   - `List<MapDatabase.PersonalPinRow> listPersonalPins(UUID ownerUuid)`
   - `PinOpResult placePartyPin(UUID actorUuid, String world, double x, double y, double z, String label, String dyeColorId, long nowMs)`（1 人 3 個 FIFO、全体 12 個かつ本人 3 個未満はエラー拒否）
   - `PinOpResult removePartyPin(UUID actorUuid, UUID pinId)`
   - `List<MapDatabase.PartyPinRow> listPartyPins(UUID partyId)`
   - `Optional<SharedCoordPin> recordSharedCoord(UUID sharerUuid, String sharerName, String world, double x, double y, double z, long nowMs)`（許可ワールド外は `Optional.empty()`）
   - `List<SharedCoordPin> activeSharedCoordPins(long nowMs)`
   - `void onPartyDisbanded(UUID partyId)`
5. `dev.fugu.map.event.MapEventAggregator`:
   - `public MapEventAggregator(MapDatabase database, FuguMapConfig config)`
   - `public void registerProvider(MapEventProvider provider)` / `unregisterProvider(String providerId)`
   - `public List<MapEventProvider.MapEventMarker> snapshotAll(long nowMs)`（全出力に `config.isMappedWorld` を適用し、制限ワールドイベントは `locationVisible=false` へ変換）
   - `public MapDatabase.AdminEventRow createAdminEvent(String title, String description, MapEventProvider.MapEventCategory category, String world, double x, double y, double z, double radius, long startsAtMs, long expiresAtMs, String createdBy)`
   - `public boolean removeAdminEvent(String eventId)`

### 2.3 班 3 公開クラス＆メソッド（班 4 が参照）
1. `dev.fugu.map.death.DeathTrackingService implements DeathLifecycleSpi, org.bukkit.event.Listener`:
   - `public DeathTrackingService(org.bukkit.plugin.java.JavaPlugin plugin, MapDatabase database)`
   - `public void start()` / `public void stop()`
   - `public List<MapDatabase.DeathRecordRow> listDeaths(UUID playerUuid)`
   - `public Optional<MapDatabase.DeathRecordRow> findMostUrgentActiveDeath(UUID playerUuid)`（`DROPPED_ON_GROUND` 最優先 → `ESCROW_HELD`）
   - `public boolean markManuallyRecovered(UUID playerUuid, UUID deathId)`
2. `dev.fugu.map.mesh.ChunkMeshScheduler implements org.bukkit.event.Listener, dev.fugu.api.blocks.CustomBlockMapQuerySpi.CustomBlockVisualListener`:
   - `record MeshUpdate(String world, int chunkX, int sectionY, int chunkZ, long rev, byte[] fm3dBytes)`
   - `record TileUpdate(String world, int chunkX, int chunkZ, long rev, byte[] tilePayloadBytes)`
   - `public ChunkMeshScheduler(org.bukkit.plugin.java.JavaPlugin plugin, FuguMapConfig config, MapDatabase database, java.util.function.Supplier<dev.fugu.api.blocks.CustomBlockMapQuerySpi> customBlockSpiSupplier)`
   - `public void start()` / `public void stop()`
   - `public void addMeshUpdateListener(java.util.function.Consumer<MeshUpdate> listener)`
   - `public void addTileUpdateListener(java.util.function.Consumer<TileUpdate> listener)`
   - `public void markDirty(String worldName, int chunkX, int sectionY, int chunkZ)`
   - `public Optional<byte[]> cachedTilePayload(String worldName, int chunkX, int chunkZ)`
   - `public int pendingDirtyCount()`
3. `dev.fugu.map.visibility.PlayerVisibilityTracker implements org.bukkit.event.Listener`:
   - `record NavigationTarget(String targetKind, UUID targetId, String label, String worldName, double x, double y, double z, boolean sameDimension, double distanceBlocks)`
   - `record ProjectedPlayerState(UUID playerUuid, String playerName, String worldName, double x, double y, double z, float yaw, float pitch, float headYaw, int stateFlags, dev.fugu.map.core.visibility.MapVisibilityEngine.ProjectedActorView view)`
   - `public interface RevocationCallback { void onPovOrNavRevoked(UUID viewerUuid, UUID targetUuid, String reason); }`
   - `public PlayerVisibilityTracker(FuguMapConfig config, FuguPartyManager partyManager, java.util.function.Supplier<dev.fugu.companion.bridge.CoordinateShareService> coordServiceSupplier)`
   - `public void start(org.bukkit.plugin.java.JavaPlugin plugin)` / `public void stop()`
   - `public void setRevocationCallback(RevocationCallback callback)`
   - `public dev.fugu.map.core.visibility.MapVisibilityEngine.ProjectedActorView project(UUID viewerUuid, UUID targetUuid, String targetWorld, boolean invisible, boolean spectator)`
   - `public List<ProjectedPlayerState> snapshotVisiblePlayersFor(UUID viewerUuid)`
   - `public void startNavigation(UUID viewerUuid, NavigationTarget target)` / `public void stopNavigation(UUID viewerUuid)` / `public Optional<NavigationTarget> currentNavigation(UUID viewerUuid)`
   - `public void tickNavigation()`（6m 以内到着自動完了・プレイヤー追従更新・権限喪失時自動解除）
   - `public void onVisibilityChanged(UUID targetUuid, dev.fugu.companion.bridge.CoordinateShareService.Visibility before, dev.fugu.companion.bridge.CoordinateShareService.Visibility after)`
   - `public void onPartyMembershipChanged(UUID partyId, Set<UUID> affectedPlayers)`

---

## 3. 各班の実装必須ポイント
- **班 1**: `fugu-core-plugin` と `fugu-player-ux` の既存テストを 1 件も壊さない。`DeathKeepListener` の `onDeath` → `DeathEscrowStore.create` は旧エスクロー `dropAllAndClose(oldEscrow)` を先に呼ぶため、`onDeathEscrowDropped(oldEscrowId, ...)` と `onDeathEscrowCreated(newEscrowId, ...)` がそれぞれ正しい `escrowId` で通知されること。
- **班 2**: `MapDatabase` は実 SQLite への書き込みを単一ライタースレッドへ直列化し、`close()` で全キュー消化＋`wal_checkpoint(TRUNCATE)`＋接続クローズ。`schema_meta.version > CURRENT_SCHEMA_VERSION` は即 `IllegalStateException`。
- **班 3**: `ItemSpawnEvent` で一時 PDC `fugu:tmp_death_id` を `ItemStack` から即剥離→`Item` エンティティ PDC `fugu:death_record_id` 刻印（スタック互換 100% 維持）。`EntityRemoveEvent` は `UNLOAD/MERGE/PICKUP` を必ず除外。`ChunkMeshScheduler` は許可ワールド外を完全拒否、`getChunkAtAsync(..., false)` で未生成チャンク絶対非生成。
- **班 4**: `InternalGatewayServer` は `127.0.0.1` 限定バインド＆接続元ループバック検査、`MapGatewayHmacAuth` 双方向認証完了まで全フレーム拒否、`FULL_SYNC`→`FULL_SYNC_ACK` 確立後に差分配信。`UnifiedWhisperService` は `@a` 等ターゲットセレクタ拒否・`Component.text(...)` のみ使用・5 通/10 秒レート制限・全 5 則網羅。

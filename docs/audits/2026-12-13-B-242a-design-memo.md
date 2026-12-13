# B-242a（Wave 1）詳細設計メモ ＆ 3 班並列実装分担表

- **作成日**: 2026-12-13
- **親計画書**: `docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md`（v3・`main d6310f12`）
- **作業ブランチ / Worktree**: `feat/b242a-map-core-and-spi` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b242a-map-core`
- **レーン ID**: `ses-b242a-map-core`
- **指揮官**: Gemini 4 Neon（設計・タスク分解・ビルド/テスト検証・最終受入）
- **実装担当**: 爆速実装係 `opencode/muse-ember-1.1-free` × 3 並列（ファイル完全非重複・自己検証禁止）
- **独立検証担当**: パトロール `ag-local-bridge/gemini-4-neon`（Read-Only）

---

## 1. ファイル所有権（3 班完全非重複・厳守）

| 班 | 専任ファイル・ディレクトリ | 他班への接触禁止 |
|---|---|---|
| **班 1（SPI / Identity / `.gitignore`）** | `.gitignore`, `fugu-identity-registry/src/{main,test}/java/dev/fugu/identity/**`, `fugu-core-api/src/main/java/dev/fugu/api/{party,map,blocks}/**`, `fugu-core-api/src/test/java/dev/fugu/api/map/**` | `settings.gradle.kts`, `fugu-map-core/**`, 既存 `fugu-core-api` ファイルには一切触らない |
| **班 2（`fugu-map-core` 基盤・プロトコル 5 種・可視性/パーティ/死亡純エンジン）** | `settings.gradle.kts`, `fugu-map-core/build.gradle.kts`, `fugu-map-core/src/{main,test}/java/dev/fugu/map/core/{protocol,visibility,party,death}/**` | `fugu-map-core/.../mesh/**`, `.gitignore`, `fugu-core-api/**`, `fugu-identity-registry/**` に触らない |
| **班 3（`fugu-map-core` 3D/2D メッシャー数学・ネザー空洞走査・`FM3D` コーデック）** | `fugu-map-core/src/{main,test}/java/dev/fugu/map/core/mesh/**` のみ | `settings.gradle.kts`, `fugu-map-core/build.gradle.kts`, 他パッケージすべてに触らない |

※ 3 班並列中の Gradle ロック競合を避けるため、**Gradle ビルド／テストは 3 班完了後に指揮官が一括実行する**。

---

## 2. 班 1 詳細仕様（`.gitignore` / `fugu-identity-registry` / `fugu-core-api` SPI 群）

### 2.1 `.gitignore` 最優先追加
`# Runtime / secrets / local data` 節へ以下を追加：
- `*.secret`
- `**/map-gateway/cache/`
- `**/map-gateway/sessions.db*`

### 2.2 `fugu-identity-registry`（`IdentityRegistry.java`）
- `private final Object dbLock = new Object();` を追加し、コンストラクタ初期設定・`revision()`・`bind(...)`・`resolve(...)`・`findActivePrincipals(...)`・`close()` をすべて `synchronized (dbLock)` で直列化。
- コンストラクタ内で以下を適用：
  - `PRAGMA journal_mode=WAL`
  - `PRAGMA busy_timeout=5000`
  - `PRAGMA foreign_keys=ON`
  - `CREATE INDEX IF NOT EXISTS idx_person_bindings_person_id ON person_bindings(person_id)`
- 新規メソッド追加：
  - `public List<PrincipalId> findActivePrincipals(PersonId personId)` — `SELECT principal_id FROM person_bindings WHERE person_id = ? AND active = 1 AND tombstoned = 0 ORDER BY principal_id ASC` を返し、不変 `List<PrincipalId>` を返却（`Objects.requireNonNull(personId, "personId")`）。
- 単体テスト追加（`IdentityRegistryTest.java`）：
  - `findActivePrincipals` 正常逆引き（`mc:` + `discord:` 複数取得、未知 PersonId は空リスト、inactive/tombstoned 行は除外）。
  - マルチスレッド並行ストレステスト（8 スレッド × 50 反復で `bind()`・`resolve()`・`findActivePrincipals()`・`revision()` を同時実行し、例外ゼロかつ最終登録件数・revision・逆引き整合を検証）。

### 2.3 `fugu-core-api` 新設純 Java SPI 群（`paper-api` 依存絶対禁止）
すべて既存 `fugu-core-api` パッケージ規則（`dev.fugu.api.*`）に従い、不変 `record` + `Objects.requireNonNull` + 数値有限性/範囲検証を徹底する：

1. `dev.fugu.api.party.PartyService`（＋補助型同パッケージ）:
   - 定数: `MAX_PARTY_SIZE = 8`, `INVITE_TTL_MS = 60_000L`
   - `record PartyMember(UUID playerUuid, String lastKnownName, long joinedAtMs)`
   - `record PartySnapshot(UUID partyId, UUID leaderUuid, List<PartyMember> members, long createdAtMs)`
   - `record PartyInvite(UUID partyId, UUID inviterUuid, UUID targetUuid, long createdAtMs, long expiresAtMs)`
   - `enum PartyActionStatus { OK, NOT_IN_PARTY, ALREADY_IN_PARTY, NOT_LEADER, PARTY_FULL, TARGET_ALREADY_IN_PARTY, INVITE_NOT_FOUND, INVITE_EXPIRED, TARGET_NOT_MEMBER, INVALID_ARGUMENT }`
   - `record PartyActionResult(PartyActionStatus status, Optional<PartySnapshot> snapshot, String message)`
   - `interface PartyChangeListener { void onPartyMembershipChanged(UUID partyId, Set<UUID> affectedPlayers); }`
   - `PartyService` メソッド: `Optional<PartySnapshot> findPartyByMember(UUID playerUuid)`, `Optional<PartySnapshot> findPartyById(UUID partyId)`, `boolean areInSameParty(UUID a, UUID b)`, `Set<UUID> memberUuidsOf(UUID playerUuid)`, `PartyActionResult createParty(UUID leaderUuid, String leaderName)`, `PartyActionResult invite(UUID inviterUuid, UUID targetUuid, long nowMs)`, `PartyActionResult acceptInvite(UUID targetUuid, String targetName, Optional<UUID> inviterFilter, long nowMs)`, `PartyActionResult leave(UUID memberUuid)`, `PartyActionResult kick(UUID leaderUuid, UUID targetUuid)`, `PartyActionResult transferLeader(UUID leaderUuid, UUID newLeaderUuid)`, `PartyActionResult disband(UUID leaderUuid)`, `void addListener(PartyChangeListener listener)`, `void removeListener(PartyChangeListener listener)`
2. `dev.fugu.api.map.MapEventProvider`:
   - `enum MapEventCategory { FISHING, BOSS_RAID, MOB_KOMA, LANDMARK_ADMIN }`
   - `record MapEventMarker(String eventId, MapEventCategory category, String title, String description, String worldName, double x, double y, double z, double radius, long startsAtMs, long expiresAtMs, boolean locationVisible)`（`x/y/z/radius` 有限・`radius >= 0`）
   - `interface MapEventProvider { String providerId(); MapEventCategory category(); List<MapEventMarker> snapshotEvents(long nowMs); }`
3. `dev.fugu.api.map.DeathLifecycleSpi`:
   - **重要（純 Java 制約）**: Bukkit 型を一切使わず `UUID` のみで受け渡す。
   - `record DeathItemSummary(String materialKey, String displayName, int amount, List<String> enchantHighlights, boolean highValue)`
   - `record DeathEscrowCreatedEvent(UUID escrowId, UUID playerUuid, String worldName, double x, double y, double z, String cause, long diedAtMs, long expiresAtMs, int totalStacks, int totalItems, List<DeathItemSummary> keyItems)`
   - `record DeathEscrowDroppedEvent(UUID escrowId, UUID playerUuid, String worldName, double x, double y, double z, int droppedStacks, int droppedItems, List<DeathItemSummary> droppedKeyItems, List<UUID> spawnedItemEntityIds, long droppedAtMs)`
   - `record DeathEscrowResolvedEvent(UUID escrowId, UUID playerUuid, boolean fullyRecovered, long resolvedAtMs)`
   - `interface DeathLifecycleSpi`（`onDeathEscrowCreated`, `onDeathEscrowDropped`, `onDeathEscrowResolved`）
4. `dev.fugu.api.map.JukeboxMapSnapshotSpi`:
   - `enum JukeboxMode { PLACED, BACKPACK, VANILLA_DISC }`
   - `enum JukeboxMediaKind { AUDIO, COVER }`
   - `record JukeboxSessionSnapshot(String sessionId, JukeboxMode mode, UUID ownerUuid, String ownerName, String worldName, double x, double y, double z, double maxRange, String trackTitle, String artist, String audioHash, String coverHash, long positionMs, long durationMs, boolean paused, byte[] vizSample8)`（`VANILLA_DISC` 時は `audioHash`/`coverHash` 空文字許容、`vizSample8` 防御コピー最大 8 バイト）
   - `record JukeboxReadTokenResult(boolean allowed, String denialReason, String bearerToken, String targetHash, long expiresAtMs)`
   - `interface JukeboxMapSnapshotSpi { List<JukeboxSessionSnapshot> snapshotActiveSessions(); JukeboxReadTokenResult mintReadToken(UUID viewerMcUuid, String sessionId, JukeboxMediaKind kind, long nowMs); }`
5. `dev.fugu.api.map.MapActorMotionListener`:
   - `enum ActorMotionOp { PLAY, STOP, HITSTOP }`
   - `record MotionTargetPoint(float x, float y, float z)`（有限検証）
   - `record ActorMotionEvent(UUID actorUuid, ActorMotionOp op, String motionId, float speed, int hitstopFrames, List<MotionTargetPoint> targets, long serverTimeMs)`（`targets` 最大 6 件、`CombatActorMotionCodec` 整合）
   - `interface MapActorMotionListener { void onActorMotion(ActorMotionEvent event); }`
6. `dev.fugu.api.map.FuguIdentityLookupService`:
   - `enum IdentityLookupStatus { LINKED, UNLINKED, CONFLICT, TOMBSTONED, NOT_IN_GUILD, BANNED, UNAVAILABLE }`
   - `record MinecraftIdentityResolution(IdentityLookupStatus status, Optional<UUID> mcUuid, Optional<String> mcName, Optional<String> discordId, Optional<String> discordName, String detail)`
   - `enum IdentityRevocationReason { UNLINKED, GUILD_LEFT, BANNED, KICKED_CONFLICT }`
   - `interface IdentityRevocationListener { void onIdentityRevoked(Optional<UUID> mcUuid, Optional<String> discordId, IdentityRevocationReason reason, long occurredAtMs); }`
   - `interface FuguIdentityLookupService { MinecraftIdentityResolution resolveMinecraftByDiscordId(String discordUserId); Optional<String> resolveDiscordByMinecraftUuid(UUID mcUuid); boolean isGuildMember(String discordUserId); boolean isMinecraftBanned(UUID mcUuid); void addRevocationListener(IdentityRevocationListener listener); void removeRevocationListener(IdentityRevocationListener listener); }`
7. `dev.fugu.api.blocks.CustomBlockMapQuerySpi`（`B-233` `CustomBlockService` とは独立ファイル名で衝突ゼロ）:
   - `enum BlockFacing { NORTH, SOUTH, EAST, WEST, UP, DOWN }`
   - `enum CustomBlockRenderLayer { SOLID, CUTOUT, TRANSLUCENT }`
   - `record PlacedCustomBlockVisual(int x, int y, int z, BlockFacing facing, byte stateByte, String stateTextureSha256, int resolution, CustomBlockRenderLayer renderLayer, int lightLevel)`（`stateByte 0..7`, `resolution in {16,32,64}`, `lightLevel 0..15`, `stateTextureSha256` は 64 桁小文字 hex）
   - `interface CustomBlockVisualListener { void onCustomBlockVisualChanged(String worldName, int x, int y, int z); }`
   - `interface CustomBlockMapQuerySpi { List<PlacedCustomBlockVisual> snapshotChunkVisuals(String worldName, int chunkX, int chunkZ); void addVisualListener(CustomBlockVisualListener listener); void removeVisualListener(CustomBlockVisualListener listener); }`

---

## 3. 班 2 詳細仕様（`fugu-map-core` 基盤・プロトコル 5 種・可視性/パーティ/死亡純エンジン）

### 3.1 `settings.gradle.kts` ＆ `fugu-map-core/build.gradle.kts`
- `settings.gradle.kts` に `"fugu-map-core"` を追加。
- `fugu-map-core/build.gradle.kts` は `fugu-tv-core/build.gradle.kts` 準拠の完全ゼロ依存純 Java 25 ライブラリ（`java-library`, `version = "0.1.0-MAP"`, `testImplementation(libs.junit.jupiter)`, `testRuntimeOnly(libs.junit.platform.launcher)`）とする（Companion Fabric JiJ 同梱時の依存汚染をゼロにする）。

### 3.2 プロトコル定数・染料色・5 コーデック（`dev.fugu.map.core.protocol`）
- `MapProtocolConstants.java`:
  - チャンネル名: `CHANNEL_STATE_S2C = "fugu:map_state_s2c"`, `CHANNEL_TILE_S2C = "fugu:map_tile_s2c"`, `CHANNEL_ACTION_C2S = "fugu:map_action_c2s"`
  - 4B マジック: `MAGIC_FMP1 = 0x464D5031`, `MAGIC_FMT1 = 0x464D5431`, `MAGIC_FMW1 = 0x464D5731`, `MAGIC_FMG1 = 0x464D4731`, `MAGIC_FM3D = 0x464D3344`, `MAGIC_FMA2 = 0x464D4132`
  - バージョン: `VERSION_1 = 1`
  - ヘッダ込上限: `MAX_FMP1_BYTES = 32_767`, `MAX_FMT1_BYTES = 32_767`, `MAX_FMW1_BYTES = 8_192`, `MAX_FMG1_BYTES = 262_144`, `MAX_FM3D_BYTES = 131_072`, `MAX_FMA2_BYTES = 131_072`
  - `MAX_PERSONAL_PINS = 50`, `MAX_PARTY_PINS_PER_PLAYER = 3`, `MAX_PARTY_PINS_TOTAL = 12`, `MAX_DEATH_RECORDS = 50`, `MAX_TILES_PER_FRAME = 48`, `MAX_PIN_NAME_CHARS = 32`
- `MapDyeColor.java`（`MINECRAFT-UI-DESIGN-SYSTEM.md` §2.5 準拠 12 色固定プリセット、ネオン色禁止）:
  - `FOREST_GREEN` (`"forest_green"`, `0xFF3A7D44`), `CRIMSON_RED` (`"crimson_red"`, `0xFF8C2D38`), `ALCHEMY_PURPLE` (`"alchemy_purple"`, `0xFF6E4494`), `FORGE_COPPER` (`"forge_copper"`, `0xFF9E4B1E`), `STEEL_BLUE` (`"steel_blue"`, `0xFF3E618C`), `WARM_AMBER` (`"warm_amber"`, `0xFFA66321`), `ORE_TEAL` (`"ore_teal"`, `0xFF247870`), `LAPIS_INDIGO` (`"lapis_indigo"`, `0xFF3B4D9B`), `MOSS_GREEN` (`"moss_green"`, `0xFF4E7A38`), `GOLD_OCHRE` (`"gold_ochre"`, `0xFFB07D2B`), `ROSE_CLAY` (`"rose_clay"`, `0xFF9C5368`), `SLATE_STONE` (`"slate_stone"`, `0xFF5A626A`)
  - `fromId(String)` / `fromIdOrDefault(String)`（未知 ID は既定 `FOREST_GREEN` または拒否検証用 `Optional`）
- 全 5 コーデック（Big-Endian `ByteBuffer` / `DataOutputStream`、**ヘッダ込実輸送バイト上限超過・不正マジック・不正版・不正 UTF-8・負長・NaN/Inf・余剰トレーリングバイトをすべて `IllegalArgumentException` で厳格拒否**）：
  1. `MapStateCodec`（`FMP1` v1、`op`: `ACTOR_DELTA / PINS_PAGE / DEATHS_PAGE / EVENTS_SYNC / PARTY_SYNC / NAV_STATE`、`stateGen` 単調増加、`page/totalPages`）
  2. `MapTileCodec`（`FMT1` v1、最大 48 チャンク/フレーム、`worldGen`/`chunkRev`、1 チャンク 256 セルのパレット索引＋標高バイト＋洞窟パレット/標高、zlib 圧縮＆Zip Bomb 展開上限 `64 * 1024` B 防御）
  3. `MapActionCodec`（`FMW1` v1、アクション種別：個人ピン作成/更新/削除、パーティピン設置/削除、パーティ招待/参加/脱退/キック/委譲/解散、ナビ開始/解除、公開設定変更、死亡手動確認、タイル要求）
  4. `MapGatewayStreamCodec`（`FMG1` v1、op: `AUTH_CHALLENGE / AUTH_RESPONSE / FULL_SYNC / FULL_SYNC_ACK / DELTA_STATE / MESH_DELTA / HEARTBEAT / REVOCATION / RPC_REQUEST / RPC_RESPONSE`）＋ `MapGatewayHmacAuth`（双方向 HMAC-SHA256 チャレンジ応答：双方 32B ノンス＋`±30_000ms` 時刻窓＋`deployment-id`、定数時間 `MessageDigest.isEqual` 検証）
  5. `MapActorDeltaCodec`（`FMA2` v1、Web `/map/ws` 向け 10Hz コンパクトバイナリ差分：フレーム時刻・ワールドハッシュ・アクター列［UUID 16B、量子化 xyz 12B(float)、yaw/pitch/headYaw 量子化 3B、状態ビットフラグ 2B（スニーク/ダッシュ/水泳/エリトラ/騎乗/スリムスキン等）、アクティブモーション短縮 ID＋進捗、手持アイテム短縮 ID］で約 38〜44B/人）

### 3.3 可視性・パーティバイパス・日次 100m ぼかし（`dev.fugu.map.core.visibility`）
- `ApproximateCoordinateObfuscator`: `hmacSha256(dailySalt, playerUuid + ":" + worldName + ":" + epochDay)` から正の剰余 `0..99` を `offsetX` / `offsetZ`（別ドメイン分離 `"x"` / `"z"`）として導出し、`snapX = Math.floor((x + offsetX) / 100.0) * 100.0 - offsetX + 50.0`（Z 同様、Y 非公開 `Double.NaN` または `OptionalDouble.empty()`）。
- `MapVisibilityEngine`:
  - 入力: `VisibilitySetting [PUBLIC, APPROXIMATE, PARTY, HIDDEN]`, `ViewerRelation [SELF, SAME_PARTY, OTHER]`, `boolean invisible`, `boolean spectator`, `String worldName`, `Set<String> mappedWorldsWhitelist`。
  - 出力 `ProjectedActorView`: `DisplayLevel [FULL_DETAIL, APPROXIMATE_CIRCLE, RESTRICTED_BADGE_ONLY, HIDDEN]`, `boolean allow3dModel`, `boolean allowPov`, `boolean allowBackpackJukebox`, `boolean allowNavigation`。
  - 全不変条件：① 許可外ワールドは `SELF` 含め `RESTRICTED_BADGE_ONLY`（座標・地形・3D・視点・携帯 JB すべて禁止）、② 透明化／スペクテイターは `SELF` のみ `FULL_DETAIL`、`SAME_PARTY`/`OTHER` は OP 含め `HIDDEN`（パーティバイパス禁止）、③ 許可ワールド通常時は `SELF` と `SAME_PARTY` は全設定で `FULL_DETAIL`（バイパス）、`OTHER` は `PUBLIC -> FULL_DETAIL` / `APPROXIMATE -> APPROXIMATE_CIRCLE`（3D/視点/携帯 JB 禁止） / `PARTY|HIDDEN -> HIDDEN`。
  - `boolean shouldRevokeActivePovOrNav(ProjectedActorView before, ProjectedActorView after)` ヘルパー提供。

### 3.4 汎用パーティ＆一時ピン純モデル（`dev.fugu.map.core.party`）
- `PartyRulesEngine`: 最大 8 人、招待 TTL `60_000ms`、リーダー脱退時は最小 `joinedAtMs`（同値時は UUID 昇順で決定論）へ自動委譲、最後 1 人なら解散、オフラインメンバー保持＆リーダーによるキック可、既所属の別パーティ参加拒否、複数招待同時受信時は `inviterFilter` 指定または最新有効招待を受諾。
- `PartyPinRulesEngine`: 1 人 3 個、パーティ全体 12 個、時間切れ自動消滅なし。**本人 3 個所持時は本人最古ピン 1 件を FIFO 置換（合計 12 個維持）、全体 12 個到達かつ本人 3 個未満のときは `PARTY_TOTAL_LIMIT_REACHED` エラー拒否（他人のピンを自動削除しない）**、解散時は全削除。

### 3.5 死亡 3 状態遷移機械＆50 件保護プルーニング（`dev.fugu.map.core.death`）
- `DeathRecordStateMachine`:
  - 状態: `DROPPED_ON_GROUND`, `ESCROW_HELD`, `EMPTY_DEATH`, `RECOVERED`, `LOST`。
  - `DeathKeep` 相関: 同一 `(playerUuid, serverTick)` で `ESCROW_HELD` 作成済みなら `EMPTY_DEATH` 重複作成を抑止。
  - 追跡 `Set<UUID> trackedEntityIds` 冪等管理：
    - `onEntityPickup(deathId, entityId, pickerUuid, ownerUuid, pickedItems, remainingOnGround)`：`remainingOnGround > 0` なら `remainingItems` のみ減算し追跡継続；`remainingOnGround == 0` かつ `trackedEntityIds.remove(entityId)` が `true` のときのみ `remainingStacks--` し、本人なら `recoveredStacks++`、他者/モブなら `lostStacks++`。
    - `onHopperPickup(deathId, entityId, movedItems, remainingOnGround)`：部分吸引は `remainingItems` 減算のみ；`remainingOnGround == 0` かつ `trackedEntityIds.remove(entityId)` 時のみ `remainingStacks--`, `lostStacks++`。
    - `onEntityRemoved(deathId, entityId, RemoveCause cause)`：`UNLOAD` / `MERGE` / `PICKUP` は完全無視；それ以外で `trackedEntityIds.remove(entityId)` が `true` のときのみ `remainingStacks--`, `lostStacks++`。
    - `canMergeItems(Optional<UUID> deathA, Optional<UUID> deathB)`：双方同じ非空 `deathId` のときのみ `true`（異 `deathId` や通常ドロップ合体は `false` キャンセル）。合体確定時は消滅側 UUID を `trackedEntityIds` から除去し `remainingStacks--`（`remainingItems` 不変）。
    - `remainingStacks == 0` 到達時：`recoveredStacks > 0 && lostStacks == 0 -> RECOVERED`、`lostStacks > 0 -> LOST`（`recoveredStacks` と `lostStacks` の両方を保持し UI で内訳表示可能）。
  - **50 件保護プルーニング（ユーザー確定仕様）**：
    - 既存件数 `< 50` ならそのまま追加。
    - `>= 50` のとき非アクティブ履歴から `EMPTY_DEATH` → `RECOVERED` → `LOST` の優先順（同優先内は最古 `diedAtMs`）で 1 件削除して追加。
    - **50 件すべてがアクティブ（`DROPPED_ON_GROUND` / `ESCROW_HELD`）満杯のとき**：新規がアクティブ死亡なら最古アクティブ 1 件を退避して追加、**新規が `EMPTY_DEATH` なら既存アクティブ 50 件を 100% 保護して新規 `EMPTY_DEATH` を記録スキップ**（`PruneDecision.SKIPPED_ACTIVE_PROTECTED`）。

---

## 4. 班 3 詳細仕様（`fugu-map-core` 3D/2D メッシャー数学・ネザー空洞走査・`FM3D` コーデック）

パッケージ：`dev.fugu.map.core.mesh`（他班と 100% 非重複、`MapMesh3DCodec` はマジック定数 `MAGIC_FM3D = 0x464D3344` / `VERSION_1 = 1` / `MAX_FM3D_BYTES = 131_072` を自己定義して班 2 の編集と完全独立コンパイル可能にする）。

1. `BlockRenderCategory`（`AIR`, `FULL_OPAQUE`, `PRIMITIVE_SHAPE`, `CROSS_QUAD`, `TRANSLUCENT`）、`PrimitiveShape`（`SLAB_BOTTOM`, `SLAB_TOP`, `STAIR`, `FENCE`, `GLASS_PANE`）、`MeshBlockFacing`（`NORTH=0, SOUTH=1, EAST=2, WEST=3, UP=4, DOWN=5`）
2. `ChunkSectionInput`:
   - 16×16×16 セル（計 4,096 セル）の平坦配列：`renderCategory[]`, `primitiveShape[]`, `textureLayerId[]`（WebGL2 `DataArrayTexture` 層番号）, `biomeColorRgb[]`（`0xFFFFFF` 既定、草/葉/水はバイオーム LUT RGB）, `skyLight[]`, `blockLight[]`
   - 隣接 6 面境界 1 列（`neighborOpaque[6][256]`、境界外は `false` または既知不透過）により隣接チャンク境界面カリングを正確に実施。
   - `List<CustomBlockOverlayInput>`（ローカル `0..15` xyz、`facing (0..5)`、`stateByte (0..7)`、`textureSha256`、`resolution (16/32/64)`、`renderLayer`、`lightLevel`）。
3. `GreedySectionMesher`:
   - **不透過フル立方体パス**: 6 方向（`+X, -X, +Y, -Y, +Z, -Z`）の 2D スライスごとに、隣接ブロック（境界 1 列含む）が不透過なら面カリング、露出面の 4 頂点 AO（`0..3`）を計算し、同一 `(textureLayerId, biomeColorRgb, ao0..3)` の連続セルを極大矩形 `(w × h)` に Greedy 結合。WebGL2 `DataArrayTexture` 向けに繰り返し UV `(0..w, 0..h)` と `textureLayerId` を出力。
   - **非立方体 3 区分**: `PRIMITIVE_SHAPE`（ハーフ・階段・柵・板ガラスの簡易クワッドテンプレート）、`CROSS_QUAD`（花・草・松明の対角 2 枚交差クワッド）、`TRANSLUCENT`（水・氷・色付きガラスを不透過面とは別リスト `translucentQuads` へ出力、同種隣接面はカリング）。
   - **ネザー天井カリング＆手動 Y スライス**: `netherCeilingCut=true` 時、各 `(x, z)` 列でセクション上部から連続する不透過天井層をスキップ（または指定 `maxYSlice` 以上をカット）。
   - **`B-233` カスタムブロック 6 面 UV 回転**: `facing (NORTH/SOUTH/EAST/WEST/UP/DOWN)` に応じた 6 面（`+Y, -Y, -Z, +Z, -X, +X`）→ 6 面ストリップ索引 `(0..5)` の決定論的回転マッピングを提供し、全 6 方向を単体テストで検証。
4. `Tile2DBuilder`:
   - 入力：1 チャンク `16×16` 列 × ワールド高度（`minY..maxY`）のブロック色/不透過/空気プローブインターフェース（純 Java 関数型インターフェース、Bukkit 非依存）。
   - **地上モード**: 最高不透過ブロック＋標高差分陰影＋バイオーム色乗算。
   - **ネザー / 洞窟モード**: **`y = 122`（または `min(122, maxY)`）から下方向へ走査し、最初に連続 2 ブロック以上の空気（空洞）を抜けた直下の固体ブロック表面を採用**。空洞が存在しない列は `y = 64` 付近または最下層固体への安全フォールバックを返す。
5. `MapMesh3DCodec`（`FM3D` v1）:
   - 4B マジック `0x464D3344` (`FM3D`) + 1B version `1` + セクション座標 `(chunkX, sectionY, chunkZ)` + `sectionRev` + zlib deflate 圧縮ペイロード（不透過クワッド群・半透明クワッド群・カスタムブロックオーバーレイ群）。
   - ヘッダ込上限 `131_072` B、展開後 Zip Bomb 上限 `1_048_576` B、不正マジック・旧版/未来版・超過サイズ・破損 zlib・トレーリングバイトをすべて `IllegalArgumentException` で拒否。

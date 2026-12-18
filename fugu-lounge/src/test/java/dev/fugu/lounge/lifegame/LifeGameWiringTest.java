package dev.fugu.lounge.lifegame;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.LoungeInstallationManager;
import dev.fugu.lounge.LoungeItems;
import dev.fugu.lounge.LoungeMenuGui;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeProtectionListener;
import dev.fugu.lounge.LoungeTexts;
import dev.fugu.lounge.companion.LoungeCompanionBridge;
import dev.fugu.lounge.companion.LoungeWireSnapshot.StatRow;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.db.LoungeDatabase.StatsRecord;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldsQueryResult;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import dev.fugu.lounge.lifegame.engine.LifeGameEngine;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.BotPersonality;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration wiring tests for B-235 Lane B1-wiring:
 * type/item/protection contracts, DB v2->v3 migration, public purchase lock,
 * 3x2 6-cell placement &amp; 2-table limit &amp; pickup guard, and 9-game mutual exclusion.
 */
class LifeGameWiringTest {

    private static final class RecordingLedger implements Ledger {
        final AtomicInteger sinkChargeCalls = new AtomicInteger();
        final AtomicInteger holdCalls = new AtomicInteger();

        @Override
        public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
            return CompletableFuture.completedFuture(10_000_000L);
        }

        @Override
        public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
            sinkChargeCalls.incrementAndGet();
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
            holdCalls.incrementAndGet();
            return CompletableFuture.completedFuture(Pay.good("hold-" + opId));
        }

        @Override
        public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
            return CompletableFuture.completedFuture(HoldLookup.NOT_FOUND);
        }

        @Override
        public CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
            return CompletableFuture.completedFuture(new OpenHoldsQueryResult.Confirmed(List.of()));
        }
    }

    private static Block stubBlock(World world, int x, int y, int z, Material mat) {
        return (Block) Proxy.newProxyInstance(
                Block.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getWorld" -> world;
                    case "getX" -> x;
                    case "getY" -> y;
                    case "getZ" -> z;
                    case "getType" -> mat;
                    case "isEmpty" -> mat == Material.AIR;
                    case "isPassable" -> mat == Material.AIR;
                    case "isLiquid" -> false;
                    case "equals" -> args != null && args.length == 1 && proxy == args[0];
                    case "hashCode" -> (x * 31 + y) * 31 + z;
                    default -> null;
                });
    }

    private static World stubFloorWorld(String name) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (worldProxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getMinHeight" -> -64;
                    case "getMaxHeight" -> 320;
                    case "getBlockAt" -> {
                        int bx = (int) args[0];
                        int by = (int) args[1];
                        int bz = (int) args[2];
                        Material mat = by <= 63 ? Material.STONE : Material.AIR;
                        yield stubBlock((World) worldProxy, bx, by, bz, mat);
                    }
                    case "playSound" -> null;
                    case "equals" -> args != null && args.length == 1 && worldProxy == args[0];
                    case "hashCode" -> name.hashCode();
                    default -> null;
                });
    }

    private static Player stubPlayer(
            UUID playerId, String name, World world, GameMode gameMode, boolean admin, List<String> messages) {
        PlayerInventory inv = (PlayerInventory) Proxy.newProxyInstance(
                PlayerInventory.class.getClassLoader(),
                new Class<?>[] {PlayerInventory.class},
                (invProxy, method, args) -> switch (method.getName()) {
                    case "firstEmpty" -> 0;
                    default -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == int.class) yield 0;
                        if (rt == boolean.class) yield false;
                        yield null;
                    }
                });
        Location loc = new Location(world, 10.5, 64.0, 20.5);
        loc.setDirection(new Vector(0.0, 0.0, 1.0)); // Facing.SOUTH
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "isDead" -> false;
                    case "getGameMode" -> gameMode;
                    case "hasPermission" -> admin;
                    case "getInventory" -> inv;
                    case "getLocation", "getEyeLocation" -> loc;
                    case "getWorld" -> world;
                    case "sendMessage" -> {
                        if (args != null && args.length > 0 && args[0] instanceof Component c) {
                            messages.add(PlainTextComponentSerializer.plainText().serialize(c));
                        }
                        yield null;
                    }
                    case "equals" -> args != null && args.length == 1 && p == args[0];
                    case "hashCode" -> playerId.hashCode();
                    default -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) yield false;
                        if (rt == int.class) yield 0;
                        if (rt == long.class) yield 0L;
                        if (rt == double.class) yield 0.0;
                        if (rt == float.class) yield 0.0f;
                        yield null;
                    }
                });
    }

    @Test
    void parsesTypeItemsProtectionAndUiContracts() {
        for (String alias : List.of("LIFE", "LIFEGAME", "LIFE_GAME", "LIFE_GAME_TABLE", "FUGULIFE", "lifegame")) {
            assertEquals(LoungeType.LIFE_GAME_TABLE, LoungeType.parse(alias), "alias=" + alias);
        }
        assertEquals("life_game_table", LoungeType.LIFE_GAME_TABLE.key());
        assertEquals("life_game_table", LoungeItems.itemToken(LoungeType.LIFE_GAME_TABLE));
        assertEquals("lifegame_table_item", LoungeItems.itemModelId(LoungeType.LIFE_GAME_TABLE));
        assertEquals(Material.POLISHED_BLACKSTONE_SLAB, LoungeItems.baseMaterial(LoungeType.LIFE_GAME_TABLE));
        assertEquals(LoungeType.LIFE_GAME_TABLE, LoungeItems.parsePlaceToken("life_game_table").orElseThrow());
        assertEquals(LoungeType.LIFE_GAME_TABLE, LoungeItems.parsePlaceToken("lifegame").orElseThrow());

        // isLoungeItem null-safe + token protection checks
        assertFalse(LoungeItems.isLoungeItem(null));
        assertTrue(LoungeItems.isLoungeItemToken("life_game_table"));
        assertTrue(LoungeItems.isLoungeItemToken("lifegame"));
        assertTrue(LoungeProtectionListener.shouldBlockCraft(false, LoungeItems.isLoungeItemToken("life_game_table")));
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceBurn(LoungeItems.isLoungeItemToken("life_game_table")));
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceClick(
                true, true, false, false, LoungeItems.isLoungeItemToken("life_game_table"), false, false));
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceDrag(
                true, true, LoungeItems.isLoungeItemToken("life_game_table")));
        assertTrue(LoungeProtectionListener.shouldBlockInventoryMove(
                LoungeItems.isLoungeItemToken("life_game_table")));
        assertTrue(LoungeProtectionListener.shouldBlockOffHandInteract(
                EquipmentSlot.OFF_HAND, LoungeItems.isLoungeItemToken("life_game_table")));
        assertFalse(LoungeProtectionListener.shouldBlockOffHandInteract(
                EquipmentSlot.HAND, LoungeItems.isLoungeItemToken("life_game_table")));

        assertEquals(LoungeTexts.GUI_TITLE_COLOR, LoungeMenuGui.lifeGameMenuTitle().color());
    }

    @Test
    void migratesV2DatabaseToV3AndRoundTripsLifeGameStats(@TempDir Path tempDir) throws Exception {
        Path legacyV2 = tempDir.resolve("legacy-v2.db");
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID carol = UUID.randomUUID();

        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + legacyV2);
                Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE lounge_installations(id TEXT PRIMARY KEY, type TEXT NOT NULL, owner_uuid TEXT NOT NULL, world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, facing TEXT NOT NULL, felt_theme TEXT NOT NULL, lamp_enabled INTEGER NOT NULL, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE lounge_stats(player_uuid TEXT PRIMARY KEY, player_name TEXT NOT NULL, billiards_games INTEGER NOT NULL DEFAULT 0, billiards_wins INTEGER NOT NULL DEFAULT 0, billiards_8ball_wins INTEGER NOT NULL DEFAULT 0, billiards_9ball_wins INTEGER NOT NULL DEFAULT 0, billiards_runouts INTEGER NOT NULL DEFAULT 0, darts_games INTEGER NOT NULL DEFAULT 0, darts_wins INTEGER NOT NULL DEFAULT 0, darts_best_countup INTEGER NOT NULL DEFAULT 0, darts_180_count INTEGER NOT NULL DEFAULT 0, darts_bulls_count INTEGER NOT NULL DEFAULT 0, wager_net_minor INTEGER NOT NULL DEFAULT 0, updated_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE lounge_pending_ops(op_id TEXT PRIMARY KEY, kind TEXT NOT NULL, player_uuid TEXT NOT NULL, opponent_uuid TEXT NOT NULL, amount_minor INTEGER NOT NULL, hold_op_id TEXT NOT NULL, payload TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, next_retry_ms INTEGER NOT NULL, created_at_ms INTEGER NOT NULL)");
            st.execute("INSERT INTO lounge_stats(player_uuid, player_name, billiards_games, billiards_wins, updated_at_ms) VALUES ('" + alice + "', 'Alice', 5, 3, 1000)");
            st.execute("PRAGMA user_version = 2");
        }

        try (LoungeDatabase db = new LoungeDatabase(legacyV2, 0)) {
            assertTrue(db.integrityCheck());
            StatsRecord migrated = db.getStats(alice).orElseThrow();
            assertEquals(3, migrated.billiardsWins());
            assertEquals(0, migrated.lifegameGames());
            assertEquals(0, migrated.lifegameWins());
            assertEquals(0L, migrated.lifegameBestAsset());

            db.recordLifeGameResult(alice, "Alice", true, 250_000L, 2_000L);
            db.recordLifeGameResultAsync(bob, "Bob", true, 400_000L, 50_000L, 2_500L).join();
            db.recordLifeGameResult(carol, "Carol", false, 180_000L, 3_000L);

            StatsRecord aliceAfter = db.getStats(alice).orElseThrow();
            assertEquals(1, aliceAfter.lifegameGames());
            assertEquals(1, aliceAfter.lifegameWins());
            assertEquals(250_000L, aliceAfter.lifegameBestAsset());

            List<StatsRecord> top = db.topLifeGamePlayers(5);
            assertEquals(3, top.size());
            assertEquals("Bob", top.get(0).playerName());
            assertEquals("Alice", top.get(1).playerName());
            assertEquals("Carol", top.get(2).playerName());

            List<StatRow> statRows = LoungeCompanionBridge.buildStatRows(db.getStats(bob).orElseThrow());
            assertTrue(statRows.stream().anyMatch(r -> r.label().contains("フグ人生ゲーム") && r.value().contains("1勝 / 1戦")));
        }

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + legacyV2);
                Statement st = conn.createStatement()) {
            try (ResultSet rs = st.executeQuery("PRAGMA user_version")) {
                assertTrue(rs.next());
                assertEquals(LoungeDatabase.SCHEMA_VERSION, rs.getInt(1));
                assertEquals(3, rs.getInt(1));
            }
            try (ResultSet rs = st.executeQuery("SELECT name FROM sqlite_master WHERE type='index' AND name='lounge_stats_lifegame'")) {
                assertTrue(rs.next(), "lounge_stats_lifegame index must exist after v2->v3 migration");
            }
        }
    }

    @Test
    void rejectsPublicPurchaseWhenLockedWithZeroChargesAndZeroClaims(@TempDir Path tempDir) throws Exception {
        // B-238: the new-install default is now public (true in both template and code);
        // an explicitly configured false is still respected and locks the life-game table.
        LoungeConfig defaults = LoungeConfig.defaults();
        assertTrue(defaults.lifeGamePublicPurchaseEnabled());
        assertTrue(LoungeInstallationManager.isPublicPurchaseAllowed(defaults, LoungeType.LIFE_GAME_TABLE));
        assertTrue(LoungeInstallationManager.isPublicPurchaseAllowed(defaults, LoungeType.ROULETTE_TABLE));
        assertEquals(20_000L * LoungeConfig.MINOR_PER_COIN, defaults.priceFor(LoungeType.LIFE_GAME_TABLE));
        assertEquals(2, defaults.limitFor(LoungeType.LIFE_GAME_TABLE));

        YamlConfiguration enabledYaml = new YamlConfiguration();
        enabledYaml.set("lifegame.public-purchase-enabled", true);
        LoungeConfig enabledCfg = LoungeConfig.from(enabledYaml);
        assertTrue(enabledCfg.lifeGamePublicPurchaseEnabled());
        assertTrue(LoungeInstallationManager.isPublicPurchaseAllowed(enabledCfg, LoungeType.LIFE_GAME_TABLE));

        YamlConfiguration lockedYaml = new YamlConfiguration();
        lockedYaml.set("lifegame.public-purchase-enabled", false);
        LoungeConfig lockedCfg = LoungeConfig.from(lockedYaml);
        assertFalse(lockedCfg.lifeGamePublicPurchaseEnabled());
        assertFalse(LoungeInstallationManager.isPublicPurchaseAllowed(lockedCfg, LoungeType.LIFE_GAME_TABLE));
        assertTrue(LoungeInstallationManager.isPublicPurchaseAllowed(lockedCfg, LoungeType.ROULETTE_TABLE));

        RecordingLedger ledger = new RecordingLedger();
        World world = stubFloorWorld("world");
        UUID buyerId = UUID.randomUUID();
        List<String> msgs = new ArrayList<>();
        Player buyer = stubPlayer(buyerId, "Buyer", world, GameMode.SURVIVAL, false, msgs);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("purchase-lock.db"), 0)) {
            db.completeStartupRecovery();
            LoungeInstallationManager mgr = LoungeInstallationManager.createForTest(lockedCfg, db, ledger);
            mgr.requestEquipmentQuote(buyer, LoungeType.LIFE_GAME_TABLE);

            assertEquals(0, ledger.sinkChargeCalls.get());
            assertEquals(0, ledger.holdCalls.get());
            assertTrue(db.listClaimsByPlayer(buyerId).isEmpty());
            assertTrue(msgs.stream().anyMatch(m -> m.contains("建築士トビ")), "expected lock message: " + msgs);
        }
    }

    @Test
    void enforces3x2OccupancyTwoTableLimitAndActiveMatchPickupRefusal(@TempDir Path tempDir) throws Exception {
        LoungeConfig cfg = LoungeConfig.defaults();
        RecordingLedger ledger = new RecordingLedger();
        World world = stubFloorWorld("world");
        UUID ownerId = UUID.randomUUID();
        List<String> msgs = new ArrayList<>();
        Player owner = stubPlayer(ownerId, "Owner", world, GameMode.CREATIVE, false, msgs);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("install-wiring.db"), 0)) {
            db.completeStartupRecovery();
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            LifeGameManager lifeMgr = new LifeGameManager(
                    null, cfg, escrow, reg, null, new Random(7L), () -> LifeGameEngine.seededRandom(7L));
            LoungeInstallationManager installMgr = LoungeInstallationManager.createForTest(cfg, db, ledger);
            installMgr.setParticipationRegistry(reg);
            installMgr.setLifeGameManager(lifeMgr);

            // Place table 1 at (10, 63, 20)
            assertTrue(installMgr.place(owner, LoungeType.LIFE_GAME_TABLE, stubBlock(world, 10, 63, 20, Material.STONE), BlockFace.UP));
            assertEquals(1, installMgr.countByOwnerAndType(ownerId, LoungeType.LIFE_GAME_TABLE));

            InstallationRecord rec1 = installMgr.listByOwner(ownerId).get(0);
            List<BlockPos> expected3x2 = LoungeGeometry.billiardSupportFloor(rec1.origin(), rec1.facing());
            assertEquals(6, expected3x2.size());
            List<BlockPos> indexed = LoungeInstallationManager.indexedBlockPositions(
                    LoungeType.LIFE_GAME_TABLE, rec1.origin(), rec1.facing());
            assertEquals(18, indexed.size());
            assertEquals(18, new HashSet<>(indexed).size());
            for (BlockPos floorPos : expected3x2) {
                assertTrue(installMgr.isProtectedBlock(stubBlock(world, floorPos.x(), floorPos.y(), floorPos.z(), Material.STONE)));
            }
            for (BlockPos airPos : LoungeGeometry.billiardBodyAir(rec1.origin(), rec1.facing())) {
                assertTrue(installMgr.isProtectedBlock(stubBlock(world, airPos.x(), airPos.y(), airPos.z(), Material.AIR)));
            }

            // Overlapping 3x2 placement on same footprint must fail
            assertFalse(installMgr.place(owner, LoungeType.LIFE_GAME_TABLE, stubBlock(world, 10, 63, 20, Material.STONE), BlockFace.UP));

            // Place table 2 at (20, 63, 20) -> succeeds (limit 2)
            assertTrue(installMgr.place(owner, LoungeType.LIFE_GAME_TABLE, stubBlock(world, 20, 63, 20, Material.STONE), BlockFace.UP));
            assertEquals(2, installMgr.countByOwnerAndType(ownerId, LoungeType.LIFE_GAME_TABLE));

            // 3rd table for same non-admin player must be refused
            assertFalse(installMgr.place(owner, LoungeType.LIFE_GAME_TABLE, stubBlock(world, 30, 63, 20, Material.STONE), BlockFace.UP));
            assertEquals(2, installMgr.countByOwnerAndType(ownerId, LoungeType.LIFE_GAME_TABLE));

            // Join seat on table 1 -> active match/lobby blocks pickup
            assertTrue(lifeMgr.joinSeat(owner, rec1, 0).ok());
            assertTrue(lifeMgr.hasActiveMatch(rec1.id()));
            assertFalse(installMgr.pickup(owner, rec1.id(), false), "pickup must be refused while seated");
            assertTrue(installMgr.get(rec1.id()).isPresent());

            // Start solo+bot match -> admin forceUnseatNonLockedPlayers must also refuse during active PLAYING
            assertTrue(lifeMgr.addBot(ownerId, rec1.id(), BotPersonality.STEADY.ordinal(), 1_000L).ok());
            assertTrue(lifeMgr.toggleReady(ownerId, rec1.id(), 1_000L).ok());
            assertTrue(lifeMgr.startMatch(ownerId, rec1.id(), -1L, 2_000L).ok());
            assertFalse(lifeMgr.forceUnseatNonLockedPlayers(rec1.id()));
            assertFalse(installMgr.pickup(owner, rec1.id(), true));
        }
    }

    @Test
    void enforcesMutualExclusionAcrossAllNineGameKinds(@TempDir Path tempDir) throws Exception {
        LoungeConfig cfg = LoungeConfig.defaults();
        RecordingLedger ledger = new RecordingLedger();
        UUID ownerId = UUID.randomUUID();
        InstallationRecord lifeRec = new InstallationRecord(
                "lg-ex-1", LoungeType.LIFE_GAME_TABLE, ownerId, "world", 10, 64, 20,
                Facing.SOUTH, dev.fugu.lounge.core.FeltTheme.GREEN, true, 1_000L, 1_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("mutex.db"), 0)) {
            db.completeStartupRecovery();
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            LifeGameManager lifeMgr = new LifeGameManager(
                    null, cfg, escrow, reg, null, new Random(13L), () -> LifeGameEngine.seededRandom(13L));

            // 1. Seated in LIFE_GAME blocks all 8 other game kinds
            UUID playerA = UUID.randomUUID();
            assertTrue(lifeMgr.joinSeat(playerA, "PlayerA", lifeRec, 0, 1_000L).ok());
            for (GameKind other : GameKind.values()) {
                if (other == GameKind.LIFE_GAME) {
                    continue;
                }
                assertTrue(reg.tryReserveLobbySeat(playerA, other, "other-" + other.name(), 2_000L).isEmpty(),
                        "LIFE_GAME reservation must block " + other);
            }

            // 2. Seated in any of the 8 other game kinds blocks LIFE_GAME joinSeat
            for (GameKind other : GameKind.values()) {
                if (other == GameKind.LIFE_GAME) {
                    continue;
                }
                UUID playerB = UUID.randomUUID();
                assertTrue(reg.tryReserveLobbySeat(playerB, other, "inst-" + other.name(), 3_000L).isPresent());
                var res = lifeMgr.joinSeat(playerB, "PlayerB", lifeRec, -1, 3_500L);
                assertFalse(res.ok(), "existing " + other + " reservation must block LIFE_GAME join");
                assertEquals("OTHER_MATCH", res.eventKind());
            }
        }
    }
}

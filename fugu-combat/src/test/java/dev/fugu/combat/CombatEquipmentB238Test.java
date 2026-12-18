package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class CombatEquipmentB238Test {

    private static CombatConfig config(boolean enabled, long priceCoins) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("dummy.enabled", enabled);
        yaml.set("dummy.price-coins", priceCoins);
        return new CombatConfig(yaml);
    }

    @Test
    void dummyConfigDefaultsAndGates() {
        CombatConfig defaults = new CombatConfig(new YamlConfiguration());
        assertTrue(defaults.dummyEnabled());
        assertEquals(500L, defaults.dummyPriceCoins());
        assertEquals(50_000L, defaults.dummyPriceMinor());
        assertTrue(defaults.dummyPurchaseEnabled());

        assertFalse(config(false, 500L).dummyPurchaseEnabled());
        assertFalse(config(true, 0L).dummyPurchaseEnabled());
        assertEquals(0L, config(true, 0L).dummyPriceMinor());
        assertFalse(config(true, -5L).dummyPurchaseEnabled());
        // Above the common 1_000_000_000 minor ceiling -> ineligible.
        assertFalse(config(true, 20_000_000L).dummyPurchaseEnabled());
        assertEquals(123_400L, config(true, 1234L).dummyPriceMinor());
    }

    @Test
    void catalogIsSingleDummyOfferAtConfiguredPrice() {
        CombatEquipmentProvider provider =
                new CombatEquipmentProvider(null, config(true, 500L), null, null);
        List<TraderEquipmentProvider.EquipmentOffer> offers = provider.catalogOffers();
        assertEquals(1, offers.size());
        var offer = offers.get(0);
        assertEquals("EQ:fugu-combat:training_dummy", offer.stableKey());
        assertEquals("weapons", offer.traderId());
        assertEquals("fugu-combat", offer.providerId());
        assertEquals(50_000L, offer.priceMinor());
        assertEquals("minecraft:armor_stand", offer.materialKey());
        assertEquals(null, offer.itemModelOrNull());
        assertEquals(1, offer.bundleAmount());
        assertEquals(1, offer.maxOrderQty());
        assertFalse(offer.instrumentOptionRequired());

        assertTrue(new CombatEquipmentProvider(null, config(false, 500L), null, null).catalogOffers().isEmpty());
        assertTrue(
                CombatEquipmentProvider.catalogOffersFor(true, 0L).isEmpty());
        assertEquals(2, CombatEquipmentProvider.MAX_DUMMIES_PER_PLAYER);
        assertEquals(2, TrainingDummyPlacementStore.MAX_DUMMIES_PER_PLAYER);
        assertEquals(2, TrainingDummyService.MAX_DUMMIES_PER_PLAYER);
    }

    @Test
    void eligibilityRejectsNonEmptyOptionAndDisabledSales() {
        UUID player = UUID.randomUUID();
        CombatEquipmentProvider provider =
                new CombatEquipmentProvider(null, config(true, 500L), null, null);
        assertTrue(
                provider.checkEligibility(
                                new TraderEquipmentProvider.EligibilityRequest(
                                        player, "fugu-combat", "EQ:fugu-combat:training_dummy", "", "combat"))
                        .eligible());
        var badOption =
                provider.checkEligibility(
                        new TraderEquipmentProvider.EligibilityRequest(
                                player, "fugu-combat", "EQ:fugu-combat:training_dummy", "FUGU", "combat"));
        assertFalse(badOption.eligible());
        assertEquals(EquipmentRejectReason.OPTION_ARG_MISMATCH, badOption.rejectReasonOrNull());

        var disabled =
                new CombatEquipmentProvider(null, config(false, 500L), null, null)
                        .checkEligibility(
                                new TraderEquipmentProvider.EligibilityRequest(
                                        player,
                                        "fugu-combat",
                                        "EQ:fugu-combat:training_dummy",
                                        "",
                                        "combat"));
        assertFalse(disabled.eligible());
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, disabled.rejectReasonOrNull());

        var unknownKey =
                provider.checkEligibility(
                        new TraderEquipmentProvider.EligibilityRequest(
                                player, "fugu-combat", "EQ:fugu-combat:unknown_dummy", "", "combat"));
        assertFalse(unknownKey.eligible());
        assertEquals(EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, unknownKey.rejectReasonOrNull());
    }

    @Test
    void combatAdminGateAllowsOnlyConsoleOrExplicitPermission() {
        // Gate-3 P2 (design §2.2): the old `!(sender instanceof Player)` gatelet every
        // non-player sender through; now only ConsoleCommandSender or holders of
        // fugu.combat.admin pass, whatever their sender type.
        assertTrue(CombatCommand.isCombatAdminAllowed(senderProxy(ConsoleCommandSender.class, false)));
        assertTrue(CombatCommand.isCombatAdminAllowed(senderProxy(CommandSender.class, true)));
        assertFalse(CombatCommand.isCombatAdminAllowed(senderProxy(CommandSender.class, false)));
        assertTrue(CombatCommand.isCombatAdminAllowed(senderProxy(Player.class, true)));
        assertFalse(CombatCommand.isCombatAdminAllowed(senderProxy(Player.class, false)));
    }

    @Test
    void grantAdminDummyRejectsSecondCallWhileFirstInFlightAndAllowsThirdAfterCompletion()
            throws Exception {
        UUID targetId = UUID.randomUUID();
        AtomicInteger ownershipCalls = new AtomicInteger();
        AtomicInteger giveCount = new AtomicInteger();
        CompletableFuture<Boolean> firstOwnership = new CompletableFuture<>();
        List<String> senderMessages = Collections.synchronizedList(new ArrayList<>());

        PlayerInventory inventory =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                PlayerInventory.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "firstEmpty" -> 0;
                                            case "equals" -> proxy == args[0];
                                            case "hashCode" -> System.identityHashCode(proxy);
                                            case "toString" -> "GrantTestInventory";
                                            default -> null;
                                        });
        Player target =
                (Player)
                        Proxy.newProxyInstance(
                                Player.class.getClassLoader(),
                                new Class<?>[] {Player.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getUniqueId" -> targetId;
                                            case "isOnline" -> true;
                                            case "getName" -> "TestTarget";
                                            case "getInventory" -> inventory;
                                            case "equals" -> proxy == args[0];
                                            case "hashCode" -> targetId.hashCode();
                                            case "toString" -> "TestTargetPlayer";
                                            default -> null;
                                        });
        CommandSender sender = stubCapturingSender(senderMessages);

        CombatEquipmentProvider provider =
                new CombatEquipmentProvider(
                        null, config(true, 500L), new TrainingDummyService(null), null);
        provider.setAdminDummyOwnershipCheckForTest(
                player ->
                        ownershipCalls.incrementAndGet() == 1
                                ? firstOwnership
                                : CompletableFuture.completedFuture(true));
        provider.setAdminDummyGiveForTest(
                (s, p) -> {
                    giveCount.incrementAndGet();
                    return true;
                });

        // 1st call stays in-flight until the ownership future completes.
        provider.grantAdminDummyIfWithinLimit(sender, target);
        assertEquals(1, ownershipCalls.get());
        assertEquals(0, giveCount.get());

        // 2nd call fails fast on the in-flight guard: no ownership check, no give.
        provider.grantAdminDummyIfWithinLimit(sender, target);
        assertEquals(1, ownershipCalls.get());
        assertEquals(0, giveCount.get());
        assertEquals(
                1L,
                senderMessages.stream()
                        .filter("§e訓練かかしの配布処理が進行中です。完了をお待ちください"::equals)
                        .count());

        // Completing the 1st check grants exactly once and releases the guard.
        firstOwnership.complete(true);
        awaitGiveCount(giveCount, 1);
        assertEquals(1, giveCount.get());

        // 3rd call after completion is accepted again (guard released in finally).
        provider.grantAdminDummyIfWithinLimit(sender, target);
        awaitGiveCount(giveCount, 2);
        assertEquals(2, ownershipCalls.get());
        assertEquals(
                1L,
                senderMessages.stream()
                        .filter("§e訓練かかしの配布処理が進行中です。完了をお待ちください"::equals)
                        .count());
    }

    private static CommandSender stubCapturingSender(List<String> messages) {
        return (CommandSender)
                Proxy.newProxyInstance(
                        CommandSender.class.getClassLoader(),
                        new Class<?>[] {CommandSender.class},
                        (proxy, method, args) -> {
                            if ("sendMessage".equals(method.getName())
                                    && args != null
                                    && args.length == 1
                                    && args[0] instanceof String s) {
                                messages.add(s);
                                return null;
                            }
                            return switch (method.getName()) {
                                case "getName" -> "test-admin";
                                case "equals" -> proxy == args[0];
                                case "hashCode" -> System.identityHashCode(proxy);
                                case "toString" -> "capturing-sender";
                                default -> null;
                            };
                        });
    }

    private static void awaitGiveCount(AtomicInteger giveCount, int expected)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (giveCount.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(10L);
        }
    }

    private static CommandSender senderProxy(Class<?> iface, boolean adminPermission) {
        return (CommandSender)
                Proxy.newProxyInstance(
                        iface.getClassLoader(),
                        new Class<?>[] {iface},
                        (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "hasPermission" -> adminPermission;
                                case "getName" -> "test-sender";
                                case "equals" -> args != null && args.length == 1 && proxy == args[0];
                                case "hashCode" -> System.identityHashCode(proxy);
                                case "toString" -> "sender-proxy";
                                default -> throw new UnsupportedOperationException(method.getName());
                            };
                        });
    }

    @Test
    void pendingResolutionDecisionTableIsFailClosedOnAmbiguity() {
        // PLACING: entity only -> ACTIVE; inventory only -> delete; both/neither -> HOLD.
        assertEquals(
                TrainingDummyService.PendingResolution.ACTIVATE,
                TrainingDummyService.decidePendingResolution("PLACING", true, false));
        assertEquals(
                TrainingDummyService.PendingResolution.DELETE_PLACING,
                TrainingDummyService.decidePendingResolution("PLACING", false, true));
        assertEquals(
                TrainingDummyService.PendingResolution.HOLD,
                TrainingDummyService.decidePendingResolution("PLACING", true, true));
        assertEquals(
                TrainingDummyService.PendingResolution.HOLD,
                TrainingDummyService.decidePendingResolution("PLACING", false, false));
        // REMOVING: inventory only -> complete; entity only -> restore; both/neither -> HOLD.
        assertEquals(
                TrainingDummyService.PendingResolution.COMPLETE_REMOVING,
                TrainingDummyService.decidePendingResolution("REMOVING", false, true));
        assertEquals(
                TrainingDummyService.PendingResolution.RESTORE_ACTIVE,
                TrainingDummyService.decidePendingResolution("REMOVING", true, false));
        assertEquals(
                TrainingDummyService.PendingResolution.HOLD,
                TrainingDummyService.decidePendingResolution("REMOVING", true, true));
        assertEquals(
                TrainingDummyService.PendingResolution.HOLD,
                TrainingDummyService.decidePendingResolution("REMOVING", false, false));
        assertEquals(
                TrainingDummyService.PendingResolution.HOLD,
                TrainingDummyService.decidePendingResolution("ACTIVE", true, false));
    }

    @Test
    void regionHeaderChunkEnumerationIsPureAndExact() {
        byte[] header = new byte[4096];
        // chunk index 0 -> (regionX*32+0, regionZ*32+0); index 33 -> (+1,+1); index 1023 -> (+31,+31)
        markChunk(header, 0);
        markChunk(header, 33);
        markChunk(header, 1023);
        List<int[]> coords = TrainingDummyService.chunkCoordsFromRegionHeader(header, -1, 2);
        assertEquals(3, coords.size());
        assertEquals(-32, coords.get(0)[0]);
        assertEquals(64, coords.get(0)[1]);
        assertEquals(-31, coords.get(1)[0]);
        assertEquals(65, coords.get(1)[1]);
        assertEquals(-1, coords.get(2)[0]);
        assertEquals(95, coords.get(2)[1]);

        assertTrue(TrainingDummyService.chunkCoordsFromRegionHeader(new byte[0], 0, 0).isEmpty());
        assertTrue(TrainingDummyService.chunkCoordsFromRegionHeader(null, 0, 0).isEmpty());

        int[] parsed = TrainingDummyService.parseRegionFileCoords("r.-2.3.mca");
        assertEquals(-2, parsed[0]);
        assertEquals(3, parsed[1]);
        assertEquals(null, TrainingDummyService.parseRegionFileCoords("foo.mca"));
        assertEquals(null, TrainingDummyService.parseRegionFileCoords(null));

        long packed = TrainingDummyService.packChunkKey(-32, 64);
        assertEquals(-32, (int) (packed >> 32));
        assertEquals(64, (int) packed);
    }

    // ----- entities-MCA disk proof (design §2.1) -----

    private static void writeNbtName(DataOutputStream out, String name) throws IOException {
        byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
        out.writeShort(bytes.length);
        out.write(bytes);
    }

    private static byte[] buildChunkNbt(UUID entityUuid, boolean useMostLeast) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeByte(10);
        out.writeShort(0);
        out.writeByte(9);
        writeNbtName(out, "Entities");
        out.writeByte(10);
        out.writeInt(entityUuid == null ? 0 : 1);
        if (entityUuid != null) {
            out.writeByte(8);
            writeNbtName(out, "id");
            byte[] id = "minecraft:armor_stand".getBytes(StandardCharsets.UTF_8);
            out.writeShort(id.length);
            out.write(id);
            out.writeByte(3);
            writeNbtName(out, "Health");
            out.writeInt(1024);
            if (useMostLeast) {
                out.writeByte(4);
                writeNbtName(out, "UUIDMost");
                out.writeLong(entityUuid.getMostSignificantBits());
                out.writeByte(4);
                writeNbtName(out, "UUIDLeast");
                out.writeLong(entityUuid.getLeastSignificantBits());
            } else {
                out.writeByte(11);
                writeNbtName(out, "UUID");
                out.writeInt(4);
                out.writeInt((int) (entityUuid.getMostSignificantBits() >> 32));
                out.writeInt((int) entityUuid.getMostSignificantBits());
                out.writeInt((int) (entityUuid.getLeastSignificantBits() >> 32));
                out.writeInt((int) entityUuid.getLeastSignificantBits());
            }
            out.writeByte(0);
        }
        out.writeByte(0);
        out.flush();
        return baos.toByteArray();
    }

    private static byte[] buildEntitiesMca(
            int chunkX, int chunkZ, UUID entityUuid, boolean useMostLeast, int compression)
            throws IOException {
        byte[] nbt = buildChunkNbt(entityUuid, useMostLeast);
        ByteArrayOutputStream compressedOut = new ByteArrayOutputStream();
        OutputStream compressor =
                switch (compression) {
                    case 1 -> new GZIPOutputStream(compressedOut);
                    case 2 -> new DeflaterOutputStream(compressedOut);
                    default -> compressedOut;
                };
        compressor.write(nbt);
        compressor.close();
        byte[] compressed = compressedOut.toByteArray();

        int payloadLength = 1 + compressed.length;
        int sectorCount = Math.max(1, (4 + payloadLength + 4095) / 4096);
        byte[] mca = new byte[8192 + sectorCount * 4096];
        int index = (chunkX & 31) + (chunkZ & 31) * 32;
        int location = (2 << 8) | sectorCount;
        mca[index * 4] = (byte) (location >>> 24);
        mca[index * 4 + 1] = (byte) (location >>> 16);
        mca[index * 4 + 2] = (byte) (location >>> 8);
        mca[index * 4 + 3] = (byte) location;
        ByteArrayOutputStream chunkBytes = new ByteArrayOutputStream();
        DataOutputStream chunkOut = new DataOutputStream(chunkBytes);
        chunkOut.writeInt(payloadLength);
        chunkOut.writeByte(compression);
        chunkOut.write(compressed);
        chunkOut.flush();
        byte[] sector = chunkBytes.toByteArray();
        System.arraycopy(sector, 0, mca, 8192, sector.length);
        return mca;
    }

    @Test
    void entitiesMcaVerifierReadsRealGzipIntArrayAndZlibMostLeastChunks() throws Exception {
        UUID target = UUID.randomUUID();
        byte[] gzipMca = buildEntitiesMca(3, -2, target, false, 1);
        assertEquals(
                TrainingDummyService.EntityDiskPresence.PRESENT,
                TrainingDummyService.mcaBytesPresence(gzipMca, 3, -2, target));
        assertEquals(
                TrainingDummyService.EntityDiskPresence.ABSENT,
                TrainingDummyService.mcaBytesPresence(gzipMca, 3, -2, UUID.randomUUID()));
        assertEquals(
                TrainingDummyService.EntityDiskPresence.ABSENT,
                TrainingDummyService.mcaBytesPresence(gzipMca, 4, -2, target));

        byte[] zlibMca = buildEntitiesMca(0, 0, target, true, 2);
        assertEquals(
                TrainingDummyService.EntityDiskPresence.PRESENT,
                TrainingDummyService.mcaBytesPresence(zlibMca, 0, 0, target));

        byte[] rawMca = buildEntitiesMca(1, 1, target, false, 3);
        assertEquals(
                TrainingDummyService.EntityDiskPresence.PRESENT,
                TrainingDummyService.mcaBytesPresence(rawMca, 1, 1, target));
        assertTrue(
                TrainingDummyService.nbtBytesContainEntityUuid(buildChunkNbt(target, false), target));
        assertEquals(
                TrainingDummyService.EntityDiskPresence.UNKNOWN,
                TrainingDummyService.mcaBytesPresence(new byte[] {1, 2, 3}, 0, 0, target));
    }

    @Test
    void entitiesMcaVerifierReadsFromDiskWorldFolder(@TempDir Path worldFolder) throws Exception {
        UUID target = UUID.randomUUID();
        Path entitiesDir = worldFolder.resolve("entities");
        Files.createDirectories(entitiesDir);
        Files.write(entitiesDir.resolve("r.0.-1.mca"), buildEntitiesMca(3, -2, target, false, 1));
        assertEquals(
                TrainingDummyService.EntityDiskPresence.PRESENT,
                TrainingDummyService.verifyEntityInMcaOnDisk(worldFolder, 3, -2, target));
        assertEquals(
                TrainingDummyService.EntityDiskPresence.ABSENT,
                TrainingDummyService.verifyEntityInMcaOnDisk(worldFolder, 3, -2, UUID.randomUUID()));
        assertEquals(
                TrainingDummyService.EntityDiskPresence.ABSENT,
                TrainingDummyService.verifyEntityInMcaOnDisk(worldFolder, 40, 40, target));

        // Unreadable chunk payload (unknown compression type) is UNKNOWN (fail-closed), never ABSENT.
        byte[] corrupt = buildEntitiesMca(3, -2, target, false, 1);
        corrupt[8192 + 4] = 99;
        Files.write(entitiesDir.resolve("r.0.-1.mca"), corrupt);
        assertEquals(
                TrainingDummyService.EntityDiskPresence.UNKNOWN,
                TrainingDummyService.verifyEntityInMcaOnDisk(worldFolder, 3, -2, target));
    }

    private static byte[] buildMcaWithCompressedPayload(
            int chunkX, int chunkZ, int compression, byte[] compressed) throws IOException {
        int payloadLength = 1 + compressed.length;
        int sectorCount = Math.max(1, (4 + payloadLength + 4095) / 4096);
        byte[] mca = new byte[8192 + sectorCount * 4096];
        int index = (chunkX & 31) + (chunkZ & 31) * 32;
        int location = (2 << 8) | sectorCount;
        mca[index * 4] = (byte) (location >>> 24);
        mca[index * 4 + 1] = (byte) (location >>> 16);
        mca[index * 4 + 2] = (byte) (location >>> 8);
        mca[index * 4 + 3] = (byte) location;
        ByteArrayOutputStream chunkBytes = new ByteArrayOutputStream();
        DataOutputStream chunkOut = new DataOutputStream(chunkBytes);
        chunkOut.writeInt(payloadLength);
        chunkOut.writeByte(compression);
        chunkOut.write(compressed);
        chunkOut.flush();
        byte[] sector = chunkBytes.toByteArray();
        System.arraycopy(sector, 0, mca, 8192, sector.length);
        return mca;
    }

    @Test
    void oversizedRegionFileAndDecompressedChunkAreUnknown() throws Exception {
        UUID target = UUID.randomUUID();

        // Decompressed-size cap: a gzip payload expanding past 16 MiB is UNKNOWN, never proof.
        ByteArrayOutputStream gzipOut = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(gzipOut)) {
            gzip.write(new byte[TrainingDummyService.MAX_DECOMPRESSED_CHUNK_BYTES + 1]);
        }
        byte[] bombMca = buildMcaWithCompressedPayload(0, 0, 1, gzipOut.toByteArray());
        assertEquals(
                TrainingDummyService.EntityDiskPresence.UNKNOWN,
                TrainingDummyService.mcaBytesPresence(bombMca, 0, 0, target));

        // Uncompressed payload past the cap is likewise UNKNOWN before any NBT parse.
        byte[] rawOversized =
                buildMcaWithCompressedPayload(
                        0, 0, 3, new byte[TrainingDummyService.MAX_DECOMPRESSED_CHUNK_BYTES + 1]);
        assertEquals(
                TrainingDummyService.EntityDiskPresence.UNKNOWN,
                TrainingDummyService.mcaBytesPresence(rawOversized, 0, 0, target));
    }

    @Test
    void oversizedRegionFileOnDiskIsUnknown(@TempDir Path worldFolder) throws Exception {
        UUID target = UUID.randomUUID();
        Path entitiesDir = worldFolder.resolve("entities");
        Files.createDirectories(entitiesDir);
        Path region = entitiesDir.resolve("r.0.0.mca");
        Files.write(region, buildEntitiesMca(0, 0, target, false, 1));
        // Grow the (otherwise valid) region file past the 64 MiB ceiling: UNKNOWN, not PRESENT.
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(region.toFile(), "rw")) {
            raf.setLength(TrainingDummyService.MAX_ENTITY_REGION_BYTES + 1L);
        }
        assertEquals(
                TrainingDummyService.EntityDiskPresence.UNKNOWN,
                TrainingDummyService.verifyEntityInMcaOnDisk(worldFolder, 0, 0, target));
    }

    @Test
    void placementActivationHoldsWhenMcaAbsentOrUnreadable() {
        UUID target = UUID.randomUUID();
        TrainingDummyService.EntityMcaPresenceVerifier absent =
                (folder, cx, cz, id) -> TrainingDummyService.EntityDiskPresence.ABSENT;
        TrainingDummyService.EntityMcaPresenceVerifier unreadable =
                (folder, cx, cz, id) -> {
                    throw new IllegalStateException("boom");
                };
        // .dat ABSENT alone is not enough: disk ABSENT/UNKNOWN keeps PLACING held.
        assertFalse(
                TrainingDummyService.mayActivatePlacing(
                        absent, null, 0, 0, target, TrainingDummyService.InventoryPresence.ABSENT));
        assertFalse(
                TrainingDummyService.mayActivatePlacing(
                        unreadable, null, 0, 0, target, TrainingDummyService.InventoryPresence.ABSENT));
        assertFalse(
                TrainingDummyService.mayActivatePlacing(
                        TrainingDummyService.EntityDiskPresence.UNKNOWN,
                        TrainingDummyService.InventoryPresence.ABSENT));
    }

    @Test
    void removalCompletionHoldsWhenMcaStillContainsEntity() {
        UUID target = UUID.randomUUID();
        TrainingDummyService.EntityMcaPresenceVerifier stillPresent =
                (folder, cx, cz, id) -> TrainingDummyService.EntityDiskPresence.PRESENT;
        TrainingDummyService.EntityMcaPresenceVerifier unreadable =
                (folder, cx, cz, id) -> TrainingDummyService.EntityDiskPresence.UNKNOWN;
        // .dat PRESENT plus saved alone is not enough while the entity remains on disk.
        assertFalse(
                TrainingDummyService.mayCompleteRemoving(
                        stillPresent,
                        null,
                        0,
                        0,
                        target,
                        true,
                        TrainingDummyService.InventoryPresence.PRESENT));
        assertFalse(
                TrainingDummyService.mayCompleteRemoving(
                        unreadable,
                        null,
                        0,
                        0,
                        target,
                        true,
                        TrainingDummyService.InventoryPresence.PRESENT));
        assertFalse(
                TrainingDummyService.mayCompleteRemoving(
                        true,
                        TrainingDummyService.EntityDiskPresence.PRESENT,
                        TrainingDummyService.InventoryPresence.PRESENT));
    }

    @Test
    void transitionsCompleteOnlyWhenMcaAndDatProofsBothHold(@TempDir Path worldFolder)
            throws Exception {
        UUID target = UUID.randomUUID();
        Path entitiesDir = worldFolder.resolve("entities");
        Files.createDirectories(entitiesDir);
        Files.write(entitiesDir.resolve("r.0.0.mca"), buildEntitiesMca(1, 1, target, false, 1));
        TrainingDummyService.EntityMcaPresenceVerifier realDisk =
                TrainingDummyService::verifyEntityInMcaOnDisk;

        // Placement: disk PRESENT + .dat ABSENT -> activate; disk PRESENT + .dat PRESENT -> hold.
        assertTrue(
                TrainingDummyService.mayActivatePlacing(
                        realDisk, worldFolder, 1, 1, target, TrainingDummyService.InventoryPresence.ABSENT));
        assertFalse(
                TrainingDummyService.mayActivatePlacing(
                        realDisk, worldFolder, 1, 1, target, TrainingDummyService.InventoryPresence.PRESENT));

        // Removal: after the entity chunk is rewritten without the entity, disk ABSENT +
        // .dat PRESENT + saved -> complete; an unsaved pickup still holds.
        Files.write(entitiesDir.resolve("r.0.0.mca"), buildEntitiesMca(1, 1, null, false, 1));
        assertTrue(
                TrainingDummyService.mayCompleteRemoving(
                        realDisk,
                        worldFolder,
                        1,
                        1,
                        target,
                        true,
                        TrainingDummyService.InventoryPresence.PRESENT));
        assertFalse(
                TrainingDummyService.mayCompleteRemoving(
                        realDisk,
                        worldFolder,
                        1,
                        1,
                        target,
                        false,
                        TrainingDummyService.InventoryPresence.PRESENT));
        assertFalse(
                TrainingDummyService.mayCompleteRemoving(
                        realDisk,
                        worldFolder,
                        1,
                        1,
                        target,
                        true,
                        TrainingDummyService.InventoryPresence.ABSENT));
    }

    @Test
    void enumeratedSavedChunkKeysPrefersEntitiesDirAndFallsBackToRegion(@TempDir Path tempDir)
            throws Exception {
        byte[] entitiesHeader = new byte[4096];
        // chunk (1, 2) in r.0.0.mca -> local index = 1 + 2 * 32 = 65
        markChunk(entitiesHeader, 1 + 2 * 32);

        byte[] regionHeader = new byte[4096];
        // chunk (35, 4) in r.1.0.mca -> local (3, 4), index = 3 + 4 * 32 = 131
        markChunk(regionHeader, 3 + 4 * 32);

        Path modernWorld = tempDir.resolve("modern");
        Files.createDirectories(modernWorld.resolve("entities"));
        Files.createDirectories(modernWorld.resolve("region"));
        Files.write(modernWorld.resolve("entities").resolve("r.0.0.mca"), entitiesHeader);
        Files.write(modernWorld.resolve("region").resolve("r.1.0.mca"), regionHeader);

        Set<Long> modernKeys = TrainingDummyService.enumeratedSavedChunkKeys(modernWorld);
        assertEquals(Set.of(TrainingDummyService.packChunkKey(1, 2)), modernKeys);

        Path legacyWorld = tempDir.resolve("legacy");
        Files.createDirectories(legacyWorld.resolve("region"));
        Files.write(legacyWorld.resolve("region").resolve("r.1.0.mca"), regionHeader);

        Set<Long> legacyKeys = TrainingDummyService.enumeratedSavedChunkKeys(legacyWorld);
        assertEquals(Set.of(TrainingDummyService.packChunkKey(35, 4)), legacyKeys);
    }

    @Test
    void backfillScanSkipsNullUngeneratedChunkAndFailsClosedOnError(@TempDir Path tempDir)
            throws Exception {
        Chunk emptyChunk =
                (Chunk)
                        Proxy.newProxyInstance(
                                Chunk.class.getClassLoader(),
                                new Class<?>[] {Chunk.class},
                                (proxy, method, args) -> {
                                    if ("getEntities".equals(method.getName())) {
                                        return new Entity[0];
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });

        TrainingDummyPlacementStore skipStore =
                new TrainingDummyPlacementStore(tempDir.resolve("skip-null.db"));
        try {
            TrainingDummyService service = new TrainingDummyService(null);
            service.setPlacementStore(skipStore);
            World world =
                    stubBackfillWorld(
                            (cx, cz) ->
                                    cx == 608 && cz == 608
                                            ? CompletableFuture.completedFuture(null)
                                            : CompletableFuture.completedFuture(emptyChunk));
            service.setWorldLookup(name -> "world".equals(name) ? world : null);
            CompletableFuture<String> messageFuture = new CompletableFuture<>();
            CommandSender sender = stubMessageSender(messageFuture);

            service.advanceBackfillScan(
                    List.of(
                            new TrainingDummyService.ScanChunk("world", 608, 608),
                            new TrainingDummyService.ScanChunk("world", 0, 0)),
                    0,
                    new ConcurrentHashMap<>(),
                    "[\"world\"]",
                    "test-admin",
                    sender);

            String msg = messageFuture.get(15, TimeUnit.SECONDS);
            assertTrue(msg.contains("gate=COMPLETE"), "Expected completion message, got: " + msg);
            assertTrue(skipStore.metaAsync().get(15, TimeUnit.SECONDS).backfillComplete());
        } finally {
            skipStore.close();
        }

        TrainingDummyPlacementStore failStore =
                new TrainingDummyPlacementStore(tempDir.resolve("fail-closed.db"));
        try {
            TrainingDummyService service = new TrainingDummyService(null);
            service.setPlacementStore(failStore);
            World failingWorld =
                    stubBackfillWorld(
                            (cx, cz) -> CompletableFuture.failedFuture(new IOException("corrupt chunk")));
            service.setWorldLookup(name -> "world".equals(name) ? failingWorld : null);
            CompletableFuture<String> messageFuture = new CompletableFuture<>();
            CommandSender sender = stubMessageSender(messageFuture);

            service.advanceBackfillScan(
                    List.of(new TrainingDummyService.ScanChunk("world", 608, 608)),
                    0,
                    new ConcurrentHashMap<>(),
                    "[\"world\"]",
                    "test-admin",
                    sender);

            String msg = messageFuture.get(15, TimeUnit.SECONDS);
            assertTrue(msg.contains("中止しました"), "Expected abort message, got: " + msg);
            assertFalse(failStore.metaAsync().get(15, TimeUnit.SECONDS).backfillComplete());
        } finally {
            failStore.close();
        }
    }

    @Test
    void activatePlacingAfterDiskProofRetriesUntilPresentAndFailsClosedOnExhaustion(
            @TempDir Path tempDir) throws Exception {
        TrainingDummyPlacementStore store =
                new TrainingDummyPlacementStore(tempDir.resolve("activate-retry.db"));
        try {
            store.completeBackfillAsync(List.of(), "[\"world\"]", "test").get(10, TimeUnit.SECONDS);
            TrainingDummyService service = new TrainingDummyService(null);
            service.setPlacementStore(store);

            // 1. Initial ABSENT (Moonrise async flush not yet on disk) -> 2nd attempt PRESENT promotes PLACING -> ACTIVE.
            UUID ownerOk = UUID.randomUUID();
            UUID entityOk = UUID.randomUUID();
            String provisionalOk = UUID.randomUUID().toString();
            String originOk = "origin-ok-" + UUID.randomUUID();
            assertTrue(
                    store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            provisionalOk, ownerOk, originOk, "world", 16.0, 64.0, -32.0, "normal"))
                            .get(10, TimeUnit.SECONDS));
            AtomicInteger okAttempts = new AtomicInteger();
            service.setDiskProofRetryDelaysMs(10L, 10L, 10L);
            service.setEntityMcaPresenceVerifier(
                    (folder, cx, cz, id) ->
                            okAttempts.incrementAndGet() == 1
                                    ? TrainingDummyService.EntityDiskPresence.ABSENT
                                    : TrainingDummyService.EntityDiskPresence.PRESENT);
            assertTrue(
                    service.activatePlacingAfterDiskProof(
                                    provisionalOk, entityOk, ownerOk, originOk, tempDir, 1, -2)
                            .get(10, TimeUnit.SECONDS));
            assertEquals(2, okAttempts.get());
            List<TrainingDummyPlacementStore.Placement> okRows =
                    store.listByOwnerAsync(ownerOk).get(10, TimeUnit.SECONDS);
            assertEquals(1, okRows.size());
            assertEquals(TrainingDummyPlacementStore.STATE_ACTIVE, okRows.get(0).state());
            assertEquals(entityOk.toString(), okRows.get(0).entityUuid());

            // 2. All attempts ABSENT -> remains PLACING (fail-closed).
            UUID ownerAbsent = UUID.randomUUID();
            UUID entityAbsent = UUID.randomUUID();
            String provisionalAbsent = UUID.randomUUID().toString();
            String originAbsent = "origin-absent-" + UUID.randomUUID();
            assertTrue(
                    store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            provisionalAbsent,
                                            ownerAbsent,
                                            originAbsent,
                                            "world",
                                            32.0,
                                            64.0,
                                            0.0,
                                            "normal"))
                            .get(10, TimeUnit.SECONDS));
            AtomicInteger absentAttempts = new AtomicInteger();
            service.setDiskProofRetryDelaysMs(5L, 5L);
            service.setEntityMcaPresenceVerifier(
                    (folder, cx, cz, id) -> {
                        absentAttempts.incrementAndGet();
                        return TrainingDummyService.EntityDiskPresence.ABSENT;
                    });
            assertFalse(
                    service.activatePlacingAfterDiskProof(
                                    provisionalAbsent,
                                    entityAbsent,
                                    ownerAbsent,
                                    originAbsent,
                                    tempDir,
                                    2,
                                    0)
                            .get(10, TimeUnit.SECONDS));
            assertEquals(3, absentAttempts.get());
            List<TrainingDummyPlacementStore.Placement> absentRows =
                    store.listByOwnerAsync(ownerAbsent).get(10, TimeUnit.SECONDS);
            assertEquals(1, absentRows.size());
            assertEquals(TrainingDummyPlacementStore.STATE_PLACING, absentRows.get(0).state());
            assertEquals(provisionalAbsent, absentRows.get(0).entityUuid());

            // 3. All attempts UNKNOWN -> remains PLACING (fail-closed).
            UUID ownerUnknown = UUID.randomUUID();
            UUID entityUnknown = UUID.randomUUID();
            String provisionalUnknown = UUID.randomUUID().toString();
            String originUnknown = "origin-unknown-" + UUID.randomUUID();
            assertTrue(
                    store.beginPlacingAsync(
                                    new TrainingDummyPlacementStore.PlacementDraft(
                                            provisionalUnknown,
                                            ownerUnknown,
                                            originUnknown,
                                            "world",
                                            48.0,
                                            64.0,
                                            0.0,
                                            "normal"))
                            .get(10, TimeUnit.SECONDS));
            AtomicInteger unknownAttempts = new AtomicInteger();
            service.setDiskProofRetryDelaysMs(5L, 5L);
            service.setEntityMcaPresenceVerifier(
                    (folder, cx, cz, id) -> {
                        unknownAttempts.incrementAndGet();
                        return TrainingDummyService.EntityDiskPresence.UNKNOWN;
                    });
            assertFalse(
                    service.activatePlacingAfterDiskProof(
                                    provisionalUnknown,
                                    entityUnknown,
                                    ownerUnknown,
                                    originUnknown,
                                    tempDir,
                                    3,
                                    0)
                            .get(10, TimeUnit.SECONDS));
            assertEquals(3, unknownAttempts.get());
            List<TrainingDummyPlacementStore.Placement> unknownRows =
                    store.listByOwnerAsync(ownerUnknown).get(10, TimeUnit.SECONDS);
            assertEquals(1, unknownRows.size());
            assertEquals(TrainingDummyPlacementStore.STATE_PLACING, unknownRows.get(0).state());
            assertEquals(provisionalUnknown, unknownRows.get(0).entityUuid());
        } finally {
            store.close();
        }
    }

    @Test
    void completeRemovingAfterDiskProofRetriesUntilAbsentAndFailsClosedOnExhaustion(
            @TempDir Path tempDir) throws Exception {
        TrainingDummyPlacementStore store =
                new TrainingDummyPlacementStore(tempDir.resolve("removing-retry.db"));
        try {
            store.completeBackfillAsync(List.of(), "[\"world\"]", "test").get(10, TimeUnit.SECONDS);
            TrainingDummyService service = new TrainingDummyService(null);
            service.setPlacementStore(store);
            long now = System.currentTimeMillis();

            // 1. Initial PRESENT -> 2nd attempt ABSENT completes REMOVING (row deleted).
            UUID ownerOk = UUID.randomUUID();
            UUID entityOk = UUID.randomUUID();
            String originOk = "origin-rm-ok-" + UUID.randomUUID();
            assertTrue(
                    store.upsertActiveAsync(
                                    new TrainingDummyPlacementStore.Placement(
                                            entityOk.toString(),
                                            ownerOk.toString(),
                                            originOk,
                                            TrainingDummyPlacementStore.STATE_ACTIVE,
                                            "world",
                                            16.0,
                                            64.0,
                                            16.0,
                                            "normal",
                                            now,
                                            now))
                            .get(10, TimeUnit.SECONDS));
            assertTrue(
                    store.beginRemovingAsync(entityOk.toString(), originOk, ownerOk)
                            .get(10, TimeUnit.SECONDS)
                            .isPresent());
            AtomicInteger okAttempts = new AtomicInteger();
            service.setDiskProofRetryDelaysMs(10L, 10L, 10L);
            service.setEntityMcaPresenceVerifier(
                    (folder, cx, cz, id) ->
                            okAttempts.incrementAndGet() == 1
                                    ? TrainingDummyService.EntityDiskPresence.PRESENT
                                    : TrainingDummyService.EntityDiskPresence.ABSENT);
            assertTrue(
                    service.completeRemovingAfterDiskProof(
                                    entityOk.toString(), entityOk, originOk, ownerOk, tempDir, 1, 1)
                            .get(10, TimeUnit.SECONDS));
            assertEquals(2, okAttempts.get());
            assertTrue(store.listByOwnerAsync(ownerOk).get(10, TimeUnit.SECONDS).isEmpty());

            // 2. All attempts PRESENT -> remains REMOVING (fail-closed).
            UUID ownerPresent = UUID.randomUUID();
            UUID entityPresent = UUID.randomUUID();
            String originPresent = "origin-rm-present-" + UUID.randomUUID();
            assertTrue(
                    store.upsertActiveAsync(
                                    new TrainingDummyPlacementStore.Placement(
                                            entityPresent.toString(),
                                            ownerPresent.toString(),
                                            originPresent,
                                            TrainingDummyPlacementStore.STATE_ACTIVE,
                                            "world",
                                            32.0,
                                            64.0,
                                            16.0,
                                            "normal",
                                            now,
                                            now))
                            .get(10, TimeUnit.SECONDS));
            assertTrue(
                    store.beginRemovingAsync(entityPresent.toString(), originPresent, ownerPresent)
                            .get(10, TimeUnit.SECONDS)
                            .isPresent());
            AtomicInteger presentAttempts = new AtomicInteger();
            service.setDiskProofRetryDelaysMs(5L, 5L);
            service.setEntityMcaPresenceVerifier(
                    (folder, cx, cz, id) -> {
                        presentAttempts.incrementAndGet();
                        return TrainingDummyService.EntityDiskPresence.PRESENT;
                    });
            assertFalse(
                    service.completeRemovingAfterDiskProof(
                                    entityPresent.toString(),
                                    entityPresent,
                                    originPresent,
                                    ownerPresent,
                                    tempDir,
                                    2,
                                    1)
                            .get(10, TimeUnit.SECONDS));
            assertEquals(3, presentAttempts.get());
            List<TrainingDummyPlacementStore.Placement> presentRows =
                    store.listByOwnerAsync(ownerPresent).get(10, TimeUnit.SECONDS);
            assertEquals(1, presentRows.size());
            assertEquals(TrainingDummyPlacementStore.STATE_REMOVING, presentRows.get(0).state());

            // 3. All attempts UNKNOWN -> remains REMOVING (fail-closed).
            UUID ownerUnknown = UUID.randomUUID();
            UUID entityUnknown = UUID.randomUUID();
            String originUnknown = "origin-rm-unknown-" + UUID.randomUUID();
            assertTrue(
                    store.upsertActiveAsync(
                                    new TrainingDummyPlacementStore.Placement(
                                            entityUnknown.toString(),
                                            ownerUnknown.toString(),
                                            originUnknown,
                                            TrainingDummyPlacementStore.STATE_ACTIVE,
                                            "world",
                                            48.0,
                                            64.0,
                                            16.0,
                                            "normal",
                                            now,
                                            now))
                            .get(10, TimeUnit.SECONDS));
            assertTrue(
                    store.beginRemovingAsync(entityUnknown.toString(), originUnknown, ownerUnknown)
                            .get(10, TimeUnit.SECONDS)
                            .isPresent());
            AtomicInteger unknownAttempts = new AtomicInteger();
            service.setDiskProofRetryDelaysMs(5L, 5L);
            service.setEntityMcaPresenceVerifier(
                    (folder, cx, cz, id) -> {
                        unknownAttempts.incrementAndGet();
                        return TrainingDummyService.EntityDiskPresence.UNKNOWN;
                    });
            assertFalse(
                    service.completeRemovingAfterDiskProof(
                                    entityUnknown.toString(),
                                    entityUnknown,
                                    originUnknown,
                                    ownerUnknown,
                                    tempDir,
                                    3,
                                    1)
                            .get(10, TimeUnit.SECONDS));
            assertEquals(3, unknownAttempts.get());
            List<TrainingDummyPlacementStore.Placement> unknownRows =
                    store.listByOwnerAsync(ownerUnknown).get(10, TimeUnit.SECONDS);
            assertEquals(1, unknownRows.size());
            assertEquals(TrainingDummyPlacementStore.STATE_REMOVING, unknownRows.get(0).state());
        } finally {
            store.close();
        }
    }

    @FunctionalInterface
    private interface ChunkLoader {
        CompletableFuture<Chunk> load(int cx, int cz);
    }

    private static World stubBackfillWorld(ChunkLoader loader) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) -> {
                            if ("getChunkAtAsync".equals(method.getName())
                                    && args != null
                                    && args.length == 3) {
                                assertFalse((Boolean) args[2], "backfill must request gen=false");
                                return loader.load((Integer) args[0], (Integer) args[1]);
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }

    private static CommandSender stubMessageSender(CompletableFuture<String> firstMessage) {
        return (CommandSender)
                Proxy.newProxyInstance(
                        CommandSender.class.getClassLoader(),
                        new Class<?>[] {CommandSender.class},
                        (proxy, method, args) -> {
                            if ("sendMessage".equals(method.getName())
                                    && args != null
                                    && args.length == 1
                                    && args[0] instanceof String s) {
                                firstMessage.complete(s);
                                return null;
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }

    private static void markChunk(byte[] header, int index) {
        int offset = index * 4;
        header[offset] = 0;
        header[offset + 1] = 0;
        header[offset + 2] = 1;
        header[offset + 3] = 1;
    }
}

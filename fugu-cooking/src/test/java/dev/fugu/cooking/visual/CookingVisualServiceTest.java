package dev.fugu.cooking.visual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.companion.MiniJson;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.db.CookingDatabase;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CookingVisualServiceTest {
    @TempDir
    Path temp;

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant start) {
            this.current = start;
        }

        void advanceMillis(long ms) {
            current = current.plusMillis(ms);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Tokyo");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    private static String visualContentJson() {
        List<Object> rows = new ArrayList<>();
        rows.add("111111111111111111111111");
        rows.add("222222222222222222222222");
        for (int i = 2; i < 24; i++) {
            rows.add(".".repeat(24));
        }
        Map<String, Object> root = new java.util.LinkedHashMap<>();
        root.put("vessel", "ramen");
        root.put("vessel_color", "#3F6FB5");
        root.put("vessel_rim_color", "#2F5590");
        root.put("fill_color", "#C46B2B");
        Map<String, Object> palette = new java.util.LinkedHashMap<>();
        palette.put("1", "#FF0000");
        palette.put("2", "#00FF00");
        root.put("palette", palette);
        root.put("icon_24", rows);
        Map<String, Object> part = new java.util.LinkedHashMap<>();
        part.put("shape", "disc");
        part.put("x", 0.0);
        part.put("y", 0.25);
        part.put("z", 0.0);
        part.put("r", 0.3);
        part.put("h", 0.08);
        part.put("color", "#FF0000");
        part.put("alpha", 255);
        root.put("parts", List.of(part));
        return MiniJson.stringify(root);
    }

    private static String openAiEnvelope(String content) {
        Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", content);
        Map<String, Object> choice = new java.util.LinkedHashMap<>();
        choice.put("message", message);
        Map<String, Object> root = new java.util.LinkedHashMap<>();
        root.put("choices", List.of(choice));
        return MiniJson.stringify(root);
    }

    private static byte[] checkerPng() throws Exception {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                img.setRGB(x, y, ((x / 4) + (y / 4)) % 2 == 0 ? 0xFFFF0000 : 0xFF00FF00);
            }
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private CookingVisualAiClient clientWith(
            CookingConfig cfg, AtomicBoolean failMode, AtomicInteger calls, List<String> urls) {
        CookingVisualAiClient.Transport transport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            if (urls != null) {
                urls.add(url);
            }
            if (failMode != null && failMode.get()) {
                return new CookingVisualAiClient.Result(500, "boom");
            }
            return new CookingVisualAiClient.Result(200, openAiEnvelope(visualContentJson()));
        };
        return new CookingVisualAiClient(cfg, temp, null, transport, null);
    }

    private int usageCount(CookingDatabase db, UUID uuid, CookingVisualService service) throws Exception {
        return db.getVisualDailyUsage(uuid, service.dayKey()).map(u -> u.count()).orElse(0);
    }

    /** Registers a discovered AI recipe so its discoverer may generate the visual (non-OP). */
    private static void seedRecipe(CookingDatabase db, String comboHash, UUID discoverer, String discovererName)
            throws Exception {
        db.insertAiRecipeIfAbsent(new AiRecipeRecord(
                comboHash, DishStation.CAULDRON, List.of(), "dish-" + comboHash, "", 3,
                AiVesselType.BOWL, false, List.of(), discoverer.toString(), discovererName, 1,
                System.currentTimeMillis(), false, false));
    }

    private static CookingDatabase.DishVisualRow customRow(String key, UUID owner, String dishName, long nowMs) {
        return new CookingDatabase.DishVisualRow(
                key, "custom", owner.toString(), "Chef", dishName, "",
                new byte[] {1, 2, 3}, 16, 16, "plate", "", "", "", "", 1, 0, false, nowMs, nowMs);
    }

    @Test
    void dailyLimit10AndCooldown30EnforcedWithZeroConsumeOnCacheHit() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID owner = UUID.randomUUID();
        AtomicBoolean fail = new AtomicBoolean(false);
        AtomicInteger calls = new AtomicInteger();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("daily.db"));
                CookingVisualAiClient client = clientWith(cfg, fail, calls, null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client, clock);
            seedRecipe(db, "ai:000000000001", owner, "Chef");
            seedRecipe(db, "ai:000000000002", owner, "Chef");
            var first = service.generateAiVisualAsync(owner, "Chef", false, "ai:000000000001", "d1", "plate", false).join();
            assertTrue(first.ok(), first.message());
            assertTrue(first.consumedQuota());
            assertEquals(1, usageCount(db, owner, service));

            // Same combo again within cooldown: cache hit, zero consumption.
            var cached = service.generateAiVisualAsync(owner, "Chef", false, "ai:000000000001", "d1", "plate", false).join();
            assertTrue(cached.ok(), cached.message());
            assertFalse(cached.consumedQuota());
            assertEquals(1, usageCount(db, owner, service));

            // New combo within 30s cooldown: refused, no consumption.
            var cooled = service.generateAiVisualAsync(owner, "Chef", false, "ai:000000000002", "d2", "plate", false).join();
            assertFalse(cooled.ok());
            assertTrue(cooled.message().contains("クールダウン"), cooled.message());
            assertEquals(1, usageCount(db, owner, service));

            // Burn the remaining 9 daily slots.
            for (int i = 2; i <= 10; i++) {
                clock.advanceMillis(31_000L);
                seedRecipe(db, String.format("ai:%012d", i), owner, "Chef");
                var r = service.generateAiVisualAsync(
                        owner, "Chef", false, String.format("ai:%012d", i), "d" + i, "plate", false).join();
                assertTrue(r.ok(), "slot " + i + ": " + r.message());
            }
            assertEquals(10, usageCount(db, owner, service));
            seedRecipe(db, "ai:000000000099", owner, "Chef");
            clock.advanceMillis(31_000L);
            var over = service.generateAiVisualAsync(owner, "Chef", false, "ai:000000000099", "dx", "plate", false).join();
            assertFalse(over.ok());
            assertTrue(over.message().contains("本日のAI見た目生成枠"), over.message());
            assertEquals(10, usageCount(db, owner, service));
        }
    }

    @Test
    void freeRerollOnceAndFailureConsumesNothing() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID owner = UUID.randomUUID();
        AtomicBoolean fail = new AtomicBoolean(false);
        AtomicInteger calls = new AtomicInteger();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("reroll.db"));
                CookingVisualAiClient client = clientWith(cfg, fail, calls, null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client, clock);
            seedRecipe(db, "ai:0000000000aa", owner, "Chef");
            seedRecipe(db, "ai:0000000000bb", owner, "Chef");
            var first = service.generateAiVisualAsync(owner, "Chef", false, "ai:0000000000aa", "d", "plate", false).join();
            assertTrue(first.ok(), first.message());

            // Free reroll is subject to the 30s cooldown too: immediate attempt is refused.
            var cooledReroll = service.generateAiVisualAsync(owner, "Chef", false, "ai:0000000000aa", "d", "plate", true).join();
            assertFalse(cooledReroll.ok(), cooledReroll.message());
            assertTrue(cooledReroll.message().contains("クールダウン"), cooledReroll.message());

            // After the cooldown the free reroll succeeds: daily count unchanged, reroll consumed,
            // last_used_ms advanced to the reroll time.
            clock.advanceMillis(31_000L);
            var reroll = service.generateAiVisualAsync(owner, "Chef", false, "ai:0000000000aa", "d", "plate", true).join();
            assertTrue(reroll.ok(), reroll.message());
            assertTrue(reroll.rerollUsed());
            assertFalse(reroll.consumedQuota());
            assertEquals(1, usageCount(db, owner, service));
            assertEquals(1, reroll.visual().rerollCount());
            assertEquals(clock.millis(),
                    db.getVisualDailyUsage(owner, service.dayKey()).orElseThrow().lastUsedMs());

            // Second reroll: free slot is used up, so it consumes the normal daily quota.
            clock.advanceMillis(31_000L);
            var second = service.generateAiVisualAsync(owner, "Chef", false, "ai:0000000000aa", "d", "plate", true).join();
            assertTrue(second.ok(), second.message());
            assertTrue(second.consumedQuota(), second.message());
            assertFalse(second.rerollUsed());
            assertEquals(1, second.visual().rerollCount());
            assertEquals(2, usageCount(db, owner, service));

            // AI failure consumes neither quota nor reroll.
            fail.set(true);
            clock.advanceMillis(31_000L);
            int beforeCalls = calls.get();
            var failed = service.generateAiVisualAsync(owner, "Chef", false, "ai:0000000000bb", "d2", "plate", false).join();
            assertFalse(failed.ok());
            assertTrue(calls.get() > beforeCalls);
            assertEquals(2, usageCount(db, owner, service));
            assertTrue(db.findDishVisual("ai:0000000000bb").isEmpty());
        }
    }

    @Test
    void nonCreatorCannotOverwriteButOpCanReroll() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        UUID op = UUID.randomUUID();
        AtomicBoolean fail = new AtomicBoolean(false);
        AtomicInteger calls = new AtomicInteger();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("owner.db"));
                CookingVisualAiClient client = clientWith(cfg, fail, calls, null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client, clock);
            seedRecipe(db, "ai:0000000000cc", owner, "Owner");
            var first = service.generateAiVisualAsync(owner, "Owner", false, "ai:0000000000cc", "d", "plate", false).join();
            assertTrue(first.ok(), first.message());

            var strangerReroll = service.generateAiVisualAsync(stranger, "Stranger", false, "ai:0000000000cc", "d", "plate", true).join();
            assertFalse(strangerReroll.ok());
            assertTrue(strangerReroll.message().contains("考案者"), strangerReroll.message());

            // OP reroll succeeds but does not consume the creator's free reroll slot;
            // it consumes the OP's own daily quota instead.
            var opReroll = service.generateAiVisualAsync(op, "Op", true, "ai:0000000000cc", "d", "plate", true).join();
            assertTrue(opReroll.ok(), opReroll.message());
            assertEquals(0, service.findVisual("ai:0000000000cc").orElseThrow().rerollCount());
            assertEquals(owner.toString(), service.findVisual("ai:0000000000cc").orElseThrow().ownerUuid());
            assertTrue(service.canFreeReroll(owner, false, "ai:0000000000cc"));
            assertFalse(service.canFreeReroll(op, true, "ai:0000000000cc"));
        }
    }

    @Test
    void customArtsCappedAt30PerOwner() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        UUID owner = UUID.randomUUID();
        byte[] png = checkerPng();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("custom.db"));
                CookingVisualAiClient client = clientWith(cfg, new AtomicBoolean(false), new AtomicInteger(), null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client);
            for (int i = 0; i < 30; i++) {
                var r = service.registerCustomVisualFromRaw(owner, "Chef", "art" + i, png, "plate");
                assertTrue(r.ok(), "art " + i + ": " + r.message());
                assertTrue(r.visual().visualKey().startsWith("u_"));
                assertEquals(18, r.visual().visualKey().length());
            }
            assertEquals(30, db.countCustomVisualsByOwner(owner));
            var over = service.registerCustomVisualFromRaw(owner, "Chef", "art31", png, "plate");
            assertFalse(over.ok());
            assertTrue(over.message().contains("上限"), over.message());
        }
    }

    @Test
    void tombstoneBlocksLateSaveAndRegeneration() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID owner = UUID.randomUUID();
        AtomicBoolean fail = new AtomicBoolean(false);
        AtomicInteger calls = new AtomicInteger();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("tomb.db"));
                CookingVisualAiClient client = clientWith(cfg, fail, calls, null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client, clock);
            seedRecipe(db, "ai:0000000000dd", owner, "Chef");
            var first = service.generateAiVisualAsync(owner, "Chef", false, "ai:0000000000dd", "d", "plate", false).join();
            assertTrue(first.ok(), first.message());
            assertFalse(first.visual().voxelJson().isBlank());
            int revBefore = first.visual().revision();

            var deleted = service.deleteVisual(owner, false, "ai:0000000000dd");
            assertTrue(deleted.ok(), deleted.message());
            assertTrue(db.findDishVisual("ai:0000000000dd").isEmpty());
            var tombstone = db.findDishVisualIncludingDeleted("ai:0000000000dd").orElseThrow();
            assertTrue(tombstone.deleted());
            assertEquals(0, tombstone.pngBytes().length);
            assertEquals("", tombstone.voxelJson());
            assertEquals("", tombstone.dishName());
            assertEquals(revBefore + 1, tombstone.revision());

            // A late commit for the same key is rejected by the database transaction.
            var lateRow = new CookingDatabase.DishVisualRow(
                    "ai:0000000000dd", "ai", owner.toString(), "Chef", "d", "ai:0000000000dd",
                    new byte[] {1, 2, 3}, 24, 24, "plate", "", "", "", "", 1, 0, false,
                    clock.millis(), clock.millis());
            boolean committed = db.commitAiVisualWithQuota(
                    lateRow, owner, service.dayKey(), true, false, clock.millis());
            assertFalse(committed);
            assertEquals(1, usageCount(db, owner, service));

            clock.advanceMillis(31_000L);
            var regen = service.generateAiVisualAsync(owner, "Chef", false, "ai:0000000000dd", "d", "plate", false).join();
            assertFalse(regen.ok());
            assertTrue(regen.message().contains("削除済み"), regen.message());
        }
    }

    @Test
    void externalUserImageGridIsRefused() throws Exception {
        // Primary endpoint itself is external + allow=false: refuse before any transport call.
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("ai.visual.base-url", "https://example.com/v1");
        yaml.set("ai.visual.allow-external-user-image-grid", false);
        CookingConfig externalCfg = CookingConfig.fromConfig(yaml);
        UUID owner = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        List<String> urls = new ArrayList<>();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("ext.db"));
                CookingVisualAiClient client = clientWith(externalCfg, new AtomicBoolean(false), calls, urls)) {
            CookingVisualService service = new CookingVisualService(
                    externalCfg, db, client, new MutableClock(Instant.parse("2026-12-06T03:00:00Z")));
            var art = service.registerCustomVisualFromRaw(owner, "Chef", "mine", checkerPng(), "plate");
            assertTrue(art.ok(), art.message());
            var voxel = service.voxelizeCustomAsync(owner, "Chef", false, art.visual().visualKey(), "plate").join();
            assertFalse(voxel.ok());
            assertTrue(voxel.message().contains("外部API"), voxel.message());
            assertEquals(0, calls.get());
        }

        // Local primary fails, external fallback configured: fallback must not receive the grid.
        YamlConfiguration yaml2 = new YamlConfiguration();
        yaml2.set("ai.visual.base-url", "http://127.0.0.1:28895/v1");
        yaml2.set("ai.visual.fallback-base-url", "https://example.com/v1");
        yaml2.set("ai.visual.allow-external-user-image-grid", false);
        CookingConfig localCfg = CookingConfig.fromConfig(yaml2);
        AtomicBoolean fail = new AtomicBoolean(true);
        AtomicInteger calls2 = new AtomicInteger();
        List<String> urls2 = new ArrayList<>();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("ext2.db"));
                CookingVisualAiClient client = clientWith(localCfg, fail, calls2, urls2)) {
            CookingVisualService service = new CookingVisualService(
                    localCfg, db, client, new MutableClock(Instant.parse("2026-12-06T03:00:00Z")));
            var art = service.registerCustomVisualFromRaw(owner, "Chef", "mine2", checkerPng(), "plate");
            assertTrue(art.ok(), art.message());
            var voxel = service.voxelizeCustomAsync(owner, "Chef", false, art.visual().visualKey(), "plate").join();
            assertFalse(voxel.ok());
            assertTrue(urls2.stream().noneMatch(u -> u.contains("example.com")), urls2.toString());
            assertTrue(urls2.stream().anyMatch(u -> u.contains("127.0.0.1")), urls2.toString());
        }
    }

    @Test
    void undiscoveredComboRejectedForNonOpButAllowedForOp() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();
        UUID op = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("undiscovered.db"));
                CookingVisualAiClient client = clientWith(cfg, new AtomicBoolean(false), calls, null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client, clock);
            assertFalse(service.canFreeReroll(player, false, "ai:0000000000ee"));
            var rejected = service.generateAiVisualAsync(player, "Chef", false, "ai:0000000000ee", "d", "plate", false).join();
            assertFalse(rejected.ok(), rejected.message());
            assertTrue(rejected.message().contains("考案者"), rejected.message());
            assertTrue(db.findDishVisualIncludingDeleted("ai:0000000000ee").isEmpty());
            assertEquals(0, usageCount(db, player, service));

            var byOp = service.generateAiVisualAsync(op, "Op", true, "ai:0000000000ee", "d", "plate", false).join();
            assertTrue(byOp.ok(), byOp.message());
            assertEquals(op.toString(), byOp.visual().ownerUuid());
        }
    }

    @Test
    void opFirstGenerationForOtherRecipeUsesDiscovererName() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID creator = UUID.randomUUID();
        UUID op = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("op-first.db"));
                CookingVisualAiClient client = clientWith(cfg, new AtomicBoolean(false), new AtomicInteger(), null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client, clock);
            seedRecipe(db, "ai:0000000000ff", creator, "CreatorName");
            var generated = service.generateAiVisualAsync(op, "OpName", true, "ai:0000000000ff", "d", "plate", false).join();
            assertTrue(generated.ok(), generated.message());
            assertEquals(creator.toString(), generated.visual().ownerUuid());
            assertEquals("CreatorName", generated.visual().ownerName());
        }
    }

    @Test
    void deleteVisualRejectsArbitraryKeyForNonOpAndBadFormatForOp() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        UUID player = UUID.randomUUID();
        UUID op = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("delete-guard.db"));
                CookingVisualAiClient client = clientWith(cfg, new AtomicBoolean(false), new AtomicInteger(), null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client);
            var nonOp = service.deleteVisual(player, false, "ai:abcdef012345");
            assertFalse(nonOp.ok());
            assertEquals("対象の見た目が見つかりません", nonOp.message());
            assertTrue(db.findDishVisualIncludingDeleted("ai:abcdef012345").isEmpty());

            var badFormatNonOp = service.deleteVisual(player, false, "totally-arbitrary");
            assertFalse(badFormatNonOp.ok());
            assertTrue(db.findDishVisualIncludingDeleted("totally-arbitrary").isEmpty());

            var badFormatOp = service.deleteVisual(op, true, "totally-arbitrary");
            assertFalse(badFormatOp.ok());
            assertTrue(db.findDishVisualIncludingDeleted("totally-arbitrary").isEmpty());

            // OP may pre-create a strict-format moderation tombstone.
            var opTombstone = service.deleteVisual(op, true, "ai:abcdef012345");
            assertTrue(opTombstone.ok(), opTombstone.message());
            var tombstone = db.findDishVisualIncludingDeleted("ai:abcdef012345").orElseThrow();
            assertTrue(tombstone.deleted());
            assertEquals("", tombstone.voxelJson());
            assertEquals("", tombstone.dishName());
        }
    }

    @Test
    void customVisualLimitIsAtomicAndDishNameSanitized() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        UUID owner = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("limit-atomic.db"));
                CookingVisualAiClient client = clientWith(cfg, new AtomicBoolean(false), new AtomicInteger(), null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client);
            long now = System.currentTimeMillis();
            for (int i = 0; i < 30; i++) {
                assertTrue(db.saveCustomVisualWithLimit(
                        customRow(String.format("u_%016x", i), owner, "art" + i, now), 30), "row " + i);
            }
            assertFalse(db.saveCustomVisualWithLimit(
                    customRow(String.format("u_%016x", 30), owner, "art30", now), 30));
            assertEquals(30, db.countCustomVisualsByOwner(owner));

            var sanitized = service.registerCustomVisual(
                    UUID.randomUUID(), "Chef", "§a汚い\u0001名前§cです" + "x".repeat(40),
                    checkerPng(), 16, 16, "plate");
            // Fresh owner bypasses the full 30 above; name must be stripped and clamped.
            assertTrue(sanitized.ok(), sanitized.message());
            String dishName = sanitized.visual().dishName();
            assertFalse(dishName.contains("§"), dishName);
            assertFalse(dishName.chars().anyMatch(c -> c < 0x20), dishName);
            assertTrue(dishName.length() <= 32, dishName);
            assertTrue(dishName.startsWith("汚い名前です"), dishName);

            var fallback = service.registerCustomVisual(
                    UUID.randomUUID(), "Chef", "§a\u0002", checkerPng(), 16, 16, "plate");
            assertTrue(fallback.ok(), fallback.message());
            assertEquals("マイアート", fallback.visual().dishName());
        }
    }

    @Test
    void cooldownSurvivesJstDayRollover() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        // JST 2026-12-07 01:59:55 (effective date 2026-12-06); +6s crosses the 02:00 boundary.
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T16:59:55Z"));
        UUID owner = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("rollover.db"));
                CookingVisualAiClient client = clientWith(cfg, new AtomicBoolean(false), new AtomicInteger(), null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client, clock);
            seedRecipe(db, "ai:000000000111", owner, "Chef");
            seedRecipe(db, "ai:000000000222", owner, "Chef");
            var first = service.generateAiVisualAsync(owner, "Chef", false, "ai:000000000111", "d", "plate", false).join();
            assertTrue(first.ok(), first.message());

            clock.advanceMillis(6_000L);
            long remaining = service.visualCooldownRemainingMs(owner);
            assertTrue(remaining > 0L && remaining <= 30_000L, "remaining=" + remaining);

            var cooled = service.generateAiVisualAsync(owner, "Chef", false, "ai:000000000222", "d2", "plate", false).join();
            assertFalse(cooled.ok(), cooled.message());
            assertTrue(cooled.message().contains("クールダウン"), cooled.message());
        }
    }

    @Test
    void cooldownTimestampSampledAfterAiCall() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID owner = UUID.randomUUID();
        // Transport simulates a 35s AI response by advancing the clock mid-call.
        CookingVisualAiClient.Transport slow = (url, bearer, body, timeout) -> {
            clock.advanceMillis(35_000L);
            return new CookingVisualAiClient.Result(200, openAiEnvelope(visualContentJson()));
        };
        try (CookingDatabase db = new CookingDatabase(temp.resolve("slow-ai.db"));
                CookingVisualAiClient client = new CookingVisualAiClient(cfg, temp, null, slow, null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client, clock);
            seedRecipe(db, "ai:000000000333", owner, "Chef");
            var generated = service.generateAiVisualAsync(owner, "Chef", false, "ai:000000000333", "d", "plate", false).join();
            assertTrue(generated.ok(), generated.message());
            long lastUsed = db.getVisualDailyUsage(owner, service.dayKey()).orElseThrow().lastUsedMs();
            assertEquals(clock.millis(), lastUsed);
            assertTrue(service.visualCooldownRemainingMs(owner) > 29_000L,
                    "remaining=" + service.visualCooldownRemainingMs(owner));
        }
    }

    @Test
    void setVesselRegroundsStoredVoxelsAcrossVesselsAndLeavesEmptyVoxelJsonEmpty() throws Exception {
        CookingConfig cfg = CookingConfig.defaults();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID owner = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("set-vessel-reground.db"));
                CookingVisualAiClient client = clientWith(cfg, new AtomicBoolean(false), new AtomicInteger(), null)) {
            CookingVisualService service = new CookingVisualService(cfg, db, client, clock);
            seedRecipe(db, "ai:000000000777", owner, "Chef");

            // Start on plate with low part (y=0.145, h=0.08 -> bottom=0.105).
            String plateVoxel = CookingVisualAiClient.partsToJson(List.of(
                    new CookingVisualAiClient.VoxelPart(
                            "disc", 0.0, 0.145, 0.0, 0.30, 0.08, 0.30, 0.15, 0.0, 0.0, 0.0, 0.0, "#FFAA00", 255)));
            long now = clock.millis();
            CookingDatabase.DishVisualRow initial = new CookingDatabase.DishVisualRow(
                    "ai:000000000777", "ai", owner.toString(), "Chef", "test", "ai:000000000777",
                    new byte[] {1}, 24, 24, "plate", "#E6DFD3", "#B8AD9E", "", plateVoxel,
                    1, 0, false, now, now);
            assertTrue(db.commitAiVisualWithQuota(initial, owner, service.dayKey(), false, false, now));

            // Switch plate -> ramen: bottom must lift to ramen foodFloorY (0.325), center=0.365.
            var toRamen = service.setVessel(owner, false, "ai:000000000777", "ramen", null, null, null);
            assertTrue(toRamen.ok(), toRamen.message());
            assertEquals("ramen", toRamen.visual().vessel());
            var ramenParsed = CookingVisualAiClient.parseVisualJson(
                    "{\"vessel\":\"ramen\",\"parts\":" + toRamen.visual().voxelJson() + "}", false).orElseThrow();
            double ramenBottom = ramenParsed.parts().get(0).y()
                    - CookingVisualAiClient.partHalfExtentY(ramenParsed.parts().get(0));
            assertEquals(VesselPreset.RAMEN.foodFloorY(), ramenBottom, 1e-4);

            // Switch ramen -> plate: floating parts must land back to plate foodFloorY (0.105).
            var toPlate = service.setVessel(owner, false, "ai:000000000777", "plate", null, null, null);
            assertTrue(toPlate.ok(), toPlate.message());
            assertEquals("plate", toPlate.visual().vessel());
            var plateParsed = CookingVisualAiClient.parseVisualJson(
                    "{\"vessel\":\"plate\",\"parts\":" + toPlate.visual().voxelJson() + "}", false).orElseThrow();
            double plateBottom = plateParsed.parts().get(0).y()
                    - CookingVisualAiClient.partHalfExtentY(plateParsed.parts().get(0));
            assertEquals(VesselPreset.PLATE.foodFloorY(), plateBottom, 1e-4);

            // Custom PNG-only visual (empty voxelJson) keeps voxelJson empty on setVessel.
            var custom = service.registerCustomVisual(owner, "Chef", "pngOnly", checkerPng(), 16, 16, "plate");
            assertTrue(custom.ok(), custom.message());
            assertEquals("", custom.visual().voxelJson());
            var customRamen = service.setVessel(owner, false, custom.visual().visualKey(), "ramen", null, null, null);
            assertTrue(customRamen.ok(), customRamen.message());
            assertEquals("ramen", customRamen.visual().vessel());
            assertEquals("", customRamen.visual().voxelJson());
        }
    }
}

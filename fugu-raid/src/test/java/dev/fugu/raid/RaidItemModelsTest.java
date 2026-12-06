package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import java.util.ArrayList;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.DragType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-198 tests verifying all 31 custom item models (25 artifacts + 5 tactical + 1 raid key),
 * exclusion of Sealed Skill Tomes, PDC/model preservation across {@link RaidLootTag#clearToVanilla},
 * Peddler GUI / Showcase GUI integration, and 1-to-1 resource pack asset integrity.
 */
final class RaidItemModelsTest {
    private static final Pattern MODEL_REF = Pattern.compile("\"model\"\\s*:\\s*\"fugu_raid:item/([a-z0-9_]+)\"");
    private static final Pattern LAYER0_REF = Pattern.compile("\"layer0\"\\s*:\\s*\"fugu_raid:item/([a-z0-9_/]+)\"");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @Test
    void allTwentyFiveArtifactsReceiveDistinctModelsAndPreserveAcrossExtraction() {
        List<RaidArtifactCatalog.ArtifactSpec> specs = RaidArtifactCatalog.allSpecs();
        assertEquals(25, specs.size());
        Set<NamespacedKey> seen = new HashSet<>();
        for (RaidArtifactCatalog.ArtifactSpec spec : specs) {
            long mid = (spec.minCoins() + spec.maxCoins()) / 2L;
            RaidArtifactCatalog.RolledArtifact rolled =
                    new RaidArtifactCatalog.RolledArtifact(
                            spec, mid, mid * RaidArtifactCatalog.MINOR_PER_COIN);
            ItemStack stack = RaidArtifactItems.createArtifact(rolled, "run-b198");
            ItemMeta meta = stack.getItemMeta();
            assertNotNull(meta);
            NamespacedKey expected = new NamespacedKey(RaidItemModels.NAMESPACE, spec.id());
            assertTrue(meta.hasItemModel(), "missing itemModel on " + spec.id());
            assertEquals(expected, meta.getItemModel());
            assertTrue(seen.add(expected), "duplicate model: " + expected);
            // Glint only on Tier 4 & Tier 5 ultra-rare relics
            if (spec.tier() >= 4) {
                assertTrue(meta.hasEnchantmentGlintOverride() && meta.getEnchantmentGlintOverride());
            } else {
                assertFalse(meta.hasEnchantmentGlintOverride());
            }

            // Extraction must preserve itemModel and artifact valuation
            RaidLootTag.clearToVanilla(stack);
            assertFalse(RaidLootTag.isRaidLoot(stack));
            assertEquals(expected, stack.getItemMeta().getItemModel());
            assertEquals(rolled.valueMinor(), RaidArtifactItems.appraiseExtractedUnitMinor(stack));
        }
    }

    @Test
    void allFiveTacticalItemsAndRaidKeyReceiveModelsAndTomeRemainsUntouched() {
        ItemStack medkit = RaidTacticalItems.createMedkit("run-b198");
        ItemStack flare = RaidTacticalItems.createExtractFlare("run-b198");
        ItemStack smoke = RaidTacticalItems.createSmokeBomb("run-b198");
        ItemStack sonar = RaidTacticalItems.createSonarCompass("run-b198");
        ItemStack syringe = RaidTacticalItems.createReviveSyringe("run-b198");
        ItemStack key = RaidGimmickService.createRaidKey("run-b198", 4);

        assertEquals(RaidItemModels.TACTICAL_MEDKIT, medkit.getItemMeta().getItemModel());
        assertEquals(RaidItemModels.TACTICAL_EXTRACT_FLARE, flare.getItemMeta().getItemModel());
        assertEquals(RaidItemModels.TACTICAL_SMOKE_BOMB, smoke.getItemMeta().getItemModel());
        assertEquals(RaidItemModels.TACTICAL_SONAR_COMPASS, sonar.getItemMeta().getItemModel());
        assertEquals(RaidItemModels.TACTICAL_REVIVE_SYRINGE, syringe.getItemMeta().getItemModel());
        assertEquals(RaidItemModels.RAID_KEY, key.getItemMeta().getItemModel());

        // Sonar uses update preserves custom model
        RaidTacticalItems.updateSonarUses(sonar, 1);
        assertEquals(RaidItemModels.TACTICAL_SONAR_COMPASS, sonar.getItemMeta().getItemModel());
        assertEquals(1, RaidTacticalItems.readUses(sonar, 3));

        // Sealed Skill Tomes intentionally untouched in B-198
        ItemStack tomeNormal = RaidSealedTomeItems.createSealedTome("run-b198", 2, false);
        ItemStack tomeBoss = RaidSealedTomeItems.createSealedTome("run-b198", 3, true);
        assertFalse(tomeNormal.getItemMeta().hasItemModel());
        assertNull(tomeNormal.getItemMeta().getItemModel());
        assertFalse(tomeBoss.getItemMeta().hasItemModel());
        assertNull(tomeBoss.getItemMeta().getItemModel());
    }

    @Test
    void peddlerGuiAndShowcaseGuiPopulateCustomModelsAndBlockShowcaseSale() {
        Map<Integer, ItemStack> peddlerSlots = new HashMap<>();
        Inventory peddlerInv = fakeInventory(RaidPeddlerGui.GUI_SIZE, peddlerSlots);
        RaidPeddlerGui.populateInventory(
                peddlerInv,
                Map.of(
                        RaidPeddlerGui.OFFER_TACTICAL_PACK, 2,
                        RaidPeddlerGui.OFFER_SONAR_SYRINGE, 1,
                        RaidPeddlerGui.OFFER_RAID_KEY, 1,
                        RaidPeddlerGui.OFFER_PARTY_BUFF, 1));
        assertEquals(
                RaidItemModels.TACTICAL_MEDKIT,
                peddlerSlots.get(RaidPeddlerGui.SLOT_OFFER_TACTICAL_PACK).getItemMeta().getItemModel());
        assertEquals(
                RaidItemModels.TACTICAL_SONAR_COMPASS,
                peddlerSlots.get(RaidPeddlerGui.SLOT_OFFER_SONAR_SYRINGE).getItemMeta().getItemModel());
        assertEquals(
                RaidItemModels.RAID_KEY,
                peddlerSlots.get(RaidPeddlerGui.SLOT_OFFER_RAID_KEY).getItemMeta().getItemModel());
        assertNull(
                peddlerSlots.get(RaidPeddlerGui.SLOT_OFFER_PARTY_BUFF).getItemMeta().getItemModel());

        Map<Integer, ItemStack> showcaseSlots = new HashMap<>();
        Inventory showcaseInv = fakeInventory(RaidItemShowcaseGui.GUI_SIZE, showcaseSlots);
        RaidItemShowcaseGui.populateInventory(showcaseInv);

        Set<NamespacedKey> displayedModels = new HashSet<>();
        for (ItemStack item : showcaseSlots.values()) {
            if (item == null || !item.hasItemMeta()) {
                continue;
            }
            if (item.getItemMeta().hasItemModel()) {
                displayedModels.add(item.getItemMeta().getItemModel());
                // Showcase items must remain un-sellable (active showcase runId)
                assertEquals(0L, RaidArtifactItems.appraiseExtractedUnitMinor(item));
                assertTrue(RaidLootTag.isRaidLoot(item));
            }
        }
        assertEquals(31, displayedModels.size());
        assertEquals(Set.copyOf(RaidItemModels.allModelKeys()), displayedModels);
    }

    @Test
    void showcaseAntiAbuseBlocksNonAdminClicksDragsPeddlerAndLiveRaidUse(@TempDir Path tempDir) {
        UUID pId = UUID.fromString("00000000-0000-0000-0000-000000000198");
        List<ItemStack> granted = new ArrayList<>();
        List<String> msgs = new ArrayList<>();
        List<Inventory> opened = new ArrayList<>();
        PlayerInventory playerInv =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) -> switch (m.getName()) {
                            case "addItem" -> {
                                for (ItemStack s : (ItemStack[]) a[0]) {
                                    granted.add(s);
                                }
                                yield new HashMap<Integer, ItemStack>();
                            }
                            default -> null;
                        });
        Player nonAdmin =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) -> switch (m.getName()) {
                            case "getUniqueId" -> pId;
                            case "hasPermission" -> a.length > 0 && "fugu.raid.use".equals(a[0]);
                            case "getInventory" -> playerInv;
                            case "sendMessage" -> {
                                if (a.length > 0 && a[0] != null) {
                                    msgs.add(String.valueOf(a[0]));
                                }
                                yield null;
                            }
                            case "openInventory" -> {
                                if (a.length > 0 && a[0] instanceof Inventory inv) {
                                    opened.add(inv);
                                }
                                yield null;
                            }
                            default -> null;
                        });

        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new YamlConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService world = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidCommand cmd = new RaidCommand(world);
        assertTrue(cmd.onCommand(nonAdmin, null, "raid", new String[] {"test", "items"}));
        assertTrue(cmd.onCommand(nonAdmin, null, "raid", new String[] {"test", "items", "give"}));
        assertEquals(2, msgs.size());
        assertTrue(msgs.stream().allMatch(s -> s.contains("OPのみ")));
        assertTrue(opened.isEmpty());
        assertTrue(granted.isEmpty());

        // Verify giveShowcaseSamples tags every item with runId="showcase" (un-sellable, unusable in live run)
        Player admin =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) -> switch (m.getName()) {
                            case "getUniqueId" -> pId;
                            case "hasPermission" -> true;
                            case "getInventory" -> playerInv;
                            default -> null;
                        });
        int givenCount = RaidItemShowcaseGui.giveShowcaseSamples(admin);
        assertEquals(9, givenCount);
        assertEquals(9, granted.size());
        for (ItemStack s : granted) {
            assertEquals(RaidItemShowcaseGui.SHOWCASE_RUN_ID, RaidLootTag.runId(s));
            assertTrue(RaidLootTag.isRaidLoot(s));
            assertFalse(RaidLootTag.isCurrentRunLoot(s, "run-live-1"));
            assertEquals(0L, RaidArtifactItems.appraiseExtractedUnitMinor(s));
            assertEquals(0L, RaidArtifactItems.readCurrentRunArtifactValueMinor(s, "run-live-1"));
            if (RaidGimmickService.isRaidKey(s)) {
                assertFalse(RaidGimmickService.isCurrentRunKey(s, "run-live-1"));
            }
        }
        assertEquals(
                Integer.MIN_VALUE,
                RaidPeddlerGui.findCheapestEligibleArtifactSlot(
                        granted.toArray(new ItemStack[0]), null, "run-live-1", 100L));

        // Verify RaidLobbyGuiListener cancels every click variant and drag on Showcase GUI
        RaidLobbyService lobbySvc = new RaidLobbyService();
        RaidRunService runSvc =
                new RaidRunService(
                        plugin,
                        config,
                        world,
                        new RaidMailboxFallback(plugin),
                        new RaidRecoveryStore(tempDir.resolve("pending-recoveries.yml")));
        RaidLobbyGui lobbyGui = new RaidLobbyGui(lobbySvc, runSvc);
        RaidLobbyGuiListener listener = new RaidLobbyGuiListener(lobbySvc, lobbyGui, runSvc);
        RaidItemShowcaseHolder holder = new RaidItemShowcaseHolder(pId);
        Map<Integer, ItemStack> slots = new HashMap<>();
        Inventory topInv =
                BukkitServerTestSupport.proxy(
                        Inventory.class,
                        (m, a) -> switch (m.getName()) {
                            case "getSize" -> RaidItemShowcaseGui.GUI_SIZE;
                            case "getHolder" -> holder;
                            case "setItem" -> {
                                slots.put((Integer) a[0], (ItemStack) a[1]);
                                yield null;
                            }
                            case "getItem" -> slots.get((Integer) a[0]);
                            default -> null;
                        });
        RaidItemShowcaseGui.populateInventory(topInv);
        InventoryView view =
                BukkitServerTestSupport.proxy(
                        InventoryView.class,
                        (m, a) -> switch (m.getName()) {
                            case "getTopInventory" -> topInv;
                            case "getBottomInventory" -> playerInv;
                            case "getPlayer" -> admin;
                            case "getType" -> InventoryType.CHEST;
                            case "getItem" -> slots.get((Integer) a[0]);
                            default -> null;
                        });
        for (ClickType ct : List.of(ClickType.LEFT, ClickType.SHIFT_LEFT, ClickType.NUMBER_KEY, ClickType.DOUBLE_CLICK, ClickType.SWAP_OFFHAND)) {
            InventoryClickEvent click =
                    new InventoryClickEvent(
                            view, InventoryType.SlotType.CONTAINER, 41, ct, InventoryAction.PICKUP_ALL);
            listener.onInventoryClick(click);
            assertTrue(click.isCancelled(), "Showcase click must be cancelled for " + ct);
        }
        InventoryDragEvent drag =
                new InventoryDragEvent(
                        view, null, slots.get(41), false, Map.of(41, slots.get(41)));
        listener.onInventoryDrag(drag);
        assertTrue(drag.isCancelled(), "Showcase drag must be cancelled");
    }

    @Test
    void resourcePackContainsAllThirtyOneValidItemDefsModelsAnd16x16Pngs() throws IOException {
        List<NamespacedKey> all = RaidItemModels.allModelKeys();
        assertEquals(31, all.size());

        Path packRoot = resolvePackRoot();
        assertNotNull(packRoot, "Could not locate distribution/resourcepack/fugu-gacha/assets/fugu_raid");

        for (NamespacedKey key : all) {
            assertEquals(RaidItemModels.NAMESPACE, key.getNamespace());
            String id = key.getKey();

            Path itemDef = packRoot.resolve("items").resolve(id + ".json");
            assertTrue(Files.isRegularFile(itemDef), "Missing item definition: " + itemDef);
            String itemJson = Files.readString(itemDef, StandardCharsets.UTF_8);
            Matcher mModel = MODEL_REF.matcher(itemJson);
            assertTrue(mModel.find(), "Invalid model ref in " + itemDef + ": " + itemJson);
            assertEquals(id, mModel.group(1));

            Path modelFile = packRoot.resolve("models").resolve("item").resolve(id + ".json");
            assertTrue(Files.isRegularFile(modelFile), "Missing model JSON: " + modelFile);
            String modelJson = Files.readString(modelFile, StandardCharsets.UTF_8);
            Matcher mTex = LAYER0_REF.matcher(modelJson);
            assertTrue(mTex.find(), "Invalid layer0 texture ref in " + modelFile + ": " + modelJson);
            String texRel = mTex.group(1);

            Path pngFile = packRoot.resolve("textures").resolve("item").resolve(texRel + ".png");
            assertTrue(Files.isRegularFile(pngFile), "Missing PNG texture: " + pngFile);
            BufferedImage img = ImageIO.read(pngFile.toFile());
            assertNotNull(img, "Unreadable PNG: " + pngFile);
            assertEquals(16, img.getWidth(), "Expected 16px width: " + pngFile);
            assertEquals(16, img.getHeight(), "Expected 16px height: " + pngFile);
            int opaqueCount = 0;
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    if (((img.getRGB(x, y) >>> 24) & 0xFF) > 0) {
                        opaqueCount++;
                    }
                }
            }
            assertTrue(opaqueCount >= 32, "Sprite too sparse (" + opaqueCount + " px): " + pngFile);
        }
    }

    private static Path resolvePackRoot() {
        Path cur = Path.of(".").toAbsolutePath().normalize();
        for (int i = 0; i < 6 && cur != null; i++) {
            Path candidate =
                    cur.resolve("distribution")
                            .resolve("resourcepack")
                            .resolve("fugu-gacha")
                            .resolve("assets")
                            .resolve("fugu_raid");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            cur = cur.getParent();
        }
        return null;
    }

    private static Inventory fakeInventory(int size, Map<Integer, ItemStack> backing) {
        return BukkitServerTestSupport.proxy(
                Inventory.class,
                (m, a) -> switch (m.getName()) {
                    case "getSize" -> size;
                    case "setItem" -> {
                        backing.put((Integer) a[0], (ItemStack) a[1]);
                        yield null;
                    }
                    case "getItem" -> backing.get((Integer) a[0]);
                    default -> null;
                });
    }
}

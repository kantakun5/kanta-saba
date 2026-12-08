package dev.fugu.raid;

import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * OP-only read-only 54-slot showcase GUI displaying all 31 custom-textured Raid items
 * (25 appraised artifacts across Tiers 1..5 + 5 tactical items + 1 raid key).
 *
 * <p>All displayed and showcase-granted items carry {@link #SHOWCASE_RUN_ID} so they remain
 * strictly un-sellable at both the Lobby Exchange and Blackmarket Trader.
 */
public final class RaidItemShowcaseGui {
    public static final int GUI_SIZE = 54;
    public static final String SHOWCASE_RUN_ID = "showcase";
    public static final Component TITLE =
            Component.text("ふぐレイド アイテム図鑑 (全31種)", NamedTextColor.GOLD)
                    .decoration(TextDecoration.BOLD, true);

    public static final int SLOT_TACTICAL_MEDKIT = 7;
    public static final int SLOT_TACTICAL_SMOKE = 16;
    public static final int SLOT_TACTICAL_SONAR = 25;
    public static final int SLOT_TACTICAL_SYRINGE = 34;
    public static final int SLOT_TACTICAL_FLARE = 43;
    public static final int SLOT_RAID_KEY = 52;
    public static final int SLOT_INFO = 45;
    public static final int SLOT_CLOSE = 53;

    private RaidItemShowcaseGui() {}

    public static void open(Player player) {
        if (player == null) {
            return;
        }
        RaidItemShowcaseHolder holder = new RaidItemShowcaseHolder(player.getUniqueId());
        Inventory inv = Bukkit.createInventory(holder, GUI_SIZE, TITLE);
        holder.setInventory(inv);
        populateInventory(inv);
        player.openInventory(inv);
    }

    public static void populateInventory(Inventory inv) {
        Objects.requireNonNull(inv, "inv");
        ItemStack filler = RaidLobbyGui.fillerPane();
        for (int i = 0; i < GUI_SIZE; i++) {
            inv.setItem(i, filler);
        }

        String[] tierTitles = {
            "Tier 1 施設遺物 (¥550〜¥2,000)",
            "Tier 2 古書庫遺物 (¥1,500〜¥4,500)",
            "Tier 3 深層金庫遺物 (¥4,000〜¥10,000)",
            "Tier 4 精鋭金庫遺物 (¥8,000〜¥20,000)",
            "Tier 5 深淵聖域遺物 (¥22,000〜¥38,000)"
        };
        NamedTextColor[] tierColors = {
            NamedTextColor.WHITE,
            NamedTextColor.GREEN,
            NamedTextColor.AQUA,
            NamedTextColor.GOLD,
            NamedTextColor.LIGHT_PURPLE
        };
        Material[] tierPanes = {
            Material.LIGHT_GRAY_STAINED_GLASS_PANE,
            Material.LIME_STAINED_GLASS_PANE,
            Material.LIGHT_BLUE_STAINED_GLASS_PANE,
            Material.ORANGE_STAINED_GLASS_PANE,
            Material.PURPLE_STAINED_GLASS_PANE
        };

        for (int tier = 1; tier <= 5; tier++) {
            int rowStart = (tier - 1) * 9;
            inv.setItem(
                    rowStart,
                    labelPane(tierPanes[tier - 1], tierTitles[tier - 1], tierColors[tier - 1]));
            List<RaidArtifactCatalog.ArtifactSpec> specs = RaidArtifactCatalog.specsForTier(tier);
            for (int col = 0; col < specs.size() && col < 5; col++) {
                RaidArtifactCatalog.ArtifactSpec spec = specs.get(col);
                long midCoins = (spec.minCoins() + spec.maxCoins()) / 2L;
                RaidArtifactCatalog.RolledArtifact rolled =
                        new RaidArtifactCatalog.RolledArtifact(
                                spec, midCoins, midCoins * RaidArtifactCatalog.MINOR_PER_COIN);
                inv.setItem(rowStart + 1 + col, RaidArtifactItems.createArtifact(rolled, SHOWCASE_RUN_ID));
            }
        }

        inv.setItem(SLOT_TACTICAL_MEDKIT, RaidTacticalItems.createMedkit(SHOWCASE_RUN_ID));
        inv.setItem(SLOT_TACTICAL_SMOKE, RaidTacticalItems.createSmokeBomb(SHOWCASE_RUN_ID));
        inv.setItem(SLOT_TACTICAL_SONAR, RaidTacticalItems.createSonarCompass(SHOWCASE_RUN_ID));
        inv.setItem(SLOT_TACTICAL_SYRINGE, RaidTacticalItems.createReviveSyringe(SHOWCASE_RUN_ID));
        inv.setItem(SLOT_TACTICAL_FLARE, RaidTacticalItems.createExtractFlare(SHOWCASE_RUN_ID));
        inv.setItem(SLOT_RAID_KEY, RaidGimmickService.createRaidKey(SHOWCASE_RUN_ID, 4));

        inv.setItem(
                SLOT_INFO,
                infoItem(
                        Material.KNOWLEDGE_BOOK,
                        "レイド専用テクスチャ (31種)",
                        NamedTextColor.YELLOW,
                        List.of(
                                "左 5列: 換金お宝 25種 (Tier 1〜5)",
                                "右列: 戦術アイテム 5種 ＋ レイド鍵",
                                "閲覧専用（持ち出し・換金不可）")));
        inv.setItem(SLOT_CLOSE, closeButton());
    }

    /** Grants a non-sellable showcase sample set to OP for held-in-hand inspection. */
    public static int giveShowcaseSamples(Player player) {
        if (player == null || player.getInventory() == null) {
            return 0;
        }
        List<ItemStack> samples =
                List.of(
                        sampleArtifact("t1_brass_gyro"),
                        sampleArtifact("t2_silver_astrolabe"),
                        sampleArtifact("t3_vault_crown"),
                        sampleArtifact("t4_astral_star"),
                        sampleArtifact("t5_singularity_core"),
                        RaidTacticalItems.createMedkit(SHOWCASE_RUN_ID),
                        RaidTacticalItems.createSonarCompass(SHOWCASE_RUN_ID),
                        RaidTacticalItems.createReviveSyringe(SHOWCASE_RUN_ID),
                        RaidGimmickService.createRaidKey(SHOWCASE_RUN_ID, 4));
        int granted = 0;
        for (ItemStack item : samples) {
            if (item == null) {
                continue;
            }
            if (player.getInventory().addItem(item).isEmpty()) {
                granted++;
            }
        }
        return granted;
    }

    private static ItemStack sampleArtifact(String id) {
        RaidArtifactCatalog.ArtifactSpec spec = RaidArtifactCatalog.findById(id);
        if (spec == null) {
            return null;
        }
        long mid = (spec.minCoins() + spec.maxCoins()) / 2L;
        return RaidArtifactItems.createArtifact(
                new RaidArtifactCatalog.RolledArtifact(
                        spec, mid, mid * RaidArtifactCatalog.MINOR_PER_COIN),
                SHOWCASE_RUN_ID);
    }

    private static ItemStack labelPane(Material material, String title, NamedTextColor color) {
        ItemStack pane = new ItemStack(material);
        ItemMeta meta = pane.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text(title, color)
                            .decoration(TextDecoration.ITALIC, false)
                            .decoration(TextDecoration.BOLD, true));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            pane.setItemMeta(meta);
        }
        return pane;
    }

    private static ItemStack infoItem(
            Material material, String title, NamedTextColor color, List<String> loreLines) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    loreLines.stream()
                            .map(
                                    s ->
                                            (Component)
                                                    Component.text(s, NamedTextColor.GRAY)
                                                            .decoration(TextDecoration.ITALIC, false))
                            .toList());
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack closeButton() {
        ItemStack stack = new ItemStack(Material.BARRIER);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("閉じる", NamedTextColor.RED).decoration(TextDecoration.ITALIC, false));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            meta.getPersistentDataContainer()
                    .set(RaidLobbyGui.ACTION_KEY, PersistentDataType.STRING, "close");
            stack.setItemMeta(meta);
        }
        return stack;
    }
}

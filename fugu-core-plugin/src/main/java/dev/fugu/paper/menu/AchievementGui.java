package dev.fugu.paper.menu;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.paper.reward.AchievementRewardService;
import dev.fugu.vault.VaultAmountConverter;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class AchievementGui {
    public static final Component TITLE =
            Component.text("実績報酬", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final String CLOSE = "close";
    static final String LIST_PREFIX = "list:";

    private static final List<String> CATEGORIES =
            List.of("story", "adventure", "nether", "end", "husbandry", "guide");

    private final JavaPlugin plugin;
    private final AchievementRewardService service;
    private final int currencyScale;
    private final NamespacedKey actionKey;

    public AchievementGui(JavaPlugin plugin, AchievementRewardService service, int currencyScale) {
        this.plugin = plugin;
        this.service = service;
        this.currencyScale = currencyScale;
        this.actionKey = new NamespacedKey(plugin, "ach_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        MenuItems.fill(inv);
        List<AchievementRewardService.Entry> entries = service.snapshot(player);
        Map<String, int[]> byCat = new LinkedHashMap<>();
        int done = 0;
        long earnedMinor = 0L;
        for (AchievementRewardService.Entry entry : entries) {
            int[] counts = byCat.computeIfAbsent(entry.category(), k -> new int[2]);
            counts[1]++;
            if (entry.completed()) {
                counts[0]++;
                done++;
                earnedMinor += entry.coinMinor();
            }
        }
        inv.setItem(
                4,
                MenuItems.button(
                        actionKey,
                        Material.GOLDEN_HELMET,
                        "noop",
                        "実績報酬",
                        NamedTextColor.YELLOW,
                        List.of(
                                "合計 " + done + "/" + entries.size(),
                                "獲得済 " + formatCoin(earnedMinor) + " コイン",
                                "カテゴリをクリックで一覧")));
        int[] slots = {10, 11, 12, 13, 14, 15};
        int i = 0;
        for (String category : CATEGORIES) {
            int[] counts = byCat.getOrDefault(category, new int[] {0, 0});
            inv.setItem(
                    slots[i++],
                    MenuItems.button(
                            actionKey,
                            icon(category),
                            LIST_PREFIX + category,
                            AchievementRewardService.categoryLabel(category),
                            NamedTextColor.AQUA,
                            List.of(counts[0] + "/" + counts[1], "クリックでチャット一覧")));
        }
        inv.setItem(
                26,
                MenuItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
        player.openInventory(inv);
        try {
            AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH2_ACHIEVEMENTS);
        } catch (Throwable ignored) {
            // guide is optional; never affect the primary action
        }
    }

    static Material icon(String category) {
        return switch (category) {
            case "story" -> Material.GRASS_BLOCK;
            case "adventure" -> Material.MAP;
            case "nether" -> Material.NETHERRACK;
            case "end" -> Material.END_STONE;
            case "husbandry" -> Material.WHEAT;
            case "guide" -> Material.COMPASS;
            default -> Material.BOOK;
        };
    }

    private String formatCoin(long coinMinor) {
        BigDecimal major = VaultAmountConverter.toMajorExact(coinMinor, currencyScale);
        return major.stripTrailingZeros().toPlainString();
    }

    public String readAction(ItemStack stack) {
        return MenuItems.read(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}

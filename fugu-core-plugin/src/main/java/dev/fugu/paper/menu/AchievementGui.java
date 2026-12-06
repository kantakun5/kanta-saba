package dev.fugu.paper.menu;

import dev.fugu.paper.reward.AchievementRewardService;
import dev.fugu.vault.VaultAmountConverter;
import java.math.BigDecimal;
import java.util.ArrayList;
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
    static final String ACTION_CATEGORIES = "categories";
    static final String LIST_PREFIX = "list:";
    static final String PAGE_PREFIX = "page:";
    static final int PAGE_SIZE = 45;

    private static final List<String> CATEGORIES =
            List.of("story", "adventure", "nether", "end", "husbandry");

    public record PageSlice(
            List<AchievementRewardService.Entry> entries,
            int page,
            int totalPages,
            int totalEntries,
            int completedEntries) {}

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
        Holder holder = new Holder(null, 0);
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
                                "カテゴリをクリックで実績一覧を表示")));
        int[] slots = {11, 12, 13, 14, 15};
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
                            List.of(counts[0] + "/" + counts[1], "クリックで実績一覧を表示")));
        }
        inv.setItem(
                26,
                MenuItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
        player.openInventory(inv);
    }

    public void openCategory(Player player, String category, int requestedPage) {
        String safeCategory =
                category == null || category.isBlank() ? "story" : category.trim().toLowerCase(java.util.Locale.ROOT);
        List<AchievementRewardService.Entry> entries = service.snapshot(player, safeCategory);
        PageSlice slice = slicePage(entries, requestedPage, PAGE_SIZE);

        Holder holder = new Holder(safeCategory, slice.page());
        Component title =
                Component.text(
                                "実績報酬 - " + AchievementRewardService.categoryLabel(safeCategory),
                                NamedTextColor.GOLD)
                        .decoration(TextDecoration.BOLD, true);
        Inventory inv = Bukkit.createInventory(holder, 54, title);
        holder.inventory = inv;
        MenuItems.fill(inv);

        if (slice.entries().isEmpty()) {
            inv.setItem(
                    22,
                    MenuItems.button(
                            actionKey,
                            Material.PAPER,
                            "noop",
                            "該当する実績がありません",
                            NamedTextColor.GRAY,
                            List.of()));
        } else {
            for (int i = 0; i < slice.entries().size(); i++) {
                inv.setItem(i, achievementItem(slice.entries().get(i)));
            }
        }

        if (slice.page() > 0) {
            inv.setItem(
                    45,
                    MenuItems.button(
                            actionKey,
                            Material.ARROW,
                            PAGE_PREFIX + (slice.page() - 1),
                            "前のページ",
                            NamedTextColor.AQUA,
                            List.of(slice.page() + " / " + slice.totalPages())));
        }
        inv.setItem(
                48,
                MenuItems.button(
                        actionKey,
                        Material.OAK_DOOR,
                        ACTION_CATEGORIES,
                        "カテゴリ一覧へ戻る",
                        NamedTextColor.YELLOW,
                        List.of()));
        inv.setItem(
                49,
                MenuItems.button(
                        actionKey,
                        Material.BOOK,
                        "noop",
                        AchievementRewardService.categoryLabel(safeCategory),
                        NamedTextColor.GOLD,
                        List.of(
                                "ページ: " + (slice.page() + 1) + " / " + slice.totalPages(),
                                "達成: " + slice.completedEntries() + " / " + slice.totalEntries())));
        if (slice.page() + 1 < slice.totalPages()) {
            inv.setItem(
                    50,
                    MenuItems.button(
                            actionKey,
                            Material.ARROW,
                            PAGE_PREFIX + (slice.page() + 1),
                            "次のページ",
                            NamedTextColor.AQUA,
                            List.of((slice.page() + 2) + " / " + slice.totalPages())));
        }
        inv.setItem(
                53,
                MenuItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
        player.openInventory(inv);
    }

    private ItemStack achievementItem(AchievementRewardService.Entry entry) {
        String name = AchievementRewardService.displayName(entry.advancementKey());
        String prefix = entry.completed() ? "✔ " : "○ ";
        NamedTextColor color = entry.completed() ? NamedTextColor.GREEN : NamedTextColor.GRAY;
        Material mat = entry.completed() ? Material.EMERALD : Material.PAPER;
        List<String> lore = new ArrayList<>();
        lore.add(entry.completed() ? "状態: 達成済" : "状態: 未達成");
        lore.add("コイン報酬: " + formatCoin(entry.coinMinor()) + " コイン");
        if (entry.hasTicket()) {
            lore.add("チケット報酬: " + entry.ticketRarity().rarityLabel() + " ×" + entry.ticketCount());
        }
        return MenuItems.button(actionKey, mat, "noop", prefix + name, color, lore, entry.completed());
    }

    static PageSlice slicePage(
            List<AchievementRewardService.Entry> entries, int requestedPage, int pageSize) {
        List<AchievementRewardService.Entry> source = entries == null ? List.of() : entries;
        int size = Math.max(1, pageSize);
        int total = source.size();
        int completed = 0;
        for (AchievementRewardService.Entry e : source) {
            if (e.completed()) {
                completed++;
            }
        }
        int totalPages = Math.max(1, (total + size - 1) / size);
        int page = Math.max(0, Math.min(requestedPage, totalPages - 1));
        int from = page * size;
        int to = Math.min(total, from + size);
        List<AchievementRewardService.Entry> slice =
                from < to ? List.copyOf(source.subList(from, to)) : List.of();
        return new PageSlice(slice, page, totalPages, total, completed);
    }

    static Material icon(String category) {
        return switch (category) {
            case "story" -> Material.GRASS_BLOCK;
            case "adventure" -> Material.MAP;
            case "nether" -> Material.NETHERRACK;
            case "end" -> Material.END_STONE;
            case "husbandry" -> Material.WHEAT;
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
        private final String category;
        private final int page;
        private Inventory inventory;

        Holder(String category, int page) {
            this.category = category;
            this.page = page;
        }

        public String category() {
            return category;
        }

        public int page() {
            return page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}

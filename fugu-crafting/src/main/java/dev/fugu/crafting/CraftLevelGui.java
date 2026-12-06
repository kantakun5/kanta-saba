package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Non-mod vanilla chest GUI for {@code /craftlevel}. */
final class CraftLevelGui implements Listener {
    private static final Component TITLE =
            Component.text("作業台レベル・付加ガイド", NamedTextColor.GOLD)
                    .decoration(TextDecoration.BOLD, true);
    private static final String ACT_CLOSE = "close";

    private final FuguCraftingPlugin plugin;
    private final CraftTables tables;
    private final PlayerCraftProgress progress;
    private final NamespacedKey actionKey;

    CraftLevelGui(
            FuguCraftingPlugin plugin, CraftTables tables, PlayerCraftProgress progress) {
        this.plugin = plugin;
        this.tables = tables;
        this.progress = progress;
        this.actionKey = new NamespacedKey(plugin, "craftlevel_gui_act");
    }

    void open(Player player) {
        Holder holder = new Holder(player.getUniqueId());
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        paint(player, inv);
        player.openInventory(inv);
    }

    private void paint(Player player, Inventory inv) {
        ItemStack filler = filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        int count = progress.count(player);
        int[] thresholds = tables.thresholds();
        int level = CraftLevel.level(count, thresholds);
        int toNext = CraftLevel.craftsToNext(count, thresholds);
        double[] weights = tables.weightsFor(level);
        double total = 0.0;
        for (double w : weights) {
            total += Math.max(0.0, w);
        }
        if (total <= 0.0) {
            total = 1.0;
        }

        List<String> statusLore = new ArrayList<>();
        statusLore.add("累計クラフト数: " + count + " 個");
        statusLore.add(level >= 5 ? "最大レベルに到達済み" : "次の Lv." + (level + 1) + " まであと " + toNext + " 個");
        for (int i = 0; i < thresholds.length; i++) {
            statusLore.add("Lv." + (i + 1) + ": " + thresholds[i] + " 個〜");
        }
        inv.setItem(
                4,
                icon(
                        Material.SMITHING_TABLE,
                        "noop",
                        level >= 5 ? "作業台レベル: Lv.5（最大）" : "作業台レベル: Lv." + level,
                        NamedTextColor.GOLD,
                        statusLore));

        inv.setItem(
                10,
                icon(
                        Material.WRITABLE_BOOK,
                        "noop",
                        "基本ルール",
                        NamedTextColor.YELLOW,
                        List.of(
                                "作業台で武器・道具・防具を作ると付加が付く",
                                "付加効果は 1〜2 個（同じ効果の重複なし）",
                                "作るほどレベルが上がり高レアが出やすくなる")));

        inv.setItem(
                11,
                icon(
                        Material.ANVIL,
                        "noop",
                        "金床継承ルール",
                        NamedTextColor.AQUA,
                        List.of("金床では左側の付加が残る", "修繕・改名・エンチャント合成も左側を優先")));

        List<String> rarityLore = new ArrayList<>();
        for (Rarity rarity : Rarity.values()) {
            double pct = (weights[rarity.ordinal()] / total) * 100.0;
            rarityLore.add(
                    CraftTexts.rarityName(rarity)
                            + ": "
                            + String.format(Locale.ROOT, "%.1f%%", pct)
                            + " (" + tables.slots(rarity) + "枠)");
        }
        inv.setItem(
                12,
                icon(Material.NETHER_STAR, "noop", "レアリティ排出率 (Lv." + level + ")", NamedTextColor.LIGHT_PURPLE, rarityLore));

        inv.setItem(19, affixIcon(AffixKind.ATTACK, Material.IRON_SWORD));
        inv.setItem(20, affixIcon(AffixKind.MINING, Material.DIAMOND_PICKAXE));
        inv.setItem(21, affixIcon(AffixKind.DURABILITY, Material.SHIELD));
        inv.setItem(22, affixIcon(AffixKind.MOVE, Material.LEATHER_BOOTS));
        inv.setItem(23, affixIcon(AffixKind.FALL, Material.FEATHER));
        inv.setItem(24, affixIcon(AffixKind.LUCK, Material.EMERALD));

        inv.setItem(
                26,
                icon(
                        Material.BARRIER,
                        ACT_CLOSE,
                        "閉じる",
                        NamedTextColor.RED,
                        List.of("メニューへ戻る / 閉じる")));
    }

    private ItemStack affixIcon(AffixKind kind, Material mat) {
        return icon(
                mat,
                "noop",
                CraftTexts.affixName(kind),
                NamedTextColor.GREEN,
                List.of(
                        CraftingHubPanelProvider.affixGuideText(kind),
                        "倍率 (C/U/R/E/L): " + CraftingHubPanelProvider.affixPercentSummary(tables, kind)));
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        String action = readAction(event.getCurrentItem());
        if (ACT_CLOSE.equals(action)) {
            player.closeInventory();
            try {
                plugin.getServer()
                        .getScheduler()
                        .runTask(
                                plugin,
                                () -> {
                                    if (player.isOnline()
                                            && plugin.getServer()
                                                    .getPluginManager()
                                                    .isPluginEnabled("FuguCommandHub")) {
                                        player.performCommand("menu");
                                    }
                                });
            } catch (RuntimeException ignored) {
                // Ignore during shutdown.
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    private String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(actionKey, PersistentDataType.STRING);
    }

    private ItemStack icon(
            Material material, String action, String title, NamedTextColor color, List<String> loreLines) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            for (String line : loreLines) {
                if (line != null && !line.isBlank()) {
                    lore.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
                }
            }
            meta.lore(lore);
            if (action != null && !action.isBlank()) {
                meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack filler() {
        ItemStack pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = pane.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
            pane.setItemMeta(meta);
        }
        return pane;
    }

    static final class Holder implements InventoryHolder {
        final UUID playerId;
        Inventory inventory;

        Holder(UUID playerId) {
            this.playerId = playerId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}

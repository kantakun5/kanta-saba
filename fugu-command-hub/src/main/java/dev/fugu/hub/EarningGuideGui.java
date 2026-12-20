package dev.fugu.hub;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaAvailabilitySpi;
import dev.fugu.hub.EarningGuideCatalog.Card;
import dev.fugu.hub.EarningGuideCatalog.Tab;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 6-tab interactive 54-slot chest GUI for the in-game earning guide ({@code /kasegi}). */
public final class EarningGuideGui {
    public static final Component TITLE =
            Component.text("サーバー総合ガイド（歩き方＆稼ぎ方）", NamedTextColor.DARK_GRAY);
    static final String ACTION_TAB_PREFIX = "tab:";
    static final String ACTION_CMD_PREFIX = "cmd:";
    static final String ACTION_MENU = "menu";
    static final String ACTION_CLOSE = "close";

    private final JavaPlugin plugin;
    private final NamespacedKey actionKey;

    public EarningGuideGui(JavaPlugin plugin) {
        this.plugin = plugin;
        this.actionKey = new NamespacedKey(plugin, "earning_guide_action");
    }

    public void open(Player player, Tab initialTab) {
        Tab tab = initialTab == null ? Tab.WALK : initialTab;
        Holder holder = new Holder(tab);
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, inv, tab);
        player.openInventory(inv);
        try {
            AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH1_KASEGI);
        } catch (Throwable ignored) {
            // guide is optional; never affect the primary action
        }
    }

    public void switchTab(Player player, Holder holder, Tab tab) {
        if (holder == null || holder.inventory == null || tab == null) {
            return;
        }
        holder.activeTab = tab;
        fill(player, holder.inventory, tab);
        player.updateInventory();
    }

    private void fill(Player player, Inventory inv, Tab activeTab) {
        ItemStack filler = GuiUtil.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        // Top navigation row (6 tabs + overview emblem)
        inv.setItem(
                0,
                GuiUtil.button(
                        actionKey,
                        Material.BOOK,
                        "noop",
                        "サーバー総合ガイド（歩き方＆稼ぎ方）",
                        NamedTextColor.GOLD,
                        List.of("上のタブで段階を切替", "各カードをクリックで即起動！")));
        for (Tab tab : Tab.values()) {
            boolean selected = tab == activeTab;
            ItemStack tabBtn =
                    GuiUtil.button(
                            actionKey,
                            resolveMaterial(tab.iconMaterial()),
                            ACTION_TAB_PREFIX + tab.key(),
                            (selected ? "▶ " : "") + tab.label(),
                            selected ? NamedTextColor.GOLD : NamedTextColor.YELLOW,
                            List.of(tab.subtitle(), selected ? "表示中" : "クリックで切替"));
            if (selected) {
                ItemMeta meta = tabBtn.getItemMeta();
                meta.addEnchant(Enchantment.UNBREAKING, 1, true);
                meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
                tabBtn.setItemMeta(meta);
            }
            inv.setItem(tab.navSlot(), tabBtn);
        }

        // Guide cards for the active tab
        for (Card card : EarningGuideCatalog.cardsFor(activeTab)) {
            boolean available = isCommandAvailable(player, card.plugin(), card.command());
            List<String> lore = new ArrayList<>();
            if (card.tag() != null && !card.tag().isBlank()) {
                lore.add("【" + card.tag() + "】");
            }
            lore.addAll(card.lines());
            if (card.command() != null && !card.command().isBlank()) {
                lore.add("");
                lore.add(available ? "▶ クリックで /" + card.command() + " を開く" : "※ 現在この機能は停止中です");
            }
            String action = available && card.command() != null && !card.command().isBlank()
                    ? ACTION_CMD_PREFIX + card.command()
                    : "noop";
            inv.setItem(
                    card.slot(),
                    GuiUtil.button(
                            actionKey,
                            resolveMaterial(card.material()),
                            action,
                            card.title(),
                            available ? NamedTextColor.AQUA : NamedTextColor.GRAY,
                            lore));
        }

        // Bottom bar
        inv.setItem(
                45,
                GuiUtil.button(
                        actionKey,
                        Material.ARROW,
                        ACTION_MENU,
                        "← ふぐメニューへ戻る",
                        NamedTextColor.YELLOW,
                        List.of("/menu を開く")));
        inv.setItem(
                49,
                GuiUtil.button(
                        actionKey,
                        Material.LANTERN,
                        "noop",
                        activeTab.label(),
                        NamedTextColor.GOLD,
                        List.of(
                                activeTab.subtitle(),
                                "コマンド: /kasegi [walk|beginner|mid|endgame|daily|spend]")));
        inv.setItem(
                53,
                GuiUtil.button(
                        actionKey,
                        Material.BARRIER,
                        ACTION_CLOSE,
                        "閉じる",
                        NamedTextColor.RED,
                        List.of("ガイドを閉じる")));
    }

    private static Material resolveMaterial(String name) {
        if (name == null || name.isBlank()) {
            return Material.PAPER;
        }
        try {
            return Material.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return Material.PAPER;
        }
    }

    /**
     * B-304: {@code hub} カードはプラグイン有効化に加え、広場実効可用性と
     * {@code fugu.plaza.use} 権限を満たすときのみ有効（OFF 時は「停止中」表示に縮退する）。
     */
    static boolean hubGateAllows(PlazaAvailabilitySpi spi, UUID playerId, boolean hasPlazaPermission) {
        try {
            return spi != null
                    && playerId != null
                    && hasPlazaPermission
                    && spi.isPlazaAvailable()
                    && spi.isPlazaAvailableFor(playerId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static PlazaAvailabilitySpi loadPlazaSpi() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(PlazaAvailabilitySpi.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** クリック時再検証でも使う広場可用判定（サーバー未起動・例外時は Fail-Closed）。 */
    static boolean isHubCommandAvailable(Player player) {
        if (player == null) {
            return false;
        }
        try {
            Plugin other = Bukkit.getPluginManager().getPlugin("FuguPlayerUx");
            if (other == null || !other.isEnabled()) {
                return false;
            }
            return hubGateAllows(
                    loadPlazaSpi(),
                    player.getUniqueId(),
                    player.hasPermission(AdventurePlazaConstants.PERM_USE));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isCommandAvailable(Player player, String pluginName, String command) {
        if (command == null || command.isBlank()) {
            return false;
        }
        if ("hub".equals(command)) {
            return isHubCommandAvailable(player);
        }
        if (pluginName != null && !pluginName.isBlank()) {
            Plugin other = Bukkit.getPluginManager().getPlugin(pluginName);
            return other != null && other.isEnabled();
        }
        String root = command.split(" ")[0].toLowerCase(Locale.ROOT);
        return Bukkit.getPluginCommand(root) != null || Bukkit.getCommandMap().getCommand(root) != null;
    }

    public String readAction(ItemStack stack) {
        return GuiUtil.readAction(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private Tab activeTab;

        Holder(Tab activeTab) {
            this.activeTab = activeTab;
        }

        public Tab activeTab() {
            return activeTab;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}

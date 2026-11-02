package dev.fugu.hub;

import java.util.List;
import java.util.Locale;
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
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

public final class HubGui {
    public static final Component TITLE =
            Component.text("ふぐメニュー", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    private final JavaPlugin plugin;
    private final NamespacedKey actionKey;

    public HubGui(JavaPlugin plugin) {
        this.plugin = plugin;
        this.actionKey = new NamespacedKey(plugin, "hub_action");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player) {
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Holder) {
            fill(player, player.getOpenInventory().getTopInventory());
        }
    }

    private void fill(Player player, Inventory inv) {
        ItemStack filler = GuiUtil.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        int pending = 0;
        Holder holder = inv.getHolder() instanceof Holder h ? h : null;
        if (Bukkit.getPluginManager().isPluginEnabled("FuguCore")) {
            pending = MailboxIcons.pendingCount(player);
            if (pending == MailboxIcons.UNKNOWN && holder != null && !holder.retryScheduled) {
                holder.retryScheduled = true;
                Bukkit.getScheduler()
                        .runTaskLater(
                                plugin,
                                () -> {
                                    holder.retryScheduled = false;
                                    if (player.isOnline()) {
                                        refresh(player);
                                    }
                                },
                                20L);
            }
        }
        for (HubCatalog.Entry entry : HubCatalog.entries()) {
            if (!visible(player, entry)) {
                continue;
            }
            Material material;
            try {
                material = Material.valueOf(entry.material());
            } catch (IllegalArgumentException ex) {
                material = Material.PAPER;
            }
            NamedTextColor color =
                    "close".equals(entry.command())
                            ? NamedTextColor.RED
                            : entry.command().isBlank() ? NamedTextColor.YELLOW : NamedTextColor.AQUA;
            String action = entry.command().isBlank() ? "noop" : entry.command();
            if ("fugu claim".equals(entry.command())) {
                inv.setItem(entry.slot(), MailboxIcons.claimButton(actionKey, pending));
                continue;
            }
            if ("fugu mailbox".equals(entry.command())) {
                inv.setItem(entry.slot(), MailboxIcons.listButton(actionKey, pending));
                continue;
            }
            inv.setItem(
                    entry.slot(),
                    GuiUtil.button(
                            actionKey,
                            material,
                            action,
                            entry.title(),
                            color,
                            List.of(entry.lore(), entry.command().isBlank() ? "" : "クリックで実行")));
        }
    }

    static boolean visible(Player player, HubCatalog.Entry entry) {
        boolean pluginBacked = entry.plugin() != null && !entry.plugin().isBlank();
        if (pluginBacked) {
            Plugin other = Bukkit.getPluginManager().getPlugin(entry.plugin());
            if (other == null || !other.isEnabled()) {
                return false;
            }
        }
        if (entry.permission() != null
                && !entry.permission().isBlank()
                && !player.hasPermission(entry.permission())) {
            return false;
        }
        if (entry.command() == null
                || entry.command().isBlank()
                || "close".equals(entry.command())
                || "noop".equals(entry.command())) {
            return true;
        }
        if (pluginBacked) {
            // Paper Brigadier commands (for example FuguSoundboard's /soundboard)
            // are not visible through Bukkit.getPluginCommand. The enabled-plugin
            // check above is the source of truth for these buttons.
            return true;
        }
        String root = entry.command().split(" ")[0].toLowerCase(Locale.ROOT);
        return Bukkit.getPluginCommand(root) != null
                || Bukkit.getCommandMap().getCommand(root) != null;
    }

    public String readAction(ItemStack stack) {
        return GuiUtil.readAction(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private boolean retryScheduled;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}

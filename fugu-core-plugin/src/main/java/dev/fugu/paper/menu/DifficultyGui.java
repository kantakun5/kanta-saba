package dev.fugu.paper.menu;

import dev.fugu.core.difficulty.ServerDayCore;
import dev.fugu.paper.difficulty.MobDayCap;
import dev.fugu.paper.difficulty.ServerDayService;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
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

public final class DifficultyGui {
    public static final Component TITLE =
            Component.text("稼働日", NamedTextColor.DARK_RED).decoration(TextDecoration.BOLD, true);

    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final ServerDayService service;
    private final MobDayCap scaling;
    private final NamespacedKey actionKey;

    public DifficultyGui(JavaPlugin plugin, ServerDayService service, MobDayCap scaling) {
        this.plugin = plugin;
        this.service = service;
        this.scaling = Objects.requireNonNull(scaling, "scaling");
        this.actionKey = new NamespacedKey(plugin, "diff_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        MenuItems.fill(inv);
        ServerDayCore.State s = service.snapshot();
        long remMs = ServerDayCore.MS_PER_DAY - (s.cumulativeUptimeMs() % ServerDayCore.MS_PER_DAY);
        if (remMs == ServerDayCore.MS_PER_DAY) {
            remMs = 0L;
        }
        long remH = remMs / (60L * 60L * 1000L);
        long remM = (remMs / (60L * 1000L)) % 60L;
        inv.setItem(
                13,
                MenuItems.button(
                        actionKey,
                        Material.CLOCK,
                        "noop",
                        "Day " + s.currentDay(),
                        NamedTextColor.GOLD,
                        List.of(
                                scaling.statusLine(s.currentDay()),
                                String.format(Locale.ROOT, "次の日まで 約 %dh %dm", remH, remM),
                                "停止中は進まない / /time set 無効")));
        inv.setItem(
                22,
                MenuItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
        player.openInventory(inv);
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

package dev.fugu.servershop;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

/** Softdepend on FuguGacha Common ticket shop (D-026). */
final class TicketSoftDep {
    private TicketSoftDep() {}

    static boolean available() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguGacha");
        return plugin != null && plugin.isEnabled();
    }

    static void buyCommon(Player player, int amount) {
        buyCommon(player, amount, null);
    }

    static void buyCommon(Player player, int amount, Runnable after) {
        var svc = service();
        if (svc == null) {
            player.sendMessage(Component.text("ガチャが有効ではありません", NamedTextColor.RED));
            if (after != null) {
                after.run();
            }
            return;
        }
        svc.buyCommonTickets(player, amount, after);
    }

    static int remainingToday(UUID playerId) {
        var svc = service();
        if (svc == null) {
            return 0;
        }
        return Math.max(0, svc.dailyCap() - svc.boughtToday(playerId));
    }

    static int dailyCap() {
        var svc = service();
        return svc == null ? 5 : svc.dailyCap();
    }

    static long unitCostMinor() {
        var svc = service();
        return svc == null ? 10_000L : svc.unitCostMinor();
    }

    static String unitCostLabel() {
        var svc = service();
        return svc == null ? "100.00" : svc.formatMinor(svc.unitCostMinor());
    }

    static ItemStack displayIcon() {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text("ガチャチケット", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false)
                        .append(Component.text(" [", NamedTextColor.DARK_GRAY)
                                .decoration(TextDecoration.ITALIC, false))
                        .append(Component.text("コモン", NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false))
                        .append(Component.text("]", NamedTextColor.DARK_GRAY)
                                .decoration(TextDecoration.ITALIC, false)));
        meta.setCustomModelData(10001);
        stack.setItemMeta(meta);
        return stack;
    }

    static List<Component> extraLore(Player player) {
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("Common のみ店売り（D-026）", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text(
                        "1枚  "
                                + unitCostLabel()
                                + " ふぐコイン",
                        NamedTextColor.GREEN)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text(
                        "今日 "
                                + (dailyCap() - remainingToday(player.getUniqueId()))
                                + "/"
                                + dailyCap()
                                + "（上限 "
                                + dailyCap()
                                + "）",
                        NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
        return lore;
    }

    private static dev.fugu.gacha.GachaTicketShopService service() {
        if (!available()) {
            return null;
        }
        return Bukkit.getServicesManager().load(dev.fugu.gacha.GachaTicketShopService.class);
    }
}

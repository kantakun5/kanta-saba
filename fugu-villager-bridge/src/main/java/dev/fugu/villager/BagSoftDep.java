package dev.fugu.villager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

/** Softdepend on FuguBags. Class refs to bag types are only reached when that plugin is enabled. */
final class BagSoftDep {
    private BagSoftDep() {}

    static boolean available() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguBags");
        return plugin != null && plugin.isEnabled();
    }

    static boolean isBag(ItemStack stack) {
        var svc = service();
        return svc != null && svc.isBag(stack);
    }

    static boolean isFilledBag(ItemStack stack) {
        var svc = service();
        return svc != null && svc.isFilledBag(stack);
    }

    static boolean isEmptyBag(ItemStack stack) {
        var svc = service();
        return svc != null && svc.isEmptyBag(stack);
    }

    static String rarityName(ItemStack stack) {
        var svc = service();
        return svc == null ? null : svc.rarityName(stack);
    }

    static ItemStack createEmptyBag(String rarity) {
        var svc = service();
        return svc == null ? null : svc.createEmptyBag(rarity);
    }

    static boolean retireIfEmpty(ItemStack stack) {
        var svc = service();
        return svc != null && svc.retireIfEmpty(stack);
    }

    static ItemStack displayIcon(String rarity) {
        ItemStack stack = new ItemStack(Material.BUNDLE);
        if (!available() || rarity == null) {
            return stack;
        }
        dev.fugu.bags.BagRarity parsed = dev.fugu.bags.BagRarity.parse(rarity).orElse(null);
        if (parsed == null) {
            return stack;
        }
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text("バックパック", parsed.color())
                        .decoration(TextDecoration.ITALIC, false)
                        .append(
                                Component.text(" [", NamedTextColor.DARK_GRAY)
                                        .decoration(TextDecoration.ITALIC, false))
                        .append(
                                Component.text(parsed.jaName(), parsed.color())
                                        .decoration(TextDecoration.ITALIC, false))
                        .append(
                                Component.text("]", NamedTextColor.DARK_GRAY)
                                        .decoration(TextDecoration.ITALIC, false)));
        List<Component> lore = new ArrayList<>();
        lore.add(
                Component.text("スロット " + parsed.slots(), NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false));
        lore.add(
                Component.text(
                                "1スタック上限 " + formatCount(parsed.maxStack()),
                                NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        meta.setCustomModelData(parsed.customModelData());
        stack.setItemMeta(meta);
        return stack;
    }

    static Component displayName(String rarity) {
        if (available() && rarity != null) {
            var parsed = dev.fugu.bags.BagRarity.parse(rarity).orElse(null);
            if (parsed != null) {
                return Component.text("バックパック [" + parsed.jaName() + "]", parsed.color());
            }
        }
        return Component.text("バックパック");
    }

    static List<Component> extraLore(String rarity) {
        if (!available() || rarity == null) {
            return List.of();
        }
        var parsed = dev.fugu.bags.BagRarity.parse(rarity).orElse(null);
        if (parsed == null) {
            return List.of();
        }
        return List.of(
                Component.text("スロット " + parsed.slots(), NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("1スタック上限 " + formatCount(parsed.maxStack()), NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false));
    }

    private static String formatCount(long count) {
        return String.format(Locale.US, "%,d", count);
    }

    private static dev.fugu.bags.BagQueryService service() {
        if (!available()) {
            return null;
        }
        return Bukkit.getServicesManager().load(dev.fugu.bags.BagQueryService.class);
    }
}

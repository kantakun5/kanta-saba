package dev.fugu.playerux;

import java.util.List;
import java.util.UUID;
import java.util.function.ToLongFunction;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/** Softdepend on FuguBags. Only loaded when that plugin is enabled. */
final class BagSoftDep {
    private BagSoftDep() {}

    static boolean available() {
        if (Bukkit.getServer() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguBags");
        return plugin != null && plugin.isEnabled();
    }

    static boolean isBag(ItemStack stack) {
        var svc = service();
        return svc != null && svc.isBag(stack);
    }

    static boolean containsBag(List<ItemStack> items) {
        if (items == null) {
            return false;
        }
        for (ItemStack stack : items) {
            if (isBag(stack)) {
                return true;
            }
        }
        return false;
    }

    static void appendKeepPreview(ItemStack bag, List<Component> lore) {
        var svc = service();
        if (svc == null || bag == null || !svc.isBag(bag)) {
            return;
        }
        int used = svc.usedSlots(bag);
        int slots = svc.slotCount(bag);
        lore.add(Component.text(
                        "バッグ " + used + "/" + slots + " 種類 — 中身ごと袋単位",
                        NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
        for (var line : svc.contentsPreview(bag, 6)) {
            if (line.translationKey() == null || line.translationKey().isBlank()) {
                lore.add(Component.text("…ほか " + line.count() + " 種類", NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.ITALIC, false));
                continue;
            }
            lore.add(Component.text("  ", NamedTextColor.DARK_GRAY)
                    .decoration(TextDecoration.ITALIC, false)
                    .append(Component.translatable(line.translationKey())
                            .color(NamedTextColor.WHITE)
                            .decoration(TextDecoration.ITALIC, false))
                    .append(Component.text(
                            " × " + formatCount(line.count()), NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false)));
        }
    }

    private static String formatCount(long count) {
        return String.format(java.util.Locale.US, "%,d", count);
    }

    /**
     * True when any stored bag prototype carries the {@code fugu_bosslife} namespace (B-251 P11).
     * Bag contents live outside the bag ItemStack, so the only contents enumeration exposed by
     * {@code BagQueryService} is {@code contentsValueMinor}, which invokes the callback once per
     * non-empty slot prototype; the callback records detection and prices everything at 0.
     */
    static boolean bagContainsBossResidue(ItemStack bag) {
        var svc = service();
        if (svc == null || bag == null || !svc.isBag(bag)) {
            return false;
        }
        java.util.concurrent.atomic.AtomicBoolean found =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        try {
            svc.contentsValueMinor(
                    bag,
                    prototype -> {
                        if (!found.get() && DeathKeepListener.isBossResidue(prototype)) {
                            found.set(true);
                        }
                        return 0L;
                    });
        } catch (RuntimeException | LinkageError ignored) {
            return found.get();
        }
        return found.get();
    }

    static long contentsValueMinor(ItemStack bag, ToLongFunction<ItemStack> quoteUnit) {
        var svc = service();
        return svc == null ? 0L : svc.contentsValueMinor(bag, quoteUnit);
    }

    static void lockEscrow(List<ItemStack> items) {
        var svc = service();
        if (svc == null || items == null) {
            return;
        }
        for (ItemStack stack : items) {
            if (svc.isBag(stack)) {
                UUID id = svc.instanceId(stack);
                if (id != null) {
                    svc.closeOpenView(id);
                }
                svc.lockEscrow(stack);
            }
        }
    }

    static void unlockEscrow(List<ItemStack> items) {
        var svc = service();
        if (svc == null || items == null) {
            return;
        }
        for (ItemStack stack : items) {
            if (svc.isBag(stack)) {
                svc.unlockEscrow(stack);
            }
        }
    }

    private static dev.fugu.bags.BagQueryService service() {
        if (!available()) {
            return null;
        }
        return Bukkit.getServicesManager().load(dev.fugu.bags.BagQueryService.class);
    }
}

package dev.fugu.raid;

import java.util.List;
import java.util.SplittableRandom;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Soft-dependency bridge for {@code FuguPotions}'s {@code PotionItemService}. Never touches {@code
 * dev.fugu.potions.*} outside {@link Bridge}.
 */
public final class RaidPotionSoftDep {
    private RaidPotionSoftDep() {}

    public static boolean available() {
        if (Bukkit.getServer() == null || Bukkit.getPluginManager() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguPotions");
        return plugin != null && plugin.isEnabled();
    }

    /** Creates 1 random extreme potion marked for {@code runId}, or {@code null} when unavailable. */
    public static ItemStack createRandomPotion(SplittableRandom rng, String runId) {
        if (rng == null || runId == null || runId.isBlank() || !available()) {
            return null;
        }
        try {
            ItemStack created = Bridge.createRandom(rng);
            if (created == null || created.getType().isAir()) {
                return null;
            }
            RaidLootTag.markActiveRun(created, runId);
            return created;
        } catch (LinkageError | RuntimeException ignored) {
            return null;
        }
    }

    private static final class Bridge {
        private Bridge() {}

        static ItemStack createRandom(SplittableRandom rng) {
            RegisteredServiceProvider<dev.fugu.potions.PotionItemService> rsp =
                    Bukkit.getServicesManager()
                            .getRegistration(dev.fugu.potions.PotionItemService.class);
            if (rsp == null || rsp.getProvider() == null) {
                return null;
            }
            dev.fugu.potions.PotionItemService svc = rsp.getProvider();
            List<String> kinds = svc.kinds();
            if (kinds == null || kinds.isEmpty()) {
                return null;
            }
            String chosen = kinds.get(rng.nextInt(kinds.size()));
            return svc.create(chosen, 1);
        }
    }
}

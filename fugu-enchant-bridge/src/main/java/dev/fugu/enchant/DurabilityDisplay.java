package dev.fugu.enchant;

import java.util.Locale;
import java.util.Optional;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;

/** Reads remaining/max durability for stat lore ({@code 1234/2049}). */
public final class DurabilityDisplay {
    public record State(int remaining, int max) {
        public String formatted() {
            return remaining + "/" + max;
        }
    }

    private DurabilityDisplay() {}

    public static Optional<State> read(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return Optional.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable damageable)) {
            return Optional.empty();
        }
        int max = resolveMax(stack, damageable);
        if (max <= 0) {
            return Optional.empty();
        }
        int damage = damageable.hasDamage() ? damageable.getDamage() : 0;
        int remaining = Math.max(0, max - damage);
        return Optional.of(new State(remaining, max));
    }

    public static String loreLine(State state) {
        return String.format(Locale.ROOT, "耐久 %s", state.formatted());
    }

    private static int resolveMax(ItemStack stack, Damageable damageable) {
        if (damageable.hasMaxDamage()) {
            return Math.max(1, damageable.getMaxDamage());
        }
        int mat = UnbreakingDurability.materialDefaultMax(stack.getType());
        return mat > 0 ? mat : 0;
    }
}

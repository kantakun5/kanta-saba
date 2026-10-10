package dev.fugu.enchant;

import java.util.Locale;
import java.util.Optional;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Remaining Infinity free-place/consume uses for stat lore. */
public final class InfinityDisplay {
    public record State(int remaining, int budget) {
        public String formatted() {
            return remaining + "/" + budget;
        }
    }

    private InfinityDisplay() {}

    public static Optional<State> read(
            ItemStack stack, int soft, int usesPerSoft, JavaPlugin plugin) {
        if (stack == null || stack.getType().isAir() || plugin == null || soft <= 0) {
            return Optional.empty();
        }
        int budget = InfinityUses.budget(soft, usesPerSoft);
        if (budget <= 0) {
            return Optional.empty();
        }
        int remaining = InfinityUses.remaining(stack, soft, usesPerSoft, plugin);
        return Optional.of(new State(remaining, budget));
    }

    public static String loreLine(State state) {
        return String.format(Locale.ROOT, "無限 残り%s回", state.formatted());
    }
}

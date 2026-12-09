package dev.fugu.rpg.hunt;

/**
 * Thread-safe virtual health pool for bosses whose max HP exceeds Paper's default
 * {@code Attribute.MAX_HEALTH} cap (e.g. Ashvald's 10,000..50,000+ HP).
 */
public final class HuntVirtualHealthPool {
    private final double maxHealth;
    private double currentHealth;

    public HuntVirtualHealthPool(double maxHealth) {
        if (!Double.isFinite(maxHealth) || maxHealth <= 0.0d) {
            throw new IllegalArgumentException("maxHealth must be finite and > 0: " + maxHealth);
        }
        this.maxHealth = maxHealth;
        this.currentHealth = maxHealth;
    }

    public double maxHealth() {
        return maxHealth;
    }

    public synchronized double currentHealth() {
        return currentHealth;
    }

    /**
     * Subtracts {@code dmg} from the virtual pool and returns the actual damage applied.
     * Non-positive or non-finite values are ignored and return {@code 0.0}.
     */
    public synchronized double applyDamage(double dmg) {
        if (!Double.isFinite(dmg) || dmg <= 0.0d || currentHealth <= 0.0d) {
            return 0.0d;
        }
        double applied = Math.min(currentHealth, dmg);
        currentHealth = Math.max(0.0d, currentHealth - applied);
        return applied;
    }

    /** Normalized remaining health ratio in {@code [0.0, 1.0]}. */
    public synchronized double ratio() {
        if (maxHealth <= 0.0d) {
            return 0.0d;
        }
        return Math.max(0.0d, Math.min(1.0d, currentHealth / maxHealth));
    }

    public synchronized boolean isDead() {
        return currentHealth <= 0.0d;
    }

    /**
     * Maps virtual HP proportionally onto the backing vanilla entity's max health while
     * keeping at least {@code 1.0} HP (or {@code vanillaMax} if smaller) while alive.
     * Returns {@code 0.0} once dead.
     */
    public synchronized double syncedVanillaHealth(double vanillaMax) {
        if (!Double.isFinite(vanillaMax) || vanillaMax <= 0.0d) {
            return 0.0d;
        }
        if (currentHealth <= 0.0d) {
            return 0.0d;
        }
        double floor = Math.min(1.0d, vanillaMax);
        double scaled = (currentHealth / maxHealth) * vanillaMax;
        return Math.max(floor, Math.min(vanillaMax, scaled));
    }
}

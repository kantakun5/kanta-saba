package dev.fugu.playerux;

import org.bukkit.NamespacedKey;

/**
 * Reads {@code fugucrafting:affix_body}, shaped like {@code attack=6,defense=4,crit=8}.
 * Supports B-160 combat affixes: {@code attack}, {@code defense} (armor sum capped at 20),
 * {@code health}, {@code knockback}, and {@code crit}.
 */
public final class PetAffixBody {
    public static final NamespacedKey KEY = new NamespacedKey("fugucrafting", "affix_body");
    public static final NamespacedKey ATTACK_MODIFIER = new NamespacedKey("fugucrafting", "affix_attack");
    public static final int DEFAULT_DEFENSE_CAP = 20;

    private PetAffixBody() {}

    public static int attackPercent(String body) {
        return first(body, "attack");
    }

    public static int defensePercent(String body) {
        return first(body, "defense");
    }

    public static int healthPercent(String body) {
        return first(body, "health");
    }

    public static int knockbackPercent(String body) {
        return first(body, "knockback");
    }

    public static int critPercent(String body) {
        return first(body, "crit");
    }

    public static int totalDefensePercent(int cap, String... bodies) {
        if (cap <= 0 || bodies == null || bodies.length == 0) {
            return 0;
        }
        int sum = 0;
        for (String body : bodies) {
            sum += defensePercent(body);
        }
        return Math.min(cap, sum);
    }

    public static int totalDefensePercent(String... bodies) {
        return totalDefensePercent(DEFAULT_DEFENSE_CAP, bodies);
    }

    public static int totalHealthPercent(String... bodies) {
        if (bodies == null || bodies.length == 0) {
            return 0;
        }
        int sum = 0;
        for (String body : bodies) {
            sum += healthPercent(body);
        }
        return sum;
    }

    public static int totalKnockbackPercent(String... bodies) {
        if (bodies == null || bodies.length == 0) {
            return 0;
        }
        int sum = 0;
        for (String body : bodies) {
            sum += knockbackPercent(body);
        }
        return Math.min(100, sum);
    }

    private static int first(String body, String id) {
        if (body == null || body.isBlank() || id == null) {
            return 0;
        }
        for (String part : body.split(",")) {
            String token = part.trim();
            int eq = token.indexOf('=');
            if (eq <= 0 || !id.equals(token.substring(0, eq).trim())) {
                continue;
            }
            int value;
            try {
                value = Integer.parseInt(token.substring(eq + 1).trim());
            } catch (NumberFormatException ex) {
                continue;
            }
            if (value <= 0) {
                return 0;
            }
            return Math.min(value, 100);
        }
        return 0;
    }
}

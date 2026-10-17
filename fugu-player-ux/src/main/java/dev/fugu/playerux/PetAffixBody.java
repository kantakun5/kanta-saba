package dev.fugu.playerux;

import org.bukkit.NamespacedKey;

/**
 * {@code fugucrafting:affix_body}, shaped like {@code attack=6,luck=2}.
 * There is no defensive affix. {@code fall} is the crafting plugin's fall-only effect, and
 * {@code attack} is an outgoing percent. Pet armor does not read either for damage taken.
 */
public final class PetAffixBody {
    public static final NamespacedKey KEY = new NamespacedKey("fugucrafting", "affix_body");
    public static final NamespacedKey ATTACK_MODIFIER = new NamespacedKey("fugucrafting", "affix_attack");

    private PetAffixBody() {}

    public static int attackPercent(String body) {
        return first(body, "attack");
    }

    /** Always 0. No affix id reduces damage a pet takes. */
    public static int defensePercent(String body) {
        return 0;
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

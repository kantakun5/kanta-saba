package dev.fugu.companion.client.alchemy;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Outbound C2S action payload for {@code fugu:alchemy_c2s} ({@code FAK1} v1).
 */
public record AlchemyAction(String action, String tab, String targetId, String modifier) {

    public static final String ACTION_OPEN = "OPEN";
    public static final String ACTION_SWITCH_TAB = "SWITCH_TAB";
    public static final String ACTION_SELECT = "SELECT";
    public static final String ACTION_BREW_FUGU = "BREW_FUGU";
    public static final String ACTION_BREW_VANILLA = "BREW_VANILLA";
    public static final String ACTION_CLEAR_EFFECT = "CLEAR_EFFECT";
    public static final String ACTION_CLEAR_ALL = "CLEAR_ALL";
    public static final String ACTION_TOGGLE_MINIGAME = "TOGGLE_MINIGAME";
    public static final String ACTION_STIR_NEARBY = "STIR_NEARBY";
    public static final String ACTION_REFUND_NEARBY = "REFUND_NEARBY";
    public static final String ACTION_CLOSE = "CLOSE";

    public static final String MOD_NONE = "NONE";
    public static final String MOD_EXTENDED = "EXTENDED";
    public static final String MOD_UPGRADED = "UPGRADED";
    public static final String MOD_SPLASH = "SPLASH";
    public static final String MOD_LINGERING = "LINGERING";

    public static final Set<String> VALID_ACTIONS =
            Set.of(
                    ACTION_OPEN,
                    ACTION_SWITCH_TAB,
                    ACTION_SELECT,
                    ACTION_BREW_FUGU,
                    ACTION_BREW_VANILLA,
                    ACTION_CLEAR_EFFECT,
                    ACTION_CLEAR_ALL,
                    ACTION_TOGGLE_MINIGAME,
                    ACTION_STIR_NEARBY,
                    ACTION_REFUND_NEARBY,
                    ACTION_CLOSE);

    public static final Set<String> VALID_TABS =
            Set.of(
                    AlchemySnapshot.TAB_DEX,
                    AlchemySnapshot.TAB_VANILLA,
                    AlchemySnapshot.TAB_ACTIVE,
                    AlchemySnapshot.TAB_CAULDRON);

    public static final Set<String> VALID_MODIFIERS =
            Set.of(MOD_NONE, MOD_EXTENDED, MOD_UPGRADED, MOD_SPLASH, MOD_LINGERING);

    private static final Pattern TARGET_ID_PATTERN = Pattern.compile("^[a-z0-9_]*$");
    public static final int MAX_TARGET_ID_LEN = 64;

    public AlchemyAction {
        action = action == null ? "" : action;
        tab = tab == null ? "" : tab;
        targetId = targetId == null ? "" : targetId;
        modifier = modifier == null ? "" : modifier;
    }

    public boolean isValid() {
        if (!VALID_ACTIONS.contains(action)) {
            return false;
        }
        if (!tab.isEmpty() && !VALID_TABS.contains(tab)) {
            return false;
        }
        if (targetId.length() > MAX_TARGET_ID_LEN || !TARGET_ID_PATTERN.matcher(targetId).matches()) {
            return false;
        }
        if (!modifier.isEmpty() && !VALID_MODIFIERS.contains(modifier)) {
            return false;
        }
        return switch (action) {
            case ACTION_SWITCH_TAB -> !tab.isEmpty();
            case ACTION_SELECT, ACTION_BREW_FUGU, ACTION_BREW_VANILLA, ACTION_CLEAR_EFFECT ->
                    !targetId.isEmpty();
            default -> true;
        };
    }

    public static AlchemyAction open(String tab) {
        String normalized = (tab == null || tab.isEmpty()) ? "" : AlchemySnapshot.normalizeTab(tab);
        return new AlchemyAction(ACTION_OPEN, normalized, "", "");
    }

    public static AlchemyAction switchTab(String tab) {
        return new AlchemyAction(ACTION_SWITCH_TAB, AlchemySnapshot.normalizeTab(tab), "", "");
    }

    public static AlchemyAction select(String targetId) {
        return new AlchemyAction(ACTION_SELECT, "", targetId, "");
    }

    public static AlchemyAction brewFugu(String targetId) {
        return new AlchemyAction(ACTION_BREW_FUGU, "", targetId, "");
    }

    public static AlchemyAction brewVanilla(String targetId, String modifier) {
        String mod = (modifier == null || modifier.isEmpty()) ? MOD_NONE : modifier;
        return new AlchemyAction(ACTION_BREW_VANILLA, "", targetId, mod);
    }

    public static AlchemyAction clearEffect(String targetId) {
        return new AlchemyAction(ACTION_CLEAR_EFFECT, "", targetId, "");
    }

    public static AlchemyAction clearAll() {
        return new AlchemyAction(ACTION_CLEAR_ALL, "", "", "");
    }

    public static AlchemyAction toggleMinigame() {
        return new AlchemyAction(ACTION_TOGGLE_MINIGAME, "", "", "");
    }

    public static AlchemyAction stirNearby() {
        return new AlchemyAction(ACTION_STIR_NEARBY, "", "", "");
    }

    public static AlchemyAction refundNearby() {
        return new AlchemyAction(ACTION_REFUND_NEARBY, "", "", "");
    }

    public static AlchemyAction close() {
        return new AlchemyAction(ACTION_CLOSE, "", "", "");
    }

    public static String nextModifier(String current) {
        return switch (current == null ? MOD_NONE : current) {
            case MOD_NONE -> MOD_EXTENDED;
            case MOD_EXTENDED -> MOD_UPGRADED;
            case MOD_UPGRADED -> MOD_SPLASH;
            case MOD_SPLASH -> MOD_LINGERING;
            default -> MOD_NONE;
        };
    }

    public static String modifierLabelJa(String mod) {
        return switch (mod == null ? MOD_NONE : mod) {
            case MOD_EXTENDED -> "延長";
            case MOD_UPGRADED -> "強化II";
            case MOD_SPLASH -> "投擲";
            case MOD_LINGERING -> "残留";
            default -> "通常";
        };
    }
}

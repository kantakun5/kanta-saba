package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

/** Registers and exposes all rebindable Fugu Combat key mappings. */
public final class CombatKeyBindings {
    public static final KeyMapping.Category COMBAT_CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("fugu-companion", "combat"));

    private static KeyMapping combatModeKey;
    private static KeyMapping combatSkill1Key;
    private static KeyMapping combatSkill2Key;
    private static KeyMapping combatSkill3Key;
    private static KeyMapping combatSkill4Key;
    private static KeyMapping combatSkill5Key;
    private static KeyMapping combatDodgeKey;
    private static KeyMapping combatUltKey;
    private static KeyMapping combatMacroKey;
    private static KeyMapping combatMenuKey;
    private static KeyMapping combatPerspectiveKey;
    private static KeyMapping combatShoulderKey;
    private static List<KeyMapping> allCombatKeys = List.of();
    private static boolean registered;

    private CombatKeyBindings() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        combatModeKey = registerKey("key.fugu-companion.combat_mode", GLFW.GLFW_KEY_G);
        combatSkill1Key = registerKey("key.fugu-companion.combat_skill1", GLFW.GLFW_KEY_Q);
        combatSkill2Key = registerKey("key.fugu-companion.combat_skill2", GLFW.GLFW_KEY_E);
        combatSkill3Key = registerKey("key.fugu-companion.combat_skill3", GLFW.GLFW_KEY_R);
        combatSkill4Key = registerKey("key.fugu-companion.combat_skill4", GLFW.GLFW_KEY_Z);
        combatSkill5Key = registerKey("key.fugu-companion.combat_skill5", GLFW.GLFW_KEY_X);
        combatDodgeKey = registerKey("key.fugu-companion.combat_dodge", GLFW.GLFW_KEY_F);
        combatUltKey = registerKey("key.fugu-companion.combat_ult", GLFW.GLFW_KEY_V);
        combatMacroKey = registerKey("key.fugu-companion.combat_macro", GLFW.GLFW_KEY_C);
        combatMenuKey = registerKey("key.fugu-companion.combat_menu", GLFW.GLFW_KEY_I);
        combatPerspectiveKey = registerKey("key.fugu-companion.combat_perspective", GLFW.GLFW_KEY_K);
        combatShoulderKey = registerKey("key.fugu-companion.combat_shoulder", GLFW.GLFW_KEY_L);
        allCombatKeys =
                List.of(
                        combatModeKey,
                        combatSkill1Key,
                        combatSkill2Key,
                        combatSkill3Key,
                        combatSkill4Key,
                        combatSkill5Key,
                        combatDodgeKey,
                        combatUltKey,
                        combatMacroKey,
                        combatMenuKey,
                        combatPerspectiveKey,
                        combatShoulderKey);
    }

    private static KeyMapping registerKey(String translationKey, int keyCode) {
        return KeyMappingHelper.registerKeyMapping(
                new KeyMapping(translationKey, InputConstants.Type.KEYSYM, keyCode, COMBAT_CATEGORY));
    }

    public static KeyMapping combatModeKey() {
        return combatModeKey;
    }

    public static KeyMapping combatSkill1Key() {
        return combatSkill1Key;
    }

    public static KeyMapping combatSkill2Key() {
        return combatSkill2Key;
    }

    public static KeyMapping combatSkill3Key() {
        return combatSkill3Key;
    }

    public static KeyMapping combatSkill4Key() {
        return combatSkill4Key;
    }

    public static KeyMapping combatSkill5Key() {
        return combatSkill5Key;
    }

    public static KeyMapping combatDodgeKey() {
        return combatDodgeKey;
    }

    public static KeyMapping combatUltKey() {
        return combatUltKey;
    }

    public static KeyMapping combatMacroKey() {
        return combatMacroKey;
    }

    public static KeyMapping combatMenuKey() {
        return combatMenuKey;
    }

    public static KeyMapping combatPerspectiveKey() {
        return combatPerspectiveKey;
    }

    public static KeyMapping combatShoulderKey() {
        return combatShoulderKey;
    }

    public static List<KeyMapping> allCombatKeys() {
        return allCombatKeys;
    }

    public static boolean matchesAnyCombatKey(KeyMapping vanillaKey) {
        if (vanillaKey == null) {
            return false;
        }
        for (KeyMapping combatKey : allCombatKeys) {
            if (combatKey != null && !combatKey.isUnbound() && combatKey.same(vanillaKey)) {
                return true;
            }
        }
        return false;
    }

    public static String keyLabel(KeyMapping mapping, String fallback) {
        if (mapping == null || mapping.isUnbound()) {
            return fallback;
        }
        String label = mapping.getTranslatedKeyMessage().getString();
        return label == null || label.isBlank() ? fallback : label;
    }

    public static String skillKeyLabel(int slot) {
        return switch (slot) {
            case 0 -> keyLabel(combatSkill1Key, "Q");
            case 1 -> keyLabel(combatSkill2Key, "E");
            case 2 -> keyLabel(combatSkill3Key, "R");
            case 3 -> keyLabel(combatSkill4Key, "Z");
            case 4 -> keyLabel(combatSkill5Key, "X");
            case 5 -> keyLabel(combatUltKey, "V");
            default -> "?";
        };
    }
}

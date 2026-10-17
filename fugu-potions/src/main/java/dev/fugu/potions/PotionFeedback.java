package dev.fugu.potions;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Color;
import org.bukkit.Particle;
import org.bukkit.Sound;

final class PotionFeedback {
    static final int SMELL_DUST_RGB = 0x5B4420;
    static final float SMELL_DUST_SIZE = 0.9f;

    private static final List<String> STEMS = List.of(
            "うんこ（スリップ）",
            "うんこ（臭い）",
            "小さくなるポーション",
            "大きくなるポーション",
            "被ダメ増ポーション",
            "与ダメ増ポーション",
            "満腹半分ポーション",
            "満腹2倍ポーション",
            "効果2倍ポーション",
            "低重力ポーション",
            "高重力ポーション",
            "広視野ポーション",
            "狭視野ポーション",
            "小さくなる",
            "大きくなる",
            "満腹半分",
            "被ダメ増",
            "与ダメ増",
            "満腹2倍",
            "効果2倍",
            "低重力",
            "高重力",
            "広視野",
            "狭視野");

    private PotionFeedback() {}

    record DrinkCue(Sound sound, float volume, float pitch, Particle extra, int extraCount) {}

    static Color liquid(PotionKind kind) {
        return Color.fromRGB(PotionTexts.liquidRgb(kind));
    }

    static Component itemName(PotionKind kind) {
        return styled(PotionTexts.name(kind), nameColor(kind), false);
    }

    static List<Component> lore(PotionKind kind, PotionTuning tuning) {
        return List.of(
                styled(PotionTexts.loreFirst(kind, tuning), NamedTextColor.GRAY, false),
                styled(PotionTexts.loreSecond(kind, tuning), NamedTextColor.YELLOW, false));
    }

    static DrinkCue cue(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> new DrinkCue(Sound.BLOCK_BEACON_ACTIVATE, 0.4f, 1.5f, Particle.ENCHANT, 10);
            case LOW_GRAVITY -> new DrinkCue(Sound.ENTITY_BREEZE_JUMP, 0.5f, 1.2f, Particle.CLOUD, 6);
            case HIGH_GRAVITY -> new DrinkCue(Sound.ENTITY_IRON_GOLEM_STEP, 0.5f, 0.8f, null, 0);
            case SHRINK -> new DrinkCue(Sound.BLOCK_PISTON_CONTRACT, 0.5f, 1.5f, null, 0);
            case GROW -> new DrinkCue(Sound.BLOCK_PISTON_EXTEND, 0.5f, 0.7f, null, 0);
            case DEALT_UP -> new DrinkCue(Sound.ENTITY_PLAYER_ATTACK_STRONG, 0.4f, 1.0f, Particle.CRIT, 5);
            case TAKEN_UP -> new DrinkCue(Sound.ENTITY_PLAYER_HURT, 0.4f, 0.9f, Particle.SMOKE, 4);
            case FOOD_DOUBLE -> new DrinkCue(Sound.ENTITY_GENERIC_EAT, 0.5f, 1.2f, Particle.HAPPY_VILLAGER, 6);
            case FOOD_HALF -> new DrinkCue(Sound.ENTITY_GENERIC_EAT, 0.5f, 0.8f, null, 0);
            case POOP_SMELL -> new DrinkCue(Sound.ENTITY_PLAYER_BURP, 0.4f, 0.9f, null, 0);
            case POOP_SLIP -> new DrinkCue(Sound.BLOCK_SLIME_BLOCK_STEP, 0.5f, 1.2f, Particle.ITEM_SLIME, 6);
            case FOV_WIDE -> new DrinkCue(Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.4f, 1.6f, Particle.END_ROD, 6);
            case FOV_NARROW -> new DrinkCue(Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.4f, 0.7f, Particle.PORTAL, 6);
        };
    }

    static Component chat(String text) {
        if (text == null || text.isEmpty()) {
            return Component.empty();
        }
        Component out = Component.empty();
        int index = 0;
        while (index < text.length()) {
            String stem = stemAt(text, index);
            if (stem != null) {
                out = out.append(styled(stem, NamedTextColor.WHITE, true));
                index += stem.length();
                continue;
            }
            int next = index + 1;
            while (next < text.length() && stemAt(text, next) == null) {
                next++;
            }
            out = out.append(styled(text.substring(index, next), NamedTextColor.WHITE, false));
            index = next;
        }
        return out;
    }

    static Component actionBar(PotionKind kind, String text) {
        if (text == null || text.isEmpty()) {
            return Component.empty();
        }
        TextColor color = nameColor(kind);
        int found = -1;
        String stem = null;
        for (int index = 0; index < text.length(); index++) {
            stem = stemAt(text, index);
            if (stem != null) {
                found = index;
                break;
            }
        }
        if (found < 0) {
            return styled(text, color, false);
        }
        Component out = Component.empty();
        if (found > 0) {
            out = out.append(styled(text.substring(0, found), NamedTextColor.WHITE, false));
        }
        out = out.append(styled(stem, color, false));
        int after = found + stem.length();
        if (after < text.length()) {
            out = out.append(styled(text.substring(after), NamedTextColor.WHITE, false));
        }
        return out;
    }

    static TextColor nameColor(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> NamedTextColor.LIGHT_PURPLE;
            case LOW_GRAVITY -> NamedTextColor.AQUA;
            case HIGH_GRAVITY -> TextColor.color(0x5B9BD5);
            case SHRINK -> NamedTextColor.GREEN;
            case GROW -> NamedTextColor.DARK_GREEN;
            case DEALT_UP -> NamedTextColor.RED;
            case TAKEN_UP -> NamedTextColor.DARK_RED;
            case FOOD_DOUBLE -> NamedTextColor.GOLD;
            case FOOD_HALF -> NamedTextColor.YELLOW;
            case POOP_SMELL -> TextColor.color(0xA88A3A);
            case POOP_SLIP -> TextColor.color(0xC07A48);
            case FOV_WIDE -> NamedTextColor.WHITE;
            case FOV_NARROW -> TextColor.color(0x9C7CF0);
        };
    }

    private static String stemAt(String text, int index) {
        for (String stem : STEMS) {
            if (text.startsWith(stem, index)) {
                return stem;
            }
        }
        return null;
    }

    private static Component styled(String text, TextColor color, boolean bold) {
        return Component.text(text, color)
                .decoration(TextDecoration.ITALIC, false)
                .decoration(TextDecoration.BOLD, bold);
    }
}

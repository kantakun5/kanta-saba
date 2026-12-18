package dev.fugu.potions;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Color;
import org.bukkit.Particle;
import org.bukkit.Sound;

public final class PotionFeedback {
    public static final int SMELL_DUST_RGB = 0x5B4420;
    public static final float SMELL_DUST_SIZE = 0.9f;

    private static final List<String> STEMS = List.of(
            "うんこ（スリップ）",
            "うんこ（臭い）",
            "回収マグネットの霊薬",
            "鉱脈ソナーの霊薬",
            "月面跳躍の霊薬",
            "疾風ダッシュの霊薬",
            "幻影デコイの霊薬",
            "虹色オーラの霊薬",
            "巨人の手の霊薬",
            "氷上疾走の霊薬",
            "禁断の闇鍋ポーション",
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
            "知恵の霊薬",
            "回収マグネット",
            "鉱脈ソナー",
            "月面跳躍",
            "疾風ダッシュ",
            "幻影デコイ",
            "虹色オーラ",
            "禁断の闇鍋",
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
            "狭視野",
            "巨人の手",
            "氷上疾走",
            "知恵");

    private PotionFeedback() {}

    public record DrinkCue(Sound sound, float volume, float pitch, Particle extra, int extraCount) {}

    public static Color liquid(PotionKind kind) {
        return Color.fromRGB(PotionTexts.liquidRgb(kind));
    }

    public static Component itemName(PotionKind kind) {
        return itemName(kind, false);
    }

    public static Component itemName(PotionKind kind, boolean concentrated) {
        String prefix = concentrated ? "[濃縮] " : "";
        return styled(prefix + PotionTexts.name(kind), nameColor(kind), false);
    }

    public static List<Component> lore(PotionKind kind, PotionTuning tuning) {
        return lore(kind, tuning, false);
    }

    public static List<Component> lore(PotionKind kind, PotionTuning tuning, boolean concentrated) {
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        Component first = styled(PotionTexts.loreFirst(kind, use), NamedTextColor.GRAY, false);
        Component second = styled(PotionTexts.loreSecond(kind, use), NamedTextColor.YELLOW, false);
        if (!concentrated) {
            return List.of(first, second);
        }
        int concSeconds = PotionLogic.concentratedDurationSeconds(use.durationSeconds(kind));
        Component third = styled(PotionTexts.concentratedLore(concSeconds), NamedTextColor.LIGHT_PURPLE, false);
        return List.of(first, second, third);
    }

    public static Component cauldronName() {
        return styled(PotionTexts.cauldronName(), NamedTextColor.GOLD, false);
    }

    public static List<Component> cauldronLore() {
        return List.of(
                styled("2×2 専用 3D アトリエ錬金炉", NamedTextColor.GRAY, false),
                styled("Q投げ込み・右クリック投入・棒/空き手で攪拌", NamedTextColor.YELLOW, false),
                styled("Shift+左で素材回収／空炉2回で撤去", NamedTextColor.DARK_GRAY, false));
    }

    public static DrinkCue cue(PotionKind kind) {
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
            case MAGNET -> new DrinkCue(Sound.ENTITY_ALLAY_ITEM_TAKEN, 0.5f, 1.3f, Particle.ENCHANT, 8);
            case ORE_SONAR -> new DrinkCue(Sound.BLOCK_AMETHYST_BLOCK_RESONATE, 0.5f, 1.4f, Particle.END_ROD, 6);
            case MOON_LEAP -> new DrinkCue(Sound.ENTITY_BREEZE_JUMP, 0.5f, 1.4f, Particle.CLOUD, 8);
            case DASH_WIND -> new DrinkCue(Sound.ENTITY_BREEZE_WIND_BURST, 0.45f, 1.3f, Particle.CLOUD, 8);
            case DECOY_CLONE -> new DrinkCue(Sound.ENTITY_ENDERMAN_TELEPORT, 0.4f, 1.4f, Particle.PORTAL, 10);
            case RAINBOW_AURA -> new DrinkCue(Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.5f, 1.3f, Particle.HAPPY_VILLAGER, 6);
            case TITAN_REACH -> new DrinkCue(Sound.BLOCK_ENCHANTMENT_TABLE_USE, 0.45f, 1.4f, Particle.CRIT, 6);
            case FEATHER_STEP -> new DrinkCue(Sound.BLOCK_SNOW_PLACE, 0.5f, 1.4f, Particle.SNOWFLAKE, 8);
            case DOUBLE_XP -> new DrinkCue(Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.3f, Particle.HAPPY_VILLAGER, 8);
            case MYSTERY_BREW -> new DrinkCue(Sound.BLOCK_BEACON_ACTIVATE, 0.5f, 1.1f, Particle.WITCH, 10);
            case BOSS_SLAYER_GUARD -> new DrinkCue(Sound.BLOCK_ANVIL_PLACE, 0.5f, 0.9f, Particle.CRIT, 6);
            case BOSS_SLAYER_FOCUS -> new DrinkCue(Sound.ENTITY_PLAYER_ATTACK_STRONG, 0.4f, 1.2f, Particle.CRIT, 6);
            case BOSS_SLAYER_PURGE -> new DrinkCue(Sound.ENTITY_BREEZE_WIND_BURST, 0.45f, 1.1f, Particle.SNOWFLAKE, 8);
            case ABYSS_ELIXIR -> new DrinkCue(Sound.BLOCK_BEACON_ACTIVATE, 0.5f, 0.9f, Particle.WITCH, 10);
        };
    }

    public static Component chat(String text) {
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

    public static Component actionBar(PotionKind kind, String text) {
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

    public static TextColor nameColor(PotionKind kind) {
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
            case MAGNET -> TextColor.color(0xFF6B5B);
            case ORE_SONAR -> NamedTextColor.AQUA;
            case MOON_LEAP -> TextColor.color(0xD6E4FF);
            case DASH_WIND -> NamedTextColor.GREEN;
            case DECOY_CLONE -> TextColor.color(0xA29BFE);
            case RAINBOW_AURA -> NamedTextColor.LIGHT_PURPLE;
            case TITAN_REACH -> NamedTextColor.GOLD;
            case FEATHER_STEP -> TextColor.color(0x74B9FF);
            case DOUBLE_XP -> TextColor.color(0x55A6FF);
            case MYSTERY_BREW -> NamedTextColor.DARK_PURPLE;
            case BOSS_SLAYER_GUARD -> NamedTextColor.GOLD;
            case BOSS_SLAYER_FOCUS -> NamedTextColor.RED;
            case BOSS_SLAYER_PURGE -> NamedTextColor.AQUA;
            case ABYSS_ELIXIR -> NamedTextColor.DARK_PURPLE;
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

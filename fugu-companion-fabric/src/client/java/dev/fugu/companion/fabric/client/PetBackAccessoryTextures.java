package dev.fugu.companion.fabric.client;

import java.util.Locale;
import net.minecraft.resources.Identifier;

/**
 * Authentic vanilla Minecraft texture registry for B-183 3D pet back accessories.
 *
 * <p>Uses only genuine {@code minecraft:textures/block/*.png} and
 * {@code minecraft:textures/entity/**} assets so carriers, aquariums, and pets preserve
 * native Minecraft pixel art and automatically respect player resource packs.
 */
public final class PetBackAccessoryTextures {
    // Vanilla block textures (16x16 unless noted)
    public static final Identifier OAK_PLANKS = block("oak_planks");
    public static final Identifier DARK_OAK_LOG = block("dark_oak_log");
    public static final Identifier DARK_OAK_PLANKS = block("dark_oak_planks");
    public static final Identifier SPRUCE_LOG = block("spruce_log");
    public static final Identifier SPRUCE_PLANKS = block("spruce_planks");
    public static final Identifier STRIPPED_DARK_OAK_LOG = block("stripped_dark_oak_log");
    public static final Identifier RED_WOOL = block("red_wool");
    public static final Identifier BROWN_WOOL = block("brown_wool");
    public static final Identifier GOLD_BLOCK = block("gold_block");
    public static final Identifier BONE_BLOCK_SIDE = block("bone_block_side");
    public static final Identifier GLASS = block("glass");
    public static final Identifier OXIDIZED_COPPER = block("oxidized_copper");
    public static final Identifier COPPER_BLOCK = block("copper_block");
    public static final Identifier SAND = block("sand");
    public static final Identifier WATER_STILL = block("water_still"); // 16x512 (32 frames)
    public static final Identifier KELP_PLANT = block("kelp_plant"); // 16x320 (20 frames)
    public static final Identifier BUBBLE_CORAL = block("bubble_coral");
    public static final Identifier TUBE_CORAL = block("tube_coral");
    public static final Identifier BAMBOO_MOSAIC = block("bamboo_mosaic");
    public static final Identifier IRON_BARS = block("iron_bars");
    public static final Identifier IRON_BLOCK = block("iron_block");
    public static final Identifier AMETHYST_BLOCK = block("amethyst_block");

    public static final int WATER_STILL_FRAMES = 32;
    public static final int KELP_PLANT_FRAMES = 20;

    // Vanilla entity textures
    public static final Identifier WOLF_COLLAR = entity("wolf/wolf_collar");
    public static final Identifier CAT_COLLAR = entity("cat/cat_collar");
    public static final Identifier ALLAY = entity("allay/allay");
    public static final Identifier TROPICAL_SMALL_BASE = entity("fish/tropical_a");
    public static final Identifier TROPICAL_LARGE_BASE = entity("fish/tropical_b");

    private PetBackAccessoryTextures() {}

    /** No-op lifecycle hook kept for compatibility (vanilla textures are managed by MC). */
    public static void closeIfLoaded() {}

    public static float stripFrameV0(int frameIndex, int totalFrames) {
        int count = Math.max(1, totalFrames);
        int idx = Math.floorMod(frameIndex, count);
        return idx / (float) count;
    }

    public static float stripFrameV1(int frameIndex, int totalFrames) {
        int count = Math.max(1, totalFrames);
        int idx = Math.floorMod(frameIndex, count);
        return (idx + 1) / (float) count;
    }

    public static Identifier wolfTexture(String variantKey) {
        String key = shortKey(variantKey);
        return switch (key) {
            case "woods" -> entity("wolf/wolf_woods_tame");
            case "ashen" -> entity("wolf/wolf_ashen_tame");
            case "black" -> entity("wolf/wolf_black_tame");
            case "chestnut" -> entity("wolf/wolf_chestnut_tame");
            case "rusty" -> entity("wolf/wolf_rusty_tame");
            case "snowy" -> entity("wolf/wolf_snowy_tame");
            case "spotted" -> entity("wolf/wolf_spotted_tame");
            case "striped" -> entity("wolf/wolf_striped_tame");
            default -> entity("wolf/wolf_tame");
        };
    }

    public static Identifier catTexture(String variantKey) {
        String key = shortKey(variantKey);
        return switch (key) {
            case "all_black" -> entity("cat/cat_all_black");
            case "black" -> entity("cat/cat_black");
            case "british_shorthair" -> entity("cat/cat_british_shorthair");
            case "calico" -> entity("cat/cat_calico");
            case "jellie" -> entity("cat/cat_jellie");
            case "persian" -> entity("cat/cat_persian");
            case "ragdoll" -> entity("cat/cat_ragdoll");
            case "red" -> entity("cat/cat_red");
            case "siamese" -> entity("cat/cat_siamese");
            case "white" -> entity("cat/cat_white");
            default -> entity("cat/cat_tabby");
        };
    }

    public static Identifier foxTexture(String variantKey) {
        return "snow".equals(shortKey(variantKey)) ? entity("fox/fox_snow") : entity("fox/fox");
    }

    public static Identifier parrotTexture(String variantKey) {
        String key = shortKey(variantKey);
        return switch (key) {
            case "blue" -> entity("parrot/parrot_blue");
            case "green" -> entity("parrot/parrot_green");
            case "cyan" -> entity("parrot/parrot_yellow_blue");
            case "gray", "grey" -> entity("parrot/parrot_grey");
            default -> entity("parrot/parrot_red_blue");
        };
    }

    public static Identifier axolotlTexture(String variantKey) {
        String key = shortKey(variantKey);
        return switch (key) {
            case "wild" -> entity("axolotl/axolotl_wild");
            case "gold" -> entity("axolotl/axolotl_gold");
            case "cyan" -> entity("axolotl/axolotl_cyan");
            case "blue" -> entity("axolotl/axolotl_blue");
            default -> entity("axolotl/axolotl_lucy");
        };
    }

    public static boolean isLargeTropicalFish(String patternName) {
        return switch (shortKey(patternName)) {
            case "flopper", "stripey", "glitter", "blockfish", "betty", "clayfish" -> true;
            default -> false;
        };
    }

    public static Identifier tropicalFishBaseTexture(String patternName) {
        return isLargeTropicalFish(patternName) ? TROPICAL_LARGE_BASE : TROPICAL_SMALL_BASE;
    }

    public static Identifier tropicalFishPatternTexture(String patternName) {
        return switch (shortKey(patternName)) {
            case "sunstreak" -> entity("fish/tropical_a_pattern_2");
            case "snooper" -> entity("fish/tropical_a_pattern_3");
            case "dasher" -> entity("fish/tropical_a_pattern_4");
            case "brinely" -> entity("fish/tropical_a_pattern_5");
            case "spotty" -> entity("fish/tropical_a_pattern_6");
            case "flopper" -> entity("fish/tropical_b_pattern_1");
            case "stripey" -> entity("fish/tropical_b_pattern_2");
            case "glitter" -> entity("fish/tropical_b_pattern_3");
            case "blockfish" -> entity("fish/tropical_b_pattern_4");
            case "betty" -> entity("fish/tropical_b_pattern_5");
            case "clayfish" -> entity("fish/tropical_b_pattern_6");
            default -> entity("fish/tropical_a_pattern_1"); // KOB
        };
    }

    private static String shortKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        int colon = normalized.indexOf(':');
        return colon >= 0 ? normalized.substring(colon + 1) : normalized;
    }

    private static Identifier block(String name) {
        return Identifier.withDefaultNamespace("textures/block/" + name + ".png");
    }

    private static Identifier entity(String path) {
        return Identifier.withDefaultNamespace("textures/entity/" + path + ".png");
    }
}

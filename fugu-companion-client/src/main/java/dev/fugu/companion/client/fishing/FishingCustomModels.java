package dev.fugu.companion.client.fishing;

import java.util.Locale;
import java.util.Set;

/**
 * Friend-made custom fish textures (B-250/B-255): the 42 {@code fish_id}s that carry a custom
 * {@code item_model} {@code fugu_fishing:fish_<fishId>} in the unified resource pack
 * (10 existing species reskinned + 32 new species, 67 species total).
 */
public final class FishingCustomModels {
    public static final String MODEL_NAMESPACE = "fugu_fishing";

    public static final Set<String> CUSTOM_TEXTURE_FISH_IDS =
            Set.of(
                    // Existing 10 species (texture swap, fish_id unchanged; black_bass added in B-255)
                    "black_bass",
                    "funa",
                    "aji",
                    "namazu",
                    "piranha",
                    "madai",
                    "unagi",
                    "kuromaguro",
                    "itou",
                    "chochin_anko",
                    // New 21 species (B-250)
                    "fish_bone",
                    "shouyu_sashi",
                    "kingyo",
                    "guppy",
                    "mizukurage",
                    "demekin",
                    "suzuki",
                    "akagani",
                    "nyuudou_kajika",
                    "ise_ebi",
                    "nishikigoi",
                    "ecchi_gani",
                    "kajiki",
                    "robofish",
                    "omaewo_kesu_houhou",
                    "hoojirozame",
                    "uo_wara",
                    "mirabo_ankou",
                    "gyaku_ningyo",
                    "kanta_fish",
                    "gold_kanta_fish",
                    // New 11 species (B-255)
                    "ika",
                    "tanago",
                    "kinsyake",
                    "tako",
                    "kame",
                    "pinkkurage",
                    "akaika",
                    "tatunootoshigo",
                    "ushigaeru",
                    "manbo",
                    "kurione");

    private FishingCustomModels() {}

    public static boolean hasCustomTexture(String fishId) {
        return CUSTOM_TEXTURE_FISH_IDS.contains(normalize(fishId));
    }

    public static String modelPathForFishId(String fishId) {
        String norm = normalize(fishId);
        return CUSTOM_TEXTURE_FISH_IDS.contains(norm) ? "fish_" + norm : null;
    }

    private static String normalize(String fishId) {
        if (fishId == null) {
            return "";
        }
        return fishId.trim().toLowerCase(Locale.ROOT);
    }
}

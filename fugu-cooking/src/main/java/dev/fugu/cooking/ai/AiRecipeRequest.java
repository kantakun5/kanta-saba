package dev.fugu.cooking.ai;

import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.SeasoningType;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Canonicalized AI recipe generation request with deterministic SHA-256 {@code ai:<hash12>} key. */
public record AiRecipeRequest(
        DishStation station,
        List<IngredientToken> ingredients,
        List<SeasoningType> seasonings,
        String comboHash,
        boolean bizarreDetected,
        FishBonusLogic.FishEvaluation fishEvaluation) {

    private static final Set<String> BIZARRE_MATERIALS =
            Set.of(
                    "DIRT",
                    "COARSE_DIRT",
                    "ROOTED_DIRT",
                    "PODZOL",
                    "MUD",
                    "COBBLESTONE",
                    "STONE",
                    "GRAVEL",
                    "SAND",
                    "RED_SAND",
                    "ROTTEN_FLESH",
                    "SPIDER_EYE",
                    "FERMENTED_SPIDER_EYE",
                    "POISONOUS_POTATO",
                    "BONE",
                    "BONE_MEAL",
                    "SLIME_BALL",
                    "MAGMA_CREAM",
                    "STRING",
                    "GUNPOWDER",
                    "COAL",
                    "CHARCOAL",
                    "DEAD_BUSH",
                    "CRIMSON_NYLIUM",
                    "WARPED_NYLIUM",
                    "SOUL_SAND",
                    "SOUL_SOIL",
                    "NETHERRACK",
                    "END_STONE");

    public AiRecipeRequest {
        Objects.requireNonNull(station, "station");
        ingredients = List.copyOf(Objects.requireNonNull(ingredients, "ingredients"));
        seasonings = seasonings == null ? List.of() : List.copyOf(seasonings);
        comboHash = Objects.requireNonNull(comboHash, "comboHash");
        fishEvaluation = fishEvaluation == null ? FishBonusLogic.FishEvaluation.NONE : fishEvaluation;
    }

    public static AiRecipeRequest from(
            DishStation station,
            List<IngredientToken> rawTokens,
            FishBonusLogic.FishEvaluation fishEval) {
        Objects.requireNonNull(station, "station");
        List<IngredientToken> mains = new ArrayList<>();
        List<SeasoningType> seasonings = new ArrayList<>();
        boolean bizarre = false;
        if (rawTokens != null) {
            for (IngredientToken token : rawTokens) {
                if (token == null) {
                    continue;
                }
                if (token.kind() == IngredientToken.Kind.SEASONING) {
                    token.asSeasoning().ifPresent(seasonings::add);
                } else {
                    mains.add(token);
                    if (isBizarreToken(token)) {
                        bizarre = true;
                    }
                }
            }
        }
        Collections.sort(mains);
        List<IngredientToken> sortedMains = List.copyOf(mains);
        String hash = computeComboHash(station, sortedMains);
        return new AiRecipeRequest(
                station, sortedMains, seasonings, hash, bizarre, fishEval);
    }

    public static boolean isBizarreToken(IngredientToken token) {
        if (token == null || token.kind() != IngredientToken.Kind.MATERIAL) {
            return false;
        }
        return BIZARRE_MATERIALS.contains(token.id());
    }

    public static String computeComboHash(DishStation station, List<IngredientToken> sortedMains) {
        StringBuilder payload = new StringBuilder();
        List<IngredientToken> sorted = new ArrayList<>(sortedMains);
        Collections.sort(sorted);
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) {
                payload.append(',');
            }
            payload.append(sorted.get(i).canonical());
        }
        payload.append('@').append(station.name());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(12);
            for (int i = 0; i < 6; i++) {
                hex.append(String.format(Locale.ROOT, "%02x", digest[i]));
            }
            return "ai:" + hex;
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}

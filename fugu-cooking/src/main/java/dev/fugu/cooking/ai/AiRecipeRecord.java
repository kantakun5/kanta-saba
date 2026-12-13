package dev.fugu.cooking.ai;

import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishStation;
import java.util.List;
import java.util.Objects;

/** Stored or newly generated AI recipe entry. */
public record AiRecipeRecord(
        String comboHash,
        DishStation station,
        List<String> ingredientTokens,
        String displayName,
        String comment,
        int synergy,
        AiVesselType vessel,
        boolean bizarre,
        List<BuffSpec> buffs,
        String discovererUuid,
        String discovererName,
        int timesCooked,
        long createdAtMs,
        boolean fromCache,
        boolean fromAi,
        boolean paidOverflow,
        long paidCoins) {

    public AiRecipeRecord {
        Objects.requireNonNull(comboHash, "comboHash");
        Objects.requireNonNull(station, "station");
        ingredientTokens = ingredientTokens == null ? List.of() : List.copyOf(ingredientTokens);
        displayName = Objects.requireNonNull(displayName, "displayName");
        comment = Objects.requireNonNullElse(comment, "");
        synergy = Math.max(1, Math.min(5, synergy));
        vessel = vessel == null ? AiVesselType.BOWL : vessel;
        buffs = buffs == null ? List.of() : List.copyOf(buffs);
        discovererUuid = Objects.requireNonNullElse(discovererUuid, "");
        discovererName = Objects.requireNonNullElse(discovererName, "名もなき料理人");
        timesCooked = Math.max(1, timesCooked);
        paidCoins = Math.max(0L, paidCoins);
    }

    /** Backwards-compatible pre-B-185 constructor (paid-overflow flags default to free). */
    public AiRecipeRecord(
            String comboHash,
            DishStation station,
            List<String> ingredientTokens,
            String displayName,
            String comment,
            int synergy,
            AiVesselType vessel,
            boolean bizarre,
            List<BuffSpec> buffs,
            String discovererUuid,
            String discovererName,
            int timesCooked,
            long createdAtMs,
            boolean fromCache,
            boolean fromAi) {
        this(comboHash, station, ingredientTokens, displayName, comment, synergy, vessel, bizarre,
                buffs, discovererUuid, discovererName, timesCooked, createdAtMs, fromCache, fromAi,
                false, 0L);
    }

    public AiRecipeRecord withFromCache(int updatedTimesCooked) {
        return new AiRecipeRecord(
                comboHash,
                station,
                ingredientTokens,
                displayName,
                comment,
                synergy,
                vessel,
                bizarre,
                buffs,
                discovererUuid,
                discovererName,
                Math.max(1, updatedTimesCooked),
                createdAtMs,
                true,
                fromAi,
                paidOverflow,
                paidCoins);
    }

    /** Copy marking this generation as a paid AI overflow (B-185 v2 §5). */
    public AiRecipeRecord withPaidOverflow(long coins) {
        return new AiRecipeRecord(
                comboHash,
                station,
                ingredientTokens,
                displayName,
                comment,
                synergy,
                vessel,
                bizarre,
                buffs,
                discovererUuid,
                discovererName,
                timesCooked,
                createdAtMs,
                fromCache,
                fromAi,
                true,
                Math.max(0L, coins));
    }
}

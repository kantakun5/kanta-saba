package dev.fugu.core.reward;

import java.util.List;
import java.util.Objects;

/** Deterministic daily challenge assignment (D-033 MVP easy pool). */
public final class DailyChallengeAssignment {
    public static final ObjectiveDef SHARED =
            new ObjectiveDef("break_blocks", 64, "ブロック破壊");

    public static final List<ObjectiveDef> PERSONAL_POOL =
            List.of(
                    new ObjectiveDef("walk_meters", 500, "歩く"),
                    new ObjectiveDef("eat_food", 8, "食べる"),
                    new ObjectiveDef("deal_damage", 40, "ダメ与える"),
                    new ObjectiveDef("deliver_items", 1, "納品する"),
                    new ObjectiveDef("trader_buy", 3, "トレーダーから買う"),
                    new ObjectiveDef("trader_spend", 500, "トレーダーで使う"));

    private DailyChallengeAssignment() {}

    public static ObjectiveDef shared() {
        return SHARED;
    }

    public static ObjectiveDef personal(
            String secret, String periodId, String playerId, int slotIndex) {
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(playerId, "playerId");
        if (slotIndex < 0 || slotIndex > 1) {
            throw new IllegalArgumentException("slotIndex must be 0 or 1");
        }
        int idx =
                Math.floorMod(
                        Objects.hash(secret, periodId, playerId, slotIndex, "daily-personal-v1"),
                        PERSONAL_POOL.size());
        ObjectiveDef picked = PERSONAL_POOL.get(idx);
        if (slotIndex == 1) {
            ObjectiveDef other = personal(secret, periodId, playerId, 0);
            if (picked.key().equals(other.key())) {
                picked = PERSONAL_POOL.get((idx + 1) % PERSONAL_POOL.size());
            }
        }
        return picked;
    }

    public record ObjectiveDef(String key, int targetN, String displayJa) {
        public ObjectiveDef {
            Objects.requireNonNull(key, "key");
            if (targetN <= 0) {
                throw new IllegalArgumentException("targetN must be > 0");
            }
            Objects.requireNonNull(displayJa, "displayJa");
        }
    }
}

package dev.fugu.cooking.companion;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * B-240 food-trader ({@code food} / マロン) unlock gate for the 5 placeable utensils.
 * Seasonings are never locked. A missing service (villager bridge absent/disabled)
 * falls back to allowed; a service (or lookup) exception fails closed with no charge.
 */
public final class CookingShopUnlockGate {
    public static final String FOOD_TRADER_ID = "food";
    public static final String LOCKED_MESSAGE =
            "調理器具は、初期スポーンの街にいる食料品商『マロン』に話しかけると購入が解放されます！";

    public enum GateResult {
        ALLOWED,
        LOCKED,
        DENIED_ERROR
    }

    private CookingShopUnlockGate() {}

    public static GateResult check(
            boolean gateEnabled, boolean isUtensil, TraderStateService service, UUID playerUuid) {
        if (!gateEnabled || !isUtensil) {
            return GateResult.ALLOWED;
        }
        if (service == null || playerUuid == null) {
            return service == null ? GateResult.ALLOWED : GateResult.DENIED_ERROR;
        }
        try {
            boolean unlocked = service.isUnlocked(new PlayerId(playerUuid.toString()), FOOD_TRADER_ID);
            return unlocked ? GateResult.ALLOWED : GateResult.LOCKED;
        } catch (RuntimeException | LinkageError ex) {
            return GateResult.DENIED_ERROR;
        }
    }

    public static GateResult checkWithLookup(
            boolean gateEnabled, boolean isUtensil, Supplier<TraderStateService> lookup, UUID playerUuid) {
        if (!gateEnabled || !isUtensil) {
            return GateResult.ALLOWED;
        }
        TraderStateService service;
        try {
            service = lookup == null ? null : lookup.get();
        } catch (RuntimeException | LinkageError ex) {
            return GateResult.DENIED_ERROR;
        }
        return check(gateEnabled, isUtensil, service, playerUuid);
    }
}

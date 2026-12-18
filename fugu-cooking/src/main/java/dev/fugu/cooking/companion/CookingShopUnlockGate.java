package dev.fugu.cooking.companion;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * B-238 food-trader ({@code food} / マロン) unlock gate for the 5 placeable utensils.
 *
 * <p>Fail-closed without exception for equipment: a missing {@link TraderStateService}, a missing
 * player id, a lookup exception, or a locked player all deny the purchase (the legacy
 * allow-when-service-absent fallback is abolished). Seasonings are never locked. The {@code
 * gateEnabled} argument is retained for call-site compatibility and no longer grants an unlock
 * bypass for utensils — the common purchase coordinator re-verifies the same unlock at quote and
 * commit time regardless.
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
        if (!isUtensil) {
            return GateResult.ALLOWED;
        }
        if (service == null || playerUuid == null) {
            return GateResult.DENIED_ERROR;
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
        if (!isUtensil) {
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

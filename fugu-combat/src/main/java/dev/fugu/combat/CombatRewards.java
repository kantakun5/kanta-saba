package dev.fugu.combat;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Grants combat coins through Core, including offline participants. */
public final class CombatRewards {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private final Logger logger;
    private final CombatConfig config;

    public CombatRewards(Logger logger, CombatConfig config) {
        this.logger = logger;
        this.config = config;
    }

    public void grantCoins(Player player, int coins, String idempotencyKey) {
        if (player == null) {
            return;
        }
        grantCoins(player.getUniqueId(), coins, idempotencyKey);
    }

    public void grantCoins(UUID playerId, int coins, String idempotencyKey) {
        if (playerId == null || coins <= 0) {
            return;
        }
        CurrencyService currency = service(CurrencyService.class);
        ControlContext context = activeContext();
        if (currency == null || context == null) {
            logger.warning("combat coin grant skipped (Core inactive) player=" + playerId);
            message(playerId, "§eコイン報酬はCore未接続のため保留: " + coins);
            return;
        }
        long minor = (long) coins * pow10();
        CurrencyService.PostingResult result =
                currency.postSourceReward(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(idempotencyKey),
                                new PlayerId(playerId.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(new CurrencyId(config.currencyId()), minor),
                                context,
                                "combat_reward"));
        if (result.errorCode() != FuguErrorCode.OK) {
            logger.warning(
                    "combat coin grant failed player="
                            + playerId
                            + " code="
                            + result.errorCode());
            message(playerId, "§cコイン付与失敗: " + result.errorCode());
        }
    }

    private ControlContext activeContext() {
        ControlPlaneService plane = service(ControlPlaneService.class);
        if (plane == null || plane.status().localState() != CoreLocalState.ACTIVE) {
            return null;
        }
        return plane.status().adoptedContext().orElse(null);
    }

    private <T> T service(Class<T> type) {
        RegisteredServiceProvider<T> registration =
                Bukkit.getServicesManager().getRegistration(type);
        return registration == null ? null : registration.getProvider();
    }

    private long pow10() {
        long value = 1L;
        for (int i = 0; i < config.currencyScale(); i++) {
            value *= 10L;
        }
        return value;
    }

    private static void message(UUID playerId, String text) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            player.sendMessage(text);
        }
    }
}

package dev.fugu.rpg.hunt;

import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * ハント残滓の冪等メールボックス配送（レイド側 {@code RaidMailboxFallback} と同方式）。
 *
 * <p>FuguCore の {@code RewardGrantService}（item_b64 メールボックス）へ冪等キー付きで配送し、
 * 結果を {@link DeliveryOutcome} で厳密に区別する。{@code COMMIT_UNKNOWN} と例外は
 * {@link DeliveryOutcome#OUTCOME_UNKNOWN} として安全側（成功扱いにしない）に倒し、
 * 呼び出し側は同一キーで再送しても二重配送にならない。</p>
 */
public final class HuntResidueMailbox {
    public enum DeliveryOutcome {
        DELIVERED,
        CORE_UNAVAILABLE,
        EXPLICIT_REJECTED,
        OUTCOME_UNKNOWN
    }

    @FunctionalInterface
    interface MailGateway {
        DeliveryOutcome send(UUID playerId, String idempotencyKey, String itemB64, int count);
    }

    private final Logger logger;
    private final MailGateway gateway;

    public HuntResidueMailbox(JavaPlugin plugin) {
        this(Objects.requireNonNull(plugin, "plugin").getLogger(), null);
    }

    HuntResidueMailbox(Logger logger, MailGateway gateway) {
        this.logger = logger == null ? Logger.getLogger(HuntResidueMailbox.class.getName()) : logger;
        this.gateway = gateway;
    }

    /** ローカル冪等キー（種別単位）。 */
    public static String awardKey(String encounterId, UUID playerId, String residueId, String kind) {
        return "hunt-residue:"
                + require(encounterId, "encounterId")
                + ":"
                + Objects.requireNonNull(playerId, "playerId")
                + ":"
                + require(residueId, "residueId")
                + ":"
                + require(kind, "kind");
    }

    /** メールボックス側の冪等キー: {@code hunt-residue-mail:<encounterId>:<uuid>:<residueId>:base|mvp}。 */
    public static String mailKey(String encounterId, UUID playerId, String residueId, String kind) {
        return "hunt-residue-mail:"
                + require(encounterId, "encounterId")
                + ":"
                + Objects.requireNonNull(playerId, "playerId")
                + ":"
                + require(residueId, "residueId")
                + ":"
                + require(kind, "kind");
    }

    private static String require(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    public DeliveryOutcome deliverByKey(
            UUID playerId, String idempotencyKey, String itemB64, int count) {
        if (playerId == null
                || idempotencyKey == null
                || idempotencyKey.isBlank()
                || itemB64 == null
                || itemB64.isBlank()
                || count < 1) {
            return DeliveryOutcome.EXPLICIT_REJECTED;
        }
        if (gateway != null) {
            try {
                DeliveryOutcome outcome = gateway.send(playerId, idempotencyKey, itemB64, count);
                return outcome == null ? DeliveryOutcome.OUTCOME_UNKNOWN : outcome;
            } catch (Throwable ex) {
                logger.log(
                        Level.WARNING,
                        "Hunt residue mailbox gateway threw; outcome unknown player=" + playerId
                                + " key=" + idempotencyKey,
                        ex);
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
        }
        if (!isCorePluginEnabled()) {
            logger.warning(
                    "Hunt residue mailbox unavailable (FuguCore not enabled); retaining item player="
                            + playerId
                            + " key="
                            + idempotencyKey);
            return DeliveryOutcome.CORE_UNAVAILABLE;
        }
        try {
            return CoreBridge.tryMail(playerId, idempotencyKey, itemB64, count, logger);
        } catch (Throwable ex) {
            logger.log(
                    Level.WARNING,
                    "Hunt residue mailbox bridge error; outcome unknown player=" + playerId
                            + " key=" + idempotencyKey,
                    ex);
            return DeliveryOutcome.OUTCOME_UNKNOWN;
        }
    }

    static DeliveryOutcome mapErrorCode(dev.fugu.contracts.error.FuguErrorCode code) {
        if (code == null || code == dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN) {
            return DeliveryOutcome.OUTCOME_UNKNOWN;
        }
        if (code == dev.fugu.contracts.error.FuguErrorCode.OK) {
            return DeliveryOutcome.DELIVERED;
        }
        return DeliveryOutcome.EXPLICIT_REJECTED;
    }

    private static boolean isCorePluginEnabled() {
        Plugin core = Bukkit.getPluginManager().getPlugin("FuguCore");
        return core != null && core.isEnabled();
    }

    private static final class CoreBridge {
        private CoreBridge() {}

        static DeliveryOutcome tryMail(
                UUID playerId, String idempotencyKey, String itemB64, int count, Logger logger) {
            dev.fugu.api.operation.OperationService operations =
                    service(dev.fugu.api.operation.OperationService.class);
            dev.fugu.contracts.control.ControlContext context = activeContext();
            if (operations == null || context == null) {
                logger.warning(
                        "Hunt residue mailbox skipped (Core inactive); retaining item player="
                                + playerId
                                + " key="
                                + idempotencyKey);
                return DeliveryOutcome.CORE_UNAVAILABLE;
            }
            String payload =
                    "{\"id\":\"fugu:hunt_residue\",\"count\":"
                            + Math.max(1, count)
                            + ",\"item_b64\":\""
                            + itemB64
                            + "\"}";
            dev.fugu.rewards.RewardDefinition definition =
                    new dev.fugu.rewards.RewardDefinition(
                            "hunt_residue_mail", 1, "fugu_coin", 0L, "item", payload);
            dev.fugu.api.operation.OperationService.OperationResult result;
            try {
                result =
                        new dev.fugu.rewards.RewardGrantService(operations)
                                .grant(
                                        new dev.fugu.contracts.ids.IdempotencyKey(idempotencyKey),
                                        new dev.fugu.contracts.ids.PlayerId(playerId.toString()),
                                        definition,
                                        context);
            } catch (Throwable ex) {
                logger.log(
                        Level.WARNING,
                        "Hunt residue mailbox executeReward threw; outcome unknown player=" + playerId
                                + " key=" + idempotencyKey,
                        ex);
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
            if (result == null) {
                logger.warning(
                        "Hunt residue mailbox executeReward returned null; outcome unknown player="
                                + playerId
                                + " key="
                                + idempotencyKey);
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
            DeliveryOutcome mapped = mapErrorCode(result.errorCode());
            if (mapped == DeliveryOutcome.OUTCOME_UNKNOWN) {
                logger.warning(
                        "Hunt residue mailbox grant returned COMMIT_UNKNOWN; outcome unknown player="
                                + playerId
                                + " key="
                                + idempotencyKey);
            } else if (mapped == DeliveryOutcome.EXPLICIT_REJECTED) {
                logger.warning(
                        "Hunt residue mailbox grant rejected; retaining item player="
                                + playerId
                                + " key="
                                + idempotencyKey
                                + " code="
                                + result.errorCode());
            }
            return mapped;
        }

        private static dev.fugu.contracts.control.ControlContext activeContext() {
            dev.fugu.api.control.ControlPlaneService plane =
                    service(dev.fugu.api.control.ControlPlaneService.class);
            if (plane == null
                    || plane.status().localState()
                            != dev.fugu.contracts.state.CoreLocalState.ACTIVE) {
                return null;
            }
            return plane.status().adoptedContext().orElse(null);
        }

        private static <T> T service(Class<T> type) {
            RegisteredServiceProvider<T> registration =
                    Bukkit.getServicesManager().getRegistration(type);
            return registration == null ? null : registration.getProvider();
        }
    }
}

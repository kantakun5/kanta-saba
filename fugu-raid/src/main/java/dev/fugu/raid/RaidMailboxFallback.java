package dev.fugu.raid;

import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Atomic, idempotent overflow delivery via FuguCore RewardGrantService (item_b64 mailbox).
 * Distinguishes 4 delivery outcomes so callers never double-grant after OUTCOME_UNKNOWN.
 */
public final class RaidMailboxFallback {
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
    private final java.util.function.Consumer<ItemStack> deliveredItemObserver;

    public RaidMailboxFallback(JavaPlugin plugin) {
        this(Objects.requireNonNull(plugin, "plugin").getLogger(), null, null);
    }

    RaidMailboxFallback(Logger logger, MailGateway gateway) {
        this(logger, gateway, null);
    }

    RaidMailboxFallback(
            Logger logger,
            MailGateway gateway,
            java.util.function.Consumer<ItemStack> deliveredItemObserver) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.gateway = gateway;
        this.deliveredItemObserver = deliveredItemObserver;
    }

    public static String buildIdempotencyKey(
            String runId, UUID playerId, String settlementType, String slotKey) {
        String effectiveRunId = (runId == null || runId.isBlank()) ? "unknown" : runId;
        String effectivePlayer = playerId == null ? "unknown" : playerId.toString();
        String effectiveType =
                (settlementType == null || settlementType.isBlank()) ? "extract" : settlementType;
        String effectiveSlotKey = (slotKey == null || slotKey.isBlank()) ? "slot0" : slotKey;
        return "raid:p4:"
                + effectiveRunId
                + ":"
                + effectivePlayer
                + ":"
                + effectiveType
                + ":"
                + effectiveSlotKey;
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
                DeliveryOutcome outcome =
                        gateway.send(playerId, idempotencyKey, itemB64, count);
                return outcome == null ? DeliveryOutcome.OUTCOME_UNKNOWN : outcome;
            } catch (RuntimeException | LinkageError ex) {
                logger.warning(
                        "Raid mailbox gateway threw exception; outcome unknown player="
                                + playerId
                                + " key="
                                + idempotencyKey
                                + ": "
                                + ex.getMessage());
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
        }
        if (!isCorePluginEnabled()) {
            logger.warning(
                    "Raid mailbox unavailable (FuguCore not enabled); retaining item player="
                            + playerId
                            + " key="
                            + idempotencyKey);
            return DeliveryOutcome.CORE_UNAVAILABLE;
        }
        try {
            return CoreBridge.tryMail(playerId, idempotencyKey, itemB64, count, logger);
        } catch (LinkageError | RuntimeException ex) {
            logger.warning(
                    "Raid mailbox bridge error; outcome unknown player="
                            + playerId
                            + " key="
                            + idempotencyKey
                            + ": "
                            + ex.getMessage());
            return DeliveryOutcome.OUTCOME_UNKNOWN;
        }
    }

    public DeliveryOutcome deliverByKey(
            UUID playerId, String idempotencyKey, ItemStack untaggedClone) {
        if (playerId == null
                || idempotencyKey == null
                || idempotencyKey.isBlank()
                || untaggedClone == null
                || untaggedClone.getType().isAir()) {
            return DeliveryOutcome.EXPLICIT_REJECTED;
        }
        ItemStack clean = untaggedClone.clone();
        RaidLootTag.clearToVanilla(clean);
        if (deliveredItemObserver != null) {
            deliveredItemObserver.accept(clean.clone());
        }
        String encoded;
        try {
            encoded = Base64.getEncoder().encodeToString(clean.serializeAsBytes());
        } catch (RuntimeException ex) {
            logger.warning(
                    "Raid overflow item serialize failed; RPC not sent player="
                            + playerId
                            + " key="
                            + idempotencyKey
                            + ": "
                            + ex.getMessage());
            return DeliveryOutcome.CORE_UNAVAILABLE;
        }
        int count = Math.max(1, clean.getAmount());
        return deliverByKey(playerId, idempotencyKey, encoded, count);
    }

    public DeliveryOutcome deliverOverflowDetailed(
            UUID playerId,
            String runId,
            String settlementType,
            String slotKey,
            ItemStack untaggedClone) {
        if (playerId == null || untaggedClone == null || untaggedClone.getType().isAir()) {
            return DeliveryOutcome.EXPLICIT_REJECTED;
        }
        String idempotencyKey =
                buildIdempotencyKey(runId, playerId, settlementType, slotKey);
        return deliverByKey(playerId, idempotencyKey, untaggedClone);
    }

    public boolean deliverToMailbox(
            UUID playerId,
            String runId,
            String settlementType,
            int slotIndex,
            ItemStack untaggedClone) {
        return deliverOverflow(playerId, runId, settlementType, "slot" + slotIndex, untaggedClone);
    }

    public boolean deliverOverflow(
            Player player,
            String runId,
            String settlementType,
            String slotKey,
            ItemStack untaggedClone) {
        if (player == null) {
            return false;
        }
        return deliverOverflow(player.getUniqueId(), runId, settlementType, slotKey, untaggedClone);
    }

    public boolean deliverOverflow(
            UUID playerId,
            String runId,
            String settlementType,
            String slotKey,
            ItemStack untaggedClone) {
        return deliverOverflowDetailed(playerId, runId, settlementType, slotKey, untaggedClone)
                == DeliveryOutcome.DELIVERED;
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
                UUID playerId,
                String idempotencyKey,
                String itemB64,
                int count,
                Logger logger) {
            dev.fugu.api.operation.OperationService operations =
                    service(dev.fugu.api.operation.OperationService.class);
            dev.fugu.contracts.control.ControlContext context = activeContext();
            if (operations == null || context == null) {
                logger.warning(
                        "Raid mailbox skipped (Core inactive); retaining item player="
                                + playerId
                                + " key="
                                + idempotencyKey);
                return DeliveryOutcome.CORE_UNAVAILABLE;
            }
            String payload =
                    "{\"id\":\"fugu:raid_loot\",\"count\":"
                            + Math.max(1, count)
                            + ",\"item_b64\":\""
                            + itemB64
                            + "\"}";
            dev.fugu.rewards.RewardDefinition definition =
                    new dev.fugu.rewards.RewardDefinition(
                            "raid_extract_overflow", 1, "fugu_coin", 0L, "item", payload);
            dev.fugu.api.operation.OperationService.OperationResult result;
            try {
                result =
                        new dev.fugu.rewards.RewardGrantService(operations)
                                .grant(
                                        new dev.fugu.contracts.ids.IdempotencyKey(idempotencyKey),
                                        new dev.fugu.contracts.ids.PlayerId(playerId.toString()),
                                        definition,
                                        context);
            } catch (RuntimeException | LinkageError ex) {
                logger.warning(
                        "Raid mailbox executeReward threw exception; outcome unknown player="
                                + playerId
                                + " key="
                                + idempotencyKey
                                + ": "
                                + ex.getMessage());
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
            if (result == null) {
                logger.warning(
                        "Raid mailbox executeReward returned null; outcome unknown player="
                                + playerId
                                + " key="
                                + idempotencyKey);
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
            DeliveryOutcome mapped = mapErrorCode(result.errorCode());
            if (mapped == DeliveryOutcome.OUTCOME_UNKNOWN) {
                logger.warning(
                        "Raid mailbox grant returned COMMIT_UNKNOWN; outcome unknown player="
                                + playerId
                                + " key="
                                + idempotencyKey);
            } else if (mapped == DeliveryOutcome.EXPLICIT_REJECTED) {
                logger.warning(
                        "Raid mailbox grant rejected; retaining item player="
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

package dev.fugu.api.map;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Death escrow lifecycle SPI (pure Java DTOs only; no Bukkit/Paper types).
 *
 * <p>Death items are passed by value: item identity is carried by {@code materialKey} /
 * {@code displayName} summaries and spawned item entities by their {@link UUID} only, so dialects
 * on the Paper side resolve entities on the main thread without leaking Bukkit types into this
 * API. Notifications are synchronous on the producer thread.
 */
public interface DeathLifecycleSpi {

    record DeathItemSummary(
            String materialKey,
            String displayName,
            int amount,
            List<String> enchantHighlights,
            boolean highValue) {
        public DeathItemSummary {
            Objects.requireNonNull(materialKey, "materialKey");
            Objects.requireNonNull(displayName, "displayName");
            if (amount < 1) {
                throw new IllegalArgumentException("amount must be >= 1: " + amount);
            }
            enchantHighlights =
                    List.copyOf(Objects.requireNonNull(enchantHighlights, "enchantHighlights"));
        }
    }

    record DeathEscrowCreatedEvent(
            UUID escrowId,
            UUID playerUuid,
            String worldName,
            double x,
            double y,
            double z,
            String cause,
            long diedAtMs,
            long expiresAtMs,
            int totalStacks,
            int totalItems,
            List<DeathItemSummary> keyItems) {
        public DeathEscrowCreatedEvent {
            Objects.requireNonNull(escrowId, "escrowId");
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(worldName, "worldName");
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("x/y/z must be finite");
            }
            Objects.requireNonNull(cause, "cause");
            if (diedAtMs < 0) {
                throw new IllegalArgumentException("diedAtMs must be >= 0: " + diedAtMs);
            }
            if (expiresAtMs < 0) {
                throw new IllegalArgumentException("expiresAtMs must be >= 0: " + expiresAtMs);
            }
            if (totalStacks < 0) {
                throw new IllegalArgumentException("totalStacks must be >= 0: " + totalStacks);
            }
            if (totalItems < 0) {
                throw new IllegalArgumentException("totalItems must be >= 0: " + totalItems);
            }
            keyItems = List.copyOf(Objects.requireNonNull(keyItems, "keyItems"));
        }
    }

    record DeathEscrowDroppedEvent(
            UUID escrowId,
            UUID playerUuid,
            String worldName,
            double x,
            double y,
            double z,
            int droppedStacks,
            int droppedItems,
            List<DeathItemSummary> droppedKeyItems,
            List<UUID> spawnedItemEntityIds,
            long droppedAtMs) {
        public DeathEscrowDroppedEvent {
            Objects.requireNonNull(escrowId, "escrowId");
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(worldName, "worldName");
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("x/y/z must be finite");
            }
            if (droppedStacks < 0) {
                throw new IllegalArgumentException(
                        "droppedStacks must be >= 0: " + droppedStacks);
            }
            if (droppedItems < 0) {
                throw new IllegalArgumentException("droppedItems must be >= 0: " + droppedItems);
            }
            if (droppedAtMs < 0) {
                throw new IllegalArgumentException("droppedAtMs must be >= 0: " + droppedAtMs);
            }
            droppedKeyItems =
                    List.copyOf(Objects.requireNonNull(droppedKeyItems, "droppedKeyItems"));
            spawnedItemEntityIds =
                    List.copyOf(
                            Objects.requireNonNull(
                                    spawnedItemEntityIds, "spawnedItemEntityIds"));
        }
    }

    record DeathEscrowResolvedEvent(
            UUID escrowId, UUID playerUuid, boolean fullyRecovered, long resolvedAtMs) {
        public DeathEscrowResolvedEvent {
            Objects.requireNonNull(escrowId, "escrowId");
            Objects.requireNonNull(playerUuid, "playerUuid");
            if (resolvedAtMs < 0) {
                throw new IllegalArgumentException("resolvedAtMs must be >= 0: " + resolvedAtMs);
            }
        }
    }

    void onDeathEscrowCreated(DeathEscrowCreatedEvent event);

    void onDeathEscrowDropped(DeathEscrowDroppedEvent event);

    void onDeathEscrowResolved(DeathEscrowResolvedEvent event);
}

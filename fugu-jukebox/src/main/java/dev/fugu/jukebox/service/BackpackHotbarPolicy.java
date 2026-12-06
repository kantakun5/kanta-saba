package dev.fugu.jukebox.service;

import dev.fugu.jukebox.store.JukeboxRegistry;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure hotbar-availability and backpack pickup transaction policy (Req 10 & JB-02).
 * Guarantees that if hotbar slots 0..8 are all full, pickup is refused with the exact
 * Japanese message "「ホットバーを開けてください」" and neither the block nor JukeboxRegistry is mutated.
 */
public final class BackpackHotbarPolicy {
    public static final int HOTBAR_SIZE = 9;
    public static final String HOTBAR_FULL_MESSAGE = "「ホットバーを開けてください」";

    public enum Status {
        OK,
        HOTBAR_FULL,
        NOT_OWNER,
        ALREADY_CARRYING,
        NOT_FOUND,
        INVALID_STATE,
        IO_ERROR
    }

    public record PickupDecision(
            Status status,
            int hotbarSlot,
            JukeboxRegistry.JukeboxInstance instance,
            String message
    ) {
        public boolean ok() {
            return status == Status.OK;
        }
    }

    private BackpackHotbarPolicy() {
    }

    /**
     * Finds the first empty hotbar slot in indices [0..8], or returns -1 if all 9 slots are occupied.
     */
    public static int findFirstEmptyHotbarSlot(boolean[] hotbarOccupied9) {
        Objects.requireNonNull(hotbarOccupied9, "hotbarOccupied9");
        if (hotbarOccupied9.length < HOTBAR_SIZE) {
            throw new IllegalArgumentException("Expected at least 9 hotbar slots");
        }
        for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
            if (!hotbarOccupied9[slot]) {
                return slot;
            }
        }
        return -1;
    }

    /**
     * Evaluates ownership, existing carry state, and hotbar vacancy BEFORE committing
     * PLACED -> CARRIED atomically in JukeboxRegistry.
     */
    public static PickupDecision attemptPickupFromPlaced(
            JukeboxRegistry registry,
            UUID instanceId,
            UUID actorUuid,
            boolean isAdmin,
            boolean[] hotbarOccupied9
    ) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(actorUuid, "actorUuid");
        Optional<JukeboxRegistry.JukeboxInstance> opt = registry.findById(instanceId);
        if (opt.isEmpty()) {
            return new PickupDecision(Status.NOT_FOUND, -1, null, "ジュークボックスが見つかりません");
        }
        JukeboxRegistry.JukeboxInstance current = opt.get();
        if (!registry.canModify(current, actorUuid, isAdmin)) {
            return new PickupDecision(Status.NOT_OWNER, -1, null, "他人のジュークボックスは操作できません");
        }
        if (current.state() != JukeboxRegistry.State.PLACED) {
            return new PickupDecision(Status.INVALID_STATE, -1, null, "このジュークボックスは現在背負えません");
        }
        Optional<JukeboxRegistry.JukeboxInstance> alreadyCarried = registry.findCarriedByOwner(actorUuid);
        if (alreadyCarried.isPresent()) {
            return new PickupDecision(Status.ALREADY_CARRYING, -1, null, "すでにジュークボックスを背負っています");
        }
        int freeSlot = findFirstEmptyHotbarSlot(hotbarOccupied9);
        if (freeSlot < 0) {
            return new PickupDecision(Status.HOTBAR_FULL, -1, null, HOTBAR_FULL_MESSAGE);
        }
        try {
            JukeboxRegistry.TransitionResult tr = registry.transitionPlacedToCarried(instanceId, actorUuid, isAdmin);
            if (!tr.ok()) {
                return new PickupDecision(Status.INVALID_STATE, -1, null, tr.error());
            }
            return new PickupDecision(Status.OK, freeSlot, tr.instance(), "ジュークボックスを背負いました");
        } catch (IOException e) {
            return new PickupDecision(Status.IO_ERROR, -1, null, "保存に失敗しました");
        }
    }

    /**
     * Evaluates hotbar vacancy BEFORE creating a brand-new CARRIED backpack jukebox (for /jb backpack).
     */
    public static PickupDecision attemptCreateNewBackpack(
            JukeboxRegistry registry,
            UUID ownerUuid,
            boolean[] hotbarOccupied9
    ) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        if (registry.findCarriedByOwner(ownerUuid).isPresent()) {
            return new PickupDecision(Status.ALREADY_CARRYING, -1, null, "すでにジュークボックスを背負っています");
        }
        int freeSlot = findFirstEmptyHotbarSlot(hotbarOccupied9);
        if (freeSlot < 0) {
            return new PickupDecision(Status.HOTBAR_FULL, -1, null, HOTBAR_FULL_MESSAGE);
        }
        try {
            JukeboxRegistry.TransitionResult tr = registry.createCarried(ownerUuid);
            if (!tr.ok()) {
                return new PickupDecision(Status.INVALID_STATE, -1, null, tr.error());
            }
            return new PickupDecision(Status.OK, freeSlot, tr.instance(), "背負いジュークボックスを装備しました");
        } catch (IOException e) {
            return new PickupDecision(Status.IO_ERROR, -1, null, "保存に失敗しました");
        }
    }
}

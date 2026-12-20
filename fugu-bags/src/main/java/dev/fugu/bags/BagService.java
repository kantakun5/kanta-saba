package dev.fugu.bags;

import dev.fugu.core.api.BagCurseSpi;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public final class BagService implements BagQueryService, BagCurseSpi {
    private final BagStore store;
    private final BagGui gui;
    private Function<BagInstance, ItemStack> shellFactory =
            instance -> BagItems.create(instance.rarity(), instance.id(), instance.generation());

    public BagService(BagStore store, BagGui gui) {
        this.store = store;
        this.gui = gui;
    }

    /** Test seam for physical shell creation; production always uses {@link BagItems#create}. */
    void setShellFactoryForTest(Function<BagInstance, ItemStack> factory) {
        this.shellFactory =
                factory == null
                        ? instance ->
                                BagItems.create(
                                        instance.rarity(), instance.id(), instance.generation())
                        : factory;
    }

    public BagStore store() {
        return store;
    }

    public ItemStack createBag(BagRarity rarity) {
        return createBagInternal(null, rarity);
    }

    /**
     * B-271 Dot改訂 §8.2: grants a bag by registering the instance, creating the physical shell,
     * and delivering that exact shell into the target inventory inside one journaled operation.
     * The operation reaches {@code CONFIRMED} only after the registration, the inventory receipt
     * (same instance id, amount 1), and the confirmed {@code bags.yml} save + read-back all
     * reconcile under the same op. Overflow (no durable inventory receipt), generation/hold loss,
     * or an unknown outcome returns {@code null} and holds the store instead of handing out a
     * one-sided grant.
     */
    public ItemStack grantBag(Player target, BagRarity rarity) {
        if (target == null || !target.isOnline()) {
            return null;
        }
        return createBagInternal(target, rarity);
    }

    private ItemStack createBagInternal(Player target, BagRarity rarity) {
        // B-271 §8.2: refuse before registering or creating any item while writes are blocked.
        // The physical shell is created inside the journaled effect (after ACCEPTED/PROCESSING
        // are durable), never after CONFIRMED, so a shell-only or ledger-only outcome cannot
        // confirm. DENIED/UNKNOWN return null: no shell is handed to the caller.
        if (BagWriteGuard.isBlocked(store)) {
            return null;
        }
        // B-271追加: a targeted grant into a full inventory is refused before registerNow /
        // addItem and before any journal append, so it can never become a partial-add UNKNOWN
        // that holds the whole ledger (and can never be replayed as a duplicate on restart).
        if (target != null && !hasRoomForBagShell(target)) {
            return null;
        }
        BagRarity effective = rarity == null ? BagRarity.COMMON : rarity;
        UUID id = UUID.randomUUID();
        BagInstance instance = new BagInstance(id, effective);
        AtomicReference<ItemStack> shell = new AtomicReference<>();
        String payload =
                "bag="
                        + id
                        + ";rarity="
                        + effective.name()
                        + ";amount=1;delivery="
                        + (target == null ? "shell" : "inventory");
        BagStore.OpResult result =
                store.runOperation(
                        "CREATE",
                        payload,
                        List.of("EFFECT", "PLAYER_DELIVERY"),
                        () -> {
                            store.registerNow(instance);
                            ItemStack created = shellFactory.apply(instance);
                            if (created == null) {
                                throw new IllegalStateException("bag shell creation refused");
                            }
                            shell.set(created);
                            if (target != null) {
                                var leftover = target.getInventory().addItem(created);
                                if (leftover == null || !leftover.isEmpty()) {
                                    throw new IllegalStateException("bag delivery overflow");
                                }
                            }
                        },
                        // Both sides, same op/target/quantity: the ledger registration must be
                        // the exact instance created here, the physical shell must carry that
                        // instance id/rarity/generation at amount 1, and a targeted grant must
                        // read back exactly one such shell from the target inventory. A
                        // pre-written PDC shell or a bags.yml-only save is never receipt proof.
                        () -> store.get(id) == instance
                                && isCreatedShell(shell.get(), instance, effective)
                                && (target == null || countBagShells(target, id) == 1L));
        return result.confirmed() ? shell.get() : null;
    }

    private static boolean isCreatedShell(
            ItemStack shell, BagInstance instance, BagRarity effective) {
        return shell != null
                && shell.getAmount() == 1
                && BagItems.instanceId(shell).filter(instance.id()::equals).isPresent()
                && BagItems.rarity(shell).map(rarity -> rarity == effective).orElse(false)
                && BagItems.generation(shell) == instance.generation();
    }

    /**
     * Whether the target inventory can receive one fresh bag shell (amount 1). The production
     * shell is a {@code BUNDLE} with a unique instance id, so the probe uses {@link
     * PlayerFit#countRoom} against a plain bundle template; when a real probe stack cannot be
     * built in the current runtime (headless tests), the certain fallback is a plain empty-slot
     * scan of the storage contents. Either way a full inventory is detected before any effect.
     */
    private static boolean hasRoomForBagShell(Player target) {
        org.bukkit.inventory.PlayerInventory inventory = target.getInventory();
        if (inventory == null) {
            return false;
        }
        try {
            ItemStack probe = new ItemStack(org.bukkit.Material.BUNDLE, 1);
            return PlayerFit.countRoom(inventory, probe) >= 1;
        } catch (Throwable ex) {
            ItemStack[] storage = inventory.getStorageContents();
            if (storage == null) {
                return false;
            }
            for (ItemStack slot : storage) {
                if (slot == null || BagCurseRules.isAir(slot.getType())) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Amount of shells for {@code bagId} currently in the player's inventory (receipt read-back). */
    private static long countBagShells(Player player, UUID bagId) {
        long total = 0L;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack != null && bagId.equals(BagItems.instanceId(stack).orElse(null))) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    @Override
    public ItemStack createEmptyBag(String rarity) {
        return BagRarity.parse(rarity).map(this::createBag).orElse(null);
    }

    @Override
    public String rarityName(ItemStack stack) {
        return BagItems.rarity(stack).map(BagRarity::name).orElse(null);
    }

    @Override
    public boolean retireIfEmpty(ItemStack stack) {
        if (BagWriteGuard.isBlocked(store)) {
            return false;
        }
        BagInstance instance = resolve(stack);
        if (instance == null || !instance.isEmpty()) {
            return false;
        }
        return deleteBagInstance(instance.id());
    }

    public boolean openHeld(Player player) {
        ItemStack held = player.getInventory().getItemInMainHand();
        if (!BagItems.isBag(held)) {
            held = findFirstBag(player);
        }
        if (!BagItems.isBag(held)) {
            player.sendMessage("§cバッグを手に持ってください");
            return false;
        }
        return open(player, held);
    }

    public boolean open(Player player, ItemStack bagItem) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return false;
        }
        // B-271/LB01: never open (and thereby enable item movement in) a blocked store.
        // B-271 §8.2: held/degraded stores refuse with the matching held/blocked message.
        if (BagWriteGuard.refuseIfBlocked(store, () -> player.sendMessage(BagWriteGuard.messageFor(store)))) {
            return false;
        }
        BagInstance instance = resolve(bagItem);
        if (instance == null) {
            player.sendMessage("§cこれはバックパックではありません");
            return false;
        }
        if (BagItems.generation(bagItem) != instance.generation()) {
            player.sendMessage("§cこのバッグは無効なコピーです（quarantine）");
            return false;
        }
        if (instance.lock() == BagInstance.Lock.ESCROW) {
            player.sendMessage("§c死亡保管中のため開けません");
            return false;
        }
        if (instance.isOpen()) {
            if (isActiveViewer(instance)) {
                player.sendMessage(
                        player.getUniqueId().equals(instance.openBy())
                                ? "§cこのバッグはすでに開いています"
                                : "§c他の人が使用中です");
                return false;
            }
            instance.unlockOpen(instance.openBy(), instance.openView());
        }
        Inventory inv = gui.createInventory(instance, bagItem);
        if (!instance.tryLockOpen(player.getUniqueId(), inv)) {
            player.sendMessage("§c今は開けません");
            return false;
        }
        boolean opened = false;
        try {
            opened = gui.openInventory(player, inv);
            return opened;
        } finally {
            if (!opened) {
                instance.unlockOpen(player.getUniqueId(), inv);
            }
        }
    }

    private static boolean isActiveViewer(BagInstance instance) {
        UUID viewerId = instance.openBy();
        Object openView = instance.openView();
        if (viewerId == null || openView == null) {
            return false;
        }
        Player viewer = Bukkit.getPlayer(viewerId);
        if (viewer == null || !viewer.isOnline() || viewer.isDead()) {
            return false;
        }
        Inventory top = viewer.getOpenInventory().getTopInventory();
        return openView.equals(top)
                && top.getHolder() instanceof BagGui.Holder holder
                && instance.id().equals(holder.instanceId());
    }

    public BagInstance resolve(ItemStack bagItem) {
        UUID id = BagItems.instanceId(bagItem).orElse(null);
        if (id == null) {
            return null;
        }
        BagInstance existing = store.get(id);
        if (existing != null) {
            return existing;
        }
        return null;
    }

    public void guiRefresh(Player player, BagInstance instance, Inventory top, ItemStack shell) {
        if (BagWriteGuard.isBlocked(store)) {
            return;
        }
        gui.refresh(instance, top);
        refreshShell(player, instance, shell);
    }

    public void refreshShell(ItemStack bagItem, BagInstance instance) {
        refreshShell(null, instance, bagItem);
    }

    public void refreshShell(Player player, BagInstance instance, ItemStack shell) {
        if (instance == null || BagWriteGuard.isBlocked(store)) {
            return;
        }
        if (shell != null) {
            BagItems.refreshLore(shell, instance);
        }
        if (player != null) {
            for (ItemStack stack : player.getInventory().getContents()) {
                if (instance.id().equals(BagItems.instanceId(stack).orElse(null))) {
                    BagItems.refreshLore(stack, instance);
                }
            }
            ItemStack cursor = player.getItemOnCursor();
            if (instance.id().equals(BagItems.instanceId(cursor).orElse(null))) {
                BagItems.refreshLore(cursor, instance);
            }
        }
        // B-271 §8.2 + Dot改訂 (public void API): lore refresh is cosmetic derivation, not a
        // success signal. Uses the result-bearing path as an approved Lane A caller; the future
        // is deliberately not treated as confirmation, a failed write holds the store inside
        // writeSnapshot (re-adjudicated at queued execution time), and every later operation
        // then refuses with the held message.
        store.saveAsyncWithResult();
    }

    @Override
    public boolean isBag(ItemStack stack) {
        return BagItems.isBag(stack);
    }

    @Override
    public boolean isEmptyBag(ItemStack stack) {
        BagInstance instance = resolve(stack);
        return instance != null && instance.isEmpty();
    }

    @Override
    public boolean isFilledBag(ItemStack stack) {
        UUID id = BagItems.instanceId(stack).orElse(null);
        if (id == null) {
            return false;
        }
        BagInstance instance = store.get(id);
        if (instance == null) {
            return true;
        }
        return !instance.isEmpty();
    }

    @Override
    public UUID instanceId(ItemStack stack) {
        return BagItems.instanceId(stack).orElse(null);
    }

    @Override
    public boolean isLedgerWritable() {
        return store.isLedgerWritable();
    }

    @Override
    public int deathKeepLinkVersion() {
        return 1;
    }

    @Override
    public long bagLoadGeneration() {
        return store.loadGeneration();
    }

    @Override
    public void lockEscrow(ItemStack stack) {
        // B-271 Dot改訂 §8.2 (公開API互換): the original void signature is restored. A void return
        // is never confirmation — death-escrow flows must use tryLockEscrowForDeathKeep and its
        // EscrowLinkResult. This legacy entry still applies the lock through the same journaled
        // lifecycle when the ledger is cleanly writable (previously: lock + saveAsync), and does
        // nothing at all when blocked/held/degraded, but callers must not read success into it.
        tryLockEscrowForDeathKeep(stack, null, store.loadGeneration(), 0L);
    }

    @Override
    public void unlockEscrow(ItemStack stack) {
        // Legacy void entry; see lockEscrow. Death-escrow flows must use the typed try* entry.
        tryUnlockEscrowForDeathKeep(stack, null, store.loadGeneration(), 0L);
    }

    @Override
    public EscrowLinkResult tryLockEscrowForDeathKeep(
            ItemStack stack, String sharedOpId, long expectedBagLoadGeneration, long peerGeneration) {
        return tryEscrowLink(true, stack, sharedOpId, expectedBagLoadGeneration, peerGeneration);
    }

    @Override
    public EscrowLinkResult tryUnlockEscrowForDeathKeep(
            ItemStack stack, String sharedOpId, long expectedBagLoadGeneration, long peerGeneration) {
        return tryEscrowLink(false, stack, sharedOpId, expectedBagLoadGeneration, peerGeneration);
    }

    private EscrowLinkResult tryEscrowLink(
            boolean lock, ItemStack stack, String sharedOpId,
            long expectedBagLoadGeneration, long peerGeneration) {
        if (stack == null) {
            return EscrowLinkResult.NOT_APPLIED;
        }
        BagInstance instance = resolve(stack);
        if (instance == null) {
            return EscrowLinkResult.NOT_APPLIED;
        }
        UUID parentOpId = parentIdForSharedOp(sharedOpId, instance.id(), lock);
        BagOperationJournal journal = store.operationJournal();
        if (journal.hasParent(parentOpId)) {
            // Idempotent retry only for the same shared op + same bag + same kind (the parent
            // id is derived from all three): answer from the journaled evidence, never
            // re-apply the effect. A COMPENSATED parent is an opposite/manual outcome, never
            // a confirmation of this lock/unlock, so it stays UNKNOWN (held) instead of being
            // mapped to CONFIRMED.
            return resultForJournaledParent(parentOpId, journal, instance, lock);
        }
        if (expectedBagLoadGeneration != store.loadGeneration()) {
            return EscrowLinkResult.STALE;
        }
        if (!isLedgerWritable()) {
            // Blocked/degraded/held before the first side effect: provably not applied.
            return EscrowLinkResult.NOT_APPLIED;
        }
        String payload =
                "bag="
                        + instance.id()
                        + ";shared="
                        + (sharedOpId == null ? "" : sharedOpId)
                        + ";kind="
                        + (lock ? "LOCK_ESCROW" : "UNLOCK_ESCROW")
                        + ";bagGen="
                        + expectedBagLoadGeneration
                        + ";peerGen="
                        + peerGeneration
                        + ";link=deathkeep-v1";
        BagStore.OpResult result =
                store.runOperationForParent(
                        parentOpId,
                        lock ? "LOCK_ESCROW" : "UNLOCK_ESCROW",
                        payload,
                        List.of("EFFECT"),
                        () -> {
                            if (lock) {
                                closeOpenView(instance.id());
                                instance.lockEscrow();
                            } else {
                                instance.unlockEscrow();
                            }
                        },
                        () -> instance.lock()
                                == (lock ? BagInstance.Lock.ESCROW : BagInstance.Lock.NONE));
        return switch (result.outcome()) {
            case CONFIRMED -> EscrowLinkResult.CONFIRMED;
            // DENIED here means the effect never ran (refused before sending): not applied.
            case DENIED -> EscrowLinkResult.NOT_APPLIED;
            case UNKNOWN -> EscrowLinkResult.UNKNOWN;
        };
    }

    /**
     * Maps the caller-shared death-escrow op id to the journal parent id for ONE bag and ONE
     * kind. The same shared op is legitimately presented once per bag (and once for lock and
     * once for unlock) by the death-escrow caller, so the bag id and the lock/unlock kind are
     * part of the deterministic derivation: each (shared, bag, kind) triple gets its own
     * journal parent, its own effect, and its own outcome, while a retry of the exact same
     * triple derives the same parent and is answered idempotently from the journal. A
     * UUID-shaped shared id does NOT pass through unchanged for the same reason; the original
     * shared id is preserved verbatim in the recovery payload. A blank shared id (the legacy
     * void entries) keeps the previous fresh-random behaviour.
     */
    private static UUID parentIdForSharedOp(String sharedOpId, UUID bagId, boolean lock) {
        if (sharedOpId == null || sharedOpId.isBlank()) {
            return UUID.randomUUID();
        }
        String material =
                "bag-deathkeep:"
                        + sharedOpId.trim()
                        + ":bag="
                        + bagId
                        + ":kind="
                        + (lock ? "LOCK_ESCROW" : "UNLOCK_ESCROW");
        return UUID.nameUUIDFromBytes(material.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Answers a retry from journaled evidence. {@code CONFIRMED} is reported only when the
     * aggregate parent state is {@code CONFIRMED}, every stage child confirmed — a parent line
     * alone never confirms a child that is {@code UNKNOWN} — <em>and</em> the bag's current lock
     * still matches this op's target state. A later lock/unlock change since the journaled op
     * means the journaled outcome no longer describes the current target state, so the retry
     * stays {@code UNKNOWN} (held, never re-applied) instead of reporting a stale confirmation.
     * {@code COMPENSATED} (a manual reversal outcome) and every non-terminal/unknown state stay
     * {@code UNKNOWN} so the caller holds the escrow instead of treating it as applied.
     */
    private static EscrowLinkResult resultForJournaledParent(
            UUID parentOpId, BagOperationJournal journal, BagInstance instance, boolean lock) {
        BagOperationJournal.State state = journal.parentState(parentOpId);
        if (state == BagOperationJournal.State.CONFIRMED) {
            for (String stage : List.of("PARENT", "EFFECT", "BAG_LEDGER")) {
                if (journal.childState(parentOpId, stage) != BagOperationJournal.State.CONFIRMED) {
                    return EscrowLinkResult.UNKNOWN;
                }
            }
            BagInstance.Lock expected = lock ? BagInstance.Lock.ESCROW : BagInstance.Lock.NONE;
            return instance.lock() == expected
                    ? EscrowLinkResult.CONFIRMED
                    : EscrowLinkResult.UNKNOWN;
        }
        return switch (state) {
            case DENIED -> EscrowLinkResult.NOT_APPLIED;
            case COMPENSATED, UNKNOWN, PROCESSING, ACCEPTED -> EscrowLinkResult.UNKNOWN;
            case CONFIRMED -> EscrowLinkResult.UNKNOWN; // unreachable, handled above
            case null -> EscrowLinkResult.UNKNOWN;
        };
    }

    @Override
    public void closeOpenView(UUID instanceId) {
        BagInstance instance = store.get(instanceId);
        if (instance == null) {
            return;
        }
        UUID viewer = instance.openBy();
        Object view = instance.openView();
        if (viewer != null && Bukkit.getServer() != null) {
            Player player = Bukkit.getPlayer(viewer);
            if (player != null) {
                Inventory top = player.getOpenInventory().getTopInventory();
                if (top.getHolder() instanceof BagGui.Holder holder
                        && instanceId.equals(holder.instanceId())
                        && (view == null || view.equals(top))) {
                    player.closeInventory();
                }
            }
        }
        instance.unlockOpen(viewer, view);
    }

    @Override
    public long contentsValueMinor(ItemStack bag, ToLongFunction<ItemStack> quoteUnit) {
        BagInstance instance = resolve(bag);
        if (instance == null) {
            return 0L;
        }
        return instance.contentsValueMinor(quoteUnit);
    }

    @Override
    public int usedSlots(ItemStack bag) {
        BagInstance instance = resolve(bag);
        return instance == null ? 0 : instance.usedSlots();
    }

    @Override
    public int slotCount(ItemStack bag) {
        BagInstance instance = resolve(bag);
        return instance == null ? 0 : instance.slotCount();
    }

    @Override
    public List<BagInstance.PreviewLine> contentsPreview(ItemStack bag, int maxLines) {
        BagInstance instance = resolve(bag);
        if (instance == null) {
            return List.of();
        }
        return instance.previewLines(maxLines);
    }

    /**
     * Pickup auto-collect: only types already stored in a carried bag. Does not open new slots.
     */
    @Override
    public int maxVanishingLevelInBag(UUID bagId) {
        if (bagId == null) {
            return 0;
        }
        BagInstance instance = store.get(bagId);
        if (instance == null) {
            return 0;
        }
        int max = 0;
        for (int i = 0; i < instance.slotCount(); i++) {
            BagSlot slot = instance.slot(i);
            if (slot == null || slot.isEmpty()) {
                continue;
            }
            max = Math.max(max, BagCurseRules.vanishingLevel(slot.prototype()));
        }
        return max;
    }

    @Override
    public boolean bagHasVanishingContents(UUID bagId) {
        return maxVanishingLevelInBag(bagId) > 0;
    }

    @Override
    public int stripVanishingItemsInBag(UUID bagId) {
        if (bagId == null || BagWriteGuard.isBlocked(store)) {
            return 0;
        }
        BagInstance instance = store.get(bagId);
        if (instance == null) {
            return 0;
        }
        // B-271 §8.2: read-only prescan so the ACCEPTED recovery payload names the slots the
        // effect is about to clear; the count is reported only on CONFIRMED. On DENIED nothing
        // was cleared; on UNKNOWN the memory state may already be stripped, the store is held,
        // and 0 is returned so callers do not present the sweep as successfully persisted.
        StringJoiner slotIds = new StringJoiner(",");
        List<Integer> vanishingSlots = new ArrayList<>();
        for (int i = 0; i < instance.slotCount(); i++) {
            BagSlot slot = instance.slot(i);
            if (slot != null
                    && !slot.isEmpty()
                    && BagCurseRules.vanishingLevel(slot.prototype()) > 0) {
                slotIds.add(Integer.toString(i));
                vanishingSlots.add(i);
            }
        }
        AtomicInteger cleared = new AtomicInteger();
        BagStore.OpResult result =
                store.runOperation(
                        "STRIP_VANISHING",
                        "bag=" + bagId + ";slots=" + slotIds,
                        List.of("EFFECT"),
                        () -> {
                            closeOpenView(bagId);
                            cleared.set(instance.stripVanishingSlots());
                        },
                        // Both-sides reconciliation for this ledger-only effect, same op/target:
                        // exactly the prescanned number of vanishing slots must have been
                        // cleared, no vanishing item may remain in any slot afterwards, and the
                        // open view closed by the effect must actually be closed. A slot emptied
                        // by something else, a newly appeared vanishing item, or a still-open
                        // view is a one-sided outcome and stays UNKNOWN.
                        () -> {
                            if (cleared.get() != vanishingSlots.size()) {
                                return false;
                            }
                            for (int i = 0; i < instance.slotCount(); i++) {
                                BagSlot slot = instance.slot(i);
                                if (slot != null
                                        && !slot.isEmpty()
                                        && BagCurseRules.vanishingLevel(slot.prototype()) > 0) {
                                    return false;
                                }
                            }
                            return !instance.isOpen();
                        });
        return result.confirmed() ? cleared.get() : 0;
    }

    @Override
    public boolean deleteBagInstance(UUID bagId) {
        if (bagId == null || BagWriteGuard.isBlocked(store)) {
            return false;
        }
        BagInstance instance = store.get(bagId);
        if (instance == null) {
            return false;
        }
        // B-271 §8.2: closing the view is part of the journaled effect (after PROCESSING), and
        // true is returned only when the deletion reached CONFIRMED. Both sides reconcile under
        // the same op/target: the retained instance must no longer be open (view side closed by
        // the effect) and the ledger row must be gone, before the confirmed save + read-back.
        BagStore.OpResult result =
                store.runOperation(
                        "DELETE",
                        "bag=" + bagId,
                        List.of("EFFECT"),
                        () -> {
                            closeOpenView(bagId);
                            store.removeNow(bagId);
                        },
                        () -> store.get(bagId) == null && !instance.isOpen());
        return result.confirmed();
    }

    /**
     * The ground side of a pickup deposit, as a testable seam: the pickup listener wraps the
     * world {@code Item} entity (remove the entity, or shrink its stack), while tests drive a
     * fake whose reduction can fail silently or by throwing. {@link #reduceBy} runs inside the
     * journaled effect; the verifier then reads {@link #currentAmount} back and requires the
     * actual ground decrease to equal the bag increase for the same op and quantity.
     */
    public interface GroundItemHandle {
        /** Amount currently present on the ground side (0 once fully removed). */
        int currentAmount();

        /**
         * Reduce the ground side by {@code taken} (entity removal or stack shrink). Returning
         * {@code false} or throwing fails the effect and leaves the operation UNKNOWN/held —
         * nothing is auto-reapplied or re-granted afterwards.
         */
        boolean reduceBy(long taken);
    }

    /** Ground handle backed by the incoming stack itself (the legacy two-argument entry). */
    private static GroundItemHandle stackGroundHandle(ItemStack stack) {
        return new GroundItemHandle() {
            @Override
            public int currentAmount() {
                return stack == null ? 0 : stack.getAmount();
            }

            @Override
            public boolean reduceBy(long taken) {
                if (stack == null || taken < 0L || taken > stack.getAmount()) {
                    return false;
                }
                stack.setAmount(stack.getAmount() - (int) taken);
                return true;
            }
        };
    }

    /**
     * Outcome of a pickup auto-deposit. {@code DENIED} includes the provably-no-op fast paths
     * (no candidate bag, or no matching-slot room) that return before any journal append or
     * save; {@code taken} is meaningful only on {@code CONFIRMED}.
     */
    public record AutoDepositResult(BagStore.OpOutcome outcome, long taken) {
        boolean confirmed() {
            return outcome == BagStore.OpOutcome.CONFIRMED;
        }
    }

    public long autoDeposit(Player player, ItemStack incoming) {
        return autoDepositDetailed(player, incoming, stackGroundHandle(incoming)).taken();
    }

    public AutoDepositResult autoDepositDetailed(Player player, ItemStack incoming) {
        return autoDepositDetailed(player, incoming, stackGroundHandle(incoming));
    }

    public long autoDeposit(Player player, ItemStack incoming, GroundItemHandle ground) {
        return autoDepositDetailed(player, incoming, ground).taken();
    }

    /**
     * Pickup auto-collect with the ground reduction inside the journaled effect: the bags gain
     * {@code taken}, the ground side loses exactly {@code taken} (entity removed or its stack
     * shrunk) in the same effect, and only then — both sides reconciled to the same quantity
     * by the verifier — is {@code bags.yml} saved and the op confirmed. A crash or failure
     * between the in-memory gain and the ground removal therefore cannot confirm a duplicate:
     * the unconfirmed op stays UNKNOWN/held for manual reconciliation, and the caller must not
     * remove the ground item a second time after CONFIRMED.
     */
    public AutoDepositResult autoDepositDetailed(
            Player player, ItemStack incoming, GroundItemHandle ground) {
        // The blocked check must stay first: while writes are refused the player, the bag, and
        // the ground side are not touched at all (the pickup event then proceeds vanilla-side).
        if (BagWriteGuard.isBlocked(store)) {
            return new AutoDepositResult(BagStore.OpOutcome.DENIED, 0L);
        }
        if (player == null || incoming == null || BagCurseRules.isAir(incoming.getType())) {
            return new AutoDepositResult(BagStore.OpOutcome.DENIED, 0L);
        }
        if (BagItems.cannotDeposit(incoming)) {
            return new AutoDepositResult(BagStore.OpOutcome.DENIED, 0L);
        }
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof BagGui.Holder) {
            return new AutoDepositResult(BagStore.OpOutcome.DENIED, 0L);
        }
        final GroundItemHandle groundSide = ground != null ? ground : stackGroundHandle(incoming);
        final long groundBefore = Math.max(0L, (long) groundSide.currentAmount());
        // B-271 §8.2: read-only prescan for the recovery payload, then one journaled operation
        // for the whole deposit. The taken count is returned only on CONFIRMED; on DENIED/
        // UNKNOWN nothing else is auto-applied and the held store blocks further moves.
        java.util.LinkedHashMap<UUID, BagInstance> candidatesById = new java.util.LinkedHashMap<>();
        for (ItemStack invItem : player.getInventory().getContents()) {
            BagInstance candidate = resolve(invItem);
            if (candidate != null && candidate.lock() != BagInstance.Lock.ESCROW) {
                candidatesById.putIfAbsent(candidate.id(), candidate);
            }
        }
        List<UUID> candidateIds = new ArrayList<>(candidatesById.keySet());
        List<BagInstance> candidates = new ArrayList<>(candidatesById.values());
        // B-271追加: no candidate bag, or no matching-slot room in any candidate, is a provable
        // no-op. Return DENIED here without runOperation, so no journal lines are appended, no
        // fsync runs, and bags.yml is not saved for ordinary vanilla pickups the bag cannot take.
        long matchingRoom = 0L;
        for (BagInstance candidate : candidates) {
            matchingRoom += matchingRoomOnly(candidate, incoming);
            if (matchingRoom < 0L) {
                matchingRoom = Long.MAX_VALUE;
                break;
            }
        }
        long wanted = Math.min((long) incoming.getAmount(), groundBefore);
        if (candidates.isEmpty() || matchingRoom <= 0L || wanted <= 0L) {
            return new AutoDepositResult(BagStore.OpOutcome.DENIED, 0L);
        }
        long bagsBeforeSimilar = countSimilarInBags(candidates, incoming);
        StringJoiner bagIds = new StringJoiner(",");
        for (UUID candidateId : candidateIds) {
            bagIds.add(candidateId.toString());
        }
        String payload =
                "amount="
                        + incoming.getAmount()
                        + ";groundBefore="
                        + groundBefore
                        + ";bags="
                        + bagIds
                        + ";item="
                        + recoveryItemBytes(incoming);
        AtomicLong taken = new AtomicLong();
        BagStore.OpResult result =
                store.runOperation(
                        "AUTO_DEPOSIT",
                        payload,
                        List.of("SOURCE_REMOVAL", "BAG_RECEIPT"),
                        () -> {
                            long remaining = Math.min((long) incoming.getAmount(), groundBefore);
                            long moved = 0L;
                            for (ItemStack invItem : player.getInventory().getContents()) {
                                if (remaining <= 0L) {
                                    break;
                                }
                                BagInstance instance = resolve(invItem);
                                if (instance == null
                                        || instance.lock() == BagInstance.Lock.ESCROW) {
                                    continue;
                                }
                                ItemStack slice = incoming.clone();
                                slice.setAmount((int) Math.min(remaining, Integer.MAX_VALUE));
                                long got = instance.depositMatchingOnly(slice);
                                moved += got;
                                remaining -= got;
                            }
                            taken.set(moved);
                            // Ground reduction is part of the same effect, after the bag gain
                            // and before any confirmation: a refusal/exception here makes the
                            // whole op UNKNOWN (held), so a confirmed bag gain can never coexist
                            // with the ground item still present (no duplication on CONFIRMED).
                            if (!groundSide.reduceBy(moved)) {
                                throw new IllegalStateException("ground reduction refused");
                            }
                        },
                        // Both-sides reconciliation, same op and quantity: the bags must have
                        // gained exactly `taken` AND the ground side must have lost exactly
                        // `taken` (actual entity/stack decrease read back from the handle). A
                        // partial fill whose gains do not reconcile — or a ground removal that
                        // silently did not happen — is UNKNOWN (held), never a confirmed
                        // partial move; a reconciled partial fill confirms only the taken part
                        // and leaves the remainder on the ground.
                        () -> {
                            long moved = taken.get();
                            if (moved < 0L || moved > groundBefore) {
                                return false;
                            }
                            long groundAfter;
                            try {
                                groundAfter = groundSide.currentAmount();
                            } catch (RuntimeException ex) {
                                return false;
                            }
                            return groundAfter == groundBefore - moved
                                    && countSimilarInBags(candidates, incoming)
                                            == bagsBeforeSimilar + moved;
                        });
        return new AutoDepositResult(
                result.outcome(), result.confirmed() ? taken.get() : 0L);
    }

    /**
     * Read-only matching-slot room of one candidate for {@link #autoDepositDetailed}: room only
     * in slots that already store a similar item (mirrors {@code depositMatchingOnly}, which
     * never opens a new slot), capped by the rarity max stack. Never mutates the instance.
     */
    private static long matchingRoomOnly(BagInstance instance, ItemStack incoming) {
        if (instance == null || incoming == null || BagCurseRules.isAir(incoming.getType())) {
            return 0L;
        }
        long room = 0L;
        for (int i = 0; i < instance.slotCount(); i++) {
            BagSlot slot = instance.slot(i);
            if (slot != null && !slot.isEmpty() && slot.matches(incoming)) {
                room += Math.max(0L, instance.rarity().maxStack() - slot.count());
            }
        }
        return room;
    }

    /** Outcome of a GUI deposit click; {@code accepted} is meaningful only on CONFIRMED. */
    record GuiDepositResult(BagStore.OpOutcome outcome, long accepted) {}

    /** Outcome of a GUI withdraw click. */
    record GuiWithdrawResult(BagStore.OpOutcome outcome) {}

    /**
     * Player-inventory room for {@code template} via {@link PlayerFit#countRoom}, with an
     * enum-compare fallback scan when the runtime cannot answer the registry-backed probe
     * (headless fake inventories). Production always uses the PlayerFit path.
     */
    private static long roomInPlayerInventory(Player player, ItemStack template) {
        if (player == null || template == null) {
            return 0L;
        }
        try {
            return PlayerFit.countRoom(player.getInventory(), template);
        } catch (Throwable ex) {
            int max;
            try {
                max = BagMath.vanillaStackSize(template.getMaxStackSize());
            } catch (Throwable ignored) {
                max = 64;
            }
            Inventory inventory = player.getInventory();
            if (inventory == null) {
                return 0L;
            }
            ItemStack[] storage = inventory.getStorageContents();
            if (storage == null) {
                return 0L;
            }
            long room = 0L;
            for (ItemStack slot : storage) {
                if (slot == null || BagCurseRules.isAir(slot.getType())) {
                    room += max;
                } else if (slot.isSimilar(template)) {
                    room += Math.max(0, max - slot.getAmount());
                }
            }
            return room;
        }
    }

    /**
     * B-271 §8.2 GUI deposit: player-inventory removal, bag deposit, and leftover restore run as
     * the journaled effect; the accepted count is reported only after the confirmed save.
     * Pre-checks that produce their own messages (bag/nested/curse) stay in the listener and are
     * re-checked here silently as defense in depth.
     */
    public GuiDepositResult guiDeposit(
            Player player, BagInstance instance, PlayerInventory inv, int slot) {
        if (player == null || instance == null || inv == null || BagWriteGuard.isBlocked(store)) {
            return new GuiDepositResult(BagStore.OpOutcome.DENIED, 0L);
        }
        ItemStack current = inv.getItem(slot);
        if (current == null || BagCurseRules.isAir(current.getType()) || BagItems.isBag(current)) {
            return new GuiDepositResult(BagStore.OpOutcome.DENIED, 0L);
        }
        if (NestedContainers.isContainer(current)
                || BagCurseRules.hasBindingOrVanishingCurse(current)) {
            return new GuiDepositResult(BagStore.OpOutcome.DENIED, 0L);
        }
        int playerBeforeAmount = amountAt(inv, slot);
        long bagBeforeSimilar = countSimilarInBag(instance, current);
        String payload =
                "bag="
                        + instance.id()
                        + ";slot="
                        + slot
                        + ";amount="
                        + current.getAmount()
                        + ";item="
                        + recoveryItemBytes(current);
        AtomicLong accepted = new AtomicLong();
        BagStore.OpResult result =
                store.runOperation(
                        "GUI_DEPOSIT",
                        payload,
                        List.of("SOURCE_REMOVAL", "BAG_RECEIPT"),
                        () -> {
                            ItemStack removed = PlayerFit.takeClicked(inv, slot, current.getAmount());
                            if (removed == null) {
                                accepted.set(0L);
                                return;
                            }
                            long moved = instance.deposit(removed);
                            accepted.set(moved);
                            int leftover = removed.getAmount() - (int) moved;
                            if (leftover > 0) {
                                removed.setAmount(leftover);
                                PlayerFit.restore(inv, slot, removed);
                            }
                        },
                        // Both sides, same quantity: the clicked player slot must have lost
                        // exactly `accepted` and the bag must have gained exactly `accepted` of
                        // this item type. A pre-written bag state (or a bag-only save) without
                        // the real source removal does not reconcile and stays UNKNOWN.
                        () -> amountAt(inv, slot) == playerBeforeAmount - accepted.get()
                                && countSimilarInBag(instance, current)
                                        == bagBeforeSimilar + accepted.get());
        long confirmedAccepted =
                result.outcome() == BagStore.OpOutcome.CONFIRMED ? accepted.get() : 0L;
        return new GuiDepositResult(result.outcome(), confirmedAccepted);
    }

    /**
     * B-271 §8.2 GUI withdraw: bag removal and the give/drop run as the journaled effect; the
     * listener plays the success sound and refreshes only on CONFIRMED.
     */
    public GuiWithdrawResult guiWithdraw(
            Player player, BagInstance instance, int slot, long requested) {
        if (player == null || instance == null || requested <= 0L || BagWriteGuard.isBlocked(store)) {
            return new GuiWithdrawResult(BagStore.OpOutcome.DENIED);
        }
        BagSlot sourceSlot = instance.slot(slot);
        if (sourceSlot == null || sourceSlot.isEmpty()) {
            return new GuiWithdrawResult(BagStore.OpOutcome.DENIED);
        }
        ItemStack template = sourceSlot.prototype();
        if (template == null) {
            return new GuiWithdrawResult(BagStore.OpOutcome.DENIED);
        }
        long bagSlotBefore = sourceSlot.count();
        // B-271追加: service-side room re-verification before any journal append or effect.
        // The request is capped to the room that actually exists (and to the bag slot count);
        // a full inventory is a side-effect-free DENIED here, never an overflow drop inside
        // the effect that fails both-sides verification into UNKNOWN/held (with the bag items
        // then duplicated on the ground after a restart/reconcile).
        long roomBefore = roomInPlayerInventory(player, template);
        long effective = Math.min(requested, Math.min(bagSlotBefore, roomBefore));
        if (effective <= 0L) {
            return new GuiWithdrawResult(BagStore.OpOutcome.DENIED);
        }
        long playerBeforeSimilar = countSimilarInInventory(player.getInventory(), template);
        String payload = "bag=" + instance.id() + ";slot=" + slot + ";requested=" + effective;
        AtomicLong delivered = new AtomicLong();
        BagStore.OpResult result =
                store.runOperation(
                        "GUI_WITHDRAW",
                        payload,
                        List.of("SOURCE_REMOVAL", "PLAYER_DELIVERY"),
                        () -> {
                            // Final dispatch-time cap: never take more than fits right now, so
                            // giveOrDrop cannot overflow to the ground. A room loss between the
                            // precheck above and dispatch therefore degrades to a zero move
                            // (both sides still reconcile at delivered=0) instead of UNKNOWN.
                            long effectRoom = roomInPlayerInventory(player, template);
                            long toTake = Math.min(effective, effectRoom);
                            if (toTake > 0L) {
                                for (ItemStack stack : instance.takeVanilla(slot, toTake)) {
                                    delivered.addAndGet(stack.getAmount());
                                    PlayerFit.giveOrDrop(player, stack);
                                }
                            }
                        },
                        // Both sides, same quantity: the bag slot must have lost exactly the
                        // delivered amount and the real player inventory must have gained it.
                        // The room caps above keep the delivery inside the inventory, so this
                        // verifier is a safety net rather than the full-inventory path.
                        () -> {
                            BagSlot after = instance.slot(slot);
                            long bagAfter = after == null ? 0L : after.count();
                            return template != null
                                    && delivered.get() >= 0L
                                    && bagAfter == bagSlotBefore - delivered.get()
                                    && countSimilarInInventory(player.getInventory(), template)
                                            == playerBeforeSimilar + delivered.get();
                        });
        return new GuiWithdrawResult(result.outcome());
    }

    /** Amount in one player-inventory slot (0 for empty/air). */
    private static int amountAt(PlayerInventory inventory, int slot) {
        if (inventory == null || slot < 0) {
            return 0;
        }
        ItemStack stack = inventory.getItem(slot);
        return stack == null || BagCurseRules.isAir(stack.getType()) ? 0 : stack.getAmount();
    }

    /** Total amount of items similar to {@code template} across a bag's slots. */
    private static long countSimilarInBag(BagInstance instance, ItemStack template) {
        if (instance == null || template == null || BagCurseRules.isAir(template.getType())) {
            return 0L;
        }
        long total = 0L;
        for (int i = 0; i < instance.slotCount(); i++) {
            BagSlot slot = instance.slot(i);
            if (slot != null && !slot.isEmpty() && slot.matches(template)) {
                total += slot.count();
            }
        }
        return total;
    }

    private static long countSimilarInBags(List<BagInstance> instances, ItemStack template) {
        long total = 0L;
        if (instances != null) {
            for (BagInstance instance : instances) {
                total += countSimilarInBag(instance, template);
            }
        }
        return total;
    }

    /** Total amount of items similar to {@code template} in a player's storage contents. */
    private static long countSimilarInInventory(Inventory inventory, ItemStack template) {
        if (inventory == null || template == null || BagCurseRules.isAir(template.getType())) {
            return 0L;
        }
        long total = 0L;
        for (ItemStack stack : inventory.getStorageContents()) {
            if (stack != null
                    && !BagCurseRules.isAir(stack.getType())
                    && stack.isSimilar(template)) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    /** Best-effort item bytes for the journal recovery payload; never fails the operation. */
    private static String recoveryItemBytes(ItemStack stack) {
        if (stack == null) {
            return "unavailable";
        }
        try {
            return Base64.getEncoder().encodeToString(stack.serializeAsBytes());
        } catch (RuntimeException | LinkageError ex) {
            return "unavailable";
        }
    }

    public void refreshCarriedShells(Player player) {
        if (player == null || BagWriteGuard.isBlocked(store)) {
            return;
        }
        for (ItemStack stack : player.getInventory().getContents()) {
            BagInstance instance = resolve(stack);
            if (instance != null) {
                BagItems.refreshLore(stack, instance);
            }
        }
    }

    private static ItemStack findFirstBag(Player player) {
        for (ItemStack stack : player.getInventory().getContents()) {
            if (BagItems.isBag(stack)) {
                return stack;
            }
        }
        return null;
    }
}

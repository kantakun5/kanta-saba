package dev.fugu.playerux;

import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.api.map.DeathLifecycleSpi;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.core.api.BagCurseSpi;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class DeathKeepListener implements Listener {
    static final int MAX_VANISHING_DEPTH = 4;
    private static final NamespacedKey BAG_INSTANCE_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.BAG_INSTANCE_KEY);
    /** Ground-fallback pickup owner (B-251 C2→C1 contract: {@code fugu_bosslife:death_owner}). */
    static final String DEATH_OWNER_PDC_KEY = "death_owner";
    static final NamespacedKey DEATH_OWNER_KEY =
            NamespacedKey.fromString(BossResidueCatalog.PDC_NAMESPACE + ":" + DEATH_OWNER_PDC_KEY);

    private final JavaPlugin plugin;
    private final DeathLocationStore deaths;
    private final DeathEscrowStore escrowStore;
    private final DeathKeepGui gui;
    private final boolean enabled;
    // Boss-residue stacks removed from death drops, returned on respawn/join (B-251).
    // Persisted in death-kept-residues.yml so a restart between death and respawn loses nothing.
    private final DeathKeptResidueStore<ItemStack> keptResidueStore;

    public DeathKeepListener(
            JavaPlugin plugin,
            DeathLocationStore deaths,
            DeathEscrowStore escrowStore,
            DeathKeepGui gui) {
        this(plugin, deaths, escrowStore, gui, DeathKeptResidueStore.paper(plugin));
    }

    public DeathKeepListener(
            JavaPlugin plugin,
            DeathLocationStore deaths,
            DeathEscrowStore escrowStore,
            DeathKeepGui gui,
            DeathKeptResidueStore<ItemStack> keptResidueStore) {
        this.plugin = plugin;
        this.deaths = deaths;
        this.escrowStore = escrowStore;
        this.gui = gui;
        this.enabled = plugin.getConfig().getBoolean("deathkeep-enabled", true);
        this.keptResidueStore = keptResidueStore;
    }

    /** Flushes pending boss residue to disk (plugin disable). */
    public void flushKeptResidue() {
        if (keptResidueStore != null) {
            keptResidueStore.saveSync();
        }
    }

    /**
     * Runs at HIGHEST (after BindingCurseListener at NORMAL and VanishingCurseListener at HIGH)
     * and explicitly excludes Curse of Vanishing items from death escrow.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        var loc = player.getLocation();
        String display = DeathCoordMessages.worldDisplayName(loc.getWorld());
        String worldKey = loc.getWorld() == null ? "world" : loc.getWorld().getName();
        // §3.4/§7.3 independence: the death-coordinate record is unconditional and runs before
        // every escrow gate/return below, so an escrow refusal never suppresses it (identical
        // to the escrow-disabled control). Boss residue likewise keeps its solo path on every
        // refusal branch (extractAndStashResidueOnly / residueStashed handling below).
        deaths.record(player.getUniqueId(), worldKey, display, loc.getX(), loc.getY(), loc.getZ());

        if (event.getKeepInventory()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!enabled) {
            extractAndStashResidueOnly(event, playerId);
            return;
        }
        // B-271 §8.5 (revised) death-time flow: select candidates NON-destructively first (the
        // drops list and keepInventory are untouched), preflight BOTH ledgers and the bag
        // result-typed link capability, then run the confirmed operation. Before any destructive
        // step the captured stacks are durably journaled as recovery evidence (RECOV, fsynced +
        // read back); failure refuses escrow with drops untouched. PREPARED is held in
        // the operation journal only (durable PROCESSING intent, fsynced + read back) and in
        // memory — death-escrow.yml keeps its OPEN/CLOSED-only format and gains no PREPARED row.
        // Only after the journal PREPARED intent, bags are confirmed locked through the
        // result-typed entry, and the classified stacks are verifiably removed from
        // event.getDrops() (the effective death-side result / ownership transfer) under the
        // same op is the row published OPEN into yml, saved/read back, parent CONFIRMED and
        // only then notified. Any partial/unverifiable step quarantines the PREPARED row
        // (existing OPEN untouched, no auto-release/collect/expire) and leaves the vanilla
        // death processing in charge of whatever drops remain; an OPEN row that landed on one
        // side before an interrupt is re-isolated at load by its unconfirmed DEATH_CREATE op.
        BagCurseSpi spi = loadBagCurseSpi();
        DeathDropSelection<ItemStack> selection =
                selectDeathDrops(
                        event.getDrops(),
                        DeathKeepPricing::isEmpty,
                        stack -> isVanishingForSelection(stack, spi),
                        DeathKeepListener::containsBossResidue,
                        ItemStack::clone);
        boolean escrowWritable = escrowStore != null && escrowStore.isLedgerWritable();
        boolean bagWritable =
                BagSoftDep.ledgerWritableFor(selection.captured())
                        && BagSoftDep.deathKeepLinkReadyFor(selection.captured());
        boolean existingOpen =
                escrowStore != null && escrowStore.hasActiveEscrowFor(playerId);
        if (!canEscrowOnDeath(true, escrowWritable, bagWritable, existingOpen)
                || selection.captured().isEmpty()) {
            // Refused before any side effect: candidates and keepInventory stay exactly as the
            // vanilla death left them; only boss residue follows its usual extraction path.
            extractAndStashResidueOnly(event, playerId);
            return;
        }
        List<ItemStack> captured = selection.captured();
        UUID escrowId = UUID.randomUUID();
        UUID opId =
                escrowStore.beginOperation(
                        "DEATH_CREATE",
                        escrowId,
                        null,
                        null,
                        DeathEscrowStore.hashEscrowItems(captured));
        if (opId == null) {
            extractAndStashResidueOnly(event, playerId);
            return;
        }
        boolean dropsMutated = false;
        boolean residueStashed = false;
        try {
            // Dot audit follow-up: durable recovery evidence first. The serialized captured
            // stacks (slot order/empties preserved) are force-appended + read back as a journal
            // RECOV line under this op BEFORE vanishing-bag resolution, registration, bag lock
            // or drop removal. If that durable save fails, no destructive effect starts: drops
            // stay vanilla, the op is held UNKNOWN, and only the independent boss-residue solo
            // path runs — an interrupt after removal can then always reconcile from the journal.
            if (!escrowStore.attachDeathCreateRecovery(
                    opId, captured, playerId, worldKey, loc.getX(), loc.getY(), loc.getZ())) {
                escrowStore.unknownOperation(opId, "RECOVERY_FAILED");
                extractAndStashResidueOnly(event, playerId);
                return;
            }
            // §8.5 revised: the PREPARED intent is this durable journal PROCESSING row (reason
            // PREPARED) — fsynced and read back inside the append — before any bag/death-side
            // effect. No PREPARED row is ever written to death-escrow.yml.
            if (!escrowStore.markOperationProcessing(opId, "PREPARED")) {
                escrowStore.unknownOperation(opId, "PROCESSING_FAILED");
                extractAndStashResidueOnly(event, playerId);
                return;
            }
            if (!escrowStore.operationGenerationUnchanged(opId)) {
                escrowStore.unknownOperation(opId, "GENERATION_CHANGED");
                extractAndStashResidueOnly(event, playerId);
                return;
            }
            // B-271 additional fix: register the PREPARED row FIRST (memory/journal-only,
            // no yml write), before any destructive vanishing-bag resolution. A refused
            // registration therefore leaves zero curse side effects behind (the old order
            // stripped/deleted bag contents and only then discovered the refusal). The
            // gate runs the typed curse resolutions next and stops at the first
            // UNKNOWN/unsupported outcome: the parent op is held UNKNOWN and no later
            // death-side effect (bag lock, drop removal, publication) runs.
            List<VanishingBagRef> vanishingBags = new ArrayList<>();
            for (ItemStack vanishing : selection.vanishingOriginals()) {
                UUID bagId = extractBagInstanceId(vanishing);
                if (bagId != null) {
                    vanishingBags.add(new VanishingBagRef(bagId, hasShellVanishing(vanishing)));
                }
            }
            DeathEscrow[] escrowHolder = new DeathEscrow[1];
            VanishingGateOutcome gateOutcome =
                    runVanishingGateAfterRegistration(
                            () -> {
                                escrowHolder[0] =
                                        escrowStore.registerPreparedEscrow(
                                                player, loc, captured, escrowId);
                                return escrowHolder[0] != null;
                            },
                            vanishingBags,
                            spi);
            if (gateOutcome == VanishingGateOutcome.REGISTER_REFUSED) {
                escrowStore.denyOperation(opId, "REGISTER_REFUSED");
                extractAndStashResidueOnly(event, playerId);
                return;
            }
            if (gateOutcome == VanishingGateOutcome.VANISHING_UNKNOWN) {
                escrowStore.unknownOperation(opId, "VANISHING_UNKNOWN");
                extractAndStashResidueOnly(event, playerId);
                return;
            }
            DeathEscrow escrow = escrowHolder[0];
            // No yml save for PREPARED (§8.5 revised): the row stays memory/journal-only until
            // publication below writes it as OPEN. Drops stay vanilla on every failure path.
            BagSoftDep.BagLinkOutcome bagLock =
                    BagSoftDep.lockEscrowForDeathKeep(
                            escrow.items(), opId.toString(), escrowStore.operationGenerationOf(opId));
            if (!bagLock.confirmed()) {
                // Mid-sequence bag failure: parent op held with per-stage evidence preserved in
                // the outcome; never auto-unlock or retry (§8.5 bag link).
                plugin.getLogger().warning(
                        "death escrow bag lock unconfirmed (" + bagLock.result().name() + ")");
                escrowStore.unknownOperation(
                        opId, DeathEscrowStore.bagLinkFailureReason("BAG_LOCK", bagLock));
                extractAndStashResidueOnly(event, playerId);
                return;
            }
            removeByIdentity(event.getDrops(), selection.removableOriginals());
            dropsMutated = true;
            if (!allRemovedByIdentity(event.getDrops(), selection.removableOriginals())) {
                // Removal cannot be proven: items may coexist as normal drops. The PREPARED row
                // stays quarantined (never collectible), so no double-claim is possible here.
                // §3.4/§8.5 independence: boss residue is NOT escrow-dependent, so it still goes
                // through its solo path even on this refusal — stash the residue clones, then
                // discard any residue originals that survived removal (their clones now stand
                // for them: stashed, or back in drops when unstashable, so keeping the originals
                // too would duplicate the residue).
                // Discard surviving residue originals first (their clones are stashed below);
                // adding unstashable clones back afterwards keeps exactly one copy either way.
                extractBossResidue(
                        event.getDrops(),
                        new ArrayList<>(),
                        DeathKeepPricing::isEmpty,
                        DeathKeepListener::containsBossResidue,
                        ItemStack::clone);
                List<ItemStack> unstashableResidue =
                        stashPendingBossResidue(playerId, selection.keptResidue());
                residueStashed = true;
                if (!unstashableResidue.isEmpty()) {
                    event.getDrops().addAll(withDeathOwnerAll(unstashableResidue, playerId));
                }
                escrowStore.unknownOperation(opId, "DROP_REMOVAL_UNVERIFIED");
                return;
            }
            List<ItemStack> unstashable =
                    stashPendingBossResidue(playerId, selection.keptResidue());
            residueStashed = true;
            if (!unstashable.isEmpty()) {
                event.getDrops().addAll(withDeathOwnerAll(unstashable, playerId));
            }
            if (!escrowStore.publishPreparedAsOpen(escrowId, opId)) {
                escrowStore.unknownOperation(opId, "PUBLISH_FAILED");
                return;
            }
            if (!escrowStore.confirmOperation(opId)) {
                // OPEN is durable in yml but the parent never CONFIRMED: quarantine it in
                // memory now (never listed/collected/expired); load re-isolates it the same way.
                escrowStore.demoteOpenToPrepared(escrowId);
                escrowStore.unknownOperation(opId, "CONFIRM_FAILED");
                return;
            }
            notifyEscrowCreated(event, player, escrow, captured);
            player.sendMessage(Component.text(
                    "アイテム "
                            + countItems(escrow.items())
                            + " 個を escrow しました — /deathkeep で選択・買い戻し",
                    NamedTextColor.GOLD));
            if (BagSoftDep.containsBag(captured)) {
                player.sendMessage(Component.text(
                        "バッグは中身ごと袋単位です。デスキープでは袋をクリックして買い戻してください",
                        NamedTextColor.AQUA));
            }
        } catch (RuntimeException ex) {
            // Mid-operation failure: keep the drops untouched when possible and hold the op as
            // UNKNOWN (never auto re-executed, no success notification). Generic log only.
            // A row already published OPEN before the failure is quarantined in memory too
            // (demote is a no-op unless the row is currently OPEN and the op never CONFIRMED).
            if (escrowStore.operationState(opId)
                    != DeathEscrowOperationJournal.State.CONFIRMED) {
                escrowStore.demoteOpenToPrepared(escrowId);
            }
            try {
                escrowStore.unknownOperation(opId, "EXCEPTION");
            } catch (RuntimeException ignored) {
                // The store hold is applied inside unknownOperation before journaling can fail.
            }
            plugin.getLogger().warning(
                    "death escrow creation failed (" + ex.getClass().getSimpleName() + ")");
            if (!dropsMutated) {
                extractAndStashResidueOnly(event, playerId);
            } else if (!residueStashed) {
                // §3.4 independence: drops were already mutated (residue originals removed), so
                // the solo extraction-from-drops path can no longer see them. Stash the selected
                // residue clones instead — exactly once — so an escrow failure mid-operation
                // still matches the residue-only control for the residue stacks.
                try {
                    List<ItemStack> unstashableResidue =
                            stashPendingBossResidue(playerId, selection.keptResidue());
                    if (!unstashableResidue.isEmpty()) {
                        event.getDrops().addAll(withDeathOwnerAll(unstashableResidue, playerId));
                    }
                } catch (RuntimeException stashEx) {
                    plugin.getLogger().warning(
                            "death-kept residue stash failed after escrow error ("
                                    + stashEx.getClass().getSimpleName()
                                    + ")");
                }
            }
        }
    }

    /**
     * Read-only vanishing classification for candidate selection: bag contents are only queried
     * ({@code bagHasVanishingContents}), never stripped/deleted, so selection has no side effects.
     */
    private boolean isVanishingForSelection(ItemStack stack, BagCurseSpi spi) {
        UUID bagId = extractBagInstanceId(stack);
        if (bagId == null) {
            return hasVanishing(stack);
        }
        if (hasShellVanishing(stack)) {
            return true;
        }
        if (spi == null) {
            return false;
        }
        try {
            return spi.bagHasVanishingContents(bagId);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** Outcome of {@link #selectDeathDrops}: clones for escrow/residue plus originals to remove. */
    record DeathDropSelection<T>(
            List<T> captured,
            List<T> keptResidue,
            List<T> vanishingOriginals,
            List<T> removableOriginals) {}

    /**
     * Non-destructive three-way death-drop classification behind {@link #onDeath}: mirrors {@link
     * #filterDeathDrops} partitioning (boss residue first, then vanishing, then escrow candidates)
     * but never mutates {@code drops}; the caller removes {@code removableOriginals} by identity
     * only after its operation is confirmed.
     */
    static <T> DeathDropSelection<T> selectDeathDrops(
            List<T> drops,
            Predicate<T> isEmpty,
            Predicate<T> isVanishing,
            Predicate<T> isBossResidue,
            UnaryOperator<T> cloneFn) {
        List<T> captured = new ArrayList<>();
        List<T> kept = new ArrayList<>();
        List<T> vanishing = new ArrayList<>();
        List<T> removable = new ArrayList<>();
        if (drops != null) {
            for (T stack : drops) {
                if (stack == null || isEmpty.test(stack)) {
                    continue;
                }
                removable.add(stack);
                if (isBossResidue != null && isBossResidue.test(stack)) {
                    kept.add(cloneFn.apply(stack));
                } else if (isVanishing != null && isVanishing.test(stack)) {
                    vanishing.add(stack);
                } else {
                    captured.add(cloneFn.apply(stack));
                }
            }
        }
        return new DeathDropSelection<>(
                List.copyOf(captured), List.copyOf(kept), List.copyOf(vanishing), List.copyOf(removable));
    }

    /**
     * Effective-removal proof for {@link #removeByIdentity}: true only when none of the given
     * original references remain in {@code drops}. B-271 §8.5: the death-side ownership transfer
     * must be proven this way before a PREPARED escrow may be published OPEN; if any captured
     * original still coexists in the vanilla drops, publication is refused and the row stays
     * quarantined.
     */
    static <T> boolean allRemovedByIdentity(List<T> drops, List<T> originals) {
        if (originals == null || originals.isEmpty()) {
            return true;
        }
        if (drops == null || drops.isEmpty()) {
            return true;
        }
        java.util.Set<T> present =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        present.addAll(drops);
        for (T original : originals) {
            if (original != null && present.contains(original)) {
                return false;
            }
        }
        return true;
    }

    /** Removes exactly the given object references (identity, not equality) from {@code drops}. */
    static <T> void removeByIdentity(List<T> drops, List<T> originals) {
        if (drops == null || originals == null || originals.isEmpty()) {
            return;
        }
        java.util.Set<T> targets =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        targets.addAll(originals);
        drops.removeIf(targets::contains);
    }

    /**
     * Boss-residue-only path used when escrow is disabled or refused: residue is extracted and
     * stashed (unstashable residue falls back to owner-tagged ground drops); every other stack —
     * and keepInventory — is left exactly as vanilla produced it.
     */
    private void extractAndStashResidueOnly(PlayerDeathEvent event, UUID playerId) {
        List<ItemStack> keptResidue = new ArrayList<>();
        extractBossResidue(
                event.getDrops(),
                keptResidue,
                DeathKeepPricing::isEmpty,
                DeathKeepListener::containsBossResidue,
                ItemStack::clone);
        List<ItemStack> unstashable = stashPendingBossResidue(playerId, keptResidue);
        if (!unstashable.isEmpty()) {
            event.getDrops().addAll(withDeathOwnerAll(unstashable, playerId));
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        deliverPendingBossResidue(player);
        DeathLifecycleSpi spi = loadDeathLifecycleSpi();
        deaths.last(player.getUniqueId())
                .ifPresent(
                        e -> player.sendMessage(
                                spi != null
                                        ? DeathCoordMessages.mapNavDeathLine(
                                                e.displayName(), e.x(), e.y(), e.z())
                                        : DeathCoordMessages.deathNotice(
                                                e.displayName(), e.x(), e.y(), e.z())));
        if (!enabled) {
            return;
        }
        // B-271 UX04: while the escrow ledger is blocked, do not auto-open the escrow GUI
        // (no drop/expiry/notification side effects); the player may still open the read-only
        // view explicitly via /deathkeep, where operations are refused.
        if (!shouldOpenEscrowGuiOnRespawn(enabled, escrowStore != null && escrowStore.isWriteBlocked())) {
            return;
        }
        escrowStore.openFor(player.getUniqueId()).ifPresent(escrow -> {
            PluginTasks.runLater(
                    plugin,
                    () -> {
                        if (!player.isOnline()) {
                            return;
                        }
                        if (!shouldOpenEscrowGuiOnRespawn(
                                enabled, escrowStore != null && escrowStore.isWriteBlocked())) {
                            return;
                        }
                        gui.open(player, escrow);
                    },
                    20L);
        });
    }

    /** Death-time escrow decision: escrow only when enabled and the ledger is not blocked. */
    static boolean shouldEscrowOnDeath(boolean enabled, boolean writeBlocked) {
        return enabled && !writeBlocked;
    }

    /**
     * B-271 §8.5 cross-ledger preflight: escrow on death only when enabled, the death-escrow
     * ledger is writable, the bag ledger can participate for the selected items, and no OPEN
     * escrow exists yet (an existing OPEN is never touched by a new death).
     */
    static boolean canEscrowOnDeath(
            boolean enabled, boolean escrowWritable, boolean bagWritable, boolean existingOpenPresent) {
        return enabled && escrowWritable && bagWritable && !existingOpenPresent;
    }

    /** Respawn-time auto-open decision: never auto-open while the escrow ledger is blocked. */
    static boolean shouldOpenEscrowGuiOnRespawn(boolean enabled, boolean writeBlocked) {
        return enabled && !writeBlocked;
    }

    /** Safety net: a player who disconnected on the death screen still gets residue on rejoin. */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        deliverPendingBossResidue(event.getPlayer());
    }

    /**
     * @return stacks that failed to encode or persist and were NOT stored (caller keeps them in
     *     drops)
     */
    private List<ItemStack> stashPendingBossResidue(UUID playerId, List<ItemStack> keptResidue) {
        if (playerId == null || keptResidue == null || keptResidue.isEmpty()) {
            return List.of();
        }
        // Stored only when the store's synchronous save succeeds; on save failure the store
        // rolls back this call's entries and returns the stacks here for the ground fallback,
        // so a restart before respawn cannot lose them either way.
        return keptResidueStore.stash(playerId, keptResidue);
    }

    /** Outcome of {@link #distribute}: stacks fully accepted + flattened leftovers. */
    record Distribution<T>(List<T> accepted, List<T> leftover) {}

    /**
     * Offers each stack to {@code addFn} (production: {@code Inventory#addItem}). Stacks whose
     * leftover map is empty count as accepted; every leftover value is collected for re-stash.
     */
    static <T> Distribution<T> distribute(
            List<T> stacks,
            Predicate<? super T> isEmpty,
            Function<? super T, ? extends Map<?, T>> addFn) {
        List<T> accepted = new ArrayList<>();
        List<T> leftover = new ArrayList<>();
        if (stacks != null) {
            for (T stack : stacks) {
                if (stack == null || isEmpty.test(stack)) {
                    continue;
                }
                Map<?, T> rest = addFn.apply(stack);
                if (rest == null || rest.isEmpty()) {
                    accepted.add(stack);
                } else {
                    for (T r : rest.values()) {
                        if (r != null && !isEmpty.test(r)) {
                            leftover.add(r);
                        }
                    }
                }
            }
        }
        return new Distribution<>(List.copyOf(accepted), List.copyOf(leftover));
    }

    /**
     * Returns stashed boss residue to the player's inventory exactly once. The store persists
     * the removal before returning the stacks (save-then-distribute), so a crash mid-delivery
     * can never cause a double hand-out after restart. Anything that does not fit (full
     * inventory) is re-stashed ({@link DeathKeptResidueStore#restash}) for the next
     * join/respawn instead of being dropped on the ground (P11: ground drops would be
     * unrecoverable behind the soulbind pickup guard). {@code restash} keeps such leftovers
     * in memory even if its save fails (the removal is already persisted, so rolling back
     * would lose them); the next flush (onDisable included) or delivery attempt retries.
     */
    private void deliverPendingBossResidue(Player player) {
        if (player == null) {
            return;
        }
        List<ItemStack> kept = keptResidueStore.takeForDelivery(player.getUniqueId());
        if (kept.isEmpty()) {
            return;
        }
        Distribution<ItemStack> result =
                distribute(
                        kept,
                        DeathKeepPricing::isEmpty,
                        stack -> player.getInventory().addItem(stack.clone()));
        if (!result.leftover().isEmpty()) {
            // restash (not stash): leftovers were already removed from the store exactly once
            // by takeForDelivery, so a save failure here must retain them in memory for the
            // next flush/delivery retry instead of rolling back and losing them. Only stacks
            // that cannot be encoded at all come back as failures (they cannot be retained).
            List<ItemStack> failures =
                    keptResidueStore.restash(player.getUniqueId(), result.leftover());
            if (!failures.isEmpty()) {
                plugin.getLogger().warning(
                        "death-kept residue re-stash encode failed; stacks not retained player="
                                + player.getUniqueId()
                                + " count="
                                + failures.size());
            }
        }
        if (!result.accepted().isEmpty()) {
            player.sendMessage(
                    Component.text("ボス残滓は死亡しても保持されました", NamedTextColor.AQUA));
        }
    }

    private void notifyEscrowCreated(
            PlayerDeathEvent event, Player player, DeathEscrow escrow, List<ItemStack> captured) {
        notifyEscrowCreated(
                loadDeathLifecycleSpi(), deathCause(event), player.getUniqueId(), escrow, captured);
    }

    /** Core creation notification used by {@link #onDeath} (and unit tests with a fake SPI). */
    static void notifyEscrowCreated(
            DeathLifecycleSpi spi,
            String cause,
            UUID playerUuid,
            DeathEscrow escrow,
            List<ItemStack> captured) {
        notifyEscrowCreatedWith(
                spi,
                cause,
                playerUuid,
                escrow,
                captured,
                DeathKeepPricing::isEmpty,
                ItemStack::getAmount,
                DeathItemSummaryBuilder::inputOf);
    }

    /**
     * Generic core behind {@link #notifyEscrowCreated(DeathLifecycleSpi, String, UUID,
     * DeathEscrow, List)}. Item inspection/extraction is injected so headless unit tests can drive
     * the exact production counting/notification logic with pure fake stacks while production
     * passes the real Bukkit functions.
     */
    static <T> void notifyEscrowCreatedWith(
            DeathLifecycleSpi spi,
            String cause,
            UUID playerUuid,
            DeathEscrow escrow,
            List<T> captured,
            Predicate<? super T> emptyFn,
            ToIntFunction<? super T> amountFn,
            Function<? super T, DeathItemSummaryBuilder.ItemInput> inputFn) {
        if (spi == null) {
            return;
        }
        List<DeathItemSummaryBuilder.ItemInput> inputs = new ArrayList<>();
        int totalStacks = 0;
        int totalItems = 0;
        if (captured != null) {
            for (T stack : captured) {
                if (stack == null || emptyFn.test(stack)) {
                    continue;
                }
                totalStacks++;
                totalItems += amountFn.applyAsInt(stack);
                DeathItemSummaryBuilder.ItemInput input = inputFn.apply(stack);
                if (input != null) {
                    inputs.add(input);
                }
            }
        }
        DeathLifecycleSpi.DeathEscrowCreatedEvent created =
                DeathItemSummaryBuilder.createdEvent(
                        escrow.escrowId(),
                        playerUuid,
                        escrow.worldName(),
                        escrow.x(),
                        escrow.y(),
                        escrow.z(),
                        cause,
                        escrow.createdAtMs(),
                        escrow.expiresAtMs(),
                        totalStacks,
                        totalItems,
                        DeathItemSummaryBuilder.buildKeyItems(inputs));
        DeathItemSummaryBuilder.notifyCreated(spi, created);
    }

    private static String deathCause(PlayerDeathEvent event) {
        try {
            var cause = event.getEntity().getLastDamageCause();
            if (cause != null && cause.getCause() != null) {
                return cause.getCause().name().toLowerCase(Locale.ROOT);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // fall through to the generic cause
        }
        return "death";
    }

    /** Soft-dependency load: {@code null} (no-op) when FuguMap is not registered. */
    static DeathLifecycleSpi loadDeathLifecycleSpi() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(DeathLifecycleSpi.class);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /**
     * Convenience overload without a {@code kept} list: residue is still excluded from escrow and
     * drops, but not retained — production {@code onDeath} uses the three-list overload.
     */
    static void filterDeathDrops(List<ItemStack> drops, List<ItemStack> captured) {
        filterDeathDrops(
                drops,
                captured,
                null,
                DeathKeepPricing::isEmpty,
                DeathKeepListener::hasVanishing,
                DeathKeepListener::containsBossResidue,
                ItemStack::clone);
    }

    static <T> void filterDeathDrops(
            List<T> drops,
            List<T> captured,
            Predicate<T> isEmpty,
            Predicate<T> hasVanishing,
            UnaryOperator<T> cloneFn) {
        filterDeathDrops(drops, captured, null, isEmpty, hasVanishing, item -> false, cloneFn);
    }

    /**
     * Three-way death-drop partition: boss residue (B-251) is pulled from the drops into {@code
     * kept} (returned on respawn — never escrowed, never ground-dropped, never vanished),
     * vanishing items are removed and discarded, everything else is cloned into {@code captured}
     * for escrow. Null/empty slots stay untouched in {@code drops}. Residue is checked first so
     * the "no vanish on death" guarantee holds even if a residue stack somehow carries a curse.
     * The residue predicate ({@link #containsBossResidue}) also matches a container holding
     * residue in its direct contents (depth 1 only, see there): such a container is kept whole
     * instead of escrowed.
     */
    static <T> void filterDeathDrops(
            List<T> drops,
            List<T> captured,
            List<T> kept,
            Predicate<T> isEmpty,
            Predicate<T> hasVanishing,
            Predicate<T> isBossResidue,
            UnaryOperator<T> cloneFn) {
        if (drops == null || drops.isEmpty()) {
            return;
        }
        Iterator<T> it = drops.iterator();
        while (it.hasNext()) {
            T stack = it.next();
            if (stack == null || isEmpty.test(stack)) {
                continue;
            }
            if (isBossResidue != null && isBossResidue.test(stack)) {
                if (kept != null) {
                    kept.add(cloneFn.apply(stack));
                }
                it.remove();
                continue;
            }
            if (hasVanishing.test(stack)) {
                it.remove();
                continue;
            }
            if (captured != null) {
                captured.add(cloneFn.apply(stack));
            }
            it.remove();
        }
    }

    /** Pulls only boss-residue stacks out of {@code drops} into {@code kept}; the rest stay. */
    static <T> void extractBossResidue(
            List<T> drops,
            List<T> kept,
            Predicate<T> isEmpty,
            Predicate<T> isBossResidue,
            UnaryOperator<T> cloneFn) {
        if (drops == null || drops.isEmpty() || kept == null) {
            return;
        }
        Iterator<T> it = drops.iterator();
        while (it.hasNext()) {
            T stack = it.next();
            if (stack == null || isEmpty.test(stack)) {
                continue;
            }
            if (isBossResidue != null && isBossResidue.test(stack)) {
                kept.add(cloneFn.apply(stack));
                it.remove();
            }
        }
    }

    /**
     * True when the stack itself is boss residue, or is a container whose <b>direct</b> contents
     * (one level deep: shulker/block-container inventory, bundle contents, Paper container/bundle
     * data components, or FuguBags stored prototypes) include boss residue (B-251 P11). Such a
     * container is kept whole on death instead of escrowed.
     *
     * <p>Depth limit: grandchildren are NOT inspected — residue inside a container nested inside
     * this container does not trigger keeping (the outer container follows the normal
     * escrow/vanishing rules). The scan runs only during death handling, iterates the direct
     * children once without recursion, so it cannot loop.
     */
    static boolean containsBossResidue(ItemStack stack) {
        if (DeathKeepPricing.isEmpty(stack)) {
            return false;
        }
        if (isBossResidue(stack)) {
            return true;
        }
        try {
            if (BagSoftDep.isBag(stack) && BagSoftDep.bagContainsBossResidue(stack)) {
                return true;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Bag soft-dependency unavailable: fall through to vanilla container contents.
        }
        return containsBossResidueInDirectChildren(
                stack,
                DeathKeepPricing::isEmpty,
                DeathKeepListener::isBossResidue,
                DeathKeepListener::containerChildren);
    }

    /**
     * Generic depth-1 container scan behind {@link #containsBossResidue}: direct children are
     * judged by {@code isDirectResidue} only (never recursed into), which bounds the cost to one
     * pass over the immediate contents — death-time only, no infinite recursion.
     */
    static <T> boolean containsBossResidueInDirectChildren(
            T item,
            Predicate<T> isEmpty,
            Predicate<T> isDirectResidue,
            Function<T, Iterable<T>> childrenOf) {
        if (item == null || isEmpty.test(item)) {
            return false;
        }
        Iterable<T> children = childrenOf.apply(item);
        if (children == null) {
            return false;
        }
        for (T child : children) {
            if (child != null && !isEmpty.test(child) && isDirectResidue.test(child)) {
                return true;
            }
        }
        return false;
    }

    /** Applies {@code death_owner} to every stack (encode-failure ground fallback, caller-owned copies). */
    static List<ItemStack> withDeathOwnerAll(List<ItemStack> stacks, UUID ownerId) {
        if (stacks == null || stacks.isEmpty() || ownerId == null) {
            return stacks;
        }
        List<ItemStack> out = new ArrayList<>(stacks.size());
        for (ItemStack stack : stacks) {
            out.add(withDeathOwnerCopy(
                    stack, ownerId, ItemStack::clone, ItemStack::hasItemMeta,
                    DeathKeepListener::applyDeathOwner));
        }
        return out;
    }

    private static void applyDeathOwner(ItemStack stack, UUID ownerId) {
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || DEATH_OWNER_KEY == null) {
            throw new IllegalStateException("no meta for death_owner");
        }
        meta.getPersistentDataContainer()
                .set(DEATH_OWNER_KEY, PersistentDataType.STRING, ownerId.toString());
        stack.setItemMeta(meta);
    }

    /**
     * Generic core behind the ground-fallback owner tagging (production wiring in {@link
     * #withDeathOwnerAll}): clones the stack and lets {@code setter} add the owner entry on the
     * copy — existing PDC entries ride along in the clone untouched. When tagging is impossible
     * (no meta, null owner, any failure) the original stack is returned unchanged; the C1 pickup
     * guard treats a missing key as nobody-picks-up (fail-closed), so never half-apply.
     */
    static <T> T withDeathOwnerCopy(
            T stack,
            UUID ownerId,
            UnaryOperator<T> cloner,
            Predicate<T> hasMeta,
            BiConsumer<T, UUID> setter) {
        if (stack == null || ownerId == null) {
            return stack;
        }
        try {
            if (!hasMeta.test(stack)) {
                return stack;
            }
            T copy = cloner.apply(stack);
            if (copy == null) {
                return stack;
            }
            setter.accept(copy, ownerId);
            return copy;
        } catch (RuntimeException | LinkageError ignored) {
            return stack;
        }
    }

    /** True when the stack itself carries any PDC key in the {@code fugu_bosslife} namespace. */
    static boolean isBossResidue(ItemStack stack) {
        if (DeathKeepPricing.isEmpty(stack) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        return hasBossResidueNamespace(meta.getPersistentDataContainer());
    }

    /** Namespace-wide residue check over {@code getKeys()} (no per-key enumeration, B-251). */
    static boolean hasBossResidueNamespace(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        try {
            for (NamespacedKey key : pdc.getKeys()) {
                if (key != null && BossResidueCatalog.PDC_NAMESPACE.equals(key.getNamespace())) {
                    return true;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
        return false;
    }

    static boolean hasVanishing(ItemStack stack) {
        return hasVanishing(stack, 0);
    }

    static boolean hasVanishing(ItemStack stack, int depth) {
        return hasVanishingRecursive(
                stack,
                depth,
                DeathKeepPricing::isEmpty,
                s -> hasDirectVanishing(s, true),
                DeathKeepListener::containerChildren);
    }

    private static boolean hasShellVanishing(ItemStack stack) {
        return hasVanishingRecursive(
                stack,
                0,
                DeathKeepPricing::isEmpty,
                s -> hasDirectVanishing(s, false),
                DeathKeepListener::containerChildren);
    }

    static boolean shouldExcludeFromDeathEscrow(ItemStack stack, BagCurseSpi spi) {
        UUID bagId = extractBagInstanceId(stack);
        if (bagId == null) {
            return hasVanishing(stack);
        }
        return resolveDeathBagVanishing(bagId, hasShellVanishing(stack), spi);
    }

    /** One vanishing-classified bag awaiting typed curse resolution on death. */
    record VanishingBagRef(UUID bagId, boolean shellHasVanishing) {}

    /** Typed outcome of one bag's death-time vanishing resolution. */
    enum VanishingResolution {
        /** The bag is excluded from escrow (shell deleted / already gone); continue. */
        SKIP_EXCLUDED,
        /** The bag may stay escrowed (clean, or vanishing contents confirmed stripped). */
        PROCEED_KEPT,
        /** The curse effect is unproven: hold the parent UNKNOWN, stop all later effects. */
        UNKNOWN_HELD
    }

    /** Outcome of the registration-first vanishing gate in {@link #onDeath}. */
    enum VanishingGateOutcome {
        PROCEED,
        REGISTER_REFUSED,
        VANISHING_UNKNOWN
    }

    /**
     * Registration-first vanishing gate (B-271 additional fix): {@code registerFirst} runs
     * before any curse side effect; a refused registration returns {@link
     * VanishingGateOutcome#REGISTER_REFUSED} with zero SPI mutations. Each bag is then
     * resolved typed in order; the first {@link VanishingResolution#UNKNOWN_HELD} stops the
     * gate immediately (later bags untouched) so the caller can hold the parent op UNKNOWN
     * with drops untouched.
     */
    static VanishingGateOutcome runVanishingGateAfterRegistration(
            Supplier<Boolean> registerFirst, List<VanishingBagRef> bags, BagCurseSpi spi) {
        Boolean registered;
        try {
            registered = registerFirst == null ? null : registerFirst.get();
        } catch (RuntimeException | LinkageError ex) {
            return VanishingGateOutcome.REGISTER_REFUSED;
        }
        if (!Boolean.TRUE.equals(registered)) {
            return VanishingGateOutcome.REGISTER_REFUSED;
        }
        if (bags != null) {
            for (VanishingBagRef bag : bags) {
                if (bag == null || bag.bagId() == null) {
                    continue;
                }
                VanishingResolution resolution =
                        resolveDeathBagVanishingTyped(bag.bagId(), bag.shellHasVanishing(), spi);
                if (resolution == VanishingResolution.UNKNOWN_HELD) {
                    return VanishingGateOutcome.VANISHING_UNKNOWN;
                }
            }
        }
        return VanishingGateOutcome.PROCEED;
    }

    /**
     * Typed death-time vanishing resolution for one bag. Shell-vanishing bags are deleted
     * through {@code tryDeleteBagInstance}: {@code CONFIRMED}/{@code NOT_APPLIED} excludes
     * the bag, {@code UNKNOWN}/{@code UNSUPPORTED}/null/throw holds. Clean-shell bags are
     * stripped through {@code tryStripVanishingItemsInBag} only when contents are present,
     * then re-checked: contents still present (or any unproven outcome) holds. A missing
     * SPI holds for clean-shell bags (their contents are being captured, so ambiguity
     * matters); a shell-vanishing bag needs no SPI verdict to stay excluded since the shell
     * curse itself keeps it out of escrow.
     */
    static VanishingResolution resolveDeathBagVanishingTyped(
            UUID bagId, boolean shellHasVanishing, BagCurseSpi spi) {
        if (bagId == null) {
            return shellHasVanishing
                    ? VanishingResolution.SKIP_EXCLUDED
                    : VanishingResolution.UNKNOWN_HELD;
        }
        if (shellHasVanishing) {
            if (spi == null) {
                return VanishingResolution.SKIP_EXCLUDED;
            }
            BagCurseSpi.CurseOpResult result;
            try {
                result = spi.tryDeleteBagInstance(bagId);
            } catch (RuntimeException | LinkageError ex) {
                return VanishingResolution.UNKNOWN_HELD;
            }
            if (result == BagCurseSpi.CurseOpResult.CONFIRMED
                    || result == BagCurseSpi.CurseOpResult.NOT_APPLIED) {
                return VanishingResolution.SKIP_EXCLUDED;
            }
            return VanishingResolution.UNKNOWN_HELD;
        }
        if (spi == null) {
            return VanishingResolution.UNKNOWN_HELD;
        }
        boolean hasContents;
        try {
            hasContents = spi.bagHasVanishingContents(bagId);
        } catch (RuntimeException | LinkageError ex) {
            return VanishingResolution.UNKNOWN_HELD;
        }
        if (!hasContents) {
            return VanishingResolution.PROCEED_KEPT;
        }
        BagCurseSpi.CurseOpResult result;
        try {
            result = spi.tryStripVanishingItemsInBag(bagId);
        } catch (RuntimeException | LinkageError ex) {
            return VanishingResolution.UNKNOWN_HELD;
        }
        if (result != BagCurseSpi.CurseOpResult.CONFIRMED
                && result != BagCurseSpi.CurseOpResult.NOT_APPLIED) {
            return VanishingResolution.UNKNOWN_HELD;
        }
        try {
            // A strip that claims success but leaves contents behind is unproven.
            return spi.bagHasVanishingContents(bagId)
                    ? VanishingResolution.UNKNOWN_HELD
                    : VanishingResolution.PROCEED_KEPT;
        } catch (RuntimeException | LinkageError ex) {
            return VanishingResolution.UNKNOWN_HELD;
        }
    }

    /**
     * Boolean adapter retained for existing callers/tests: {@code true} = exclude from
     * escrow. Unlike the typed core this cannot hold an operation, so an UNKNOWN outcome
     * fails safe by excluding the bag (never escrowing unproven cursed contents). The
     * {@link #onDeath} flow uses {@link #resolveDeathBagVanishingTyped} via {@link
     * #runVanishingGateAfterRegistration} instead and holds the parent UNKNOWN.
     */
    static boolean resolveDeathBagVanishing(
            UUID bagId, boolean shellHasVanishing, BagCurseSpi spi) {
        VanishingResolution resolution =
                resolveDeathBagVanishingTyped(bagId, shellHasVanishing, spi);
        return resolution != VanishingResolution.PROCEED_KEPT;
    }

    static boolean hasVanishing(int vanillaVanishingLevel, PersistentDataContainerView pdc) {
        return hasVanishing(vanillaVanishingLevel, 0, pdc);
    }

    static boolean hasVanishing(
            int vanillaVanishingLevel,
            int storedVanishingLevel,
            PersistentDataContainerView pdc) {
        if (vanillaVanishingLevel > 0 || storedVanishingLevel > 0) {
            return true;
        }
        return DeathKeepPricing.hasTrueEnchant(pdc, "vanishing_curse");
    }

    static <T> boolean hasVanishingRecursive(
            T item,
            int depth,
            Predicate<T> isEmpty,
            Predicate<T> isDirectVanishing,
            Function<T, Iterable<T>> childrenOf) {
        if (item == null || isEmpty.test(item)) {
            return false;
        }
        if (isDirectVanishing.test(item)) {
            return true;
        }
        if (depth >= MAX_VANISHING_DEPTH) {
            return false;
        }
        Iterable<T> children = childrenOf.apply(item);
        if (children == null) {
            return false;
        }
        for (T child : children) {
            if (hasVanishingRecursive(child, depth + 1, isEmpty, isDirectVanishing, childrenOf)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDirectVanishing(ItemStack stack, boolean checkBagSpi) {
        if (DeathKeepPricing.isEmpty(stack)) {
            return false;
        }
        if (stack.getEnchantmentLevel(Enchantment.VANISHING_CURSE) > 0) {
            return true;
        }
        if (!stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        if (meta.hasEnchant(Enchantment.VANISHING_CURSE)
                || meta.getEnchantLevel(Enchantment.VANISHING_CURSE) > 0) {
            return true;
        }
        if (meta instanceof EnchantmentStorageMeta storage) {
            Map<Enchantment, Integer> stored = storage.getStoredEnchants();
            if (storage.getStoredEnchantLevel(Enchantment.VANISHING_CURSE) > 0
                    || (stored != null && stored.getOrDefault(Enchantment.VANISHING_CURSE, 0) > 0)) {
                return true;
            }
        }
        PersistentDataContainerView pdc = meta.getPersistentDataContainer();
        if (DeathKeepPricing.hasTrueEnchant(pdc, EnchantBridgeContract.VANISHING_CURSE_KEY)) {
            return true;
        }
        return checkBagSpi && hasBagVanishingContents(pdc);
    }

    private static UUID extractBagInstanceId(ItemStack stack) {
        if (DeathKeepPricing.isEmpty(stack) || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        return extractBagInstanceId(meta.getPersistentDataContainer());
    }

    private static UUID extractBagInstanceId(PersistentDataContainerView pdc) {
        if (pdc == null || BAG_INSTANCE_KEY == null) {
            return null;
        }
        try {
            if (!pdc.has(BAG_INSTANCE_KEY, PersistentDataType.STRING)) {
                return null;
            }
            String raw = pdc.get(BAG_INSTANCE_KEY, PersistentDataType.STRING);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return UUID.fromString(raw.trim());
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    static boolean hasBagVanishingContents(PersistentDataContainerView pdc) {
        return hasBagVanishingContents(pdc, DeathKeepListener::loadBagCurseSpi);
    }

    static boolean hasBagVanishingContents(
            PersistentDataContainerView pdc, Supplier<BagCurseSpi> spiSupplier) {
        UUID bagId = extractBagInstanceId(pdc);
        if (bagId == null) {
            return false;
        }
        try {
            BagCurseSpi spi = spiSupplier == null ? null : spiSupplier.get();
            return spi != null && spi.bagHasVanishingContents(bagId);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static BagCurseSpi loadBagCurseSpi() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(BagCurseSpi.class);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static List<ItemStack> containerChildren(ItemStack stack) {
        if (DeathKeepPricing.isEmpty(stack)) {
            return List.of();
        }
        List<ItemStack> children = new ArrayList<>();
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                children.addAll(bundle.getItems());
            }
            if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
                BlockState state = blockMeta.getBlockState();
                if (state instanceof Container container) {
                    Collections.addAll(children, container.getInventory().getContents());
                } else if (state instanceof InventoryHolder holder) {
                    Collections.addAll(children, holder.getInventory().getContents());
                }
            }
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    children.addAll(contents.contents());
                }
            }
        } catch (RuntimeException ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null) {
                    children.addAll(bundle.contents());
                }
            }
        } catch (RuntimeException ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        return children;
    }

    private static int countItems(List<ItemStack> items) {
        int n = 0;
        for (ItemStack stack : items) {
            if (!DeathKeepPricing.isEmpty(stack)) {
                n++;
            }
        }
        return n;
    }
}

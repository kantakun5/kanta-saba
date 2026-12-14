package dev.fugu.qol.feature.concrete.frames;

import dev.fugu.qol.feature.concrete.ConcreteMixerPorts;
import dev.fugu.qol.feature.concrete.ConcreteMixerPorts.ProtectionVerdict;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Q-11 wiring (§3.1 Q-11): sneak + plain shears right-click toggles normal item frames
 * ({@code HIGHEST}, main hand, managed-board frames and protected frames excluded, durability
 * consumed only on success); auto-show on item removal / non-player damage when the hidden
 * marker is present and the frame is empty.
 */
public final class InvisibleFramesListener implements Listener {

    /** Real {@code .dat} op-stamp verification port (commander wires {@code PlayerDatVerifier}). */
    @FunctionalInterface
    public interface FrameDatVerificationPort {
        boolean verify(java.util.UUID playerUuid, String opId, long opGen);

        FrameDatVerificationPort FAIL_CLOSED = (player, opId, opGen) -> false;
    }

    public static final NamespacedKey QOL_OP_ID_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fuguqol:last_qol_op_id"));
    public static final NamespacedKey QOL_OP_GEN_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fuguqol:last_qol_op_gen"));

    public static final NamespacedKey HIDDEN_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(InvisibleFrameLogic.HIDDEN_FRAME_KEY));
    public static final NamespacedKey FRAME_GEN_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(InvisibleFrameLogic.FRAME_OP_GEN_KEY));
    public static final NamespacedKey BOARD_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(InvisibleFrameLogic.MANAGED_BOARD_KEY));

    private final Plugin plugin;
    private final InvisibleFramesStore store;
    private final ConcreteMixerPorts.Ports ports;
    private final java.util.function.BooleanSupplier featureEnabled;
    private final java.util.function.BooleanSupplier intakeOpen;
    private final java.util.function.BooleanSupplier autoShowEnabled;
    private final FrameDatVerificationPort datPort;
    private final java.util.function.BooleanSupplier shuttingDown;
    private final java.util.function.LongSupplier bootGenSupplier;
    private final Function<UUID, UUID> sessionSupplier;
    private volatile ApplyStartedRegistry applyStartedRegistry;
    private final AtomicLong opSequence = new AtomicLong(2_000_000L);
    private final AtomicLong coordGenSequence = new AtomicLong(1L);
    /** Hanging-break observations with their tick stamps (bounded + TTL-pruned, never leaked). */
    private final Map<UUID, Long> hangingBreakFrames = new ConcurrentHashMap<>();

    /** Maximum hanging-break observations retained at once (oldest are evicted beyond this). */
    public static final int MAX_HANGING_BREAK_FRAMES = 1024;

    /** Ticks a hanging-break observation stays consumable by the auto-show recheck. */
    public static final long HANGING_BREAK_TTL_TICKS = 100L;

    public InvisibleFramesListener(
            Plugin plugin,
            InvisibleFramesStore store,
            ConcreteMixerPorts.Ports ports,
            java.util.function.BooleanSupplier featureEnabled,
            java.util.function.BooleanSupplier intakeOpen,
            java.util.function.BooleanSupplier autoShowEnabled,
            java.util.function.BooleanSupplier datVerifiedForActor,
            java.util.function.LongSupplier bootGenSupplier) {
        this(plugin, store, ports, featureEnabled, intakeOpen, autoShowEnabled,
                (playerUuid, opId, opGen) -> datVerifiedForActor != null && datVerifiedForActor.getAsBoolean(),
                () -> false, bootGenSupplier, null, null);
    }

    /** Preferred constructor with the real op-bound {@code .dat} verification port + shutdown gate. */
    public InvisibleFramesListener(
            Plugin plugin,
            InvisibleFramesStore store,
            ConcreteMixerPorts.Ports ports,
            java.util.function.BooleanSupplier featureEnabled,
            java.util.function.BooleanSupplier intakeOpen,
            java.util.function.BooleanSupplier autoShowEnabled,
            FrameDatVerificationPort datPort,
            java.util.function.BooleanSupplier shuttingDown,
            java.util.function.LongSupplier bootGenSupplier) {
        this(plugin, store, ports, featureEnabled, intakeOpen, autoShowEnabled,
                datPort, shuttingDown, bootGenSupplier, null, null);
    }

    /**
     * Session-bound constructor: {@code sessionSupplier} resolves the <em>real login session
     * UUID</em> for a player (never the player UUID itself). Toggle reservations record it as
     * {@code session_id}; the post-DB-response apply re-verifies it before {@code .dat}
     * verification. A {@code null} supplier/resolution fails closed (vanilla untouched).
     */
    public InvisibleFramesListener(
            Plugin plugin,
            InvisibleFramesStore store,
            ConcreteMixerPorts.Ports ports,
            java.util.function.BooleanSupplier featureEnabled,
            java.util.function.BooleanSupplier intakeOpen,
            java.util.function.BooleanSupplier autoShowEnabled,
            FrameDatVerificationPort datPort,
            java.util.function.BooleanSupplier shuttingDown,
            java.util.function.LongSupplier bootGenSupplier,
            Function<UUID, UUID> sessionSupplier) {
        this(plugin, store, ports, featureEnabled, intakeOpen, autoShowEnabled,
                datPort, shuttingDown, bootGenSupplier, sessionSupplier, null);
    }

    /** Full constructor: login-session binding plus {@link ApplyStartedRegistry} wiring. */
    public InvisibleFramesListener(
            Plugin plugin,
            InvisibleFramesStore store,
            ConcreteMixerPorts.Ports ports,
            java.util.function.BooleanSupplier featureEnabled,
            java.util.function.BooleanSupplier intakeOpen,
            java.util.function.BooleanSupplier autoShowEnabled,
            FrameDatVerificationPort datPort,
            java.util.function.BooleanSupplier shuttingDown,
            java.util.function.LongSupplier bootGenSupplier,
            Function<UUID, UUID> sessionSupplier,
            ApplyStartedRegistry applyStartedRegistry) {
        this.plugin = plugin;
        this.store = Objects.requireNonNull(store, "store");
        this.ports = ports == null ? ConcreteMixerPorts.Ports.failClosed() : ports;
        this.featureEnabled = featureEnabled == null ? () -> false : featureEnabled;
        this.intakeOpen = intakeOpen == null ? () -> false : intakeOpen;
        this.autoShowEnabled = autoShowEnabled == null ? () -> false : autoShowEnabled;
        this.datPort = datPort == null ? FrameDatVerificationPort.FAIL_CLOSED : datPort;
        this.shuttingDown = shuttingDown == null ? () -> false : shuttingDown;
        this.bootGenSupplier = bootGenSupplier == null ? () -> 0L : bootGenSupplier;
        this.sessionSupplier = sessionSupplier;
        this.applyStartedRegistry = applyStartedRegistry;
    }

    /** Late-wires the shared apply-started registry (Fix-B alternative to the constructor). */
    public void setApplyStartedRegistry(ApplyStartedRegistry applyStartedRegistry) {
        this.applyStartedRegistry = applyStartedRegistry;
    }

    public ApplyStartedRegistry applyStartedRegistry() {
        return applyStartedRegistry;
    }

    /** Current real login session for {@code playerUuid}, or {@code null} when unbound/unknown. */
    UUID currentSessionId(UUID playerUuid) {
        if (sessionSupplier == null || playerUuid == null) {
            return null;
        }
        try {
            return sessionSupplier.apply(playerUuid);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** True only when both session ids are present and equal (null never matches). */
    public static boolean sessionMatches(UUID opSessionId, UUID currentSessionId) {
        return opSessionId != null && opSessionId.equals(currentSessionId);
    }

    /** Marks the irreversible physical apply as started (Step 2c blind-rollback guard). */
    void beginApply(String opId) {
        ApplyStartedRegistry registry = applyStartedRegistry;
        if (registry != null) {
            registry.markApplyStarted(opId);
        }
    }

    /** Clears the apply-started mark; call ONLY after the durable transition succeeded. */
    void completeApplyDurable(String opId) {
        ApplyStartedRegistry registry = applyStartedRegistry;
        if (registry != null) {
            registry.clearApplyStarted(opId);
        }
    }

    /** Records a hanging-break observation (TTL-stamped, capped, stale entries pruned). */
    void noteHangingBreak(UUID frameUuid, long tick) {
        if (frameUuid == null) {
            return;
        }
        pruneHangingBreakFrames(tick);
        hangingBreakFrames.put(frameUuid, tick);
        while (hangingBreakFrames.size() > MAX_HANGING_BREAK_FRAMES) {
            UUID oldest = null;
            long oldestTick = Long.MAX_VALUE;
            for (Map.Entry<UUID, Long> e : hangingBreakFrames.entrySet()) {
                if (e.getValue() < oldestTick) {
                    oldestTick = e.getValue();
                    oldest = e.getKey();
                }
            }
            if (oldest == null || !hangingBreakFrames.remove(oldest, oldestTick)) {
                break;
            }
        }
    }

    /** Consumes (removes) an observation; live only within {@link #HANGING_BREAK_TTL_TICKS}. */
    boolean consumeHangingBreak(UUID frameUuid, long tick) {
        if (frameUuid == null) {
            return false;
        }
        Long added = hangingBreakFrames.remove(frameUuid);
        return added != null && tick - added >= 0 && tick - added <= HANGING_BREAK_TTL_TICKS;
    }

    /** Drops every observation older than the TTL (leak prevention for unconsumed entries). */
    void pruneHangingBreakFrames(long tick) {
        hangingBreakFrames.entrySet().removeIf(e -> tick - e.getValue() > HANGING_BREAK_TTL_TICKS);
    }

    int hangingBreakFrameCount() {
        return hangingBreakFrames.size();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        if (player == null || !player.isOnline() || !(event.getRightClicked() instanceof ItemFrame frame)) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        boolean unbreakable =
                held != null && held.hasItemMeta() && held.getItemMeta().isUnbreakable();
        var input =
                new InvisibleFrameLogic.ToggleInput(
                        player.isSneaking(),
                        true,
                        held == null ? "" : held.getType().name(),
                        hasManagedPdc(frame),
                        unbreakable,
                        true,
                        hasItemInside(frame),
                        frame.isVisible());
        if (!InvisibleFrameLogic.canToggle(input)) {
            return;
        }
        if (!featureEnabled.getAsBoolean() || !intakeOpen.getAsBoolean()) {
            return;
        }
        if (ports.actionGuard().evaluate(player.getUniqueId()) != ConcreteMixerPorts.GuardDecision.ALLOWED) {
            return;
        }
        if (ports.protection().queryEntity(frame.getWorld().getUID(), frame.getUniqueId())
                != ProtectionVerdict.PROVEN_UNOWNED) {
            return;
        }
        // Bind the real login session BEFORE claim/cancel/reserve (unbound = fail closed,
        // the vanilla frame interaction proceeds completely untouched).
        UUID opSessionId = currentSessionId(player.getUniqueId());
        if (opSessionId == null) {
            return;
        }
        // Input claim FIRST: on any exception the toggle is aborted (vanilla proceeds untouched).
        try {
            ports.inputClaim().claimEntityInteract(player.getUniqueId(), currentTick());
        } catch (Throwable ex) {
            return;
        }
        // Success path only: cancel vanilla frame interaction (no item take/rotate).
        event.setCancelled(true);
        String opId = UUID.randomUUID().toString();
        long opGen = opSequence.incrementAndGet();
        long coordGen = coordGenSequence.incrementAndGet();
        store.insertToggleTx(
                        opId,
                        player.getUniqueId().toString(),
                        opSessionId.toString(),
                        frameTargetKey(frame),
                        worldFolderRelpath(frame),
                        bootGenSupplier.getAsLong(),
                        coordGen,
                        opGen,
                        System.currentTimeMillis())
                .whenComplete(
                        (v, ex) -> {
                            if (ex != null) {
                                return;
                            }
                            runOnMain(() -> applyToggle(player, frame, opId, opGen, opSessionId));
                        });
    }

    private void applyToggle(
            Player player, ItemFrame frame, String opId, long opGen, UUID opSessionId) {
        // ---- DB-response re-authorization on the main thread (zero mutation on mismatch) ----
        if (!frame.isValid() || !player.isOnline() || player.isDead() || shuttingDown.getAsBoolean()) {
            store.rollbackToggleTx(opId, System.currentTimeMillis());
            return;
        }
        // Login-session binding: the session that reserved this op must still be current.
        if (!sessionMatches(opSessionId, currentSessionId(player.getUniqueId()))) {
            store.rollbackToggleTx(opId, System.currentTimeMillis());
            return;
        }
        ItemStack heldNow = player.getInventory().getItemInMainHand();
        boolean unbreakableNow =
                heldNow != null && heldNow.hasItemMeta() && heldNow.getItemMeta().isUnbreakable();
        var reInput =
                new InvisibleFrameLogic.ToggleInput(
                        player.isSneaking(), true, heldNow == null ? "" : heldNow.getType().name(),
                        hasManagedPdc(frame), unbreakableNow, true, hasItemInside(frame), frame.isVisible());
        if (!InvisibleFrameLogic.canToggle(reInput)
                || !featureEnabled.getAsBoolean() || !intakeOpen.getAsBoolean()
                || ports.actionGuard().evaluate(player.getUniqueId()) != ConcreteMixerPorts.GuardDecision.ALLOWED
                || ports.protection().queryEntity(frame.getWorld().getUID(), frame.getUniqueId())
                        != ProtectionVerdict.PROVEN_UNOWNED) {
            store.rollbackToggleTx(opId, System.currentTimeMillis());
            return;
        }
        // Re-sample AFTER the DB response (never trust the pre-reserve snapshot): the live
        // game mode and the real shears stack (amount + damage) are the durability baseline.
        boolean creativeNow = player.getGameMode() == GameMode.CREATIVE;
        int applyBeforeAmount = heldNow == null ? 0 : heldNow.getAmount();
        int applyBeforeDamage = damageOf(heldNow);
        boolean hiding = frame.isVisible();
        // Irreversible physical apply starts here (visibility + durability mutation).
        beginApply(opId);
        // ---- op stamp BEFORE the toggle/damage mutation ----
        player.getPersistentDataContainer().set(QOL_OP_ID_KEY, PersistentDataType.STRING, opId);
        player.getPersistentDataContainer().set(QOL_OP_GEN_KEY, PersistentDataType.LONG, opGen);
        frame.setVisible(!hiding);
        if (hiding) {
            frameEditorSetHidden(frame, true);
        } else {
            frameEditorSetHidden(frame, false);
        }
        // Durability: Survival/Adventure consumes 1 (damageItemStack handles extended durability);
        // Creative consumes nothing. Re-read the live stack (amount + damage) as the applied evidence.
        if (!creativeNow && InvisibleFrameLogic.consumesDurability(false)) {
            try {
                player.damageItemStack(EquipmentSlot.HAND, 1);
            } catch (Throwable ignored) {
                // outcome is re-read below; a throw leaves the evidence unchanged -> not verified
            }
        }
        ItemStack after = player.getInventory().getItemInMainHand();
        boolean afterAir = after == null || after.isEmpty() || after.getType() == Material.AIR;
        int afterAmount = afterAir ? 0 : after.getAmount();
        int afterDamage = afterAir ? -1 : damageOf(after);
        boolean durabilityOk =
                creativeNow
                        || InvisibleFrameLogic.isAppliedDurabilityOutcome(
                                applyBeforeAmount, applyBeforeDamage, afterAmount, afterDamage, afterAir);
        boolean datOk = false;
        if (durabilityOk) {
            // Session re-verification immediately before .dat verification.
            if (sessionMatches(opSessionId, currentSessionId(player.getUniqueId()))) {
                try {
                    datOk = datPort.verify(player.getUniqueId(), opId, opGen);
                } catch (Throwable ignored) {
                    datOk = false;
                }
            }
        }
        if (durabilityOk && datOk) {
            store.markToggleLiveAppliedTx(opId, System.currentTimeMillis())
                    .whenComplete(
                            (rows, ex) -> {
                                if (ex != null || rows == null || rows != 1) {
                                    store.quarantineTx(opId, "toggle LIVE_APPLIED durability failed", System.currentTimeMillis());
                                } else {
                                    completeApplyDurable(opId);
                                }
                            });
        } else {
            store.quarantineTx(opId, "toggle live/dat evidence incomplete", System.currentTimeMillis());
        }
    }

    /** {@code Damageable#getDamage()} or {@code -1} when the stack/meta is not damageable. */
    static int damageOf(ItemStack stack) {
        try {
            if (stack != null && stack.hasItemMeta()
                    && stack.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable damageable) {
                return damageable.getDamage();
            }
        } catch (Throwable ignored) {
            // unreadable meta: no damage evidence
        }
        return -1;
    }

    // ---- auto-show ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHangingBreak(org.bukkit.event.hanging.HangingBreakByEntityEvent event) {
        if (event.getEntity() instanceof ItemFrame frame) {
            noteHangingBreak(frame.getUniqueId(), currentTick());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemFrameChange(PlayerItemFrameChangeEvent event) {
        if (event == null || event.getAction() != PlayerItemFrameChangeEvent.ItemFrameChangeAction.REMOVE) {
            return;
        }
        ItemFrame frame = event.getItemFrame();
        Player player = event.getPlayer();
        scheduleAutoShowCheck(
                frame,
                new InvisibleFrameLogic.AutoShowInput(
                        InvisibleFrameLogic.AutoShowTrigger.PLAYER_ITEM_FRAME_CHANGE_REMOVE,
                        hasHiddenMarker(frame),
                        false,
                        frame.isValid(),
                        false,
                        autoShowEnabled.getAsBoolean()),
                player == null ? null : player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onNonPlayerDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof ItemFrame frame)) {
            return;
        }
        if (event instanceof EntityDamageByEntityEvent byEntity && byEntity.getDamager() instanceof Player) {
            return; // player-caused damage follows the REMOVE path, not SYSTEM_NON_PLAYER
        }
        scheduleAutoShowCheck(
                frame,
                new InvisibleFrameLogic.AutoShowInput(
                        InvisibleFrameLogic.AutoShowTrigger.NON_PLAYER_ENTITY_DAMAGE,
                        hasHiddenMarker(frame),
                        hasItemInside(frame),
                        frame.isValid(),
                        false,
                        autoShowEnabled.getAsBoolean()),
                null);
    }

    private void scheduleAutoShowCheck(
            ItemFrame frame,
            InvisibleFrameLogic.AutoShowInput preliminary,
            UUID playerUuid) {
        if (frame == null) {
            return;
        }
        // Next-tick recheck: frame alive and item empty at execution time.
        Runnable check =
                () -> {
                    boolean hangingBreak = consumeHangingBreak(frame.getUniqueId(), currentTick());
                    var input =
                            new InvisibleFrameLogic.AutoShowInput(
                                    preliminary.trigger(),
                                    hasHiddenMarker(frame),
                                    hasItemInside(frame),
                                    frame.isValid(),
                                    hangingBreak,
                                    preliminary.autoShowEnabled());
                    if (!InvisibleFrameLogic.shouldAutoShow(input)) {
                        return;
                    }
                    if (!intakeOpen.getAsBoolean() || shuttingDown.getAsBoolean() || hasManagedPdc(frame)
                            || ports.protection().queryEntity(frame.getWorld().getUID(), frame.getUniqueId())
                                    != ProtectionVerdict.PROVEN_UNOWNED) {
                        return;
                    }
                    applyAutoShow(frame, preliminary.trigger(), playerUuid);
                };
        if (plugin != null && Bukkit.getServer() != null) {
            Bukkit.getScheduler().runTask(plugin, check);
        } else {
            check.run();
        }
    }

    private void applyAutoShow(ItemFrame frame, InvisibleFrameLogic.AutoShowTrigger trigger, UUID playerUuid) {
        String actor =
                InvisibleFrameLogic.actorFor(
                        trigger, playerUuid == null ? InvisibleFrameLogic.SYSTEM_NON_PLAYER : playerUuid.toString());
        String opId = UUID.randomUUID().toString();
        long opGen = opSequence.incrementAndGet();
        long coordGen = coordGenSequence.incrementAndGet();
        store.insertAutoShowTx(
                        opId, actor, frameTargetKey(frame), worldFolderRelpath(frame),
                        bootGenSupplier.getAsLong(), coordGen, opGen, System.currentTimeMillis())
                .whenComplete(
                        (v, ex) -> {
                            if (ex != null) {
                                return;
                            }
                            runOnMain(
                                    () -> {
                                        if (!frame.isValid() || !intakeOpen.getAsBoolean()
                                                || shuttingDown.getAsBoolean() || hasManagedPdc(frame)
                                                || !hasHiddenMarker(frame) || hasItemInside(frame)
                                                || ports.protection().queryEntity(frame.getWorld().getUID(), frame.getUniqueId())
                                                        != ProtectionVerdict.PROVEN_UNOWNED) {
                                            store.rollbackToggleTx(opId, System.currentTimeMillis());
                                            return;
                                        }
                                        // Irreversible physical apply starts here (visibility change).
                                        beginApply(opId);
                                        frame.setVisible(true);
                                        frameEditorSetHidden(frame, false);
                                        store.markAutoShowLiveAppliedTx(opId, System.currentTimeMillis())
                                                .whenComplete(
                                                        (rows, ex2) -> {
                                                            if (ex2 != null || rows == null || rows != 1) {
                                                                store.quarantineTx(opId, "auto-show LIVE_APPLIED durability failed", System.currentTimeMillis());
                                                            } else {
                                                                completeApplyDurable(opId);
                                                            }
                                                        });
                                    });
                        });
    }

    // ---- helpers ----

    static boolean hasItemInside(ItemFrame frame) {
        if (frame == null) {
            return false;
        }
        ItemStack item = frame.getItem();
        return item != null && !item.isEmpty() && item.getType() != Material.AIR;
    }

    static boolean hasHiddenMarker(ItemFrame frame) {
        if (frame == null) {
            return false;
        }
        try {
            Object v = frame.getPersistentDataContainer().get(HIDDEN_KEY, PersistentDataType.BYTE);
            if (v instanceof Byte b) {
                return b.byteValue() == 1;
            }
            Object s = frame.getPersistentDataContainer().get(HIDDEN_KEY, PersistentDataType.STRING);
            return "1".equals(s);
        } catch (Throwable ex) {
            return false;
        }
    }

    static boolean hasManagedPdc(ItemFrame frame) {
        if (frame == null) {
            return false;
        }
        try {
            return frame.getPersistentDataContainer().getKeys().contains(BOARD_KEY);
        } catch (Throwable ex) {
            return true; // fail closed: unreadable PDC counts as managed
        }
    }

    static void frameEditorSetHidden(ItemFrame frame, boolean hidden) {
        if (frame == null) {
            return;
        }
        var pdc = frame.getPersistentDataContainer();
        if (hidden) {
            pdc.set(HIDDEN_KEY, PersistentDataType.BYTE, (byte) 1);
        } else {
            pdc.remove(HIDDEN_KEY);
        }
        long gen = currentFrameGen(frame) + 1L;
        pdc.set(FRAME_GEN_KEY, PersistentDataType.LONG, gen);
    }

    static long currentFrameGen(ItemFrame frame) {
        if (frame == null) {
            return 0L;
        }
        try {
            Object v = frame.getPersistentDataContainer().get(FRAME_GEN_KEY, PersistentDataType.LONG);
            return v instanceof Long l ? l : 0L;
        } catch (Throwable ex) {
            return 0L;
        }
    }

    static String frameTargetKey(ItemFrame frame) {
        return "frame:" + frame.getUniqueId();
    }

    private static String worldFolderRelpath(ItemFrame frame) {
        try {
            var container = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
            var folder = frame.getWorld().getWorldFolder().toPath().toAbsolutePath().normalize();
            if (folder.startsWith(container)) {
                return container.relativize(folder).toString().replace('\\', '/');
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return frame.getWorld().getName();
    }

    private long currentTick() {
        try {
            return Bukkit.getServer().getCurrentTick();
        } catch (Throwable ex) {
            return 0L;
        }
    }

    private void runOnMain(Runnable task) {
        if (plugin == null || Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }
}

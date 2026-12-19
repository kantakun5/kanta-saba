package dev.fugu.life.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.messaging.PluginMessageListener;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.companion.LifeCompanionUiService.OutboundFrame;
import dev.fugu.life.mastery.LifeBossProcessedItems;
import dev.fugu.life.companion.SessionGens;
import dev.fugu.life.companion.UiStateUnavailableException;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;

/**
 * Wave 3 Lane 4b Companion bridge (P1 async fix): receives
 * {@code fugu:life_c2s} (FLK1) on the main thread but never touches the DB
 * there — the whole {@link LifeCompanionUiService#handleC2S} call is
 * submitted to the bounded DB executor ({@link LifePluginRuntime}) and the
 * recipient-addressed results are delivered back on the main thread via
 * {@code runOnMain}. Before sending, delivery re-validates that the
 * recipient is still online and that the session/world generations encoded
 * in the frame still match the service's current generations, so stale
 * results after a quit/world change are dropped. Join/world-change handling
 * follows the same pattern (join initialises through
 * {@link LifeCompanionUiService#openUi}), and the Slice 2B
 * {@link #pushStateToPlayer(UUID)} reuses the same DB-then-main delivery for
 * server-initiated CLAIMED reflection. Every failure is logged and
 * swallowed: this bridge never crashes the server. The plugin reference may
 * be {@code null} only in unit tests (production always passes the owner).
 */
public final class LifeCompanionBridge implements PluginMessageListener, Listener {

    private final JavaPlugin plugin;
    private final LifeCompanionUiService service;
    private final LifePluginRuntime runtime;
    private Function<UUID, Player> playerResolver;

    public LifeCompanionBridge(JavaPlugin plugin, LifeCompanionUiService service) {
        this(plugin, service,
                plugin == null ? new DirectLifePluginRuntime() : new BukkitLifePluginRuntime(plugin),
                LifeCompanionBridge::resolveOnlinePlayer);
    }

    public LifeCompanionBridge(JavaPlugin plugin, LifeCompanionUiService service,
                               LifePluginRuntime runtime) {
        this(plugin, service, runtime, LifeCompanionBridge::resolveOnlinePlayer);
    }

    public LifeCompanionBridge(JavaPlugin plugin, LifeCompanionUiService service,
                               LifePluginRuntime runtime,
                               Function<UUID, Player> playerResolver) {
        this.plugin = plugin;
        this.service = Objects.requireNonNull(service, "service");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.playerResolver = playerResolver != null ? playerResolver
                : LifeCompanionBridge::resolveOnlinePlayer;
    }

    LifeCompanionUiService service() {
        return service;
    }

    LifePluginRuntime runtime() {
        return runtime;
    }

    /** Test hook: fake-player harness resolver (same-package tests only). */
    void setPlayerResolver(Function<UUID, Player> resolver) {
        this.playerResolver = Objects.requireNonNull(resolver, "resolver");
    }

    Logger logger() {
        return plugin != null ? plugin.getLogger()
                : Logger.getLogger(LifeCompanionBridge.class.getName());
    }

    private static Player resolveOnlinePlayer(UUID playerId) {
        try {
            return Bukkit.getPlayer(playerId);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Registers the incoming C2S channel and the three outgoing channels. */
    public void registerChannels() {
        if (plugin == null) {
            return;
        }
        var messenger = Bukkit.getMessenger();
        messenger.registerOutgoingPluginChannel(plugin, LifeChannels.S2C);
        messenger.registerOutgoingPluginChannel(plugin, LifeChannels.HUD);
        messenger.registerOutgoingPluginChannel(plugin, LifeChannels.VFX);
        messenger.registerIncomingPluginChannel(plugin, LifeChannels.C2S, this);
    }

    /** Unregisters all channels; safe to call repeatedly and after failure. */
    public void unregisterChannels() {
        if (plugin == null) {
            return;
        }
        try {
            var messenger = Bukkit.getMessenger();
            messenger.unregisterIncomingPluginChannel(plugin, LifeChannels.C2S, this);
            messenger.unregisterOutgoingPluginChannel(plugin, LifeChannels.S2C);
            messenger.unregisterOutgoingPluginChannel(plugin, LifeChannels.HUD);
            messenger.unregisterOutgoingPluginChannel(plugin, LifeChannels.VFX);
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "life channel unregister skipped", ex);
        }
    }

    /**
     * Pure delegation used by unit tests: returns the service response frames
     * (recipient-addressed, possibly empty) for one C2S frame. Production
     * delivery goes through {@link #submitIncoming(Player, byte[])}.
     */
    public List<OutboundFrame> handleIncoming(UUID playerId, UUID worldId, byte[] frame) {
        return service.handleC2S(playerId, worldId, frame);
    }

    /** Sends one frame on the channel its magic/decoded type dictates. */
    public boolean sendFrame(Player player, byte[] frame) {
        if (player == null || frame == null) {
            return false;
        }
        Optional<String> channel = LifeChannels.channelForFrame(frame);
        if (channel.isEmpty() || !LifeChannels.isOutgoingChannel(channel.get())) {
            logger().log(Level.FINE, "life frame dropped: no outgoing channel");
            return false;
        }
        try {
            player.sendPluginMessage(plugin, channel.get(), frame);
            return true;
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "life plugin message send skipped", ex);
            return false;
        }
    }

    public void sendFrames(Player player, List<byte[]> frames) {
        if (frames == null) {
            return;
        }
        for (byte[] frame : frames) {
            sendFrame(player, frame);
        }
    }

    /**
     * Main-thread delivery guard: the player must be online and still in the
     * expected session/world generation (when one is given, the service's
     * current generations must equal it and the Bukkit world must match).
     */
    public boolean canDeliverTo(Player player, UUID recipientId, SessionGens expected) {
        if (player == null || recipientId == null) {
            return false;
        }
        try {
            if (!player.isOnline()) {
                return false;
            }
        } catch (RuntimeException ex) {
            return false;
        }
        Optional<SessionGens> current = service.findSession(recipientId);
        if (current.isEmpty()) {
            return false;
        }
        if (expected != null && !current.get().equals(expected)) {
            return false;
        }
        UUID worldId = worldId(player);
        return worldId == null || worldId.equals(current.get().worldId());
    }

    /**
     * Delivers recipient-addressed frames on the calling (main) thread.
     * Per frame: resolve the recipient online player, require online, and
     * require the generations encoded in the frame to still equal the
     * service's current generations for that recipient and the recipient's
     * Bukkit world (when resolvable) to still equal the session world;
     * stale or offline frames are dropped silently. Returns the number of
     * frames sent.
     */
    public int deliverOutbound(List<OutboundFrame> frames) {
        if (frames == null || frames.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        for (OutboundFrame outbound : frames) {
            if (outbound == null) {
                continue;
            }
            Player recipient = resolvePlayer(outbound.recipientId());
            if (recipient == null || !isOnline(recipient)) {
                continue;
            }
            if (!frameDeliverable(recipient, outbound)) {
                continue;
            }
            if (sendFrame(recipient, outbound.frame())) {
                delivered++;
            }
        }
        return delivered;
    }

    private Player resolvePlayer(UUID playerId) {
        try {
            return playerResolver.apply(playerId);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean isOnline(Player player) {
        try {
            return player.isOnline();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean frameDeliverable(Player recipient, OutboundFrame outbound) {
        Optional<SessionGens> current = service.findSession(outbound.recipientId());
        if (current.isEmpty()) {
            return false;
        }
        // Same world guard as canDeliverTo: a recipient still reporting the
        // old world after a session world change is stale and dropped.
        UUID recipientWorld = worldId(recipient);
        if (recipientWorld != null && !recipientWorld.equals(current.get().worldId())) {
            return false;
        }
        LifeWireCodec.WireMessage decoded;
        try {
            decoded = LifeWireCodec.decode(outbound.frame());
        } catch (RuntimeException ex) {
            return false;
        }
        return decoded.sessionGen() == current.get().sessionGen()
                && decoded.worldTransitionGen() == current.get().worldTransitionGen();
    }

    /** One temporarily removed boss-processed item awaiting the DB verdict. */
    private record RemovedItem(ItemStack item, int kind) {
    }

    /**
     * Async C2S entry point (main thread): captures ids, submits the DB work
     * to the bounded executor and returns the result via {@code runOnMain}.
     * Returns {@code false} when the DB queue is saturated (frame dropped).
     *
     * <p>B-283 delivery contract: for a WeeklyTrialAction action 0 the first
     * valid boss-processed item is temporarily removed here on the main
     * thread. It stays consumed only when the service freshly accepts the
     * delivery; it is returned when the service rejects the delivery with a
     * known outcome. When the DB commit outcome is unknown
     * ({@code deliveryOutcomeUnknown}, B-251 COMMIT_UNKNOWN) the item is
     * held as consumed and never returned, so a committed trial/codex unlock
     * cannot be paired with a free item return (no double grant).
     */
    public boolean submitIncoming(Player player, byte[] message) {
        if (player == null || message == null) {
            return false;
        }
        UUID playerId = player.getUniqueId();
        UUID worldId = worldId(player);
        byte[] payload = message.clone();
        // B-283: on this (main) thread only, a WeeklyTrialAction delivery
        // (action 0) temporarily removes the first valid boss-processed item
        // from the player's inventory; its kind travels to the DB task. The
        // item is kept when the service freshly accepts delivery, returned
        // on a known rejection, and held consumed when the commit outcome
        // is unknown (see the method contract above).
        int deliveryKind = -1;
        RemovedItem removed = null;
        try {
            if (LifeWireCodec.decode(payload) instanceof LifeWireCodec.WeeklyTrialAction action
                    && action.action() == 0) {
                removed = removeFirstValidBossItem(player);
                if (removed != null) {
                    deliveryKind = removed.kind();
                }
            }
        } catch (RuntimeException ex) {
            deliveryKind = -1;
            removed = null;
        }
        final int finalDeliveryKind = deliveryKind;
        final RemovedItem finalRemoved = removed;
        boolean accepted = submitDbTask(() -> {
            LifeCompanionUiService.C2SReply reply;
            try {
                reply = service.handleC2SDetailed(playerId, worldId, payload, finalDeliveryKind);
            } catch (RuntimeException ex) {
                logger().log(Level.FINE, "life_c2s handling failed", ex);
                if (finalRemoved != null && shouldReturnRemovedItem(false, isOutcomeUnknown(ex))) {
                    runtime.runOnMain(() -> returnRemovedItem(player, finalRemoved));
                } else if (finalRemoved != null) {
                    // COMMIT_UNKNOWN: the delivery may have committed; hold
                    // the item as consumed instead of returning it.
                    logger().log(Level.FINE, "life boss item delivery outcome unknown; "
                            + "item held consumed player=" + playerId + " kind=" + finalRemoved.kind());
                }
                return;
            }
            List<OutboundFrame> responses = reply.frames();
            boolean deliveryAccepted = reply.deliveryAccepted();
            boolean deliveryOutcomeUnknown = reply.deliveryOutcomeUnknown();
            runtime.runOnMain(() -> {
                deliverOutbound(responses);
                if (finalRemoved != null
                        && shouldReturnRemovedItem(deliveryAccepted, deliveryOutcomeUnknown)) {
                    returnRemovedItem(player, finalRemoved);
                } else if (finalRemoved != null && deliveryOutcomeUnknown) {
                    logger().log(Level.FINE, "life boss item delivery outcome unknown; "
                            + "item held consumed player=" + playerId + " kind=" + finalRemoved.kind());
                }
            });
        });
        if (!accepted) {
            if (removed != null) {
                returnRemovedItem(player, removed);
            }
            logger().log(Level.FINE, "life db queue saturated; dropped life_c2s frame");
        }
        return accepted;
    }

    /**
     * Return decision for a temporarily removed delivery item: return it only
     * on a known rejection — never when freshly accepted, and never when the
     * DB commit outcome is unknown (B-251 COMMIT_UNKNOWN).
     */
    static boolean shouldReturnRemovedItem(boolean deliveryAccepted,
                                           boolean deliveryOutcomeUnknown) {
        return !deliveryAccepted && !deliveryOutcomeUnknown;
    }

    /** Bridge-side mirror of the service outcome-unknown cause-chain check. */
    private static boolean isOutcomeUnknown(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof LifeSingleWriterSqliteEngine.OutcomeUnknownException) {
                return true;
            }
            String message = cause.getMessage();
            if (message != null && message.contains("LOCAL_COMMIT_OUTCOME_UNKNOWN")) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    /** Removes (main thread) the first valid boss-processed item, keeping a 1-count copy. */
    private RemovedItem removeFirstValidBossItem(Player player) {
        try {
            Inventory inventory = player.getInventory();
            if (inventory == null) {
                return null;
            }
            int size = inventory.getSize();
            for (int slot = 0; slot < size; slot++) {
                ItemStack stack = inventory.getItem(slot);
                if (stack == null || LifeBossProcessedItems.isAirMaterial(stack.getType())) {
                    continue;
                }
                int kind = LifeBossProcessedItems.classify(stack);
                if (kind < 0) {
                    continue;
                }
                ItemStack copy = stack.clone();
                copy.setAmount(1);
                if (stack.getAmount() > 1) {
                    stack.setAmount(stack.getAmount() - 1);
                    inventory.setItem(slot, stack);
                } else {
                    inventory.setItem(slot, null);
                }
                return new RemovedItem(copy, kind);
            }
            return null;
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "life boss item scan/removal failed", ex);
            return null;
        }
    }

    /** Returns a temporarily removed item on the main thread (drop at feet when full). */
    private void returnRemovedItem(Player player, RemovedItem removed) {
        if (player == null || removed == null || removed.item() == null) {
            return;
        }
        try {
            if (!player.isOnline()) {
                logger().log(Level.FINE, "life boss item return skipped: player offline kind="
                        + removed.kind());
                return;
            }
            ItemStack copy = removed.item().clone();
            copy.setAmount(1);
            Inventory inventory = player.getInventory();
            java.util.Map<Integer, ItemStack> leftover = inventory == null
                    ? java.util.Map.of(0, copy) : inventory.addItem(copy);
            if (leftover == null || leftover.isEmpty()) {
                return;
            }
            for (ItemStack extra : leftover.values()) {
                if (extra == null || LifeBossProcessedItems.isAirMaterial(extra.getType())) {
                    continue;
                }
                try {
                    if (player.getWorld() != null && player.getLocation() != null) {
                        player.getWorld().dropItemNaturally(player.getLocation(), extra);
                    }
                } catch (RuntimeException dropFailure) {
                    logger().log(Level.FINE, "life boss item drop failed", dropFailure);
                }
            }
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "life boss item return failed", ex);
        }
    }

    /**
     * Slice 2B server-initiated state push (CLAIMED immediate reflection):
     * rebuilds the player's current STATE_PAGE set plus a HUD snapshot on
     * the DB executor and delivers them on the main thread through
     * {@link #deliverOutbound}, so an online recipient sees the settled
     * quest slot ({@code CLAIMED}) without reopening {@code /life}. Safe to
     * call from any thread (including the payout DB thread after commit):
     * the DB work runs via {@link #submitDbTask} and delivery re-validates
     * online state plus session/world generations (and the recipient's
     * Bukkit world), dropping stale frames. A {@code null} id or a player
     * without a session returns {@code false} without fabricating a frame;
     * queue saturation, unavailable UI state and other failures are logged
     * at FINE and swallowed.
     *
     * @return {@code true} when the DB task was accepted (delivery may still
     *         be dropped as stale/offline), {@code false} otherwise
     */
    public boolean pushStateToPlayer(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        if (service.findSession(playerId).isEmpty()) {
            return false;
        }
        boolean accepted = submitDbTask(() -> {
            try {
                List<OutboundFrame> frames = new ArrayList<>();
                for (byte[] page : service.encodeStatePages(playerId)) {
                    frames.add(new OutboundFrame(playerId, page));
                }
                try {
                    frames.add(new OutboundFrame(playerId, service.encodeHudSnapshot(playerId)));
                } catch (UiStateUnavailableException ignored) {
                    // State pages still push; the HUD is optional here.
                }
                runtime.runOnMain(() -> deliverOutbound(frames));
            } catch (UiStateUnavailableException unavailable) {
                logger().log(Level.FINE, "life state push unavailable player=" + playerId
                        + ": " + unavailable.getMessage());
            } catch (RuntimeException ex) {
                logger().log(Level.FINE, "life state push failed player=" + playerId, ex);
            }
        });
        if (!accepted) {
            logger().log(Level.FINE, "life db queue saturated; dropped state push player="
                    + playerId);
        }
        return accepted;
    }

    /** Submits one DB task without throwing on saturation; false when rejected. */
    boolean submitDbTask(Runnable task) {
        try {
            return runtime.submitDbTask(task);
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "life db submit failed", ex);
            return false;
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!LifeChannels.C2S.equals(channel) || player == null || message == null) {
            return;
        }
        submitIncoming(player, message);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (event == null || event.getPlayer() == null) {
            return;
        }
        Player player = event.getPlayer();
        try {
            UUID worldId = worldId(player);
            if (worldId == null) {
                return;
            }
            UUID playerId = player.getUniqueId();
            service.onPlayerSession(playerId, worldId);
            boolean accepted = submitDbTask(() -> {
                try {
                    // Join initialisation is a write entry point: bootstrap
                    // (profile/jobs/verification quest set) happens here, in
                    // the DB thread, never on the main thread.
                    service.openUi(playerId);
                    byte[] hud = service.encodeHudSnapshot(playerId);
                    List<OutboundFrame> frames = new ArrayList<>(1);
                    frames.add(new OutboundFrame(playerId, hud));
                    runtime.runOnMain(() -> deliverOutbound(frames));
                } catch (UiStateUnavailableException unavailable) {
                    logger().log(Level.FINE, "life HUD unavailable on join: "
                            + unavailable.getMessage());
                } catch (RuntimeException ex) {
                    logger().log(Level.FINE, "life join handling failed", ex);
                }
            });
            if (!accepted) {
                logger().log(Level.FINE, "life db queue saturated; dropped join init");
            }
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "life join handling failed", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        if (event == null || event.getPlayer() == null) {
            return;
        }
        Player player = event.getPlayer();
        try {
            // Paper 26: PlayerChangedWorldEvent exposes the old world via
            // getFrom(); the player's current world is the new one.
            UUID newWorldId = worldId(player);
            if (newWorldId == null) {
                return;
            }
            UUID playerId = player.getUniqueId();
            service.onWorldChanged(playerId, newWorldId);
            boolean accepted = submitDbTask(() -> {
                try {
                    byte[] hud = service.encodeHudSnapshot(playerId);
                    List<OutboundFrame> frames = new ArrayList<>(1);
                    frames.add(new OutboundFrame(playerId, hud));
                    runtime.runOnMain(() -> deliverOutbound(frames));
                } catch (UiStateUnavailableException unavailable) {
                    logger().log(Level.FINE, "life HUD unavailable on world change: "
                            + unavailable.getMessage());
                } catch (RuntimeException ex) {
                    logger().log(Level.FINE, "life world-change handling failed", ex);
                }
            });
            if (!accepted) {
                logger().log(Level.FINE, "life db queue saturated; dropped world-change HUD");
            }
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "life world-change handling failed", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        // Wave 3 service has no session-eviction API: generations are retained
        // in memory and nothing is sent to the quitting player. Never throws.
    }

    private static UUID worldId(Player player) {
        try {
            return player.getWorld() == null ? null : player.getWorld().getUID();
        } catch (RuntimeException ex) {
            return null;
        }
    }
}

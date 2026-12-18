package dev.fugu.playerux.onboarding;

import dev.fugu.playerux.PluginTasks;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.util.Vector;

/**
 * Server-side face-to-face quick-action bridge (B-239 design §3-6). Both OPEN_REQUEST and
 * ACTION_REQUEST are fully re-validated on the main thread; execution uses only the fixed
 * server command table with the server-stored target name. No client string is ever executed.
 */
public final class QuickActionBridge implements Listener, PluginMessageListener {

    private final JavaPlugin plugin;
    private final QuickActionSessions sessions;
    private final OnboardingPorts.CombatProbe combatProbe;

    public QuickActionBridge(
            JavaPlugin plugin,
            QuickActionSessions sessions,
            OnboardingPorts.CombatProbe combatProbe) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.combatProbe = combatProbe;
    }

    public void start() {
        var messenger = plugin.getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(plugin, QuickActionWireCodec.S2C_CHANNEL);
        messenger.registerIncomingPluginChannel(plugin, QuickActionWireCodec.C2S_CHANNEL, this);
    }

    public void stop() {
        var messenger = plugin.getServer().getMessenger();
        messenger.unregisterOutgoingPluginChannel(plugin, QuickActionWireCodec.S2C_CHANNEL);
        messenger.unregisterIncomingPluginChannel(plugin, QuickActionWireCodec.C2S_CHANNEL, this);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        sessions.clearPlayer(event.getPlayer().getUniqueId());
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!QuickActionWireCodec.C2S_CHANNEL.equals(channel) || player == null) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            byte[] copy = message == null ? new byte[0] : message.clone();
            PluginTasks.runSync(plugin, () -> onPluginMessageReceived(channel, player, copy));
            return;
        }
        if (!player.isOnline()) {
            return;
        }
        Object decoded;
        try {
            decoded = QuickActionWireCodec.decodeC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "Invalid quick_action_c2s packet dropped", ex);
            return;
        }
        if (decoded instanceof QuickActionWireCodec.OpenRequestMessage open) {
            handleOpen(player, open);
        } else if (decoded instanceof QuickActionWireCodec.ActionRequestMessage action) {
            handleAction(player, action);
        }
    }

    private void handleOpen(Player actor, QuickActionWireCodec.OpenRequestMessage request) {
        if (!sessions.tryPassOpenRateLimit(actor.getUniqueId())) {
            return; // 500ms rate limit: excess requests are ignored silently (design §3-6).
        }
        QuickActionValidator.Input input =
                buildInput(actor, request.targetUuid(), request.targetEntityId());
        Optional<QuickActionWireCodec.ResultCode> reject = QuickActionValidator.decide(input);
        if (reject.isPresent()) {
            sendResult(actor, 0L, reject.get());
            return;
        }
        Player target = Bukkit.getPlayer(request.targetUuid());
        if (target == null || !target.isOnline()) {
            sendResult(actor, 0L, QuickActionWireCodec.ResultCode.UNAVAILABLE);
            return;
        }
        int capabilities =
                QuickActionValidator.capabilities(
                        commandExists("chinchiro"),
                        commandExists("cointoss"),
                        commandExists("trade"),
                        commandExists("party"));
        QuickActionSessions.Session session =
                sessions.create(
                        actor.getUniqueId(),
                        target.getUniqueId(),
                        target.getEntityId(),
                        target.getName(),
                        actor.getWorld().getUID());
        sendOpenSession(actor, session, capabilities);
    }

    private void handleAction(Player actor, QuickActionWireCodec.ActionRequestMessage request) {
        Optional<QuickActionSessions.Session> found =
                sessions.findValid(actor.getUniqueId(), request.sessionId());
        if (found.isEmpty()) {
            sendResult(actor, request.sessionId(), QuickActionWireCodec.ResultCode.EXPIRED);
            return;
        }
        QuickActionSessions.Session session = found.get();
        // Single consumption from here on, whatever the outcome.
        sessions.consume(actor.getUniqueId(), request.sessionId());
        if (QuickActionValidator.commandFor(request.action(), "probe").isEmpty()) {
            // PAY (3) and every non-table action are refused before any re-validation output.
            sendResult(actor, request.sessionId(), QuickActionWireCodec.ResultCode.UNAVAILABLE);
            return;
        }
        QuickActionValidator.Input input =
                buildInput(actor, session.targetId(), session.targetEntityId());
        Optional<QuickActionWireCodec.ResultCode> reject = QuickActionValidator.decide(input);
        if (reject.isPresent()) {
            sendResult(actor, request.sessionId(), reject.get());
            return;
        }
        Player target = Bukkit.getPlayer(session.targetId());
        if (target == null || !target.isOnline()) {
            sendResult(actor, request.sessionId(), QuickActionWireCodec.ResultCode.UNAVAILABLE);
            return;
        }
        Optional<String> command =
                QuickActionValidator.commandFor(request.action(), target.getName());
        if (command.isEmpty()) {
            sendResult(actor, request.sessionId(), QuickActionWireCodec.ResultCode.UNAVAILABLE);
            return;
        }
        String line = command.get();
        if (line.startsWith("/")) {
            line = line.substring(1);
        }
        boolean executed;
        try {
            executed = actor.performCommand(line);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "quick action performCommand failed", ex);
            executed = false;
        }
        sendResult(
                actor,
                request.sessionId(),
                executed
                        ? QuickActionWireCodec.ResultCode.EXECUTED
                        : QuickActionWireCodec.ResultCode.BLOCKED);
    }

    // ------------------------------------------------------------------ validation input (main thread)

    QuickActionValidator.Input buildInput(Player actor, UUID targetUuid, int targetEntityId) {
        Player target = targetUuid == null ? null : Bukkit.getPlayer(targetUuid);
        boolean resolved =
                target != null
                        && target.isOnline()
                        && target.getEntityId() == targetEntityId;
        if (target == null) {
            return new QuickActionValidator.Input(
                    false, false, false, false, false, false, false, false, false, false, false,
                    false, false, false, false, false, false, false, Double.MAX_VALUE, false, 0.0d);
        }
        boolean sameWorld = actor.getWorld().equals(target.getWorld());
        CombatFacts combat =
                queryCombatFacts(
                        combatProbe, actor.getUniqueId(), target.getUniqueId());
        boolean combatAvailable = combat.available();
        boolean actorCombatMode = combat.actorInCombatMode();
        boolean actorInCombat = combat.actorInCombat();
        boolean targetCombatMode = combat.targetInCombatMode();
        boolean targetInCombat = combat.targetInCombat();
        double distanceSquared =
                sameWorld
                        ? actor.getLocation().distanceSquared(target.getLocation())
                        : Double.MAX_VALUE;
        boolean losBlocked = sameWorld && hasBlockedLine(actor, target);
        double viewDot = sameWorld ? viewDot(actor, target) : 0.0d;
        boolean restricted =
                QuickActionValidator.isRestrictedWorldName(actor.getWorld().getName())
                        || QuickActionValidator.isRestrictedWorldName(target.getWorld().getName());
        return new QuickActionValidator.Input(
                resolved,
                target.getUniqueId().equals(actor.getUniqueId()),
                actor.getGameMode() == org.bukkit.GameMode.SPECTATOR,
                target.getGameMode() == org.bukkit.GameMode.SPECTATOR,
                actorCanSee(actor, target),
                target.hasMetadata("NPC"),
                sameWorld,
                restricted,
                combatAvailable,
                combat.queryFailed(),
                actorCombatMode,
                actorInCombat,
                targetCombatMode,
                targetInCombat,
                actor.isInsideVehicle(),
                target.isInsideVehicle(),
                actor.isDead(),
                target.isDead(),
                distanceSquared,
                losBlocked,
                viewDot);
    }

    private boolean actorCanSee(Player actor, Player target) {
        if (target.getUniqueId().equals(actor.getUniqueId())) {
            return true;
        }
        try {
            return actor.canSee(target);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Combat facts sampled for one validation, with failure tracking (patrol A2 P2-2): any
     * thrown exception, null probe, or failed availability query sets {@code queryFailed},
     * and the validator refuses as COMBAT (fail-closed) instead of reading "not in combat".
     */
    record CombatFacts(
            boolean available,
            boolean queryFailed,
            boolean actorInCombatMode,
            boolean actorInCombat,
            boolean targetInCombatMode,
            boolean targetInCombat) {}

    static CombatFacts queryCombatFacts(
            OnboardingPorts.CombatProbe probe, UUID actorId, UUID targetId) {
        if (probe == null) {
            return new CombatFacts(false, true, false, false, false, false);
        }
        boolean available;
        try {
            available = probe.available();
        } catch (RuntimeException | LinkageError ex) {
            return new CombatFacts(false, true, false, false, false, false);
        }
        if (!available) {
            return new CombatFacts(false, false, false, false, false, false);
        }
        boolean failed = false;
        Boolean actorMode = null;
        Boolean actorCombat = null;
        Boolean targetMode = null;
        Boolean targetCombat = null;
        try {
            actorMode = probe.isCombatMode(actorId);
        } catch (RuntimeException | LinkageError ex) {
            failed = true;
        }
        try {
            actorCombat = probe.isInCombat(actorId);
        } catch (RuntimeException | LinkageError ex) {
            failed = true;
        }
        try {
            targetMode = probe.isCombatMode(targetId);
        } catch (RuntimeException | LinkageError ex) {
            failed = true;
        }
        try {
            targetCombat = probe.isInCombat(targetId);
        } catch (RuntimeException | LinkageError ex) {
            failed = true;
        }
        if (actorMode == null || actorCombat == null || targetMode == null || targetCombat == null) {
            failed = true;
        }
        return new CombatFacts(
                true,
                failed,
                Boolean.TRUE.equals(actorMode),
                Boolean.TRUE.equals(actorCombat),
                Boolean.TRUE.equals(targetMode),
                Boolean.TRUE.equals(targetCombat));
    }

    static boolean commandExists(String name) {
        try {
            return Bukkit.getPluginCommand(name) != null;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** Tolerated hit distance before the target point (blocks nearer than this count). */
    static final double LOS_TOLERANCE = 0.1d;

    static boolean hasBlockedLine(Player actor, Player target) {
        Location eye = actor.getEyeLocation();
        // Either segment blocked is enough to refuse (patrol fix: previously && required both).
        return eitherBlocked(
                blockedTo(actor, eye, target.getEyeLocation()),
                blockedTo(
                        actor,
                        eye,
                        target.getLocation().clone().add(0.0d, target.getHeight() / 2.0d, 0.0d)));
    }

    static boolean eitherBlocked(boolean eyeBlocked, boolean bodyBlocked) {
        return eyeBlocked || bodyBlocked;
    }

    /** A ray hit counts as blocking only when it lands more than the tolerance before the target. */
    static boolean segmentBlocked(double hitDistance, double segmentLength) {
        return hitDistance < segmentLength - LOS_TOLERANCE;
    }

    static boolean blockedTo(Player actor, Location from, Location to) {
        Vector direction = to.toVector().subtract(from.toVector());
        double length = direction.length();
        if (length < 0.01d) {
            return false;
        }
        direction.normalize();
        var hit =
                actor.getWorld()
                        .rayTraceBlocks(from, direction, length, FluidCollisionMode.NEVER, true);
        if (hit == null) {
            return false;
        }
        double hitDistance = hit.getHitPosition().distance(from.toVector());
        return segmentBlocked(hitDistance, length);
    }

    static double viewDot(Player actor, Player target) {
        Vector look = actor.getLocation().getDirection();
        Vector toTarget =
                target.getEyeLocation().toVector().subtract(actor.getEyeLocation().toVector());
        double len = toTarget.length();
        if (len < 0.001d || look.lengthSquared() < 0.001d) {
            return 1.0d;
        }
        return look.normalize().dot(toTarget.normalize());
    }

    // ------------------------------------------------------------------ sends

    private void sendOpenSession(Player actor, QuickActionSessions.Session session, int capabilities) {
        if (!listening(actor)) {
            return;
        }
        try {
            actor.sendPluginMessage(
                    plugin,
                    QuickActionWireCodec.S2C_CHANNEL,
                    QuickActionWireCodec.encodeOpenSession(
                            session.sessionId(),
                            session.targetId(),
                            session.targetName(),
                            capabilities));
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "quick OPEN_SESSION send failed", ex);
        }
    }

    private void sendResult(Player actor, long sessionId, QuickActionWireCodec.ResultCode code) {
        if (!listening(actor)) {
            return;
        }
        try {
            actor.sendPluginMessage(
                    plugin,
                    QuickActionWireCodec.S2C_CHANNEL,
                    QuickActionWireCodec.encodeResult(sessionId, code));
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "quick RESULT send failed", ex);
        }
    }

    private boolean listening(Player player) {
        return player != null
                && player.isOnline()
                && player.getListeningPluginChannels().contains(QuickActionWireCodec.S2C_CHANNEL);
    }
}

package dev.fugu.paper.companion;

import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import dev.fugu.companion.bridge.ConfigurationHandshakeGate;
import dev.fugu.companion.bridge.HandshakeRejectReason;
import dev.fugu.companion.protocol.CompanionChannel;
import dev.fugu.companion.protocol.HelloC2S;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.connection.PlayerConnection;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import io.papermc.paper.event.connection.configuration.PlayerConnectionInitialConfigureEvent;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Configuration-phase Companion gate inside FuguCore (B-200).
 *
 * <p>Receives {@code fugu:hello_c2s} during Paper's CONFIGURATION phase (before {@code
 * PlayerJoinEvent} / world spawn), issues {@code fugu:hello_s2c} nonce challenges on the main
 * server thread when the client registered {@code fugu:hello_s2c}, and disconnects non-MOD or
 * mismatched clients fail-closed with a Japanese guidance screen.
 */
public final class CompanionHandshakeListener implements Listener, PluginMessageListener {
    public static final String HELLO_C2S_CHANNEL = CompanionChannel.HELLO_C2S.namespacedId();
    public static final String HELLO_S2C_CHANNEL = CompanionChannel.HELLO_S2C.namespacedId();
    public static final int MAX_HELLO_BYTES = 4_096;
    public static final String DEFAULT_KICK_GUIDE =
            "Discord サーバーの案内から Fugu Companion MOD を導入・更新してください。";
    private static final long WAIT_SLICE_MILLIS = 50L;
    private static final long STALE_SESSION_NANOS = TimeUnit.SECONDS.toNanos(60L);
    private static final int SWEEP_THRESHOLD = 64;

    @FunctionalInterface
    interface ChallengeSender {
        void send(PlayerConfigurationConnection connection, byte[] payload);
    }

    private final Logger logger;
    private final boolean companionRequired;
    private final long timeoutMillis;
    private final ConfigurationHandshakeGate gate;
    private final String kickGuide;
    private final SecureRandom random = new SecureRandom();
    /** Keyed by exact connection object identity so concurrent connects for one UUID never clobber each other. */
    private final Map<ConnectionKey, HandshakeSession> sessions = new ConcurrentHashMap<>();
    private volatile JavaPlugin plugin;
    private volatile ChallengeSender challengeSender;
    private volatile boolean stopped;

    public CompanionHandshakeListener(
            Logger logger,
            boolean companionRequired,
            long timeoutMillis,
            String requiredModVersion,
            List<String> requiredFeatures,
            String clientContractId,
            String deploymentId) {
        this(
                logger,
                companionRequired,
                timeoutMillis,
                requiredModVersion,
                requiredFeatures,
                clientContractId,
                deploymentId,
                DEFAULT_KICK_GUIDE);
    }

    public CompanionHandshakeListener(
            Logger logger,
            boolean companionRequired,
            long timeoutMillis,
            String requiredModVersion,
            List<String> requiredFeatures,
            String clientContractId,
            String deploymentId,
            String kickGuide) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.companionRequired = companionRequired;
        this.timeoutMillis = Math.max(50L, Math.min(60_000L, timeoutMillis));
        this.kickGuide =
                (kickGuide == null || kickGuide.isBlank()) ? DEFAULT_KICK_GUIDE : kickGuide.trim();
        this.gate =
                new ConfigurationHandshakeGate(
                        1,
                        1,
                        requiredModVersion,
                        requiredFeatures,
                        clientContractId,
                        deploymentId,
                        (int) Math.min(Integer.MAX_VALUE, this.timeoutMillis));
    }

    public void start(JavaPlugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        this.plugin = plugin;
        this.challengeSender =
                (connection, payload) -> {
                    if (plugin.isEnabled()) {
                        connection.sendPluginMessage(plugin, HELLO_S2C_CHANNEL, payload);
                    }
                };
        this.stopped = false;
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, HELLO_S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, HELLO_C2S_CHANNEL, this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    void setChallengeSenderForTest(ChallengeSender sender) {
        this.challengeSender = sender;
    }

    public void stop() {
        this.stopped = true;
        this.challengeSender = null;
        for (HandshakeSession session : sessions.values()) {
            session.markStopped();
        }
        sessions.clear();
        HandlerList.unregisterAll(this);
        JavaPlugin activePlugin = this.plugin;
        this.plugin = null;
        if (activePlugin != null) {
            activePlugin
                    .getServer()
                    .getMessenger()
                    .unregisterOutgoingPluginChannel(activePlugin, HELLO_S2C_CHANNEL);
            activePlugin
                    .getServer()
                    .getMessenger()
                    .unregisterIncomingPluginChannel(activePlugin, HELLO_C2S_CHANNEL, this);
        }
    }

    public boolean isCompanionRequired() {
        return companionRequired;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInitialConfigure(PlayerConnectionInitialConfigureEvent event) {
        handleInitialConfigure(event.getConnection());
    }

    /** Runs on the server main thread when configuration starts. */
    void handleInitialConfigure(PlayerConfigurationConnection connection) {
        if (!companionRequired || stopped || connection == null) {
            return;
        }
        UUID profileId = extractProfileId(connection);
        if (profileId == null) {
            return;
        }
        sweepStaleSessionsIfNeeded();
        ConnectionKey key = new ConnectionKey(connection);
        HandshakeSession session =
                sessions.computeIfAbsent(
                        key,
                        ignored ->
                                new HandshakeSession(
                                        connection, profileId, nextNonZeroNonce(), System.nanoTime()));
        trySendChallengeOnMainThread(connection, session);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onConnectionClose(PlayerConnectionCloseEvent event) {
        handleConnectionClose(event.getPlayerUniqueId());
    }

    void handleConnectionClose(UUID profileId) {
        if (profileId == null) {
            return;
        }
        for (Map.Entry<ConnectionKey, HandshakeSession> entry : sessions.entrySet()) {
            HandshakeSession session = entry.getValue();
            if (profileId.equals(session.profileId) && !session.connection.isConnected()) {
                session.markClosed();
                sessions.remove(entry.getKey(), session);
            }
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        // Play-phase hello_c2s is handled by CompanionHudPublisher.
    }

    @Override
    public void onPluginMessageReceived(
            String channel, PlayerConnection connection, byte[] message) {
        if (!companionRequired || stopped || !HELLO_C2S_CHANNEL.equals(channel)) {
            return;
        }
        if (!(connection instanceof PlayerConfigurationConnection cfg)) {
            return;
        }
        UUID profileId = extractProfileId(cfg);
        if (profileId == null) {
            return;
        }
        HandshakeSession session = getOrCreateSession(cfg, profileId);
        if (message == null || message.length == 0 || message.length > MAX_HELLO_BYTES) {
            logger.warning(
                    "CONFIGURE malformed hello size profile="
                            + profileId
                            + " len="
                            + (message == null ? -1 : message.length));
            session.recordMalformed();
            return;
        }
        try {
            HelloC2S hello = HelloC2S.decode(message);
            session.recordHello(hello, null);
        } catch (RuntimeException ex) {
            logger.warning(
                    "CONFIGURE malformed hello decode profile="
                            + profileId
                            + " err="
                            + ex.getMessage());
            session.recordMalformed();
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onConfigure(AsyncPlayerConnectionConfigureEvent event) {
        PlayerConfigurationConnection connection = event.getConnection();
        UUID profileId = extractProfileId(connection);
        if (!companionRequired) {
            if (connection != null) {
                sessions.remove(new ConnectionKey(connection));
            }
            logger.info("CONFIGURE bypass companion-required=false profile=" + profileId);
            return;
        }
        if (connection == null) {
            return;
        }
        if (profileId == null) {
            logger.warning("CONFIGURE reject profile=null reason=MISSING_MOD");
            disconnectSafely(connection, HandshakeRejectReason.MISSING_MOD);
            return;
        }

        ConnectionKey key = new ConnectionKey(connection);
        HandshakeSession session = getOrCreateSession(connection, profileId);
        session.enterConfigure();
        boolean accepted = false;
        HandshakeRejectReason rejectReason = null;
        try {
            scheduleChallengeCheckIfNeeded(connection, session);
            long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            while (true) {
                if (!connection.isConnected()) {
                    logger.fine("CONFIGURE aborted (connection closed) profile=" + profileId);
                    return;
                }
                if (stopped) {
                    rejectReason = HandshakeRejectReason.TIMEOUT;
                    break;
                }

                EvaluationStep step = evaluateCurrentState(session);
                if (step.accepted) {
                    accepted = true;
                    logger.info(
                            "CONFIGURE accept profile="
                                    + profileId
                                    + " mod="
                                    + step.acceptedHello.modVersion()
                                    + " contract="
                                    + step.acceptedHello.clientContractId()
                                    + " mode="
                                    + (step.usedChallenge ? "challenge" : "proactive"));
                    return;
                }
                if (step.rejectReason != null) {
                    rejectReason = step.rejectReason;
                    break;
                }

                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    break;
                }
                long waitMs =
                        Math.max(1L, Math.min(WAIT_SLICE_MILLIS, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                if (!session.awaitUpdate(waitMs)) {
                    rejectReason = HandshakeRejectReason.TIMEOUT;
                    break;
                }
            }
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "CONFIGURE unexpected error (fail-closed) profile=" + profileId, ex);
            rejectReason = HandshakeRejectReason.TIMEOUT;
        } finally {
            session.exitConfigure();
            sessions.remove(key, session);
            // Fail-closed invariant: never allow an unaccepted connected session to proceed to PLAY.
            if (!accepted && connection.isConnected()) {
                HandshakeRejectReason finalReason =
                        rejectReason != null ? rejectReason : session.timeoutReason();
                logger.warning("CONFIGURE reject profile=" + profileId + " reason=" + finalReason);
                disconnectSafely(connection, finalReason);
            }
        }
    }

    /** Programmatic/test hook to inject a configuration-phase hello payload for matching active sessions. */
    public void offerHello(UUID profileId, HelloC2S hello, String clientDeploymentId) {
        if (profileId == null || hello == null) {
            return;
        }
        for (HandshakeSession session : sessions.values()) {
            if (profileId.equals(session.profileId)) {
                session.recordHello(hello, clientDeploymentId);
            }
        }
    }

    public Component buildDisconnectMessage(HandshakeRejectReason reason) {
        HandshakeRejectReason effective =
                reason == null ? HandshakeRejectReason.MISSING_MOD : reason;
        String headline =
                switch (effective) {
                    case MISSING_MOD -> "専用MOD（Fugu Companion）が必要です";
                    case VERSION_MISMATCH -> "専用MOD（Fugu Companion）のバージョンが一致しません";
                    case PROTOCOL_MISMATCH, FEATURE_MISMATCH, CLIENT_CONTRACT_MISMATCH ->
                            "専用MOD（Fugu Companion）の対応仕様が一致しません";
                    case TIMEOUT, NONCE_MISMATCH, MALFORMED_PAYLOAD ->
                            "専用MOD（Fugu Companion）の確認に失敗しました";
                };
        String detail =
                switch (effective) {
                    case MISSING_MOD -> "Fugu Companion MOD を導入してから再接続してください。";
                    case VERSION_MISMATCH,
                            PROTOCOL_MISMATCH,
                            FEATURE_MISMATCH,
                            CLIENT_CONTRACT_MISMATCH ->
                            "最新版の Fugu Companion へ更新してから再接続してください。";
                    case TIMEOUT, NONCE_MISMATCH, MALFORMED_PAYLOAD ->
                            "通信環境や導入MODを確認のうえ、再接続してください。";
                };
        return Component.text("[Fugu] " + headline, NamedTextColor.RED, TextDecoration.BOLD)
                .appendNewline()
                .append(Component.text(detail, NamedTextColor.WHITE))
                .appendNewline()
                .append(Component.text(kickGuide, NamedTextColor.YELLOW))
                .appendNewline()
                .append(
                        Component.text(
                                "[Fugu Companion required: " + effective.name() + "]",
                                NamedTextColor.GRAY));
    }

    private void disconnectSafely(PlayerConfigurationConnection connection, HandshakeRejectReason reason) {
        try {
            connection.disconnect(buildDisconnectMessage(reason));
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "CONFIGURE disconnect failed", ex);
        }
    }

    private EvaluationStep evaluateCurrentState(HandshakeSession session) {
        synchronized (session) {
            if (session.malformedPayload) {
                return EvaluationStep.reject(HandshakeRejectReason.MALFORMED_PAYLOAD);
            }
            HelloC2S hello = session.hello;
            if (hello == null) {
                return EvaluationStep.waiting();
            }
            if (session.challengeSent) {
                if (hello.serverNonce() == 0L) {
                    // Proactive hello raced with server challenge; wait for echoed-nonce reply.
                    return EvaluationStep.waiting();
                }
                var outcome = gate.evaluateHello(hello, session.clientDeploymentId, session.expectedNonce);
                if (outcome.accepted()) {
                    return EvaluationStep.accept(hello, true);
                }
                return EvaluationStep.reject(
                        outcome.reason().orElse(HandshakeRejectReason.FEATURE_MISMATCH));
            }
            var outcome = gate.evaluateHello(hello, session.clientDeploymentId);
            if (outcome.accepted()) {
                return EvaluationStep.accept(hello, false);
            }
            return EvaluationStep.reject(
                    outcome.reason().orElse(HandshakeRejectReason.FEATURE_MISMATCH));
        }
    }

    /**
     * Schedules a single main-thread check so {@code getListeningPluginChannels()} and
     * {@code sendPluginMessage()} never touch Paper's non-thread-safe channel HashSet off-thread.
     */
    private void scheduleChallengeCheckIfNeeded(
            PlayerConfigurationConnection connection, HandshakeSession session) {
        JavaPlugin activePlugin = this.plugin;
        if (activePlugin == null || !activePlugin.isEnabled() || session.isChallengeSent() || session.hasHello()) {
            return;
        }
        try {
            Bukkit.getScheduler()
                    .runTask(
                            activePlugin,
                            () -> {
                                if (stopped || !connection.isConnected() || session.hasHello()) {
                                    return;
                                }
                                trySendChallengeOnMainThread(connection, session);
                            });
        } catch (RuntimeException ex) {
            logger.fine("CONFIGURE challenge schedule skipped: " + ex.getMessage());
        }
    }

    /** Must only be called on the server main thread (or single-threaded unit tests). */
    private void trySendChallengeOnMainThread(
            PlayerConfigurationConnection connection, HandshakeSession session) {
        ChallengeSender sender = this.challengeSender;
        if (sender == null || session.isChallengeSent() || !connection.isConnected()) {
            return;
        }
        try {
            Set<String> listening = connection.getListeningPluginChannels();
            if (listening == null || !listening.contains(HELLO_S2C_CHANNEL)) {
                return;
            }
            byte[] payload = gate.createChallenge(session.expectedNonce).encode();
            synchronized (session) {
                if (session.challengeSent) {
                    return;
                }
                session.challengeSent = true;
            }
            sender.send(connection, payload);
        } catch (RuntimeException ex) {
            synchronized (session) {
                session.challengeSent = false;
            }
            logger.fine("CONFIGURE challenge send skipped: " + ex.getMessage());
        }
    }

    private HandshakeSession getOrCreateSession(
            PlayerConfigurationConnection connection, UUID profileId) {
        sweepStaleSessionsIfNeeded();
        ConnectionKey key = new ConnectionKey(connection);
        return sessions.computeIfAbsent(
                key,
                ignored ->
                        new HandshakeSession(
                                connection, profileId, nextNonZeroNonce(), System.nanoTime()));
    }

    private void sweepStaleSessionsIfNeeded() {
        if (sessions.size() < SWEEP_THRESHOLD) {
            return;
        }
        long now = System.nanoTime();
        for (Map.Entry<ConnectionKey, HandshakeSession> entry : sessions.entrySet()) {
            HandshakeSession session = entry.getValue();
            if (session.isInConfigure()) {
                continue;
            }
            boolean disconnected = !session.connection.isConnected();
            if (disconnected || (now - session.createdAtNanos) > STALE_SESSION_NANOS) {
                session.markClosed();
                sessions.remove(entry.getKey(), session);
            }
        }
    }

    private long nextNonZeroNonce() {
        long nonce = random.nextLong();
        return nonce == 0L ? 1L : nonce;
    }

    private static UUID extractProfileId(PlayerConfigurationConnection connection) {
        if (connection == null || connection.getProfile() == null) {
            return null;
        }
        return connection.getProfile().getId();
    }

    int activeSessionCount() {
        return sessions.size();
    }

    private static final class ConnectionKey {
        private final PlayerConfigurationConnection connection;
        private final int hash;

        ConnectionKey(PlayerConfigurationConnection connection) {
            this.connection = Objects.requireNonNull(connection, "connection");
            this.hash = System.identityHashCode(connection);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof ConnectionKey other && this.connection == other.connection;
        }
    }

    private record EvaluationStep(
            boolean accepted,
            boolean usedChallenge,
            HelloC2S acceptedHello,
            HandshakeRejectReason rejectReason) {
        static EvaluationStep waiting() {
            return new EvaluationStep(false, false, null, null);
        }

        static EvaluationStep accept(HelloC2S hello, boolean usedChallenge) {
            return new EvaluationStep(true, usedChallenge, hello, null);
        }

        static EvaluationStep reject(HandshakeRejectReason reason) {
            return new EvaluationStep(false, false, null, reason);
        }
    }

    private static final class HandshakeSession {
        final PlayerConfigurationConnection connection;
        final UUID profileId;
        final long expectedNonce;
        final long createdAtNanos;
        HelloC2S hello;
        String clientDeploymentId;
        boolean sawAnyPluginMessage;
        boolean malformedPayload;
        boolean challengeSent;
        private volatile boolean inConfigure;

        HandshakeSession(
                PlayerConfigurationConnection connection,
                UUID profileId,
                long expectedNonce,
                long createdAtNanos) {
            this.connection = Objects.requireNonNull(connection, "connection");
            this.profileId = Objects.requireNonNull(profileId, "profileId");
            this.expectedNonce = expectedNonce;
            this.createdAtNanos = createdAtNanos;
        }

        void enterConfigure() {
            this.inConfigure = true;
        }

        void exitConfigure() {
            this.inConfigure = false;
        }

        boolean isInConfigure() {
            return inConfigure;
        }

        synchronized void recordHello(HelloC2S incoming, String deploymentId) {
            this.sawAnyPluginMessage = true;
            if (this.challengeSent
                    && this.hello != null
                    && this.hello.serverNonce() != 0L
                    && incoming.serverNonce() == 0L) {
                // Do not let a late proactive hello overwrite an already received challenge reply.
                return;
            }
            this.hello = incoming;
            this.clientDeploymentId = deploymentId;
            notifyAll();
        }

        synchronized void recordMalformed() {
            this.sawAnyPluginMessage = true;
            this.malformedPayload = true;
            notifyAll();
        }

        synchronized void markStopped() {
            notifyAll();
        }

        synchronized void markClosed() {
            notifyAll();
        }

        synchronized boolean isChallengeSent() {
            return this.challengeSent;
        }

        synchronized boolean hasHello() {
            return this.hello != null;
        }

        synchronized HandshakeRejectReason timeoutReason() {
            if (malformedPayload) {
                return HandshakeRejectReason.MALFORMED_PAYLOAD;
            }
            return sawAnyPluginMessage
                    ? HandshakeRejectReason.TIMEOUT
                    : HandshakeRejectReason.MISSING_MOD;
        }

        synchronized boolean awaitUpdate(long waitMs) {
            try {
                wait(waitMs);
                return true;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }
}

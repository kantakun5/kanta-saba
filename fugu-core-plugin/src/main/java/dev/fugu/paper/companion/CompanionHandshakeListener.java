package dev.fugu.paper.companion;

import dev.fugu.companion.bridge.ConfigurationHandshakeGate;
import dev.fugu.companion.bridge.HandshakeRejectReason;
import dev.fugu.companion.protocol.HelloC2S;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Configuration-phase Companion gate inside FuguCore.
 *
 * <p>When {@code companionRequired=false}, connections are accepted immediately (Fabric deferred).
 */
public final class CompanionHandshakeListener implements Listener {
    private final Logger logger;
    private final boolean companionRequired;
    private final long timeoutMillis;
    private final ConfigurationHandshakeGate gate;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    public CompanionHandshakeListener(
            Logger logger,
            boolean companionRequired,
            long timeoutMillis,
            String requiredModVersion,
            List<String> requiredFeatures,
            String clientContractId,
            String deploymentId) {
        this.logger = logger;
        this.companionRequired = companionRequired;
        this.timeoutMillis = timeoutMillis;
        this.gate =
                new ConfigurationHandshakeGate(
                        1,
                        1,
                        requiredModVersion,
                        requiredFeatures,
                        clientContractId,
                        deploymentId,
                        (int) Math.min(Integer.MAX_VALUE, timeoutMillis));
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onConfigure(AsyncPlayerConnectionConfigureEvent event) {
        PlayerConfigurationConnection connection = event.getConnection();
        UUID profileId = connection.getProfile().getId();
        if (!companionRequired) {
            logger.info("CONFIGURE bypass companion-required=false profile=" + profileId);
            return;
        }

        Pending handshake = new Pending(Instant.now().toEpochMilli());
        pending.put(profileId, handshake);
        long deadline = System.currentTimeMillis() + timeoutMillis;
        HandshakeRejectReason rejectReason = null;
        while (System.currentTimeMillis() < deadline) {
            if (handshake.hello != null) {
                var outcome = gate.evaluateHello(handshake.hello, handshake.clientDeploymentId);
                if (outcome.accepted()) {
                    pending.remove(profileId);
                    logger.info("CONFIGURE accept profile=" + profileId);
                    return;
                }
                rejectReason = outcome.reason().orElse(HandshakeRejectReason.FEATURE_MISMATCH);
                break;
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                rejectReason = HandshakeRejectReason.TIMEOUT;
                break;
            }
        }
        if (rejectReason == null) {
            rejectReason =
                    handshake.sawAnyPluginMessage
                            ? HandshakeRejectReason.TIMEOUT
                            : HandshakeRejectReason.MISSING_MOD;
        }
        pending.remove(profileId);
        logger.warning("CONFIGURE reject profile=" + profileId + " reason=" + rejectReason);
        connection.disconnect(
                Component.text("Fugu Companion required: " + rejectReason.name(), NamedTextColor.RED));
    }

    /** Test hook for future plugin-message wiring. */
    public void offerHello(UUID profileId, HelloC2S hello, String clientDeploymentId) {
        Pending p = pending.get(profileId);
        if (p != null) {
            p.sawAnyPluginMessage = true;
            p.hello = hello;
            p.clientDeploymentId = clientDeploymentId;
        }
    }

    private static final class Pending {
        final long startedAtMillis;
        volatile HelloC2S hello;
        volatile String clientDeploymentId;
        volatile boolean sawAnyPluginMessage;

        Pending(long startedAtMillis) {
            this.startedAtMillis = startedAtMillis;
        }
    }
}

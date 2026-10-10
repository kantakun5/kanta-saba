package dev.fugu.spike.handshake;

import dev.fugu.companion.bridge.ConfigurationHandshakeGate;
import dev.fugu.companion.bridge.HandshakeRejectReason;
import dev.fugu.companion.protocol.HelloC2S;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Disposable S0 spike plugin.
 *
 * <p>Blocks in {@link AsyncPlayerConnectionConfigureEvent} until companion hello arrives or timeout.
 * Rejected connections never reach {@link PlayerJoinEvent}.
 *
 * <p>Spike mode defaults to requiring a plugin-message hello on channel {@code fugu:hello_c2s}.
 * Without a Companion client this proves TIMEOUT/MISSING_MOD disconnect before join.
 */
public final class SpikeHandshakePlugin extends JavaPlugin implements Listener, PluginMessageListener {
    public static final String CHANNEL_HELLO_C2S = "fugu:hello_c2s";
    public static final String CHANNEL_HELLO_S2C = "fugu:hello_s2c";

    private final AtomicInteger joinEvents = new AtomicInteger();
    private final AtomicInteger configureEvents = new AtomicInteger();
    private final AtomicInteger rejects = new AtomicInteger();
    private final Map<UUID, PendingHandshake> pending = new ConcurrentHashMap<>();

    private ConfigurationHandshakeGate gate;
    private Path evidenceDir;
    private long timeoutMillis;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        timeoutMillis = getConfig().getLong("timeout-millis", 10_000L);
        String requiredModVersion = getConfig().getString("required-mod-version", "0.1.0");
        String clientContractId = getConfig().getString("client-contract-id", "cc-spike-v1");
        String deploymentId = getConfig().getString("deployment-id", "deploy-spike-paper-26.2-87");
        List<String> features = getConfig().getStringList("required-features");
        if (features.isEmpty()) {
            features = List.of("hud");
        }

        gate = new ConfigurationHandshakeGate(
                1,
                1,
                requiredModVersion,
                features,
                clientContractId,
                deploymentId,
                (int) Math.min(Integer.MAX_VALUE, timeoutMillis));

        evidenceDir = getDataFolder().toPath().resolve("evidence").resolve("handshake");
        try {
            Files.createDirectories(evidenceDir);
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "Failed to create evidence dir", ex);
        }

        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL_HELLO_C2S, this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL_HELLO_S2C);
        getServer().getPluginManager().registerEvents(this, this);

        writeEvidence(
                "manifest-snippet.json",
                """
                {
                  "deploymentId": "%s",
                  "clientContractId": "%s",
                  "requiredModVersion": "%s",
                  "timeoutMillis": %d,
                  "paperTarget": "26.2-87",
                  "startedAt": "%s"
                }
                """
                        .formatted(deploymentId, clientContractId, requiredModVersion, timeoutMillis, Instant.now()));

        getLogger().info("FuguSpikeHandshake enabled — configuration gate active before world join");
    }

    @Override
    public void onDisable() {
        writeJoinProbe();
        pending.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onConfigure(AsyncPlayerConnectionConfigureEvent event) {
        configureEvents.incrementAndGet();
        PlayerConfigurationConnection connection = event.getConnection();
        UUID profileId = connection.getProfile().getId();
        String attemptId = "attempt-" + Instant.now().toEpochMilli() + "-" + profileId;

        PendingHandshake handshake = new PendingHandshake(attemptId, Instant.now().toEpochMilli());
        pending.put(profileId, handshake);

        getLogger().info("CONFIGURE start attemptId=" + attemptId + " profile=" + profileId);

        // Keep the player in configuration until hello or timeout (Paper docs pattern).
        long deadline = System.currentTimeMillis() + timeoutMillis;
        HandshakeRejectReason rejectReason = null;
        while (System.currentTimeMillis() < deadline) {
            if (handshake.hello != null) {
                var outcome = gate.evaluateHello(handshake.hello, handshake.clientDeploymentId);
                if (outcome.accepted()) {
                    getLogger().info("CONFIGURE accept attemptId=" + attemptId);
                    appendLog("ACCEPT attemptId=" + attemptId + " profile=" + profileId);
                    pending.remove(profileId);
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
            if (handshake.hello == null && handshake.sawAnyPluginMessage) {
                rejectReason = HandshakeRejectReason.TIMEOUT;
            }
            if (handshake.hello == null && !handshake.sawAnyPluginMessage) {
                // No companion traffic at all during configuration window.
                rejectReason = HandshakeRejectReason.MISSING_MOD;
            }
        }

        rejects.incrementAndGet();
        String reason = rejectReason.name();
        getLogger().warning("CONFIGURE reject attemptId=" + attemptId + " reason=" + reason);
        appendLog("REJECT attemptId=" + attemptId + " profile=" + profileId + " reason=" + reason);
        pending.remove(profileId);
        connection.disconnect(
                Component.text("Fugu Companion required: " + reason, NamedTextColor.RED)
                        .append(Component.newline())
                        .append(Component.text("Install the Fugu pack / Companion Mod.", NamedTextColor.GRAY)));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        int n = joinEvents.incrementAndGet();
        getLogger().info("PlayerJoinEvent #" + n + " player=" + event.getPlayer().getUniqueId());
        appendLog("JOIN player=" + event.getPlayer().getUniqueId() + " count=" + n);
    }

    @Override
    public void onPluginMessageReceived(String channel, org.bukkit.entity.Player player, byte[] message) {
        // Play-phase messages are ignored for this spike; configuration uses connection channels.
        getLogger().fine("play-phase plugin message ignored channel=" + channel);
    }

    private void appendLog(String line) {
        try {
            Path log = evidenceDir.resolve("server.log");
            Files.writeString(
                    log,
                    Instant.now() + " " + line + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    Files.exists(log)
                            ? new java.nio.file.OpenOption[] {
                                java.nio.file.StandardOpenOption.APPEND, java.nio.file.StandardOpenOption.CREATE
                            }
                            : new java.nio.file.OpenOption[] {java.nio.file.StandardOpenOption.CREATE});
        } catch (Exception ex) {
            getLogger().log(Level.WARNING, "evidence log write failed", ex);
        }
    }

    private void writeJoinProbe() {
        writeEvidence(
                "join-event-probe.txt",
                """
                configureEvents=%d
                joinEvents=%d
                rejects=%d
                note=Rejected configuration attempts must keep joinEvents unchanged for that attempt.
                writtenAt=%s
                """
                        .formatted(configureEvents.get(), joinEvents.get(), rejects.get(), Instant.now()));
    }

    private void writeEvidence(String name, String body) {
        try {
            Files.createDirectories(evidenceDir);
            Files.writeString(evidenceDir.resolve(name), body, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            getLogger().log(Level.WARNING, "evidence write failed: " + name, ex);
        }
    }

    private static final class PendingHandshake {
        final String attemptId;
        final long startedAtMillis;
        volatile HelloC2S hello;
        volatile String clientDeploymentId;
        volatile boolean sawAnyPluginMessage;

        PendingHandshake(String attemptId, long startedAtMillis) {
            this.attemptId = attemptId;
            this.startedAtMillis = startedAtMillis;
        }
    }
}

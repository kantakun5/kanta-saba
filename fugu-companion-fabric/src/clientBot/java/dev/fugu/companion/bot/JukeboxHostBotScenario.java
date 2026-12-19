package dev.fugu.companion.bot;

import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNetworking;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lightweight second real client bot (fugubot2) for B-165 jukebox-v2 multi-player verification.
 * Places and plays a jukebox at (10004, 150, 10002) and stays online until done.flag is created.
 */
public final class JukeboxHostBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 230_000L;
    private static final BlockPos HOST_JB_POS = new BlockPos(10004, 150, 10002);
    private static final String HOST_TRACK_ID = "trk_v2shot02";

    private enum Phase {
        WAIT_JOIN,
        PREPARE_ARENA,
        WAIT_BLOCK_AND_REGISTER,
        START_PLAYBACK,
        WAIT_ACTIVE_SESSION,
        KEEP_ALIVE,
        DONE
    }

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();

    private Phase phase = Phase.WAIT_JOIN;
    private int tickWait;
    private int subTicks;
    private boolean lifeModeSent;
    private boolean readyWritten;
    private boolean finished;
    // B-260 CUT04: headbang ON/OFF is driven via host-headbang-control.txt in the
    // shared outDir (the client bot writes it; this host bot applies it itself,
    // because running the plugin command under another player's name still
    // reaches the plugin with the original CommandSender on Paper 26.2).
    private String hostHeadbangApplied = "on";
    private String hostHeadbangPendingAck;
    private int hostHeadbangPendingTicks;

    public JukeboxHostBotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
    }

    public void onEndTick(Minecraft client) {
        if (finished) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (now - startedAtMs > HARD_TIMEOUT_MS) {
                LOG.warn("jukebox-host hard timeout reached at phase={}", phase);
                finishAndStop(client);
                return;
            }
            if (!"jukebox-host".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (isDoneFlagPresent(client)) {
                LOG.info("jukebox-host detected done.flag, shutting down cleanly");
                finishAndStop(client);
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client);
        } catch (Throwable t) {
            LOG.error("jukebox-host failed at phase={}: {}", phase, t.getMessage(), t);
            finishAndStop(client);
        }
    }

    public void onDisconnect(Minecraft client) {
        finished = true;
    }

    private void runTick(Minecraft client) throws IOException {
        switch (phase) {
            case WAIT_JOIN -> tickWaitJoin(client);
            case PREPARE_ARENA -> tickPrepareArena(client);
            case WAIT_BLOCK_AND_REGISTER -> tickWaitBlockAndRegister(client);
            case START_PLAYBACK -> tickStartPlayback(client);
            case WAIT_ACTIVE_SESSION -> tickWaitActiveSession(client);
            case KEEP_ALIVE -> tickKeepAlive(client);
            case DONE -> {}
        }
    }

    private void tickWaitJoin(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.getConnection() == null
                || client.gui.screen() != null
                || !JukeboxClientMod.state().isHelloReceived()) {
            return;
        }
        if (CombatHudState.get().snapshot().isEmpty() && subTicks < 40) {
            subTicks++;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Host failed to switch to LIFE mode");
            }
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.PREPARE_ARENA;
    }

    private void tickPrepareArena(Minecraft client) {
        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "clear " + user);
        sendCommand(client, "effect clear " + user);
        sendCommand(client, "effect give " + user + " minecraft:resistance 600 4 true");
        sendCommand(client, "effect give " + user + " minecraft:regeneration 600 2 true");
        sendCommand(client, "forceload add 9990 9990 10010 10010");
        sendCommand(client, "fill 10002 149 10000 10008 149 10008 minecraft:stone");
        sendCommand(client, "fill 10002 150 10000 10008 154 10008 minecraft:air");
        sendCommand(client, "setblock 10004 150 10002 minecraft:jukebox");
        sendCommand(client, "tp " + user + " 10007.1 150 10002.5 facing 10004.5 150.8 10002.5");
        subTicks = 0;
        tickWait = 12;
        phase = Phase.WAIT_BLOCK_AND_REGISTER;
    }

    private void tickWaitBlockAndRegister(Minecraft client) {
        if (client.level == null) {
            return;
        }
        if (!client.level.getBlockState(HOST_JB_POS).is(Blocks.JUKEBOX)) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "setblock 10004 150 10002 minecraft:jukebox");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Host jukebox block did not appear at " + HOST_JB_POS);
            }
            return;
        }
        String worldKey = client.level.dimension().identifier().toString();
        JukeboxNetworking.sendInteractJukebox(
                "OPEN_UI", worldKey, HOST_JB_POS.getX(), HOST_JB_POS.getY(), HOST_JB_POS.getZ());
        subTicks = 0;
        tickWait = 8;
        phase = Phase.START_PLAYBACK;
    }

    private void tickStartPlayback(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "jb sync allow");
        sendCommand(client, "jb play " + HOST_TRACK_ID);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.WAIT_ACTIVE_SESSION;
    }

    private void tickWaitActiveSession(Minecraft client) throws IOException {
        closeCurrentScreen(client);
        JukeboxClientState.ClientJukeboxSession own = findOwnPlacedSession();
        if (own == null) {
            subTicks++;
            if (subTicks == 30 || subTicks == 60) {
                if (client.level != null) {
                    String worldKey = client.level.dimension().identifier().toString();
                    JukeboxNetworking.sendInteractJukebox(
                            "OPEN_UI",
                            worldKey,
                            HOST_JB_POS.getX(),
                            HOST_JB_POS.getY(),
                            HOST_JB_POS.getZ());
                }
                sendCommand(client, "jb play " + HOST_TRACK_ID);
            }
            if (subTicks > 100) {
                throw new IllegalStateException("Host session failed to become active for " + user);
            }
            return;
        }
        LOG.info(
                "jukebox-host own placed session active: sessionId={} instanceId={} syncListen={} ownerName={}",
                own.sessionId(),
                own.instanceId(),
                own.syncListen(),
                own.ownerName());
        writeHostReadyFlag(client);
        subTicks = 0;
        phase = Phase.KEEP_ALIVE;
    }

    private void tickKeepAlive(Minecraft client) {
        closeCurrentScreen(client);
        tickHeadbangControl(client);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (findOwnPlacedSession() == null) {
            subTicks++;
            if (subTicks == 1 || subTicks % 20 == 0) {
                LOG.info(
                        "jukebox-host keep-alive diagnostics: user={} sessionsSize={} sessions=[{}] subTicks={}",
                        user,
                        JukeboxClientMod.state().sessions().size(),
                        describeSessions(),
                        subTicks);
            }
            if (subTicks >= 30) {
                LOG.info(
                        "jukebox-host replaying own placed session: sessions={} reason={}",
                        describeSessions(),
                        "findOwnPlacedSession()==null user="
                                + user
                                + " sessionsSize="
                                + JukeboxClientMod.state().sessions().size()
                                + " subTicks="
                                + subTicks);
                subTicks = 0;
                sendCommand(client, "jb play " + HOST_TRACK_ID);
            }
        } else {
            subTicks = 0;
        }
    }

    /**
     * Applies headbang on/off requested by the client bot through
     * {@code host-headbang-control.txt} in the shared outDir. Every tick: after
     * sending {@code jb headbang <state>} this waits 10 client ticks for the
     * server to process it, then writes {@code host-headbang-ack.txt}; the client
     * only starts BASELINE_OFF once the ack says {@code off}, so the host session
     * cannot move the CUT04 arena mobs during OFF segments. Missing/invalid
     * control content and file IO failures are ignored (keep-alive continues).
     */
    private void tickHeadbangControl(Minecraft client) {
        if (hostHeadbangPendingAck != null) {
            hostHeadbangPendingTicks++;
            if (hostHeadbangPendingTicks >= 10) {
                String ackState = hostHeadbangPendingAck;
                hostHeadbangPendingAck = null;
                hostHeadbangPendingTicks = 0;
                try {
                    Path dir = resolveOutDir(client);
                    Files.createDirectories(dir);
                    Files.writeString(
                            dir.resolve("host-headbang-ack.txt"), ackState, StandardCharsets.UTF_8);
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        String desired;
        try {
            Path control = resolveOutDir(client).resolve("host-headbang-control.txt");
            if (!Files.isRegularFile(control)) {
                return;
            }
            desired =
                    Files.readString(control, StandardCharsets.UTF_8)
                            .strip()
                            .toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
            return;
        }
        if (!"on".equals(desired) && !"off".equals(desired)) {
            return;
        }
        if (desired.equals(hostHeadbangApplied)) {
            return;
        }
        sendCommand(client, "jb headbang " + desired);
        hostHeadbangApplied = desired;
        hostHeadbangPendingAck = desired;
        hostHeadbangPendingTicks = 0;
        LOG.info("jukebox-host headbang {} applied from control file", desired);
    }

    private JukeboxClientState.ClientJukeboxSession findOwnPlacedSession() {
        for (JukeboxClientState.ClientJukeboxSession s : JukeboxClientMod.state().sessions()) {
            if (!s.syncListen()
                    && s.mode() == JukeboxClientState.SessionMode.PLACED
                    && user.equalsIgnoreCase(s.ownerName())) {
                return s;
            }
        }
        return null;
    }

    private String describeSessions() {
        StringBuilder sb = new StringBuilder();
        for (JukeboxClientState.ClientJukeboxSession s : JukeboxClientMod.state().sessions()) {
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            sb.append("sessionId=")
                    .append(s.sessionId())
                    .append(",mode=")
                    .append(s.mode())
                    .append(",ownerName=")
                    .append(s.ownerName())
                    .append(",syncListen=")
                    .append(s.syncListen())
                    .append(",instanceId=")
                    .append(s.instanceId())
                    .append(",paused=")
                    .append(s.paused());
        }
        return sb.toString();
    }

    private void writeHostReadyFlag(Minecraft client) throws IOException {
        if (readyWritten) {
            return;
        }
        readyWritten = true;
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("host-ready.flag"),
                "user=" + user + "\nreadyAtMs=" + System.currentTimeMillis() + "\n",
                StandardCharsets.UTF_8);
        LOG.info("jukebox-host ready flag written for {} at {}", user, dir);
    }

    private boolean isDoneFlagPresent(Minecraft client) {
        Path dir = resolveOutDir(client);
        return Files.isRegularFile(dir.resolve("done.flag"));
    }

    private Path resolveOutDir(Minecraft client) {
        if (outDirRaw != null && !outDirRaw.isBlank()) {
            return Path.of(outDirRaw);
        }
        if (client != null && client.gameDirectory != null) {
            return client.gameDirectory.toPath().resolve("bot-report");
        }
        return Path.of("bot-report");
    }

    private void finishAndStop(Minecraft client) {
        if (finished) {
            return;
        }
        finished = true;
        phase = Phase.DONE;
        if (client != null) {
            try {
                if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                    client.getConnection().sendCommand("jb stop");
                    client.getConnection()
                            .sendCommand(
                                    "setblock "
                                            + HOST_JB_POS.getX()
                                            + " "
                                            + HOST_JB_POS.getY()
                                            + " "
                                            + HOST_JB_POS.getZ()
                                            + " minecraft:air");
                    client.getConnection().getConnection().disconnect(Component.literal("jukebox-host finished"));
                }
            } catch (Throwable ignored) {
            }
            client.stop();
        }
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ")
                        || label.contains("拒否")
                        || label.contains("no")
                        || label.contains("decline")
                        || label.contains("キャンセル")
                        || label.contains("cancel")) {
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                    tickWait = Math.max(tickWait, 2);
                    return true;
                }
            }
        }
        active.onClose();
        if (client.gui.screen() == active) {
            client.gui.setScreen(null);
        }
        tickWait = Math.max(tickWait, 2);
        return true;
    }

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            try {
                active.onClose();
            } catch (Throwable ignored) {
            }
            if (client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
        }
    }

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }
}

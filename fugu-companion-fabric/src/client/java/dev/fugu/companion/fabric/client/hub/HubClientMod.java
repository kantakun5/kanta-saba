package dev.fugu.companion.fabric.client.hub;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fugu.companion.fabric.hub.HubMenuModel;
import dev.fugu.companion.fabric.hub.HubMenuState;
import dev.fugu.companion.fabric.hub.HubPinStore;
import dev.fugu.companion.fabric.hub.HubProtocolClient;
import java.nio.file.Path;
import java.util.Optional;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Client lifecycle, keybinding, handshake retry, and screen coordinator for {@code /menu}. */
public final class HubClientMod {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-hub");
    public static final int DEFAULT_HUB_MENU_KEY = GLFW.GLFW_KEY_H;
    private static final int HELLO_MAX_RETRIES = 12;
    private static final int HELLO_RETRY_INTERVAL_TICKS = 10;
    private static final long OPEN_DEBOUNCE_MS = 250L;
    private static final long PENDING_SELECT_TTL_MS = 5_000L;

    private static final HubMenuState STATE = new HubMenuState();
    private static volatile boolean initialized;
    private static KeyMapping hubMenuKey;
    private static Path pinFile;
    private static int helloRetriesRemaining;
    private static int helloRetryTicks;
    private static long lastOpenRequestMs;
    private static String pendingSelectEntryId;
    private static long pendingSelectExpiresAtMs;

    private HubClientMod() {}

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        Minecraft client = Minecraft.getInstance();
        Path gameDir = (client != null && client.gameDirectory != null) ? client.gameDirectory.toPath() : Path.of(".");
        pinFile = HubPinStore.configFile(gameDir);
        STATE.loadPinConfig(HubPinStore.load(pinFile));

        HubNetworking.register();
        hubMenuKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.hub_menu",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_HUB_MENU_KEY,
                                KeyMapping.Category.MISC));

        LOG.info("Fugu Hub client module initialized (key=H, pins={})", pinFile);
    }

    public static HubMenuState state() {
        return STATE;
    }

    /** The registered hub-menu key mapping, or {@code null} before {@link #init()}. */
    public static KeyMapping hubMenuKey() {
        return hubMenuKey;
    }

    /** True when a hub-menu key is currently bound to something. */
    public static boolean isHubMenuKeyBound() {
        return hubMenuKey != null && !hubMenuKey.isUnbound();
    }

    /**
     * Display label of the hub-menu key for guide/mini-HUD text: the player's actual
     * binding via {@link KeyMapping#getTranslatedKeyMessage()}, {@code "未割当"} when
     * unbound, and the {@code H} default before registration.
     */
    public static String hubMenuKeyLabel() {
        if (hubMenuKey == null) {
            return "H";
        }
        if (hubMenuKey.isUnbound()) {
            return "未割当";
        }
        String label = hubMenuKey.getTranslatedKeyMessage().getString();
        return label == null || label.isBlank() ? "H" : label.trim();
    }

    public static void onPlayJoin(Minecraft client) {
        if (!initialized) {
            return;
        }
        clearPendingSelect();
        STATE.resetOnDisconnect();
        helloRetriesRemaining = HELLO_MAX_RETRIES;
        helloRetryTicks = 0;
        if (client != null && client.getConnection() != null) {
            HubNetworking.sendHello();
            helloRetriesRemaining--;
            helloRetryTicks = HELLO_RETRY_INTERVAL_TICKS;
        }
    }

    public static void onDisconnect(Minecraft client) {
        if (!initialized) {
            return;
        }
        helloRetriesRemaining = 0;
        helloRetryTicks = 0;
        clearPendingSelect();
        STATE.resetOnDisconnect();
        if (client != null && client.gui != null && client.gui.screen() instanceof HubMenuScreen) {
            client.gui.setScreen(null);
        }
    }

    public static void onLevelChange(Minecraft client) {
        if (!initialized || client == null) {
            return;
        }
        clearPendingSelect();
        if (client.gui != null && client.gui.screen() instanceof HubMenuScreen) {
            client.gui.setScreen(null);
        }
        if (client.getConnection() != null && !STATE.isServerSupported()) {
            helloRetriesRemaining = HELLO_MAX_RETRIES;
            helloRetryTicks = 0;
            HubNetworking.sendHello();
            helloRetriesRemaining--;
            helloRetryTicks = HELLO_RETRY_INTERVAL_TICKS;
        }
    }

    public static void onClientTick(Minecraft client) {
        if (!initialized || client == null) {
            return;
        }
        if (helloRetriesRemaining > 0 && !STATE.isServerSupported() && client.getConnection() != null) {
            if (helloRetryTicks <= 0) {
                HubNetworking.sendHello();
                helloRetriesRemaining--;
                helloRetryTicks = HELLO_RETRY_INTERVAL_TICKS;
            } else {
                helloRetryTicks--;
            }
        }

        if (hubMenuKey == null) {
            return;
        }
        while (hubMenuKey.consumeClick()) {
            requestOpenMenu(client);
        }
    }

    public static boolean requestOpenMenu(Minecraft client) {
        return requestOpenMenuEntry(client, null, null);
    }

    public static boolean requestOpenMenuEntry(Minecraft client, String entryId) {
        return requestOpenMenuEntry(client, entryId, null);
    }

    /**
     * Requests opening {@code /menu}, optionally focusing {@code entryId} directly once the server
     * snapshot arrives. Runs {@code beforeSend} (for example, closing an open container) only after
     * connection and debounce checks pass. Falls back to the legacy command when the Hub channel is
     * unavailable or cannot send.
     */
    public static boolean requestOpenMenuEntry(
            Minecraft client, String entryId, Runnable beforeSend) {
        if (client == null || client.player == null || client.player.connection == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastOpenRequestMs < OPEN_DEBOUNCE_MS) {
            return false;
        }
        lastOpenRequestMs = now;
        if (beforeSend != null) {
            beforeSend.run();
        }
        String target = (entryId == null || entryId.isBlank()) ? null : entryId.trim();
        if (STATE.isServerSupported()) {
            if (target != null) {
                pendingSelectEntryId = target;
                pendingSelectExpiresAtMs = now + PENDING_SELECT_TTL_MS;
            } else {
                clearPendingSelect();
            }
            if (!HubNetworking.sendOpenRequest()) {
                clearPendingSelect();
                sendFallbackCommand(client, target);
            }
        } else {
            clearPendingSelect();
            sendFallbackCommand(client, target);
        }
        return true;
    }

    private static void sendFallbackCommand(Minecraft client, String target) {
        if (client == null || client.player == null || client.player.connection == null) {
            return;
        }
        if ("craftlevel".equals(target)) {
            client.player.connection.sendCommand("craftlevel");
        } else {
            client.player.connection.sendCommand("menu");
        }
    }

    private static void clearPendingSelect() {
        pendingSelectEntryId = null;
        pendingSelectExpiresAtMs = 0L;
    }

    public static void onS2cBytes(Minecraft client, byte[] bytes) {
        if (!initialized || bytes == null || bytes.length == 0) {
            return;
        }
        Optional<HubMenuModel.S2cMessage> decoded = HubProtocolClient.decodeS2c(bytes);
        if (decoded.isEmpty()) {
            LOG.debug("hub s2c rejected (len={})", bytes.length);
            return;
        }
        switch (decoded.get()) {
            case HubMenuModel.HelloAck ack -> {
                STATE.markServerSupported();
                helloRetriesRemaining = 0;
                LOG.debug("hub HELLO_ACK serverVersion={}", ack.serverVersion());
            }
            case HubMenuModel.OpenMenu open -> {
                STATE.applyOpenMenu(open.snapshot());
                String focusId = pendingSelectEntryId;
                long expiresAt = pendingSelectExpiresAtMs;
                clearPendingSelect();
                boolean focused =
                        focusId != null
                                && System.currentTimeMillis() <= expiresAt
                                && STATE.focusEntry(focusId);
                helloRetriesRemaining = 0;
                if (client != null && client.gui != null) {
                    if (client.gui.screen() instanceof HubMenuScreen screen) {
                        screen.onSnapshotUpdated();
                        if (focused) {
                            screen.focusCurrentSelectionOnNarrow();
                        }
                    } else {
                        client.mouseHandler.releaseMouse();
                        client.gui.setScreen(new HubMenuScreen(focused));
                    }
                }
            }
            case HubMenuModel.StateUpdate update -> {
                STATE.applyStateUpdate(update.dashboard());
                if (client != null && client.gui != null && client.gui.screen() instanceof HubMenuScreen screen) {
                    screen.onDashboardUpdated();
                }
            }
            case HubMenuModel.PanelViewMessage panel -> {
                if (STATE.applyPanelView(panel.view())
                        && client != null
                        && client.gui != null
                        && client.gui.screen() instanceof HubMenuScreen screen) {
                    screen.onPanelViewUpdated();
                }
            }
        }
    }

    public static boolean togglePinAndSave(String entryId) {
        boolean pinned = STATE.togglePin(entryId);
        if (pinFile != null) {
            try {
                HubPinStore.save(pinFile, STATE.pinnedIds(), STATE.isPinsCustomized());
            } catch (Exception ex) {
                LOG.warn("failed to save hub pins: {}", ex.toString());
            }
        }
        return pinned;
    }
}

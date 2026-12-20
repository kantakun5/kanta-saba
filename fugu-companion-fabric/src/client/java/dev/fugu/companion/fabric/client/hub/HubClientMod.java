package dev.fugu.companion.fabric.client.hub;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fugu.companion.client.navigation.MenuReturnCoordinator;
import dev.fugu.companion.fabric.client.FuguCompanionClient;
import dev.fugu.companion.fabric.hub.HubMenuModel;
import dev.fugu.companion.fabric.hub.HubMenuState;
import dev.fugu.companion.fabric.hub.HubPinStore;
import dev.fugu.companion.fabric.hub.HubProtocolClient;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Client lifecycle, keybinding, handshake retry, and screen coordinator for {@code /menu}. */
public final class HubClientMod {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-hub");
    public static final int DEFAULT_HUB_MENU_KEY = GLFW.GLFW_KEY_H;
    private static final int HELLO_MAX_RETRIES = 12;
    private static final int HELLO_RETRY_INTERVAL_TICKS = 10;
    private static final MenuReturnCoordinator RETURN_COORDINATOR = new MenuReturnCoordinator();

    private static final HubMenuState STATE = new HubMenuState();
    private static volatile boolean initialized;
    private static KeyMapping hubMenuKey;
    private static Path pinFile;
    private static int helloRetriesRemaining;
    private static int helloRetryTicks;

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

    /** Shared display-success-confirmed return coordinator (B-237). */
    public static MenuReturnCoordinator returnCoordinator() {
        return RETURN_COORDINATOR;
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
        RETURN_COORDINATOR.clearPending();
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
        RETURN_COORDINATOR.clearPending();
        STATE.resetOnDisconnect();
        if (client != null && client.gui != null && client.gui.screen() instanceof HubMenuScreen) {
            client.gui.setScreen(null);
        }
    }

    public static void onLevelChange(Minecraft client) {
        if (!initialized || client == null) {
            return;
        }
        RETURN_COORDINATOR.clearPending();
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
     * connection, raid-lock and debounce checks pass, so the {@code H} key cannot bypass a locked
     * screen. Falls back to the legacy command when the Hub channel is unavailable or cannot send.
     */
    public static boolean requestOpenMenuEntry(
            Minecraft client, String entryId, Runnable beforeSend) {
        boolean connected = client != null && client.player != null && client.player.connection != null;
        boolean activeScreenCanLeave =
                HubMenuReturnGuard.canLeaveForMenu(client != null && client.gui != null ? client.gui.screen() : null);
        return RETURN_COORDINATOR.tryDirectMenuOpen(
                System.currentTimeMillis(),
                connected,
                STATE.isServerSupported(),
                HubMenuReturnGuard.isRaidLocked(),
                activeScreenCanLeave,
                entryId,
                beforeSend,
                HubNetworking::sendOpenRequest,
                target -> sendFallbackCommand(client, target));
    }

    /**
     * Starts a display-success-confirmed return from {@code sourceScreen}: nothing is closed yet;
     * the source screen's confirmed-exit hook runs only when the matching {@code OPEN_MENU}
     * success arrives on the same connection/world generation and the screen can still leave.
     */
    public static MenuReturnCoordinator.BeginOutcome requestConfirmedMenuReturn(
            Minecraft client,
            Screen sourceScreen,
            String targetEntryId,
            BooleanSupplier canLeave,
            Runnable onConfirmedExit) {
        boolean connected = client != null && client.player != null && client.player.connection != null;
        boolean serverSupported = STATE.isServerSupported();
        boolean raidActive = HubMenuReturnGuard.isRaidLocked();
        long connGen = FuguCompanionClient.connectionGeneration();
        long worldGen = FuguCompanionClient.worldGeneration();
        BooleanSupplier combinedCanLeave =
                () -> HubMenuReturnGuard.canLeaveForMenu(sourceScreen) && (canLeave == null || canLeave.getAsBoolean());
        return RETURN_COORDINATOR.tryBeginReturn(
                System.currentTimeMillis(),
                connected,
                serverSupported,
                raidActive,
                connGen,
                worldGen,
                sourceScreen,
                targetEntryId,
                combinedCanLeave,
                onConfirmedExit,
                HubNetworking::sendOpenRequest);
    }

    /** Confirmed-return variant returning {@code true} only when the open request was sent. */
    public static boolean requestOpenMenuEntry(
            Minecraft client, Screen sourceScreen, String entryId, BooleanSupplier canLeave, Runnable onConfirmedExit) {
        return requestConfirmedMenuReturn(client, sourceScreen, entryId, canLeave, onConfirmedExit)
                == MenuReturnCoordinator.BeginOutcome.SENT;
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
                Screen activeScreen = (client != null && client.gui != null) ? client.gui.screen() : null;
                MenuReturnCoordinator.OpenMenuDecision decision =
                        RETURN_COORDINATOR.onOpenMenuArrived(
                                System.currentTimeMillis(),
                                HubMenuReturnGuard.isRaidLocked(),
                                FuguCompanionClient.connectionGeneration(),
                                FuguCompanionClient.worldGeneration(),
                                activeScreen,
                                HubMenuReturnGuard.canLeaveForMenu(activeScreen));
                if (decision.kind() == MenuReturnCoordinator.OpenMenuDecisionKind.IGNORE_STALE_OR_MISMATCH
                        || decision.kind() == MenuReturnCoordinator.OpenMenuDecisionKind.REJECT_ACTIVE_SCREEN_LOCKED) {
                    return;
                }
                if (decision.confirmedExitHook() != null) {
                    decision.confirmedExitHook().run();
                }
                STATE.applyOpenMenu(open.snapshot());
                String focusId = decision.focusEntryId();
                boolean focused = focusId != null && STATE.focusEntry(focusId);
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

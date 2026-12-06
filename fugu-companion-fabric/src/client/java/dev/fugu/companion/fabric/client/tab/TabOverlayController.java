package dev.fugu.companion.fabric.client.tab;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fugu.companion.client.tab.TabOverlayInput;
import dev.fugu.companion.client.tab.TabOverlayState;
import dev.fugu.companion.client.tab.TabResponseInbox;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Owns the TAB overlay's single ALLOW_GAME listener, the Alt-hold latch and the screen lifecycle.
 *
 * <p>Rules from HANDOFF §7 / B-135 §6.5:
 *
 * <ul>
 *   <li>the screen is opened with {@code client.gui.setScreen}, never {@code setScreenAndShow};
 *   <li>the listener is registered exactly once and never from render;
 *   <li>releaseAll on open/close/logout so no key stays latched;
 *   <li>window focus loss / disconnect closes the screen and drops pending requests.
 * </ul>
 */
public final class TabOverlayController {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static final TabResponseInbox INBOX = new TabResponseInbox();
    private static final TabOverlayState STATE = new TabOverlayState(INBOX);
    private static final TabOverlayInput INPUT = new TabOverlayInput();

    private static boolean registered;
    private static boolean listenerFailed;
    private static TabOverlayScreen screen;
    /** One-shot guard for the Esc that can trail an OS focus-loss while the overlay was open. */
    private static long suppressPauseUntil;

    private TabOverlayController() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        try {
            ClientReceiveMessageEvents.ALLOW_GAME.register(
                    TabOverlayController::onGameMessage);
            LOG.info(
                    "TAB overlay ready: ALLOW_GAME registered once, Alt hold {}ms, no new channel",
                    TabOverlayInput.HOLD_MS);
        } catch (Throwable t) {
            LOG.warn("TAB overlay listener registration failed: {}", t.getClass().getSimpleName());
        }
    }

    static TabOverlayState state() {
        return STATE;
    }

    /**
     * @return {@code false} hides the FGT1 line. Any failure returns {@code true} (fail-open) so a
     *     UI bug can never swallow normal chat.
     */
    private static boolean onGameMessage(Component message, boolean overlay) {
        try {
            if (message == null) {
                return true;
            }
            long now = System.currentTimeMillis();
            TabResponseInbox.Result result = INBOX.onGameMessage(message.getString(), overlay, now);
            if (!result.cancel()) {
                return true;
            }
            apply(result, now);
            return false;
        } catch (Throwable t) {
            if (!listenerFailed) {
                listenerFailed = true;
                LOG.warn("TAB overlay message gate failed: {}", t.getClass().getSimpleName());
            }
            return true;
        }
    }

    private static void apply(TabResponseInbox.Result result, long now) {
        if (result.applied()) {
            switch (result.kind()) {
                case DETAIL -> STATE.applyDetail(result.detail(), now);
                case TRADE -> STATE.applyTradeResult(result.result(), result.message(), now);
                case ERROR -> STATE.applyError(result.result(), result.message(), now);
                default -> {}
            }
            return;
        }
        if (result.reject() != null) {
            STATE.applyReject(result.reject(), now);
        }
    }

    public static void tick(Minecraft client) {
        try {
            long now = System.currentTimeMillis();
            if (client == null) {
                return;
            }
            if (client.getConnection() == null || client.player == null) {
                if (screen != null) {
                    closeScreen(client, now);
                }
                INPUT.reset();
                return;
            }
            // The OS may deliver the Esc that caused Alt+Esc only after focus returns. Close the
            // pause menu once when it trails a focus-loss close of this overlay.
            if (suppressPauseUntil > 0L) {
                if (now >= suppressPauseUntil) {
                    suppressPauseUntil = 0L;
                } else if (client.gui.screen() instanceof PauseScreen) {
                    client.gui.setScreen(null);
                    suppressPauseUntil = 0L;
                }
            }
            if (screen != null && client.gui.screen() != screen) {
                // Replaced by chat/inventory/disconnect: leave nothing behind.
                STATE.close(now);
                screen = null;
                INPUT.reset();
            }
            STATE.setPayCommandAvailable(hasCommand(client, "pay"));
            boolean ourOpen = screen != null && client.gui.screen() == screen;
            boolean otherOpen = client.gui.screen() != null && client.gui.screen() != screen;
            boolean altDown =
                    InputConstants.isKeyDown(client.getWindow(), GLFW.GLFW_KEY_LEFT_ALT);
            TabOverlayInput.Action action =
                    INPUT.update(altDown, ourOpen, otherOpen, client.isWindowActive(), now);
            if (action == TabOverlayInput.Action.OPEN) {
                openScreen(client, now);
            } else if (action == TabOverlayInput.Action.CLOSE) {
                // Typing modes (amount / offline search) must survive an Alt release, otherwise the
                // player could never type. Focus loss still closes immediately.
                boolean keepForTyping =
                        screen != null && screen.keepsOpenOnAltRelease();
                boolean focusLost = !client.isWindowActive();
                boolean wasOpen = screen != null;
                if (!keepForTyping || focusLost) {
                    if (wasOpen && focusLost) {
                        suppressPauseUntil = now + 1000L;
                    }
                    closeScreen(client, now);
                    INPUT.reset();
                }
            }
        } catch (Throwable t) {
            LOG.warn("TAB overlay tick failed: {}", t.getClass().getSimpleName());
            try {
                if (client != null && screen != null && client.gui.screen() == screen) {
                    client.gui.setScreen(null);
                }
            } catch (Throwable ignored) {
                // keep the client alive
            }
            screen = null;
            STATE.close(System.currentTimeMillis());
            INPUT.reset();
        }
    }

    public static void onDisconnect() {
        long now = System.currentTimeMillis();
        STATE.logout(now);
        INPUT.reset();
        screen = null;
        releaseKeys();
    }

    static void send(Minecraft client, TabOverlayState.Request request) {
        try {
            if (client == null || client.getConnection() == null || request == null) {
                return;
            }
            String target =
                    request.target() != null ? request.target().toString() : request.expectedName();
            if (target == null || target.isBlank()) {
                return;
            }
            String sub = request.kind() == TabOverlayState.Kind.TRADE ? "trade" : "detail";
            sendRaw(client, "fugu tab " + sub + " " + target + " " + request.nonce());
        } catch (Throwable t) {
            LOG.warn("TAB overlay command failed: {}", t.getClass().getSimpleName());
        }
    }

    /** Sends a command the same way chat would; used for the B-136 {@code /pay} entry. */
    static void sendRaw(Minecraft client, String commandWithoutSlash) {
        try {
            if (client == null
                    || client.getConnection() == null
                    || commandWithoutSlash == null
                    || commandWithoutSlash.isBlank()) {
                return;
            }
            client.getConnection().sendCommand(commandWithoutSlash);
        } catch (Throwable t) {
            LOG.warn("TAB overlay raw command failed: {}", t.getClass().getSimpleName());
        }
    }

    /**
     * Feature detect without a new channel: the server's Brigadier tree is what chat completion
     * uses. An old server (or a server without B-136) therefore keeps the pay entry disabled.
     */
    static boolean hasCommand(Minecraft client, String name) {
        try {
            if (client == null || client.getConnection() == null) {
                return false;
            }
            var dispatcher = client.getConnection().getCommands();
            if (dispatcher == null || dispatcher.getRoot() == null) {
                return false;
            }
            return dispatcher.getRoot().getChild(name) != null
                    || dispatcher.getRoot().getChild("fugu:" + name) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void openScreen(Minecraft client, long now) {
        try {
            STATE.open(client.player.getUUID(), now);
            TabOverlayScreen next = new TabOverlayScreen();
            screen = next;
            // Screens do not update KeyMappings; release everything so no key stays "down".
            releaseKeys();
            client.mouseHandler.releaseMouse();
            client.gui.setScreen(next);
            LOG.info("TAB overlay open");
        } catch (Throwable t) {
            LOG.warn("TAB overlay open failed: {}", t.getClass().getSimpleName());
            screen = null;
            STATE.close(now);
            INPUT.reset();
        }
    }

    private static void closeScreen(Minecraft client, long now) {
        try {
            if (screen != null && client.gui.screen() == screen) {
                client.gui.setScreen(null);
            } else {
                STATE.close(now);
            }
        } catch (Throwable t) {
            LOG.warn("TAB overlay close failed: {}", t.getClass().getSimpleName());
            STATE.close(now);
        }
        screen = null;
        releaseKeys();
    }

    private static void releaseKeys() {
        try {
            KeyMapping.releaseAll();
        } catch (Throwable t) {
            LOG.debug("releaseAll failed: {}", t.getClass().getSimpleName());
        }
    }
}

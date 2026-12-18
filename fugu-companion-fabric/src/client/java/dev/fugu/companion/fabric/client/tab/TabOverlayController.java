package dev.fugu.companion.fabric.client.tab;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fugu.companion.client.tab.TabOverlayInput;
import dev.fugu.companion.client.tab.TabOverlayState;
import dev.fugu.companion.client.tab.TabResponseInbox;
import dev.fugu.companion.client.tab.TabWireParse;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Owns the TAB overlay's dedicated {@link TabNetworking} packet gate, the Alt-hold latch, and the
 * screen lifecycle.
 *
 * <ul>
 *   <li>the screen is opened with {@code client.gui.setScreen}, never {@code setScreenAndShow};
 *   <li>all S2C/C2S traffic flows over {@code fugu:tab_s2c} / {@code fugu:tab_c2s} (no chat
 *       interception);
 *   <li>{@code KeyMapping.releaseAll()} on open/close/logout so no key stays latched;
 *   <li>window focus loss / Alt+Tab / disconnect closes the screen and cancels pending requests.
 * </ul>
 */
public final class TabOverlayController {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static final TabResponseInbox INBOX = new TabResponseInbox();
    private static final TabOverlayState STATE = new TabOverlayState(INBOX);
    private static final TabOverlayInput INPUT = new TabOverlayInput();

    /**
     * Phase 1 (B-215R): {@code /pay} does not exist yet, so the TAB pay entry stays disabled and
     * {@code FGT1|pay} is never sent. Phase 2 flips this when the server-side pay flow lands.
     * (Non-constant on purpose: the pay send body below stays compilable while disabled.)
     */
    private static boolean payUiEnabled = false;

    private static boolean registered;
    private static boolean packetErrorLogged;
    private static boolean overlayPinnedByHarness;
    private static TabOverlayScreen screen;
    /** One-shot guard for the Esc that can trail an OS focus-loss while the overlay was open. */
    private static long suppressPauseUntil;

    private TabOverlayController() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        LOG.info(
                "TAB overlay ready: dedicated channel fugu:tab_s2c/tab_c2s, Alt hold {}ms",
                TabOverlayInput.HOLD_MS);
    }

    public static TabOverlayState state() {
        return STATE;
    }

    /** Handles one validated UTF-8 line received on {@code fugu:tab_s2c} on the client thread. */
    public static void onTabPacket(String line) {
        try {
            if (line == null || line.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            TabResponseInbox.Result result = INBOX.onPacket(line, now);
            apply(result, now);
        } catch (Throwable t) {
            if (!packetErrorLogged) {
                packetErrorLogged = true;
                LOG.warn("TAB overlay packet handling failed: {}", t.getClass().getSimpleName());
            }
        }
    }

    private static void apply(TabResponseInbox.Result result, long now) {
        if (result.applied()) {
            switch (result.kind()) {
                case DETAIL -> STATE.applyDetail(result.detail(), now);
                case TRADE -> STATE.applyTradeResult(result.result(), result.message(), now);
                case PAY -> STATE.applyPayResult(result.result(), result.message(), now);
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
                overlayPinnedByHarness = false;
                STATE.close(now);
                screen = null;
                INPUT.reset();
            }
            // Phase 1 (B-215R): /pay is unavailable, so the pay entry never enables.
            STATE.setPayCommandAvailable(false);
            boolean ourOpen = screen != null && client.gui.screen() == screen;
            boolean otherOpen = client.gui.screen() != null && client.gui.screen() != screen;
            boolean altDown =
                    overlayPinnedByHarness
                            || InputConstants.isKeyDown(client.getWindow(), GLFW.GLFW_KEY_LEFT_ALT);
            boolean windowActive = overlayPinnedByHarness || client.isWindowActive();
            TabOverlayInput.Action action =
                    INPUT.update(altDown, ourOpen, otherOpen, windowActive, now);
            if (action == TabOverlayInput.Action.OPEN) {
                openScreen(client, now);
            } else if (action == TabOverlayInput.Action.CLOSE) {
                // Typing modes (amount / offline search) must survive an Alt release, otherwise the
                // player could never type. Focus loss still closes immediately.
                boolean keepForTyping =
                        screen != null && screen.keepsOpenOnAltRelease();
                boolean focusLost = !windowActive;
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
            overlayPinnedByHarness = false;
            screen = null;
            STATE.close(System.currentTimeMillis());
            INPUT.reset();
        }
    }

    public static void onDisconnect() {
        long now = System.currentTimeMillis();
        overlayPinnedByHarness = false;
        STATE.logout(now);
        INPUT.reset();
        screen = null;
        releaseKeys();
    }

    /** Opens the TAB overlay screen directly (used by clientBot UI verification scenarios). */
    public static TabOverlayScreen openOverlayForBot(Minecraft client) {
        if (client == null || client.player == null || client.getConnection() == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        overlayPinnedByHarness = true;
        // Phase 1 (B-215R): /pay is unavailable, so the pay entry never enables.
        STATE.setPayCommandAvailable(false);
        openScreen(client, now);
        return screen;
    }

    /** Closes the TAB overlay screen cleanly (used by clientBot UI verification scenarios). */
    public static void closeOverlayForBot(Minecraft client) {
        overlayPinnedByHarness = false;
        if (client == null) {
            return;
        }
        closeScreen(client, System.currentTimeMillis());
        INPUT.reset();
    }

    /** @return true only when the request line was handed to the dedicated C2S channel. */
    static boolean send(Minecraft client, TabOverlayState.Request request) {
        try {
            if (client == null || client.getConnection() == null || request == null) {
                return false;
            }
            String line;
            if (request.kind() == TabOverlayState.Kind.TRADE) {
                if (request.target() == null) {
                    return false;
                }
                line = TabWireParse.encodeTradeRequest(request.nonce(), request.target());
            } else {
                String target =
                        request.target() != null
                                ? request.target().toString()
                                : request.expectedName();
                if (target == null || target.isBlank()) {
                    return false;
                }
                line = TabWireParse.encodeDetailRequest(request.nonce(), target);
            }
            return TabNetworking.sendRequest(line);
        } catch (Throwable t) {
            LOG.warn("TAB overlay request failed: {}", t.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Drops the outstanding inbox nonce (e.g. a trade request whose C2S send just failed), so no
     * stale pending entry blocks the next request. The screen clears the matching in-flight state
     * via {@link TabOverlayState#applyTradeResult} (mirroring pay's {@code failPaySend}).
     */
    static void discardOutstandingRequest() {
        INBOX.cancelPending(System.currentTimeMillis());
    }

    /** Sends a dedicated-channel {@code FGT1|pay|<nonce>|<uuid>|<amount>} request. */
    static boolean sendPay(Minecraft client, TabOverlayState.PayRequest request) {
        // Phase 1 (B-215R): /pay does not exist yet; never send FGT1|pay.
        if (!payUiEnabled) {
            return false;
        }
        try {
            if (client == null || client.getConnection() == null || request == null) {
                return false;
            }
            if (!TabNetworking.canSend()) {
                return false;
            }
            String line =
                    TabWireParse.encodePayRequest(
                            request.nonce(), request.target(), request.amount());
            return TabNetworking.sendRequest(line);
        } catch (Throwable t) {
            LOG.warn("TAB overlay pay request failed: {}", t.getClass().getSimpleName());
            return false;
        }
    }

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
        overlayPinnedByHarness = false;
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

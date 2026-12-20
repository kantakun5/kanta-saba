package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-296 L3: ticker registration is idempotent, and the state-advance wiring moved out of
 * rendering (money tick + combat advance live in the ticker; MapNav arrival lives in
 * {@code MapClientMod.onClientTick}). Source-level checks follow the repo contract-test
 * pattern because live tick/render needs a game instance.
 */
class FuguHudStateTickerTest {

    private static String readClientSource(String relative) {
        Path moduleRelative = Path.of("src/client/java/" + relative);
        Path path = Files.exists(moduleRelative)
                ? moduleRelative
                : Path.of("fugu-companion-fabric/src/client/java/" + relative);
        assertTrue(Files.exists(path), "client source missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }

    @Test
    void registerIsIdempotent() {
        FuguHudStateTicker.register();
        assertTrue(FuguHudStateTicker.isRegisteredForTest());
        assertDoesNotThrow(FuguHudStateTicker::register);
        assertTrue(FuguHudStateTicker.isRegisteredForTest());
    }

    @Test
    void nullClientTickIsNoOp() {
        assertDoesNotThrow(() -> FuguHudStateTicker.onEndClientTick(null));
    }

    @Test
    void moneyAndCombatStateAdvanceFromTickerNotRendering() {
        String ticker =
                readClientSource("dev/fugu/companion/fabric/client/FuguHudStateTicker.java");
        assertTrue(ticker.contains("CompanionHudState.get().tick()"), "ticker advances money expiry");
        assertTrue(ticker.contains("CombatHudOverlay.advanceLiveState(client)"), "ticker advances combat");
        assertTrue(ticker.contains("ClientTickEvents.END_CLIENT_TICK.register"), "END_CLIENT_TICK wiring");

        String money = readClientSource("dev/fugu/companion/fabric/client/MoneyHudOverlay.java");
        assertFalse(money.contains("hud.tick()"), "rendering must not advance money state");
        assertTrue(money.contains("FuguHudGate.allowLiveHud"), "money entrance is gated");
    }

    @Test
    void mapNavArrivalRunsFromClientTickNotRendering() {
        String mod = readClientSource("dev/fugu/companion/fabric/client/map/MapClientMod.java");
        assertTrue(
                mod.contains("MapNavHudOverlay.advanceArrival(mc, state, guidance)"),
                "arrival advance is wired into onClientTick");
        String nav = readClientSource("dev/fugu/companion/fabric/client/map/MapNavHudOverlay.java");
        assertFalse(nav.contains("handleArrival"), "render-side arrival handling must be gone");
        assertTrue(nav.contains("static void advanceArrival("), "tick-side advance entry exists");
    }
}

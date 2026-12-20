package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;

/**
 * B-296: advances live HUD state on the client tick instead of during rendering, so screen /
 * F1 / cut-in suppression never freezes expiries (money delta flush, combat cooldown
 * transitions). {@code END_CLIENT_TICK} nominally runs at 20 Hz (~50 ms); that interval is
 * only a guide — every consumer keeps absolute wall-clock deadlines, so a delayed tick never
 * replays stale deltas or sounds on return.
 *
 * <p>{@link #register()} is idempotent. {@code FuguCompanionClient} (L4) calls it once.
 * MapNav arrival handling deliberately does not live here: it runs from
 * {@code MapClientMod.onClientTick}.
 */
public final class FuguHudStateTicker {
    private static volatile boolean registered;

    private FuguHudStateTicker() {}

    public static void register() {
        synchronized (FuguHudStateTicker.class) {
            if (registered) {
                return;
            }
            registered = true;
        }
        ClientTickEvents.END_CLIENT_TICK.register(FuguHudStateTicker::onEndClientTick);
    }

    public static boolean isRegisteredForTest() {
        return registered;
    }

    static void onEndClientTick(Minecraft client) {
        if (client == null) {
            return;
        }
        CompanionHudState.get().tick();
        CombatHudOverlay.advanceLiveState(client);
    }
}

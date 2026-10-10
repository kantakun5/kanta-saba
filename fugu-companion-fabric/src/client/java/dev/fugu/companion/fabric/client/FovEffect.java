package dev.fugu.companion.fabric.client;

import dev.fugu.companion.protocol.FovDegrees;
import dev.fugu.companion.protocol.FovPlayback;
import dev.fugu.companion.protocol.FovS2C;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;

/** Applies a received FOV signal. Opt-out still receives the packet and does not change the view. */
public final class FovEffect {
    private static final FovPlayback PLAYBACK = new FovPlayback();

    private FovEffect() {}

    public static void onBytes(byte[] data) {
        Minecraft client = Minecraft.getInstance();
        FovClientSettings.ensureLoaded(gameDir(client));
        FovS2C message = FovS2C.decode(data);
        PLAYBACK.accept(message, tick(client), FovClientSettings.fovEffect(), FovClientSettings.reduceMotion());
    }

    public static void clear() {
        PLAYBACK.clear();
    }

    public static float scaleDegrees(float baseDegrees, float partialTick) {
        Minecraft client = Minecraft.getInstance();
        FovClientSettings.ensureLoaded(gameDir(client));
        double multiplier =
                PLAYBACK.multiplierAt(
                        tick(client) + partialTick,
                        FovClientSettings.fovEffect(),
                        FovClientSettings.reduceMotion());
        return FovDegrees.scale(baseDegrees, multiplier);
    }

    private static double tick(Minecraft client) {
        if (client.player == null) {
            return 0;
        }
        return client.player.tickCount;
    }

    private static Path gameDir(Minecraft client) {
        if (client.gameDirectory == null) {
            return null;
        }
        return client.gameDirectory.toPath();
    }
}

package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.update.AutoJoinMarker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One-shot fallback: after a failed direct relaunch the helper leaves an autojoin
 * marker; on the next title screen this connects once and deletes the marker.
 * A valid marker is only acted on after its deletion is confirmed; when deletion
 * fails the attempt stays pending so a later tick can retry.
 */
final class ClientAutoJoin {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static boolean attempted;

    private ClientAutoJoin() {}

    static void tick(Minecraft client) {
        if (client == null || attempted) {
            return;
        }
        try {
            if (client.getCurrentServer() != null) {
                attempted = true;
                deleteMarkerQuietly(client);
                return;
            }
            Screen screen = client.gui == null ? null : client.gui.screen();
            if (!(screen instanceof TitleScreen title)) {
                return;
            }
            if (client.gameDirectory == null) {
                attempted = true;
                return;
            }
            Path markerFile = AutoJoinMarker.pathFor(client.gameDirectory.toPath());
            Optional<AutoJoinMarker.Marker> marker =
                    AutoJoinMarker.read(markerFile, System.currentTimeMillis());
            if (marker.isEmpty()) {
                // Absent, broken or expired: clean up and finish either way once the
                // file is gone; keep retrying while a broken file cannot be removed.
                if (AutoJoinMarker.delete(markerFile) || !Files.exists(markerFile)) {
                    attempted = true;
                }
                return;
            }
            AutoJoinMarker.Marker valid = marker.get();
            if (!AutoJoinMarker.delete(markerFile)) {
                // Deletion unconfirmed: do not connect, retry on a later tick.
                return;
            }
            attempted = true;
            try {
                ConnectScreen.startConnecting(
                        title,
                        client,
                        ServerAddress.parseString(valid.server()),
                        new ServerData(valid.name(), valid.server(), ServerData.Type.OTHER),
                        false,
                        null);
            } catch (Throwable t) {
                LOG.warn("autojoin connect failed: {}", t.getClass().getSimpleName());
            }
        } catch (Throwable t) {
            LOG.debug("autojoin tick skipped: {}", t.getClass().getSimpleName());
        }
    }

    private static void deleteMarkerQuietly(Minecraft client) {
        try {
            if (client.gameDirectory != null) {
                AutoJoinMarker.delete(AutoJoinMarker.pathFor(client.gameDirectory.toPath()));
            }
        } catch (Throwable ignored) {
            // best effort
        }
    }
}

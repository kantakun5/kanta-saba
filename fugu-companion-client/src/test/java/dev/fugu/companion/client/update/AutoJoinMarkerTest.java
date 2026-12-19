package dev.fugu.companion.client.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AutoJoinMarkerTest {
    private static final long NOW = 1_700_000_000_000L;

    @Test
    void roundTripThroughProperties() {
        var marker = AutoJoinMarker.create("play.example.com:25565", "Fugu", NOW);
        assertEquals(NOW + AutoJoinMarker.TTL_MS, marker.expiresAtEpochMs());
        var parsed = AutoJoinMarker.fromProperties(AutoJoinMarker.toProperties(marker), NOW + 1000);
        assertTrue(parsed.isPresent());
        assertEquals(marker, parsed.get());
    }

    @Test
    void roundTripThroughTextAndFile(@TempDir Path dir) throws Exception {
        long realNow = System.currentTimeMillis();
        var marker = AutoJoinMarker.create("atoms-buy.tun.ply.gg", "", realNow);
        assertEquals("atoms-buy.tun.ply.gg", marker.name());
        var fromText =
                AutoJoinMarker.parse(
                        "server=atoms-buy.tun.ply.gg\nname=atoms-buy.tun.ply.gg\nexpiresAtEpochMs="
                                + marker.expiresAtEpochMs()
                                + "\n",
                        realNow);
        assertTrue(fromText.isPresent());

        Path file = dir.resolve("autojoin.properties");
        AutoJoinMarker.write(file, marker);
        assertTrue(Files.isRegularFile(file));
        var read = AutoJoinMarker.read(file, realNow + 60_000);
        assertTrue(read.isPresent());
        assertEquals(marker, read.get());
        assertTrue(AutoJoinMarker.delete(file));
        assertFalse(Files.exists(file));
        assertTrue(AutoJoinMarker.read(file, realNow).isEmpty());
    }

    @Test
    void writeValidatesAndReplacesAtomically(@TempDir Path dir) throws Exception {
        long realNow = System.currentTimeMillis();
        Path file = dir.resolve("autojoin.properties");
        var expired = new AutoJoinMarker.Marker("example.com", "Ex", realNow - 1000);
        assertThrows(IOException.class, () -> AutoJoinMarker.write(file, expired));
        var badServer =
                new AutoJoinMarker.Marker("bad host", "Ex", realNow + 60_000);
        assertThrows(IOException.class, () -> AutoJoinMarker.write(file, badServer));
        var farFuture =
                new AutoJoinMarker.Marker("example.com", "Ex", realNow + 60 * 60_000L);
        assertThrows(IOException.class, () -> AutoJoinMarker.write(file, farFuture));
        assertFalse(Files.exists(file));

        var first = AutoJoinMarker.create("example.com", "One", realNow);
        AutoJoinMarker.write(file, first);
        var second = AutoJoinMarker.create("other.example.com", "Two", realNow);
        AutoJoinMarker.write(file, second);
        var read = AutoJoinMarker.read(file, realNow);
        assertTrue(read.isPresent());
        assertEquals(second, read.get());
        try (var stream = Files.list(dir)) {
            assertEquals(0, stream.filter(p -> p.getFileName().toString().contains(".tmp")).count());
        }
    }

    @Test
    void expiredAndBoundaryMarkersAreInvalid() {
        var marker = AutoJoinMarker.create("example.com", "Ex", NOW);
        assertTrue(marker.isValidAt(NOW));
        assertTrue(marker.isValidAt(marker.expiresAtEpochMs() - 1));
        assertFalse(marker.isValidAt(marker.expiresAtEpochMs()));
        assertFalse(marker.isValidAt(marker.expiresAtEpochMs() + 1));
        assertTrue(marker.isExpiredAt(marker.expiresAtEpochMs()));
        assertTrue(AutoJoinMarker.fromProperties(AutoJoinMarker.toProperties(marker), NOW + 11 * 60_000L).isEmpty());
    }

    @Test
    void farFutureExpiryBeyondFifteenMinutesIsRejected() {
        var props = new Properties();
        props.setProperty("server", "example.com");
        props.setProperty("name", "Ex");
        props.setProperty("expiresAtEpochMs", Long.toString(NOW + AutoJoinMarker.MAX_FUTURE_MS + 1));
        assertTrue(AutoJoinMarker.fromProperties(props, NOW).isEmpty());
        props.setProperty("expiresAtEpochMs", Long.toString(NOW + AutoJoinMarker.MAX_FUTURE_MS));
        assertTrue(AutoJoinMarker.fromProperties(props, NOW).isPresent());
        props.setProperty("expiresAtEpochMs", Long.toString(NOW));
        assertTrue(AutoJoinMarker.fromProperties(props, NOW).isEmpty());
    }

    @Test
    void brokenMarkersAreInvalid() {
        assertTrue(AutoJoinMarker.parse("", NOW).isEmpty());
        assertTrue(AutoJoinMarker.parse(null, NOW).isEmpty());
        assertTrue(AutoJoinMarker.parse("server=\nexpiresAtEpochMs=" + (NOW + 1000), NOW).isEmpty());
        assertTrue(AutoJoinMarker.parse("server=example.com\nexpiresAtEpochMs=soon", NOW).isEmpty());
        assertTrue(AutoJoinMarker.parse("garbage line without equals\n\\\\u", NOW).isEmpty());
        assertTrue(AutoJoinMarker.fromProperties(new Properties(), NOW).isEmpty());
    }

    @Test
    void serverValidationRejectsWhitespaceControlsAndOverlength() {
        assertTrue(AutoJoinMarker.isValidServer("play.example.com:25565"));
        assertFalse(AutoJoinMarker.isValidServer(""));
        assertFalse(AutoJoinMarker.isValidServer("  "));
        assertFalse(AutoJoinMarker.isValidServer("exa mple.com"));
        assertFalse(AutoJoinMarker.isValidServer("example.com\n"));
        assertFalse(AutoJoinMarker.isValidServer("a".repeat(256)));
        assertTrue(AutoJoinMarker.isValidServer("a".repeat(255)));
        var props = new Properties();
        props.setProperty("server", "bad host");
        props.setProperty("expiresAtEpochMs", Long.toString(NOW + 1000));
        assertTrue(AutoJoinMarker.fromProperties(props, NOW).isEmpty());
    }
}

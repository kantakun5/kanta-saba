package dev.fugu.jukebox.cmd;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.service.PlaybackSession;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JukeboxCommandHeadbangTest {

    private static final class FakeDeps implements JukeboxCommand.HeadbangDeps {
        PlayerJukeboxSettings settings;
        int updateCalls;
        int syncCalls;
        JukeboxConfig config;
        Optional<PlaybackSession> session = Optional.empty();
        JukeboxCommand.HeadbangBeatView beat;

        @Override
        public PlayerJukeboxSettings settings(UUID playerId) {
            return settings;
        }

        @Override
        public void updateSettings(UUID playerId, PlayerJukeboxSettings updated) {
            updateCalls++;
            settings = updated;
        }

        @Override
        public void sendSettingsSync(Player player) {
            syncCalls++;
        }

        @Override
        public JukeboxConfig config() {
            return config;
        }

        @Override
        public Optional<PlaybackSession> findByOwner(UUID ownerId) {
            return session;
        }

        @Override
        public JukeboxCommand.HeadbangBeatView latestBeat(String sessionId) {
            return beat;
        }
    }

    private static JukeboxCommand newCommand() {
        return new JukeboxCommand(null, () -> List.of(), () -> List.of());
    }

    private static PlayerJukeboxSettings settings(boolean headbangEnabled) {
        return new PlayerJukeboxSettings(1.0, 0.7, 3L, PlayerEqState.initial(), headbangEnabled, true);
    }

    private static JukeboxConfig masterConfig(Path dir, Map<String, Boolean> groups) {
        return new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe",
                "opus", 192, false,
                1800, 50, 2, 16, 3,
                180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                "test-secret-0123456789", false, true, false,
                "deploy-test", dir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, true,
                false, true, 0.5, 120, groups
        );
    }

    private static PlaybackSession session(UUID owner, boolean paused, PlaybackSession.Mode mode, String title) {
        TrackMeta track = mode == PlaybackSession.Mode.VANILLA_DISC
                ? null
                : new TrackMeta("trk_1", "a".repeat(64), "", title, "Artist", 180_000L, "yt:1", "opus", "", 1000L);
        return new PlaybackSession(
                "ses_1", UUID.randomUUID(), owner, "Tester", mode,
                UUID.randomUUID(), "minecraft:overworld", "world", 0.5, 64.5, 0.5, 48.0,
                track, "", List.of(), 0,
                mode == PlaybackSession.Mode.VANILLA_DISC ? "minecraft:music_disc.pigstep" : "",
                mode == PlaybackSession.Mode.VANILLA_DISC ? title : "",
                1L, 1_000_000L, 0L, paused,
                DefaultEqProfiles.FLAT, 1L
        );
    }

    private static Player stubPlayer(UUID id, List<String> messages) {
        return (Player) Proxy.newProxyInstance(
                JukeboxCommandHeadbangTest.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> "Tester";
                    case "hasPermission" -> true;
                    case "isOp" -> false;
                    case "sendMessage" -> {
                        if (args != null && args.length > 0 && args[0] instanceof Component c) {
                            messages.add(PlainTextComponentSerializer.plainText().serialize(c));
                        }
                        yield null;
                    }
                    default -> defaultReturn(method.getReturnType());
                }
        );
    }

    private static CommandSender stubSender() {
        return (CommandSender) Proxy.newProxyInstance(
                JukeboxCommandHeadbangTest.class.getClassLoader(),
                new Class<?>[]{CommandSender.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> false;
                    case "isOp" -> false;
                    default -> defaultReturn(method.getReturnType());
                }
        );
    }

    private static Object defaultReturn(Class<?> rt) {
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == double.class) return 0.0;
        if (rt == float.class) return 0.0f;
        return null;
    }

    @Test
    void formatStatusShowsAllSixItems() {
        List<String> lines = JukeboxCommand.formatHeadbangStatus(
                true, 24.0, 32, 64,
                true, false,
                Map.of("quad", true, "slime", false),
                0.62, 90,
                true, "Blue Bird", 120.0f, true
        );
        assertEquals(6, lines.size());
        assertTrue(lines.get(0).contains("モブヘドバン: ON"), lines.get(0));
        assertTrue(lines.get(1).contains("24.0"), lines.get(1));
        assertTrue(lines.get(1).contains("32"), lines.get(1));
        assertTrue(lines.get(1).contains("64"), lines.get(1));
        assertTrue(lines.get(2).contains("テイム済みペット参加: 許可"), lines.get(2));
        assertTrue(lines.get(2).contains("名前付き村人・行商人参加: 不可"), lines.get(2));
        assertTrue(lines.get(2).contains("許可設定でも除外"), lines.get(2));
        assertTrue(lines.get(3).contains("四足=ON"), lines.get(3));
        assertTrue(lines.get(3).contains("スライム=OFF"), lines.get(3));
        assertTrue(lines.get(3).contains("その他=ON"), lines.get(3));
        assertTrue(lines.get(4).contains("0.62"), lines.get(4));
        assertTrue(lines.get(4).contains("90ms"), lines.get(4));
        assertEquals("再生中: Blue Bird / BPM 120 / 盛り上がり: ON", lines.get(5));
    }

    @Test
    void formatStatusOmitsPlayingItemWhenNotPlaying() {
        List<String> lines = JukeboxCommand.formatHeadbangStatus(
                false, 24.0, 32, 64,
                false, false,
                Map.of(),
                0.5, 120,
                false, "Ignored", 128.5f, true
        );
        assertEquals(5, lines.size());
        assertTrue(lines.get(0).contains("モブヘドバン: OFF"), lines.get(0));
        assertTrue(lines.stream().noneMatch(l -> l.contains("再生中")), lines.toString());
    }

    @Test
    void formatStatusFormatsFractionalBpmAndHypeOff() {
        List<String> lines = JukeboxCommand.formatHeadbangStatus(
                true, 24.0, 32, 64,
                true, true,
                null,
                0.62, 90,
                true, "Song", 128.5f, false
        );
        assertEquals(6, lines.size());
        assertEquals("再生中: Song / BPM 128.5 / 盛り上がり: OFF", lines.get(5));
        assertTrue(lines.get(3).contains("四足=ON"), lines.get(3));
    }

    @Test
    void resolveHeadbangActionCoversToggleOnOffStatusUsageAndExtraArgs() {
        assertEquals(JukeboxCommand.HeadbangAction.TOGGLE,
                JukeboxCommand.resolveHeadbangAction(new String[]{"headbang"}));
        assertEquals(JukeboxCommand.HeadbangAction.TOGGLE,
                JukeboxCommand.resolveHeadbangAction(null));
        assertEquals(JukeboxCommand.HeadbangAction.ON,
                JukeboxCommand.resolveHeadbangAction(new String[]{"headbang", "on"}));
        assertEquals(JukeboxCommand.HeadbangAction.ON,
                JukeboxCommand.resolveHeadbangAction(new String[]{"headbang", "TRUE"}));
        assertEquals(JukeboxCommand.HeadbangAction.ON,
                JukeboxCommand.resolveHeadbangAction(new String[]{"headbang", "on", "extra"}));
        assertEquals(JukeboxCommand.HeadbangAction.OFF,
                JukeboxCommand.resolveHeadbangAction(new String[]{"hb", "off"}));
        assertEquals(JukeboxCommand.HeadbangAction.OFF,
                JukeboxCommand.resolveHeadbangAction(new String[]{"headbang", "False"}));
        assertEquals(JukeboxCommand.HeadbangAction.STATUS,
                JukeboxCommand.resolveHeadbangAction(new String[]{"headbang", "status"}));
        assertEquals(JukeboxCommand.HeadbangAction.STATUS,
                JukeboxCommand.resolveHeadbangAction(new String[]{"hb", "STATUS", "extra"}));
        assertEquals(JukeboxCommand.HeadbangAction.USAGE,
                JukeboxCommand.resolveHeadbangAction(new String[]{"headbang", "banana"}));
    }

    @Test
    void statusIsReadOnlyAndShowsOwnConfigValues(@TempDir Path dir) {
        FakeDeps deps = new FakeDeps();
        deps.settings = settings(true);
        deps.config = masterConfig(dir, Map.of("quad", false, "slime", true));
        List<String> messages = new ArrayList<>();
        Player player = stubPlayer(UUID.randomUUID(), messages);

        boolean handled = newCommand().handleHeadbang(player, new String[]{"headbang", "status"}, deps);

        assertTrue(handled);
        assertEquals(0, deps.updateCalls, "status must not call updateSettings");
        assertEquals(0, deps.syncCalls, "status must not call sendSettingsSync");
        assertTrue(deps.settings.mobHeadbangEnabled());
        assertEquals(5, messages.size());
        String joined = String.join("\n", messages);
        assertTrue(joined.contains("モブヘドバン: ON"), joined);
        assertTrue(joined.contains("テイム済みペット参加: 不可"), joined);
        assertTrue(joined.contains("名前付き村人・行商人参加: 許可"), joined);
        assertTrue(joined.contains("四足=OFF"), joined);
        assertTrue(joined.contains("0.5"), joined);
        assertTrue(joined.contains("120ms"), joined);
        assertFalse(joined.contains("再生中"), joined);
    }

    @Test
    void statusOmitsPlayingItemWhenPausedOrBeatMissingOrDisabled(@TempDir Path dir) {
        UUID owner = UUID.randomUUID();

        // paused session: even a cached beat must not produce the playing item.
        FakeDeps paused = new FakeDeps();
        paused.settings = settings(true);
        paused.config = masterConfig(dir, null);
        paused.session = Optional.of(session(owner, true, PlaybackSession.Mode.PLACED, "Blue Bird"));
        paused.beat = new JukeboxCommand.HeadbangBeatView(120.0f, true);
        List<String> pausedMessages = new ArrayList<>();
        newCommand().handleHeadbang(stubPlayer(owner, pausedMessages), new String[]{"headbang", "status"}, paused);
        assertEquals(0, paused.updateCalls);
        assertEquals(0, paused.syncCalls);
        assertEquals(5, pausedMessages.size());
        assertFalse(String.join("\n", pausedMessages).contains("再生中"));

        // null beat (session just started / cache not populated): omit the playing item.
        FakeDeps noBeat = new FakeDeps();
        noBeat.settings = settings(true);
        noBeat.config = masterConfig(dir, null);
        noBeat.session = Optional.of(session(owner, false, PlaybackSession.Mode.PLACED, "Blue Bird"));
        noBeat.beat = null;
        List<String> noBeatMessages = new ArrayList<>();
        newCommand().handleHeadbang(stubPlayer(owner, noBeatMessages), new String[]{"headbang", "status"}, noBeat);
        assertEquals(5, noBeatMessages.size());
        assertFalse(String.join("\n", noBeatMessages).contains("再生中"));

        // headbang setting OFF: omit the playing item even if a beat exists.
        FakeDeps disabled = new FakeDeps();
        disabled.settings = settings(false);
        disabled.config = masterConfig(dir, null);
        disabled.session = Optional.of(session(owner, false, PlaybackSession.Mode.PLACED, "Blue Bird"));
        disabled.beat = new JukeboxCommand.HeadbangBeatView(120.0f, true);
        List<String> disabledMessages = new ArrayList<>();
        newCommand().handleHeadbang(stubPlayer(owner, disabledMessages), new String[]{"headbang", "status"}, disabled);
        assertEquals(5, disabledMessages.size());
        assertTrue(disabledMessages.get(0).contains("モブヘドバン: OFF"));
        assertFalse(String.join("\n", disabledMessages).contains("再生中"));
    }

    @Test
    void statusShowsOwnPlayingSessionIncludingVanillaDiscFallback(@TempDir Path dir) {
        UUID owner = UUID.randomUUID();

        FakeDeps placed = new FakeDeps();
        placed.settings = settings(true);
        placed.config = masterConfig(dir, null);
        placed.session = Optional.of(session(owner, false, PlaybackSession.Mode.PLACED, "Blue Bird"));
        placed.beat = new JukeboxCommand.HeadbangBeatView(120.0f, true);
        List<String> placedMessages = new ArrayList<>();
        newCommand().handleHeadbang(stubPlayer(owner, placedMessages), new String[]{"headbang", "STATUS"}, placed);
        assertEquals(6, placedMessages.size());
        assertTrue(placedMessages.get(5).contains("再生中: Blue Bird / BPM 120 / 盛り上がり: ON"), placedMessages.toString());
        assertEquals(0, placed.updateCalls);
        assertEquals(0, placed.syncCalls);

        FakeDeps disc = new FakeDeps();
        disc.settings = settings(true);
        disc.config = masterConfig(dir, null);
        disc.session = Optional.of(session(owner, false, PlaybackSession.Mode.VANILLA_DISC, "Pigstep"));
        disc.beat = new JukeboxCommand.HeadbangBeatView(120.0f, false);
        List<String> discMessages = new ArrayList<>();
        newCommand().handleHeadbang(stubPlayer(owner, discMessages), new String[]{"headbang", "status"}, disc);
        assertEquals(6, discMessages.size());
        assertTrue(discMessages.get(5).contains("再生中: Pigstep / BPM 120 / 盛り上がり: OFF"), discMessages.toString());
    }

    @Test
    void unknownHeadbangArgumentShowsUsageWithoutChangingSettings(@TempDir Path dir) {
        FakeDeps deps = new FakeDeps();
        deps.settings = settings(true);
        deps.config = masterConfig(dir, null);
        List<String> messages = new ArrayList<>();
        Player player = stubPlayer(UUID.randomUUID(), messages);

        boolean handled = newCommand().handleHeadbang(player, new String[]{"headbang", "banana"}, deps);

        assertTrue(handled);
        assertEquals(0, deps.updateCalls, "unknown arg must not call updateSettings");
        assertEquals(0, deps.syncCalls, "unknown arg must not call sendSettingsSync");
        assertTrue(deps.settings.mobHeadbangEnabled(), "unknown arg must not turn headbang OFF");
        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains("/jb headbang [on|off|status]"), messages.toString());
    }

    @Test
    void onOffTrueFalseToggleAndExtraArgRegression() {
        assertHeadbangTransition(false, new String[]{"headbang", "on"}, true);
        assertHeadbangTransition(true, new String[]{"headbang", "OFF"}, false);
        assertHeadbangTransition(false, new String[]{"headbang", "true"}, true);
        assertHeadbangTransition(true, new String[]{"headbang", "false"}, false);
        assertHeadbangTransition(true, new String[]{"headbang"}, false);
        assertHeadbangTransition(false, new String[]{"hb"}, true);
        assertHeadbangTransition(false, new String[]{"headbang", "on", "extra"}, true);
    }

    private static void assertHeadbangTransition(boolean before, String[] args, boolean expectedAfter) {
        FakeDeps deps = new FakeDeps();
        deps.settings = settings(before);
        List<String> messages = new ArrayList<>();
        boolean handled = newCommand().handleHeadbang(stubPlayer(UUID.randomUUID(), messages), args, deps);
        assertTrue(handled);
        assertEquals(expectedAfter, deps.settings.mobHeadbangEnabled(),
                "before=" + before + " args=" + String.join(" ", args));
        assertEquals(1, deps.updateCalls);
        assertEquals(1, deps.syncCalls);
        assertTrue(messages.stream().anyMatch(m -> m.contains("モブヘドバンを " + (expectedAfter ? "ON" : "OFF"))),
                messages.toString());
    }

    @Test
    void tabCompletionOffersOnOffStatusForHeadbangAndHb() {
        JukeboxCommand command = newCommand();
        CommandSender sender = stubSender();
        assertEquals(List.of("on", "off", "status"),
                command.onTabComplete(sender, null, "jb", new String[]{"headbang", ""}));
        assertEquals(List.of("on", "off", "status"),
                command.onTabComplete(sender, null, "jb", new String[]{"hb", ""}));
        assertEquals(List.of("status"),
                command.onTabComplete(sender, null, "jb", new String[]{"headbang", "st"}));
        assertEquals(List.of("on", "off"),
                command.onTabComplete(sender, null, "jb", new String[]{"headbang", "o"}));
    }
}

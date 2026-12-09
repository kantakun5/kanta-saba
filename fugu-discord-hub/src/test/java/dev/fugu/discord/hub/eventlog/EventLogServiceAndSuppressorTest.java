package dev.fugu.discord.hub.eventlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class EventLogServiceAndSuppressorTest {

    private static final String LOG_CHANNEL = "123456789012345678";
    private static final String OTHER_CHANNEL = "123456789012345679";

    private record CapturedSend(
            String channelId, EventLogMessage message, boolean blocking, long timeoutMs) {}

    private static final class FakeSender implements EventLogSender {
        ChannelState state = ChannelState.READY;
        boolean failAsyncDelivery = false;
        boolean blockingSuccess = true;
        String avatarUrl = "https://example.com/head.png";
        List<String> duplicates = List.of();
        final List<CapturedSend> sends = new CopyOnWriteArrayList<>();

        @Override
        public ChannelState checkChannel(String channelId) {
            return state;
        }

        @Override
        public boolean sendAsync(
                String channelId,
                EventLogMessage message,
                Runnable onSuccess,
                Consumer<String> onFailure) {
            if (state != ChannelState.READY) {
                if (onFailure != null) {
                    onFailure.accept(state.name());
                }
                return false;
            }
            sends.add(new CapturedSend(channelId, message, false, 0L));
            if (failAsyncDelivery) {
                if (onFailure != null) {
                    onFailure.accept("ErrorResponseException");
                }
                return true;
            }
            if (onSuccess != null) {
                onSuccess.run();
            }
            return true;
        }

        @Override
        public boolean sendBlocking(String channelId, EventLogMessage message, long timeoutMs) {
            if (state != ChannelState.READY) {
                return false;
            }
            sends.add(new CapturedSend(channelId, message, true, timeoutMs));
            return blockingSuccess;
        }

        @Override
        public Optional<String> resolveAvatarUrl(String playerName, UUID playerUuid) {
            return Optional.ofNullable(avatarUrl);
        }

        @Override
        public List<String> detectDuplicateDiscordSrvSettings(EventLogConfig config) {
            return duplicates;
        }
    }

    private static final class CapturingLogger {
        final Logger logger = Logger.getAnonymousLogger();
        final List<String> messages = new CopyOnWriteArrayList<>();

        CapturingLogger() {
            logger.setUseParentHandlers(false);
            logger.addHandler(
                    new Handler() {
                        @Override
                        public void publish(LogRecord record) {
                            if (record != null && record.getMessage() != null) {
                                messages.add(record.getMessage());
                            }
                        }

                        @Override
                        public void flush() {}

                        @Override
                        public void close() {}
                    });
        }
    }

    @Test
    void startupWaitsForJdaAndSendsExactlyOnceWithZeroRawIdLeak() {
        FakeSender sender = new FakeSender();
        sender.state = EventLogSender.ChannelState.JDA_NOT_READY;
        sender.duplicates =
                List.of("MinecraftPlayerJoinMessage", "DiscordChatChannelServerStartupMessage");
        CapturingLogger cap = new CapturingLogger();
        EventLogConfig cfg = new EventLogConfig(LOG_CHANNEL, true, true, true, true, true, true);
        EventLogService service = new EventLogService(cap.logger, sender, cfg);

        assertTrue(service.needsDiscordPoll());
        assertFalse(service.onDiscordReadyOrPoll());
        assertTrue(sender.sends.isEmpty());

        sender.state = EventLogSender.ChannelState.READY;
        assertTrue(service.onDiscordReadyOrPoll());
        assertTrue(service.onDiscordReadyOrPoll());
        assertFalse(service.needsDiscordPoll());

        assertEquals(1, sender.sends.size());
        assertEquals(EventLogMessage.EventKind.SERVER_STARTUP, sender.sends.get(0).message().kind());
        assertEquals(LOG_CHANNEL, sender.sends.get(0).channelId());
        assertEquals(1, service.status().sentCount());
        assertEquals(1, cap.messages.size());
        assertTrue(cap.messages.get(0).contains("MinecraftPlayerJoinMessage"));
        assertFalse(cap.messages.get(0).contains(LOG_CHANNEL));
        assertFalse(service.status().formatAdminSummary().contains(LOG_CHANNEL));
    }

    @Test
    void missingChannelFailsClosedWithoutFallbackAndWarnsOnceWithoutRawId() {
        FakeSender sender = new FakeSender();
        sender.state = EventLogSender.ChannelState.CHANNEL_NOT_FOUND;
        CapturingLogger cap = new CapturingLogger();
        EventLogConfig cfg = new EventLogConfig(LOG_CHANNEL, true, true, true, true, true, true);
        EventLogService service = new EventLogService(cap.logger, sender, cfg);

        assertTrue(service.onDiscordReadyOrPoll());
        assertFalse(service.handleJoin("fugubot1", UUID.randomUUID(), true, true));
        assertFalse(service.handleQuit("fugubot1", UUID.randomUUID(), true));
        assertTrue(sender.sends.isEmpty());
        assertEquals(2, service.status().failedCount());
        assertEquals(1, cap.messages.size());
        assertFalse(cap.messages.get(0).contains(LOG_CHANNEL));
        assertFalse(service.status().ready());
    }

    @Test
    void allPlayerEventsHonorFlagsVanishGamerulesAndRecipeExclusions() {
        FakeSender sender = new FakeSender();
        CapturingLogger cap = new CapturingLogger();
        EventLogConfig cfg = new EventLogConfig(LOG_CHANNEL, true, true, true, true, true, true);
        EventLogService service = new EventLogService(cap.logger, sender, cfg);
        UUID id = UUID.randomUUID();

        assertFalse(service.handleJoin("fugubot1", id, false, false));
        assertFalse(service.handleQuit("fugubot1", id, false));

        assertTrue(service.handleJoin("fugubot1", id, false, true));
        assertTrue(service.handleJoin("fugubot1", id, true, true));
        assertTrue(service.handleQuit("fugubot1", id, true));

        assertFalse(service.handleDeath("fugubot1", id, "fugubot1 fell", false));
        assertFalse(service.handleDeath("fugubot1", id, "   ", true));
        assertTrue(service.handleDeath("fugubot1", id, "fugubot1 fell from a high place", true));

        assertFalse(
                service.handleAdvancement(
                        "fugubot1", id, "minecraft:recipes/tools/pickaxe", true, true, "Pickaxe", true));
        assertFalse(
                service.handleAdvancement(
                        "fugubot1", id, "minecraft:story/root", false, true, "Root", true));
        assertFalse(
                service.handleAdvancement(
                        "fugubot1", id, "minecraft:story/root", true, false, "Root", true));
        assertFalse(
                service.handleAdvancement(
                        "fugubot1", id, "minecraft:story/mine_stone", true, true, "Stone Age", false));
        assertTrue(
                service.handleAdvancement(
                        "fugubot1", id, "minecraft:story/mine_stone", true, true, "石器時代", true));

        List<EventLogMessage.EventKind> kinds = new ArrayList<>();
        for (CapturedSend send : sender.sends) {
            assertEquals(LOG_CHANNEL, send.channelId());
            kinds.add(send.message().kind());
        }
        assertEquals(
                List.of(
                        EventLogMessage.EventKind.FIRST_JOIN,
                        EventLogMessage.EventKind.JOIN,
                        EventLogMessage.EventKind.LEAVE,
                        EventLogMessage.EventKind.DEATH,
                        EventLogMessage.EventKind.ACHIEVEMENT),
                kinds);
    }

    @Test
    void reloadAtomicallySwitchesConfigWithoutEmittingFakeStartupNotification() {
        FakeSender sender = new FakeSender();
        CapturingLogger cap = new CapturingLogger();
        EventLogService service = new EventLogService(cap.logger, sender, EventLogConfig.disabled());
        assertFalse(service.status().enabled());
        assertFalse(service.handleJoin("fugubot1", UUID.randomUUID(), true, true));

        EventLogService.ReloadResult r1 =
                service.reload(new EventLogConfig(LOG_CHANNEL, true, true, true, true, true, true));
        assertTrue(r1.enabled());
        assertTrue(r1.validSnowflake());
        assertEquals(EventLogSender.ChannelState.READY, r1.channelState());
        assertFalse(r1.formatAdminReply().contains(LOG_CHANNEL));
        assertTrue(service.onDiscordReadyOrPoll());
        assertTrue(sender.sends.isEmpty());

        assertTrue(service.handleJoin("fugubot1", UUID.randomUUID(), true, true));
        assertEquals(1, sender.sends.size());
        assertEquals(LOG_CHANNEL, sender.sends.get(0).channelId());

        service.reload(new EventLogConfig(OTHER_CHANNEL, true, true, true, true, true, true));
        assertTrue(service.handleQuit("fugubot1", UUID.randomUUID(), true));
        assertEquals(OTHER_CHANNEL, sender.sends.get(1).channelId());

        String bad = "malformed-12345";
        EventLogService.ReloadResult rBad =
                service.reload(new EventLogConfig(bad, true, true, true, true, true, true));
        assertTrue(rBad.enabled());
        assertFalse(rBad.validSnowflake());
        assertFalse(service.handleJoin("fugubot1", UUID.randomUUID(), true, true));
        for (String msg : cap.messages) {
            assertFalse(msg.contains(bad));
            assertFalse(msg.contains(LOG_CHANNEL));
            assertFalse(msg.contains(OTHER_CHANNEL));
        }
    }

    @Test
    void shutdownSendsBlockingExactlyOnceWithinBoundedTimeout() {
        FakeSender sender = new FakeSender();
        CapturingLogger cap = new CapturingLogger();
        EventLogService service =
                new EventLogService(
                        cap.logger,
                        sender,
                        new EventLogConfig(LOG_CHANNEL, true, true, true, true, true, true));

        assertTrue(service.handleShutdown(3000L));
        assertFalse(service.handleShutdown(3000L));
        assertEquals(1, sender.sends.size());
        assertTrue(sender.sends.get(0).blocking());
        assertEquals(3000L, sender.sends.get(0).timeoutMs());
        assertEquals(EventLogMessage.EventKind.SERVER_SHUTDOWN, sender.sends.get(0).message().kind());
    }

    @Test
    void suppressorLogicCancelsOnlyWhenConfiguredAndNotAlreadyCancelled() {
        FakeSender sender = new FakeSender();
        CapturingLogger cap = new CapturingLogger();
        EventLogService service = new EventLogService(cap.logger, sender, EventLogConfig.disabled());

        // Disabled -> do not cancel
        assertFalse(DiscordSrvEventSuppressor.shouldCancelAchievement(service, false));
        assertFalse(DiscordSrvEventSuppressor.shouldCancelDeath(service, false));
        assertEquals(0, service.status().suppressedCount());

        // Configured (achievement=true, death=false)
        service.reload(new EventLogConfig(LOG_CHANNEL, true, true, true, false, true, true));
        assertTrue(DiscordSrvEventSuppressor.shouldCancelAchievement(service, false));
        assertFalse(DiscordSrvEventSuppressor.shouldCancelAchievement(service, true));
        assertFalse(DiscordSrvEventSuppressor.shouldCancelDeath(service, false));
        assertEquals(1, service.status().suppressedCount());

        // Malformed channel ID -> fail-closed still suppresses DiscordSRV default posts
        service.reload(new EventLogConfig("bad-id", true, true, true, true, true, true));
        assertTrue(DiscordSrvEventSuppressor.shouldCancelDeath(service, false));
        assertEquals(2, service.status().suppressedCount());
    }
}

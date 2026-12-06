package dev.fugu.discord.hub.eventlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class JdaEventLogSenderTest {

    private static final String LOG_CHANNEL = "123456789012345678";

    @Test
    void senderFailsClosedGracefullyWhenDiscordSrvIsAbsent() {
        JdaEventLogSender sender = new JdaEventLogSender();
        assertEquals(EventLogSender.ChannelState.UNAVAILABLE, sender.checkChannel(LOG_CHANNEL));
        AtomicReference<String> failureReason = new AtomicReference<>();
        assertFalse(
                sender.sendAsync(
                        LOG_CHANNEL,
                        EventLogMessage.join("fugubot1", null),
                        () -> {},
                        failureReason::set));
        assertTrue(failureReason.get() != null && !failureReason.get().contains(LOG_CHANNEL));
        assertFalse(sender.sendBlocking(LOG_CHANNEL, EventLogMessage.serverShutdown(), 500L));
        assertTrue(sender.resolveAvatarUrl("fugubot1", UUID.randomUUID()).isEmpty());
        assertTrue(
                sender.detectDuplicateDiscordSrvSettings(
                                new EventLogConfig(LOG_CHANNEL, true, true, true, true, true, true))
                        .isEmpty());
    }

    @Test
    void safeErrorReasonNeverExposesExceptionMessageOrSnowflake() {
        String secretChannelId = "123456789012345678";
        RuntimeException ex =
                new IllegalStateException("Failed posting to channel " + secretChannelId);
        String reason = JdaEventLogSender.safeErrorReason(ex);
        assertEquals("IllegalStateException", reason);
        assertFalse(reason.contains(secretChannelId));
    }
}

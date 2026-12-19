package dev.fugu.discord.hub.eventlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class JdaEventLogSenderTest {

    private static final String LOG_CHANNEL = "123456789012345678";

    @Test
    void senderFailsClosedGracefullyWhenDiscordSrvIsNotRunning() {
        JdaEventLogSender sender = new JdaEventLogSender();
        // DiscordSRV classes may be present (test classpath) while no plugin instance is running:
        // both class-init failure (UNAVAILABLE) and plugin-null (JDA_NOT_READY) are fail-closed.
        EventLogSender.ChannelState state = sender.checkChannel(LOG_CHANNEL);
        assertTrue(
                state == EventLogSender.ChannelState.UNAVAILABLE
                        || state == EventLogSender.ChannelState.JDA_NOT_READY);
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
    void buildActionSuppressesAllMentionsOnEmbedAndPlainPaths() throws Exception {
        Class<?> textChannelClass;
        Class<?> messageActionClass;
        try {
            textChannelClass =
                    Class.forName("github.scarsz.discordsrv.dependencies.jda.api.entities.TextChannel");
            messageActionClass =
                    Class.forName(
                            "github.scarsz.discordsrv.dependencies.jda.api.requests.restaction.MessageAction");
        } catch (ClassNotFoundException | LinkageError ex) {
            Assumptions.abort("DiscordSRV/JDA not on the test runtime classpath: " + ex.getClass().getSimpleName());
            return;
        }

        List<Collection<?>> allowedMentionsArgs = new ArrayList<>();
        Object channel =
                Proxy.newProxyInstance(
                        textChannelClass.getClassLoader(),
                        new Class<?>[] {textChannelClass},
                        (proxy, method, args) -> {
                            if ("sendMessageEmbeds".equals(method.getName())
                                    || "sendMessage".equals(method.getName())) {
                                return recordingMessageAction(messageActionClass, allowedMentionsArgs);
                            }
                            Class<?> type = method.getReturnType();
                            if (!type.isPrimitive()) {
                                return null;
                            }
                            return type == boolean.class ? false : 0;
                        });

        Method buildAction =
                JdaEventLogSender.class.getDeclaredMethod(
                        "buildAction", textChannelClass, EventLogMessage.class);
        buildAction.setAccessible(true);

        Object embedAction =
                buildAction.invoke(
                        null, channel, EventLogMessage.join("fugubot1", "https://example.com/a.png"));
        Object plainAction =
                buildAction.invoke(null, channel, EventLogMessage.serverShutdown());

        assertFalse(embedAction == null);
        assertFalse(plainAction == null);
        assertEquals(2, allowedMentionsArgs.size());
        for (Collection<?> mentions : allowedMentionsArgs) {
            assertTrue(mentions.isEmpty());
        }
    }

    private static Object recordingMessageAction(
            Class<?> messageActionClass, List<Collection<?>> allowedMentionsArgs) {
        return Proxy.newProxyInstance(
                messageActionClass.getClassLoader(),
                new Class<?>[] {messageActionClass},
                (proxy, method, args) -> {
                    if ("allowedMentions".equals(method.getName()) && args != null && args.length == 1) {
                        allowedMentionsArgs.add((Collection<?>) args[0]);
                        return proxy;
                    }
                    Class<?> type = method.getReturnType();
                    if (!type.isPrimitive()) {
                        return type.isInstance(proxy) ? proxy : null;
                    }
                    return type == boolean.class ? false : 0;
                });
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

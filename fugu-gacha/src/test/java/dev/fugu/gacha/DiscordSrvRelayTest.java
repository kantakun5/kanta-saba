package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.bukkit.configuration.MemoryConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * B-285 L2: slot-announce destination routing and the common send-out gate.
 * Reflection fakes stand in for DiscordSRV/JDA objects; no raw channel id is ever logged.
 */
public final class DiscordSrvRelayTest {
    private static final String SNOWFLAKE_17 = "12345678901234567";
    private static final String SNOWFLAKE_20 = "12345678901234567890";

    // ---- reflection fakes (public so the relay's reflective lookups can invoke them) ----

    public enum FakeStatus {
        CONNECTED,
        DISCONNECTED,
        SHUTDOWN
    }

    public static final class FakeAction {
        public int queueCalls;
        public boolean queueFails;
        public Collection<?> allowedArg;
        public boolean mentionsSuppressed;

        public FakeAction allowedMentions(Collection<?> allowed) {
            this.allowedArg = allowed;
            this.mentionsSuppressed = allowed != null && allowed.isEmpty();
            return this;
        }

        public void queue() {
            queueCalls++;
            if (queueFails) {
                throw new IllegalStateException("fake queue failure");
            }
        }
    }

    /** Action without any mention API: suppression can only be confirmed from the body. */
    public static final class FakeActionNoMentionApi {
        public int queueCalls;

        public void queue() {
            queueCalls++;
        }
    }

    /** allowedMentions returns a copy, like some JDA wrappers: the copy must be queued. */
    public static final class FakeActionCopying {
        public static FakeActionCopying lastQueued;

        public boolean suppressed;
        public int queueCalls;
        public FakeActionCopying origin;

        public FakeActionCopying allowedMentions(Collection<?> allowed) {
            FakeActionCopying copy = new FakeActionCopying();
            copy.suppressed = allowed != null && allowed.isEmpty();
            copy.origin = this;
            return copy;
        }

        public void queue() {
            queueCalls++;
            lastQueued = this;
        }
    }

    public static final class FakeChannel {
        public boolean canTalkValue = true;
        public int sendMessageCalls;
        public String lastText;
        public FakeAction lastAction;
        public boolean failQueue;

        public boolean canTalk() {
            return canTalkValue;
        }

        public FakeAction sendMessage(CharSequence text) {
            sendMessageCalls++;
            lastText = text == null ? null : text.toString();
            lastAction = new FakeAction();
            lastAction.queueFails = failQueue;
            return lastAction;
        }
    }

    public static final class FakeChannelCopyingAction {
        public int sendMessageCalls;
        public FakeActionCopying lastCreated;

        public boolean canTalk() {
            return true;
        }

        public FakeActionCopying sendMessage(CharSequence text) {
            sendMessageCalls++;
            lastCreated = new FakeActionCopying();
            return lastCreated;
        }
    }

    public static final class FakeChannelNoMentionApi {
        public int sendMessageCalls;
        public FakeActionNoMentionApi lastAction;

        public boolean canTalk() {
            return true;
        }

        public FakeActionNoMentionApi sendMessage(CharSequence text) {
            sendMessageCalls++;
            lastAction = new FakeActionNoMentionApi();
            return lastAction;
        }
    }

    /** Channel with no canTalk(): ACL state must stay UNKNOWN (fail-closed). */
    public static final class FakeChannelNoAcl {
        public int sendMessageCalls;

        public FakeAction sendMessage(CharSequence text) {
            sendMessageCalls++;
            return new FakeAction();
        }
    }

    public static final class FakeJda {
        public FakeStatus status = FakeStatus.CONNECTED;
        public Object channel;
        public int lookups;
        public String lastLookupId;

        public FakeStatus getStatus() {
            return status;
        }

        public Object getTextChannelById(String id) {
            lookups++;
            lastLookupId = id;
            return channel;
        }
    }

    public static final class FakeDiscordSrv {
        public static volatile boolean isReady;

        public Object jda;
        public int legacyResolveCalls;
        public Object legacyChannel;

        public Object getJda() {
            return jda;
        }

        public Object getDestinationTextChannelForGameChannelName(String name) {
            legacyResolveCalls++;
            return legacyChannel;
        }

        public Object getMainTextChannel() {
            legacyResolveCalls++;
            return legacyChannel;
        }
    }

    /** Two sendMessage overloads: selection must deterministically prefer the exact type. */
    public static final class FakeDiscordUtilMulti {
        public static String lastCalled;

        public static void sendMessage(Object channel, String text) {
            lastCalled = "object";
        }

        public static void sendMessage(FakeChannel channel, String text) {
            lastCalled = "channel";
        }
    }

    public static final class FakeLegacyPlugin {
        public Object global;
        public Object chat;
        public Object mainDest;
        public Object mainText;

        public Object getDestinationTextChannelForGameChannelName(String name) {
            if ("global".equals(name)) {
                return global;
            }
            if ("chat".equals(name)) {
                return chat;
            }
            if ("main".equals(name)) {
                return mainDest;
            }
            return null;
        }

        public Object getMainTextChannel() {
            return mainText;
        }
    }

    public static final class FakeDiscordUtil {
        public static int calls;
        public static Object lastChannel;
        public static String lastText;
        public static boolean fail;

        public static void sendMessage(FakeChannel channel, String text) {
            calls++;
            lastChannel = channel;
            lastText = text;
            if (fail) {
                throw new IllegalStateException("fake util failure");
            }
        }

        public static void reset() {
            calls = 0;
            lastChannel = null;
            lastText = null;
            fail = false;
        }
    }

    @BeforeEach
    void resetFakes() {
        FakeDiscordSrv.isReady = false;
        FakeDiscordUtil.reset();
        FakeActionCopying.lastQueued = null;
    }

    private static FakeDiscordSrv srvWith(FakeJda jda) {
        FakeDiscordSrv srv = new FakeDiscordSrv();
        srv.jda = jda;
        return srv;
    }

    // ---- destination classification ----

    @Test
    void emptyDestinationStaysLegacy() {
        assertEquals(DiscordSrvRelay.DestinationKind.LEGACY, DiscordSrvRelay.classify(null));
        assertEquals(DiscordSrvRelay.DestinationKind.LEGACY, DiscordSrvRelay.classify(""));
        assertEquals(DiscordSrvRelay.DestinationKind.LEGACY, DiscordSrvRelay.classify("   "));
    }

    @Test
    void snowflakeDestinationIsExplicit() {
        assertEquals(DiscordSrvRelay.DestinationKind.EXPLICIT, DiscordSrvRelay.classify(SNOWFLAKE_17));
        assertEquals(DiscordSrvRelay.DestinationKind.EXPLICIT, DiscordSrvRelay.classify(SNOWFLAKE_20));
        assertEquals(
                DiscordSrvRelay.DestinationKind.EXPLICIT,
                DiscordSrvRelay.classify("  " + SNOWFLAKE_17 + " "));
        assertTrue(DiscordSrvRelay.isSnowflake(SNOWFLAKE_17));
        assertTrue(DiscordSrvRelay.isSnowflake(SNOWFLAKE_20));
    }

    @Test
    void malformedDestinationIsInvalidNeverLegacy() {
        assertEquals(DiscordSrvRelay.DestinationKind.INVALID, DiscordSrvRelay.classify("123"));
        assertEquals(
                DiscordSrvRelay.DestinationKind.INVALID,
                DiscordSrvRelay.classify("abcdefghijklmnopq"));
        assertEquals(DiscordSrvRelay.DestinationKind.INVALID, DiscordSrvRelay.classify(SNOWFLAKE_20 + "1"));
        // 20 digits but above the unsigned 64-bit snowflake range.
        assertEquals(
                DiscordSrvRelay.DestinationKind.INVALID, DiscordSrvRelay.classify("99999999999999999999"));
        assertFalse(DiscordSrvRelay.isSnowflake(null));
        assertFalse(DiscordSrvRelay.isSnowflake(""));
        assertFalse(DiscordSrvRelay.isSnowflake(SNOWFLAKE_17 + "a"));
    }

    // ---- explicit resolution ----

    @Test
    void explicitResolutionFindsExactChannelOnce() {
        FakeChannel channel = new FakeChannel();
        FakeJda jda = new FakeJda();
        jda.channel = channel;
        DiscordSrvRelay.ExplicitResolution resolved =
                DiscordSrvRelay.resolveExplicit(srvWith(jda), SNOWFLAKE_17);
        assertEquals(DiscordSrvRelay.DestinationState.CONFIRMED, resolved.state());
        assertSame(channel, resolved.channel());
        assertEquals(1, jda.lookups);
        assertEquals(SNOWFLAKE_17, jda.lastLookupId);
    }

    @Test
    void explicitResolutionNeverFallsBackWhenChannelMissing() {
        FakeJda jda = new FakeJda();
        jda.channel = null;
        DiscordSrvRelay.ExplicitResolution resolved =
                DiscordSrvRelay.resolveExplicit(srvWith(jda), SNOWFLAKE_17);
        assertEquals(DiscordSrvRelay.DestinationState.NOT_FOUND, resolved.state());
        assertNull(resolved.channel());
    }

    @Test
    void explicitResolutionFailsClosedWhenJdaNotReady() {
        DiscordSrvRelay.ExplicitResolution noJda =
                DiscordSrvRelay.resolveExplicit(srvWith(null), SNOWFLAKE_17);
        assertEquals(DiscordSrvRelay.DestinationState.JDA_NOT_READY, noJda.state());

        FakeJda disconnected = new FakeJda();
        disconnected.status = FakeStatus.DISCONNECTED;
        disconnected.channel = new FakeChannel();
        DiscordSrvRelay.ExplicitResolution disc =
                DiscordSrvRelay.resolveExplicit(srvWith(disconnected), SNOWFLAKE_17);
        assertEquals(DiscordSrvRelay.DestinationState.JDA_NOT_READY, disc.state());
        assertEquals(0, disconnected.lookups);

        FakeJda shutdown = new FakeJda();
        shutdown.status = FakeStatus.SHUTDOWN;
        assertEquals(
                DiscordSrvRelay.DestinationState.JDA_NOT_READY,
                DiscordSrvRelay.resolveExplicit(srvWith(shutdown), SNOWFLAKE_17).state());
    }

    @Test
    void explicitResolutionHonoursDiscordSrvReadyFlag() {
        FakeDiscordSrv.isReady = true;
        FakeJda jda = new FakeJda();
        jda.status = FakeStatus.DISCONNECTED;
        FakeChannel channel = new FakeChannel();
        jda.channel = channel;
        DiscordSrvRelay.ExplicitResolution resolved =
                DiscordSrvRelay.resolveExplicit(srvWith(jda), SNOWFLAKE_17);
        assertEquals(DiscordSrvRelay.DestinationState.CONFIRMED, resolved.state());
        assertSame(channel, resolved.channel());
    }

    // ---- legacy resolution ----

    @Test
    void legacyResolutionKeepsGlobalChatMainOrder() {
        FakeLegacyPlugin plugin = new FakeLegacyPlugin();
        Object global = new Object();
        Object chat = new Object();
        Object mainDest = new Object();
        Object mainText = new Object();
        plugin.global = global;
        plugin.chat = chat;
        plugin.mainDest = mainDest;
        plugin.mainText = mainText;
        assertSame(global, DiscordSrvRelay.resolveLegacyChannel(plugin));
        plugin.global = null;
        assertSame(chat, DiscordSrvRelay.resolveLegacyChannel(plugin));
        plugin.chat = null;
        assertSame(mainDest, DiscordSrvRelay.resolveLegacyChannel(plugin));
        plugin.mainDest = null;
        assertSame(mainText, DiscordSrvRelay.resolveLegacyChannel(plugin));
        plugin.mainText = null;
        assertNull(DiscordSrvRelay.resolveLegacyChannel(plugin));
        assertNull(DiscordSrvRelay.resolveLegacyChannel(null));
    }

    // ---- ACL / generation / preflight gate ----

    @Test
    void aclStateDistinguishesAllowedDeniedUnknown() {
        FakeChannel allowed = new FakeChannel();
        assertEquals(DiscordSrvRelay.AclState.ALLOWED, DiscordSrvRelay.aclStateOf(allowed));
        allowed.canTalkValue = false;
        assertEquals(DiscordSrvRelay.AclState.DENIED, DiscordSrvRelay.aclStateOf(allowed));
        assertEquals(DiscordSrvRelay.AclState.UNKNOWN, DiscordSrvRelay.aclStateOf(new FakeChannelNoAcl()));
        assertEquals(DiscordSrvRelay.AclState.UNKNOWN, DiscordSrvRelay.aclStateOf(null));
    }

    @Test
    void generationComparisonDetectsChangeAndUnknown() {
        assertEquals(
                DiscordSrvRelay.GenerationState.UNCHANGED,
                DiscordSrvRelay.generationStateFor(SNOWFLAKE_17, SNOWFLAKE_17, true));
        assertEquals(
                DiscordSrvRelay.GenerationState.UNCHANGED,
                DiscordSrvRelay.generationStateFor(" " + SNOWFLAKE_17 + " ", SNOWFLAKE_17, true));
        assertEquals(
                DiscordSrvRelay.GenerationState.CHANGED,
                DiscordSrvRelay.generationStateFor(SNOWFLAKE_17, SNOWFLAKE_20, true));
        assertEquals(
                DiscordSrvRelay.GenerationState.CHANGED,
                DiscordSrvRelay.generationStateFor("", SNOWFLAKE_17, true));
        assertEquals(
                DiscordSrvRelay.GenerationState.UNKNOWN,
                DiscordSrvRelay.generationStateFor(SNOWFLAKE_17, SNOWFLAKE_17, false));
    }

    @Test
    void preflightMapsEachGateToItsFixedCode() {
        assertEquals(
                DiscordSrvRelay.SkipReason.CHANNEL_NOT_FOUND,
                DiscordSrvRelay.preflight(
                        DiscordSrvRelay.DestinationState.NOT_FOUND,
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED,
                        true));
        assertEquals(
                DiscordSrvRelay.SkipReason.JDA_NOT_READY,
                DiscordSrvRelay.preflight(
                        DiscordSrvRelay.DestinationState.JDA_NOT_READY,
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED,
                        true));
        assertEquals(
                DiscordSrvRelay.SkipReason.DESTINATION_UNCONFIRMED,
                DiscordSrvRelay.preflight(
                        DiscordSrvRelay.DestinationState.UNCONFIRMED,
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED,
                        true));
        assertEquals(
                DiscordSrvRelay.SkipReason.CONFIG_GENERATION_CHANGED,
                DiscordSrvRelay.preflight(
                        DiscordSrvRelay.DestinationState.CONFIRMED,
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.CHANGED,
                        true));
        assertEquals(
                DiscordSrvRelay.SkipReason.CONFIG_UNCONFIRMED,
                DiscordSrvRelay.preflight(
                        DiscordSrvRelay.DestinationState.CONFIRMED,
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNKNOWN,
                        true));
        assertEquals(
                DiscordSrvRelay.SkipReason.SEND_NOT_PERMITTED,
                DiscordSrvRelay.preflight(
                        DiscordSrvRelay.DestinationState.CONFIRMED,
                        DiscordSrvRelay.AclState.DENIED,
                        DiscordSrvRelay.GenerationState.UNCHANGED,
                        true));
        assertEquals(
                DiscordSrvRelay.SkipReason.ACL_UNCONFIRMED,
                DiscordSrvRelay.preflight(
                        DiscordSrvRelay.DestinationState.CONFIRMED,
                        DiscordSrvRelay.AclState.UNKNOWN,
                        DiscordSrvRelay.GenerationState.UNCHANGED,
                        true));
        assertEquals(
                DiscordSrvRelay.SkipReason.MENTION_UNCONFIRMED,
                DiscordSrvRelay.preflight(
                        DiscordSrvRelay.DestinationState.CONFIRMED,
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED,
                        false));
        assertNull(
                DiscordSrvRelay.preflight(
                        DiscordSrvRelay.DestinationState.CONFIRMED,
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED,
                        true));
    }

    // ---- mention tokens / truncation ----

    @Test
    void mentionTokenDetection() {
        assertFalse(DiscordSrvRelay.containsMentionToken(null));
        assertFalse(DiscordSrvRelay.containsMentionToken("[スロット] fugubot1 が当てた！"));
        assertTrue(DiscordSrvRelay.containsMentionToken("x <@" + SNOWFLAKE_17 + ">"));
        assertTrue(DiscordSrvRelay.containsMentionToken("hey @everyone"));
        assertTrue(DiscordSrvRelay.containsMentionToken("hey @HERE"));
    }

    @Test
    void truncationLimitsTo2000CodePointsWithoutSplittingSurrogates() {
        String emoji = "🎰";
        String longText = emoji.repeat(2001);
        String truncated = DiscordSrvRelay.truncateForDiscord(longText);
        assertEquals(2000, truncated.codePointCount(0, truncated.length()));
        assertEquals(4000, truncated.length());
        assertEquals("short", DiscordSrvRelay.truncateForDiscord("short"));
        assertEquals("", DiscordSrvRelay.truncateForDiscord(null));
    }

    // ---- JDA delivery: one attempt, gated, mentions suppressed ----

    @Test
    void jdaDeliveryQueuesOnceWithMentionsSuppressed() {
        FakeChannel channel = new FakeChannel();
        DiscordSrvRelay.SkipReason reason =
                DiscordSrvRelay.attemptJdaDelivery(
                        channel,
                        "[スロット] fugubot1 が当てた！ @everyone",
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED);
        assertNull(reason);
        assertEquals(1, channel.sendMessageCalls);
        assertEquals(1, channel.lastAction.queueCalls);
        assertTrue(channel.lastAction.mentionsSuppressed);
        assertTrue(channel.lastAction.allowedArg.isEmpty());
    }

    @Test
    void jdaDeliveryQueuesTheSuppressedCopyWhenActionIsReplaced() {
        FakeChannelCopyingAction channel = new FakeChannelCopyingAction();
        DiscordSrvRelay.SkipReason reason =
                DiscordSrvRelay.attemptJdaDelivery(
                        channel,
                        "hello",
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED);
        assertNull(reason);
        assertNotNull(FakeActionCopying.lastQueued);
        assertTrue(FakeActionCopying.lastQueued.suppressed);
        assertSame(channel.lastCreated, FakeActionCopying.lastQueued.origin);
        assertEquals(0, channel.lastCreated.queueCalls);
        assertEquals(1, FakeActionCopying.lastQueued.queueCalls);
    }

    @Test
    void jdaDeliveryDiscardsWhenAclDeniedOrUnknownWithoutBuildingAction() {
        FakeChannel denied = new FakeChannel();
        assertEquals(
                DiscordSrvRelay.SkipReason.SEND_NOT_PERMITTED,
                DiscordSrvRelay.attemptJdaDelivery(
                        denied,
                        "hello",
                        DiscordSrvRelay.AclState.DENIED,
                        DiscordSrvRelay.GenerationState.UNCHANGED));
        assertEquals(0, denied.sendMessageCalls);

        FakeChannel unknown = new FakeChannel();
        assertEquals(
                DiscordSrvRelay.SkipReason.ACL_UNCONFIRMED,
                DiscordSrvRelay.attemptJdaDelivery(
                        unknown,
                        "hello",
                        DiscordSrvRelay.AclState.UNKNOWN,
                        DiscordSrvRelay.GenerationState.UNCHANGED));
        assertEquals(0, unknown.sendMessageCalls);
    }

    @Test
    void jdaDeliveryDiscardsWhenConfigChangedOrUnknownWhileWaiting() {
        FakeChannel changed = new FakeChannel();
        assertEquals(
                DiscordSrvRelay.SkipReason.CONFIG_GENERATION_CHANGED,
                DiscordSrvRelay.attemptJdaDelivery(
                        changed,
                        "hello",
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.CHANGED));
        assertEquals(0, changed.sendMessageCalls);

        FakeChannel unknownGen = new FakeChannel();
        assertEquals(
                DiscordSrvRelay.SkipReason.CONFIG_UNCONFIRMED,
                DiscordSrvRelay.attemptJdaDelivery(
                        unknownGen,
                        "hello",
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNKNOWN));
        assertEquals(0, unknownGen.sendMessageCalls);
    }

    @Test
    void jdaDeliveryWithoutMentionApiReliesOnTokenFreeBodyOnly() {
        FakeChannelNoMentionApi clean = new FakeChannelNoMentionApi();
        assertNull(
                DiscordSrvRelay.attemptJdaDelivery(
                        clean,
                        "[スロット] fugubot2 が当てた！",
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED));
        assertEquals(1, clean.lastAction.queueCalls);

        FakeChannelNoMentionApi pinging = new FakeChannelNoMentionApi();
        assertEquals(
                DiscordSrvRelay.SkipReason.MENTION_UNCONFIRMED,
                DiscordSrvRelay.attemptJdaDelivery(
                        pinging,
                        "hey @everyone",
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED));
        assertEquals(0, pinging.lastAction.queueCalls);
    }

    @Test
    void jdaQueueFailureIsAttemptedExactlyOnceAndNeverResent() {
        FakeChannel channel = new FakeChannel();
        channel.failQueue = true;
        assertEquals(
                DiscordSrvRelay.SkipReason.DELIVERY_FAILED,
                DiscordSrvRelay.attemptJdaDelivery(
                        channel,
                        "hello",
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED));
        assertEquals(1, channel.lastAction.queueCalls);
    }

    // ---- DiscordUtil (legacy mechanism) delivery ----

    @Test
    void discordUtilDeliverySendsOnceWhenGatesPass() throws Exception {
        FakeChannel channel = new FakeChannel();
        java.lang.reflect.Method method =
                DiscordSrvRelay.findDiscordUtilMethod(FakeDiscordUtil.class, channel);
        assertNotNull(method);
        assertNull(
                DiscordSrvRelay.attemptDiscordUtilDelivery(
                        method,
                        channel,
                        "[スロット] fugubot3 が当てた！",
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED));
        assertEquals(1, FakeDiscordUtil.calls);
        assertSame(channel, FakeDiscordUtil.lastChannel);
        assertEquals(0, channel.sendMessageCalls);
    }

    @Test
    void discordUtilDeliveryDiscardsMentionTokensInsteadOfFallingBack() throws Exception {
        FakeChannel channel = new FakeChannel();
        java.lang.reflect.Method method =
                DiscordSrvRelay.findDiscordUtilMethod(FakeDiscordUtil.class, channel);
        assertNotNull(method);
        assertEquals(
                DiscordSrvRelay.SkipReason.MENTION_UNCONFIRMED,
                DiscordSrvRelay.attemptDiscordUtilDelivery(
                        method,
                        channel,
                        "ping <@" + SNOWFLAKE_17 + ">",
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED));
        assertEquals(0, FakeDiscordUtil.calls);
        // No fallback to the JDA mechanism for a discarded legacy attempt.
        assertEquals(0, channel.sendMessageCalls);
    }

    @Test
    void discordUtilFailureIsAttemptedExactlyOnceAndNeverResent() throws Exception {
        FakeChannel channel = new FakeChannel();
        FakeDiscordUtil.fail = true;
        java.lang.reflect.Method method =
                DiscordSrvRelay.findDiscordUtilMethod(FakeDiscordUtil.class, channel);
        assertNotNull(method);
        assertEquals(
                DiscordSrvRelay.SkipReason.DELIVERY_FAILED,
                DiscordSrvRelay.attemptDiscordUtilDelivery(
                        method,
                        channel,
                        "hello",
                        DiscordSrvRelay.AclState.ALLOWED,
                        DiscordSrvRelay.GenerationState.UNCHANGED));
        assertEquals(1, FakeDiscordUtil.calls);
        assertEquals(0, channel.sendMessageCalls);
    }

    @Test
    void discordUtilMethodMissingForOtherChannelTypes() {
        assertNull(DiscordSrvRelay.findDiscordUtilMethod(FakeDiscordUtil.class, new Object()));
        assertNull(DiscordSrvRelay.findDiscordUtilMethod(null, new FakeChannel()));
    }

    // ---- raw-id non-exposure ----

    @Test
    void skipLogLinesContainOnlyFixedCodesNeverRawIds() {
        for (DiscordSrvRelay.SkipReason reason : DiscordSrvRelay.SkipReason.values()) {
            String line = DiscordSrvRelay.skipLogLine(reason);
            assertTrue(line.contains(reason.name()), line);
            assertFalse(line.contains(SNOWFLAKE_17), line);
            assertFalse(line.contains(SNOWFLAKE_20), line);
        }
        assertFalse(DiscordSrvRelay.skipLogLine(null).contains(SNOWFLAKE_17));
    }

    // ---- typed config read (P1: non-String values must never become LEGACY) ----

    private static DiscordSrvRelay.AnnounceConfig explicitConfig(String channelId) {
        return new DiscordSrvRelay.AnnounceConfig(
                DiscordSrvRelay.DestinationKind.EXPLICIT, channelId);
    }

    @Test
    void nonStringConfigValuesAreInvalidNeverLegacy() {
        assertEquals(
                DiscordSrvRelay.DestinationKind.INVALID,
                DiscordSrvRelay.readAnnounceConfig((Object) Integer.valueOf(42)).kind());
        assertEquals(
                DiscordSrvRelay.DestinationKind.INVALID,
                DiscordSrvRelay.readAnnounceConfig((Object) Boolean.TRUE).kind());
        assertEquals(
                DiscordSrvRelay.DestinationKind.INVALID,
                DiscordSrvRelay.readAnnounceConfig((Object) Double.valueOf(1.5)).kind());
        assertEquals(
                DiscordSrvRelay.DestinationKind.INVALID,
                DiscordSrvRelay.readAnnounceConfig((Object) List.of("x")).kind());
        assertEquals(
                DiscordSrvRelay.DestinationKind.LEGACY,
                DiscordSrvRelay.readAnnounceConfig((Object) null).kind());
        assertEquals(
                DiscordSrvRelay.DestinationKind.LEGACY,
                DiscordSrvRelay.readAnnounceConfig((Object) "   ").kind());
        DiscordSrvRelay.AnnounceConfig explicit =
                DiscordSrvRelay.readAnnounceConfig((Object) SNOWFLAKE_17);
        assertEquals(DiscordSrvRelay.DestinationKind.EXPLICIT, explicit.kind());
        assertEquals(SNOWFLAKE_17, explicit.channelId());
        assertEquals(
                DiscordSrvRelay.DestinationKind.INVALID,
                DiscordSrvRelay.readAnnounceConfig((Object) "not-a-channel").kind());
    }

    @Test
    void slotServiceWiringUsesTypedConfigReadWithAnnounceKey() {
        assertEquals("discord-announce-channel-id", DiscordSrvRelay.ANNOUNCE_CHANNEL_ID_KEY);
        MemoryConfiguration config = new MemoryConfiguration();
        assertEquals(
                DiscordSrvRelay.DestinationKind.LEGACY, SlotService.announceConfigOf(config).kind());
        // Unquoted number: an explicit intent that must not silently become the legacy route.
        config.set("discord-announce-channel-id", Integer.valueOf(42));
        assertEquals(
                DiscordSrvRelay.DestinationKind.INVALID,
                SlotService.announceConfigOf(config).kind());
        config.set("discord-announce-channel-id", Boolean.TRUE);
        assertEquals(
                DiscordSrvRelay.DestinationKind.INVALID,
                SlotService.announceConfigOf(config).kind());
        config.set("discord-announce-channel-id", SNOWFLAKE_17);
        DiscordSrvRelay.AnnounceConfig explicit = SlotService.announceConfigOf(config);
        assertEquals(DiscordSrvRelay.DestinationKind.EXPLICIT, explicit.kind());
        assertEquals(SNOWFLAKE_17, explicit.channelId());
    }

    @Test
    void generationForComparesSnapshotAgainstFreshRead() {
        DiscordSrvRelay.AnnounceConfig snapshot = explicitConfig(SNOWFLAKE_17);
        assertEquals(
                DiscordSrvRelay.GenerationState.UNCHANGED,
                DiscordSrvRelay.generationFor(snapshot, () -> explicitConfig(SNOWFLAKE_17)));
        assertEquals(
                DiscordSrvRelay.GenerationState.CHANGED,
                DiscordSrvRelay.generationFor(snapshot, () -> explicitConfig(SNOWFLAKE_20)));
        assertEquals(
                DiscordSrvRelay.GenerationState.CHANGED,
                DiscordSrvRelay.generationFor(
                        snapshot, () -> DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG));
        assertEquals(
                DiscordSrvRelay.GenerationState.CHANGED,
                DiscordSrvRelay.generationFor(
                        DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG,
                        () -> explicitConfig(SNOWFLAKE_17)));
        assertEquals(
                DiscordSrvRelay.GenerationState.UNKNOWN,
                DiscordSrvRelay.generationFor(snapshot, () -> null));
        assertEquals(
                DiscordSrvRelay.GenerationState.UNKNOWN,
                DiscordSrvRelay.generationFor(
                        snapshot,
                        () -> new DiscordSrvRelay.AnnounceConfig(
                                DiscordSrvRelay.DestinationKind.INVALID, "")));
        assertEquals(
                DiscordSrvRelay.GenerationState.UNKNOWN,
                DiscordSrvRelay.generationFor(
                        snapshot,
                        () -> {
                            throw new IllegalStateException("fake read failure");
                        }));
    }

    // ---- end-to-end reservation flow (deliverOnce seam) ----

    @Test
    void deliverOnceDiscardsWhenConfigChangedWhileWaiting() {
        FakeChannel channel = new FakeChannel();
        FakeJda jda = new FakeJda();
        jda.channel = channel;
        FakeDiscordSrv srv = srvWith(jda);
        DiscordSrvRelay.AnnounceConfig[] current = {explicitConfig(SNOWFLAKE_17)};
        DiscordSrvRelay.AnnounceConfigSource source = () -> current[0];
        // Destination changed between reservation and hand-off: discard, never reroute.
        current[0] = explicitConfig(SNOWFLAKE_20);
        assertEquals(
                DiscordSrvRelay.SkipReason.CONFIG_GENERATION_CHANGED,
                DiscordSrvRelay.deliverOnce(
                        srv, explicitConfig(SNOWFLAKE_17), "hello", source));
        assertEquals(0, channel.sendMessageCalls);
        assertEquals(0, srv.legacyResolveCalls);
        // Destination cleared while waiting: still discard, never fall back to legacy.
        current[0] = DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG;
        assertEquals(
                DiscordSrvRelay.SkipReason.CONFIG_GENERATION_CHANGED,
                DiscordSrvRelay.deliverOnce(
                        srv, explicitConfig(SNOWFLAKE_17), "hello", source));
        assertEquals(0, channel.sendMessageCalls);
        assertEquals(0, srv.legacyResolveCalls);
    }

    @Test
    void deliverOnceDiscardsWhenConfigUnreadableWhileWaiting() {
        FakeChannel channel = new FakeChannel();
        FakeJda jda = new FakeJda();
        jda.channel = channel;
        assertEquals(
                DiscordSrvRelay.SkipReason.CONFIG_UNCONFIRMED,
                DiscordSrvRelay.deliverOnce(
                        srvWith(jda), explicitConfig(SNOWFLAKE_17), "hello", () -> null));
        assertEquals(0, channel.sendMessageCalls);
    }

    @Test
    void deliverOnceExplicitHappyPathQueuesOnceAndNeverTouchesLegacy() {
        FakeChannel channel = new FakeChannel();
        FakeJda jda = new FakeJda();
        jda.channel = channel;
        FakeDiscordSrv srv = srvWith(jda);
        assertNull(
                DiscordSrvRelay.deliverOnce(
                        srv,
                        explicitConfig(SNOWFLAKE_17),
                        "[スロット] fugubot1 が当てた！",
                        () -> explicitConfig(SNOWFLAKE_17)));
        assertEquals(1, channel.lastAction.queueCalls);
        assertEquals(0, srv.legacyResolveCalls);
    }

    @Test
    void deliverOnceExplicitNotFoundNeverFallsBackToLegacy() {
        FakeJda jda = new FakeJda();
        jda.channel = null;
        FakeDiscordSrv srv = srvWith(jda);
        assertEquals(
                DiscordSrvRelay.SkipReason.CHANNEL_NOT_FOUND,
                DiscordSrvRelay.deliverOnce(
                        srv,
                        explicitConfig(SNOWFLAKE_17),
                        "hello",
                        () -> explicitConfig(SNOWFLAKE_17)));
        assertEquals(0, srv.legacyResolveCalls);
    }

    @Test
    void deliverOnceInvalidSnapshotPostsNowhere() {
        FakeDiscordSrv srv = srvWith(new FakeJda());
        assertEquals(
                DiscordSrvRelay.SkipReason.INVALID_CHANNEL_ID,
                DiscordSrvRelay.deliverOnce(
                        srv,
                        new DiscordSrvRelay.AnnounceConfig(
                                DiscordSrvRelay.DestinationKind.INVALID, ""),
                        "hello",
                        () -> DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG));
        assertEquals(0, srv.legacyResolveCalls);
    }

    @Test
    void deliverOnceLegacyRouteRequiresReadyJda() {
        FakeChannel legacyChannel = new FakeChannel();
        FakeJda disconnected = new FakeJda();
        disconnected.status = FakeStatus.DISCONNECTED;
        FakeDiscordSrv srv = srvWith(disconnected);
        srv.legacyChannel = legacyChannel;
        assertEquals(
                DiscordSrvRelay.SkipReason.JDA_NOT_READY,
                DiscordSrvRelay.deliverOnce(
                        srv,
                        DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG,
                        "hello",
                        () -> DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG));
        assertEquals(0, legacyChannel.sendMessageCalls);

        disconnected.status = FakeStatus.CONNECTED;
        assertNull(
                DiscordSrvRelay.deliverOnce(
                        srv,
                        DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG,
                        "[スロット] fugubot2 が当てた！",
                        () -> DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG));
        assertEquals(1, legacyChannel.lastAction.queueCalls);
    }

    @Test
    void readinessOfSrvIsTheSharedGate() {
        assertEquals(
                DiscordSrvRelay.DestinationState.JDA_NOT_READY,
                DiscordSrvRelay.readinessOfSrv(null));
        assertEquals(
                DiscordSrvRelay.DestinationState.JDA_NOT_READY,
                DiscordSrvRelay.readinessOfSrv(srvWith(null)));
        FakeJda disconnected = new FakeJda();
        disconnected.status = FakeStatus.DISCONNECTED;
        assertEquals(
                DiscordSrvRelay.DestinationState.JDA_NOT_READY,
                DiscordSrvRelay.readinessOfSrv(srvWith(disconnected)));
        assertEquals(
                DiscordSrvRelay.DestinationState.CONFIRMED,
                DiscordSrvRelay.readinessOfSrv(srvWith(new FakeJda())));
    }

    // ---- staleness: generation/ACL re-fetched immediately before the hand-off ----

    @Test
    void jdaDeliveryReChecksAclImmediatelyBeforeQueue() {
        FakeChannel channel = new FakeChannel();
        AtomicInteger aclCalls = new AtomicInteger();
        Supplier<DiscordSrvRelay.AclState> acl =
                () ->
                        aclCalls.incrementAndGet() == 1
                                ? DiscordSrvRelay.AclState.ALLOWED
                                : DiscordSrvRelay.AclState.DENIED;
        Supplier<DiscordSrvRelay.GenerationState> generation =
                () -> DiscordSrvRelay.GenerationState.UNCHANGED;
        assertEquals(
                DiscordSrvRelay.SkipReason.SEND_NOT_PERMITTED,
                DiscordSrvRelay.attemptJdaDelivery(channel, "hello", acl, generation));
        assertEquals(0, channel.lastAction.queueCalls);
        assertTrue(aclCalls.get() >= 2, "ACL must be re-fetched before queue");
    }

    @Test
    void jdaDeliveryReChecksGenerationImmediatelyBeforeQueue() {
        FakeChannel channel = new FakeChannel();
        AtomicInteger generationCalls = new AtomicInteger();
        Supplier<DiscordSrvRelay.AclState> acl = () -> DiscordSrvRelay.AclState.ALLOWED;
        Supplier<DiscordSrvRelay.GenerationState> generation =
                () ->
                        generationCalls.incrementAndGet() == 1
                                ? DiscordSrvRelay.GenerationState.UNCHANGED
                                : DiscordSrvRelay.GenerationState.CHANGED;
        assertEquals(
                DiscordSrvRelay.SkipReason.CONFIG_GENERATION_CHANGED,
                DiscordSrvRelay.attemptJdaDelivery(channel, "hello", acl, generation));
        assertEquals(0, channel.lastAction.queueCalls);
        assertTrue(generationCalls.get() >= 2, "generation must be re-fetched before queue");
    }

    // ---- deterministic DiscordUtil overload selection ----

    @Test
    void discordUtilOverloadSelectionPrefersExactChannelType() {
        java.lang.reflect.Method method =
                DiscordSrvRelay.findDiscordUtilMethod(FakeDiscordUtilMulti.class, new FakeChannel());
        assertNotNull(method);
        assertEquals(FakeChannel.class, method.getParameterTypes()[0]);
    }
}

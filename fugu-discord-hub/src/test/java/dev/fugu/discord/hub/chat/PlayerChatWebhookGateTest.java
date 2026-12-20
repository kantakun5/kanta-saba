package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.discord.hub.chat.PlayerChatWebhookGate.Decision;
import dev.fugu.discord.hub.chat.PlayerChatWebhookGate.DenyReason;
import dev.fugu.discord.hub.chat.PlayerChatWebhookGate.Settings;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PlayerChatWebhookGateTest {
    private static final String GUILD = "111111111111111111";
    private static final String CHANNEL = "222222222222222222";
    private static final String OTHER = "333333333333333333";
    private static final String AVATAR = "https://crafthead.net/helm/{username}/{size}";
    private static final String PERMISSION = "MANAGE_WEBHOOKS";

    private static final class B {
        boolean delivery = true;
        String format = "%message%";
        String usernameFormat = "%username%";
        boolean usernameFromDiscord = false;
        boolean avatarFromDiscord = false;
        String avatarUrl = AVATAR;
        String approvedGuild = GUILD;
        String approvedChannel = CHANNEL;
        String resolvedChannel = CHANNEL;
        String resolvedGuild = GUILD;
        boolean canTalk = true;
        boolean canManage = true;

        B delivery(boolean v) { delivery = v; return this; }
        B format(String v) { format = v; return this; }
        B usernameFormat(String v) { usernameFormat = v; return this; }
        B usernameFromDiscord(boolean v) { usernameFromDiscord = v; return this; }
        B avatarFromDiscord(boolean v) { avatarFromDiscord = v; return this; }
        B avatarUrl(String v) { avatarUrl = v; return this; }
        B approvedGuild(String v) { approvedGuild = v; return this; }
        B approvedChannel(String v) { approvedChannel = v; return this; }
        B resolvedChannel(String v) { resolvedChannel = v; return this; }
        B resolvedGuild(String v) { resolvedGuild = v; return this; }
        B canTalk(boolean v) { canTalk = v; return this; }
        B canManage(boolean v) { canManage = v; return this; }

        Settings build() {
            return new Settings(
                    delivery,
                    format,
                    usernameFormat,
                    usernameFromDiscord,
                    avatarFromDiscord,
                    avatarUrl,
                    approvedGuild,
                    approvedChannel,
                    resolvedChannel,
                    resolvedGuild,
                    canTalk,
                    canManage);
        }
    }

    private static B valid() {
        return new B();
    }

    private static void assertDenied(Decision decision, DenyReason reason) {
        assertFalse(decision.allow());
        assertTrue(decision.gateActive());
        assertEquals(reason, decision.reason());
        assertEquals("webhook chat gate denied: " + reason.name(), decision.denyLogLine());
    }

    @Test
    void deliveryFalseIsNonInterventionEvenWhenEverythingElseIsInvalid() {
        Decision decision =
                PlayerChatWebhookGate.evaluate(
                        valid()
                                .delivery(false)
                                .approvedGuild(null)
                                .approvedChannel("")
                                .format("bogus")
                                .resolvedChannel(null)
                                .canTalk(false)
                                .build());
        assertTrue(decision.allow());
        assertFalse(decision.gateActive());
        assertEquals(DenyReason.NOT_WEBHOOK_MODE, decision.reason());
    }

    @Test
    void allConditionsMetAllowsWithGateActive() {
        Decision decision = PlayerChatWebhookGate.evaluate(valid().build());
        assertTrue(decision.allow());
        assertTrue(decision.gateActive());
        assertNull(decision.reason());
    }

    @Test
    void nullSettingsDeniesUnconfirmed() {
        assertDenied(PlayerChatWebhookGate.evaluate(null), DenyReason.GATE_UNCONFIRMED);
    }

    @Test
    void approvalMissingDenies() {
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().approvedGuild(null).build()),
                DenyReason.APPROVAL_MISSING);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().approvedGuild("").build()),
                DenyReason.APPROVAL_MISSING);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().approvedChannel("   ").build()),
                DenyReason.APPROVAL_MISSING);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().approvedChannel(null).build()),
                DenyReason.APPROVAL_MISSING);
    }

    @Test
    void approvalInvalidDenies() {
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().approvedGuild("1234567890123456").build()),
                DenyReason.APPROVAL_INVALID);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().approvedGuild("123456789012345678901").build()),
                DenyReason.APPROVAL_INVALID);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().approvedChannel("abcdefghijklmnopqr").build()),
                DenyReason.APPROVAL_INVALID);
        // Valid snowflakes but equal to each other.
        assertDenied(
                PlayerChatWebhookGate.evaluate(
                        valid().approvedGuild(CHANNEL).approvedChannel(CHANNEL).build()),
                DenyReason.APPROVAL_INVALID);
    }

    @Test
    void discordConfigMismatchDeniesForEachField() {
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().format("%displayname%").build()),
                DenyReason.DISCORD_CONFIG_MISMATCH);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().format(null).build()),
                DenyReason.DISCORD_CONFIG_MISMATCH);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().usernameFormat("%displayname%").build()),
                DenyReason.DISCORD_CONFIG_MISMATCH);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().usernameFromDiscord(true).build()),
                DenyReason.DISCORD_CONFIG_MISMATCH);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().avatarFromDiscord(true).build()),
                DenyReason.DISCORD_CONFIG_MISMATCH);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().avatarUrl("").build()),
                DenyReason.DISCORD_CONFIG_MISMATCH);
        assertDenied(
                PlayerChatWebhookGate.evaluate(
                        valid().avatarUrl(AVATAR + "#{texture}").build()),
                DenyReason.DISCORD_CONFIG_MISMATCH);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().avatarUrl(null).build()),
                DenyReason.DISCORD_CONFIG_MISMATCH);
        assertDenied(
                PlayerChatWebhookGate.evaluate(
                        valid().avatarUrl("https://crafatar.com/avatars/{username}").build()),
                DenyReason.DISCORD_CONFIG_MISMATCH);
    }

    @Test
    void destinationChecksDenyInOrder() {
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().resolvedChannel(null).build()),
                DenyReason.DESTINATION_UNRESOLVED);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().resolvedChannel("").build()),
                DenyReason.DESTINATION_UNRESOLVED);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().resolvedChannel("  ").build()),
                DenyReason.DESTINATION_UNRESOLVED);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().resolvedChannel(OTHER).build()),
                DenyReason.DESTINATION_MISMATCH);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().resolvedGuild(OTHER).build()),
                DenyReason.GUILD_MISMATCH);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().resolvedGuild(null).build()),
                DenyReason.GUILD_MISMATCH);
    }

    @Test
    void permissionFailuresDeny() {
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().canTalk(false).build()),
                DenyReason.PERMISSION_DENIED);
        assertDenied(
                PlayerChatWebhookGate.evaluate(valid().canManage(false).build()),
                DenyReason.PERMISSION_DENIED);
    }

    @Test
    void earlierStagesTakePrecedence() {
        // Approval is checked before DiscordSRV config values.
        assertDenied(
                PlayerChatWebhookGate.evaluate(
                        valid().approvedGuild("").format("bogus").build()),
                DenyReason.APPROVAL_MISSING);
        // Config is checked before destination resolution.
        assertDenied(
                PlayerChatWebhookGate.evaluate(
                        valid().format("bogus").resolvedChannel(null).build()),
                DenyReason.DISCORD_CONFIG_MISMATCH);
        // Destination is checked before permissions.
        assertDenied(
                PlayerChatWebhookGate.evaluate(
                        valid().resolvedChannel(OTHER).canTalk(false).build()),
                DenyReason.DESTINATION_MISMATCH);
    }

    @Test
    void decisionRetainsNoSecretMaterial() {
        String sentinelGuild = "999999999999999999";
        String sentinelChannel = "888888888888888888";
        Decision decision =
                PlayerChatWebhookGate.evaluate(
                        valid()
                                .approvedGuild(sentinelGuild)
                                .approvedChannel(sentinelChannel)
                                .resolvedChannel(sentinelChannel)
                                .resolvedGuild(sentinelGuild)
                                .canTalk(false)
                                .build());
        assertDenied(decision, DenyReason.PERMISSION_DENIED);
        String rendered = decision.toString() + " " + decision.denyLogLine();
        assertFalse(rendered.contains(sentinelGuild));
        assertFalse(rendered.contains(sentinelChannel));
        assertFalse(rendered.contains("B306-WEBHOOK-TEST"));
    }

    @Test
    void neutralizeMentionsNullAndBlankPassThrough() {
        assertNull(PlayerChatWebhookGate.neutralizeMentions(null));
        assertEquals("", PlayerChatWebhookGate.neutralizeMentions(""));
        String blank = "   ";
        assertSame(blank, PlayerChatWebhookGate.neutralizeMentions(blank));
    }

    @Test
    void neutralizeMentionsSplitsEveryMentionForm() {
        assertEquals("@\u200beveryone", PlayerChatWebhookGate.neutralizeMentions("@everyone"));
        assertEquals("hey @\u200bhere!", PlayerChatWebhookGate.neutralizeMentions("hey @here!"));
        assertEquals(
                "<@\u200b123456789012345678>",
                PlayerChatWebhookGate.neutralizeMentions("<@123456789012345678>"));
        assertEquals(
                "<@\u200b&123456789012345678>",
                PlayerChatWebhookGate.neutralizeMentions("<@&123456789012345678>"));
        assertEquals(
                "x @\u200beveryone y <@\u200b123> z @\u200bhere",
                PlayerChatWebhookGate.neutralizeMentions("x @everyone y <@123> z @here"));
    }

    @Test
    void neutralizeMentionsLeavesPlainTextAndEmojiUntouched() {
        assertEquals("hello world", PlayerChatWebhookGate.neutralizeMentions("hello world"));
        assertEquals(
                "hi \uD83D\uDE00 \u2764\uFE0F there",
                PlayerChatWebhookGate.neutralizeMentions("hi \uD83D\uDE00 \u2764\uFE0F there"));
        assertEquals(
                "look <:blob:123456789012345678> please",
                PlayerChatWebhookGate.neutralizeMentions("look <:blob:123456789012345678> please"));
        assertEquals(
                "look <a:dance:123456789012345678> please",
                PlayerChatWebhookGate.neutralizeMentions("look <a:dance:123456789012345678> please"));
    }

    @Test
    void neutralizeMentionsIsIdempotent() {
        String once =
                PlayerChatWebhookGate.neutralizeMentions("@everyone <@123> @here <@&456>");
        assertEquals(once, PlayerChatWebhookGate.neutralizeMentions(once));
        String already = "@\u200beveryone <@\u200b123> @\u200bhere <@\u200b&456>";
        assertEquals(already, PlayerChatWebhookGate.neutralizeMentions(already));
    }

    // --- Reflection-adapter seam tests with fake environment objects (no DiscordSRV/JDA types).

    public static final class FakeConfig {
        private final Map<String, Object> values;
        private final boolean fail;

        public FakeConfig(Map<String, Object> values, boolean fail) {
            this.values = values;
            this.fail = fail;
        }

        public boolean getBoolean(String key) {
            if (fail) {
                throw new IllegalStateException("fake-config");
            }
            Object value = values.get(key);
            if (value instanceof Boolean b) {
                return b;
            }
            throw new IllegalStateException("fake-missing");
        }

        public String getString(String key) {
            if (fail) {
                throw new IllegalStateException("fake-config");
            }
            Object value = values.get(key);
            return value instanceof String s ? s : null;
        }
    }

    public enum FakeStatus {
        CONNECTED,
        DISCONNECTED
    }

    public static final class FakeJda {
        private final FakeStatus status;

        public FakeJda(FakeStatus status) {
            this.status = status;
        }

        public FakeStatus getStatus() {
            return status;
        }
    }

    public static final class FakeMember {
        private final boolean manage;
        private final boolean fail;

        public FakeMember(boolean manage, boolean fail) {
            this.manage = manage;
            this.fail = fail;
        }

        public boolean hasPermission(Object channel, Object permission) {
            if (fail) {
                throw new IllegalStateException("fake-member");
            }
            return manage;
        }
    }

    public static final class FakeGuild {
        private final String id;
        private final FakeMember member;

        public FakeGuild(String id, FakeMember member) {
            this.id = id;
            this.member = member;
        }

        public String getId() {
            return id;
        }

        public FakeMember getSelfMember() {
            return member;
        }
    }

    public static final class FakeChannel {
        private final String id;
        private final FakeGuild guild;
        private final boolean canTalk;
        private boolean failCanTalk;
        private boolean failGetId;
        private boolean failGetGuild;

        public FakeChannel(String id, FakeGuild guild, boolean canTalk) {
            this.id = id;
            this.guild = guild;
            this.canTalk = canTalk;
        }

        public FakeChannel failCanTalk() {
            this.failCanTalk = true;
            return this;
        }

        public FakeChannel failGetId() {
            this.failGetId = true;
            return this;
        }

        public FakeChannel failGetGuild() {
            this.failGetGuild = true;
            return this;
        }

        public String getId() {
            if (failGetId) {
                throw new IllegalStateException("fake-channel");
            }
            return id;
        }

        public FakeGuild getGuild() {
            if (failGetGuild) {
                throw new IllegalStateException("fake-channel");
            }
            return guild;
        }

        public boolean canTalk() {
            if (failCanTalk) {
                throw new IllegalStateException("fake-channel");
            }
            return canTalk;
        }
    }

    public static final class FakePlugin {
        private final Object channel;
        private final Object jda;
        private final boolean failDestination;
        private boolean failGetJda;
        public boolean isReady;

        public FakePlugin(Object channel, Object jda, boolean failDestination) {
            this.channel = channel;
            this.jda = jda;
            this.failDestination = failDestination;
        }

        public FakePlugin readyFlag(boolean value) {
            this.isReady = value;
            return this;
        }

        public FakePlugin failGetJda() {
            this.failGetJda = true;
            return this;
        }

        public Object getDestinationTextChannelForGameChannelName(String name) {
            if (failDestination) {
                throw new IllegalStateException("fake-plugin");
            }
            return channel;
        }

        public Object getJda() {
            if (failGetJda) {
                throw new IllegalStateException("fake-jda");
            }
            return jda;
        }
    }

    private static FakeConfig validConfig() {
        Map<String, Object> values = new HashMap<>();
        values.put("Experiment_WebhookChatMessageDelivery", Boolean.TRUE);
        values.put("Experiment_WebhookChatMessageFormat", "%message%");
        values.put("Experiment_WebhookChatMessageUsernameFormat", "%username%");
        values.put("Experiment_WebhookChatMessageUsernameFromDiscord", Boolean.FALSE);
        values.put("Experiment_WebhookChatMessageAvatarFromDiscord", Boolean.FALSE);
        values.put("AvatarUrl", AVATAR);
        return new FakeConfig(values, false);
    }

    private static FakeChannel validChannel(boolean canTalk, boolean manage) {
        FakeGuild guild = new FakeGuild(GUILD, new FakeMember(manage, false));
        return new FakeChannel(CHANNEL, guild, canTalk);
    }

    private static FakePlugin readyPlugin(Object channel) {
        return new FakePlugin(channel, new FakeJda(FakeStatus.CONNECTED), false);
    }

    private static Decision resolve(FakeConfig config, Object plugin) {
        return PlayerChatWebhookGate.evaluateResolved(
                config, plugin, "global", GUILD, CHANNEL, PERMISSION);
    }

    @Test
    void adapterAllowsWhenEnvironmentMatches() {
        Decision decision = resolve(validConfig(), readyPlugin(validChannel(true, true)));
        assertTrue(decision.allow());
        assertTrue(decision.gateActive());
        assertNull(decision.reason());
    }

    @Test
    void adapterDeliveryFalseIsNonInterventionWithoutPlugin() {
        Map<String, Object> values = new HashMap<>();
        values.put("Experiment_WebhookChatMessageDelivery", Boolean.FALSE);
        Decision decision = resolve(new FakeConfig(values, false), null);
        assertTrue(decision.allow());
        assertFalse(decision.gateActive());
        assertEquals(DenyReason.NOT_WEBHOOK_MODE, decision.reason());
    }

    @Test
    void adapterNullOrFailingConfigDeniesUnconfirmed() {
        assertDenied(
                PlayerChatWebhookGate.evaluateResolved(
                        null, readyPlugin(validChannel(true, true)), "global", GUILD, CHANNEL, PERMISSION),
                DenyReason.GATE_UNCONFIRMED);
        assertDenied(
                resolve(new FakeConfig(Map.of(), true), readyPlugin(validChannel(true, true))),
                DenyReason.GATE_UNCONFIRMED);
    }

    @Test
    void adapterConfigMismatchDenies() {
        Map<String, Object> values = new HashMap<>();
        values.put("Experiment_WebhookChatMessageDelivery", Boolean.TRUE);
        values.put("Experiment_WebhookChatMessageFormat", "%displayname%");
        values.put("Experiment_WebhookChatMessageUsernameFormat", "%username%");
        values.put("Experiment_WebhookChatMessageUsernameFromDiscord", Boolean.FALSE);
        values.put("Experiment_WebhookChatMessageAvatarFromDiscord", Boolean.FALSE);
        values.put("AvatarUrl", AVATAR);
        assertDenied(
                resolve(new FakeConfig(values, false), readyPlugin(validChannel(true, true))),
                DenyReason.DISCORD_CONFIG_MISMATCH);
    }

    @Test
    void adapterApprovalMissingDenies() {
        assertDenied(
                PlayerChatWebhookGate.evaluateResolved(
                        validConfig(),
                        readyPlugin(validChannel(true, true)),
                        "global",
                        null,
                        CHANNEL,
                        PERMISSION),
                DenyReason.APPROVAL_MISSING);
    }

    @Test
    void adapterUnresolvedAndMismatchedDestinationsDeny() {
        assertDenied(
                resolve(validConfig(), readyPlugin(null)),
                DenyReason.DESTINATION_UNRESOLVED);
        assertDenied(
                resolve(
                        validConfig(),
                        new FakePlugin(null, new FakeJda(FakeStatus.CONNECTED), true)),
                DenyReason.DESTINATION_UNRESOLVED);
        FakeChannel wrongChannel =
                new FakeChannel(OTHER, new FakeGuild(GUILD, new FakeMember(true, false)), true);
        assertDenied(
                resolve(validConfig(), readyPlugin(wrongChannel)),
                DenyReason.DESTINATION_MISMATCH);
        FakeChannel wrongGuild =
                new FakeChannel(CHANNEL, new FakeGuild(OTHER, new FakeMember(true, false)), true);
        assertDenied(
                resolve(validConfig(), readyPlugin(wrongGuild)), DenyReason.GUILD_MISMATCH);
        assertDenied(
                resolve(validConfig(), readyPlugin(validChannel(true, true).failGetId())),
                DenyReason.DESTINATION_UNRESOLVED);
    }

    @Test
    void adapterPermissionFailuresDeny() {
        assertDenied(
                resolve(validConfig(), readyPlugin(validChannel(false, true))),
                DenyReason.PERMISSION_DENIED);
        assertDenied(
                resolve(validConfig(), readyPlugin(validChannel(true, false))),
                DenyReason.PERMISSION_DENIED);
    }

    @Test
    void adapterUnknownPermissionsDenyUnknown() {
        assertDenied(
                resolve(validConfig(), readyPlugin(validChannel(true, true).failCanTalk())),
                DenyReason.PERMISSION_UNKNOWN);
        FakeChannel manageThrows =
                new FakeChannel(
                        CHANNEL, new FakeGuild(GUILD, new FakeMember(true, true)), true);
        assertDenied(
                resolve(validConfig(), readyPlugin(manageThrows)),
                DenyReason.PERMISSION_UNKNOWN);
    }

    @Test
    void adapterJdaNotReadyDeniesUnconfirmed() {
        FakePlugin notReady =
                new FakePlugin(
                        validChannel(true, true), new FakeJda(FakeStatus.DISCONNECTED), false);
        assertDenied(resolve(validConfig(), notReady), DenyReason.GATE_UNCONFIRMED);
    }

    @Test
    void adapterDisconnectedStatusDeniesEvenWhenIsReadyTrue() {
        // A readable non-CONNECTED status is authoritative over the isReady fallback.
        FakePlugin plugin =
                new FakePlugin(
                                validChannel(true, true),
                                new FakeJda(FakeStatus.DISCONNECTED),
                                false)
                        .readyFlag(true);
        assertDenied(resolve(validConfig(), plugin), DenyReason.GATE_UNCONFIRMED);
    }

    @Test
    void adapterIsReadyFallbackAllowsOnlyWhenStatusUnobtainable() {
        // No JDA object at all: status cannot be obtained, so isReady decides.
        FakePlugin plugin =
                new FakePlugin(validChannel(true, true), null, false).readyFlag(true);
        Decision decision = resolve(validConfig(), plugin);
        assertTrue(decision.allow());
        assertTrue(decision.gateActive());
        assertNull(decision.reason());
    }

    @Test
    void adapterGetJdaFailureWithoutReadyFlagDeniesUnconfirmed() {
        FakePlugin plugin =
                new FakePlugin(validChannel(true, true), new FakeJda(FakeStatus.CONNECTED), false)
                        .failGetJda();
        assertDenied(resolve(validConfig(), plugin), DenyReason.GATE_UNCONFIRMED);
    }

    @Test
    void adapterGuildGetterFailureDeniesGuildMismatch() {
        assertDenied(
                resolve(validConfig(), readyPlugin(validChannel(true, true).failGetGuild())),
                DenyReason.GUILD_MISMATCH);
    }

    @Test
    void adapterNullSelfMemberDeniesPermissionUnknown() {
        FakeChannel channel =
                new FakeChannel(CHANNEL, new FakeGuild(GUILD, null), true);
        assertDenied(
                resolve(validConfig(), readyPlugin(channel)), DenyReason.PERMISSION_UNKNOWN);
    }

    @Test
    void neutralizeMentionsPreservesEmojiWhileSplittingMentions() {
        assertEquals(
                "hi \uD83D\uDE00 <:blob:123456789012345678> @\u200beveryone",
                PlayerChatWebhookGate.neutralizeMentions(
                        "hi \uD83D\uDE00 <:blob:123456789012345678> @everyone"));
    }

    @Test
    void liveAdapterSupplierCallCountsWhenDiscordSrvAbsent() {
        // Standard test classpath has no DiscordSRV jar: the live adapter fails closed
        // before consulting the approved-id suppliers at all.
        AtomicInteger guildCalls = new AtomicInteger();
        AtomicInteger channelCalls = new AtomicInteger();
        Decision decision =
                PlayerChatWebhookGate.evaluateLive(
                        "global",
                        () -> {
                            guildCalls.incrementAndGet();
                            return GUILD;
                        },
                        () -> {
                            channelCalls.incrementAndGet();
                            return CHANNEL;
                        });
        assertDenied(decision, DenyReason.GATE_UNCONFIRMED);
        assertEquals(0, guildCalls.get());
        assertEquals(0, channelCalls.get());
    }

    @Test
    void liveAdapterWithoutDiscordSrvFailsClosed() {
        // Standard test classpath has no DiscordSRV jar: unconfirmed must deny, never intervene-free.
        Decision decision =
                PlayerChatWebhookGate.evaluateLive("global", () -> GUILD, () -> CHANNEL);
        assertDenied(decision, DenyReason.GATE_UNCONFIRMED);
    }
}

package dev.fugu.discord.hub.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PresenceViewServiceTest {
    private static final Logger LOG = Logger.getLogger("presence-view-test");
    private static final long TTL_MS = 120_000L;

    @TempDir Path dir;

    private AtomicLong clock;
    private PresenceBridge bridge;
    private VoiceStateTracker voice;
    private PresencePrivacyStore privacy;
    private UUID viewer;
    private UUID target;

    @BeforeEach
    void setUp() {
        clock = new AtomicLong(1_700_000_000_000L);
        bridge = new PresenceBridge(TTL_MS, clock::get);
        voice = new VoiceStateTracker(TTL_MS, clock::get);
        privacy = new PresencePrivacyStore(dir.resolve("presence-privacy.yml"), LOG);
        viewer = UUID.randomUUID();
        target = UUID.randomUUID();
    }

    @Test
    void answersForTheTargetAndNeverTheViewer() {
        bridge.put(viewer, "111", PresenceBridge.DiscordPresence.DND);
        bridge.put(target, "222", PresenceBridge.DiscordPresence.ONLINE);
        PresenceViewService service = service(true);

        TabDataSlice slice = service.read(new TabQuery(viewer, target));

        assertEquals(
                "ONLINE", slice.field(TabFieldKind.PRESENCE).orElseThrow().textValue());
        assertNotEquals(
                "DND", slice.field(TabFieldKind.PRESENCE).orElseThrow().textValue());
        assertEquals(new TabQuery(viewer, target), slice.query());
        assertEquals(PresenceViewService.PROVIDER_ID, slice.providerId());
        assertTrue(service.supportedKinds().contains(TabFieldKind.PRESENCE));
        assertTrue(service.supportedKinds().contains(TabFieldKind.VOICE));
        assertFalse(service.supportedKinds().contains(TabFieldKind.AFK));
    }

    @Test
    void optedOutTargetIsHiddenWithNoPayload() {
        bridge.put(target, "222", PresenceBridge.DiscordPresence.ONLINE);
        voice.putObserved(target, VoiceStateTracker.VoiceState.IN_VOICE);
        assertTrue(privacy.setPublic(target, false));
        PresenceViewService service = service(true);

        TabDataSlice slice = service.read(new TabQuery(viewer, target));

        TabFieldValue presence = slice.field(TabFieldKind.PRESENCE).orElseThrow();
        TabFieldValue vc = slice.field(TabFieldKind.VOICE).orElseThrow();
        assertEquals(TabState.HIDDEN, presence.state());
        assertEquals(TabState.HIDDEN, vc.state());
        assertFalse(presence.hasValue());
        assertFalse(vc.hasValue());
        assertTrue(presence.text().isEmpty());
        assertTrue(presence.number().isEmpty());
        assertTrue(vc.text().isEmpty());
    }

    @Test
    void optedOutViewerDoesNotHideTheTarget() {
        bridge.put(viewer, "111", PresenceBridge.DiscordPresence.IDLE);
        bridge.put(target, "222", PresenceBridge.DiscordPresence.ONLINE);
        assertTrue(privacy.setPublic(viewer, false));
        PresenceViewService service = service(true);

        TabDataSlice slice = service.read(new TabQuery(viewer, target));

        assertEquals(
                TabState.VISIBLE,
                slice.field(TabFieldKind.PRESENCE).orElseThrow().state());
        assertEquals(
                "ONLINE", slice.field(TabFieldKind.PRESENCE).orElseThrow().textValue());
    }

    @Test
    void targetWithoutCachedStateIsUnknownNotEmpty() {
        PresenceViewService service = service(true);

        TabDataSlice slice = service.read(new TabQuery(viewer, target));

        assertEquals(
                TabState.UNKNOWN, slice.field(TabFieldKind.PRESENCE).orElseThrow().state());
        assertEquals(TabState.UNKNOWN, slice.field(TabFieldKind.VOICE).orElseThrow().state());
        assertFalse(slice.field(TabFieldKind.VOICE).orElseThrow().hasValue());
    }

    @Test
    void voiceStatesAreExplicit() {
        bridge.put(target, "222", PresenceBridge.DiscordPresence.ONLINE);
        voice.putObserved(target, VoiceStateTracker.VoiceState.IN_VOICE);
        PresenceViewService service = service(true);

        assertEquals(
                "IN_VOICE",
                service.read(new TabQuery(viewer, target))
                        .field(TabFieldKind.VOICE)
                        .orElseThrow()
                        .textValue());

        clock.addAndGet(1L);
        voice.putObserved(target, VoiceStateTracker.VoiceState.NOT_IN_VOICE);
        assertEquals(
                "NOT_IN_VOICE",
                service.read(new TabQuery(viewer, target))
                        .field(TabFieldKind.VOICE)
                        .orElseThrow()
                        .textValue());
    }

    @Test
    void unsupportedVoiceIsNotReportedAsNotInVoice() {
        voice.putObserved(target, VoiceStateTracker.VoiceState.UNSUPPORTED);
        PresenceViewService service = service(true);

        TabFieldValue vc = service.read(new TabQuery(viewer, target))
                .field(TabFieldKind.VOICE)
                .orElseThrow();

        assertEquals(TabState.UNSUPPORTED, vc.state());
        assertFalse(vc.hasValue());
    }

    @Test
    void disabledVoiceIsUnsupported() {
        PresenceViewService service = service(false);

        TabFieldValue vc = service.read(new TabQuery(viewer, target))
                .field(TabFieldKind.VOICE)
                .orElseThrow();

        assertEquals(TabState.UNSUPPORTED, vc.state());
        assertFalse(vc.hasValue());
    }

    @Test
    void expiredVoiceBecomesUnknownNotNotInVoice() {
        voice.putObserved(target, VoiceStateTracker.VoiceState.IN_VOICE);
        clock.addAndGet(TTL_MS + 1L);
        PresenceViewService service = service(true);

        TabFieldValue vc = service.read(new TabQuery(viewer, target))
                .field(TabFieldKind.VOICE)
                .orElseThrow();

        assertEquals(TabState.UNKNOWN, vc.state());
        assertFalse(vc.hasValue());
    }

    @Test
    void expiredPresenceBecomesUnknown() {
        bridge.put(target, "222", PresenceBridge.DiscordPresence.ONLINE);
        clock.addAndGet(TTL_MS + 1L);
        PresenceViewService service = service(true);

        TabFieldValue presence = service.read(new TabQuery(viewer, target))
                .field(TabFieldKind.PRESENCE)
                .orElseThrow();

        assertEquals(TabState.UNKNOWN, presence.state());
        assertFalse(presence.hasValue());
    }

    @Test
    void corruptPrivacyStoreHidesEveryone() throws Exception {
        Files.writeString(dir.resolve("presence-privacy.yml"), "presence: [unclosed\n");
        PresencePrivacyStore corrupt =
                new PresencePrivacyStore(dir.resolve("presence-privacy.yml"), LOG);
        PresenceViewService service =
                new PresenceViewService(bridge, voice, corrupt, true, TTL_MS, clock::get);

        TabDataSlice slice = service.read(new TabQuery(viewer, target));

        assertEquals(TabState.HIDDEN, slice.field(TabFieldKind.PRESENCE).orElseThrow().state());
        assertEquals(TabState.HIDDEN, slice.field(TabFieldKind.VOICE).orElseThrow().state());
    }

    @Test
    void voiceLabelsCarryNoChannelName() {
        voice.putObserved(target, VoiceStateTracker.VoiceState.IN_VOICE);
        PresenceViewService service = service(true);

        String text = service.read(new TabQuery(viewer, target))
                .field(TabFieldKind.VOICE)
                .orElseThrow()
                .textValue();

        assertEquals("IN_VOICE", text);
        assertFalse(text.toLowerCase().contains("channel"));
        assertFalse(text.contains("#"));
    }

    @Test
    void selfQueryIsStillOnlyTheTarget() {
        bridge.put(target, "222", PresenceBridge.DiscordPresence.ONLINE);
        PresenceViewService service = service(true);

        TabDataSlice slice = service.read(new TabQuery(target, target));

        assertTrue(slice.query().isSelf());
        assertEquals(
                "ONLINE", slice.field(TabFieldKind.PRESENCE).orElseThrow().textValue());
    }

    @Test
    void presenceUnknownIsNotVisibleText() {
        bridge.put(target, "222", PresenceBridge.DiscordPresence.UNKNOWN);
        PresenceViewService service = service(true);

        TabFieldValue presence = service.read(new TabQuery(viewer, target))
                .field(TabFieldKind.PRESENCE)
                .orElseThrow();

        assertEquals(TabState.UNKNOWN, presence.state());
        assertFalse(presence.hasValue());
        assertTrue(presence.text().isEmpty());
    }

    @Test
    void presenceUnknownFromObservedIsNotVisibleText() {
        bridge.putObserved(target, "222", PresenceBridge.DiscordPresence.UNKNOWN);
        PresenceViewService service = service(true);

        TabFieldValue presence = service.read(new TabQuery(viewer, target))
                .field(TabFieldKind.PRESENCE)
                .orElseThrow();

        assertEquals(TabState.UNKNOWN, presence.state());
        assertFalse(presence.hasValue());
        assertTrue(presence.text().isEmpty());
    }

    @Test
    void knownPresenceStatesStayVisibleAndNoneIsUnknownLiteral() {
        PresenceViewService service = service(true);
        for (PresenceBridge.DiscordPresence state :
                new PresenceBridge.DiscordPresence[] {
                    PresenceBridge.DiscordPresence.ONLINE,
                    PresenceBridge.DiscordPresence.IDLE,
                    PresenceBridge.DiscordPresence.DND,
                    PresenceBridge.DiscordPresence.OFFLINE
                }) {
            bridge.put(target, "222", state);
            TabFieldValue presence = service.read(new TabQuery(viewer, target))
                    .field(TabFieldKind.PRESENCE)
                    .orElseThrow();
            assertEquals(TabState.VISIBLE, presence.state(), state.name());
            assertEquals(state.name(), presence.textValue(), state.name());
            assertNotEquals("UNKNOWN", presence.textValue());
        }
    }

    @Test
    void noVisiblePresenceValueEqualsUnknownLiteral() {
        bridge.put(target, "222", PresenceBridge.DiscordPresence.UNKNOWN);
        PresenceViewService service = service(true);

        TabFieldValue presence = service.read(new TabQuery(viewer, target))
                .field(TabFieldKind.PRESENCE)
                .orElseThrow();

        assertFalse(presence.hasValue() && "UNKNOWN".equals(presence.textValue()));
    }

    @Test
    void voiceUnsupportedIsNotConvertedToUnknown() {
        voice.putObserved(target, VoiceStateTracker.VoiceState.UNSUPPORTED);
        PresenceViewService service = service(true);

        TabFieldValue vc = service.read(new TabQuery(viewer, target))
                .field(TabFieldKind.VOICE)
                .orElseThrow();

        assertEquals(TabState.UNSUPPORTED, vc.state());
        assertNotEquals(TabState.UNKNOWN, vc.state());
    }

    private PresenceViewService service(boolean voiceEnabled) {
        return new PresenceViewService(
                bridge, voice, privacy, voiceEnabled, TTL_MS, clock::get);
    }
}

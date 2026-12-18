package dev.fugu.discord.hub.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class DiscordSrvVoiceLookupTest {
    private static final Logger LOG = Logger.getLogger("voice-lookup-test");

    @Test
    void blankDiscordIdIsUnknown() {
        DiscordSrvVoiceLookup lookup = new DiscordSrvVoiceLookup(LOG);
        assertEquals(DiscordSrvVoiceLookup.Probe.UNKNOWN, lookup.lookup(null));
        assertEquals(DiscordSrvVoiceLookup.Probe.UNKNOWN, lookup.lookup(""));
        assertEquals(DiscordSrvVoiceLookup.Probe.UNKNOWN, lookup.lookup("   "));
    }

    @Test
    void missingDiscordSrvIsUnknownNotNotInVoice() {
        // DiscordSRV is compileOnly, so the class is absent from the test runtime.
        DiscordSrvVoiceLookup lookup = new DiscordSrvVoiceLookup(LOG);
        assertEquals(DiscordSrvVoiceLookup.Probe.UNKNOWN, lookup.lookup("606298990576664596"));
    }

    @Test
    void nullChannelIsOnlyNotInVoiceAfterASuccessfulCall() {
        assertEquals(
                DiscordSrvVoiceLookup.Probe.NOT_IN_VOICE,
                DiscordSrvVoiceLookup.fromChannel(false));
    }

    @Test
    void presentChannelIsInVoice() {
        assertEquals(
                DiscordSrvVoiceLookup.Probe.IN_VOICE,
                DiscordSrvVoiceLookup.fromChannel(true));
    }

    @Test
    void unprovenChannelIsUnknown() {
        assertEquals(
                DiscordSrvVoiceLookup.Probe.UNKNOWN,
                DiscordSrvVoiceLookup.fromChannel(null));
    }
}

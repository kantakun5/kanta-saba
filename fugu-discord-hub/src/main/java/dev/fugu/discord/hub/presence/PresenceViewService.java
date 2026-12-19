package dev.fugu.discord.hub.presence;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * TAB read-only provider for Discord presence and voice state.
 *
 * <p>It answers only for {@link TabQuery#targetId()}; the viewer id is never substituted and a
 * viewer-scoped relational value is not built here. Every value comes from the 30 second poll's
 * caches, so a TAB cycle never calls JDA or the Discord API.
 *
 * <p>When the target opted out, both fields are {@code HIDDEN} with no payload. When a value is
 * missing the state is {@code UNKNOWN}, and voice "not in channel" is never guessed.
 */
public final class PresenceViewService implements TabDataSource {
    public static final String PROVIDER_ID = "discord";
    private static final Set<TabFieldKind> KINDS =
            Set.of(TabFieldKind.PRESENCE, TabFieldKind.VOICE);

    private final PresenceBridge presence;
    private final VoiceStateTracker voice;
    private final PresencePrivacyStore privacy;
    private final boolean voiceEnabled;
    private final long ttlMillis;
    private final LongSupplier clock;

    public PresenceViewService(
            PresenceBridge presence,
            VoiceStateTracker voice,
            PresencePrivacyStore privacy,
            boolean voiceEnabled,
            long ttlMillis,
            LongSupplier clock) {
        this.presence = Objects.requireNonNull(presence, "presence");
        this.voice = Objects.requireNonNull(voice, "voice");
        this.privacy = Objects.requireNonNull(privacy, "privacy");
        this.voiceEnabled = voiceEnabled;
        this.ttlMillis = Math.max(1L, ttlMillis);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public Set<TabFieldKind> supportedKinds() {
        return KINDS;
    }

    @Override
    public TabDataSlice read(TabQuery query) {
        Objects.requireNonNull(query, "query");
        long now = clock.getAsLong();
        UUID target = query.targetId();
        try {
            if (!privacy.isPublic(target)) {
                return new TabDataSlice(
                        query,
                        PROVIDER_ID,
                        List.of(
                                TabFieldValue.hidden(TabFieldKind.PRESENCE, now),
                                TabFieldValue.hidden(TabFieldKind.VOICE, now)),
                        now);
            }
            return new TabDataSlice(
                    query,
                    PROVIDER_ID,
                    List.of(presenceField(target, now), voiceField(target, now)),
                    now);
        } catch (RuntimeException ex) {
            // A provider must not throw into the TAB snapshot loop.
            return new TabDataSlice(
                    query,
                    PROVIDER_ID,
                    List.of(
                            TabFieldValue.unavailable(TabFieldKind.PRESENCE, now),
                            TabFieldValue.unavailable(TabFieldKind.VOICE, now)),
                    now);
        }
    }

    private TabFieldValue presenceField(UUID target, long now) {
        Optional<PresenceBridge.Entry> entry = presence.get(target);
        if (entry.isEmpty() || !fresh(entry.get().updatedAtMillis(), now)) {
            return TabFieldValue.unknown(TabFieldKind.PRESENCE, now);
        }
        PresenceBridge.DiscordPresence presenceState = entry.get().presence();
        // UNKNOWN means "not proven" - never expose the literal "UNKNOWN" as VISIBLE
        // text, and never disguise it as OFFLINE.
        if (presenceState == null
                || presenceState == PresenceBridge.DiscordPresence.UNKNOWN) {
            return TabFieldValue.unknown(TabFieldKind.PRESENCE, now);
        }
        return TabFieldValue.visibleText(
                TabFieldKind.PRESENCE, presenceState.name(), entry.get().updatedAtMillis());
    }

    private TabFieldValue voiceField(UUID target, long now) {
        if (!voiceEnabled) {
            return TabFieldValue.unsupported(TabFieldKind.VOICE, now);
        }
        Optional<VoiceStateTracker.Entry> entry = voice.get(target);
        if (entry.isEmpty() || !fresh(entry.get().updatedAtMillis(), now)) {
            return TabFieldValue.unknown(TabFieldKind.VOICE, now);
        }
        VoiceStateTracker.VoiceState state = entry.get().state();
        return switch (state) {
            case IN_VOICE, NOT_IN_VOICE ->
                    TabFieldValue.visibleText(
                            TabFieldKind.VOICE, state.name(), entry.get().updatedAtMillis());
            case UNSUPPORTED -> TabFieldValue.unsupported(TabFieldKind.VOICE, now);
            case UNKNOWN -> TabFieldValue.unknown(TabFieldKind.VOICE, now);
        };
    }

    private boolean fresh(long updatedAtMillis, long now) {
        long age = now - updatedAtMillis;
        return age >= 0 && age <= ttlMillis;
    }
}

package dev.fugu.tv.catalog;

import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.media.TvMediaUrlParser;
import dev.fugu.tv.core.protocol.TvQueueAction;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * Approved-local preset ledger plus unverified-external classification
 * (design sections 2.2 / 5.1). Wave 2A carries metadata only: no media bytes
 * are read, decoded or served, and no DNS / HTTP / external process is used.
 *
 * <ul>
 *   <li>Well-formed but unregistered {@code DIRECT_MEDIA} ids are rejected with
 *       {@link TvRejectionCode#UNAPPROVED_LOCAL_MEDIA} (no write).</li>
 *   <li>{@code YOUTUBE} / {@code NICO_NICO} structured ids are classified
 *       {@code UNVERIFIED} / {@code UNKNOWN} / {@code durationSec=0} (never a
 *       known duration, never seekable, never auto-advance eligible).</li>
 *   <li>Pasted HTTPS YouTube / NicoNico URLs (any source containing
 *       {@code "://"}) are parsed with the pure {@link TvMediaUrlParser}
 *       (no DNS / HTTP access) and, when the parser yields a
 *       {@code YOUTUBE} / {@code NICO_NICO} candidate with a valid structured
 *       id, accepted as {@code UNVERIFIED} / {@code UNKNOWN} /
 *       {@code durationSec=0} with the parser's {@code liveHint} preserved.
 *       Only the normalized video id is stored — the raw pasted URL is never
 *       kept in the view, title or response. Every other {@code "://"}
 *       source ({@code http}, unknown host, non-443 port, userinfo, invalid
 *       id, or an external direct MP4/WebM link) is
 *       {@link TvRejectionCode#INVALID_FRAME}; external direct-media links
 *       stay unregistered local media under the existing policy.</li>
 *   <li>When public history is wired and effectively enabled, {@link #homeViews}
 *       appends shared-history rows after the presets (B-234b-2).</li>
 * </ul>
 */
public final class TvCatalogService {

    /** One approved local preset. Metadata only; the MP4 body is never required in Wave 2A. */
    public record Preset(
            String normalizedId,
            String fixtureVersion,
            String expectedMediaFile,
            String expectedMediaSha256,
            String title,
            long durationSec,
            boolean liveHint) {}

    /**
     * Classification result. Exactly one of {@code view} / {@code rejection} is non-null.
     * {@code knownDuration} is true only for approved local presets.
     */
    public record Classification(TvSharedMediaView view, TvRejectionCode rejection, boolean knownDuration) {
        public boolean accepted() {
            return view != null;
        }

        public static Classification accepted(TvSharedMediaView view, boolean knownDuration) {
            return new Classification(view, null, knownDuration);
        }

        public static Classification rejected(TvRejectionCode code) {
            return new Classification(null, code, false);
        }
    }

    public static final String FIXTURE_ID = "fixture.b234a.sync-test-10s";
    public static final String FIXTURE_SHA256 =
            "afc4dc6a3450aaacaca8a4c78d799c59bff89fb61ddd8b4580495a80caa9df3b";

    /** The Wave 2A approved local preset ledger (B-234a verified metadata, pinned). */
    public static final Map<String, Preset> APPROVED_LOCAL_PRESETS = Map.of(
            FIXTURE_ID,
            new Preset(FIXTURE_ID, "b234a-v4", "fugu-tv-sync-test-10s.mp4", FIXTURE_SHA256,
                    "B-234a sync test fixture", 10L, false));

    private final Map<String, Preset> presets;
    private final TvPublicHistoryStore publicHistoryStore;
    private final BooleanSupplier publicHistoryEnabled;
    private final IntSupplier publicHistoryMaxEntries;
    private final IntSupplier publicHistoryRetentionDays;
    private final LongSupplier clockMs;

    public TvCatalogService() {
        this(APPROVED_LOCAL_PRESETS, null, null,
                () -> TvPublicHistoryStore.DEFAULT_MAX_ENTRIES,
                () -> TvPublicHistoryStore.DEFAULT_RETENTION_DAYS, System::currentTimeMillis);
    }

    public TvCatalogService(Map<String, Preset> presets) {
        this(presets, null, null,
                () -> TvPublicHistoryStore.DEFAULT_MAX_ENTRIES,
                () -> TvPublicHistoryStore.DEFAULT_RETENTION_DAYS, System::currentTimeMillis);
    }

    /**
     * Full constructor with shared public-history exposure (B-234b-2). The home
     * shelf reads only the store's writer-warmed in-memory snapshot
     * ({@link TvPublicHistoryStore#cachedRecent}) and never touches the DB from
     * the calling (main) thread. Any null history component (or an enabled
     * supplier returning false) reproduces the preset-only home shelf exactly.
     */
    public TvCatalogService(Map<String, Preset> presets,
                            TvPublicHistoryStore publicHistoryStore,
                            BooleanSupplier publicHistoryEnabled,
                            IntSupplier publicHistoryMaxEntries,
                            IntSupplier publicHistoryRetentionDays,
                            LongSupplier clockMs) {
        this.presets = presets == null ? Map.of() : Map.copyOf(presets);
        this.publicHistoryStore = publicHistoryStore;
        this.publicHistoryEnabled = publicHistoryEnabled;
        this.publicHistoryMaxEntries = publicHistoryMaxEntries;
        this.publicHistoryRetentionDays = publicHistoryRetentionDays;
        this.clockMs = clockMs;
    }

    public Optional<Preset> findApprovedLocal(String normalizedId) {
        if (normalizedId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(presets.get(normalizedId));
    }

    public List<Preset> approvedPresets() {
        return presets.values().stream().sorted((a, b) -> a.normalizedId().compareTo(b.normalizedId())).toList();
    }

    /**
     * Shared views for the home shelf: approved presets first (same order and
     * query filter as Wave 2A), then — only when public history is effectively
     * enabled and fully wired — newest-first shared-history rows matching the
     * query, excluding ids already returned as presets. The history part is
     * served from the store's in-memory snapshot only (no DB access on this
     * thread); history failures never break the shelf: the preset-only result
     * is returned instead.
     */
    public List<TvSharedMediaView> homeViews(String queryOrEmpty) {
        String q = queryOrEmpty == null ? "" : queryOrEmpty.trim().toLowerCase(java.util.Locale.ROOT);
        List<TvSharedMediaView> out = new ArrayList<>();
        Set<String> presetIds = new HashSet<>();
        for (Preset p : approvedPresets()) {
            if (!q.isBlank()
                    && !p.normalizedId().toLowerCase(java.util.Locale.ROOT).contains(q)
                    && !p.title().toLowerCase(java.util.Locale.ROOT).contains(q)) {
                continue;
            }
            out.add(viewOf(p, p.title()));
            presetIds.add(p.normalizedId());
        }
        appendPublicHistory(out, presetIds, queryOrEmpty);
        return List.copyOf(out);
    }

    private void appendPublicHistory(List<TvSharedMediaView> out, Set<String> presetIds, String queryOrEmpty) {
        if (publicHistoryEnabled == null || publicHistoryStore == null) {
            return;
        }
        try {
            if (!publicHistoryEnabled.getAsBoolean()) {
                return;
            }
            int maxEntries = publicHistoryMaxEntries == null
                    ? TvPublicHistoryStore.DEFAULT_MAX_ENTRIES
                    : publicHistoryMaxEntries.getAsInt();
            int retentionDays = publicHistoryRetentionDays == null
                    ? TvPublicHistoryStore.DEFAULT_RETENTION_DAYS
                    : publicHistoryRetentionDays.getAsInt();
            long nowMs = clockMs == null ? System.currentTimeMillis() : clockMs.getAsLong();
            for (TvSharedMediaView view : publicHistoryStore.cachedRecent(
                    queryOrEmpty, maxEntries, retentionDays, nowMs)) {
                if (view != null && !presetIds.contains(view.normalizedId())) {
                    out.add(view);
                }
            }
        } catch (Exception ignored) {
            // Best-effort exposure: a history failure must not break the home shelf.
        }
    }

    public TvSharedMediaView viewOf(Preset preset, String titleHintOrEmpty) {
        String title = titleHintOrEmpty == null || titleHintOrEmpty.isBlank()
                ? preset.title() : titleHintOrEmpty;
        return new TvSharedMediaView(
                preset.normalizedId(),
                TvMediaReference.ServiceCandidate.DIRECT_MEDIA,
                title,
                preset.durationSec(),
                "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC,
                TvMediaReference.Seekability.SEEKABLE,
                preset.liveHint());
    }

    /**
     * Classifies a structured enqueue/play request. Pure and offline: performs
     * no DNS, HTTP, socket or process access for any candidate.
     */
    public Classification classify(TvMediaReference.ServiceCandidate candidate, String normalizedId,
            String titleHintOrEmpty) {
        if (candidate == null || normalizedId == null || normalizedId.isBlank()
                || normalizedId.contains("://")) {
            return Classification.rejected(TvRejectionCode.INVALID_FRAME);
        }
        try {
            TvQueueAction.validateStructuredMediaId(candidate, normalizedId);
        } catch (IllegalArgumentException e) {
            return Classification.rejected(TvRejectionCode.INVALID_FRAME);
        }
        return switch (candidate) {
            case DIRECT_MEDIA -> findApprovedLocal(normalizedId)
                    .map(p -> Classification.accepted(viewOf(p, titleHintOrEmpty), true))
                    .orElseGet(() -> Classification.rejected(TvRejectionCode.UNAPPROVED_LOCAL_MEDIA));
            case YOUTUBE, NICO_NICO -> Classification.accepted(new TvSharedMediaView(
                    normalizedId,
                    candidate,
                    titleHintOrEmpty == null ? "" : titleHintOrEmpty,
                    0L,
                    "",
                    TvMediaReference.AccessStatus.UNVERIFIED,
                    TvMediaReference.Seekability.UNKNOWN,
                    false), false);
            case UNKNOWN -> Classification.rejected(TvRejectionCode.INVALID_FRAME);
        };
    }

    /**
     * Parses the command-surface source syntax: {@code youtube:<id>},
     * {@code nico:<id>}, a bare local id, or a pasted HTTPS YouTube /
     * NicoNico URL. A source containing {@code "://"} is parsed with
     * {@link TvMediaUrlParser} (pure shape parsing — no DNS or HTTP access);
     * anything the parser cannot accept as a YouTube / NicoNico video
     * (including external direct-media links) is
     * {@link TvRejectionCode#INVALID_FRAME}. The raw URL itself is never
     * propagated into the accepted view.
     */
    public Classification classifyCommandSource(String source, String titleHintOrEmpty) {
        if (source == null || source.isBlank()) {
            return Classification.rejected(TvRejectionCode.INVALID_FRAME);
        }
        String s = source.trim();
        if (s.contains("://")) {
            var ref = TvMediaUrlParser.parse(s);
            if (ref.isEmpty()) {
                return Classification.rejected(TvRejectionCode.INVALID_FRAME);
            }
            var parsed = ref.get();
            var candidate = parsed.serviceCandidate();
            if (candidate != TvMediaReference.ServiceCandidate.YOUTUBE
                    && candidate != TvMediaReference.ServiceCandidate.NICO_NICO) {
                return Classification.rejected(TvRejectionCode.INVALID_FRAME);
            }
            try {
                TvQueueAction.validateStructuredMediaId(candidate, parsed.normalizedId());
            } catch (IllegalArgumentException e) {
                return Classification.rejected(TvRejectionCode.INVALID_FRAME);
            }
            return Classification.accepted(new TvSharedMediaView(
                    parsed.normalizedId(),
                    candidate,
                    titleHintOrEmpty == null ? "" : titleHintOrEmpty,
                    0L,
                    "",
                    TvMediaReference.AccessStatus.UNVERIFIED,
                    TvMediaReference.Seekability.UNKNOWN,
                    parsed.liveHint()), false);
        }
        if (s.startsWith("youtube:")) {
            return classify(TvMediaReference.ServiceCandidate.YOUTUBE, s.substring("youtube:".length()), titleHintOrEmpty);
        }
        if (s.startsWith("nico:") || s.startsWith("niconico:")) {
            int colon = s.indexOf(':');
            return classify(TvMediaReference.ServiceCandidate.NICO_NICO, s.substring(colon + 1), titleHintOrEmpty);
        }
        return classify(TvMediaReference.ServiceCandidate.DIRECT_MEDIA, s, titleHintOrEmpty);
    }
}

package dev.fugu.tv.catalog;

import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvQueueAction;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
 *   <li>Malformed ids (including any {@code "://"} raw URL) are
 *       {@link TvRejectionCode#INVALID_FRAME}.</li>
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

    public TvCatalogService() {
        this(APPROVED_LOCAL_PRESETS);
    }

    public TvCatalogService(Map<String, Preset> presets) {
        this.presets = presets == null ? Map.of() : Map.copyOf(presets);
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

    /** Shared views for the home shelf: approved presets only (Wave 2A has no external catalog). */
    public List<TvSharedMediaView> homeViews(String queryOrEmpty) {
        String q = queryOrEmpty == null ? "" : queryOrEmpty.trim().toLowerCase(java.util.Locale.ROOT);
        List<TvSharedMediaView> out = new ArrayList<>();
        for (Preset p : approvedPresets()) {
            if (!q.isBlank()
                    && !p.normalizedId().toLowerCase(java.util.Locale.ROOT).contains(q)
                    && !p.title().toLowerCase(java.util.Locale.ROOT).contains(q)) {
                continue;
            }
            out.add(viewOf(p, p.title()));
        }
        return List.copyOf(out);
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

    /** Parses the command-surface source syntax: {@code youtube:<id>}, {@code nico:<id>} or a bare local id. */
    public Classification classifyCommandSource(String source, String titleHintOrEmpty) {
        if (source == null || source.isBlank()) {
            return Classification.rejected(TvRejectionCode.INVALID_FRAME);
        }
        String s = source.trim();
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

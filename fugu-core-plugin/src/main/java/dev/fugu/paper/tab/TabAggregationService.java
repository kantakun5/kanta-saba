package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabDataMerger;
import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabDirectory;
import dev.fugu.api.tab.TabDirectoryEntry;
import dev.fugu.api.tab.TabDirectoryLookup;
import dev.fugu.api.tab.TabDirectoryStatus;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabPlayerSummary;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabState;
import dev.fugu.api.tab.TabWireFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Aggregates every plugin's {@link TabDataSource} for exactly one target and builds the post-masking
 * models (B-134 §8.4).
 *
 * <p>All reads here are memory reads: the provider list, the snapshot and each provider's slice are
 * already in memory. The detail path may additionally consult {@link TabDirectory}, which is a DB
 * read, so it must be called from a command/main-thread path, never from a TAB placeholder.
 *
 * <p>Row fields ({@link #ROW_KINDS}) never include cash or lifetime XP. Detail-only values are only
 * produced by {@link #detailLine(String, UUID, List)}.
 */
public final class TabAggregationService {
    /** Fields that may appear on an all-player row. Detail-only kinds are deliberately absent. */
    public static final List<TabFieldKind> ROW_KINDS =
            List.of(
                    TabFieldKind.PRESENCE,
                    TabFieldKind.VOICE,
                    TabFieldKind.AFK,
                    TabFieldKind.COORDINATES,
                    TabFieldKind.COMBAT_CLASS,
                    TabFieldKind.JOBS_PRIMARY,
                    TabFieldKind.JOBS_DETAIL,
                    TabFieldKind.COOP);

    /** Fields in a hover/detail response, in {@link TabFieldKind} declaration (wire) order. */
    public static final List<TabFieldKind> DETAIL_KINDS = List.of(TabFieldKind.values());

    private final TabProviderRegistry providers;
    private final TabSnapshotView snapshots;
    private final TabDirectory directory;
    private final int currencyScale;
    private final Predicate<UUID> canSeeVanished;

    public TabAggregationService(
            TabProviderRegistry providers,
            TabSnapshotView snapshots,
            TabDirectory directory,
            int currencyScale) {
        this(providers, snapshots, directory, currencyScale, viewerId -> false);
    }

    public TabAggregationService(
            TabProviderRegistry providers,
            TabSnapshotView snapshots,
            TabDirectory directory,
            int currencyScale,
            Predicate<UUID> canSeeVanished) {
        this.providers = providers;
        this.snapshots = snapshots;
        this.directory = directory;
        this.currencyScale = currencyScale;
        this.canSeeVanished = canSeeVanished != null ? canSeeVanished : viewerId -> false;
    }

    public List<TabDataSource> providers() {
        return providers.current();
    }

    /** Snapshot concealment fact for the trade bridge (vanish/spectator metadata). */
    boolean isConcealed(UUID targetId) {
        return snapshots.snapshot().row(targetId).map(TabSnapshot.Row::concealed).orElse(false);
    }

    /** Whether the target has any row in the current snapshot (trade bridge fail-closed check). */
    boolean hasSnapshotRow(UUID targetId) {
        return snapshots.snapshot().row(targetId).isPresent();
    }

    /** Whether this viewer holds see-vanished privilege; package-private for the trade bridge. */
    boolean viewerCanSeeVanished(UUID viewerId) {
        return canSeeVanished(viewerId);
    }

    /**
     * Merges provider slices for one query. {@link TabDataMerger} drops slices whose query differs,
     * so a viewer-scoped provider can never leak into a target row. Missing kinds become
     * UNAVAILABLE when no provider advertises them, and UNKNOWN when a provider exists but has no
     * value yet.
     *
     * <p>A provider is only asked when it advertises at least one kind in {@code requiredKinds}.
     * A row therefore never reads the cash or lifetime-XP provider, and a provider that returns
     * extra kinds has them filtered out before the merge.
     */
    public List<TabFieldValue> merge(TabQuery query, List<TabFieldKind> requiredKinds) {
        long now = System.currentTimeMillis();
        EnumSet<TabFieldKind> required = EnumSet.noneOf(TabFieldKind.class);
        if (requiredKinds != null) {
            for (TabFieldKind kind : requiredKinds) {
                if (kind != null) {
                    required.add(kind);
                }
            }
        }
        List<TabDataSlice> slices = new ArrayList<>();
        EnumSet<TabFieldKind> supplied = EnumSet.noneOf(TabFieldKind.class);
        EnumSet<TabFieldKind> advertised = EnumSet.noneOf(TabFieldKind.class);
        for (TabDataSource source : providers.current()) {
            try {
                Set<TabFieldKind> supported = source.supportedKinds();
                if (supported != null) {
                    advertised.addAll(supported);
                }
                // Do not touch a provider that cannot contribute any requested kind. This keeps
                // detail-only providers (cash, lifetime XP) out of the all-player row path.
                if (supported == null || Collections.disjoint(supported, required)) {
                    continue;
                }
                TabDataSlice slice = source.read(query);
                if (slice == null || !query.equals(slice.query())) {
                    // A wrong-query slice is dropped here as well as inside the merger.
                    continue;
                }
                List<TabFieldValue> kept = new ArrayList<>(slice.fields().size());
                for (TabFieldValue field : slice.fields()) {
                    if (required.contains(field.kind())) {
                        kept.add(field);
                    }
                }
                if (kept.isEmpty()) {
                    continue;
                }
                slices.add(
                        new TabDataSlice(
                                query, slice.providerId(), kept, slice.builtAtEpochMs()));
                for (TabFieldValue field : kept) {
                    supplied.add(field.kind());
                }
            } catch (RuntimeException | LinkageError ex) {
                // A provider must not throw; skip it and let the merger fill the missing state.
            }
        }
        List<TabFieldValue> merged =
                TabDataMerger.mergeFields(query, slices, requiredKinds, TabState.UNKNOWN, now);
        List<TabFieldValue> out = new ArrayList<>(merged.size());
        for (TabFieldValue field : merged) {
            if (!supplied.contains(field.kind())
                    && !advertised.contains(field.kind())
                    && field.state() == TabState.UNKNOWN) {
                out.add(TabFieldValue.unavailable(field.kind(), now));
            } else {
                out.add(field);
            }
        }
        return List.copyOf(out);
    }

    /** Post-masking summary for an online target, or empty when the target is not in the snapshot. */
    public Optional<TabPlayerSummary> onlineSummary(TabQuery query) {
        long now = System.currentTimeMillis();
        TabSnapshot snapshot = snapshots.snapshot();
        Optional<TabSnapshot.Row> row = snapshot.row(query.targetId());
        if (row.isEmpty() || row.orElseThrow().concealed()) {
            return Optional.empty();
        }
        List<TabFieldValue> fields = merge(query, DETAIL_KINDS);
        return Optional.of(
                new TabPlayerSummary(
                        query.targetId(), row.orElseThrow().name(), true, 0L, fields, now));
    }

    /**
     * Detail summary for a target.
     *
     * <p>If the target is online (present in the snapshot) but concealed (spectator / vanish / OP
     * invisible), viewers without {@code see-vanished} permission receive exactly the offline
     * directory response (including its empty result on a directory miss/unavailable, so the
     * concealed case is indistinguishable from offline) and detail lookup cannot act as a presence
     * oracle. Viewers with {@code see-vanished} permission still see {@code online = true} with
     * every field HIDDEN, and so does the concealed player viewing themselves (self is exempt:
     * knowing your own forced-hidden state is not an oracle for anyone else). Concealed players
     * are never added back to the public row ({@link #rowLine(TabQuery)} stays empty).
     *
     * <p>Directory lookups may block on the SQLite writer: command/main thread only.
     */
    public Optional<TabPlayerSummary> summary(TabQuery query) {
        if (query == null) {
            return Optional.empty();
        }
        Optional<TabPlayerSummary> online = onlineSummary(query);
        if (online.isPresent()) {
            return online;
        }
        UUID targetId = query.targetId();
        Optional<TabSnapshot.Row> onlineRow = snapshots.snapshot().row(targetId);
        if (onlineRow.isPresent()
                && (canSeeVanished(query.viewerId()) || query.viewerId().equals(targetId))) {
            return Optional.of(concealedSummary(targetId, onlineRow.orElseThrow().name(), true));
        }
        // Unprivileged concealed targets (and genuinely offline targets) get only the directory
        // answer; there is no concealed-specific fallback shape to distinguish them by.
        return offlineDirectorySummary(targetId);
    }

    private Optional<TabPlayerSummary> offlineDirectorySummary(UUID targetId) {
        if (directory == null) {
            return Optional.empty();
        }
        TabDirectoryLookup lookup = directory.lookup(targetId);
        if (lookup.status() != TabDirectoryStatus.OK) {
            return Optional.empty();
        }
        TabDirectoryEntry entry = lookup.entry().orElseThrow();
        return Optional.of(
                new TabPlayerSummary(
                        entry.playerId(),
                        entry.currentName(),
                        false,
                        entry.lastSeenEpochMs(),
                        List.of(),
                        System.currentTimeMillis()));
    }

    private boolean canSeeVanished(UUID viewerId) {
        if (viewerId == null) {
            return false;
        }
        try {
            return canSeeVanished.test(viewerId);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /**
     * Concealed summary: every value masked, exposed only to the player themselves or
     * see-vanished viewers.
     */
    private static TabPlayerSummary concealedSummary(UUID targetId, String name, boolean online) {
        long now = System.currentTimeMillis();
        List<TabFieldValue> fields = new ArrayList<>(DETAIL_KINDS.size());
        for (TabFieldKind kind : DETAIL_KINDS) {
            fields.add(TabFieldValue.hidden(kind, now));
        }
        return new TabPlayerSummary(targetId, name, online, 0L, fields, now);
    }

    /** Self-view convenience. Commands that act for a viewer should pass the full {@link TabQuery}. */
    public Optional<TabPlayerSummary> summary(UUID targetId) {
        return targetId == null ? Optional.empty() : summary(new TabQuery(targetId, targetId));
    }

    /**
     * One safe {@code FGT1|detail|...} line for B-135. The nonce is validated by the wire format;
     * invalid input yields empty rather than a thrown exception on a command path.
     */
    public Optional<String> detailLine(String nonce, TabQuery query, List<TabFieldKind> kinds) {
        Optional<TabPlayerSummary> summary = summary(query);
        if (summary.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(TabWireFormat.encodeDetail(nonce, summary.orElseThrow(), kinds));
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    /** Detail response with the full field set, for tests and admin debug. */
    public Optional<String> detailLine(String nonce, TabQuery query) {
        return detailLine(nonce, query, DETAIL_KINDS);
    }

    public Optional<String> detailLine(String nonce, UUID targetId) {
        return detailLine(nonce, new TabQuery(targetId, targetId));
    }

    /**
     * Row text for {@code %fugutab_row%}. Empty for an offline or concealed target. Segments are
     * the visible row fields only, separated by one space; the layout/colours belong to TAB and the
     * design owner.
     */
    public String rowLine(TabQuery query) {
        TabSnapshot snapshot = snapshots.snapshot();
        Optional<TabSnapshot.Row> target = snapshot.row(query.targetId());
        if (target.isEmpty() || target.orElseThrow().concealed()) {
            return "";
        }
        List<TabFieldValue> fields = merge(query, ROW_KINDS);
        StringBuilder sb = new StringBuilder(96);
        sb.append(target.orElseThrow().name());
        for (TabFieldKind kind : ROW_KINDS) {
            TabFieldValue field = find(fields, kind);
            String text = segment(field, fields);
            if (!text.isEmpty()) {
                sb.append(' ').append(text);
            }
        }
        String line = sb.toString();
        return line.length() > 128 ? line.substring(0, 128) : line;
    }

    /** One named row field for {@code %fugutab_..._<name>%}. Unknown names yield empty. */
    public String rowField(TabQuery query, String fieldName) {
        TabFieldKind kind = rowKind(fieldName);
        if (kind == null) {
            return "";
        }
        TabSnapshot snapshot = snapshots.snapshot();
        Optional<TabSnapshot.Row> target = snapshot.row(query.targetId());
        if (target.isEmpty() || target.orElseThrow().concealed()) {
            return "";
        }
        List<TabFieldValue> fields = merge(query, ROW_KINDS);
        return segment(find(fields, kind), fields);
    }

    /** Maps a placeholder suffix to a row-safe kind. Detail-only kinds are intentionally rejected. */
    public static TabFieldKind rowKind(String fieldName) {
        if (fieldName == null) {
            return null;
        }
        return switch (fieldName.strip().toLowerCase(Locale.ROOT)) {
            case "presence", "discord" -> TabFieldKind.PRESENCE;
            case "vc", "voice" -> TabFieldKind.VOICE;
            case "afk" -> TabFieldKind.AFK;
            case "coords", "coordinates", "location" -> TabFieldKind.COORDINATES;
            case "class", "combat" -> TabFieldKind.COMBAT_CLASS;
            case "jobs", "job" -> TabFieldKind.JOBS_PRIMARY;
            case "coop" -> TabFieldKind.COOP;
            default -> null;
        };
    }

    private String segment(TabFieldValue value, List<TabFieldValue> all) {
        if (value == null) {
            return "";
        }
        if (value.kind() == TabFieldKind.JOBS_PRIMARY) {
            return safe(
                    TabFieldText.jobsLine(
                            value, find(all, TabFieldKind.JOBS_DETAIL), currencyScale));
        }
        if (value.kind() == TabFieldKind.JOBS_DETAIL) {
            return "";
        }
        return safe(TabFieldText.display(value, currencyScale));
    }

    /**
     * A provider value goes into TAB text, so apply the same separator / control-character rules as
     * the wire format. This is display hygiene, not masking; masking already happened in the
     * provider.
     */
    private static String safe(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        return TabWireFormat.sanitizeFieldText(raw);
    }


    private static TabFieldValue find(List<TabFieldValue> fields, TabFieldKind kind) {
        for (TabFieldValue field : fields) {
            if (field.kind() == kind) {
                return field;
            }
        }
        return null;
    }
}

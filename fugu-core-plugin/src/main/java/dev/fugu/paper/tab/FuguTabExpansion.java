package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabQuery;
import java.util.List;
import java.util.UUID;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * PlaceholderAPI expansion {@code fugutab} (B-134 L-8 / T-2).
 *
 * <p>B-134-0 measured the real behaviour: a normal placeholder on a TAB row receives the <b>row's
 * player</b> (the target), while header/footer receive the viewer. {@code %sync:} is unnecessary and
 * forbidden here. So this expansion answers only for the player argument, and no viewer-specific
 * value is ever substituted.
 *
 * <p>Supported placeholders:
 *
 * <ul>
 *   <li>{@code %fugutab_row%} — the row text for that player.
 *   <li>{@code %fugutab_row_<field>%} — one row field: presence, vc, afk, coords, class, jobs.
 *   <li>{@code %fugutab_name%} — the player's name.
 * </ul>
 *
 * <p>Co-op is hidden until its definition is decided, so no relational placeholder is registered.
 * Per-viewer row filtering is not something a placeholder can do; a concealed player (spectator,
 * vanish, OP invisible) is therefore hidden for everyone instead of leaking to some viewers.
 *
 * <p>Every read goes through {@link TabAggregationService}, which reads only the main-thread
 * snapshot and memory providers. This class never calls {@code Bukkit.getPlayer}, a world, an
 * inventory, or a database.
 *
 * <p>Detail-only values (cash, lifetime XP) are intentionally not exposed as placeholders; B-135
 * requests them for one UUID through the detail response.
 *
 * <p>Return values are always non-null. PlaceholderAPI prints the literal placeholder name when an
 * expansion returns {@code null}, so unknown parameters return {@code ""} and the TAB config is
 * expected to use an empty or fixed mask.
 */
public final class FuguTabExpansion extends PlaceholderExpansion {
    public static final String IDENTIFIER = "fugutab";

    private final TabAggregationService aggregation;
    private final TabSnapshotView snapshots;

    public FuguTabExpansion(TabAggregationService aggregation, TabSnapshotView snapshots) {
        this.aggregation = aggregation;
        this.snapshots = snapshots;
    }

    @Override
    public @NotNull String getIdentifier() {
        return IDENTIFIER;
    }

    @Override
    public @NotNull String getAuthor() {
        return "Fugu";
    }

    @Override
    public @NotNull String getVersion() {
        return "1.0.0";
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public List<String> getPlaceholders() {
        return List.of(
                "row",
                "row_presence",
                "row_status",
                "row_name_fixed",
                "row_class_fixed",
                "row_jobs_fixed",
                "row_vc",
                "row_afk",
                "row_coords",
                "row_class",
                "row_jobs",
                "name");
    }

    /**
     * Normal (async) PAPI entry point. {@code player} is the row's target. Snapshot-only work, and
     * never {@code null} so a miss renders as empty instead of a literal placeholder name.
     */
    @Override
    public @Nullable String onPlaceholderRequest(Player player, @NotNull String params) {
        if (player == null) {
            return "";
        }
        // No viewer is available here (and none is needed): row fields are target-only.
        return resolve(new TabQuery(player.getUniqueId(), player.getUniqueId()), params);
    }

    /** Pure resolver, also used by unit tests without a Bukkit {@link Player}. */
    String resolve(TabQuery query, String params) {
        try {
            String key = params == null ? "" : params.strip().toLowerCase(java.util.Locale.ROOT);
            if (key.equals("row")) {
                return aggregation.rowLine(query);
            }
            if (key.equals("name")) {
                return visibleName(query.targetId());
            }
            if (key.equals("row_status")) {
                // Fixed-cell status for the TAB prefix. The Companion parses the label and
                // re-centers it with the real font width; this padding is only the server-side
                // approximation for clients without the Companion.
                String label = aggregation.rowField(query, "presence");
                return label == null || label.isEmpty() ? "" : TabFieldText.fixedStatus(label);
            }
            if (key.equals("row_name_fixed")) {
                String name = visibleName(query.targetId());
                return name.isEmpty() ? "" : TabFieldText.padCells(name, 16);
            }
            if (key.equals("row_class_fixed")) {
                String value = aggregation.rowField(query, "class");
                return value.isEmpty() ? "" : TabFieldText.padCells(value, 8);
            }
            if (key.equals("row_jobs_fixed")) {
                String value = aggregation.rowField(query, "jobs");
                return value.isEmpty() ? "" : TabFieldText.padCells(value, 12);
            }
            if (key.startsWith("row_")) {
                return aggregation.rowField(query, key.substring("row_".length()));
            }
            return "";
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private String visibleName(UUID targetId) {
        return snapshots
                .snapshot()
                .row(targetId)
                .filter(row -> !row.concealed())
                .map(TabSnapshot.Row::name)
                .orElse("");
    }
}

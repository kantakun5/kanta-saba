package dev.fugu.paper.companion;

import dev.fugu.companion.bridge.CoordinateShareService;
import java.util.Locale;
import java.util.Optional;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** PlaceholderAPI: %fugucoords_line% %fugucoords_world% %fugucoords_x% … */
public final class FuguCoordsExpansion extends PlaceholderExpansion {
    private final CoordinateShareBridge bridge;

    public FuguCoordsExpansion(CoordinateShareBridge bridge) {
        this.bridge = bridge;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "fugucoords";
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
    public @Nullable String onPlaceholderRequest(Player player, @NotNull String params) {
        if (player == null) {
            return "";
        }
        return formatPlaceholder(bridge.tabCoordinates(player), params);
    }

    /** Package-private so APPROXIMATE/restricted-world behaviour is unit-testable without a server. */
    static @Nullable String formatPlaceholder(
            Optional<CoordinateShareService.ServerCoordinates> coords, String params) {
        if (coords.isEmpty()) {
            return "";
        }
        CoordinateShareService.ServerCoordinates c = coords.get();
        return switch (params.toLowerCase(Locale.ROOT)) {
            case "line", "tab" -> CoordinateMessages.tabLine(c);
            case "world" -> c.worldName();
            case "x" -> String.format(Locale.ROOT, "%.0f", c.x());
            case "y" -> Double.isNaN(c.y()) ? "" : String.format(Locale.ROOT, "%.0f", c.y());
            case "z" -> String.format(Locale.ROOT, "%.0f", c.z());
            default -> null;
        };
    }
}

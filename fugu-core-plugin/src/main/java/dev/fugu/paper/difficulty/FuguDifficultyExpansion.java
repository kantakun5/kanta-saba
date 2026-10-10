package dev.fugu.paper.difficulty;

import dev.fugu.core.difficulty.ServerDayCore;
import java.util.Locale;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * PlaceholderAPI: %fugu_server_day% %fugu_difficulty_pct% %fugu_difficulty_mult% %fugu_mob_level%
 *
 * <p>Used by LevelledMobs Player Variable Modifier (I-063).
 */
public final class FuguDifficultyExpansion extends PlaceholderExpansion {
    private final ServerDayService service;

    public FuguDifficultyExpansion(ServerDayService service) {
        this.service = service;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "fugu";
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
        ServerDayCore.State s = service.cachedOrLoad();
        return switch (params.toLowerCase(Locale.ROOT)) {
            case "server_day", "day" -> Integer.toString(s.currentDay());
            case "difficulty_pct", "difficulty_percent", "pct" ->
                    Integer.toString(s.difficultyPercent());
            case "difficulty_mult", "mult" ->
                    String.format(Locale.ROOT, "%.4f", s.difficultyMultiplier());
            case "mob_level", "level" -> Integer.toString(Math.max(1, s.currentDay()));
            default -> null;
        };
    }
}

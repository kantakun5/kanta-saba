package dev.fugu.chatai.data;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Read-only FuguPlayerUx death-location reader. The result is internal-only: exact
 * coordinates have no allow-list category and are never included in a model snapshot
 * (additional-design section 2.1).
 *
 * <p>Mirrors {@code fugu-player-ux DeathLocationStore}: {@code deaths.<uuid>.history} is a
 * newest-first list of {@code {world, display, x, y, z, at}} maps (max 5), with a legacy
 * single-entry form ({@code deaths.<uuid>.{world, display, x, y, z, at}}) still readable.
 * Only the newest entry with finite numeric coordinates is returned, using the stored
 * display name as the world catalog name when present. Entries with missing or
 * non-finite coordinates are skipped rather than reported as {@code (0, 0, 0)}.
 * A missing/unparseable file or a player with no recorded death yields
 * {@link Optional#empty()}. The file is only read, and the returned location must never
 * be placed into any model-facing string.
 */
public final class PlayerUxDataReader {

    public record DeathLocation(String worldCatalogName, double x, double y, double z) {}

    private final Path lastDeathsYml;

    public PlayerUxDataReader(Path lastDeathsYml) {
        this.lastDeathsYml = lastDeathsYml;
    }

    public Optional<DeathLocation> read(UUID playerId) {
        if (playerId == null || lastDeathsYml == null) {
            return Optional.empty();
        }
        try {
            if (!Files.isRegularFile(lastDeathsYml)) {
                return Optional.empty();
            }
            String content = Files.readString(lastDeathsYml, StandardCharsets.UTF_8);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(content);
            ConfigurationSection root = yaml.getConfigurationSection("deaths");
            if (root == null) {
                return Optional.empty();
            }
            ConfigurationSection section = root.getConfigurationSection(playerId.toString());
            if (section == null) {
                return Optional.empty();
            }
            if (section.isList("history")) {
                List<?> raw = section.getList("history");
                if (raw != null) {
                    for (Object entry : raw) {
                        if (entry instanceof Map<?, ?> map) {
                            Optional<DeathLocation> parsed = fromMap(map);
                            if (parsed.isPresent()) {
                                return parsed;
                            }
                        }
                    }
                }
                return Optional.empty();
            }
            Double x = asFiniteDouble(section.get("x"));
            Double y = asFiniteDouble(section.get("y"));
            Double z = asFiniteDouble(section.get("z"));
            if (x != null && y != null && z != null) {
                String world = section.getString("world", "world");
                String display = section.getString("display", world);
                return Optional.of(new DeathLocation(
                        display != null && !display.isBlank() ? display : world, x, y, z));
            }
            return Optional.empty();
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    private static Optional<DeathLocation> fromMap(Map<?, ?> map) {
        Double x = asFiniteDouble(map.get("x"));
        Double y = asFiniteDouble(map.get("y"));
        Double z = asFiniteDouble(map.get("z"));
        if (x == null || y == null || z == null) {
            return Optional.empty();
        }
        Object worldObj = map.get("world");
        String world = worldObj == null ? "world" : String.valueOf(worldObj);
        Object displayObj = map.get("display");
        String display = displayObj == null ? world : String.valueOf(displayObj);
        String catalogName = display != null && !display.isBlank() ? display : world;
        return Optional.of(new DeathLocation(catalogName, x, y, z));
    }

    private static Double asFiniteDouble(Object value) {
        if (value instanceof Number number) {
            double parsed = number.doubleValue();
            return Double.isFinite(parsed) ? parsed : null;
        }
        return null;
    }

    public Path lastDeathsYml() {
        return lastDeathsYml;
    }
}

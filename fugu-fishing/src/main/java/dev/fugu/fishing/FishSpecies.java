package dev.fugu.fishing;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;

/**
 * Immutable definition of one custom fish species in the 67-species FuguFishing catalog.
 */
public final class FishSpecies {
    public record SpawnRule(Set<FishHabitat> habitats, TimeWindow timeWindow, WeatherReq weatherReq) {
        public SpawnRule {
            Objects.requireNonNull(habitats, "habitats");
            Objects.requireNonNull(timeWindow, "timeWindow");
            Objects.requireNonNull(weatherReq, "weatherReq");
            habitats = Collections.unmodifiableSet(EnumSet.copyOf(habitats));
        }

        public boolean matches(FishHabitat habitat, long worldTime, boolean storm, boolean thunder) {
            return habitats.contains(habitat)
                    && timeWindow.matches(worldTime)
                    && weatherReq.matches(storm, thunder);
        }
    }

    private final String id;
    private final String jaName;
    private final FishRarity rarity;
    private final Material material;
    private final List<SpawnRule> spawnRules;
    private final Set<FishHabitat> habitats;
    private final double minCm;
    private final double maxCm;
    private final double densityFactor;
    private final long basePriceCoins;
    private final boolean deepSea;
    private final boolean customTexture;
    private final String flavorNote;

    public FishSpecies(
            String id,
            String jaName,
            FishRarity rarity,
            Material material,
            List<SpawnRule> spawnRules,
            double minCm,
            double maxCm,
            double densityFactor,
            long basePriceCoins,
            boolean deepSea,
            String flavorNote) {
        this(
                id,
                jaName,
                rarity,
                material,
                spawnRules,
                minCm,
                maxCm,
                densityFactor,
                basePriceCoins,
                deepSea,
                false,
                flavorNote);
    }

    public FishSpecies(
            String id,
            String jaName,
            FishRarity rarity,
            Material material,
            List<SpawnRule> spawnRules,
            double minCm,
            double maxCm,
            double densityFactor,
            long basePriceCoins,
            boolean deepSea,
            boolean customTexture,
            String flavorNote) {
        this.id = Objects.requireNonNull(id, "id");
        this.jaName = Objects.requireNonNull(jaName, "jaName");
        this.rarity = Objects.requireNonNull(rarity, "rarity");
        this.material = Objects.requireNonNull(material, "material");
        if (spawnRules == null || spawnRules.isEmpty()) {
            throw new IllegalArgumentException("spawnRules must not be empty");
        }
        this.spawnRules = List.copyOf(spawnRules);
        EnumSet<FishHabitat> union = EnumSet.noneOf(FishHabitat.class);
        for (SpawnRule rule : this.spawnRules) {
            union.addAll(rule.habitats());
        }
        this.habitats = Collections.unmodifiableSet(union);
        this.minCm = minCm;
        this.maxCm = maxCm;
        this.densityFactor = densityFactor;
        this.basePriceCoins = basePriceCoins;
        this.deepSea = deepSea;
        this.customTexture = customTexture;
        this.flavorNote = flavorNote == null ? "" : flavorNote;
    }

    public String id() {
        return id;
    }

    public String jaName() {
        return jaName;
    }

    public FishRarity rarity() {
        return rarity;
    }

    public Material material() {
        return material;
    }

    public List<SpawnRule> spawnRules() {
        return spawnRules;
    }

    public Set<FishHabitat> habitats() {
        return habitats;
    }

    public TimeWindow primaryTimeWindow() {
        return spawnRules.get(0).timeWindow();
    }

    public WeatherReq primaryWeatherReq() {
        return spawnRules.get(0).weatherReq();
    }

    public double minCm() {
        return minCm;
    }

    public double maxCm() {
        return maxCm;
    }

    public double midCm() {
        return (minCm + maxCm) * 0.5;
    }

    public double absoluteMaxCm() {
        return maxCm * 1.45;
    }

    public double densityFactor() {
        return densityFactor;
    }

    public long basePriceCoins() {
        return basePriceCoins;
    }

    public boolean deepSea() {
        return deepSea;
    }

    public boolean hasCustomTexture() {
        return customTexture;
    }

    public NamespacedKey itemModelKey() {
        return customTexture ? new NamespacedKey("fugu_fishing", "fish_" + id) : null;
    }

    public String flavorNote() {
        return flavorNote;
    }

    public boolean matches(FishHabitat habitat, long worldTime, boolean storm, boolean thunder) {
        for (SpawnRule rule : spawnRules) {
            if (rule.matches(habitat, worldTime, storm, thunder)) {
                return true;
            }
        }
        return false;
    }

    public boolean matchesHabitat(FishHabitat habitat) {
        return habitats.contains(habitat);
    }

    public boolean isNightCaveOrDeep() {
        if (deepSea || habitats.contains(FishHabitat.CAVE)) {
            return true;
        }
        for (SpawnRule rule : spawnRules) {
            if (rule.timeWindow() == TimeWindow.NIGHT) {
                return true;
            }
        }
        return false;
    }

    public String habitatSummaryJa() {
        return habitats.stream().map(FishHabitat::jaLabel).collect(Collectors.joining("・"));
    }

    public String timeAndWeatherHintJa() {
        if (spawnRules.size() > 1) {
            return spawnRules.stream()
                    .map(
                            rule -> {
                                String habitats =
                                        rule.habitats().stream()
                                                .map(FishHabitat::jaLabel)
                                                .collect(Collectors.joining("・"));
                                return habitats + " " + timeAndWeatherLabel(rule);
                            })
                    .collect(Collectors.joining(" / "));
        }
        return timeAndWeatherLabel(spawnRules.get(0));
    }

    private static String timeAndWeatherLabel(SpawnRule rule) {
        String time = rule.timeWindow().jaLabel();
        String weather = rule.weatherReq().jaLabel();
        if (rule.timeWindow() == TimeWindow.ANY && rule.weatherReq() == WeatherReq.ANY) {
            return "常時";
        }
        if (rule.weatherReq() == WeatherReq.ANY) {
            return time;
        }
        if (rule.timeWindow() == TimeWindow.ANY) {
            return weather;
        }
        return time + "・" + weather;
    }
}

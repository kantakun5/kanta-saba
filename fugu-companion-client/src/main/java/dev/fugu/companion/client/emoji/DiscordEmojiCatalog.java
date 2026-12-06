package dev.fugu.companion.client.emoji;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/** Immutable guild custom emoji catalog synced from Paper over {@code fugu:discord_emoji_s2c}. */
public final class DiscordEmojiCatalog {
    public static final Pattern ID_PATTERN = Pattern.compile("\\d{17,20}");
    public static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9_]{2,32}");
    public static final int MIN_FPS = 1;
    public static final int MAX_FPS = 15;
    public static final int MIN_FRAMES = 1;
    public static final int MAX_FRAMES = 32;

    private DiscordEmojiCatalog() {}

    public static boolean isValidId(String id) {
        return id != null && ID_PATTERN.matcher(id).matches();
    }

    public static boolean isValidName(String name) {
        return name != null && NAME_PATTERN.matcher(name).matches();
    }

    public static int clampFps(int fps) {
        return Math.max(MIN_FPS, Math.min(MAX_FPS, fps));
    }

    public static int clampFrames(int frames) {
        return Math.max(MIN_FRAMES, Math.min(MAX_FRAMES, frames));
    }

    public record Entry(String id, String name, String alias, boolean animated, boolean usable) {
        public Entry {
            if (!isValidId(id)) {
                throw new IllegalArgumentException("invalid emoji id");
            }
            if (!isValidName(name)) {
                throw new IllegalArgumentException("invalid emoji name");
            }
            if (!isValidName(alias)) {
                throw new IllegalArgumentException("invalid emoji alias");
            }
        }
    }

    public static final class Catalog {
        public static final Catalog EMPTY = new Catalog("empty", true, MAX_FPS, MAX_FRAMES, List.of());

        private final String version;
        private final boolean animatedEnabled;
        private final int maxFps;
        private final int maxFrames;
        private final List<Entry> emojis;
        private final List<Entry> usableEmojis;
        private final Map<String, Entry> byId;
        private final Map<String, Entry> byAlias;

        public Catalog(
                String version,
                boolean animatedEnabled,
                int maxFps,
                int maxFrames,
                List<Entry> emojis) {
            this.version = (version == null || version.isBlank()) ? "empty" : version;
            this.animatedEnabled = animatedEnabled;
            this.maxFps = clampFps(maxFps);
            this.maxFrames = clampFrames(maxFrames);
            this.emojis = emojis == null ? List.of() : List.copyOf(emojis);

            Map<String, Entry> idMap = new LinkedHashMap<>(this.emojis.size());
            Map<String, Entry> aliasMap = new LinkedHashMap<>(this.emojis.size());
            List<Entry> usable = new ArrayList<>();
            for (Entry entry : this.emojis) {
                if (entry == null) {
                    throw new IllegalArgumentException("null emoji entry");
                }
                idMap.putIfAbsent(entry.id(), entry);
                aliasMap.putIfAbsent(entry.alias(), entry);
                if (entry.usable()) {
                    usable.add(entry);
                }
            }
            this.byId = Map.copyOf(idMap);
            this.byAlias = Map.copyOf(aliasMap);
            this.usableEmojis = List.copyOf(usable);
        }

        public String version() {
            return version;
        }

        public boolean animatedEnabled() {
            return animatedEnabled;
        }

        public int maxFps() {
            return maxFps;
        }

        public int maxFrames() {
            return maxFrames;
        }

        public List<Entry> emojis() {
            return emojis;
        }

        public List<Entry> usableEmojis() {
            return usableEmojis;
        }

        public Optional<Entry> byId(String id) {
            if (id == null || id.isBlank()) {
                return Optional.empty();
            }
            return Optional.ofNullable(byId.get(id));
        }

        public Optional<Entry> byAlias(String alias) {
            if (alias == null || alias.isBlank()) {
                return Optional.empty();
            }
            return Optional.ofNullable(byAlias.get(alias));
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Catalog other)) {
                return false;
            }
            return animatedEnabled == other.animatedEnabled
                    && maxFps == other.maxFps
                    && maxFrames == other.maxFrames
                    && Objects.equals(version, other.version)
                    && Objects.equals(emojis, other.emojis);
        }

        @Override
        public int hashCode() {
            return Objects.hash(version, animatedEnabled, maxFps, maxFrames, emojis);
        }

        @Override
        public String toString() {
            return "Catalog[version="
                    + version
                    + ", animatedEnabled="
                    + animatedEnabled
                    + ", maxFps="
                    + maxFps
                    + ", maxFrames="
                    + maxFrames
                    + ", count="
                    + emojis.size()
                    + "]";
        }
    }
}

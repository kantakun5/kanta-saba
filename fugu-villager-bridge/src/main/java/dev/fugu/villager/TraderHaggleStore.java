package dev.fugu.villager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Atomic YAML persistence for daily per-player per-trader haggle state ({@code haggle-state.yml}).
 *
 * <p>Writes to {@code .tmp}, rotates previous file to {@code .bak}, and atomically replaces the
 * target file while pruning expired day keys.
 */
public final class TraderHaggleStore {
    public static final int MAX_CHAT_LOG = 6;

    public record ChatEntry(String speaker, String text, boolean fromPlayer) {
        public ChatEntry {
            speaker = speaker == null ? "" : speaker;
            text = text == null ? "" : text;
        }
    }

    public record HaggleState(
            int mood,
            int discountBps,
            int turnsUsed,
            boolean locked,
            String lastSpeech,
            String lastEmotion,
            List<ChatEntry> chatLog) {
        public HaggleState {
            mood = TraderHaggleRules.clampMood(mood);
            turnsUsed = Math.max(0, turnsUsed);
            lastSpeech = lastSpeech == null ? "" : lastSpeech;
            lastEmotion = TraderHaggleRules.normalizeEmotion(lastEmotion);
            chatLog = chatLog == null ? List.of() : List.copyOf(chatLog);
        }

        public static HaggleState initial(int tier) {
            return new HaggleState(
                    TraderHaggleRules.initialMood(tier),
                    0,
                    0,
                    false,
                    "",
                    "NEUTRAL",
                    List.of());
        }

        public HaggleState appendChat(String speaker, String text, boolean fromPlayer) {
            if (text == null || text.isBlank()) {
                return this;
            }
            List<ChatEntry> next = new ArrayList<>(chatLog);
            next.add(new ChatEntry(speaker, text, fromPlayer));
            if (next.size() > MAX_CHAT_LOG) {
                next = next.subList(next.size() - MAX_CHAT_LOG, next.size());
            }
            return new HaggleState(
                    mood, discountBps, turnsUsed, locked, lastSpeech, lastEmotion, next);
        }
    }

    private final Path file;
    private final Logger logger;
    private final Map<String, Map<UUID, Map<String, HaggleState>>> byDay = new LinkedHashMap<>();

    public TraderHaggleStore(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
        load();
    }

    public synchronized HaggleState getOrDefault(String dayKey, UUID playerId, String traderId, int tier) {
        String tid = normalizeTrader(traderId);
        Map<UUID, Map<String, HaggleState>> dayMap = byDay.get(dayKey);
        if (dayMap == null) {
            return HaggleState.initial(tier);
        }
        Map<String, HaggleState> playerMap = dayMap.get(playerId);
        if (playerMap == null) {
            return HaggleState.initial(tier);
        }
        return playerMap.getOrDefault(tid, HaggleState.initial(tier));
    }

    public synchronized void putAndSave(
            String dayKey, UUID playerId, String traderId, HaggleState state) {
        if (dayKey == null || playerId == null || traderId == null || state == null) {
            return;
        }
        pruneExcept(dayKey);
        byDay.computeIfAbsent(dayKey, k -> new LinkedHashMap<>())
                .computeIfAbsent(playerId, k -> new LinkedHashMap<>())
                .put(normalizeTrader(traderId), state);
        save();
    }

    public synchronized void updateSpeechInMemory(
            String dayKey, UUID playerId, String traderId, HaggleState state) {
        if (dayKey == null || playerId == null || traderId == null || state == null) {
            return;
        }
        pruneExcept(dayKey);
        byDay.computeIfAbsent(dayKey, k -> new LinkedHashMap<>())
                .computeIfAbsent(playerId, k -> new LinkedHashMap<>())
                .put(normalizeTrader(traderId), state);
    }

    public synchronized void reset(String dayKey, UUID playerId, String traderId) {
        if (dayKey == null || playerId == null) {
            return;
        }
        Map<UUID, Map<String, HaggleState>> dayMap = byDay.get(dayKey);
        if (dayMap == null) {
            return;
        }
        if (traderId == null || traderId.isBlank()) {
            dayMap.remove(playerId);
        } else {
            Map<String, HaggleState> playerMap = dayMap.get(playerId);
            if (playerMap != null) {
                playerMap.remove(normalizeTrader(traderId));
                if (playerMap.isEmpty()) {
                    dayMap.remove(playerId);
                }
            }
        }
        pruneExcept(dayKey);
        save();
    }

    public synchronized int pruneExcept(String keepDayKey) {
        if (keepDayKey == null || keepDayKey.isBlank()) {
            return 0;
        }
        int removed = 0;
        Iterator<Map.Entry<String, Map<UUID, Map<String, HaggleState>>>> it = byDay.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Map<UUID, Map<String, HaggleState>>> entry = it.next();
            // Only prune strictly older ISO-8601 day keys so delayed pre-02:00 writes never wipe new-day state.
            if (entry.getKey().compareTo(keepDayKey) < 0) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    public synchronized List<String> storedDayKeys() {
        return List.copyOf(byDay.keySet());
    }

    public synchronized void load() {
        byDay.clear();
        if (file == null) {
            return;
        }
        if (tryLoadFrom(file)) {
            return;
        }
        Path bak = file.resolveSibling(file.getFileName() + ".bak");
        if (Files.isRegularFile(bak) && tryLoadFrom(bak)) {
            if (logger != null) {
                logger.warning("Recovered haggle-state.yml from .bak after primary load failure");
            }
        }
    }

    private boolean tryLoadFrom(Path sourcePath) {
        if (sourcePath == null || !Files.isRegularFile(sourcePath)) {
            return false;
        }
        try {
            String raw = Files.readString(sourcePath, StandardCharsets.UTF_8);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(raw);
            ConfigurationSection days = yaml.getConfigurationSection("days");
            if (days == null) {
                return true;
            }
            for (String dayKey : days.getKeys(false)) {
                ConfigurationSection daySec = days.getConfigurationSection(dayKey);
                if (daySec == null) continue;
                Map<UUID, Map<String, HaggleState>> players = new LinkedHashMap<>();
                for (String uuidStr : daySec.getKeys(false)) {
                    UUID uuid;
                    try {
                        uuid = UUID.fromString(uuidStr);
                    } catch (IllegalArgumentException ex) {
                        continue;
                    }
                    ConfigurationSection pSec = daySec.getConfigurationSection(uuidStr);
                    if (pSec == null) continue;
                    Map<String, HaggleState> traders = new LinkedHashMap<>();
                    for (String tid : pSec.getKeys(false)) {
                        ConfigurationSection tSec = pSec.getConfigurationSection(tid);
                        if (tSec == null) continue;
                        List<ChatEntry> chat = new ArrayList<>();
                        for (Map<?, ?> row : tSec.getMapList("chat")) {
                            String speaker = row.get("speaker") instanceof String s ? s : "";
                            String text = row.get("text") instanceof String s ? s : "";
                            boolean fromPlayer = row.get("fromPlayer") instanceof Boolean b && b;
                            if (!text.isEmpty()) {
                                chat.add(new ChatEntry(speaker, text, fromPlayer));
                            }
                        }
                        if (chat.size() > MAX_CHAT_LOG) {
                            chat = chat.subList(chat.size() - MAX_CHAT_LOG, chat.size());
                        }
                        HaggleState st =
                                new HaggleState(
                                        tSec.getInt("mood", 50),
                                        tSec.getInt("discountBps", 0),
                                        tSec.getInt("turnsUsed", 0),
                                        tSec.getBoolean("locked", false),
                                        tSec.getString("lastSpeech", ""),
                                        tSec.getString("lastEmotion", "NEUTRAL"),
                                        chat);
                        traders.put(normalizeTrader(tid), st);
                    }
                    if (!traders.isEmpty()) {
                        players.put(uuid, traders);
                    }
                }
                if (!players.isEmpty()) {
                    byDay.put(dayKey, players);
                }
            }
            return true;
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            byDay.clear();
            if (logger != null) {
                logger.log(Level.WARNING, "Failed to load " + sourcePath.getFileName(), ex);
            }
            return false;
        }
    }

    public synchronized void save() {
        if (file == null) {
            return;
        }
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            YamlConfiguration yaml = new YamlConfiguration();
            for (Map.Entry<String, Map<UUID, Map<String, HaggleState>>> dayEntry : byDay.entrySet()) {
                String dayKey = dayEntry.getKey();
                for (Map.Entry<UUID, Map<String, HaggleState>> pEntry : dayEntry.getValue().entrySet()) {
                    String uuidStr = pEntry.getKey().toString();
                    for (Map.Entry<String, HaggleState> tEntry : pEntry.getValue().entrySet()) {
                        HaggleState st = tEntry.getValue();
                        String base = "days." + dayKey + "." + uuidStr + "." + tEntry.getKey();
                        yaml.set(base + ".mood", st.mood());
                        yaml.set(base + ".discountBps", st.discountBps());
                        yaml.set(base + ".turnsUsed", st.turnsUsed());
                        yaml.set(base + ".locked", st.locked());
                        yaml.set(base + ".lastSpeech", st.lastSpeech());
                        yaml.set(base + ".lastEmotion", st.lastEmotion());
                        List<Map<String, Object>> chatRows = new ArrayList<>();
                        for (ChatEntry line : st.chatLog()) {
                            Map<String, Object> m = new HashMap<>();
                            m.put("speaker", line.speaker());
                            m.put("text", line.text());
                            m.put("fromPlayer", line.fromPlayer());
                            chatRows.add(m);
                        }
                        yaml.set(base + ".chat", chatRows);
                    }
                }
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Path bak = file.resolveSibling(file.getFileName() + ".bak");
            Files.writeString(tmp, yaml.saveToString(), StandardCharsets.UTF_8);
            if (Files.exists(file)) {
                Files.copy(file, bak, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "Failed to save haggle-state.yml", ex);
            }
        }
    }

    private static String normalizeTrader(String traderId) {
        return traderId == null ? "" : traderId.trim().toLowerCase(Locale.ROOT);
    }
}

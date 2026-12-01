package dev.fugu.jukebox.service;

import dev.fugu.jukebox.core.model.ListeningEntry;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks every player currently listening to any jukebox session (own OR other player's,
 * even when not playing themselves) and builds token-free TAB_ROSTER payloads (Req 15 & JB-05).
 */
public final class ListeningRosterService {
    public static final int MAX_TAB_ROSTER_ENTRIES = 64;

    private final ConcurrentHashMap<UUID, ListeningEntry> roster = new ConcurrentHashMap<>();

    public void replaceAll(Map<UUID, ListeningEntry> nextEntries) {
        roster.clear();
        if (nextEntries != null) {
            roster.putAll(nextEntries);
        }
    }

    public void put(UUID listenerUuid, ListeningEntry entry) {
        if (listenerUuid != null && entry != null) {
            roster.put(listenerUuid, entry);
        }
    }

    public void remove(UUID listenerUuid) {
        if (listenerUuid != null) {
            roster.remove(listenerUuid);
        }
    }

    public void clear() {
        roster.clear();
    }

    public Optional<ListeningEntry> get(UUID listenerUuid) {
        return listenerUuid == null ? Optional.empty() : Optional.ofNullable(roster.get(listenerUuid));
    }

    public Collection<ListeningEntry> entries() {
        return List.copyOf(roster.values());
    }

    public boolean hasCoverHash(String coverHash) {
        if (coverHash == null || coverHash.isEmpty()) {
            return false;
        }
        for (ListeningEntry e : roster.values()) {
            if (coverHash.equals(e.coverHash())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Builds the TAB_ROSTER wire payload. Strictly carries ZERO tokens and ZERO signed URLs (JB-05).
     */
    public Map<String, Object> buildTabRosterPayload() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ListeningEntry e : roster.values()) {
            if (list.size() >= MAX_TAB_ROSTER_ENTRIES) {
                break;
            }
            list.add(JukeboxProtocol.listeningEntryToMap(e));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("entries", list);
        return payload;
    }

    /**
     * Evaluates PlaceholderAPI variables for %fugujukebox_*%.
     */
    public String resolvePlaceholder(UUID playerUuid, String key) {
        if (playerUuid == null || key == null) {
            return "";
        }
        Optional<ListeningEntry> opt = get(playerUuid);
        return switch (key.toLowerCase(java.util.Locale.ROOT)) {
            case "listening" -> opt.isPresent() ? "true" : "false";
            case "track" -> opt.map(ListeningEntry::trackTitle).orElse("");
            case "artist" -> opt.map(ListeningEntry::trackArtist).orElse("");
            case "owner" -> opt.map(ListeningEntry::ownerName).orElse("");
            case "tab_badge" -> opt.map(ListeningRosterService::formatTabBadge).orElse("");
            default -> null;
        };
    }

    public static String formatTabBadge(ListeningEntry entry) {
        if (entry == null || entry.trackTitle().isEmpty()) {
            return "";
        }
        String title = entry.trackTitle();
        if (title.length() > 18) {
            title = title.substring(0, 17) + "…";
        }
        return "♪ " + title;
    }

    /**
     * Downsamples 16-band viz frame into 8 mini-bands for TAB chip display.
     */
    public static byte[] downsample16To8(byte[] frame16) {
        byte[] out = new byte[ListeningEntry.MINI_BAND_COUNT];
        if (frame16 == null || frame16.length < 16) {
            return out;
        }
        for (int i = 0; i < 8; i++) {
            int a = frame16[i * 2] & 0xFF;
            int b = frame16[i * 2 + 1] & 0xFF;
            out[i] = (byte) ((a + b) >>> 1);
        }
        return out;
    }
}

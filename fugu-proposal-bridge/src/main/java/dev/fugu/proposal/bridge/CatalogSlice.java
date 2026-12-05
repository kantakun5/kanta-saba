package dev.fugu.proposal.bridge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Keeps catalog objects whose id is in {@code ids}. The rest of the aggregate stays. */
public final class CatalogSlice {
    public record SliceResult(String json, List<String> evaluatedIds) {}

    private CatalogSlice() {}

    public static String retain(String json, Set<String> ids) {
        if (json == null || ids == null || ids.isEmpty()) {
            return json;
        }
        return replaceCatalog(json, ids);
    }

    /**
     * Slices the aggregate catalog for worker evaluation. If {@code allowedIds} is non-null, only
     * those ids are considered. If {@code maxTargets > 0} and candidates exceed {@code maxTargets},
     * items with {@code trades > 0} in {@code itemFlows} are prioritized first (highest trades
     * first), followed by remaining items up to {@code maxTargets}.
     */
    public static SliceResult sliceForEval(String json, Set<String> allowedIds, int maxTargets) {
        if (json == null || json.isBlank()) {
            return new SliceResult(json, List.of());
        }
        List<String> allIds = catalogIds(json);
        if (allIds.isEmpty()) {
            return new SliceResult(json, List.of());
        }
        List<String> candidates;
        if (allowedIds != null) {
            candidates = new ArrayList<>();
            for (String id : allIds) {
                if (allowedIds.contains(id)) {
                    candidates.add(id);
                }
            }
        } else {
            candidates = allIds;
        }
        if (candidates.isEmpty()) {
            return new SliceResult(replaceCatalog(json, Set.of()), List.of());
        }
        List<String> selected;
        if (maxTargets > 0 && candidates.size() > maxTargets) {
            Map<String, Long> trades = tradeCounts(json);
            List<String> traded = new ArrayList<>();
            List<String> untraded = new ArrayList<>();
            for (String id : candidates) {
                if (trades.getOrDefault(id, 0L) > 0L) {
                    traded.add(id);
                } else {
                    untraded.add(id);
                }
            }
            traded.sort(
                    Comparator.comparingLong((String id) -> trades.getOrDefault(id, 0L))
                            .reversed());
            selected = new ArrayList<>(maxTargets);
            for (String id : traded) {
                if (selected.size() >= maxTargets) {
                    break;
                }
                selected.add(id);
            }
            for (String id : untraded) {
                if (selected.size() >= maxTargets) {
                    break;
                }
                selected.add(id);
            }
        } else {
            selected = candidates;
        }
        if (allowedIds == null && selected.size() == allIds.size()) {
            return new SliceResult(json, List.copyOf(selected));
        }
        String sliced = replaceCatalog(json, new LinkedHashSet<>(selected));
        return new SliceResult(sliced, List.copyOf(selected));
    }

    public static List<String> catalogIds(String json) {
        int[] range = findTopLevelArray(json, "catalog");
        if (range == null) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        int i = range[0] + 1;
        int end = range[1];
        while (i < end) {
            i = skipWs(json, i);
            if (i >= end) {
                break;
            }
            if (json.charAt(i) != '{') {
                i++;
                continue;
            }
            int objEnd = matching(json, i, '{', '}');
            if (objEnd < 0 || objEnd > end) {
                break;
            }
            String obj = json.substring(i, objEnd + 1);
            String id = readStringField(obj, "id");
            if (id != null && !id.isBlank()) {
                ids.add(id);
            }
            i = objEnd + 1;
        }
        return ids;
    }

    public static Map<String, Long> tradeCounts(String json) {
        int[] range = findTopLevelArray(json, "itemFlows");
        if (range == null) {
            return Map.of();
        }
        Map<String, Long> out = new LinkedHashMap<>();
        int i = range[0] + 1;
        int end = range[1];
        while (i < end) {
            i = skipWs(json, i);
            if (i >= end) {
                break;
            }
            if (json.charAt(i) != '{') {
                i++;
                continue;
            }
            int objEnd = matching(json, i, '{', '}');
            if (objEnd < 0 || objEnd > end) {
                break;
            }
            String obj = json.substring(i, objEnd + 1);
            String id = readStringField(obj, "id");
            if (id != null && !id.isBlank()) {
                long trades = readLongField(obj, "trades");
                out.putIfAbsent(id, trades);
            }
            i = objEnd + 1;
        }
        return out;
    }

    private static String replaceCatalog(String json, Set<String> ids) {
        int[] range = findTopLevelArray(json, "catalog");
        if (range == null) {
            return json;
        }
        int start = range[0];
        int end = range[1];
        StringBuilder kept = new StringBuilder();
        int i = start + 1;
        boolean first = true;
        while (i < end) {
            i = skipWs(json, i);
            if (i >= end) {
                break;
            }
            if (json.charAt(i) != '{') {
                i++;
                continue;
            }
            int objEnd = matching(json, i, '{', '}');
            if (objEnd < 0 || objEnd > end) {
                break;
            }
            String obj = json.substring(i, objEnd + 1);
            String id = readStringField(obj, "id");
            if (id != null && ids.contains(id)) {
                if (!first) {
                    kept.append(',');
                }
                first = false;
                kept.append(obj);
            }
            i = objEnd + 1;
        }
        return json.substring(0, start + 1) + kept + json.substring(end);
    }

    private static int[] findTopLevelArray(String json, String key) {
        if (json == null) {
            return null;
        }
        int n = json.length();
        int i = skipWs(json, 0);
        if (i >= n || json.charAt(i) != '{') {
            return null;
        }
        i++;
        while (i < n) {
            i = skipWs(json, i);
            if (i >= n || json.charAt(i) == '}') {
                return null;
            }
            if (json.charAt(i) == ',') {
                i = skipWs(json, i + 1);
            }
            if (i >= n || json.charAt(i) != '"') {
                return null;
            }
            int keyEnd = skipString(json, i);
            String name = unescapeString(json.substring(i + 1, Math.max(i + 1, keyEnd - 1)));
            i = skipWs(json, keyEnd);
            if (i >= n || json.charAt(i) != ':') {
                return null;
            }
            i = skipWs(json, i + 1);
            if (i >= n) {
                return null;
            }
            char ch = json.charAt(i);
            if (key.equals(name) && ch == '[') {
                int arrEnd = matching(json, i, '[', ']');
                return arrEnd < 0 ? null : new int[] {i, arrEnd};
            }
            i = skipValue(json, i);
            if (i < 0) {
                return null;
            }
        }
        return null;
    }

    private static String readStringField(String object, String targetKey) {
        int n = object.length();
        int i = skipWs(object, 0);
        if (i >= n || object.charAt(i) != '{') {
            return null;
        }
        i++;
        while (i < n) {
            i = skipWs(object, i);
            if (i >= n || object.charAt(i) == '}') {
                return null;
            }
            if (object.charAt(i) == ',') {
                i = skipWs(object, i + 1);
            }
            if (i >= n || object.charAt(i) != '"') {
                return null;
            }
            int keyEnd = skipString(object, i);
            String name = unescapeString(object.substring(i + 1, Math.max(i + 1, keyEnd - 1)));
            i = skipWs(object, keyEnd);
            if (i >= n || object.charAt(i) != ':') {
                return null;
            }
            i = skipWs(object, i + 1);
            if (i >= n) {
                return null;
            }
            if (targetKey.equals(name) && object.charAt(i) == '"') {
                int valEnd = skipString(object, i);
                return unescapeString(object.substring(i + 1, Math.max(i + 1, valEnd - 1)));
            }
            i = skipValue(object, i);
            if (i < 0) {
                return null;
            }
        }
        return null;
    }

    private static long readLongField(String object, String targetKey) {
        int n = object.length();
        int i = skipWs(object, 0);
        if (i >= n || object.charAt(i) != '{') {
            return 0L;
        }
        i++;
        while (i < n) {
            i = skipWs(object, i);
            if (i >= n || object.charAt(i) == '}') {
                return 0L;
            }
            if (object.charAt(i) == ',') {
                i = skipWs(object, i + 1);
            }
            if (i >= n || object.charAt(i) != '"') {
                return 0L;
            }
            int keyEnd = skipString(object, i);
            String name = unescapeString(object.substring(i + 1, Math.max(i + 1, keyEnd - 1)));
            i = skipWs(object, keyEnd);
            if (i >= n || object.charAt(i) != ':') {
                return 0L;
            }
            i = skipWs(object, i + 1);
            if (i >= n) {
                return 0L;
            }
            int next = skipValue(object, i);
            if (next < 0) {
                return 0L;
            }
            if (targetKey.equals(name)) {
                String raw = object.substring(i, next).trim();
                try {
                    return Long.parseLong(raw);
                } catch (NumberFormatException ex) {
                    return 0L;
                }
            }
            i = next;
        }
        return 0L;
    }

    static int matching(String json, int open, char left, char right) {
        if (json == null || open < 0 || open >= json.length()) {
            return -1;
        }
        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (int i = open; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inString) {
                if (escape) {
                    escape = false;
                    continue;
                }
                if (c == '\\') {
                    escape = true;
                    continue;
                }
                if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
                continue;
            }
            if (c == left) {
                depth++;
            } else if (c == right) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int skipString(String s, int openQuote) {
        int i = openQuote + 1;
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '\\') {
                if (i < s.length()) {
                    i++;
                }
                continue;
            }
            if (c == '"') {
                return i;
            }
        }
        return s.length();
    }

    private static int skipValue(String s, int i) {
        if (i >= s.length()) {
            return -1;
        }
        char c = s.charAt(i);
        if (c == '"') {
            return skipString(s, i);
        }
        if (c == '{') {
            int end = matching(s, i, '{', '}');
            return end < 0 ? -1 : end + 1;
        }
        if (c == '[') {
            int end = matching(s, i, '[', ']');
            return end < 0 ? -1 : end + 1;
        }
        int j = i;
        while (j < s.length()) {
            char ch = s.charAt(j);
            if (ch == ',' || ch == '}' || ch == ']' || ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t') {
                return j;
            }
            j++;
        }
        return j;
    }

    private static int skipWs(String s, int i) {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') {
                return i;
            }
            i++;
        }
        return i;
    }

    private static String unescapeString(String raw) {
        if (raw.indexOf('\\') < 0) {
            return raw;
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                switch (next) {
                    case '"', '\\', '/' -> sb.append(next);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    default -> sb.append(next);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}

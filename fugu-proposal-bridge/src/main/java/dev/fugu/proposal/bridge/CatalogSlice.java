package dev.fugu.proposal.bridge;

import java.util.Set;

/** Keeps catalog objects whose id is in {@code ids}. The rest of the aggregate stays. */
public final class CatalogSlice {
    private CatalogSlice() {}

    public static String retain(String json, Set<String> ids) {
        if (json == null || ids == null || ids.isEmpty()) {
            return json;
        }
        int key = json.indexOf("\"catalog\":");
        if (key < 0) {
            return json;
        }
        int start = json.indexOf('[', key);
        if (start < 0) {
            return json;
        }
        int end = matching(json, start, '[', ']');
        if (end < 0) {
            return json;
        }
        StringBuilder kept = new StringBuilder();
        int i = start + 1;
        boolean first = true;
        while (i < end) {
            while (i < end && json.charAt(i) != '{') {
                i++;
            }
            if (i >= end) {
                break;
            }
            int objEnd = matching(json, i, '{', '}');
            if (objEnd < 0 || objEnd > end) {
                break;
            }
            String obj = json.substring(i, objEnd + 1);
            String id = idOf(obj);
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

    private static String idOf(String object) {
        String needle = "\"id\":\"";
        int at = object.indexOf(needle);
        if (at < 0) {
            return null;
        }
        int start = at + needle.length();
        int end = object.indexOf('"', start);
        if (end < 0) {
            return null;
        }
        return object.substring(start, end);
    }

    private static int matching(String json, int open, char left, char right) {
        int depth = 0;
        for (int i = open; i < json.length(); i++) {
            char c = json.charAt(i);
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
}

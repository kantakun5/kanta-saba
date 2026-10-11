package dev.fugu.discord.hub.summary;

/** Tiny JSON helpers for the chat-completions body and reply. */
final class SummaryJson {
    private SummaryJson() {}

    static String request(String model, String system, String user) {
        return "{\"model\":\""
                + escape(model)
                + "\",\"messages\":["
                + "{\"role\":\"system\",\"content\":\""
                + escape(system)
                + "\"},"
                + "{\"role\":\"user\",\"content\":\""
                + escape(user)
                + "\"}]}";
    }

    static String messageContent(String json) {
        if (json == null) {
            return null;
        }
        int choices = json.indexOf("\"choices\"");
        if (choices < 0) {
            return null;
        }
        int contentKey = json.indexOf("\"content\"", choices);
        if (contentKey < 0) {
            return null;
        }
        int colon = json.indexOf(':', contentKey + "\"content\"".length());
        if (colon < 0) {
            return null;
        }
        int index = colon + 1;
        while (index < json.length() && Character.isWhitespace(json.charAt(index))) {
            index++;
        }
        if (index >= json.length() || json.charAt(index) != '"') {
            return null;
        }
        return decodeString(json, index);
    }

    static String escape(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    private static String decodeString(String json, int openQuote) {
        StringBuilder out = new StringBuilder();
        int index = openQuote + 1;
        while (index < json.length()) {
            char c = json.charAt(index);
            if (c == '"') {
                return out.toString();
            }
            if (c == '\\' && index + 1 < json.length()) {
                char next = json.charAt(index + 1);
                switch (next) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (index + 5 >= json.length()) {
                            return null;
                        }
                        try {
                            int cp = Integer.parseInt(json.substring(index + 2, index + 6), 16);
                            out.append((char) cp);
                        } catch (NumberFormatException ex) {
                            return null;
                        }
                        index += 6;
                        continue;
                    }
                    default -> out.append(next);
                }
                index += 2;
                continue;
            }
            out.append(c);
            index++;
        }
        return null;
    }
}

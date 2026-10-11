package dev.fugu.discord.hub.summary;

import java.io.IOException;

/** One completion. Failures use a short reason and never carry the prompt or the key. */
public interface SummaryModel {
    String complete(String system, String user) throws IOException;

    final class Failure extends IOException {
        public Failure(String reason) {
            super(safe(reason));
        }

        private static String safe(String reason) {
            if (reason == null || reason.isBlank()) {
                return "failed";
            }
            String trimmed = reason.strip();
            if (trimmed.length() > 40) {
                return "failed";
            }
            for (int i = 0; i < trimmed.length(); i++) {
                char c = trimmed.charAt(i);
                boolean ok =
                        (c >= 'a' && c <= 'z')
                                || (c >= '0' && c <= '9')
                                || c == '-';
                if (!ok) {
                    return "failed";
                }
            }
            return trimmed;
        }
    }
}

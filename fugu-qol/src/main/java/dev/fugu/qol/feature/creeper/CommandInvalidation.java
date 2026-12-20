package dev.fugu.qol.feature.creeper;

import java.util.Locale;
import java.util.Set;

/**
 * Tokenization + invalidation set for command-driven world rewrites (§4.2): trim leading
 * whitespace → strip at most one leading {@code /} → first whitespace-delimited token → strip
 * namespace (after the last {@code :}) → {@code Locale.ROOT} lowercase exact match.
 * {@code //set} (WorldEdit) reduces to {@code /set} and is included as a match target.
 */
public final class CommandInvalidation {

    public static final Set<String> INVALIDATING =
            Set.of(
                    "setblock",
                    "fill",
                    "clone",
                    "place",
                    "set",
                    "/set",
                    "replace",
                    "worldedit",
                    "fawe",
                    "trigger",
                    "function",
                    "reload",
                    "execute");

    private CommandInvalidation() {}

    /** Canonical token after the §4.2 normalization ("" when the input has no token). */
    public static String normalizeToken(String rawCommand) {
        if (rawCommand == null) {
            return "";
        }
        String s = rawCommand.stripLeading();
        if (s.startsWith("/")) {
            s = s.substring(1); // at most one leading slash removed
        }
        int end = s.length();
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                end = i;
                break;
            }
        }
        String token = s.substring(0, end);
        int colon = token.lastIndexOf(':');
        if (colon >= 0 && colon + 1 < token.length()) {
            token = token.substring(colon + 1);
        }
        return token.toLowerCase(Locale.ROOT);
    }

    public static boolean isInvalidatingCommand(String rawCommand) {
        if (rawCommand == null || rawCommand.isBlank()) {
            return false;
        }
        String token = normalizeToken(rawCommand);
        if (INVALIDATING.contains(token)) {
            return true;
        }
        // "//set" -> after one-slash strip the token is "/set"; also accept a leading-slash form.
        if (INVALIDATING.contains("/" + token)) {
            return true;
        }
        // WorldEdit-family commands named by their namespace ("fawe:...", "worldedit:...") as
        // well as bare family tokens invalidate even when the post-namespace token is benign.
        String rawToken = rawCommand.stripLeading();
        if (rawToken.startsWith("/")) {
            rawToken = rawToken.substring(1);
        }
        int end = rawToken.length();
        for (int i = 0; i < rawToken.length(); i++) {
            if (Character.isWhitespace(rawToken.charAt(i))) {
                end = i;
                break;
            }
        }
        String first = rawToken.substring(0, end).toLowerCase(Locale.ROOT);
        return first.startsWith("worldedit") || first.startsWith("fawe") || token.startsWith("//");
    }
}

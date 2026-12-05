package dev.fugu.raid;

import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java strict allowlist command guard normalizing leading slashes, extra whitespace,
 * leading plugin: namespace, and case.
 */
public final class RaidCommandGuard {
    public static final Set<String> DEFAULT_ALLOWED_ROOTS =
            Set.of("raid", "msg", "tell", "w", "r", "reply", "list");

    private RaidCommandGuard() {}

    public static String normalizeRoot(String rawCommand) {
        String[] tokens = tokenize(rawCommand);
        if (tokens.length == 0) {
            return "";
        }
        return stripLeadingNamespace(tokens[0]);
    }

    public static String firstArgument(String rawCommand) {
        String[] tokens = tokenize(rawCommand);
        return tokens.length >= 2 ? tokens[1].toLowerCase(Locale.ROOT) : "";
    }

    public static boolean isAllowed(String rawCommand) {
        return isAllowed(rawCommand, DEFAULT_ALLOWED_ROOTS);
    }

    public static boolean isAllowed(String rawCommand, Set<String> allowedRoots) {
        if (allowedRoots == null || allowedRoots.isEmpty()) {
            return false;
        }
        String root = normalizeRoot(rawCommand);
        if (root.isEmpty()) {
            return false;
        }
        for (String allowed : allowedRoots) {
            if (allowed != null && root.equals(allowed.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    public static boolean isBlockedCommand(String rawCommand) {
        return !isAllowed(rawCommand, DEFAULT_ALLOWED_ROOTS);
    }

    public static boolean shouldBlock(
            String rawCommand, boolean inActiveRun, boolean isOp, boolean blockCommandsForOp) {
        return shouldBlock(
                rawCommand, inActiveRun, isOp, blockCommandsForOp, DEFAULT_ALLOWED_ROOTS);
    }

    public static boolean shouldBlock(
            String rawCommand,
            boolean inActiveRun,
            boolean isOp,
            boolean blockCommandsForOp,
            Set<String> allowedRoots) {
        if (!inActiveRun) {
            return false;
        }
        if (blockCommandsForOp) {
            return !isAllowed(rawCommand, allowedRoots);
        }
        if (isOp) {
            return false;
        }
        return !isAllowed(rawCommand, allowedRoots);
    }

    private static String[] tokenize(String rawCommand) {
        if (rawCommand == null) {
            return new String[0];
        }
        String trimmed = rawCommand.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.isEmpty()) {
            return new String[0];
        }
        return trimmed.split("\\s+");
    }

    private static String stripLeadingNamespace(String token) {
        String lower = token.toLowerCase(Locale.ROOT);
        int colon = lower.indexOf(':');
        if (colon >= 0) {
            return colon + 1 < lower.length() ? lower.substring(colon + 1) : "";
        }
        return lower;
    }
}

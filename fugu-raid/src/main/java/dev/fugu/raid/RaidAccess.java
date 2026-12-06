package dev.fugu.raid;

import java.util.Locale;

/**
 * B-133: pure access policy for {@code /raid}. Bukkit-free so the permission
 * and disabled-key rules can be unit tested.
 */
public final class RaidAccess {
    public enum Subcommand {
        TEST,
        LEAVE,
        STATUS,
        MAP,
        REBUILD,
        HELP
    }

    public enum Decision {
        DISABLED,
        DENY,
        ALLOW
    }

    private RaidAccess() {}

    public static Subcommand parse(String[] args) {
        if (args == null || args.length == 0) {
            return Subcommand.TEST;
        }
        String raw = args[0] == null ? "" : args[0].trim().toLowerCase(Locale.ROOT);
        return switch (raw) {
            case "", "test" -> Subcommand.TEST;
            case "leave" -> Subcommand.LEAVE;
            case "status" -> Subcommand.STATUS;
            case "map" -> Subcommand.MAP;
            case "rebuild" -> Subcommand.REBUILD;
            default -> Subcommand.HELP;
        };
    }

    /**
     * Disabled wins over permissions. Generation and management information
     * (test/map/rebuild) require admin. Leave/status stay available to players
     * who are already inside the raid so they can get out.
     */
    public static Decision decide(
            Subcommand subcommand, boolean enabled, boolean admin, boolean inRaid) {
        if (!enabled) {
            return Decision.DISABLED;
        }
        if (subcommand == null) {
            return Decision.DENY;
        }
        return switch (subcommand) {
            case TEST, MAP, REBUILD -> admin ? Decision.ALLOW : Decision.DENY;
            case STATUS -> (admin || inRaid) ? Decision.ALLOW : Decision.DENY;
            case LEAVE -> inRaid ? Decision.ALLOW : Decision.DENY;
            case HELP -> Decision.ALLOW;
        };
    }
}

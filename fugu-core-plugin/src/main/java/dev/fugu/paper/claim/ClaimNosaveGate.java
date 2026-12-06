package dev.fugu.paper.claim;

import org.bukkit.command.CommandSender;

/**
 * OP/admin gate for internal diagnostic flags on {@code /fugu mailbox raw} and {@code /fugu claim
 * nosave} (B-134).
 */
public final class ClaimNosaveGate {
    public static final String OP_ONLY_MESSAGE = "この操作は OP 専用です";

    private ClaimNosaveGate() {}

    public static boolean isAdmin(CommandSender sender) {
        return sender != null && (sender.hasPermission("fugu.admin") || sender.isOp());
    }

    public static boolean isForceNosave(String[] args) {
        return args != null && args.length >= 2 && "nosave".equalsIgnoreCase(args[1]);
    }

    /**
     * Authorizes {@code /fugu claim} execution.
     *
     * @return {@code true} when execution may proceed; {@code false} when {@code nosave} was
     *     requested by a non-admin sender (after sending {@link #OP_ONLY_MESSAGE})
     */
    public static boolean authorizeClaim(CommandSender sender, String[] args) {
        if (isForceNosave(args) && !isAdmin(sender)) {
            if (sender != null) {
                sender.sendMessage(OP_ONLY_MESSAGE);
            }
            return false;
        }
        return true;
    }
}

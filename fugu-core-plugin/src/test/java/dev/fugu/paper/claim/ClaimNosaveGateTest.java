package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;

/** OP/admin gate tests for {@code /fugu claim nosave} (B134-R1-004). */
class ClaimNosaveGateTest {

    private static CommandSender senderProxy(boolean op, boolean adminPerm, List<String> messages) {
        return (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("isOp")) {
                        return op;
                    }
                    if (name.equals("hasPermission")
                            && args != null
                            && args.length == 1
                            && "fugu.admin".equals(args[0])) {
                        return adminPerm;
                    }
                    if (name.equals("sendMessage") && args != null && args.length >= 1) {
                        if (args[0] instanceof String s) {
                            messages.add(s);
                        }
                        return null;
                    }
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) {
                        return false;
                    }
                    if (rt == int.class) {
                        return 0;
                    }
                    return null;
                });
    }

    @Test
    void nonOpNonAdminIsRejectedForClaimNosaveWithoutLeakingInternalDetails() {
        List<String> messages = new ArrayList<>();
        CommandSender player = senderProxy(false, false, messages);

        assertFalse(ClaimNosaveGate.authorizeClaim(player, new String[] {"claim", "nosave"}));
        assertFalse(ClaimNosaveGate.authorizeClaim(player, new String[] {"claim", "NOSAVE"}));
        assertEquals(
                List.of(ClaimNosaveGate.OP_ONLY_MESSAGE, ClaimNosaveGate.OP_ONLY_MESSAGE),
                messages);
        for (String msg : messages) {
            assertFalse(msg.contains("attempt="));
            assertFalse(msg.contains("claimStatus"));
            assertFalse(msg.contains("saveObserved"));
        }
    }

    @Test
    void nonOpMayStillRunNormalClaim() {
        List<String> messages = new ArrayList<>();
        CommandSender player = senderProxy(false, false, messages);

        assertTrue(ClaimNosaveGate.authorizeClaim(player, new String[] {"claim"}));
        assertTrue(messages.isEmpty());
    }

    @Test
    void opAndAdminPermissionAreAllowedForClaimNosave() {
        List<String> opMessages = new ArrayList<>();
        CommandSender op = senderProxy(true, false, opMessages);
        assertTrue(ClaimNosaveGate.authorizeClaim(op, new String[] {"claim", "nosave"}));
        assertTrue(opMessages.isEmpty());

        List<String> adminMessages = new ArrayList<>();
        CommandSender admin = senderProxy(false, true, adminMessages);
        assertTrue(ClaimNosaveGate.authorizeClaim(admin, new String[] {"claim", "nosave"}));
        assertTrue(adminMessages.isEmpty());
    }
}

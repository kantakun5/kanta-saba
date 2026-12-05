package dev.fugu.paper.price;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.PriceOracleService;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

class FuguPriceCommandTest {
    private static final Command DUMMY_COMMAND =
            new Command("fuguprice") {
                @Override
                public boolean execute(
                        @NotNull CommandSender sender,
                        @NotNull String commandLabel,
                        @NotNull String[] args) {
                    return false;
                }
            };

    @Test
    void allowedChecksOpAndBothAdminPermissions() {
        assertFalse(FuguPriceCommand.allowed(sender(false, Set.of(), new ArrayList<>())));
        assertTrue(FuguPriceCommand.allowed(sender(true, Set.of(), new ArrayList<>())));
        assertTrue(FuguPriceCommand.allowed(sender(false, Set.of("fugu.admin"), new ArrayList<>())));
        assertTrue(
                FuguPriceCommand.allowed(
                        sender(false, Set.of("fugu.servershop.admin"), new ArrayList<>())));
    }

    @Test
    void rejectsUnauthorizedSenderAndUsageErrors() {
        FakeOracle oracle = new FakeOracle();
        FuguPriceCommand cmd = new FuguPriceCommand(() -> oracle);

        List<String> noPermMsgs = new ArrayList<>();
        CommandSender nonAdmin = sender(false, Set.of(), noPermMsgs);
        assertTrue(cmd.onCommand(nonAdmin, DUMMY_COMMAND, "fuguprice", new String[] {"reset-to-table", "--all"}));
        assertEquals(List.of("権限がありません"), noPermMsgs);
        assertTrue(oracle.calls.isEmpty());

        List<String> badArgMsgs = new ArrayList<>();
        CommandSender admin = sender(false, Set.of("fugu.admin"), badArgMsgs);
        assertTrue(cmd.onCommand(admin, DUMMY_COMMAND, "fuguprice", new String[] {}));
        assertTrue(cmd.onCommand(admin, DUMMY_COMMAND, "fuguprice", new String[] {"unknown", "--all"}));
        assertTrue(cmd.onCommand(admin, DUMMY_COMMAND, "fuguprice", new String[] {"reset-to-table"}));
        assertEquals(
                List.of(
                        "使い方: /fuguprice reset-to-table [--all|アイテム]",
                        "使い方: /fuguprice reset-to-table [--all|アイテム]",
                        "使い方: /fuguprice reset-to-table [--all|アイテム]"),
                badArgMsgs);
        assertTrue(oracle.calls.isEmpty());
    }

    @Test
    void resetToTableAllSingleAndUnknownItems() {
        FakeOracle oracle = new FakeOracle();
        FuguPriceCommand cmd = new FuguPriceCommand(() -> oracle);
        List<String> msgs = new ArrayList<>();
        CommandSender legacyAdmin = sender(false, Set.of("fugu.servershop.admin"), msgs);

        assertTrue(cmd.onCommand(legacyAdmin, DUMMY_COMMAND, "fuguprice", new String[] {"reset-to-table", "--all"}));
        assertTrue(cmd.onCommand(legacyAdmin, DUMMY_COMMAND, "fuguprice", new String[] {"reset-to-table", "diamond"}));
        assertTrue(cmd.onCommand(legacyAdmin, DUMMY_COMMAND, "fuguprice", new String[] {"reset-to-table", "bedrock"}));

        assertEquals(List.of("--all", "diamond", "bedrock"), oracle.calls);
        assertEquals(3, msgs.size());
        assertTrue(msgs.get(0).contains("値段表へ戻しました（2件）"));
        assertTrue(msgs.get(0).contains("2026-11-02 02:00"));
        assertTrue(msgs.get(1).contains("値段表へ戻しました（1件）"));
        assertEquals("表に無いアイテムです: bedrock", msgs.get(2));
    }

    @Test
    void handlesMissingOracleAndTabCompletion() {
        FuguPriceCommand missingCmd = new FuguPriceCommand(() -> null);
        List<String> msgs = new ArrayList<>();
        CommandSender op = sender(true, Set.of(), msgs);
        assertTrue(missingCmd.onCommand(op, DUMMY_COMMAND, "fuguprice", new String[] {"reset-to-table", "--all"}));
        assertEquals(List.of("値段表が使えません（FuguCore）"), msgs);

        FakeOracle oracle = new FakeOracle();
        FuguPriceCommand cmd = new FuguPriceCommand(() -> oracle);
        CommandSender nonAdmin = sender(false, Set.of(), new ArrayList<>());
        assertEquals(List.of(), cmd.onTabComplete(nonAdmin, DUMMY_COMMAND, "fuguprice", new String[] {""}));
        assertEquals(List.of("reset-to-table"), cmd.onTabComplete(op, DUMMY_COMMAND, "fuguprice", new String[] {"res"}));
        assertEquals(
                List.of("minecraft:diamond", "minecraft:iron_ingot"),
                cmd.onTabComplete(op, DUMMY_COMMAND, "fuguprice", new String[] {"reset-to-table", "minecraft:"}));
        assertEquals(
                List.of("--all"),
                cmd.onTabComplete(op, DUMMY_COMMAND, "fuguprice", new String[] {"reset-to-table", "--"}));
    }

    private static CommandSender sender(boolean op, Set<String> permissions, List<String> messages) {
        return (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("isOp".equals(name)) {
                        return op;
                    }
                    if ("hasPermission".equals(name) && args != null && args.length == 1) {
                        return args[0] instanceof String p && permissions.contains(p);
                    }
                    if ("sendMessage".equals(name) && args != null && args.length >= 1 && args[0] instanceof String s) {
                        messages.add(s);
                        return null;
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    if (method.getReturnType() == int.class) {
                        return 0;
                    }
                    if (method.getReturnType() == long.class) {
                        return 0L;
                    }
                    return null;
                });
    }

    private static final class FakeOracle implements PriceOracleService {
        final List<String> calls = new ArrayList<>();
        // 2026-11-02 02:00 Asia/Tokyo == 2026-11-01T17:00:00Z
        private static final long PAUSED_EPOCH = 1793552400L;

        @Override
        public List<Quote> listQuotes() {
            return List.of();
        }

        @Override
        public Optional<Quote> getQuote(String targetId) {
            return Optional.empty();
        }

        @Override
        public ApplyResult apply(ApplyRequest request) {
            return ApplyResult.fail("UNSUPPORTED", "test");
        }

        @Override
        public List<BasePrice> baseTable() {
            return List.of(
                    new BasePrice("minecraft:diamond", 100.0),
                    new BasePrice("minecraft:iron_ingot", 10.0));
        }

        @Override
        public TableReset resetToTable(String targetId) {
            calls.add(targetId);
            if ("--all".equals(targetId)) {
                return new TableReset(2, PAUSED_EPOCH);
            }
            if ("diamond".equals(targetId) || "minecraft:diamond".equals(targetId)) {
                return new TableReset(1, PAUSED_EPOCH);
            }
            return new TableReset(0, 0L);
        }

        @Override
        public long jevPausedUntilEpochSec() {
            return 0L;
        }

        @Override
        public List<String> readyDirtyTargets(long nowEpochSec) {
            return List.of();
        }

        @Override
        public void clearDirtyTargets(List<String> targetIds) {}

        @Override
        public void clearAllDirty() {}
    }
}

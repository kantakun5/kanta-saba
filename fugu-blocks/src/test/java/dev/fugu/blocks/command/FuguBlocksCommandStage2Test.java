package dev.fugu.blocks.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.model.GateState;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;

/**
 * P2-8 command gate + P1-3 writer dispatch: HALTED/DRAINING reject every
 * mutation (zero port writes) while read-only status/inspection/orders keep
 * working; the Bukkit entry dispatches onto the writer executor and marshals
 * replies back through the main dispatcher.
 */
class FuguBlocksCommandStage2Test {

    private static final String UUID = "123e4567-e89b-42d3-a456-426614174000";
    private static final Set<String> USE = Set.of(FuguBlocksCommand.PERM_USE);
    private static final Set<String> ADMIN =
            Set.of(FuguBlocksCommand.PERM_USE, FuguBlocksCommand.PERM_ADMIN);

    private static final class FakePort implements FuguBlocksCommand.Port {
        GateState gate = GateState.OPEN;
        int writeCalls;
        int readCalls;

        @Override
        public GateState gateState() {
            return gate;
        }

        @Override
        public List<String> statusLines() {
            readCalls++;
            return List.of("state=RUNNING gate=" + gate);
        }

        @Override
        public String drain(String actor) {
            writeCalls++;
            return "drained";
        }

        @Override
        public String inspect(String world, int x, int y, int z) {
            readCalls++;
            return "cell " + world;
        }

        @Override
        public String quarantineResult(String actor) {
            readCalls++;
            return "quarantine refused";
        }

        @Override
        public List<String> ordersLines(String actor, boolean adminView) {
            readCalls++;
            return List.of("ord-1");
        }

        @Override
        public FuguBlocksCommand.DeleteReceipt generalDelete(String actor, String def, long rev) {
            writeCalls++;
            return FuguBlocksCommand.DeleteReceipt.ok("def=" + def);
        }

        @Override
        public FuguBlocksCommand.DeleteReceipt adminTombstone(String actor, String def, Long rev) {
            writeCalls++;
            return FuguBlocksCommand.DeleteReceipt.ok("def=" + def);
        }

        @Override
        public String claim(String actor, String orderId) {
            writeCalls++;
            return "claimed " + orderId;
        }

        @Override
        public String useCommand(String commandName, String actor, String[] args) {
            writeCalls++;
            return "ok " + commandName;
        }
    }

    @Test
    void haltedRejectsAllMutationsButAllowsReadOnly() {
        var port = new FakePort();
        port.gate = GateState.HALTED;
        var command = new FuguBlocksCommand(port);

        assertFalse(command.execute("blockgen", UUID, USE,
                new String[] {"create", "16", "x"}).success());
        assertFalse(command.execute("blockstudio", UUID, USE,
                new String[] {"claim", "o-1"}).success());
        assertFalse(command.execute("blockstudio", UUID, USE,
                new String[] {"publish", "def1", "1", "100"}).success());
        assertFalse(command.execute("blockstudio", UUID, USE,
                new String[] {"delete", "def1", "1"}).success());
        assertFalse(command.execute("blockadmin", UUID, ADMIN,
                new String[] {"tombstone", "def1"}).success());
        assertFalse(command.execute("blockadmin", UUID, ADMIN,
                new String[] {"drain"}).success());
        assertEquals(0, port.writeCalls, "no mutating port call while HALTED");

        assertTrue(command.execute("blockadmin", UUID, ADMIN,
                new String[] {"status"}).success());
        assertTrue(command.execute("blockadmin", UUID, ADMIN,
                new String[] {"inspect", "world", "1", "2", "3"}).success());
        assertTrue(command.execute("blockadmin", UUID, ADMIN,
                new String[] {"orders"}).success());
        assertTrue(command.execute("blockstudio", UUID, USE,
                new String[] {"orders"}).success());
        assertEquals(0, port.writeCalls, "read-only surface stays read-only");
        assertTrue(port.readCalls >= 4);
    }

    @Test
    void drainingRejectsMutations() {
        var port = new FakePort();
        port.gate = GateState.DRAINING;
        var command = new FuguBlocksCommand(port);
        assertFalse(command.execute("blockstudio", UUID, USE,
                new String[] {"quote", "REGISTER_PAID", "draft-1", "0"}).success());
        assertFalse(command.execute("blockgen", UUID, USE,
                new String[] {"discard", "d1", "0", "0"}).success());
        assertEquals(0, port.writeCalls);
        assertTrue(command.execute("blockadmin", UUID, ADMIN,
                new String[] {"diag"}).success());
    }

    @Test
    void openGateAllowsMutations() {
        var port = new FakePort();
        var command = new FuguBlocksCommand(port);
        assertTrue(command.execute("blockstudio", UUID, USE,
                new String[] {"claim", "o-9"}).success());
        assertTrue(command.execute("blockadmin", UUID, ADMIN,
                new String[] {"drain"}).success());
        assertEquals(2, port.writeCalls);
    }

    @Test
    void onCommandDispatchesToWriterAndMarshalsReplyToMain() {
        var port = new FakePort();
        List<String> sent = new ArrayList<>();
        List<Runnable> mainTasks = new ArrayList<>();
        Executor directWriter = Runnable::run;
        Consumer<Runnable> mainDispatcher = task -> {
            mainTasks.add(task);
            task.run();
        };
        var command = new FuguBlocksCommand(port, directWriter, mainDispatcher);
        CommandSender sender = (CommandSender) Proxy.newProxyInstance(
                FuguBlocksCommandStage2Test.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> true;
                    case "sendMessage" -> {
                        sent.add(String.valueOf(args[0]));
                        yield null;
                    }
                    case "getName" -> "tester";
                    default -> null;
                });
        boolean handled = command.onCommand(sender, null, "blockadmin", new String[] {"status"});
        assertTrue(handled);
        assertEquals(1, port.readCalls, "status executed through the writer-dispatched entry");
        assertEquals(1, mainTasks.size(), "reply marshaled back through the main dispatcher");
        assertTrue(sent.stream().anyMatch(line -> line.contains("gate=OPEN")), sent.toString());
    }
}

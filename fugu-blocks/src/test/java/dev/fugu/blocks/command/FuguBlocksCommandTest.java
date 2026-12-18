package dev.fugu.blocks.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * FuguBlocksCommand (design 6.1): read-only status/info/diag, permission
 * checks per plugin.yml, strict general-vs-admin delete separation, and zero
 * bypass surface (no test/coexistence/maintenance-force subcommands reach the port).
 */
class FuguBlocksCommandTest {

    private static final String UUID = "123e4567-e89b-42d3-a456-426614174000";
    private static final Set<String> USE = Set.of(FuguBlocksCommand.PERM_USE);
    private static final Set<String> ADMIN = Set.of(FuguBlocksCommand.PERM_ADMIN);

    private static final class FakePort implements FuguBlocksCommand.Port {
        int statusCalls;
        int writeCalls;
        final List<String> generalDeletes = new ArrayList<>();
        final List<String> adminDeletes = new ArrayList<>();
        final List<String> claims = new ArrayList<>();
        final List<String> useCommands = new ArrayList<>();

        int totalCalls() {
            return statusCalls + writeCalls + generalDeletes.size() + adminDeletes.size()
                    + claims.size() + useCommands.size();
        }

        @Override
        public List<String> statusLines() {
            statusCalls++;
            return List.of("state=RUNNING gate=OPEN", "haltReason=-");
        }

        @Override
        public String drain(String actorUuidOrNull) {
            writeCalls++;
            return "drained";
        }

        @Override
        public String inspect(String worldName, int x, int y, int z) {
            return "cell " + worldName + " " + x + "," + y + "," + z;
        }

        @Override
        public String quarantineResult(String actorUuidOrNull) {
            writeCalls++;
            return "quarantine refused";
        }

        @Override
        public List<String> ordersLines(String actorUuidOrNull, boolean adminView) {
            return List.of("ord-1 CREATED");
        }

        @Override
        public FuguBlocksCommand.DeleteReceipt generalDelete(String actorUuid, String blockDefId, long baseRev) {
            generalDeletes.add(actorUuid + "|" + blockDefId + "|" + baseRev);
            writeCalls++;
            return FuguBlocksCommand.DeleteReceipt.ok("def=" + blockDefId);
        }

        @Override
        public FuguBlocksCommand.DeleteReceipt adminTombstone(
                String actorUuidOrNull, String blockDefId, Long expectedRevision) {
            adminDeletes.add(actorUuidOrNull + "|" + blockDefId + "|" + expectedRevision);
            writeCalls++;
            return FuguBlocksCommand.DeleteReceipt.ok("def=" + blockDefId);
        }

        @Override
        public String claim(String actorUuid, String orderId) {
            claims.add(actorUuid + "|" + orderId);
            writeCalls++;
            return "claimed " + orderId;
        }

        @Override
        public String useCommand(String commandName, String actorUuid, String[] args) {
            useCommands.add(commandName + "|" + String.join(" ", args));
            writeCalls++;
            return "ok";
        }
    }

    private FakePort port;
    private FuguBlocksCommand command;

    @BeforeEach
    void setUp() {
        port = new FakePort();
        command = new FuguBlocksCommand(port);
    }

    @Test
    void statusInfoDiagAreReadOnly() {
        for (String sub : List.of("status", "info", "diag")) {
            var outcome = command.execute("blockadmin", UUID, ADMIN, new String[] {sub});
            assertTrue(outcome.success(), sub);
            assertTrue(outcome.lines().stream().anyMatch(line -> line.contains("haltReason=")), sub);
        }
        assertEquals(3, port.statusCalls);
        assertEquals(0, port.writeCalls, "status family must never mutate");
    }

    @Test
    void permissionsEnforcedPerPluginYml() {
        var noAdmin = command.execute("blockadmin", UUID, USE, new String[] {"status"});
        assertFalse(noAdmin.success());
        assertEquals(List.of(FuguBlocksCommand.NO_PERMISSION), noAdmin.lines());
        assertEquals(0, port.totalCalls());

        var noUse = command.execute("blockstudio", UUID, Set.of(), new String[] {"orders"});
        assertFalse(noUse.success());
        assertEquals(0, port.totalCalls());

        var adminDrainDenied = command.execute("blockadmin", UUID, USE, new String[] {"drain"});
        assertFalse(adminDrainDenied.success());
        assertEquals(0, port.writeCalls, "drain must not run without admin permission");
    }

    @Test
    void generalAndAdminDeleteAreStrictlySeparated() {
        var general = command.execute("blockstudio", UUID, USE,
                new String[] {"delete", "def1", "3"});
        assertTrue(general.success());
        assertEquals(List.of(UUID + "|def1|3"), port.generalDeletes);
        assertTrue(port.adminDeletes.isEmpty());

        var admin = command.execute("blockadmin", UUID, ADMIN,
                new String[] {"tombstone", "def2", "--expected-rev", "5"});
        assertTrue(admin.success());
        assertEquals(List.of(UUID + "|def2|5"), port.adminDeletes);
        assertEquals(1, port.generalDeletes.size(), "admin path must not reuse the general entry");

        // The delete alias under blockadmin is the same ADMIN entry, never the general one.
        var alias = command.execute("blockadmin", UUID, ADMIN,
                new String[] {"delete", "def3"});
        assertTrue(alias.success());
        assertEquals(2, port.adminDeletes.size());
        assertTrue(port.adminDeletes.get(1).contains("def3|null"));
    }

    @Test
    void noBypassSurfaceExists() {
        for (String sub : List.of("bypass", "force", "repair", "sweep", "approve", "restore")) {
            var outcome = command.execute("blockadmin", UUID, ADMIN, new String[] {sub});
            assertFalse(outcome.success(), sub);
        }
        var blockgenBypass = command.execute("blockgen", UUID, USE, new String[] {"bypass"});
        assertFalse(blockgenBypass.success());
        assertEquals(0, port.totalCalls(), "refused subcommands must never reach the port");
    }

    @Test
    void claimOrdersAndTrioDelegateToDistinctEntries() {
        var claim = command.execute("blockstudio", UUID, USE, new String[] {"claim", "ord-9"});
        assertTrue(claim.success());
        assertEquals(List.of(UUID + "|ord-9"), port.claims);

        var publish = command.execute("blockstudio", UUID, USE,
                new String[] {"publish", "def1", "2", "1000"});
        var unpublish = command.execute("blockstudio", UUID, USE,
                new String[] {"unpublish", "def1", "3"});
        var price = command.execute("blockstudio", UUID, USE,
                new String[] {"price", "def1", "4", "2000", "PUBLIC"});
        assertTrue(publish.success() && unpublish.success() && price.success());
        assertTrue(port.useCommands.get(0).contains("publish"));
        assertTrue(port.useCommands.get(1).contains("unpublish"));
        assertTrue(port.useCommands.get(2).contains("price"));
        assertFalse(port.useCommands.get(2).contains("publish def1"),
                "price entry must stay distinct from publish");
    }

    @Test
    void consoleCannotUsePlayerOnlyEntriesButAdminReadWorks() {
        var general = command.execute("blockstudio", null, USE, new String[] {"delete", "def1", "1"});
        assertFalse(general.success());
        assertTrue(port.generalDeletes.isEmpty());

        var status = command.execute("blockadmin", null, ADMIN, new String[] {"status"});
        assertTrue(status.success());
    }
}

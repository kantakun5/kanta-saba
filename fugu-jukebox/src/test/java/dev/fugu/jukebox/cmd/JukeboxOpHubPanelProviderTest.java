package dev.fugu.jukebox.cmd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;

class JukeboxOpHubPanelProviderTest {
    @Test
    void buildViewShowsStatsAndTwoStepConfirmations() {
        HubPanelView view =
                JukeboxOpHubPanelProvider.buildView(
                        "GATEWAY",
                        List.of(new JukeboxOpHubPanelProvider.SessionSummary("Alice", "BACKPACK", "Song A")),
                        2,
                        5 * 1024 * 1024L,
                        50 * 1024 * 1024L,
                        null);
        assertEquals("op_jukebox", view.entryId());
        assertTrue(view.title().contains("OP専用"));
        assertEquals("1件", view.metrics().get(0).value());
        assertEquals("2件", view.metrics().get(1).value());
        assertEquals("5.0 MB", view.metrics().get(2).value());
        assertEquals(3, view.actions().size());
        assertEquals(JukeboxOpHubPanelProvider.ACTION_REQ_RELOAD, view.actions().get(0).id());
        assertEquals(JukeboxOpHubPanelProvider.ACTION_REQ_CLEANUP, view.actions().get(1).id());
        assertEquals(JukeboxOpHubPanelProvider.ACTION_REQ_CANCEL_JOBS, view.actions().get(2).id());
        assertTrue(view.actions().get(2).enabled());

        HubPanelView confirm =
                JukeboxOpHubPanelProvider.buildView(
                        "GATEWAY",
                        List.of(),
                        0,
                        0L,
                        0L,
                        JukeboxOpHubPanelProvider.PendingOp.CLEANUP);
        assertEquals(2, confirm.actions().size());
        assertEquals(JukeboxOpHubPanelProvider.ACTION_CONFIRM_CLEANUP, confirm.actions().get(0).id());
        assertEquals(JukeboxOpHubPanelProvider.ACTION_CANCEL_OP, confirm.actions().get(1).id());

        HubPanelView denied = JukeboxOpHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugujukebox.admin", denied.sections().get(0).rows().get(0).value());
    }

    @Test
    void jbStatusRequiresUsePermission() {
        JukeboxCommand cmd = new JukeboxCommand(null);
        List<String> messages = new ArrayList<>();
        CommandSender unpermitted =
                (CommandSender) Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[] {CommandSender.class},
                        (p, m, a) -> switch (m.getName()) {
                            case "hasPermission" -> false;
                            case "sendMessage" -> {
                                if (a != null && a.length > 0 && a[0] instanceof Component c) {
                                    messages.add(PlainTextComponentSerializer.plainText().serialize(c));
                                }
                                yield null;
                            }
                            default -> null;
                        });
        Command dummyCmd =
                new Command("jukebox") {
                    @Override
                    public boolean execute(
                            CommandSender sender, String commandLabel, String[] args) {
                        return false;
                    }
                };

        assertTrue(cmd.onCommand(unpermitted, dummyCmd, "jb", new String[] {"status"}));
        assertTrue(messages.stream().anyMatch(s -> s.contains("権限がありません")));
    }

    @Test
    void tabCompletionHidesAdminSubcommandsAndActiveJobsFromNonAdmins() {
        JukeboxCommand cmd = new JukeboxCommand(
                null,
                () -> List.of("job-secret-1", "job-secret-2"),
                () -> List.of("Alice", "Bob"));
        Command dummyCmd = new Command("jukebox") {
            @Override
            public boolean execute(CommandSender sender, String commandLabel, String[] args) {
                return false;
            }
        };
        CommandSender nonAdmin = sender(false, false);
        CommandSender permAdmin = sender(true, false);
        CommandSender opAdmin = sender(false, true);

        List<String> nonAdminRoot = cmd.onTabComplete(nonAdmin, dummyCmd, "jb", new String[] {""});
        assertTrue(nonAdminRoot.contains("play"));
        assertTrue(nonAdminRoot.contains("status"));
        assertFalse(nonAdminRoot.contains("reload"));
        assertFalse(nonAdminRoot.contains("admin"));
        assertTrue(cmd.onTabComplete(nonAdmin, dummyCmd, "jb", new String[] {"rel"}).isEmpty());
        assertEquals(List.of("add"), cmd.onTabComplete(nonAdmin, dummyCmd, "jb", new String[] {"ad"}));
        assertTrue(cmd.onTabComplete(nonAdmin, dummyCmd, "jb", new String[] {"adm"}).isEmpty());
        assertTrue(cmd.onTabComplete(nonAdmin, dummyCmd, "jb", new String[] {"admin", ""}).isEmpty());
        assertTrue(cmd.onTabComplete(nonAdmin, dummyCmd, "jb", new String[] {"admin", "cancel", ""}).isEmpty());
        assertTrue(cmd.onTabComplete(nonAdmin, dummyCmd, "jb", new String[] {"admin", "recover", ""}).isEmpty());

        for (CommandSender admin : List.of(permAdmin, opAdmin)) {
            List<String> adminRoot = cmd.onTabComplete(admin, dummyCmd, "jb", new String[] {""});
            assertTrue(adminRoot.contains("reload"));
            assertTrue(adminRoot.contains("admin"));
            assertEquals(
                    List.of("cancel", "cleanup", "recover"),
                    cmd.onTabComplete(admin, dummyCmd, "jb", new String[] {"admin", ""}));
            assertEquals(
                    List.of("job-secret-1", "job-secret-2"),
                    cmd.onTabComplete(admin, dummyCmd, "jb", new String[] {"admin", "cancel", ""}));
            assertEquals(
                    List.of("Alice", "Bob"),
                    cmd.onTabComplete(admin, dummyCmd, "jb", new String[] {"admin", "recover", ""}));
        }
    }

    private static CommandSender sender(boolean hasAdminPerm, boolean isOp) {
        return (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (p, m, a) -> switch (m.getName()) {
                    case "hasPermission" -> hasAdminPerm && a != null && a.length > 0 && "fugujukebox.admin".equals(a[0]);
                    case "isOp" -> isOp;
                    default -> null;
                });
    }
}

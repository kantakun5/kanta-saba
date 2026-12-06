package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.List;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;

class SoundboardOpHubPanelProviderTest {
    @Test
    void buildViewShowsPackStatusAndTwoStepActions() {
        HubPanelView view = SoundboardOpHubPanelProvider.buildView(30, 6, true, true, null);
        assertEquals("op_soundboard", view.entryId());
        assertTrue(view.title().contains("OP専用"));
        assertEquals("30件", view.metrics().get(0).value());
        assertEquals("6件", view.metrics().get(1).value());
        assertEquals("配信中", view.metrics().get(2).value());
        assertEquals(2, view.actions().size());
        assertEquals(SoundboardOpHubPanelProvider.ACTION_REQ_RELOAD, view.actions().get(0).id());
        assertEquals(SoundboardOpHubPanelProvider.ACTION_REQ_IMPORT, view.actions().get(1).id());

        HubPanelView confirmImport =
                SoundboardOpHubPanelProvider.buildView(
                        30, 6, true, true, SoundboardOpHubPanelProvider.PendingOp.IMPORT);
        assertEquals(2, confirmImport.actions().size());
        assertEquals(SoundboardOpHubPanelProvider.ACTION_CONFIRM_IMPORT, confirmImport.actions().get(0).id());
        assertEquals(SoundboardOpHubPanelProvider.ACTION_CANCEL_OP, confirmImport.actions().get(1).id());

        HubPanelView denied = SoundboardOpHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.soundboard.admin", denied.sections().get(0).rows().get(0).value());
    }

    @Test
    void suggestHidesAdminSubcommandsFromNonAdmins() {
        SoundboardCommand command = new SoundboardCommand(null);
        CommandSourceStack nonAdminStack = stackFor(false, false);
        CommandSourceStack permAdminStack = stackFor(true, false);
        CommandSourceStack opAdminStack = stackFor(false, true);

        Collection<String> nonAdmin = command.suggest(nonAdminStack, new String[] {""});
        assertTrue(nonAdmin.contains("help"));
        assertTrue(nonAdmin.contains("volume"));
        assertFalse(nonAdmin.contains("reload"));
        assertFalse(nonAdmin.contains("importdiscord"));
        assertTrue(command.suggest(nonAdminStack, new String[] {"re"}).isEmpty());
        assertTrue(command.suggest(nonAdminStack, new String[] {"im"}).isEmpty());

        for (CommandSourceStack adminStack : List.of(permAdminStack, opAdminStack)) {
            Collection<String> admin = command.suggest(adminStack, new String[] {""});
            assertTrue(admin.contains("help"));
            assertTrue(admin.contains("volume"));
            assertTrue(admin.contains("reload"));
            assertTrue(admin.contains("importdiscord"));
        }
    }

    private static CommandSourceStack stackFor(boolean hasAdminPerm, boolean isOp) {
        CommandSender sender = (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (p, m, a) -> switch (m.getName()) {
                    case "hasPermission" -> hasAdminPerm && a != null && a.length > 0 && "fugu.soundboard.admin".equals(a[0]);
                    case "isOp" -> isOp;
                    default -> null;
                });
        return (CommandSourceStack) Proxy.newProxyInstance(
                CommandSourceStack.class.getClassLoader(),
                new Class<?>[] {CommandSourceStack.class},
                (p, m, a) -> "getSender".equals(m.getName()) ? sender : null);
    }
}

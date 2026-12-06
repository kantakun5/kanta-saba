package dev.fugu.bags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

final class BagsUiAndSecurityTest {
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_]{1,32}");

    private static final class StubItem extends ItemStack {
        private final Material type;
        private final String bagInstanceId;

        StubItem(Material type, String bagInstanceId) {
            this.type = type;
            this.bagInstanceId = bagInstanceId;
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public boolean hasItemMeta() {
            return bagInstanceId != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            if (bagInstanceId == null) {
                return null;
            }
            PersistentDataContainer pdc =
                    (PersistentDataContainer)
                            Proxy.newProxyInstance(
                                    PersistentDataContainer.class.getClassLoader(),
                                    new Class<?>[] {PersistentDataContainer.class},
                                    (proxy, method, args) -> {
                                        if ("get".equals(method.getName())
                                                && BagItems.INSTANCE_KEY.equals(args[0])) {
                                            return bagInstanceId;
                                        }
                                        return null;
                                    });
            return (ItemMeta)
                    Proxy.newProxyInstance(
                            ItemMeta.class.getClassLoader(),
                            new Class<?>[] {ItemMeta.class},
                            (proxy, method, args) -> {
                                if ("getPersistentDataContainer".equals(method.getName())) {
                                    return pdc;
                                }
                                return null;
                            });
        }
    }

    private static final class StubRuntime implements BagOpHubPanelProvider.Runtime {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean online = true;
        boolean givePerm = true;
        boolean auditPerm = true;
        UUID targetId = UUID.randomUUID();
        String targetName = "Alice";
        UUID givenTo;
        BagRarity givenRarity;
        UUID knownBagId = UUID.randomUUID();

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void runOnMain(Runnable task) {
            task.run();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online;
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            if (BagOpHubPanelProvider.PERM_GIVE.equals(permission)) {
                return givePerm;
            }
            if (BagOpHubPanelProvider.PERM_AUDIT.equals(permission)) {
                return auditPerm;
            }
            return false;
        }

        @Override
        public List<BagOpHubPanelProvider.PlayerChoice> onlinePlayers() {
            return List.of(new BagOpHubPanelProvider.PlayerChoice(targetId, targetName));
        }

        @Override
        public int storedBagCount() {
            return 3;
        }

        @Override
        public boolean giveBag(UUID target, BagRarity rarity) {
            givenTo = target;
            givenRarity = rarity;
            return true;
        }

        @Override
        public BagOpHubPanelProvider.AuditSummary auditBag(UUID instanceId) {
            if (!knownBagId.equals(instanceId)) {
                return null;
            }
            return new BagOpHubPanelProvider.AuditSummary(
                    instanceId.toString(),
                    "RARE (レア)",
                    2,
                    27,
                    1,
                    5L,
                    "NONE",
                    false,
                    List.of("diamond ×64"));
        }
    }

    @Test
    void bagCommandTabCompleteHidesAdminSubcommandsFromNormalPlayers() {
        BagCommand cmd = new BagCommand(null);
        Command dummy = new Command("bag") {
            @Override
            public boolean execute(CommandSender sender, String commandLabel, String[] args) {
                return true;
            }
        };

        CommandSender normal = sender(false, false);
        assertEquals(List.of(), cmd.onTabComplete(normal, dummy, "bag", new String[] {""}));
        assertEquals(List.of(), cmd.onTabComplete(normal, dummy, "bag", new String[] {"g"}));
        assertEquals(List.of(), cmd.onTabComplete(normal, dummy, "bag", new String[] {"give", "Alice", ""}));

        CommandSender auditOnly = sender(false, true);
        assertEquals(List.of("audit"), cmd.onTabComplete(auditOnly, dummy, "bag", new String[] {""}));
        assertEquals(List.of(), cmd.onTabComplete(auditOnly, dummy, "bag", new String[] {"give", "Alice", ""}));

        CommandSender giveOnly = sender(true, false);
        assertEquals(List.of("give"), cmd.onTabComplete(giveOnly, dummy, "bag", new String[] {""}));
        assertEquals(
                List.of("common", "uncommon", "rare", "epic", "legendary"),
                cmd.onTabComplete(giveOnly, dummy, "bag", new String[] {"give", "Alice", ""}));
    }

    @Test
    void bagPickerDetectsMultipleCarriedBagsAndSizesInventory() {
        assertEquals(27, BagPickerGui.inventorySizeFor(2));
        assertEquals(27, BagPickerGui.inventorySizeFor(18));
        assertEquals(54, BagPickerGui.inventorySizeFor(19));
        assertEquals(List.of(), BagPickerGui.findBagSlots(new ItemStack[0]));

        ItemStack[] inv =
                new ItemStack[] {
                    new StubItem(Material.STONE, null),
                    new StubItem(Material.BUNDLE, UUID.randomUUID().toString()),
                    null,
                    new StubItem(Material.BUNDLE, UUID.randomUUID().toString())
                };
        assertEquals(List.of(1, 3), BagPickerGui.findBagSlots(inv));
    }

    @Test
    void opBagsPanelEnforcesPermissionsAndTwoStepGiveAndAudit() {
        StubRuntime rt = new StubRuntime();
        BagOpHubPanelProvider provider = new BagOpHubPanelProvider(rt);
        assertEquals(Set.of("op_bags"), provider.supportedEntryIds());
        UUID opId = UUID.randomUUID();

        rt.givePerm = false;
        rt.auditPerm = false;
        HubPanelView denied = provider.inspect(HubPanelRequest.inspect(opId, "Op", "op_bags")).join();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());

        // Audit-only cannot req_give
        rt.auditPerm = true;
        HubPanelView auditDeniedGive =
                provider.act(HubPanelRequest.action(opId, "Op", "op_bags", "req_give", "")).join();
        assertEquals(HubPanelView.TONE_DANGER, auditDeniedGive.noticeTone());
        assertNull(rt.givenTo);

        // Give + Audit enabled
        rt.givePerm = true;
        HubPanelView initial = provider.inspect(HubPanelRequest.inspect(opId, "Op", "op_bags")).join();
        assertSafeIds(initial);
        assertNotNull(initial.input());
        provider.act(HubPanelRequest.action(opId, "Op", "op_bags", "pick_p_0", "")).join();
        provider.act(HubPanelRequest.action(opId, "Op", "op_bags", "cycle_rarity", "")).join();
        HubPanelView reqGive = provider.act(HubPanelRequest.action(opId, "Op", "op_bags", "req_give", "")).join();
        assertSafeIds(reqGive);
        assertNull(rt.givenTo);
        HubPanelView confirmed = provider.act(HubPanelRequest.action(opId, "Op", "op_bags", "confirm_give", "")).join();
        assertEquals(rt.targetId, rt.givenTo);
        assertEquals(BagRarity.UNCOMMON, rt.givenRarity);
        assertEquals(HubPanelView.TONE_OK, confirmed.noticeTone());

        // Audit by UUID
        HubPanelView audited =
                provider.act(
                        HubPanelRequest.action(
                                opId, "Op", "op_bags", "audit_bag", rt.knownBagId.toString()))
                        .join();
        assertEquals(HubPanelView.TONE_OK, audited.noticeTone());
        assertTrue(audited.sections().stream().anyMatch(s -> "バッグ監査".equals(s.heading())));
    }

    private static void assertSafeIds(HubPanelView view) {
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(SAFE_ID.matcher(action.id()).matches());
        }
        for (HubPanelView.Section sec : view.sections()) {
            for (HubPanelView.Row row : sec.rows()) {
                if (row.hasAction()) {
                    assertTrue(SAFE_ID.matcher(row.actionId()).matches());
                }
            }
        }
    }

    private static CommandSender sender(boolean canGive, boolean canAudit) {
        return (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (proxy, method, args) -> {
                    if ("hasPermission".equals(method.getName())) {
                        if ("fugu.bag.give".equals(args[0])) return canGive;
                        if ("fugu.bag.audit".equals(args[0])) return canAudit;
                        return false;
                    }
                    return false;
                });
    }
}

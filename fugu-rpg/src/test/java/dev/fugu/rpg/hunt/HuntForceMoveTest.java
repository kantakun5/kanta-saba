package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.LivingEntity;
import org.junit.jupiter.api.Test;

/** OP専用 {@code /hunt force-move <move_name>} のガード・権限・Tab補完。 */
class HuntForceMoveTest {

    @Test
    void forceAshvaldMoveRejectsNullBossNullMoveClosedAndNonAshvald() throws Exception {
        HuntBossKit ashvald = newKit(HuntKitKind.ASHVALD);
        assertFalse(ashvald.forceAshvaldMove(null, HuntAshvaldMove.MOLTEN_JUDGMENT));
        assertFalse(ashvald.forceAshvaldMove(livingBoss(), null));

        HuntBossKit nikillum = newKit(HuntKitKind.NIKILLUM);
        assertFalse(nikillum.forceAshvaldMove(livingBoss(), HuntAshvaldMove.MOLTEN_JUDGMENT));

        Field closed = HuntBossKit.class.getDeclaredField("closed");
        closed.setAccessible(true);
        closed.setBoolean(ashvald, true);
        assertFalse(ashvald.forceAshvaldMove(livingBoss(), HuntAshvaldMove.DELAYED_CLEAVE));
    }

    @Test
    void forceMoveCommandRequiresAdminPermission() {
        List<String> sent = new ArrayList<>();
        CommandSender sender = sender(sent, false);
        boolean handled =
                new HuntCommand(null, null)
                        .onCommand(
                                sender, null, "hunt", new String[] {"force-move", "MOLTEN_JUDGMENT"});
        assertTrue(handled);
        assertEquals(1, sent.size());
        assertTrue(sent.get(0).contains("OP"), sent.get(0));
    }

    @Test
    void forceMoveTabCompletesSubcommandAndAshvaldMoves() {
        HuntCommand command = new HuntCommand(null, null);
        CommandSender sender = sender(new ArrayList<>(), true);

        assertTrue(
                command.onTabComplete(sender, null, "hunt", new String[] {"force-m"})
                        .contains("force-move"));
        assertTrue(
                command.onTabComplete(sender, null, "hunt", new String[] {"force-move", "mol"})
                        .contains("MOLTEN_JUDGMENT"));
        assertEquals(
                HuntAshvaldMove.values().length,
                command.onTabComplete(sender, null, "hunt", new String[] {"force-move", ""}).size());
    }

    @Test
    void forceMoveImplementationFollowsAshvaldSpec() throws Exception {
        String kit = Files.readString(Path.of("src/main/java/dev/fugu/rpg/hunt/HuntBossKit.java"));
        assertTrue(
                kit.contains(
                        "public boolean forceAshvaldMove(LivingEntity boss, HuntAshvaldMove move)"));
        assertTrue(kit.contains("kind != HuntKitKind.ASHVALD"));
        assertTrue(kit.contains("telegraph.cancelAll()"));
        assertTrue(kit.contains("ashvaldInvulnerable = false"));
        assertTrue(kit.contains("ashvaldPhase = Math.max(ashvaldPhase, move.minPhase())"));
        assertTrue(kit.contains("startAshvald(boss, move)"));

        String service =
                Files.readString(Path.of("src/main/java/dev/fugu/rpg/hunt/HuntService.java"));
        assertTrue(service.contains("public String forceAshvaldMove(String moveName)"));
        assertTrue(service.contains("HuntAshvaldMove.valueOf(normalized)"));
        assertTrue(service.contains("enc.kit.forceAshvaldMove(boss, move)"));
        assertTrue(service.contains("toUpperCase(Locale.ROOT)"));
        assertTrue(service.contains("replace('-', '_')"));

        String command =
                Files.readString(Path.of("src/main/java/dev/fugu/rpg/hunt/HuntCommand.java"));
        assertTrue(command.contains("case \"force-move\""));
        assertTrue(command.contains("sender.hasPermission(\"fugu.hunt.admin\")"));
        assertTrue(command.contains("hunt.forceAshvaldMove(args[1])"));
    }

    private static HuntBossKit newKit(HuntKitKind kind) {
        return new HuntBossKit(
                null,
                null,
                "force-move-test",
                UUID.randomUUID(),
                List.of(),
                id -> true,
                kind);
    }

    private static LivingEntity livingBoss() {
        UUID id = UUID.randomUUID();
        return (LivingEntity)
                Proxy.newProxyInstance(
                        HuntForceMoveTest.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        (proxy, method, args) -> {
                            if ("getUniqueId".equals(method.getName())) {
                                return id;
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static CommandSender sender(List<String> sent, boolean admin) {
        return (CommandSender)
                Proxy.newProxyInstance(
                        HuntForceMoveTest.class.getClassLoader(),
                        new Class<?>[] {CommandSender.class},
                        (proxy, method, args) -> {
                            if ("hasPermission".equals(method.getName())) {
                                return admin;
                            }
                            if ("sendMessage".equals(method.getName())
                                    && args != null
                                    && args.length == 1
                                    && args[0] instanceof String text) {
                                sent.add(text);
                            }
                            if ("getName".equals(method.getName())) {
                                return "tester";
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0d;
        }
        return null;
    }
}

package dev.fugu.playerux.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.plaza.PlazaAvailabilitySpi;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/** B-304 GuideChestGui 広場ボタン（スロット50）の純粋判定テスト（Bukkit サーバー不要）。 */
class GuidePlazaButtonTest {

    private static final class FakeSpi implements PlazaAvailabilitySpi {
        private final boolean available;
        private final boolean availableFor;

        FakeSpi(boolean available, boolean availableFor) {
            this.available = available;
            this.availableFor = availableFor;
        }

        @Override
        public boolean isPlazaAvailable() {
            return available;
        }

        @Override
        public boolean isPlazaAvailableFor(UUID playerId) {
            return availableFor;
        }
    }

    private static final class ThrowingSpi implements PlazaAvailabilitySpi {
        @Override
        public boolean isPlazaAvailable() {
            throw new IllegalStateException("store halted");
        }

        @Override
        public boolean isPlazaAvailableFor(UUID playerId) {
            return true;
        }
    }

    private static final class FakePlayer implements java.lang.reflect.InvocationHandler {
        final UUID uuid = UUID.randomUUID();
        final List<String> messages = new ArrayList<>();
        boolean hasPlazaPermission = true;

        Player asPlayer() {
            return (Player)
                    Proxy.newProxyInstance(
                            Player.class.getClassLoader(), new Class<?>[] {Player.class}, this);
        }

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
            String name = method.getName();
            return switch (name) {
                case "getUniqueId" -> uuid;
                case "getName" -> "tester";
                case "hasPermission" -> hasPlazaPermission;
                case "isOnline" -> true;
                case "sendMessage" -> {
                    if (args != null && args.length == 1 && args[0] != null) {
                        messages.add(String.valueOf(args[0]));
                    }
                    yield null;
                }
                default -> defaultValue(method.getReturnType());
            };
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) {
                return false;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == double.class) {
                return 0.0d;
            }
            if (type == float.class) {
                return 0.0f;
            }
            if (type == String.class) {
                return "";
            }
            if (Set.class.isAssignableFrom(type)) {
                return Set.of();
            }
            if (List.class.isAssignableFrom(type)) {
                return List.of();
            }
            return null;
        }
    }

    @Test
    void plazaSlotMappingIsStableAndDoesNotCollideWithExistingSlots() {
        assertEquals(50, GuideChestGui.TOP_PLAZA_SLOT);
        assertTrue(GuideChestGui.isPlazaTopSlot(50));
        assertFalse(GuideChestGui.isPlazaTopSlot(10));
        assertFalse(GuideChestGui.isPlazaTopSlot(22));
        assertFalse(GuideChestGui.isPlazaTopSlot(48));
        assertFalse(GuideChestGui.isPlazaTopSlot(49));
        assertFalse(GuideChestGui.isPlazaTopSlot(0));
        assertTrue(GuideChestGui.chapterForTopSlot(GuideChestGui.TOP_PLAZA_SLOT).isEmpty());
        assertEquals(
                "ch1", GuideChestGui.chapterForTopSlot(10).orElseThrow().id());
    }

    @Test
    void evaluateRequiresSpiPermissionAndPlayer() {
        UUID id = UUID.randomUUID();
        assertFalse(GuideChestGui.evaluatePlazaAvailability(null, id, true));
        assertFalse(GuideChestGui.evaluatePlazaAvailability(new FakeSpi(true, true), null, true));
        assertFalse(GuideChestGui.evaluatePlazaAvailability(new FakeSpi(true, true), id, false));
        assertFalse(GuideChestGui.evaluatePlazaAvailability(new FakeSpi(false, true), id, true));
        assertFalse(GuideChestGui.evaluatePlazaAvailability(new FakeSpi(true, false), id, true));
        assertFalse(GuideChestGui.evaluatePlazaAvailability(new ThrowingSpi(), id, true));
        assertTrue(GuideChestGui.evaluatePlazaAvailability(new FakeSpi(true, true), id, true));
    }

    @Test
    void injectedPredicateDrivesAvailabilityFailClosed() {
        FakePlayer fake = new FakePlayer();
        Player player = fake.asPlayer();

        assertTrue(new GuideChestGui(null, p -> true).isPlazaAvailable(player));
        assertFalse(new GuideChestGui(null, p -> false).isPlazaAvailable(player));
        assertFalse(new GuideChestGui(null, p -> true).isPlazaAvailable(null));
        assertFalse(new GuideChestGui(null, null).isPlazaAvailable(player));
        assertFalse(
                new GuideChestGui(
                                null,
                                p -> {
                                    throw new IllegalStateException("boom");
                                })
                        .isPlazaAvailable(player));
        // 既定コンストラクタはサーバー未起動の単体テスト環境では Fail-Closed になる。
        assertFalse(new GuideChestGui(null).isPlazaAvailable(player));
    }

    @Test
    void plazaButtonCopyMatchesSpecWithoutOverclaim() {
        assertEquals("冒険者広場へ行く", GuideChestGui.PLAZA_TITLE_TEXT);
        assertEquals("体験設備・出発案内・最大9商人の広場へ移動", GuideChestGui.PLAZA_LORE_LINE_1);
        assertEquals("無料・3秒静止詠唱（/hub back で元の場所へ帰還）", GuideChestGui.PLAZA_LORE_LINE_2);
        assertEquals("クリックで /hub を実行します", GuideChestGui.PLAZA_LORE_LINE_3);
        String joined =
                GuideChestGui.PLAZA_TITLE_TEXT
                        + GuideChestGui.PLAZA_LORE_LINE_1
                        + GuideChestGui.PLAZA_LORE_LINE_2
                        + GuideChestGui.PLAZA_LORE_LINE_3;
        assertFalse(joined.contains("必ず9人"), joined);
        assertFalse(joined.contains("全章ここで達成"), joined);
    }
}

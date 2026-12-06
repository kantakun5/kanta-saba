package dev.fugu.paper.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.paper.reward.AchievementRewardService;
import dev.fugu.paper.reward.LoginRewardGui;
import dev.fugu.paper.ticket.GachaTicketRarity;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CoreGuiLayoutTest {
    @Test
    void loginRewardDaySlotsNeverOverwriteCloseSlot26AndSummarizeOverflow() {
        List<LocalDate> eightDays = new ArrayList<>();
        LocalDate start = LocalDate.of(2026, 11, 1);
        for (int i = 0; i < 8; i++) {
            eightDays.add(start.plusDays(i));
        }
        List<LoginRewardGui.DaySlot> eightSlots = invokeLayout(eightDays);
        assertEquals(8, eightSlots.size());
        assertEquals(18, eightSlots.get(0).slot());
        assertEquals(25, eightSlots.get(7).slot());
        assertFalse(eightSlots.get(7).overflow());
        assertTrue(eightSlots.stream().noneMatch(s -> s.slot() >= 26));

        List<LocalDate> twelveDays = new ArrayList<>(eightDays);
        for (int i = 8; i < 12; i++) {
            twelveDays.add(start.plusDays(i));
        }
        List<LoginRewardGui.DaySlot> twelveSlots = invokeLayout(twelveDays);
        assertEquals(8, twelveSlots.size());
        assertEquals(24, twelveSlots.get(6).slot());
        assertEquals(25, twelveSlots.get(7).slot());
        assertTrue(twelveSlots.get(7).overflow());
        assertEquals("+5日", twelveSlots.get(7).title());
        assertEquals("未受取合計 12日", twelveSlots.get(7).lore());
        assertTrue(twelveSlots.stream().noneMatch(s -> s.slot() >= 26));
    }

    @Test
    void achievementPaginationSlicesCorrectlyAndClampsBounds() {
        List<AchievementRewardService.Entry> entries = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            entries.add(
                    new AchievementRewardService.Entry(
                            "minecraft:story/ach_" + i,
                            "story",
                            50_000L,
                            GachaTicketRarity.COMMON,
                            1,
                            i % 3 == 0));
        }

        AchievementGui.PageSlice page0 = AchievementGui.slicePage(entries, 0, 45);
        assertEquals(0, page0.page());
        assertEquals(3, page0.totalPages());
        assertEquals(100, page0.totalEntries());
        assertEquals(34, page0.completedEntries());
        assertEquals(45, page0.entries().size());
        assertEquals("minecraft:story/ach_0", page0.entries().get(0).advancementKey());

        AchievementGui.PageSlice page2 = AchievementGui.slicePage(entries, 99, 45);
        assertEquals(2, page2.page());
        assertEquals(10, page2.entries().size());
        assertEquals("minecraft:story/ach_90", page2.entries().get(0).advancementKey());

        AchievementGui.PageSlice negative = AchievementGui.slicePage(entries, -5, 45);
        assertEquals(0, negative.page());

        AchievementGui.PageSlice empty = AchievementGui.slicePage(List.of(), 0, 45);
        assertEquals(0, empty.page());
        assertEquals(1, empty.totalPages());
        assertTrue(empty.entries().isEmpty());
    }

    private static List<LoginRewardGui.DaySlot> invokeLayout(List<LocalDate> days) {
        try {
            var method = LoginRewardGui.class.getDeclaredMethod("layoutDaySlots", List.class);
            method.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<LoginRewardGui.DaySlot> result =
                    (List<LoginRewardGui.DaySlot>) method.invoke(null, days);
            return result;
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }
}

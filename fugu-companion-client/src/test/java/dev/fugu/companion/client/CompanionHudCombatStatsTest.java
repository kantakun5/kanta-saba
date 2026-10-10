package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.protocol.NoticeS2C;
import org.junit.jupiter.api.Test;

class CompanionHudCombatStatsTest {
    @Test
    void combatStatsNoticeStaysUntilStale() {
        CompanionHudState hud = CompanionHudState.get();
        hud.reset();
        hud.onNoticeBytes(NoticeS2C.plain("combat_stats", "ATK 10  DEF 4  REG +0.4/s").encode());
        long now = System.currentTimeMillis();
        assertEquals("ATK 10  DEF 4  REG +0.4/s", hud.combatStatsLine(now));
        assertEquals("", hud.combatStatsLine(now + 6_000L));
        hud.reset();
        assertTrue(hud.combatStatsLine(now).isEmpty());
    }

    @Test
    void damageAndEquipNotices() {
        CompanionHudState hud = CompanionHudState.get();
        hud.reset();
        hud.onNoticeBytes(NoticeS2C.plain("damage_dealt", "9.5|crit").encode());
        long now = System.currentTimeMillis();
        assertEquals("9.5|crit", hud.lastDamagePopup(now));
        assertEquals("", hud.lastDamagePopup(now + 2_000L));

        hud.onNoticeBytes(NoticeS2C.plain("equip_enchants", "実効エンチャ\n[メイン] 剣").encode());
        assertTrue(hud.equipPanelLines().get(0).contains("実効エンチャ"));
        assertEquals("[メイン] 剣", hud.equipPanelLines().get(1));

        hud.onNoticeBytes(
                NoticeS2C.plain("slot_odds", "スロット 100.00コイン\nRTP 98.70%  当たり 10.95%").encode());
        assertEquals("スロット 100.00コイン", hud.slotOddsLines().get(0));
        assertTrue(hud.slotOddsLines().get(1).contains("98.70%"));
        hud.onNoticeBytes(NoticeS2C.plain("slot_odds", "").encode());
        assertTrue(hud.slotOddsLines().isEmpty());
        hud.reset();
    }

    @Test
    void balanceAbsNoticeShowsYenWithoutStatePacket() {
        CompanionHudState hud = CompanionHudState.get();
        hud.reset();
        assertTrue(!hud.hasMoneyAmount());
        hud.onNoticeBytes(NoticeS2C.plain("balance_abs", "123456").encode());
        assertTrue(hud.hasMoneyAmount());
        assertEquals("1234.56", hud.model().balanceText());
        hud.reset();
        assertTrue(!hud.hasMoneyAmount());
    }
}

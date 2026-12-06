package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List; 
import org.junit.jupiter.api.Test;

class MarketCommandTest {
    @Test
    void tabCompletionHidesAdminSubcommandsAndFxTargetsFromNonAdmins() {
        assertEquals(
                List.of("help", "buy", "sell", "limit", "stop", "portfolio", "pending", "cancel", "history", "news", "notify", "dividend", "classic", "board", "perk", "rank", "earnings"),
                MarketCommand.complete(false, new String[] {""}) );
        assertTrue(MarketCommand.complete(false, new String[] {"perk", ""}).containsAll(List.of("list", "claim", "FUGU", "HOSHI")));
        assertFalse(MarketCommand.complete(false, new String[] {"perk", ""}).contains("USDJPY"));
        assertTrue(MarketCommand.complete(false, new String[] {"perk", "claim", ""}).contains("YAMA"));
        assertEquals(List.of("list"), MarketCommand.complete(false, new String[] {"rank", ""}));
        assertEquals(List.of("list"), MarketCommand.complete(false, new String[] {"earnings", ""}));
        assertEquals(List.of(), MarketCommand.complete(false, new String[] {"admin", "earnings", ""}));
        assertEquals(List.of(), MarketCommand.complete(false, new String[] {"admin", "perk", ""}));
        assertEquals(List.of("buy", "list", "set", "remove", "help"), MarketCommand.complete(false, new String[] {"board", ""}));
        assertEquals(List.of("1x1", "2x2", "4x4", "6x2", "2x6"), MarketCommand.complete(false, new String[] {"board", "buy", ""}));
        assertTrue(MarketCommand.complete(false, new String[] {"board", "set", "near", ""}).containsAll(List.of("auto", "10m", "1h", "1d", "candle", "line", "FUGU", "USDJPY")));
        assertEquals(List.of(), MarketCommand.complete(false, new String[] {"admin", "board", ""}));
        assertEquals(List.of(), MarketCommand.complete(false, new String[] {"fx-resume", ""}));
        assertEquals(List.of(), MarketCommand.complete(false, new String[] {"admin", ""}));
        assertEquals(List.of(), MarketCommand.complete(false, new String[] {"admin", "fx", ""}));
        assertEquals(List.of(), MarketCommand.complete(false, new String[] {"admin", "fx-publish", ""}));
        assertEquals(List.of(), MarketCommand.complete(false, new String[] {"admin", "clear", "USD"}));
        assertEquals(List.of(), MarketCommand.complete(false, new String[] {"admin", "fx-resume", ""}));
        assertEquals(List.of(), MarketCommand.complete(false, new String[] {"admin", "resume", ""}));
        assertEquals(List.of("FUGU"), MarketCommand.complete(false, new String[] {"buy", "f"}));
        assertTrue(MarketCommand.complete(false, new String[] {"cancel", ""}).containsAll(List.of("USDJPY", "EURJPY", "EURUSD", "FUGU")));
        assertTrue(MarketCommand.complete(false, new String[] {"history", "eu"}).containsAll(List.of("EURJPY", "EURUSD")));
    }

    @Test
    void tabCompletionOffersAdminTargetsOnlyWithAdminPermission() {
        assertEquals(
                List.of("USDJPY", "EURJPY", "EURUSD"),
                MarketCommand.complete(true, new String[] {"admin", "fx", ""}));
        assertEquals(
                List.of("USDJPY", "EURJPY", "EURUSD"),
                MarketCommand.complete(true, new String[] {"admin", "fx-publish", ""}));
        assertEquals(
                List.of("EURJPY", "EURUSD"),
                MarketCommand.complete(true, new String[] {"admin", "clear", "e"}));
        assertEquals(
                List.of("USDJPY"),
                MarketCommand.complete(true, new String[] {"admin", "fx-resume", "u"}));
        List<String> fictionResume = MarketCommand.complete(true, new String[] {"admin", "resume", ""} );
        assertTrue(fictionResume.contains("FUGU"));
        assertFalse(fictionResume.contains("USDJPY"));
        assertFalse(fictionResume.contains("EURUSD"));
        assertEquals(List.of("give", "list", "remove", "refresh"), MarketCommand.complete(true, new String[] {"admin", "board", ""}));
        assertEquals(List.of("1x1", "2x2", "4x4", "6x2", "2x6"), MarketCommand.complete(true, new String[] {"admin", "board", "give", "fugubot1", ""}));
        assertEquals(List.of("preview", "announce"), MarketCommand.complete(true, new String[] {"admin", "earnings", ""}));
        assertTrue(MarketCommand.complete(true, new String[] {"admin", "earnings", "announce", ""}).contains("FUGU"));
        assertFalse(MarketCommand.complete(true, new String[] {"admin", "earnings", "announce", ""}).contains("USDJPY"));
        assertEquals(List.of("beat_big", "beat", "inline", "miss"), MarketCommand.complete(true, new String[] {"admin", "earnings", "announce", "FUGU", ""}));
        assertEquals(List.of("reset"), MarketCommand.complete(true, new String[] {"admin", "perk", ""}));
    }
}

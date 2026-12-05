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
                List.of("help", "buy", "sell", "limit", "stop", "portfolio", "pending", "cancel", "history", "news", "notify", "dividend", "classic"),
                MarketCommand.complete(false, new String[] {""}) );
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
    }
}

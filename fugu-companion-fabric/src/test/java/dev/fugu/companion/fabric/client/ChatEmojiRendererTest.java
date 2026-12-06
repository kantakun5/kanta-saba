package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;

class ChatEmojiRendererTest {
    @Test
    void rewritesReadyEmojiInsidePaperTranslatableWrapperAndPreservesFallback() {
        String readyId = "123456789012345678";
        String missingId = "999999999999999999";

        Component readyEmoji =
                Component.literal(":zyagaimo:")
                        .withStyle(
                                Style.EMPTY
                                        .withInsertion("fugu_emoji:" + readyId + ":zyagaimo")
                                        .withHoverEvent(
                                                new HoverEvent.ShowText(
                                                        Component.literal(":zyagaimo:"))));
        Component missingEmoji =
                Component.literal(":missing:")
                        .withStyle(
                                Style.EMPTY.withInsertion(
                                        "fugu_emoji:" + missingId + ":missing"));
        Component inner =
                Component.literal("fugubot1: ")
                        .append(readyEmoji)
                        .append(" and ")
                        .append(missingEmoji);
        Component paperPacket = Component.translatable("%s", inner);

        Set<String> prefetched = new HashSet<>();
        Component rewritten =
                ChatEmojiRenderer.rewriteComponent(
                        paperPacket, "   ", id -> readyId.equals(id), prefetched::add);

        assertTrue(prefetched.contains(readyId));
        assertTrue(prefetched.contains(missingId));
        assertTrue(rewritten.getContents() instanceof TranslatableContents);
        TranslatableContents tc = (TranslatableContents) rewritten.getContents();
        assertEquals("%s", tc.getKey());
        Component rewrittenInner = (Component) tc.getArgs()[0];
        Component rewrittenReady = rewrittenInner.getSiblings().get(0);
        Component rewrittenMissing = rewrittenInner.getSiblings().get(2);

        assertEquals("   ", rewrittenReady.getString());
        assertEquals(
                "fugu_emoji:" + readyId + ":zyagaimo", rewrittenReady.getStyle().getInsertion());
        assertTrue(rewrittenReady.getStyle().getHoverEvent() instanceof HoverEvent.ShowText);
        assertEquals(":missing:", rewrittenMissing.getString());
    }

    @Test
    void leavesUnchangedComponentsUntouched() {
        Component plain = Component.translatable("%s", Component.literal("hello world"));
        Component result =
                ChatEmojiRenderer.rewriteComponent(plain, "   ", id -> true, id -> {});
        assertSame(plain, result);
    }
}

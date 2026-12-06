package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.emoji.DiscordEmojiCatalog;
import dev.fugu.companion.client.emoji.DiscordEmojiClientState;
import dev.fugu.companion.client.emoji.EmojiPickerLayout;
import dev.fugu.companion.client.emoji.EmojiPickerLayout.ParsedInsertion;
import dev.fugu.companion.fabric.client.DiscordEmojiTextureCache.TextureSample;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import dev.fugu.companion.fabric.media.InlineThumbLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import org.joml.Vector2f;

/**
 * Replaces ready {@code fugu_emoji:<id>:<alias>} chat spans (including inside Paper
 * {@link TranslatableContents} args) with exact-width inline placeholders during line wrapping
 * (leaving {@code allMessages} untouched) and draws the crisp static or animated emoji textures
 * inside {@link ChatComponent#extractRenderState}.
 */
public final class ChatEmojiRenderer {
    private static final long REFRESH_DEBOUNCE_MS = 150L;
    private static final int EMOJI_DRAW_SIZE = 9;
    private static final float ALPHA_EPSILON = 0.004f;

    public record EmojiBounds(int x, int y, int size, String id, String alias) {}

    private static final Map<String, EmojiBounds> LAST_RENDERED_BOUNDS = new ConcurrentHashMap<>();
    private static volatile int lastRenderedCount;

    private static boolean refreshPending;
    private static long lastRefreshAtMs;

    private ChatEmojiRenderer() {}

    public static void notifyTextureReady() {
        refreshPending = true;
    }

    public static void requestRefresh() {
        refreshPending = true;
    }

    public static void reset() {
        refreshPending = false;
        lastRefreshAtMs = 0L;
        LAST_RENDERED_BOUNDS.clear();
        lastRenderedCount = 0;
    }

    public static EmojiBounds lastRenderedEmojiBoundsForTest(String id) {
        return id == null ? null : LAST_RENDERED_BOUNDS.get(id);
    }

    public static Set<String> renderedEmojiIdsForTest() {
        return Set.copyOf(LAST_RENDERED_BOUNDS.keySet());
    }

    public static int renderedEmojiCountForTest() {
        return lastRenderedCount;
    }

    public static void tick(Minecraft client) {
        if (!refreshPending || client == null || client.gui == null || client.gui.hud == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastRefreshAtMs < REFRESH_DEBOUNCE_MS) {
            return;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (chat == null) {
            return;
        }
        refreshPending = false;
        lastRefreshAtMs = now;
        ((ChatMessagesAccessor) (Object) chat).fugu$refreshTrimmedMessages();
    }

    /**
     * Rewrites {@code message} for display-queue wrapping only: prefetches emoji textures and
     * replaces {@code :alias:} text with an exact-width space placeholder ONLY when the texture
     * is already READY in GPU memory. Otherwise leaves {@code :alias:} untouched.
     */
    public static GuiMessage prepareDisplayMessage(Minecraft client, GuiMessage message) {
        if (message == null || message.content() == null) {
            return message;
        }
        Font font = client == null ? null : client.font;
        String placeholder = placeholderSpaces(font);
        Component rewritten =
                rewriteComponent(
                        message.content(),
                        placeholder,
                        DiscordEmojiTextureCache.get()::isReady,
                        DiscordEmojiTextureCache.get()::requestFromCatalog);
        if (rewritten == message.content()) {
            return message;
        }
        return new GuiMessage(
                message.addedTime(),
                rewritten,
                message.signature(),
                message.source(),
                message.tag());
    }

    static Component rewriteComponent(
            Component component,
            String placeholder,
            Predicate<String> isReadyFn,
            Consumer<String> prefetchFn) {
        if (component == null) {
            return null;
        }
        Style style = component.getStyle();
        ParsedInsertion parsed =
                style == null ? null : EmojiPickerLayout.parseInsertion(style.getInsertion());
        if (parsed != null && prefetchFn != null) {
            prefetchFn.accept(parsed.id());
        }

        Object[] newArgs = null;
        TranslatableContents tc =
                component.getContents() instanceof TranslatableContents contents ? contents : null;
        if (tc != null) {
            Object[] origArgs = tc.getArgs();
            if (origArgs != null && origArgs.length > 0) {
                for (int i = 0; i < origArgs.length; i++) {
                    if (origArgs[i] instanceof Component argComp) {
                        Component updated =
                                rewriteComponent(argComp, placeholder, isReadyFn, prefetchFn);
                        if (updated != argComp) {
                            if (newArgs == null) {
                                newArgs = origArgs.clone();
                            }
                            newArgs[i] = updated;
                        }
                    }
                }
            }
        }

        List<Component> origSiblings = component.getSiblings();
        List<Component> newSiblings = null;
        if (origSiblings != null && !origSiblings.isEmpty()) {
            for (int i = 0; i < origSiblings.size(); i++) {
                Component orig = origSiblings.get(i);
                Component updated = rewriteComponent(orig, placeholder, isReadyFn, prefetchFn);
                if (updated != orig) {
                    if (newSiblings == null) {
                        newSiblings = new ArrayList<>(origSiblings);
                    }
                    newSiblings.set(i, updated);
                }
            }
        }

        boolean replaceSelf =
                parsed != null
                        && tc == null
                        && (origSiblings == null || origSiblings.isEmpty())
                        && isReadyFn != null
                        && isReadyFn.test(parsed.id());
        if (!replaceSelf && newArgs == null && newSiblings == null) {
            return component;
        }

        MutableComponent copy;
        if (newArgs != null) {
            copy = Component.translatableWithFallback(tc.getKey(), tc.getFallback(), newArgs);
        } else if (replaceSelf) {
            copy = Component.literal(placeholder);
        } else {
            copy = component.plainCopy();
        }
        copy.setStyle(style == null ? Style.EMPTY : style);
        List<Component> children = newSiblings != null ? newSiblings : origSiblings;
        if (children != null) {
            for (Component child : children) {
                copy.append(child);
            }
        }
        return copy;
    }

    public static void paint(
            Minecraft client,
            GuiGraphicsExtractor graphics,
            Font font,
            List<GuiMessage.Line> trimmed,
            int scroll,
            int linesPerPage,
            int guiHeight,
            double scale,
            int ticks,
            int mouseX,
            int mouseY,
            boolean fullyVisible) {
        LAST_RENDERED_BOUNDS.clear();
        lastRenderedCount = 0;
        if (client == null
                || graphics == null
                || font == null
                || trimmed == null
                || trimmed.isEmpty()
                || linesPerPage <= 0
                || scale <= 0.0) {
            return;
        }
        int safeScroll = Math.max(0, scroll);
        int window = Math.min(trimmed.size() - safeScroll, linesPerPage);
        if (window <= 0) {
            return;
        }
        double spacing = chatLineSpacing(client);
        float textOpacity = chatTextOpacity(client);
        int entryHeight = (int) (9.0 * (spacing + 1.0));
        int entryBottomToMessageY = (int) Math.round(8.0 * (spacing + 1.0) - 4.0 * spacing);
        int chatBottom = Mth.floor((float) (guiHeight - 40) / (float) scale);
        int unitCount = Math.max(1, placeholderSpaces(font).length());
        long nowMs = System.currentTimeMillis();
        boolean allowAnim =
                DiscordEmojiClientState.get().isAnimatedEffective()
                        && !FovClientSettings.reduceMotion();
        EmojiBounds hoveredEmoji = null;

        for (int i = 0; i < window; i++) {
            GuiMessage.Line line = trimmed.get(i + safeScroll);
            if (line == null || line.content() == null) {
                continue;
            }
            float lineAlpha = InlineThumbLayout.lineAlpha(ticks, line.addedTime(), fullyVisible);
            float effectiveAlpha = lineAlpha * textOpacity;
            if (effectiveAlpha <= ALPHA_EPSILON) {
                continue;
            }
            int lineBottom = chatBottom - i * entryHeight;
            int messageY = lineBottom - entryBottomToMessageY;
            int emojiY = messageY - 1;
            EmojiBounds hit =
                    paintLine(
                            graphics,
                            font,
                            line.content(),
                            emojiY,
                            effectiveAlpha,
                            unitCount,
                            allowAnim,
                            nowMs,
                            mouseX,
                            mouseY,
                            fullyVisible);
            if (hit != null) {
                hoveredEmoji = hit;
            }
        }
        if (fullyVisible && hoveredEmoji != null) {
            graphics.setComponentTooltipForNextFrame(
                    font,
                    List.of(Component.literal(":" + hoveredEmoji.alias() + ":")),
                    mouseX,
                    mouseY);
        }
    }

    private static EmojiBounds paintLine(
            GuiGraphicsExtractor graphics,
            Font font,
            FormattedCharSequence sequence,
            int emojiY,
            float alpha,
            int unitCount,
            boolean allowAnim,
            long nowMs,
            int mouseX,
            int mouseY,
            boolean fullyVisible) {
        List<Segment> segments = extractSegments(sequence);
        if (segments.isEmpty()) {
            return null;
        }
        boolean hasEmoji = false;
        for (Segment seg : segments) {
            if (seg.parsed != null) {
                hasEmoji = true;
                break;
            }
        }
        if (!hasEmoji) {
            return null;
        }
        int colorTint = ARGB.white(alpha);
        int cursorX = 0;
        EmojiBounds hoveredHit = null;
        Vector2f p0 = new Vector2f();
        Vector2f p1 = new Vector2f();
        for (Segment seg : segments) {
            if (seg.parsed == null) {
                cursorX += font.width(seg.toSequence());
                continue;
            }
            int totalRunWidth = font.width(seg.toSequence());
            if (!seg.isAllSpaces() || totalRunWidth < 7) {
                cursorX += totalRunWidth;
                continue;
            }
            boolean entryAnimated =
                    allowAnim
                            && DiscordEmojiClientState.get()
                                    .catalog()
                                    .byId(seg.parsed.id())
                                    .map(DiscordEmojiCatalog.Entry::animated)
                                    .orElse(false);
            TextureSample sample =
                    DiscordEmojiTextureCache.get()
                            .currentTexture(seg.parsed.id(), entryAnimated, nowMs);
            if (sample == null) {
                DiscordEmojiTextureCache.get().requestFromCatalog(seg.parsed.id());
                ChatEmojiRenderer.requestRefresh();
                cursorX += totalRunWidth;
                continue;
            }
            int count = Math.max(1, seg.codePoints.size() / unitCount);
            int slotWidth = totalRunWidth / count;
            for (int c = 0; c < count; c++) {
                int slotX = cursorX + c * slotWidth;
                int drawX = slotX + Math.max(0, (slotWidth - EMOJI_DRAW_SIZE) / 2);
                graphics.blit(
                        RenderPipelines.GUI_TEXTURED,
                        sample.texId(),
                        drawX,
                        emojiY,
                        0.0f,
                        0.0f,
                        EMOJI_DRAW_SIZE,
                        EMOJI_DRAW_SIZE,
                        sample.width(),
                        sample.height(),
                        sample.width(),
                        sample.height(),
                        colorTint);
                graphics.pose().transformPosition(drawX, emojiY, p0);
                graphics.pose()
                        .transformPosition(
                                drawX + EMOJI_DRAW_SIZE, emojiY + EMOJI_DRAW_SIZE, p1);
                int guiX = Math.round(p0.x);
                int guiY = Math.round(p0.y);
                int guiSize = Math.max(1, Math.round(p1.x - p0.x));
                EmojiBounds bounds =
                        new EmojiBounds(
                                guiX, guiY, guiSize, seg.parsed.id(), seg.parsed.alias());
                LAST_RENDERED_BOUNDS.put(seg.parsed.id(), bounds);
                lastRenderedCount++;
                if (fullyVisible
                        && mouseX >= guiX
                        && mouseX < guiX + guiSize
                        && mouseY >= guiY
                        && mouseY < guiY + guiSize) {
                    hoveredHit = bounds;
                }
            }
            cursorX += totalRunWidth;
        }
        return hoveredHit;
    }

    private static List<Segment> extractSegments(FormattedCharSequence sequence) {
        List<Segment> segments = new ArrayList<>();
        sequence.accept(
                (index, style, codePoint) -> {
                    ParsedInsertion parsed =
                            style == null
                                    ? null
                                    : EmojiPickerLayout.parseInsertion(style.getInsertion());
                    Segment last = segments.isEmpty() ? null : segments.get(segments.size() - 1);
                    boolean sameBucket =
                            last != null
                                    && ((parsed == null && last.parsed == null)
                                            || (parsed != null
                                                    && last.parsed != null
                                                    && Objects.equals(
                                                            parsed.id(), last.parsed.id())
                                                    && Objects.equals(
                                                            parsed.alias(), last.parsed.alias())));
                    if (!sameBucket) {
                        last = new Segment(parsed);
                        segments.add(last);
                    }
                    last.add(codePoint, style == null ? Style.EMPTY : style);
                    return true;
                });
        return segments;
    }

    private static String placeholderSpaces(Font font) {
        int spaceW = font == null ? 4 : Math.max(1, font.width(" "));
        int count = Math.max(2, (int) Math.ceil(10.0 / spaceW));
        return " ".repeat(count);
    }

    private static double chatLineSpacing(Minecraft client) {
        try {
            if (client != null && client.options != null) {
                Object val = client.options.chatLineSpacing().get();
                if (val instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() >= 0.0) {
                    return n.doubleValue();
                }
            }
        } catch (Throwable ignored) {
            // fallback to vanilla default 0.0
        }
        return 0.0;
    }

    private static float chatTextOpacity(Minecraft client) {
        try {
            if (client != null && client.options != null) {
                Object val = client.options.chatOpacity().get();
                if (val instanceof Number n && Double.isFinite(n.doubleValue())) {
                    return (float) (n.doubleValue() * 0.9 + 0.1);
                }
            }
        } catch (Throwable ignored) {
            // fallback to 1.0
        }
        return 1.0f;
    }

    private static final class Segment {
        final ParsedInsertion parsed;
        final List<Integer> codePoints = new ArrayList<>();
        final List<Style> styles = new ArrayList<>();

        Segment(ParsedInsertion parsed) {
            this.parsed = parsed;
        }

        void add(int codePoint, Style style) {
            codePoints.add(codePoint);
            styles.add(style);
        }

        boolean isAllSpaces() {
            if (codePoints.isEmpty()) {
                return false;
            }
            for (int cp : codePoints) {
                if (cp != ' ') {
                    return false;
                }
            }
            return true;
        }

        FormattedCharSequence toSequence() {
            return sink -> {
                for (int i = 0; i < codePoints.size(); i++) {
                    if (!sink.accept(i, styles.get(i), codePoints.get(i))) {
                        return false;
                    }
                }
                return true;
            };
        }
    }
}

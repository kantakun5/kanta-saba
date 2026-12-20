package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.platform.cursor.CursorTypes;
import dev.fugu.companion.fabric.client.ChatInputEnhancements;
import dev.fugu.companion.fabric.client.ChatMultilineText;
import dev.fugu.companion.fabric.client.voice.MultilineScrollAccessor;
import java.util.List;
import java.util.function.ToIntFunction;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.IMEPreeditOverlay;
import net.minecraft.client.gui.components.TextCursorUtils;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * B-288 multiline rendering/input for the chat screen's main {@code EditBox} only.
 *
 * <p>The mixin is inert unless {@link ChatInputEnhancements} registered the widget
 * (chat init), so every other EditBox (including the emoji search box) keeps the vanilla
 * single-line behaviour and key handling (left/right/Home/End/Backspace/Delete/copy/
 * paste/cut/typing) is untouched everywhere. When enabled, rendering draws the visible
 * window of lines ending at the base row with per-line horizontal scrolling, selection
 * highlight, blinking insert cursor, hint/suggestion ghost text and the IME preedit
 * overlay, and mouse clicks/drags resolve through the same window geometry. The layout
 * (widget Y/height, expanded background) is owned by {@link ChatInputEnhancements} and
 * {@link ChatMultilineText}; this class only reads the resulting widget rectangle.
 */
@Mixin(EditBox.class)
public abstract class EditBoxMixin implements MultilineScrollAccessor {

    @Shadow
    @Final
    private Font font;

    @Shadow
    private String value;

    @Shadow
    private int cursorPos;

    @Shadow
    private int highlightPos;

    @Shadow
    private long focusedTime;

    @Shadow
    private int textColor;

    @Shadow
    private int textColorUneditable;

    @Shadow
    private boolean textShadow;

    @Shadow
    private boolean invertHighlightedTextColor;

    @Shadow
    private boolean bordered;

    @Shadow
    private boolean isEditable;

    @Shadow
    private Component hint;

    @Shadow
    private String suggestion;

    @Shadow
    private IMEPreeditOverlay preeditOverlay;

    @Shadow
    protected abstract FormattedCharSequence applyFormat(String text, int startIndex);

    /** First visible line of the vertical scroll window; clamped again on every use. */
    @Unique
    private int fugu$multilineScrollLine;

    /** B-296: entry-snapshot read of the vertical scroll line (see {@link MultilineScrollAccessor}). */
    @Override
    public int fugu$getMultilineScrollLine() {
        return fugu$multilineScrollLine;
    }

    /** B-296: return-restore write of the vertical scroll line (clamped again on use). */
    @Override
    public void fugu$setMultilineScrollLine(int line) {
        fugu$multilineScrollLine = Math.max(0, line);
    }

    @Inject(
            method = "extractWidgetRenderState",
            at = @At("HEAD"),
            cancellable = true)
    private void fugu$renderMultiline(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        EditBox box = (EditBox) (Object) this;
        if (!ChatInputEnhancements.isMultilineEnabled(box)) {
            return;
        }
        ci.cancel();
        fugu$renderMultilineImpl(box, graphics);
    }

    @Inject(
            method = "onClick(Lnet/minecraft/client/input/MouseButtonEvent;Z)V",
            at = @At("HEAD"),
            cancellable = true)
    private void fugu$multilineClick(MouseButtonEvent event, boolean doubleClick, CallbackInfo ci) {
        EditBox box = (EditBox) (Object) this;
        if (!ChatInputEnhancements.isMultilineEnabled(box)) {
            return;
        }
        ci.cancel();
        int pos = fugu$positionAt(box, event.x(), event.y());
        if (doubleClick) {
            int[] range = ChatMultilineText.wordSelectionRange(value, pos);
            box.moveCursorTo(range[0], false);
            box.moveCursorTo(range[1], true);
        } else {
            box.moveCursorTo(pos, event.hasShiftDown());
        }
    }

    @Inject(
            method = "onDrag(Lnet/minecraft/client/input/MouseButtonEvent;DD)V",
            at = @At("HEAD"),
            cancellable = true)
    private void fugu$multilineDrag(
            MouseButtonEvent event, double dragX, double dragY, CallbackInfo ci) {
        EditBox box = (EditBox) (Object) this;
        if (!ChatInputEnhancements.isMultilineEnabled(box)) {
            return;
        }
        ci.cancel();
        box.moveCursorTo(fugu$positionAt(box, event.x(), event.y()), true);
    }

    @Unique
    private void fugu$renderMultilineImpl(EditBox box, GuiGraphicsExtractor graphics) {
        if (!box.isVisible() || font == null) {
            return;
        }
        String text = value == null ? "" : value;
        List<String> lines = ChatMultilineText.splitLines(text);
        int lineHeight = fugu$lineHeight();
        int visibleRows = fugu$visibleRows(box, lineHeight);
        int cursor = ChatMultilineText.clampOffset(text, cursorPos);
        int cursorLine = ChatMultilineText.cursorLine(text, cursor);
        int first =
                ChatMultilineText.clampScrollWindow(
                        fugu$multilineScrollLine, lines.size(), cursorLine, visibleRows);
        fugu$multilineScrollLine = first;

        int innerWidth = Math.max(0, box.getInnerWidth());
        int baseX = box.getX() + (bordered ? 4 : 0);
        int color = isEditable ? textColor : textColorUneditable;
        ToIntFunction<String> widthOf = s -> font.width(s);
        int highlight = ChatMultilineText.clampOffset(text, highlightPos);
        int selLo = Math.min(cursor, highlight);
        int selHi = Math.max(cursor, highlight);

        boolean cursorOnScreen = false;
        int cursorX = baseX;
        int cursorY = box.getY();
        for (int slot = 0; slot < visibleRows; slot++) {
            int lineIdx = first + slot;
            if (lineIdx >= lines.size()) {
                break;
            }
            String lineText = lines.get(lineIdx);
            int lineStart = ChatMultilineText.lineStartOffset(text, lineIdx);
            int y = box.getY() + slot * lineHeight;
            int startCol =
                    fugu$lineScrollStart(text, lines, lineIdx, cursor, highlight, innerWidth, widthOf);
            String visible = font.plainSubstrByWidth(lineText.substring(startCol), innerWidth);
            int visStart = lineStart + startCol;
            int visEnd = visStart + visible.length();
            if (!visible.isEmpty()) {
                graphics.text(font, applyFormat(visible, visStart), baseX, y, color, textShadow);
            }
            if (selHi > selLo) {
                int iLo = Math.max(visStart, selLo);
                int iHi = Math.min(visEnd, selHi);
                if (iHi > iLo) {
                    int x1 = baseX + font.width(lineText.substring(startCol, iLo - lineStart));
                    int x2 = baseX + font.width(lineText.substring(startCol, iHi - lineStart));
                    x1 = Math.max(baseX, Math.min(baseX + innerWidth, x1));
                    x2 = Math.max(x1, Math.min(baseX + innerWidth, x2));
                    if (x2 > x1) {
                        graphics.textHighlight(
                                x1, y - 1, x2, y + lineHeight + 1, invertHighlightedTextColor);
                    }
                }
            }
            if (lineIdx == cursorLine && cursor >= visStart && cursor <= visEnd) {
                cursorOnScreen = true;
                cursorX = baseX + font.width(lineText.substring(startCol, cursor - lineStart));
                cursorY = y;
            }
        }

        if (text.isEmpty() && hint != null && !box.isFocused()) {
            graphics.text(font, hint, baseX, box.getY(), color);
        }
        // Vanilla ghost suggestion only applies with the cursor at the very end.
        if (cursorOnScreen
                && cursor == text.length()
                && suggestion != null
                && !suggestion.isEmpty()
                && text.length() < ((MultilineChatAccessor) (Object) this).fugu$maxLength()) {
            int remaining = baseX + innerWidth - cursorX;
            if (remaining > 0) {
                String ghost = font.plainSubstrByWidth(suggestion, remaining);
                if (!ghost.isEmpty()) {
                    graphics.text(font, ghost, cursorX, cursorY, 0xFF808080, textShadow);
                }
            }
        }
        if (cursorOnScreen
                && box.isFocused()
                && TextCursorUtils.isCursorVisible(Util.getMillis() - focusedTime)) {
            int cx = Math.min(cursorX, baseX + innerWidth);
            TextCursorUtils.extractInsertCursor(graphics, cx, cursorY, color, lineHeight + 1);
        }
        if (box.isHovered()) {
            graphics.requestCursor(isEditable ? CursorTypes.IBEAM : CursorTypes.NOT_ALLOWED);
        }
        if (preeditOverlay != null) {
            preeditOverlay.updateInputPosition(cursorOnScreen ? cursorX : baseX, cursorY);
            graphics.setPreeditOverlay(preeditOverlay);
        }
    }

    @Unique
    private int fugu$lineScrollStart(
            String text,
            List<String> lines,
            int lineIdx,
            int cursor,
            int highlight,
            int innerWidth,
            ToIntFunction<String> widthOf) {
        String lineText = lines.get(lineIdx);
        int lineStart = ChatMultilineText.lineStartOffset(text, lineIdx);
        int lineEnd = lineStart + lineText.length();
        if (cursor >= lineStart && cursor <= lineEnd) {
            return ChatMultilineText.horizontalStart(lineText, cursor - lineStart, innerWidth, widthOf);
        }
        if (highlight >= lineStart && highlight <= lineEnd) {
            return ChatMultilineText.horizontalStart(
                    lineText, highlight - lineStart, innerWidth, widthOf);
        }
        return 0;
    }

    @Unique
    private int fugu$positionAt(EditBox box, double mouseX, double mouseY) {
        String text = value == null ? "" : value;
        List<String> lines = ChatMultilineText.splitLines(text);
        int lineHeight = fugu$lineHeight();
        int visibleRows = fugu$visibleRows(box, lineHeight);
        int cursor = ChatMultilineText.clampOffset(text, cursorPos);
        int cursorLine = ChatMultilineText.cursorLine(text, cursor);
        int first =
                ChatMultilineText.clampScrollWindow(
                        fugu$multilineScrollLine, lines.size(), cursorLine, visibleRows);
        fugu$multilineScrollLine = first;
        int slot = (int) Math.floor((mouseY - box.getY()) / lineHeight);
        slot = Math.max(0, Math.min(visibleRows - 1, slot));
        int lineIdx = Math.min(first + slot, lines.size() - 1);
        String lineText = lines.get(lineIdx);
        int highlight = ChatMultilineText.clampOffset(text, highlightPos);
        int startCol =
                fugu$lineScrollStart(
                        text, lines, lineIdx, cursor, highlight, box.getInnerWidth(), s -> font.width(s));
        int pixelOffset = (int) Math.floor(mouseX) - (box.getX() + (bordered ? 4 : 0));
        int column =
                ChatMultilineText.columnAtPixel(
                        lineText, startCol, pixelOffset, box.getInnerWidth(), s -> font.width(s));
        int pos = ChatMultilineText.lineStartOffset(text, lineIdx) + column;
        return ChatMultilineText.floorToBoundary(text, pos);
    }

    @Unique
    private int fugu$lineHeight() {
        return font != null && font.lineHeight > 0
                ? font.lineHeight
                : ChatMultilineText.DEFAULT_LINE_HEIGHT_PX;
    }

    @Unique
    private int fugu$visibleRows(EditBox box, int lineHeight) {
        int rows = (box.getHeight() - ChatMultilineText.BASE_WIDGET_HEIGHT_PX) / lineHeight + 1;
        return Math.max(1, rows);
    }
}

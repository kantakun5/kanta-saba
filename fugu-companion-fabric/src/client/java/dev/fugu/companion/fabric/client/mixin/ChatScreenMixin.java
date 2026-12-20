package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.emoji.EmojiPickerLayout;
import dev.fugu.companion.fabric.client.ChatEmojiUi;
import dev.fugu.companion.fabric.client.ChatInputEnhancements;
import dev.fugu.companion.fabric.client.InlineThumbs;
import dev.fugu.companion.fabric.client.voice.ChatVoiceUi;
import dev.fugu.companion.fabric.client.voice.VoicePlaybackService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Handles inline thumbnail clicks, emoji picker popup, and {@code :name:} autocomplete in chat. */
@Mixin(ChatScreen.class)
public abstract class ChatScreenMixin extends Screen {
    @Shadow
    protected EditBox input;

    protected ChatScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("RETURN"))
    private void fugu$emojiInit(CallbackInfo ci) {
        try {
            ChatEmojiUi.onChatInit((ChatScreen) (Object) this, input);
        } catch (Throwable t) {
            InlineThumbs.logFail("emoji init", t);
        }
        try {
            // After the emoji UI so the width it set is the one multiline layout keeps.
            ChatInputEnhancements.onChatInit((ChatScreen) (Object) this, input);
        } catch (Throwable t) {
            InlineThumbs.logFail("multiline init", t);
        }
        try {
            ChatVoiceUi.onChatInit((ChatScreen) (Object) this, input);
        } catch (Throwable t) {
            InlineThumbs.logFail("voice init", t);
        }
    }

    @Inject(method = "setInitialFocus()V", at = @At("RETURN"))
    private void fugu$emojiInitialFocus(CallbackInfo ci) {
        try {
            ChatEmojiUi.onAfterSetInitialFocus((ChatScreen) (Object) this, input);
        } catch (Throwable t) {
            InlineThumbs.logFail("emoji focus", t);
        }
    }

    @Inject(method = "removed", at = @At("RETURN"))
    private void fugu$emojiRemoved(CallbackInfo ci) {
        try {
            ChatEmojiUi.onChatRemoved();
        } catch (Throwable t) {
            InlineThumbs.logFail("emoji removed", t);
        }
        try {
            ChatVoiceUi.onChatRemoved();
        } catch (Throwable t) {
            InlineThumbs.logFail("voice removed", t);
        }
        try {
            ChatInputEnhancements.onChatRemoved(input);
        } catch (Throwable t) {
            InlineThumbs.logFail("multiline removed", t);
        }
    }

    @Inject(method = "onEdited", at = @At("RETURN"))
    private void fugu$emojiEdited(String text, CallbackInfo ci) {
        try {
            ChatEmojiUi.onChatEdited(input);
        } catch (Throwable t) {
            InlineThumbs.logFail("emoji edited", t);
        }
        try {
            ChatInputEnhancements.onEdited((ChatScreen) (Object) this, input);
        } catch (Throwable t) {
            InlineThumbs.logFail("multiline edited", t);
        }
    }

    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void fugu$emojiKeyPressed(KeyEvent event, CallbackInfoReturnable<Boolean> cir) {
        try {
            // B-288 first: Shift+Enter newline, multiline Up/Down, Ctrl+V image paste.
            // Each applies only while the main input is focused; otherwise vanilla and
            // the emoji UI below keep their existing behaviour.
            // B-296: Up/Down only is guarded — while vanilla suggestions have key priority
            // (visible or undeterminable), neither multiline row movement nor Fugu
            // candidates consume the key; it falls through to vanilla below.
            boolean verticalOnly = event.isUp() || event.isDown();
            boolean vanillaPriority =
                    verticalOnly
                            && ChatEmojiUi.vanillaPriorityBlocksFuguKeys((ChatScreen) (Object) this);
            if (!vanillaPriority
                    && ChatInputEnhancements.onKeyPressed((ChatScreen) (Object) this, input, event)) {
                cir.setReturnValue(true);
                return;
            }
        } catch (Throwable t) {
            InlineThumbs.logFail("multiline key", t);
        }
        try {
            if (ChatEmojiUi.onKeyPressed((ChatScreen) (Object) this, input, event)) {
                cir.setReturnValue(true);
            }
        } catch (Throwable t) {
            InlineThumbs.logFail("emoji key", t);
        }
    }

    @Inject(method = "mouseScrolled", at = @At("HEAD"), cancellable = true)
    private void fugu$emojiMouseScrolled(
            double mouseX,
            double mouseY,
            double scrollX,
            double scrollY,
            CallbackInfoReturnable<Boolean> cir) {
        try {
            if (ChatEmojiUi.onMouseScrolled((ChatScreen) (Object) this, mouseX, mouseY, scrollY)) {
                cir.setReturnValue(true);
            }
        } catch (Throwable t) {
            InlineThumbs.logFail("emoji scroll", t);
        }
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void fugu$emojiMouseClicked(
            MouseButtonEvent event, boolean doubleClick, CallbackInfoReturnable<Boolean> cir) {
        try {
            // Voice button/panel first so it never fights the emoji picker or input.
            if (ChatVoiceUi.onMouseClicked((ChatScreen) (Object) this, event, doubleClick, input)) {
                cir.setReturnValue(true);
                return;
            }
            if (ChatEmojiUi.onMouseClicked((ChatScreen) (Object) this, input, event, doubleClick)) {
                cir.setReturnValue(true);
            }
        } catch (Throwable t) {
            InlineThumbs.logFail("emoji click", t);
        }
    }

    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void fugu$multilineBackground(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        try {
            ChatInputEnhancements.renderBackground((ChatScreen) (Object) this, input, graphics);
        } catch (Throwable t) {
            InlineThumbs.logFail("multiline background", t);
        }
    }

    @ModifyVariable(method = "extractRenderState", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private int fugu$overrideHoverX(int mouseX) {
        return ChatEmojiUi.hasHoverOverrideForTest()
                ? ChatEmojiUi.effectiveMouseXForTest(mouseX)
                : mouseX;
    }

    @ModifyVariable(method = "extractRenderState", at = @At("HEAD"), argsOnly = true, ordinal = 1)
    private int fugu$overrideHoverY(int mouseY) {
        return ChatEmojiUi.hasHoverOverrideForTest()
                ? ChatEmojiUi.effectiveMouseYForTest(mouseY)
                : mouseY;
    }

    @Inject(method = "extractRenderState", at = @At("RETURN"))
    private void fugu$emojiRender(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        try {
            ChatEmojiUi.render(
                    (ChatScreen) (Object) this, input, graphics, font, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            InlineThumbs.logFail("emoji render", t);
        }
        try {
            ChatVoiceUi.render(
                    (ChatScreen) (Object) this, input, graphics, font, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            InlineThumbs.logFail("voice render", t);
        }
    }

    @Inject(method = "handleComponentClicked", at = @At("HEAD"), cancellable = true)
    private void fugu$thumbClick(Style style, boolean insertion, CallbackInfoReturnable<Boolean> cir) {
        try {
            if (insertion && style != null) {
                EmojiPickerLayout.ParsedInsertion parsed =
                        EmojiPickerLayout.parseInsertion(style.getInsertion());
                if (parsed != null) {
                    ((ChatScreen) (Object) this).insertText(":" + parsed.alias() + ": ", false);
                    cir.setReturnValue(true);
                    return;
                }
            }
            String clickCommand = fugu$runCommand(style);
            if (!insertion
                    && clickCommand != null
                    && VoicePlaybackService.handleStopCommand(Minecraft.getInstance(), clickCommand)) {
                cir.setReturnValue(true);
                return;
            }
            if (InlineThumbs.interceptClick(style, insertion)) {
                cir.setReturnValue(true);
            }
        } catch (Throwable t) {
            InlineThumbs.logFail("thumb click", t);
        }
    }

    private static String fugu$runCommand(Style style) {
        if (style == null) {
            return null;
        }
        ClickEvent event = style.getClickEvent();
        return event instanceof ClickEvent.RunCommand run ? run.command() : null;
    }
}

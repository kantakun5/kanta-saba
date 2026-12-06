package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.fabric.client.ChatEmojiRenderer;
import dev.fugu.companion.fabric.client.InlineThumbs;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.multiplayer.chat.GuiMessageSource;
import net.minecraft.client.multiplayer.chat.GuiMessageTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MessageSignature;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Reserves chat rows under an image line and paints inline thumbnails and custom emojis. */
@Mixin(ChatComponent.class)
public abstract class ChatThumbMixin {
    @Shadow
    private Minecraft minecraft;

    @Shadow
    private List<GuiMessage> allMessages;

    @Shadow
    private List<GuiMessage.Line> trimmedMessages;

    @Shadow
    private int chatScrollbarPos;

    @Shadow
    private int getLineHeight() {
        return 0;
    }

    @Shadow
    private double getScale() {
        return 1;
    }

    @Shadow
    private int getWidth() {
        return 0;
    }

    @Shadow
    private void addMessage(Component content, MessageSignature signature, GuiMessageSource source, GuiMessageTag tag) {}

    @ModifyVariable(method = "addMessageToDisplayQueue", at = @At("HEAD"), argsOnly = true)
    private GuiMessage fugu$prepareEmojiDisplay(GuiMessage message) {
        try {
            return ChatEmojiRenderer.prepareDisplayMessage(minecraft, message);
        } catch (Throwable t) {
            InlineThumbs.logFail("emoji prepare", t);
            return message;
        }
    }

    @Inject(method = "addMessage", at = @At("HEAD"), cancellable = true)
    private void fugu$swallowStatus(
            Component content,
            MessageSignature signature,
            GuiMessageSource source,
            GuiMessageTag tag,
            CallbackInfo ci) {
        try {
            if (InlineThumbs.swallowStatus(content)) {
                ci.cancel();
            }
        } catch (Throwable t) {
            InlineThumbs.logFail("thumb status", t);
        }
    }

    @Inject(method = "addMessage", at = @At("RETURN"))
    private void fugu$spacers(
            Component content,
            MessageSignature signature,
            GuiMessageSource source,
            GuiMessageTag tag,
            CallbackInfo ci) {
        if (InlineThumbs.expanding()) {
            return;
        }
        try {
            if (InlineThumbs.enabled() && content != null && !InlineThumbs.isSpacer(content)) {
                String id = InlineThumbs.idOf(content);
                if (id != null) {
                    InlineThumbs.beginExpand();
                    try {
                        double scale = getScale();
                        int inner = scale <= 0 ? 1 : Mth.floor(getWidth() / scale);
                        String command = InlineThumbs.commandString(content, id);
                        Font font = minecraft == null ? null : minecraft.font;
                        for (Component line : InlineThumbs.spacerLines(font, inner, getLineHeight(), command)) {
                            addMessage(line, null, source, null);
                        }
                    } finally {
                        InlineThumbs.endExpand();
                    }
                }
            }
        } catch (Throwable t) {
            InlineThumbs.endExpand();
            InlineThumbs.logFail("thumb spacer", t);
        }
        try {
            InlineThumbs.retain(allMessages);
        } catch (Throwable t) {
            InlineThumbs.logFail("thumb retain", t);
        }
    }

    @Inject(method = "logChatMessage", at = @At("HEAD"), cancellable = true)
    private void fugu$quietSpacer(GuiMessage message, CallbackInfo ci) {
        if (message != null && InlineThumbs.isSpacer(message.content())) {
            ci.cancel();
        }
    }

    @Inject(method = "clearMessages", at = @At("RETURN"))
    private void fugu$cleared(boolean clearRecent, CallbackInfo ci) {
        try {
            InlineThumbs.retain(allMessages);
        } catch (Throwable t) {
            InlineThumbs.logFail("thumb clear", t);
        }
    }

    @Inject(method = "restoreState", at = @At("RETURN"))
    private void fugu$restored(ChatComponent.State state, CallbackInfo ci) {
        try {
            InlineThumbs.retain(allMessages);
        } catch (Throwable t) {
            InlineThumbs.logFail("thumb restore", t);
        }
    }

    @Inject(
            method =
                    "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;IIILnet/minecraft/client/gui/components/ChatComponent$DisplayMode;Z)V",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lorg/joml/Matrix3x2fStack;popMatrix()Lorg/joml/Matrix3x2fStack;"))
    private void fugu$thumbs(
            GuiGraphicsExtractor graphics,
            Font font,
            int ticks,
            int mouseX,
            int mouseY,
            ChatComponent.DisplayMode mode,
            boolean insertion,
            CallbackInfo ci) {
        try {
            double scale = getScale();
            int inner = scale <= 0 ? 1 : Mth.floor(getWidth() / scale);
            InlineThumbs.paint(
                    graphics,
                    font,
                    trimmedMessages,
                    chatScrollbarPos,
                    ((ChatComponent) (Object) this).getLinesPerPage(),
                    getLineHeight(),
                    inner,
                    graphics.guiHeight(),
                    scale,
                    ticks,
                    mode != null && mode.foreground);
        } catch (Throwable t) {
            InlineThumbs.logFail("thumb paint", t);
        }
        try {
            ChatEmojiRenderer.paint(
                    minecraft,
                    graphics,
                    font,
                    trimmedMessages,
                    chatScrollbarPos,
                    ((ChatComponent) (Object) this).getLinesPerPage(),
                    graphics.guiHeight(),
                    getScale(),
                    ticks,
                    mouseX,
                    mouseY,
                    mode != null && mode.foreground);
        } catch (Throwable t) {
            InlineThumbs.logFail("emoji paint", t);
        }
    }
}

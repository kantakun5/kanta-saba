package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.jukebox.core.model.ListeningEntry;
import dev.fugu.jukebox.core.model.NotionPalette;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws an 8x8 mini album cover + animated 8-bar Notion Blue mini-visualizer chip
 * right next to listening players (including non-playing listeners) in the TAB list (Requirement 15, JB-05).
 */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin {
    @Inject(method = "extractPingIcon", at = @At("TAIL"))
    private void fugu$extractJukeboxListeningChip(
            GuiGraphicsExtractor graphics, int slotWidth, int x, int y, PlayerInfo playerInfo, CallbackInfo ci) {
        if (graphics == null || playerInfo == null || playerInfo.getProfile() == null) {
            return;
        }
        UUID uuid = playerInfo.getProfile().id();
        if (uuid == null) {
            return;
        }
        ListeningEntry entry = JukeboxClientMod.state().tabEntry(uuid);
        if (entry == null) {
            return;
        }
        // Ping icon is drawn at [x + slotWidth - 11, x + slotWidth - 1]; place chip cleanly to its left
        int chipW = 28;
        int chipH = 8;
        int chipX = x + slotWidth - 13 - chipW;
        if (chipX < x + 12) {
            return;
        }
        // Translucent Notion white chip backdrop
        graphics.fill(chipX - 1, y, chipX + chipW, y + chipH, 0xDCFFFFFF);

        // 8x8 mini cover art (requests per-self COVER_TOKEN automatically if uncached; zero tokens in TAB_ROSTER)
        Identifier coverTex = JukeboxClientMod.coverCache().getOrLoad(entry.coverHash());
        if (coverTex != null) {
            graphics.blit(
                    RenderPipelines.GUI_TEXTURED,
                    coverTex,
                    chipX,
                    y,
                    0f,
                    0f,
                    8,
                    8,
                    8,
                    8,
                    8,
                    8);
        } else {
            graphics.fill(chipX, y, chipX + 8, y + 8, NotionPalette.SKY_TINT);
            graphics.fill(chipX + 2, y + 2, chipX + 6, y + 6, NotionPalette.ACCENT_BLUE);
        }

        // 8-bar Notion Blue animated mini-visualizer
        byte[] bands = entry.miniBands8();
        int vizX = chipX + 10;
        double phase = (System.currentTimeMillis() % 1_000L) / 1_000.0 * Math.PI * 2.0;
        for (int i = 0; i < ListeningEntry.MINI_BAND_COUNT; i++) {
            float raw = (bands[i] & 0xFF) / 255.0f;
            float anim = raw > 0.02f ? Math.min(1.0f, Math.max(0.15f, raw * (0.85f + 0.25f * (float) Math.sin(phase + i * 0.8)))) : 0.12f;
            int barH = Math.max(1, Math.min(7, Math.round(anim * 7.0f)));
            int bx = vizX + i * 2;
            int color = entry.ownSession() ? NotionPalette.ACCENT_BLUE : NotionPalette.ACCENT_BLUE_HOVER;
            graphics.fill(bx, y + 8 - barH, bx + 1, y + 8, color);
        }
    }
}

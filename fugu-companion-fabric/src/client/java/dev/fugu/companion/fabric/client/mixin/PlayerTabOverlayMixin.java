package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.tab.TabRowRect;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.tab.TabRowSnapshotSource;
import dev.fugu.jukebox.core.model.ListeningEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.Scoreboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Coexists two TAB overlay features cleanly:
 * <ol>
 *   <li>Captures vanilla row rectangles for the B-215 Companion TAB overlay ({@link TabRowSnapshotSource}).
 *   <li>Draws the FuguJukebox dark-stone listening chip with an 8x8 mini album cover and animated
 *       8-bar warm mini-visualizer next to listening players in the TAB list.
 * </ol>
 */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin implements TabRowSnapshotSource {
    private static final int CHIP_BG = 0xCC26262A;
    private static final int CHIP_BORDER = McUiPalette.PANEL_BEVEL_DARK;

    @Unique private List<TabRowRect> fugu$rows = new ArrayList<>();

    @Inject(method = "extractRenderState", at = @At("HEAD"), require = 0)
    private void fugu$beginRows(
            GuiGraphicsExtractor graphics,
            int width,
            Scoreboard scoreboard,
            Objective objective,
            CallbackInfo ci) {
        fugu$rows = new ArrayList<>();
    }

    @Inject(method = "extractPingIcon", at = @At("HEAD"), require = 0)
    private void fugu$captureRow(
            GuiGraphicsExtractor graphics,
            int columnWidth,
            int x,
            int y,
            PlayerInfo info,
            CallbackInfo ci) {
        try {
            Minecraft minecraft = Minecraft.getInstance();
            boolean online =
                    minecraft.getConnection() != null && minecraft.getConnection().onlineMode();
            int rowX = x + (online ? 9 : 0);
            var profile = info.getProfile();
            if (profile == null || profile.id() == null) {
                return;
            }
            String name = profile.name() == null ? "" : profile.name();
            fugu$rows.add(new TabRowRect(profile.id(), name, name, rowX, y, columnWidth, 9));
        } catch (Throwable ignored) {
            // A capture failure must never break the HUD or the screen.
        }
    }

    @Override
    public List<TabRowRect> rows() {
        return List.copyOf(fugu$rows);
    }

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
        // Ping icon is drawn at [x + slotWidth - 11, x + slotWidth - 1]; place chip cleanly to its left with 6px gap
        int chipW = 28;
        int chipH = 8;
        int chipX = x + slotWidth - 17 - chipW;
        if (chipX < x + 12) {
            return;
        }
        // Minecraft dark-stone chip backdrop + 1px border
        graphics.fill(chipX - 1, y, chipX + chipW, y + chipH, CHIP_BG);
        graphics.outline(chipX - 1, y, chipW + 1, chipH, CHIP_BORDER);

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
            graphics.fill(chipX, y, chipX + 8, y + 8, McUiPalette.STAGE_BG_BOTTOM);
            graphics.fill(chipX + 2, y + 2, chipX + 6, y + 6, McUiPalette.CREATIVE_TAB_GOLD);
        }

        // 8-bar non-neon warm animated mini-visualizer (own = warm oak gold #E0A838, others/sync = villager green #4CC348)
        byte[] bands = entry.miniBands8();
        int vizX = chipX + 10;
        double phase = (System.currentTimeMillis() % 1_000L) / 1_000.0 * Math.PI * 2.0;
        int barColor = entry.ownSession() ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.BAR_GOOD;
        for (int i = 0; i < ListeningEntry.MINI_BAND_COUNT; i++) {
            float raw = (bands[i] & 0xFF) / 255.0f;
            float anim = raw > 0.02f ? Math.min(1.0f, Math.max(0.15f, raw * (0.85f + 0.25f * (float) Math.sin(phase + i * 0.8)))) : 0.12f;
            int barH = Math.max(1, Math.min(7, Math.round(anim * 7.0f)));
            int bx = vizX + i * 2;
            graphics.fill(bx, y + 8 - barH, bx + 1, y + 8, barColor);
        }
    }
}

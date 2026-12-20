package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.pet.PetEmoteCodec;
import dev.fugu.companion.client.pet.PetEmoteState;
import dev.fugu.companion.client.pet.PetEmoteState.ActiveEmoteSample;
import dev.fugu.companion.client.ui.McUiPalette;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/** Subtle Minecraft-native stone/parchment petting hold gauge rendered below crosshair while petting. */
public final class PetPettingHudOverlay {
    private static final Identifier LAYER_ID =
            Identifier.fromNamespaceAndPath("fugu-companion", "pet_petting_gauge");

    private PetPettingHudOverlay() {}

    /**
     * B-297: true when this gauge would actually draw right now (same conditions as
     * {@link #render}: live gate, controller gauge visible, or an active first-person
     * emote sample). Uses the non-probe gate overload so coordinator reads never inflate
     * the B-296 per-HUD probe counts. Never throws.
     */
    public static boolean isGaugeCurrentlyVisible(Minecraft client) {
        try {
            if (client == null || client.player == null) {
                return false;
            }
            if (!FuguHudGate.allowLiveHud(
                    client, CombatStudioOverlay.isCutinHidingOtherHud(), false)) {
                return false;
            }
            if (PetPettingInputController.get().isGaugeVisible()) {
                return true;
            }
            if (client.options != null
                    && client.options.getCameraType() == CameraType.FIRST_PERSON) {
                ActiveEmoteSample sample =
                        PetEmoteState.get().forPlayer(client.player.getUUID().toString());
                return sample != null && sample.isActive();
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void register() {
        HudElementRegistry.attachElementAfter(
                VanillaHudElements.CROSSHAIR, LAYER_ID, PetPettingHudOverlay::render);
    }

    private static void render(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.player == null) {
            return;
        }
        // CROSSHAIR-attached entrance: common gate (screen/F1/cut-in) applies here.
        if (!FuguHudGate.allowLiveHud(
                FuguHudGate.ID_PET_PETTING, client, CombatStudioOverlay.isCutinHidingOtherHud(), false)) {
            return;
        }
        PetPettingInputController ctrl = PetPettingInputController.get();
        String phase;
        float prog;
        if (ctrl.isGaugeVisible()) {
            phase = ctrl.gaugePhase();
            prog = (float) Math.max(0.0d, Math.min(1.0d, ctrl.gaugeProgress()));
        } else if (client.options != null && client.options.getCameraType() == CameraType.FIRST_PERSON) {
            ActiveEmoteSample sample = PetEmoteState.get().forPlayer(client.player.getUUID().toString());
            if (sample == null || !sample.isActive()) {
                return;
            }
            phase = sample.phase();
            prog = (float) Math.max(0.0d, Math.min(1.0d, sample.progress()));
        } else {
            return;
        }
        int sw = g.guiWidth();
        int sh = g.guiHeight();
        int w = 96;
        int h = 22;
        int x = (sw - w) / 2;
        int y = sh / 2 + 16;

        McGuiChrome.drawTexturedContainerPanel(g, x, y, w, h);
        Font font = client.font;
        String label =
                switch (phase) {
                    case PetEmoteCodec.PHASE_CLIMAX -> "♥ 大喜び！";
                    case PetEmoteCodec.PHASE_WASHIWASHI -> "わしゃわしゃ!!";
                    default -> "なでなで…";
                };
        int labelCol =
                switch (phase) {
                    case PetEmoteCodec.PHASE_CLIMAX -> McUiPalette.INK_AMBER;
                    case PetEmoteCodec.PHASE_WASHIWASHI -> McUiPalette.INK_RED;
                    default -> McUiPalette.INK_PRIMARY;
                };
        int tw = font.width(label);
        g.text(font, label, x + (w - tw) / 2, y + 4, labelCol, false);
        int barColor =
                PetEmoteCodec.PHASE_CLIMAX.equals(phase)
                        ? McUiPalette.TAB_ACTIVE_GOLD
                        : (PetEmoteCodec.PHASE_WASHIWASHI.equals(phase)
                                ? McUiPalette.BAR_MID
                                : McUiPalette.BAR_GOOD);
        McGuiChrome.drawProgressBar(g, x + 6, y + 14, w - 12, 4, prog, barColor);
    }
}

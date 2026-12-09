package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.tab.TabRowRect;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.tab.NormalTabHudRenderer;
import dev.fugu.companion.fabric.client.tab.TabOverlayScreen;
import dev.fugu.companion.fabric.client.tab.TabRowSnapshotSource;
import dev.fugu.jukebox.core.model.ListeningEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.Scoreboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Coexists normal TAB enhancement, Alt-hold screen suppression, row capture, and Jukebox chips:
 * <ol>
 *   <li>Suppresses normal TAB rendering while {@link TabOverlayScreen} (Alt-hold UI) is open.
 *   <li>Delegates normal TAB rendering to {@link NormalTabHudRenderer} (dark vanilla-toned 6-column
 *       pixel-aligned HUD with faces, header, column headers, Jukebox chip, ping, and footer),
 *       falling back cleanly to vanilla on error.
 *   <li>Captures row rectangles ({@link TabRowSnapshotSource}) and preserves the FuguJukebox
 *       listening chip hook on the vanilla fallback path.
 * </ol>
 */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin implements TabRowSnapshotSource {
    @Unique private List<TabRowRect> fugu$rows = new ArrayList<>();

    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true, require = 0)
    private void fugu$beginRows(
            GuiGraphicsExtractor graphics,
            int width,
            Scoreboard scoreboard,
            Objective objective,
            CallbackInfo ci) {
        fugu$rows = new ArrayList<>();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null
                && minecraft.gui != null
                && minecraft.gui.screen() instanceof TabOverlayScreen) {
            ci.cancel();
            return;
        }
        if (NormalTabHudRenderer.render(
                graphics, width, (PlayerTabOverlay) (Object) this, fugu$rows)) {
            ci.cancel();
        }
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
        int chipX = x + slotWidth - 17 - chipW;
        if (chipX < x + 12) {
            return;
        }
        NormalTabHudRenderer.drawJukeboxListeningChip(graphics, chipX, y, entry);
    }
}

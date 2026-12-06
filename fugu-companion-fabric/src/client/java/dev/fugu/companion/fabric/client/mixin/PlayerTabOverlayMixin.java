package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.tab.TabRowRect;
import dev.fugu.companion.fabric.client.tab.TabRowSnapshotSource;
import java.util.ArrayList;
import java.util.List;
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
 * Captures the row rectangles the vanilla player list actually drew.
 *
 * <p>The 26.2 layout (verified with {@code javap} against the named client jar) computes, per row,
 * {@code rowX}, {@code rowY}, and {@code columnWidth}, then calls
 * {@code extractPingIcon(graphics, columnWidth, rowX - (online ? 9 : 0), rowY, info)}. Hooking that
 * call gives the exact geometry after header/footer, column count, score width and GUI scale are all
 * applied, so hover cannot disagree with the pixels. Nothing is recomputed, nothing is fetched, and
 * a failure here only means "no hover" (the screen falls back to draw-only).
 */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin implements TabRowSnapshotSource {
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
}

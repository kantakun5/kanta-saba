package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.market.MarketClientState.ActiveToast;
import dev.fugu.companion.client.market.MarketLayoutMath;
import dev.fugu.companion.client.market.MarketLayoutMath.Rect;
import dev.fugu.companion.client.market.MarketToast;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.client.ui.McUiPalette;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Top-right Minecraft-native stone + parchment market NEWS toast HUD overlay. Only rendered when
 * the player opted in ({@code news_notify == true}) and received a {@code fugu:market_toast_s2c}
 * packet.
 */
public final class MarketNewsToastOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "market_news_toast");
    private static boolean renderErrorLogged;

    private MarketNewsToastOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, MarketNewsToastOverlay::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            Minecraft client = Minecraft.getInstance();
            if (!FuguHudGate.allowLiveHud(
                    FuguHudGate.ID_MARKET_NEWS_TOAST,
                    client,
                    CombatStudioOverlay.isCutinHidingOtherHud(),
                    false)) {
                return;
            }
            long now = System.currentTimeMillis();
            List<ActiveToast> toasts = MarketClientState.get().activeToasts(now);
            if (toasts.isEmpty()) {
                return;
            }
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            boolean raidActive = RaidHudState.get().snapshot().active();
            CompanionHudState hud = CompanionHudState.get();
            boolean perfVisible = hud.isPerformanceDisplayEnabled() && hud.model().isPerformanceVisible();
            List<Rect> rects =
                    MarketLayoutMath.computeToastRects(sw, sh, toasts.size(), raidActive, perfVisible);
            boolean reduceMotion = FovClientSettings.reduceMotion();
            Font font = client.font;
            int count = Math.min(toasts.size(), rects.size());
            for (int i = 0; i < count; i++) {
                renderToast(graphics, font, toasts.get(i), rects.get(i), reduceMotion);
            }
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("MarketNewsToastOverlay render failed", t);
            }
        }
    }

    private static void renderToast(
            GuiGraphicsExtractor g, Font font, ActiveToast active, Rect baseRect, boolean reduceMotion) {
        float alpha = Math.max(0.0f, Math.min(1.0f, active.alpha()));
        if (alpha <= 0.05f) {
            return;
        }
        int slideOffset =
                reduceMotion ? 0 : Math.round((1.0f - active.slideProgress()) * (baseRect.width() + 14));
        int x = baseRect.x() + slideOffset;
        int y = baseRect.y();
        int w = baseRect.width();
        int h = baseRect.height();
        MarketToast toast = active.toast();
        int accent = MarketLayoutMath.categoryAccentColor(toast.category(), toast.deltaBps());

        // Outer Minecraft stone container panel
        McGuiChrome.drawTexturedContainerPanel(g, x, y, w, h);

        // Inner parchment card with left 2px category ribbon
        int ix = x + 4;
        int iy = y + 4;
        int iw = w - 8;
        int ih = h - 8;
        g.fill(ix + 1, iy + 1, ix + iw - 1, iy + ih - 1, applyAlpha(McUiPalette.PARCHMENT_BG, alpha));
        g.fill(ix + 1, iy + 1, ix + iw - 2, iy + 2, applyAlpha(McUiPalette.PARCHMENT_LIGHT, alpha));
        g.fill(ix + 2, iy + ih - 2, ix + iw - 1, iy + ih - 1, applyAlpha(McUiPalette.PARCHMENT_SHADOW, alpha));
        g.outline(ix, iy, iw, ih, applyAlpha(McUiPalette.PARCHMENT_BORDER, alpha));
        g.fill(ix + 1, iy + 1, ix + 3, iy + ih - 1, applyAlpha(accent, alpha));

        // Recessed 18x18 vanilla item slot on the left
        int slotX = ix + 5;
        int slotY = iy + Math.max(2, (ih - 18) / 2);
        McGuiChrome.drawItemSlot(g, slotX, slotY, false);
        g.item(resolveItemStack(toast.iconMaterial()), slotX + 1, slotY + 1);

        // Text column on parchment (dark ink, shadow=false)
        int tx = slotX + 21;
        int maxW = Math.max(24, ix + iw - 4 - tx);
        String catLabel = toast.categoryLabel().isBlank() || "市場速報".equals(toast.categoryLabel()) ? "速報" : toast.categoryLabel();
        String header = "市場NEWS · " + catLabel;
        drawScaledText(
                g,
                font,
                trim(font, header, Math.round(maxW / 0.72f)),
                tx,
                iy + 3,
                0.72f,
                applyAlpha(McUiPalette.TEXT_PRICE_GOLD, alpha),
                false);
        drawScaledText(
                g,
                font,
                trim(font, toast.headline(), Math.round(maxW / 0.78f)),
                tx,
                iy + 11,
                0.78f,
                applyAlpha(McUiPalette.PARCHMENT_TEXT, alpha),
                false);
        String detail = toast.detail().isBlank() ? "/kabu news で詳細を確認" : toast.detail();
        drawScaledText(
                g,
                font,
                trim(font, detail, Math.round(maxW / 0.68f)),
                tx,
                iy + 21,
                0.68f,
                applyAlpha(McUiPalette.TEXT_SECONDARY, alpha),
                false);
    }

    private static int applyAlpha(int argb, float alpha) {
        int origA = (argb >>> 24) & 0xFF;
        int nextA = Math.max(8, Math.min(255, Math.round(origA * alpha)));
        return (nextA << 24) | (argb & 0x00FFFFFF);
    }

    private static void drawScaledText(
            GuiGraphicsExtractor g, Font font, String text, int x, int y, float scale, int color, boolean shadow) {
        if (text == null || text.isEmpty()) {
            return;
        }
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.text(font, text, 0, 0, color, shadow);
        } finally {
            pose.popMatrix();
        }
    }

    private static String trim(Font font, String text, int maxPx) {
        if (text == null || text.isEmpty() || maxPx <= 4) {
            return "";
        }
        if (font.width(text) <= maxPx) {
            return text;
        }
        String ell = "…";
        int limit = maxPx - font.width(ell);
        if (limit <= 0) {
            return ell;
        }
        return font.plainSubstrByWidth(text, limit, false) + ell;
    }

    private static ItemStack resolveItemStack(String material) {
        if (material == null || material.isBlank()) {
            return new ItemStack(Items.PAPER);
        }
        String norm = material.trim().toLowerCase(Locale.ROOT);
        Identifier id = norm.contains(":") ? Identifier.tryParse(norm) : Identifier.tryBuild("minecraft", norm);
        if (id == null) {
            return new ItemStack(Items.PAPER);
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.PAPER);
        if (item == Items.AIR) {
            item = Items.PAPER;
        }
        return new ItemStack(item);
    }
}

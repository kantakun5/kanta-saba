package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.pet.PetHudSnapshot;
import dev.fugu.companion.client.pet.PetHudSnapshot.HudPetEntry;
import dev.fugu.companion.client.pet.PetLayoutMath;
import dev.fugu.companion.client.pet.PetLayoutMath.Rect;
import dev.fugu.companion.client.pet.PetSnapshot;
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
 * Compact top-left Minecraft-native stone + parchment companion pet status HUD (up to 3 active
 * companions) driven by {@code fugu:pet_hud_s2c} and {@link PetClientState}.
 */
public final class PetStatusHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "pet_status_hud");
    private static boolean renderErrorLogged;

    private PetStatusHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, PetStatusHudOverlay::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            if (CombatStudioOverlay.isCutinHidingOtherHud()) {
                return;
            }
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.gui == null || client.gui.hud == null || client.gui.hud.isHidden()) {
                return;
            }
            if (!PetClientState.get().shouldRenderHud()) {
                return;
            }
            PetHudSnapshot hud = PetClientState.get().hudSnapshot();
            List<HudPetEntry> entries = hud.entries();
            if (entries.isEmpty()) {
                return;
            }
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            List<Rect> rects = PetLayoutMath.computeHudRects(sw, sh, entries.size());
            Font font = client.font;
            int count = Math.min(entries.size(), rects.size());
            for (int i = 0; i < count; i++) {
                renderCard(graphics, font, entries.get(i), rects.get(i));
            }
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("PetStatusHudOverlay render failed", t);
            }
        }
    }

    private static void renderCard(GuiGraphicsExtractor g, Font font, HudPetEntry entry, Rect r) {
        McGuiChrome.drawTexturedContainerPanel(g, r.x(), r.y(), r.width(), r.height());

        int ix = r.x() + 3;
        int iy = r.y() + 3;
        int iw = Math.max(20, r.width() - 6);
        int ih = Math.max(12, r.height() - 6);
        g.fill(ix + 1, iy + 1, ix + iw - 1, iy + ih - 1, McUiPalette.PARCHMENT_BG);
        g.fill(ix + 1, iy + 1, ix + iw - 2, iy + 2, McUiPalette.PARCHMENT_LIGHT);
        g.fill(ix + 2, iy + ih - 2, ix + iw - 1, iy + ih - 1, McUiPalette.PARCHMENT_SHADOW);
        g.outline(ix, iy, iw, ih, McUiPalette.PARCHMENT_BORDER);
        g.fill(ix + 1, iy + 1, ix + 3, iy + ih - 1, PetLayoutMath.statusTextColorOnLight(entry.status()));

        // Species icon (scaled to ~14x14 inside 18px inner height)
        drawScaledItem(g, resolvePetIcon(entry), ix + 3, iy + Math.max(1, (ih - 14) / 2), 0.85f);

        int tx = ix + 19;
        int rightLimit = ix + iw - 3;
        int colW = Math.max(24, rightLimit - tx);

        // Top row: Name + Lv.N on parchment (dark ink, shadow=false)
        String lvText = "Lv." + Math.max(1, entry.bondLevel());
        float lvScale = 0.66f;
        int lvW = Math.round(font.width(lvText) * lvScale);
        int nameMaxPx = Math.max(14, colW - lvW - 3);
        String displayName = entry.name().isBlank() ? entry.species() : entry.name();
        float nameScale = 0.72f;
        drawScaledText(
                g,
                font,
                trim(font, displayName, Math.round(nameMaxPx / nameScale)),
                tx,
                iy + 2,
                nameScale,
                McUiPalette.PARCHMENT_TEXT,
                false);
        drawScaledText(
                g,
                font,
                lvText,
                rightLimit - lvW,
                iy + 2,
                lvScale,
                McUiPalette.TEXT_PRICE_GOLD,
                false);

        // Bottom row: HP bar + compact status/behavior micro badge
        String badge = compactBadge(entry);
        float badgeScale = 0.58f;
        int badgeTextW = Math.round(font.width(badge) * badgeScale);
        int badgeW = Math.min(Math.max(16, badgeTextW + 4), Math.max(18, colW / 2));
        int badgeX = rightLimit - badgeW;
        int badgeY = iy + Math.max(9, ih - 8);
        drawMiniBadge(
                g,
                font,
                badge,
                badgeX,
                badgeY,
                badgeW,
                7,
                badgeScale,
                PetLayoutMath.statusBadgeColor(entry.status()));

        int barW = Math.max(16, badgeX - 3 - tx);
        int barH = 5;
        int barY = iy + Math.max(10, ih - 7);
        float ratio =
                entry.maxHp() > 0.0
                        ? (float) Math.max(0.0, Math.min(1.0, entry.hp() / entry.maxHp()))
                        : 0.0f;
        McGuiChrome.drawProgressBar(
                g,
                tx,
                barY,
                barW,
                barH,
                ratio,
                PetLayoutMath.hpBarColor(entry.hp(), entry.maxHp()));
    }

    private static void drawMiniBadge(
            GuiGraphicsExtractor g,
            Font font,
            String text,
            int x,
            int y,
            int w,
            int h,
            float scale,
            int textArgb) {
        g.fill(x, y, x + w, y + h, McUiPalette.MICRO_TAG_BG);
        g.outline(x, y, w, h, McUiPalette.MICRO_TAG_SHADOW);
        String shown = trim(font, text, Math.max(4, Math.round((w - 2) / scale)));
        int tw = Math.round(font.width(shown) * scale);
        int tx = x + Math.max(1, (w - tw) / 2);
        int ty = y + Math.max(1, (h - Math.round(7 * scale)) / 2);
        drawScaledText(g, font, shown, tx, ty, scale, textArgb, true);
    }

    private static String compactBadge(HudPetEntry entry) {
        String statusTag =
                switch (entry.status()) {
                    case PetSnapshot.STATUS_SITTING -> "座";
                    case PetSnapshot.STATUS_CARRIED -> "抱";
                    case PetSnapshot.STATUS_BACKPACK -> "背";
                    case PetSnapshot.STATUS_REMOTE -> "遠";
                    case PetSnapshot.STATUS_SOUL -> "魂";
                    default -> "行";
                };
        String behTag =
                switch (entry.behavior()) {
                    case PetSnapshot.BEHAVIOR_AGGRESSIVE -> "攻";
                    case PetSnapshot.BEHAVIOR_PASSIVE -> "非";
                    case PetSnapshot.BEHAVIOR_STAY -> "待";
                    default -> "防";
                };
        return statusTag + "/" + behTag;
    }

    private static void drawScaledText(
            GuiGraphicsExtractor g,
            Font font,
            String text,
            int x,
            int y,
            float scale,
            int color,
            boolean shadow) {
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

    private static void drawScaledItem(
            GuiGraphicsExtractor g, ItemStack stack, int x, int y, float scale) {
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.item(stack, 0, 0);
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

    private static ItemStack resolvePetIcon(HudPetEntry entry) {
        ItemStack resolved = resolveItemStack(entry.iconMaterial());
        if (!resolved.isEmpty() && !resolved.is(Items.PAPER)) {
            return resolved;
        }
        return switch (entry.species().toUpperCase(Locale.ROOT)) {
            case "WOLF" -> new ItemStack(Items.WOLF_SPAWN_EGG);
            case "CAT" -> new ItemStack(Items.CAT_SPAWN_EGG);
            case "FOX" -> new ItemStack(Items.FOX_SPAWN_EGG);
            case "PARROT" -> new ItemStack(Items.PARROT_SPAWN_EGG);
            case "ALLAY" -> new ItemStack(Items.ALLAY_SPAWN_EGG);
            case "AXOLOTL" -> new ItemStack(Items.AXOLOTL_SPAWN_EGG);
            default -> new ItemStack(Items.BONE);
        };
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

package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.pet.PetHudSnapshot;
import dev.fugu.companion.client.pet.PetHudSnapshot.HudPetEntry;
import dev.fugu.companion.client.pet.PetLayoutMath;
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
 * Customizable Minecraft-native stone + parchment companion pet status HUD (up to 3 active
 * companions) driven by {@code fugu:pet_hud_s2c}, {@link PetClientState}, and
 * {@link CombatClientSettings} ({@link HudPart#PET_HUD}).
 *
 * <p>Exposes {@link #renderAt}, {@link #renderPreviewAt}, {@link #previewEntries},
 * {@link #measureBase}, and {@link #setExternalEditorSuppressed} so both
 * {@link CombatHudLayoutScreen} and {@code /menu} HUD layout editors can position, scale, fade,
 * preview, and reset the pet HUD cleanly without duplicating rendering.
 */
public final class PetStatusHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "pet_status_hud");
    private static final List<HudPetEntry> PREVIEW_ENTRIES =
            List.of(
                    new HudPetEntry(
                            "preview-wolf",
                            "シロ",
                            "WOLF",
                            "WOLF_SPAWN_EGG",
                            12,
                            48.0,
                            48.0,
                            PetSnapshot.STATUS_BACKPACK,
                            PetSnapshot.BEHAVIOR_DEFENSIVE),
                    new HudPetEntry(
                            "preview-axolotl",
                            "ウパ",
                            "AXOLOTL",
                            "AXOLOTL_BUCKET",
                            9,
                            32.0,
                            36.0,
                            PetSnapshot.STATUS_FOLLOWING,
                            PetSnapshot.BEHAVIOR_DEFENSIVE),
                    new HudPetEntry(
                            "preview-fish",
                            "ニモ",
                            "TROPICAL_FISH",
                            "TROPICAL_FISH",
                            7,
                            24.0,
                            24.0,
                            PetSnapshot.STATUS_FOLLOWING,
                            PetSnapshot.BEHAVIOR_PASSIVE));

    private static volatile boolean externalEditorSuppressed;
    private static boolean renderErrorLogged;

    private PetStatusHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, PetStatusHudOverlay::extractRenderState);
    }

    /**
     * Allows an external HUD layout editor screen (such as {@code /menu} HUD editing) to suppress
     * the live pet HUD overlay while drawing its own draggable preview.
     */
    public static void setExternalEditorSuppressed(boolean suppressed) {
        externalEditorSuppressed = suppressed;
    }

    public static boolean isExternalEditorSuppressed() {
        return externalEditorSuppressed;
    }

    public static List<HudPetEntry> previewEntries() {
        return PREVIEW_ENTRIES;
    }

    public static int[] measureBase(int sw, int sh, int entryCount) {
        return PetLayoutMath.computeHudBaseSize(sw, sh, entryCount);
    }

    /**
     * Renders live pet entries if active, otherwise renders sample preview entries at the supplied
     * {@link HudPartConfig}. Intended for {@code /menu} HUD editors and
     * {@link CombatHudLayoutScreen}.
     */
    public static ScreenRect renderPreviewAt(
            GuiGraphicsExtractor graphics, Font font, int sw, int sh, HudPartConfig cfg) {
        List<HudPetEntry> live = PetClientState.get().hudSnapshot().entries();
        List<HudPetEntry> shown = live.isEmpty() ? PREVIEW_ENTRIES : live;
        return renderAt(graphics, font, sw, sh, shown, cfg);
    }

    public static ScreenRect renderAt(
            GuiGraphicsExtractor graphics,
            Font font,
            int sw,
            int sh,
            List<HudPetEntry> entries,
            HudPartConfig cfg) {
        if (graphics == null || font == null || entries == null || entries.isEmpty()) {
            return new ScreenRect(0, 0, 0, 0);
        }
        int count = Math.min(PetHudSnapshot.MAX_ENTRIES, entries.size());
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.PET_HUD.defaultConfig();
        int[] base = measureBase(sw, sh, count);
        if (base[0] <= 0 || base[1] <= 0) {
            return new ScreenRect(0, 0, 0, 0);
        }
        ScreenRect rect = CombatHudLayout.computeRect(sw, sh, base[0], base[1], safeCfg);
        float op = safeCfg.opacity();
        int cardW = base[0];
        int cardH = PetLayoutMath.HUD_CARD_HEIGHT;
        int gap = PetLayoutMath.HUD_CARD_GAP;

        var pose = graphics.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(safeCfg.scale(), safeCfg.scale());
            for (int i = 0; i < count; i++) {
                int y = i * (cardH + gap);
                HudPetEntry entry = entries.get(i);
                if (entry != null) {
                    renderCard(graphics, font, entry, 0, y, cardW, cardH, op);
                }
            }
        } finally {
            pose.popMatrix();
        }
        return rect;
    }

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            if (CombatStudioOverlay.isCutinHidingOtherHud() || externalEditorSuppressed) {
                return;
            }
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.gui == null || client.gui.hud == null || client.gui.hud.isHidden()) {
                return;
            }
            if (client.gui.screen() != null) {
                return;
            }
            if (client.gameDirectory != null) {
                PetClientState.get().ensureLoaded(client.gameDirectory.toPath());
                CombatClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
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
            HudPartConfig cfg = CombatClientSettings.get().hudLayout(HudPart.PET_HUD);
            renderAt(graphics, client.font, sw, sh, entries, cfg);
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("PetStatusHudOverlay render failed", t);
            }
        }
    }

    private static void renderCard(
            GuiGraphicsExtractor g,
            Font font,
            HudPetEntry entry,
            int x,
            int y,
            int w,
            int h,
            float op) {
        drawStonePanelWithOpacity(g, x, y, w, h, op);

        int ix = x + 3;
        int iy = y + 3;
        int iw = Math.max(20, w - 6);
        int ih = Math.max(12, h - 6);
        g.fill(ix + 1, iy + 1, ix + iw - 1, iy + ih - 1, applyOp(McUiPalette.PARCHMENT_BG, op));
        g.fill(ix + 1, iy + 1, ix + iw - 2, iy + 2, applyOp(McUiPalette.PARCHMENT_LIGHT, op));
        g.fill(ix + 2, iy + ih - 2, ix + iw - 1, iy + ih - 1, applyOp(McUiPalette.PARCHMENT_SHADOW, op));
        g.outline(ix, iy, iw, ih, applyOp(McUiPalette.PARCHMENT_BORDER, op));
        g.fill(
                ix + 1,
                iy + 1,
                ix + 3,
                iy + ih - 1,
                applyOp(PetLayoutMath.statusTextColorOnLight(entry.status()), op));

        // Species icon (scaled to ~14x14 inside 24px inner height)
        drawScaledItem(g, resolvePetIcon(entry), ix + 3, iy + Math.max(1, (ih - 14) / 2), 0.85f);

        int tx = ix + 19;
        int rightLimit = ix + iw - 3;
        int colW = Math.max(24, rightLimit - tx);

        // Keep foreground text & HP bar highly legible even when panel opacity is reduced
        float fgOp = Math.max(op, 0.92f);

        // Top row: Name + Lv.N on parchment at crisp 1.0x native scale (dark charcoal ink, shadow=false)
        String lvText = "Lv." + Math.max(1, entry.bondLevel());
        int lvW = font.width(lvText);
        int nameMaxPx = Math.max(16, colW - lvW - 4);
        String displayName = entry.name().isBlank() ? entry.species() : entry.name();
        g.text(
                font,
                trim(font, displayName, nameMaxPx),
                tx,
                iy + 2,
                applyOp(McUiPalette.INK_PRIMARY, fgOp),
                false);
        g.text(
                font,
                lvText,
                rightLimit - lvW,
                iy + 2,
                applyOp(McUiPalette.INK_AMBER, fgOp),
                false);

        // Bottom row: HP bar + compact status/behavior micro badge
        String badge = compactBadge(entry);
        int badgeTextW = font.width(badge);
        int badgeW = Math.min(Math.max(24, badgeTextW + 6), Math.max(26, colW / 2));
        int badgeX = rightLimit - badgeW;
        int badgeH = 11;
        int badgeY = iy + Math.max(11, ih - badgeH - 1);
        drawMiniBadge(
                g,
                font,
                badge,
                badgeX,
                badgeY,
                badgeW,
                badgeH,
                PetLayoutMath.statusBadgeColor(entry.status()),
                op,
                fgOp);

        int barW = Math.max(16, badgeX - 3 - tx);
        int barH = 5;
        int barY = badgeY + (badgeH - barH) / 2;
        float ratio =
                Double.isFinite(entry.hp()) && Double.isFinite(entry.maxHp()) && entry.maxHp() > 0.0
                        ? (float) Math.max(0.0, Math.min(1.0, entry.hp() / entry.maxHp()))
                        : 0.0f;
        drawProgressBarWithOpacity(
                g, tx, barY, barW, barH, ratio, PetLayoutMath.hpBarColor(entry.hp(), entry.maxHp()), fgOp);
    }

    private static void drawStonePanelWithOpacity(
            GuiGraphicsExtractor g, int x, int y, int w, int h, float op) {
        if (op >= 0.999f) {
            McGuiChrome.drawTexturedContainerPanel(g, x, y, w, h);
            return;
        }
        if (w < 8 || h < 8) {
            g.fill(x, y, x + w, y + h, applyOp(McUiPalette.PANEL_BG, op));
            g.outline(x, y, w, h, applyOp(McUiPalette.PANEL_OUTLINE, op));
            return;
        }
        int bg = applyOp(McUiPalette.PANEL_BG, op);
        int light = applyOp(McUiPalette.PANEL_BEVEL_LIGHT, op);
        int dark = applyOp(McUiPalette.PANEL_BEVEL_DARK, op);
        int border = applyOp(McUiPalette.PANEL_OUTLINE, op);

        g.fill(x + 3, y + 3, x + w - 3, y + h - 3, bg);
        g.fill(x + 2, y + 1, x + w - 3, y + 3, light);
        g.fill(x + 1, y + 2, x + 3, y + h - 3, light);
        g.fill(x + 3, y + 3, x + 4, y + 4, light);
        g.fill(x + 3, y + h - 3, x + w - 2, y + h - 1, dark);
        g.fill(x + w - 3, y + 3, x + w - 1, y + h - 2, dark);
        g.fill(x + w - 4, y + h - 4, x + w - 3, y + h - 3, dark);
        g.fill(x + w - 3, y + 2, x + w - 2, y + 3, bg);
        g.fill(x + 2, y + h - 3, x + 3, y + h - 2, bg);
        g.fill(x + 2, y, x + w - 3, y + 1, border);
        g.fill(x + 3, y + h - 1, x + w - 2, y + h, border);
        g.fill(x, y + 2, x + 1, y + h - 3, border);
        g.fill(x + w - 1, y + 3, x + w, y + h - 2, border);
        g.fill(x + 1, y + 1, x + 2, y + 2, border);
        g.fill(x + w - 3, y + 1, x + w - 2, y + 2, border);
        g.fill(x + w - 2, y + 2, x + w - 1, y + 3, border);
        g.fill(x + 1, y + h - 3, x + 2, y + h - 2, border);
        g.fill(x + 2, y + h - 2, x + 3, y + h - 1, border);
        g.fill(x + w - 2, y + h - 2, x + w - 1, y + h - 1, border);

        if (w > 6 && h > 6) {
            McGuiChrome.drawTiledBlock(
                    g,
                    McGuiChrome.STONE_BLOCK_TEX,
                    x + 3,
                    y + 3,
                    w - 6,
                    h - 6,
                    16,
                    applyOp(McUiPalette.STONE_GRAIN_TINT, op));
        }
    }

    private static void drawProgressBarWithOpacity(
            GuiGraphicsExtractor g, int x, int y, int w, int h, float ratio, int fillArgb, float op) {
        if (op >= 0.999f) {
            McGuiChrome.drawProgressBar(g, x, y, w, h, ratio, fillArgb);
            return;
        }
        if (w <= 0 || h <= 0) {
            return;
        }
        g.fill(x, y, x + w, y + h, applyOp(McUiPalette.BAR_TRACK, op));
        g.outline(x, y, w, h, applyOp(McUiPalette.PARCHMENT_BORDER, op));
        int innerW = w - 2;
        int innerH = h - 2;
        if (innerW > 0 && innerH > 0) {
            float clamped = Math.max(0.0f, Math.min(1.0f, ratio));
            int fillW = Math.round(innerW * clamped);
            if (fillW > 0) {
                g.fill(x + 1, y + 1, x + 1 + fillW, y + h - 1, applyOp(fillArgb, op));
                g.fill(x + 1, y + 1, x + 1 + fillW, y + 2, applyOp(McUiPalette.BAR_HIGHLIGHT, op));
            }
        }
    }

    private static void drawMiniBadge(
            GuiGraphicsExtractor g,
            Font font,
            String text,
            int x,
            int y,
            int w,
            int h,
            int textArgb,
            float bgOp,
            float textOp) {
        g.fill(x, y, x + w, y + h, applyOp(McUiPalette.MICRO_TAG_BG, Math.max(bgOp, 0.85f)));
        g.outline(x, y, w, h, applyOp(McUiPalette.MICRO_TAG_SHADOW, bgOp));
        String shown = trim(font, text, Math.max(4, w - 4));
        int tw = font.width(shown);
        int tx = x + Math.max(1, (w - tw) / 2);
        int ty = y + Math.max(1, (h - 7) / 2);
        g.text(font, shown, tx, ty, applyOp(textArgb, textOp), true);
    }

    private static int applyOp(int argb, float op) {
        return op >= 0.999f ? argb : CombatHudLayout.applyOpacity(argb, op);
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
            case "TROPICAL_FISH" -> new ItemStack(Items.TROPICAL_FISH);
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

package dev.fugu.companion.fabric.client.gacha;

import dev.fugu.companion.client.gacha.GachaClientState;
import dev.fugu.companion.client.gacha.GachaJuiceEngine;
import dev.fugu.companion.client.gacha.GachaLayoutMath;
import dev.fugu.companion.client.gacha.GachaLayoutMath.Layout;
import dev.fugu.companion.client.gacha.GachaLayoutMath.Rect;
import dev.fugu.companion.client.gacha.GachaJuiceEngine.Particle;
import dev.fugu.companion.client.gacha.GachaJuiceEngine.ParticleKind;
import dev.fugu.companion.client.gacha.GachaJuiceEngine.Phase;
import dev.fugu.companion.client.gacha.GachaSnapshot;
import dev.fugu.companion.client.gacha.GachaSnapshot.BandHint;
import dev.fugu.companion.client.gacha.GachaSnapshot.CodexEntry;
import dev.fugu.companion.client.gacha.GachaSnapshot.HistoryEntry;
import dev.fugu.companion.client.gacha.GachaSnapshot.PullOutcome;
import dev.fugu.companion.client.gacha.GachaSnapshot.TicketStock;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gilded Minecraft Gacha Shrine ({@code B-177} / B-5b) implementing the Plan C {@code /menu}-faithful
 * two-container stone &amp; spruce-wood design system ({@code docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md}).
 * Zero cyberpunk neon, crisp tactile Minecraft luxury, 11-rarity ticket shelf + pity dock + recessed
 * animated showcase stage + 5x2 multi-pull gallery + full {@code F9} {@code reduceMotion} compliance.
 * B-279 adds the history/codex third tab (new servers only). Supported minimum logical size is
 * 360x226; narrower windows (e.g. 320px) are unsupported by design.
 */
public final class FuguGachaScreen extends Screen
        implements HubMenuReturnGuard.LockAwareScreen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static final int PANEL_GAP = 4;
    private static final int GILDED_TRIM = 0x90E0A838;
    private static final int GILDED_GOLD = 0xFFFFD54F;
    private static final int SELECTED_PILL_BG = 0xFFF2EBD9;
    private static final int PITY_GLOW_GOLD = 0xFFFFB830;

    private record ClickBox(int x, int y, int w, int h, Runnable action) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private record HoverTip(int x, int y, int w, int h, List<Component> lines) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final Screen parent;
    private final GachaJuiceEngine juice = new GachaJuiceEngine();
    private final List<ClickBox> clickBoxes = new ArrayList<>();
    private final List<HoverTip> hoverTips = new ArrayList<>();

    private GachaSnapshot snapshot;
    private long lastFrameNanos;
    private float idlePulseSec;
    private boolean serverClosed;
    private String localNoticeOverride = "";
    private long localNoticeExpiresAtMs;
    private boolean closeNotified;
    private boolean renderWarned;

    // Widgets — Left utility dock (2x2)
    private Button buy1Btn;
    private Button buy5Btn;
    private Button claimBtn;
    private Button resumeBtn;

    // Widgets — Right header
    private Button skipBtn;
    private Button closeBtn;
    private Button backToMenuBtn;

    // Widgets — Right tab row (B-248 two tabs; B-279 adds the history/codex third tab)
    private Button gachaTabBtn;
    private Button dropPityTabBtn;
    private Button historyTabBtn;
    private boolean screenOpenBootstrapDone;

    /** Right-panel stage tabs (B-279: replaces the B-248 drop-pity boolean). */
    private enum StageTab {
        GACHA,
        DROP_PITY,
        HISTORY_CODEX
    }

    private StageTab activeTab = StageTab.GACHA;
    /** Within the history/codex tab: false = history page, true = codex page. */
    private boolean codexPageSelected;
    private int historyPage;
    private int codexPage;

    // B-279 B-1 (GUX03) / Fix-5: optimistic rarity selection awaiting the causally matching
    // server echo (selectionEchoRequestId + rarity + connectionEpoch + screenGen; 2s timeout
    // reverts to the last confirmed snapshot selection).
    private String pendingRaritySelection;
    private String pendingRarityRequestId;
    private long pendingRarityEpoch;
    private long pendingRarityScreenGen;
    private long pendingRaritySinceMs;

    private void clearPendingRaritySelection() {
        pendingRaritySelection = null;
        pendingRarityRequestId = null;
        pendingRarityEpoch = 0L;
        pendingRarityScreenGen = 0L;
        pendingRaritySinceMs = 0L;
    }

    /**
     * Pure B-1 / C-01 / C-06 decisions extracted from this screen (B-279 C-03) so they can be
     * unit-tested without initializing the Minecraft {@code Screen} subclass. Only plain
     * strings, longs and companion-client snapshot records are used here; the screen keeps
     * owning the pending-field mutations and calls these functions for the judgments.
     */
    static final class PureRules {
        static final long PENDING_RARITY_TIMEOUT_MS = 2_000L;

        /**
         * Fix-5: one-line reference-display note appended to history/codex hover tooltips
         * only (no new on-screen text row): history/codex are reference views, not the
         * authority for entitlement.
         */
        static final String REFERENCE_DISPLAY_NOTE_JA = "※参照表示（受領権の判断は権威台帳）";

        private PureRules() {}

        /**
         * B-1: the server echo releases the pending selection only on an exact
         * (case-insensitive) rarity match.
         */
        static boolean echoMatches(String pendingRarity, String snapshotSelectedRarity) {
            return pendingRarity != null
                    && !pendingRarity.isEmpty()
                    && snapshotSelectedRarity != null
                    && pendingRarity.equalsIgnoreCase(snapshotSelectedRarity);
        }

        /**
         * B-1: pending expires strictly after {@link #PENDING_RARITY_TIMEOUT_MS} (old-server
         * compat).
         */
        static boolean pendingExpired(long pendingSinceMs, long nowMs) {
            return nowMs - pendingSinceMs > PENDING_RARITY_TIMEOUT_MS;
        }

        /**
         * Fix-5 B-1: only the causally matching server echo releases a pending selection —
         * the echoed request id must equal the pending request id (both non-empty), the
         * echoed rarity must match the pending rarity case-insensitively, and the snapshot's
         * connection epoch / screen generation must be the ones the press was sent under. A
         * rarity-only match (e.g. from an old server that never echoes, or a stale snapshot
         * from another connection/generation) never confirms.
         */
        static boolean selectionEchoConfirmed(
                String pendingRequestId,
                String pendingRarity,
                long pendingEpoch,
                long pendingScreenGen,
                String snapshotSelectedRarity,
                String snapshotSelectionEchoRequestId,
                long snapshotConnectionEpoch,
                long snapshotScreenGen) {
            return pendingRequestId != null
                    && !pendingRequestId.isEmpty()
                    && pendingRequestId.equals(snapshotSelectionEchoRequestId)
                    && echoMatches(pendingRarity, snapshotSelectedRarity)
                    && pendingEpoch == snapshotConnectionEpoch
                    && pendingScreenGen == snapshotScreenGen;
        }

        /**
         * Fix-5 B-1: snapshot form of {@link #selectionEchoConfirmed(String, String, long, long,
         * String, String, long, long)}.
         */
        static boolean selectionEchoConfirmed(
                String pendingRequestId,
                String pendingRarity,
                long pendingEpoch,
                long pendingScreenGen,
                GachaSnapshot snapshot) {
            if (snapshot == null) {
                return false;
            }
            return selectionEchoConfirmed(
                    pendingRequestId,
                    pendingRarity,
                    pendingEpoch,
                    pendingScreenGen,
                    snapshot.selectedRarity(),
                    snapshot.selectionEchoRequestId(),
                    snapshot.connectionEpoch(),
                    snapshot.screenGen());
        }

        /**
         * Fix-5 B-1: the pending press was sent under a different connection epoch or screen
         * generation than {@code snapshot} — the pending selection is stale and must be
         * discarded in favor of the snapshot's confirmed selection.
         */
        static boolean pendingGenerationMismatch(
                long pendingEpoch, long pendingScreenGen, long snapshotEpoch, long snapshotGen) {
            return pendingEpoch != snapshotEpoch || pendingScreenGen != snapshotGen;
        }

        /**
         * Fix-5 B-7 (EC87): the server-confirmed coin price is known only on a real snapshot
         * ({@code seq > 0}; {@code EMPTY} has seq 0) carrying a non-negative {@code
         * pullCostMinor} and scale. Unknown price holds the paid coin operation — there is
         * no fixed fallback price.
         */
        static boolean coinPriceKnown(GachaSnapshot snap) {
            return snap != null
                    && snap.seq() > 0L
                    && snap.pullCostMinor() >= 0L
                    && snap.scale() >= 0;
        }

        /**
         * B-1: the optimistic rarity wins while pending; otherwise the snapshot rarity, else
         * COMMON.
         */
        static String activeRarity(
                String pendingRarity, boolean pendingActive, String snapshotSelectedRarity) {
            if (pendingActive && pendingRarity != null && !pendingRarity.isEmpty()) {
                return pendingRarity;
            }
            if (snapshotSelectedRarity != null && !snapshotSelectedRarity.isEmpty()) {
                return snapshotSelectedRarity;
            }
            return "COMMON";
        }

        /** B-1: a failed SELECT_RARITY send clears the pending selection immediately. */
        static boolean shouldClearPendingAfterSend(boolean sendOk) {
            return !sendOk;
        }

        /**
         * C-06: held count of exactly {@code rarity} (case-insensitive) in {@code tickets};
         * {@code 0} when absent — never another rarity's count (no first-ticket fallback).
         */
        static int ticketCountFor(List<TicketStock> tickets, String rarity) {
            if (tickets == null || rarity == null || rarity.isEmpty()) {
                return 0;
            }
            for (TicketStock ticket : tickets) {
                if (ticket != null && ticket.rarity().equalsIgnoreCase(rarity)) {
                    return Math.max(0, ticket.count());
                }
            }
            return 0;
        }

        /**
         * C-01: collected-unique total on the server definition — rarity rows contribute their
         * server-side {@code ownedCount} (distinct over the retained history of at most 300
         * pulls, trusted as sent) and each won gokujo prize row contributes one. Gokujo prize
         * rows carry {@code ownedCount=0} on the wire, so they are never counted twice. The
         * GOKUJO rarity row (no prize id) is excluded from the {@code ownedCount} sum: since
         * B-07 its {@code ownedCount} is the {@code gokujo_hit=1} distinct (1 once any gokujo
         * prize was won), which duplicates the prize rows' {@code won} contributions below.
         * GOKUJO collection is therefore counted only via won prize rows.
         */
        static int codexCollectedTotal(List<CodexEntry> codex) {
            if (codex == null) {
                return 0;
            }
            int total = 0;
            for (CodexEntry entry : codex) {
                if (entry == null) {
                    continue;
                }
                boolean gokujoPrizeRow =
                        entry.gokujoPrizeId() != null && !entry.gokujoPrizeId().isEmpty();
                boolean gokujoRarityRow =
                        !gokujoPrizeRow && "GOKUJO".equalsIgnoreCase(entry.rarity());
                total +=
                        gokujoPrizeRow
                                ? (entry.won() ? 1 : 0)
                                : gokujoRarityRow ? 0 : Math.max(0, entry.ownedCount());
            }
            return total;
        }

        // ---- B-279 Visual QA Fix-4: history/codex row text fitting (pure, font-width injected) ----
        // The screen injects font.width as the measurer so these decisions stay unit-testable
        // without initializing Minecraft. Guarantees: the source badge and the right-edge date
        // are separate fixed columns (never truncated here); only the center segment shrinks,
        // and inside it the enchant suffix (name + Lv.) is preserved ahead of the item name.

        /** One-line source badge compressing the history source to 1-2 chars (tooltip keeps the full word). */
        static String sourceBadgeJa(String source) {
            if (source == null || source.isBlank()) {
                return "?";
            }
            return switch (source.trim().toUpperCase(Locale.ROOT)) {
                case "COIN" -> "金";
                case "TICKET" -> "チケ";
                case "MULTI" -> "連";
                case "FREE" -> "無";
                case "REROLL" -> "再";
                case "GOKUJO" -> "極";
                default -> "?";
            };
        }

        /** Shortened enchant name for the history center column (full name stays in the tooltip). */
        static String enchantShortLabelJa(String enchantNameJa) {
            if (enchantNameJa == null || enchantNameJa.isBlank()) {
                return "";
            }
            String name = enchantNameJa.trim();
            return switch (name) {
                case "ダメージ増加" -> "ダメ増";
                case "射撃ダメージ増加" -> "射撃";
                case "ダメージ軽減" -> "軽減";
                case "効率強化" -> "効率";
                case "耐久力" -> "耐久";
                default -> {
                    String s = name.replace(" ", "").replace("　", "");
                    s = s.replace("ダメージ増加", "ダメ増").replace("ダメージ", "ダメ");
                    if (s.endsWith("強化") && s.length() > 2) {
                        s = s.substring(0, s.length() - 2);
                    }
                    if (s.length() > 4) {
                        s = s.substring(0, 4);
                    }
                    yield s;
                }
            };
        }

        /** History center segment: rarity short + item name + shortened enchant suffix, fitted to {@code maxWidth}. */
        static String historyCenterText(
                HistoryEntry entry, int maxWidth, ToIntFunction<String> widthMeasurer) {
            if (entry == null) {
                return "";
            }
            String name =
                    !entry.gokujoPrizeName().isEmpty() ? entry.gokujoPrizeName() : entry.itemNameJa();
            String suffix =
                    entry.enchantLevel() > 0 && !entry.enchantNameJa().isEmpty()
                            ? " " + enchantShortLabelJa(entry.enchantNameJa()) + "Lv." + entry.enchantLevel()
                            : "";
            String rarityShort = GachaSnapshot.rarityShortLabelJa(entry.rarity(), entry.rarity());
            return fitHistoryCenterText(rarityShort, name, suffix, maxWidth, widthMeasurer);
        }

        /**
         * Fits {@code rarityShort itemName enchantSuffix} into {@code maxWidth}: prefer the full
         * text, then drop the rarity prefix (item + enchant intact), then middle-truncate only
         * the item name (keeping the enchant suffix visible). The ellipsis produced here is
         * always medial, never trailing.
         */
        static String fitHistoryCenterText(
                String rarityShort,
                String itemName,
                String enchantSuffix,
                int maxWidth,
                ToIntFunction<String> widthMeasurer) {
            if (maxWidth <= 0) {
                return "";
            }
            String name = itemName == null ? "" : itemName;
            String suffix = enchantSuffix == null ? "" : enchantSuffix;
            String rarityPrefix =
                    rarityShort == null || rarityShort.isEmpty() ? "" : rarityShort + " ";
            String withRarity = rarityPrefix + name + suffix;
            if (widthMeasurer.applyAsInt(withRarity) <= maxWidth) {
                return withRarity;
            }
            String withoutRarity = name + suffix;
            if (widthMeasurer.applyAsInt(withoutRarity) <= maxWidth) {
                return withoutRarity;
            }
            int nameBudget =
                    maxWidth
                            - widthMeasurer.applyAsInt(suffix)
                            - widthMeasurer.applyAsInt("…");
            if (nameBudget > 0) {
                String truncated = middleTruncateToWidth(name, nameBudget, widthMeasurer);
                if (!truncated.isEmpty()) {
                    return truncated + suffix;
                }
            }
            return endTruncateToWidth(withoutRarity, maxWidth, widthMeasurer);
        }

        /** Middle-truncates {@code text} to {@code maxWidth} (head kept at a 2:1 head:tail ratio). */
        static String middleTruncateToWidth(
                String text, int maxWidth, ToIntFunction<String> widthMeasurer) {
            if (text == null || text.isEmpty() || maxWidth <= 0) {
                return "";
            }
            if (widthMeasurer.applyAsInt(text) <= maxWidth) {
                return text;
            }
            for (int kept = text.length() - 1; kept >= 1; kept--) {
                int headLen = Math.min(kept, Math.max(1, (kept * 2 + 2) / 3));
                int tailLen = kept - headLen;
                String candidate =
                        text.substring(0, headLen)
                                + "…"
                                + (tailLen > 0 ? text.substring(text.length() - tailLen) : "");
                if (widthMeasurer.applyAsInt(candidate) <= maxWidth) {
                    return candidate;
                }
            }
            return "";
        }

        /** End-truncates {@code text} to {@code maxWidth} with a trailing ellipsis (last resort only). */
        static String endTruncateToWidth(
                String text, int maxWidth, ToIntFunction<String> widthMeasurer) {
            if (text == null || text.isEmpty() || maxWidth <= 0) {
                return "";
            }
            if (widthMeasurer.applyAsInt(text) <= maxWidth) {
                return text;
            }
            int ellipsisW = widthMeasurer.applyAsInt("…");
            if (ellipsisW > maxWidth) {
                return "";
            }
            for (int keep = text.length() - 1; keep >= 0; keep--) {
                String candidate = text.substring(0, keep) + "…";
                if (widthMeasurer.applyAsInt(candidate) <= maxWidth) {
                    return candidate;
                }
            }
            return "…";
        }

        /** Fixed-width history date column text ({@code MM/dd HH:mm}, system zone). */
        static String historyDateText(long createdMs) {
            return historyDateText(createdMs, ZoneId.systemDefault());
        }

        /** Fixed-width history date column text ({@code MM/dd HH:mm}). */
        static String historyDateText(long createdMs, ZoneId zone) {
            return DateTimeFormatter.ofPattern("MM/dd HH:mm")
                    .withZone(zone == null ? ZoneId.systemDefault() : zone)
                    .format(Instant.ofEpochMilli(createdMs));
        }

        /** Level range with the {@code Lv.} prefix, e.g. {@code Lv.200-420} (single value when collapsed). */
        static String codexBandRangeJa(int min, int max) {
            return max <= min ? "Lv." + min : "Lv." + min + "-" + max;
        }

        /** Bare level range without the {@code Lv.} prefix, e.g. {@code 421-700}. */
        static String codexBandRangeBare(int min, int max) {
            return max <= min ? "" + min : min + "-" + max;
        }

        /** Three codex rarity-row label variants from most faithful to most compact. */
        record CodexLeftVariants(String full, String compact, String bare) {}

        /**
         * Codex rarity-row labels: full example form ({@code 主 Lv.… / 上 Lv.…}), compact form
         * keeping {@code Lv.} on the main band only ({@code 主Lv.…/上…}), and the bare form
         * ({@code 主…/上…}). Picking per-row by measured width keeps every numeric band readable
         * at 360px while preferring the faithful form wherever it fits. GOKUJO (no bands) uses
         * one fixed label for all variants.
         */
        static CodexLeftVariants codexRarityLeftVariants(CodexEntry entry) {
            String shortLabel = GachaSnapshot.rarityShortLabelJa(entry.rarity(), entry.labelJa());
            if (entry.mainMax() <= 0 && entry.upsideMax() <= 0) {
                String fixed = shortLabel + "（実物景品抽選）";
                return new CodexLeftVariants(fixed, fixed, fixed);
            }
            String mainLv = codexBandRangeJa(entry.mainMin(), entry.mainMax());
            String upsideLv = codexBandRangeJa(entry.upsideMin(), entry.upsideMax());
            String mainBare = codexBandRangeBare(entry.mainMin(), entry.mainMax());
            String upsideBare = codexBandRangeBare(entry.upsideMin(), entry.upsideMax());
            return new CodexLeftVariants(
                    shortLabel + " 主 " + mainLv + " / 上 " + upsideLv,
                    shortLabel + " 主" + mainLv + "/上" + upsideBare,
                    shortLabel + " 主" + mainBare + "/上" + upsideBare);
        }

        /** Picks the widest codex variant fitting {@code maxWidth} (bare variant is the floor). */
        static String pickCodexLeftLabel(
                String full, String compact, String bare, int maxWidth,
                ToIntFunction<String> widthMeasurer) {
            if (maxWidth <= 0) {
                return "";
            }
            if (full != null && widthMeasurer.applyAsInt(full) <= maxWidth) {
                return full;
            }
            if (compact != null && widthMeasurer.applyAsInt(compact) <= maxWidth) {
                return compact;
            }
            return bare == null ? "" : bare;
        }

        /** Compressed codex right column for rarity rows (e.g. {@code 12回}). */
        static String codexOwnedRightLabel(int ownedCount) {
            return Math.max(0, ownedCount) + "回";
        }

        /** Collected-unique label: item name plus the shortened enchant in parentheses. */
        static String collectedPrizeLabel(String itemNameJa, String enchantNameJa) {
            String name = itemNameJa == null ? "" : itemNameJa;
            String shortEnchant = enchantShortLabelJa(enchantNameJa);
            return shortEnchant.isEmpty() ? name : name + "（" + shortEnchant + "）";
        }

        /**
         * Rarity ribbon color for codex rows (ARGB token values mirroring the ticket-shelf
         * colors in {@code effectiveTickets}; the screen brightens them for the dark stage).
         */
        static int rarityColorArgb(String rarity) {
            if (rarity == null || rarity.isBlank()) {
                return 0xFFB8C0CC;
            }
            return switch (rarity.trim().toUpperCase(Locale.ROOT)) {
                case "DIRT" -> 0xFF8B7355;
                case "POTETO" -> 0xFFE8C84A;
                case "COMMON" -> 0xFFB8C0CC;
                case "UNCOMMON" -> 0xFF55FF55;
                case "RARE" -> 0xFF55FFFF;
                case "EPIC" -> 0xFFE066FF;
                case "ULTIMATE" -> 0xFFAA44FF;
                case "LEGENDARY" -> 0xFFFFAA00;
                case "GODLIKE" -> 0xFF00D4D4;
                case "MORIMORI" -> 0xFF32CD32;
                case "GOKUJO" -> 0xFFFF4455;
                default -> 0xFFB8C0CC;
            };
        }

        /**
         * Multi-reveal header fitted to {@code maxWidth} without a trailing ellipsis: prefer the
         * decorated form, then drop the leading/trailing {@code ✦} decorations (keeping the
         * 昇格 marker), then the compact form. The tier name is always retained.
         */
        static String multiHeaderText(
                int gridCount, String topTier, boolean fakeoutUpgrade, int maxWidth,
                ToIntFunction<String> widthMeasurer) {
            String tier =
                    topTier == null || topTier.isBlank() ? "COMMON" : topTier.trim();
            String suffix = fakeoutUpgrade ? "昇格!" : "";
            String full =
                    "✦ まとめ開封 ×" + gridCount + "連 — 最高 [" + tier + "]"
                            + (fakeoutUpgrade ? " ✦昇格!" : "");
            String stripped =
                    "まとめ開封 ×" + gridCount + "連 — 最高 [" + tier + "]"
                            + (suffix.isEmpty() ? "" : " " + suffix);
            String compact =
                    "まとめ開封×" + gridCount + "連 最高" + tier
                            + (suffix.isEmpty() ? "" : " " + suffix);
            if (maxWidth > 0 && widthMeasurer.applyAsInt(full) <= maxWidth) {
                return full;
            }
            if (maxWidth > 0 && widthMeasurer.applyAsInt(stripped) <= maxWidth) {
                return stripped;
            }
            return compact;
        }
    }

    // Widgets — Right action deck & conditional reroll row
    private Button coinPullBtn;
    private Button ticketPullBtn;
    private Button multiPullBtn;
    private Button confirmSessionBtn;
    private Button rerollItemBtn;
    private Button rerollEnchantBtn;
    private Button rerollLevelBtn;
    private Button rerollFullBtn;

    // Computed responsive geometry
    private int leftX;
    private int rightX;
    private int panelY;
    private int leftW;
    private int rightW;
    private int panelH;
    private int stageX;
    private int stageY;
    private int stageW;
    private int stageH;
    private int f9BadgeX;
    private int f9BadgeY;
    private int f9BadgeW;
    private int f9BadgeH;
    private Layout layout;

    public FuguGachaScreen(Screen parent) {
        super(Component.literal("ふぐガチャ神殿"));
        this.parent = parent;
        this.snapshot = GachaClientState.get().snapshot();
        if (this.snapshot != null) {
            if (this.snapshot.eventId() > 0L && !this.snapshot.outcomes().isEmpty()
                    && ("REVEAL".equalsIgnoreCase(this.snapshot.animPhase())
                            || "MULTI_REVEAL".equalsIgnoreCase(this.snapshot.animPhase()))) {
                juice.triggerEvent(this.snapshot, FovClientSettings.reduceMotion());
            } else {
                juice.primeEventId(this.snapshot.eventId());
            }
        }
    }

    public void markServerClosed() {
        this.serverClosed = true;
        this.closeNotified = true;
    }

    @Override
    public boolean fuguCanReturnToMenu() {
        return !juice.isAnimating();
    }

    @Override
    public String fuguReturnToMenuLockReason() {
        return fuguCanReturnToMenu()
                ? ""
                : "ガチャ抽選演出中はメニューへ戻れません（スキップ後に移動可）";
    }

    public void onSnapshotUpdated(GachaSnapshot updated) {
        if (updated == null) {
            return;
        }
        // Tab-row presence (2-vs-3 tabs), the 3-vs-4 reroll split, and the confirm-vs-pulls
        // primary mode are structural: rebuild widgets when the freshly accepted snapshot
        // flips any of them (e.g. first new-server snapshot after EMPTY, a Companion session
        // appearing/clearing, or history becoming present/absent). The primary row is
        // instantiated in exactly one mode at a time (see init()), so flipping the mode must
        // rebuild rather than merely toggling visibility of overlapping widgets.
        boolean prevTabPresent = layout != null && layout.tabPresent();
        boolean prevHistPresent = snapshot != null && snapshot.historyPresent();
        boolean prevFourReroll = layout != null && rerollFourButtonsShown();
        boolean prevConfirmMode = hasActiveCompanionSession(this.snapshot);
        this.snapshot = updated;
        // B-279 B-1 (GUX03) / Fix-5: only the causally matching echo (request id + rarity +
        // connection epoch + screen generation) releases the pending selection. A snapshot
        // from another connection/generation discards the pending press and falls back to
        // the snapshot's confirmed selection; a rarity-only match (old server, which never
        // echoes) keeps the pending lock until the 2s timeout revert.
        boolean pendingDiscardedByGeneration = false;
        if (pendingRaritySelection != null && !pendingRaritySelection.isEmpty()) {
            if (PureRules.selectionEchoConfirmed(
                    pendingRarityRequestId,
                    pendingRaritySelection,
                    pendingRarityEpoch,
                    pendingRarityScreenGen,
                    updated)) {
                clearPendingRaritySelection();
            } else if (PureRules.pendingGenerationMismatch(
                    pendingRarityEpoch,
                    pendingRarityScreenGen,
                    updated.connectionEpoch(),
                    updated.screenGen())) {
                clearPendingRaritySelection();
                pendingDiscardedByGeneration = true;
            }
        }
        if (!updated.dropPitiesPresent() && activeTab == StageTab.DROP_PITY) {
            activeTab = StageTab.GACHA;
        }
        if (!updated.historyPresent() && activeTab == StageTab.HISTORY_CODEX) {
            activeTab = StageTab.GACHA;
        }
        this.localNoticeOverride = "";
        if (pendingDiscardedByGeneration) {
            showLocalNotice("選択の確認が取れませんでした — 直前の選択に戻します");
        }
        boolean triggered = juice.triggerEvent(updated, FovClientSettings.reduceMotion());
        if (triggered) {
            playUiSound("minecraft:ui.button.click", 0.55f, 1.30f);
        }
        if (layout != null
                && (updated.dropPitiesPresent() != prevTabPresent
                        || updated.historyPresent() != prevHistPresent
                        || rerollFourButtonsShown() != prevFourReroll
                        || hasActiveCompanionSession(updated) != prevConfirmMode)) {
            rebuildWidgets();
            return;
        }
        syncWidgets();
    }

    private boolean rerollFourButtonsShown() {
        return snapshot != null && snapshot.rerollFullCostMinor() >= 0L;
    }

    private boolean hasActiveCompanionSession(GachaSnapshot snap) {
        return snap != null && snap.hasActiveSession();
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null) {
            snapshot = GachaClientState.get().snapshot();
        }
        lastFrameNanos = System.nanoTime();
        computeLayout();
        if (!screenOpenBootstrapDone) {
            // First init of this screen instance only (resize rebuilds must not re-adopt gens):
            // ESTABLISHED -> reopen with a fresh pending gen, ESTABLISHING -> ensure OPEN sent,
            // LEGACY_SERVER -> plain gen-0 OPEN. See GachaNetworking.onScreenOpened().
            screenOpenBootstrapDone = true;
            GachaNetworking.onScreenOpened();
        }

        // Left dock 2x2 utility buttons
        int lx = leftX + 6;
        int lw = leftW - 12;
        boolean compact = panelH < 244;
        int utilBtnH = compact ? 15 : 18;
        int utilGap = 3;
        int utilRow2Y = panelY + panelH - 6 - (compact ? 11 : 12) - utilBtnH;
        int utilRow1Y = utilRow2Y - utilGap - utilBtnH;
        int halfW = (lw - utilGap) / 2;
        int halfWRight = lw - halfW - utilGap;

        buy1Btn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                lx,
                                utilRow1Y,
                                halfW,
                                utilBtnH,
                                Component.literal("購入×1"),
                                b -> {
                                    dispatchPaidAction(
                                            () -> GachaNetworking.buyTicket(1),
                                            "minecraft:ui.button.click", 0.45f, 1.25f);
                                }));
        buy5Btn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                lx + halfW + utilGap,
                                utilRow1Y,
                                halfWRight,
                                utilBtnH,
                                Component.literal("購入×5"),
                                b -> {
                                    int batch = buy5BatchCount(snapshot);
                                    if (batch <= 0) {
                                        return;
                                    }
                                    dispatchPaidAction(
                                            () -> GachaNetworking.buyTicket(batch),
                                            "minecraft:ui.button.click", 0.45f, 1.35f);
                                }));
        claimBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                lx,
                                utilRow2Y,
                                halfW,
                                utilBtnH,
                                Component.literal("未受取"),
                                b -> {
                                    dispatchPaidAction(
                                            GachaNetworking::claim,
                                            "minecraft:entity.experience_orb.pickup", 0.55f, 1.30f);
                                }));
        resumeBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                lx + halfW + utilGap,
                                utilRow2Y,
                                halfWRight,
                                utilBtnH,
                                Component.literal("再開"),
                                b -> {
                                    dispatchPaidAction(
                                            GachaNetworking::resume,
                                            "minecraft:ui.button.click", 0.50f, 1.15f);
                                }));

        // Right wood header controls (スキップ + F9 badge + × close)
        int rx = rightX + 6;
        int rw = rightW - 12;
        int headerY = panelY + 6;
        int headerH = compact ? 15 : 16;
        int ctrlH = headerH - 2;
        int ctrlY = headerY + 1;
        int closeW = 14;
        int closeX = rx + rw - closeW - 1;
        f9BadgeW = 42;
        f9BadgeH = ctrlH;
        f9BadgeX = closeX - f9BadgeW - 2;
        f9BadgeY = ctrlY;
        int skipW = 42;
        int skipX = f9BadgeX - skipW - 2;

        skipBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                skipX,
                                ctrlY,
                                skipW,
                                ctrlH,
                                Component.literal("スキップ"),
                                b -> {
                                    if (juice.isAnimating()) {
                                        juice.skipAnimation();
                                        playUiSound("minecraft:ui.button.click", 0.50f, 1.40f);
                                    }
                                }));
        closeBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("×"), b -> onClose())
                                .bounds(closeX, ctrlY, closeW, ctrlH)
                                .build());

        // B-237 back-to-menu: left dock top band, or right header left of skip/close on short screens.
        backToMenuBtn = null;
        BackToMenuButtonMath.Rect backRect =
                BackToMenuButtonMath.floatingOrHeader(
                        width,
                        height,
                        leftX,
                        panelY,
                        leftW,
                        18,
                        rx,
                        headerY,
                        rw,
                        headerH,
                        skipW + 2 + f9BadgeW + 2 + closeW + 2);
        if (!backRect.isEmpty()) {
            backToMenuBtn =
                    addRenderableWidget(
                            HubBackButtons.create(
                                    this, backRect, "gacha", this::notifyServerCloseOnce));
        }

        // B-248/B-279 tab row: two tabs on old servers (drop pities only); the third
        // history/codex tab appears only when the B-279 tail presents history. tabRects(2) is
        // byte-identical to the legacy gachaTabRect()/dropPityTabRect() (Wave 0 contract), so
        // the old-server geometry and behavior are preserved exactly.
        gachaTabBtn = null;
        dropPityTabBtn = null;
        historyTabBtn = null;
        if (layout != null && layout.tabPresent()) {
            boolean histPresent = snapshot != null && snapshot.historyPresent();
            List<Rect> tabs = layout.tabRects(histPresent ? 3 : 2);
            Rect gachaTab = tabs.get(0);
            Rect dropTab = tabs.get(1);
            gachaTabBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    gachaTab.x(),
                                    gachaTab.y(),
                                    gachaTab.w(),
                                    gachaTab.h(),
                                    Component.literal("ガチャ"),
                                    b -> {
                                        activeTab = StageTab.GACHA;
                                        playUiSound("minecraft:ui.button.click", 0.45f, 1.30f);
                                        syncWidgets();
                                    }));
            dropPityTabBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    dropTab.x(),
                                    dropTab.y(),
                                    dropTab.w(),
                                    dropTab.h(),
                                    Component.literal("入手天井"),
                                    b -> {
                                        activeTab = StageTab.DROP_PITY;
                                        localNoticeOverride = "";
                                        juice.clearToIdle();
                                        playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                                        syncWidgets();
                                    }));
            if (histPresent) {
                Rect historyTab = tabs.get(2);
                historyTabBtn =
                        addRenderableWidget(
                                new McLightDisabledButton(
                                        historyTab.x(),
                                        historyTab.y(),
                                        historyTab.w(),
                                        historyTab.h(),
                                        Component.literal("履歴・図鑑"),
                                        b -> selectHistoryCodexTab(codexPageSelected)));
            }
        }

        // Right action deck & conditional reroll row — rects come from the B-248 catalog in
        // GachaLayoutMath so widget geometry and assertions share one formula source.
        //
        // Primary row exclusivity (P2): the confirm button and the three pull buttons occupy the
        // same primary rect band (confirm spans the full row), so they must never be instantiated
        // together. Instantiate exactly one mode per snapshot — confirm-only while a Companion
        // session is unconfirmed, the three pulls otherwise — via the shared catalog
        // primaryRects(confirmMode). onSnapshotUpdated rebuilds widgets when the mode flips;
        // syncWidgets only toggles active state on whichever group exists.
        Layout lay = layout;
        boolean confirmMode = hasActiveCompanionSession(snapshot);
        List<Rect> primaryRects = lay.primaryRects(confirmMode);
        List<Rect> rerollRects = lay.rerollRects(rerollFourButtonsShown());

        if (confirmMode) {
            coinPullBtn = null;
            ticketPullBtn = null;
            multiPullBtn = null;
            Rect confirmRect = primaryRects.get(0);
            confirmSessionBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    confirmRect.x(),
                                    confirmRect.y(),
                                    confirmRect.w(),
                                    confirmRect.h(),
                                    Component.literal("この結果で確定"),
                                    b -> {
                                        dispatchPaidAction(
                                                GachaNetworking::confirmSession,
                                                "minecraft:ui.button.click", 0.55f, 1.20f);
                                    }));
        } else {
            confirmSessionBtn = null;
            coinPullBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    primaryRects.get(0).x(),
                                    primaryRects.get(0).y(),
                                    primaryRects.get(0).w(),
                                    primaryRects.get(0).h(),
                                    Component.literal("コイン1回"),
                                    b -> {
                                        dispatchPaidAction(
                                                GachaNetworking::pullCoin,
                                                "minecraft:ui.button.click", 0.55f, 1.15f);
                                    }));
            ticketPullBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    primaryRects.get(1).x(),
                                    primaryRects.get(1).y(),
                                    primaryRects.get(1).w(),
                                    primaryRects.get(1).h(),
                                    Component.literal("チケ1回"),
                                    b -> {
                                        dispatchPaidAction(
                                                () -> GachaNetworking.openTicket(activeSelectedRarity()),
                                                "minecraft:ui.button.click", 0.55f, 1.25f);
                                    }));
            multiPullBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    primaryRects.get(2).x(),
                                    primaryRects.get(2).y(),
                                    primaryRects.get(2).w(),
                                    primaryRects.get(2).h(),
                                    Component.literal("まとめて10連"),
                                    b -> {
                                        // C-06: count tickets of the pending-aware active rarity,
                                        // not snapshot.selectedRarity (B-1 optimistic selection).
                                        String rarity = activeSelectedRarity();
                                        int held =
                                                PureRules.ticketCountFor(
                                                        snapshot == null ? null : snapshot.tickets(),
                                                        rarity);
                                        int count =
                                                Math.min(
                                                        GachaSnapshot.MAX_BATCH_COUNT,
                                                        Math.max(1, held));
                                        dispatchPaidAction(
                                                () -> GachaNetworking.openMulti(rarity, count),
                                                "minecraft:entity.experience_orb.pickup", 0.65f, 1.35f);
                                    }));
        }

        rerollItemBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rerollRects.get(0).x(),
                                rerollRects.get(0).y(),
                                rerollRects.get(0).w(),
                                rerollRects.get(0).h(),
                                Component.literal("品目再抽選"),
                                b -> {
                                    dispatchPaidAction(
                                            () -> GachaNetworking.reroll("ITEM"),
                                            "minecraft:ui.button.click", 0.50f, 1.20f);
                                }));
        rerollEnchantBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rerollRects.get(1).x(),
                                rerollRects.get(1).y(),
                                rerollRects.get(1).w(),
                                rerollRects.get(1).h(),
                                Component.literal("エンチャ"),
                                b -> {
                                    dispatchPaidAction(
                                            () -> GachaNetworking.reroll("ENCHANT"),
                                            "minecraft:ui.button.click", 0.50f, 1.25f);
                                }));
        rerollLevelBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rerollRects.get(2).x(),
                                rerollRects.get(2).y(),
                                rerollRects.get(2).w(),
                                rerollRects.get(2).h(),
                                Component.literal("Lv再抽選"),
                                b -> {
                                    dispatchPaidAction(
                                            () -> GachaNetworking.reroll("LEVEL"),
                                            "minecraft:ui.button.click", 0.50f, 1.30f);
                                }));
        if (rerollRects.size() > 3) {
            Rect fullRect = rerollRects.get(3);
            rerollFullBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    fullRect.x(),
                                    fullRect.y(),
                                    fullRect.w(),
                                    fullRect.h(),
                                    Component.literal("全部再抽選"),
                                    b -> {
                                        dispatchPaidAction(
                                                () -> GachaNetworking.reroll("FULL"),
                                                "minecraft:ui.button.click", 0.50f, 1.35f);
                                    }));
        } else {
            rerollFullBtn = null;
        }

        syncWidgets();
    }

    private void computeLayout() {
        // B-279 B-9 (GUX10): the supported minimum logical size is 360x226 (GachaLayoutMath
        // clamps the panel to >= 360 wide / >= 226 high). Windows narrower than 360px are
        // unsupported by design (320px-wide support is a non-goal); the panel just clamps to
        // the 360 minimum there.
        boolean tabPresent = snapshot != null && snapshot.dropPitiesPresent();
        layout = GachaLayoutMath.compute(width, height, tabPresent);
        leftX = layout.leftX();
        panelY = layout.panelY();
        leftW = layout.leftW();
        rightX = layout.rightX();
        rightW = layout.rightW();
        panelH = layout.panelH();
        stageX = layout.stageX();
        stageY = layout.stageY();
        stageW = layout.stageW();
        stageH = layout.stageH();
    }

    private void syncWidgets() {
        GachaSnapshot snap = snapshot == null ? GachaSnapshot.EMPTY : snapshot;
        GachaClientState clientState = GachaClientState.get();
        // No elapsed-time in-flight release here (contract 4.4): the lock clears only on a
        // matching lastAck, screen (re)open, or disconnect — see GachaClientState.
        if (clientState.phase() == GachaClientState.BootstrapPhase.ESTABLISHING) {
            // Retry the bootstrap OPEN until it has gone out once for the pending generation.
            GachaNetworking.sendOpenPending(clientState.pendingScreenGen());
        }
        boolean localBusy = clientState.hasInFlightRequest();
        boolean busy = snap.inFlight() || localBusy;
        boolean actionable = clientState.isActionable();
        // B-279 B-1 (GUX03): while a rarity switch is pending its server echo, paid/session
        // actions stay locked so nothing executes against the stale rarity context.
        boolean rarityPending = raritySelectionPending();
        String selRarity = activeSelectedRarity();
        // C-06: pending-aware held count for the active rarity (ticket / multi buttons).
        int held = PureRules.ticketCountFor(snap.tickets(), selRarity);
        boolean isGokujo = "GOKUJO".equalsIgnoreCase(selRarity);
        boolean dailyFull = snap.dailyCap() > 0 && snap.dailyBought() >= snap.dailyCap();

        if (gachaTabBtn != null) {
            gachaTabBtn.setMessage(
                    Component.literal(activeTab == StageTab.GACHA ? "▶ガチャ" : "ガチャ"));
            gachaTabBtn.active = true;
        }
        if (dropPityTabBtn != null) {
            dropPityTabBtn.setMessage(
                    Component.literal(activeTab == StageTab.DROP_PITY ? "▶入手天井" : "入手天井"));
            dropPityTabBtn.active = true;
        }
        if (historyTabBtn != null) {
            historyTabBtn.setMessage(
                    Component.literal(
                            activeTab == StageTab.HISTORY_CODEX ? "▶履歴・図鑑" : "履歴・図鑑"));
            historyTabBtn.active = true;
        }
        if (buy1Btn != null) {
            buy1Btn.active = actionable && !busy && !rarityPending && !dailyFull;
        }
        if (buy5Btn != null) {
            int batch = buy5BatchCount(snap);
            buy5Btn.active = actionable && !busy && !rarityPending && batch > 0;
            buy5Btn.setMessage(Component.literal(batch > 0 ? "購入×" + batch : "上限到達"));
        }
        if (claimBtn != null) {
            claimBtn.active = actionable && !busy && !rarityPending && snap.pendingCount() > 0;
            claimBtn.setMessage(
                    Component.literal(
                            snap.pendingCount() > 0 ? "未受取(" + snap.pendingCount() + ")" : "未受取"));
        }
        if (resumeBtn != null) {
            resumeBtn.active = actionable && !busy && !rarityPending && snap.hasResumeSession();
        }
        if (skipBtn != null) {
            skipBtn.active = juice.isAnimating();
        }
        if (backToMenuBtn != null) {
            boolean locked = !fuguCanReturnToMenu() || HubMenuReturnGuard.isRaidLocked();
            backToMenuBtn.active = !locked;
        }

        boolean hasActiveSession = hasActiveCompanionSession(snap);
        boolean showPrimary = !hasActiveSession;
        if (coinPullBtn != null) {
            // Fix-5 B-7: while the server-confirmed price is unknown the coin button stays
            // inactive and shows 価格不明 instead of any fallback price.
            boolean coinPriceKnown = PureRules.coinPriceKnown(snap);
            coinPullBtn.visible = showPrimary;
            coinPullBtn.active =
                    showPrimary && actionable && !busy && !rarityPending && coinPriceKnown;
            String cost =
                    coinPriceKnown
                            ? GachaSnapshot.formatYen(snap.pullCostMinor(), snap.scale())
                            : "価格不明";
            // Compact (360x226, 68px button): "コイン1回 ¥100" overflows and clips at the left edge.
            boolean compactLayout = layout != null && layout.compact();
            coinPullBtn.setMessage(
                    Component.literal((compactLayout ? "コイン " : "コイン1回 ") + cost));
        }
        if (ticketPullBtn != null) {
            ticketPullBtn.visible = showPrimary;
            ticketPullBtn.active = showPrimary && actionable && !busy && !rarityPending && held > 0;
            ticketPullBtn.setMessage(Component.literal(held > 0 ? "チケ1回" : "チケなし"));
        }
        if (multiPullBtn != null) {
            multiPullBtn.visible = showPrimary;
            multiPullBtn.active = showPrimary && actionable && !busy && !rarityPending && !isGokujo && held >= 2;
            String multiLabel =
                    isGokujo
                            ? "10連不可"
                            : (held >= 2 && held < GachaSnapshot.MAX_BATCH_COUNT
                                    ? "まとめて" + held + "連"
                                    : "まとめて10連");
            multiPullBtn.setMessage(Component.literal(multiLabel));
        }
        if (confirmSessionBtn != null) {
            // Only for unconfirmed Companion sessions on new servers; never on legacy/classic.
            confirmSessionBtn.visible = hasActiveSession;
            confirmSessionBtn.active = hasActiveSession && actionable && !busy && !rarityPending;
        }

        // Per-button reroll presentation: -1L hides that button, 0L shows explicit 無料,
        // >0L shows the price. canReroll=false (classic/legacy origins) hides the whole row.
        syncRerollButton(rerollItemBtn, snap.canReroll(), snap.rerollItemCostMinor(), "品目", snap);
        syncRerollButton(rerollEnchantBtn, snap.canReroll(), snap.rerollEnchantCostMinor(), "エンチャ", snap);
        syncRerollButton(rerollLevelBtn, snap.canReroll(), snap.rerollLevelCostMinor(), "Lv", snap);
        syncRerollButton(rerollFullBtn, snap.canReroll(), snap.rerollFullCostMinor(), "全部", snap);
    }

    private void syncRerollButton(
            Button btn, boolean canReroll, long costMinor, String shortLabel, GachaSnapshot snap) {
        if (btn == null) {
            return;
        }
        boolean actionable = GachaClientState.get().isActionable();
        boolean busy = snap.inFlight() || GachaClientState.get().hasInFlightRequest();
        boolean visible = canReroll && costMinor >= 0L;
        btn.visible = visible;
        btn.active = visible && actionable && !busy && !raritySelectionPending();
        if (visible) {
            String suffix =
                    costMinor == 0L
                            ? "無料"
                            : GachaSnapshot.formatYen(costMinor, snap.scale());
            btn.setMessage(Component.literal(shortLabel + " " + suffix));
        }
    }

    @Override
    public void extractBackground(
            GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            long nowNanos = System.nanoTime();
            float dt =
                    lastFrameNanos == 0L
                            ? 0.016f
                            : Math.min(0.08f, Math.max(0f, (nowNanos - lastFrameNanos) / 1_000_000_000f));
            lastFrameNanos = nowNanos;
            boolean reduceMotion = FovClientSettings.reduceMotion();
            if (!reduceMotion) {
                idlePulseSec += dt;
            }
            juice.tick(dt, reduceMotion);
            dispatchJuiceAudio();

            if (snapshot == null) {
                snapshot = GachaClientState.get().snapshot();
            }
            syncWidgets();
            clickBoxes.clear();
            hoverTips.clear();

            // Two independent textured Minecraft stone containers (4px gap)
            McGuiChrome.drawTexturedContainerPanel(g, leftX, panelY, leftW, panelH);
            McGuiChrome.drawTexturedContainerPanel(g, rightX, panelY, rightW, panelH);

            // Left container: Ticket Shelf & Pity Dock
            renderLeftDock(g, mouseX, mouseY);

            // Right container: Gilded Showcase Stage & Action Deck
            renderRightPanel(g, mouseX, mouseY, reduceMotion);

            // Render Mojang widgets cleanly over stone panels
            super.extractRenderState(g, mouseX, mouseY, partialTick);

            // Highlight gold border on Unclaimed button when pending rewards exist
            if (claimBtn != null && snapshot.pendingCount() > 0) {
                g.outline(
                        claimBtn.getX() - 1,
                        claimBtn.getY() - 1,
                        claimBtn.getWidth() + 2,
                        claimBtn.getHeight() + 2,
                        McUiPalette.CREATIVE_TAB_GOLD);
            }

            // Register hover tooltips for widgets (including disabled buttons!)
            registerButtonHoverTips();

            // Show top-most native Mojang purple hover tooltip
            for (int i = hoverTips.size() - 1; i >= 0; i--) {
                HoverTip tip = hoverTips.get(i);
                if (tip.contains(mouseX, mouseY) && tip.lines() != null && !tip.lines().isEmpty()) {
                    g.setComponentTooltipForNextFrame(font, tip.lines(), mouseX, mouseY);
                    break;
                }
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguGachaScreen render failed", t);
            }
        }
    }

    private void dispatchJuiceAudio() {
        if (juice.consumeReelTickSound()) {
            float progress = Math.min(1.0f, juice.reelScrollPos() / GachaJuiceEngine.TARGET_REEL_INDEX);
            playUiSound("minecraft:block.note_block.hat", 0.40f, 1.05f + progress * 0.55f);
        }
        if (juice.consumeFakeoutShatterSound()) {
            playUiSound("minecraft:block.amethyst_block.chime", 0.85f, 1.35f);
            playUiSound("minecraft:entity.experience_orb.pickup", 0.65f, 1.60f);
        }
        if (juice.consumeRevealSound()) {
            int rank = GachaSnapshot.tierRank(juice.showcaseTier());
            if (rank >= 5) {
                playUiSound("minecraft:ui.toast.challenge_complete", 0.80f, 1.05f);
            } else if (rank >= 3) {
                playUiSound("minecraft:entity.player.levelup", 0.70f, 1.25f);
            } else {
                playUiSound("minecraft:entity.experience_orb.pickup", 0.60f, 1.30f);
            }
        }
    }

    // ======================== Left Container: Ticket Shelf & Pity Dock ========================

    private void renderLeftDock(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        GachaSnapshot snap = snapshot;
        boolean compact = panelH < 244;
        int lx = leftX + 6;
        int lw = leftW - 12;
        int y = panelY + 6;

        // 1. Spruce wood header bar
        int headerH = compact ? 15 : 16;
        McGuiChrome.drawWoodHeaderBar(g, lx, y, lw, headerH, McUiPalette.traderAccent("magic"));
        g.text(font, "チケット棚", lx + 9, y + (headerH - 8) / 2, McUiPalette.WOOD_HEADER_TEXT, true);
        String totalStr = "計" + snap.totalTicketCount() + "枚";
        int totalW = font.width(totalStr);
        g.text(
                font,
                totalStr,
                lx + lw - 4 - totalW,
                y + (headerH - 8) / 2,
                McUiPalette.DARK_GOLD,
                true);
        y += headerH + 3;

        // 2. Emerald balance pill
        int balH = compact ? 14 : 15;
        // B-279 B-4 (GUX06): a failed balance fetch is shown as such instead of a misleading 0.
        String balanceText =
                snap.balanceOk()
                        ? GachaSnapshot.formatYen(snap.balanceMinor(), snap.scale())
                        : "残高取得失敗";
        McGuiChrome.drawBalancePillWithEmerald(g, font, lx, y, lw, balH, balanceText);
        y += balH + 3;

        // 3. 11-Rarity 2x6 compact ticket selector grid inside recessed #8B8B8B well
        int rowH = compact ? 14 : 16;
        int rowGap = 1;
        int wellH = 4 + 6 * rowH + 5 * rowGap;
        McGuiChrome.drawInsetWell(g, lx, y, lw, wellH, McUiPalette.WELL_BG);

        List<TicketStock> tickets = effectiveTickets(snap);
        String selRarity = activeSelectedRarity();
        int colGap = 2;
        int innerW = lw - 4;
        int colW = (innerW - colGap) / 2;
        int colWRight = innerW - colW - colGap;

        for (int idx = 0; idx < 12; idx++) {
            int col = idx % 2;
            int row = idx / 2;
            int cx = lx + 2 + (col == 0 ? 0 : colW + colGap);
            int cw = col == 0 ? colW : colWRight;
            int cy = y + 2 + row * (rowH + rowGap);
            boolean hovered = mouseX >= cx && mouseX < cx + cw && mouseY >= cy && mouseY < cy + rowH;

            if (idx < tickets.size()) {
                TicketStock t = tickets.get(idx);
                boolean selected = t.rarity().equalsIgnoreCase(selRarity);
                boolean hasStock = t.count() > 0;
                drawTicketPill(g, cx, cy, cw, rowH, t, selected, hasStock, hovered);
                final String targetRarity = t.rarity();
                clickBoxes.add(
                        new ClickBox(
                                cx,
                                cy,
                                cw,
                                rowH,
                                () -> requestRaritySelection(targetRarity)));
                hoverTips.add(new HoverTip(cx, cy, cw, rowH, buildTicketTooltip(t, selected)));
            } else {
                // 12th slot: quick-jump to highest held rarity
                String highest = snap.highestHeldRarity();
                boolean enabled = !highest.isEmpty();
                int bg =
                        enabled
                                ? (hovered ? McUiPalette.CARD_BG_HOVER : McUiPalette.PARCHMENT_BG)
                                : McUiPalette.DISABLED_BTN_BG;
                int outline = hovered && enabled ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.CARD_OUTLINE;
                g.fill(cx, cy, cx + cw, cy + rowH, bg);
                g.outline(cx, cy, cw, rowH, outline);
                g.fill(cx + 1, cy + 1, cx + 4, cy + rowH - 1, McUiPalette.CREATIVE_TAB_GOLD);
                String qLabel = enabled ? "★最高所持" : "所持なし";
                int tx = cx + 6;
                int ty = cy + Math.max(1, (rowH - 8) / 2);
                g.text(
                        font,
                        trim(qLabel, cw - 8),
                        tx,
                        ty,
                        enabled ? McUiPalette.TEXT_PRICE_GOLD : McUiPalette.TEXT_ON_DISABLED,
                        false);
                if (enabled) {
                    clickBoxes.add(
                            new ClickBox(
                                    cx,
                                    cy,
                                    cw,
                                    rowH,
                                    () -> requestRaritySelection(highest)));
                }
                hoverTips.add(
                        new HoverTip(
                                cx,
                                cy,
                                cw,
                                rowH,
                                List.of(
                                        Component.literal("最高レア所持チケットを選択").withStyle(ChatFormatting.GOLD),
                                        Component.literal(
                                                        enabled
                                                                ? "クリックで [" + highest + "] に切替"
                                                                : "所持中のチケットがありません")
                                                .withStyle(enabled ? ChatFormatting.YELLOW : ChatFormatting.GRAY))));
            }
        }
        y += wellH + 3;

        // 4. Divider + Pity Meter
        McGuiChrome.drawDividerHorizontal(g, lx, y, lw);
        y += 4;

        boolean isGokujo = "GOKUJO".equalsIgnoreCase(selRarity);
        int pityThreshold = Math.max(1, snap.pityThreshold());
        int pityCount = Math.max(0, snap.pityCount());
        boolean nearPity = !isGokujo && pityCount >= Math.max(1, pityThreshold - 15);
        float pityRatio = isGokujo ? 0f : Math.min(1.0f, pityCount / (float) pityThreshold);

        String pityLeft = isGokujo ? "天井: 対象外" : "天井 " + pityCount + " / " + pityThreshold;
        int pityInk = nearPity ? McUiPalette.TEXT_PRICE_GOLD : McUiPalette.TEXT_PRIMARY;
        g.text(font, trim(pityLeft, lw - 34), lx, y, pityInk, false);
        if (!isGokujo) {
            // Inclusive (B-248) servers: remaining clamps to >=1 and 1 means "next pull hits".
            // Legacy servers keep the previous 0-at-threshold display.
            int rem = snap.displayPityRemaining();
            boolean nextGuaranteed = snap.upsidePityInclusive() ? rem <= 1 : rem == 0;
            String remStr = nextGuaranteed ? "次確定!" : "残" + rem;
            int remW = font.width(remStr);
            g.text(
                    font,
                    remStr,
                    lx + lw - remW,
                    y,
                    nextGuaranteed ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_SECONDARY,
                    false);
        }
        y += 10;

        int barH = compact ? 7 : 8;
        int barFill =
                isGokujo
                        ? McUiPalette.DISABLED_BTN_BG
                        : (pityCount >= pityThreshold
                                ? McUiPalette.BAR_GOOD
                                : (nearPity ? PITY_GLOW_GOLD : McUiPalette.CREATIVE_TAB_GOLD));
        McGuiChrome.drawProgressBar(g, lx, y, lw, barH, pityRatio, barFill);
        hoverTips.add(
                new HoverTip(
                        lx,
                        y - 10,
                        lw,
                        barH + 10,
                        List.of(
                                Component.literal("天井カウンター（上振れ確定）").withStyle(ChatFormatting.GOLD),
                                Component.literal(
                                                isGokujo
                                                        ? "極上チケットは実物景品抽選のため天井対象外です"
                                                        : "現在 " + pityCount + " / " + pityThreshold + " 回 — 到達で上振れ帯確定！")
                                        .withStyle(ChatFormatting.GRAY))));
        y += barH + 3;

        // 5. Divider + Daily ticket shop summary aligned cleanly above 2x2 utility buttons
        int shopLblY = buy1Btn != null ? Math.max(y + 4, buy1Btn.getY() - 10) : y + 4;
        int div2Y = Math.max(y, Math.min(shopLblY - 4, y + (shopLblY - y - 4) / 2));
        McGuiChrome.drawDividerHorizontal(g, lx, div2Y, lw);
        String shopSummary =
                "チケ店 " + snap.dailyBought() + "/" + snap.dailyCap() + " ("
                        + GachaSnapshot.formatYen(snap.ticketCostMinor(), snap.scale()) + ")";
        g.text(font, trim(shopSummary, lw), lx, shopLblY, McUiPalette.TEXT_SECONDARY, false);

        // 6. Subtle bottom key hint below 2x2 utility buttons
        int hintY = panelY + panelH - 6 - (compact ? 9 : 10);
        String keyHint = "F9:動き軽減  SPACE:即表示";
        int hintW = font.width(keyHint);
        g.text(
                font,
                trim(keyHint, lw),
                lx + Math.max(0, (lw - hintW) / 2),
                hintY,
                McUiPalette.TEXT_TITLE,
                false);
    }

    private void drawTicketPill(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int h,
            TicketStock t,
            boolean selected,
            boolean hasStock,
            boolean hovered) {
        int bg;
        int outline;
        if (selected) {
            bg = SELECTED_PILL_BG;
            outline = McUiPalette.CREATIVE_TAB_GOLD;
        } else if (hasStock) {
            bg = hovered ? McUiPalette.CARD_BG_HOVER : McUiPalette.CARD_BG;
            outline = hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.CARD_OUTLINE;
        } else {
            bg = hovered ? McUiPalette.CREATIVE_TAB_HOVER : McUiPalette.DISABLED_BTN_BG;
            outline = hovered ? McUiPalette.CARD_OUTLINE : McUiPalette.DISABLED_BTN_OUTLINE;
        }
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
        if (selected || hasStock) {
            g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.CARD_BEVEL_LIGHT);
            g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.CARD_BEVEL_DARK);
        }
        g.outline(x, y, w, h, outline);

        // Left 3px rarity color ribbon
        int ribbonCol = hasStock || selected ? t.colorArgb() : blendArgb(t.colorArgb(), 0xFF666666, 0.50f);
        g.fill(x + 1, y + 1, x + 4, y + h - 1, ribbonCol);

        String countStr = t.count() > 99 ? "×99+" : "×" + t.count();
        int countW = font.width(countStr);
        int textY = y + Math.max(1, (h - 8) / 2);
        int countInk =
                selected
                        ? McUiPalette.TEXT_PRICE_GOLD
                        : (hasStock ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_ON_DISABLED);
        g.text(font, countStr, x + w - 2 - countW, textY, countInk, false);

        int maxLblW = Math.max(10, w - 7 - countW - 2);
        String shortLbl = GachaSnapshot.rarityShortLabelJa(t.rarity(), t.labelJa());
        int lblInk = selected || hasStock ? McUiPalette.TEXT_PRIMARY : McUiPalette.TEXT_ON_DISABLED;
        g.text(font, trim(shortLbl, maxLblW), x + 5, textY, lblInk, false);
    }

    // ======================== Right Container: Shrine Stage & Controls ========================

    private void renderRightPanel(
            GuiGraphicsExtractor g, int mouseX, int mouseY, boolean reduceMotion) {
        GachaSnapshot snap = snapshot;
        boolean compact = panelH < 244;
        int rx = rightX + 6;
        int rw = rightW - 12;
        int headerY = panelY + 6;
        int headerH = compact ? 15 : 16;

        // 1. Spruce wood header bar with gold dye ribbon + selected rarity badge + F9 badge
        McGuiChrome.drawWoodHeaderBar(g, rx, headerY, rw, headerH, McUiPalette.CREATIVE_TAB_GOLD);
        int titleY = headerY + (headerH - 8) / 2;
        String title = "ふぐガチャ神殿";
        int headerLimitX = skipBtn != null ? skipBtn.getX() - 4 : f9BadgeX - 4;
        if (backToMenuBtn != null
                && backToMenuBtn.getY() >= headerY
                && backToMenuBtn.getY() < headerY + headerH) {
            headerLimitX = Math.min(headerLimitX, backToMenuBtn.getX() - 4);
        }
        String shownTitle = trim(title, Math.max(16, headerLimitX - (rx + 9)));
        g.text(font, shownTitle, rx + 9, titleY, McUiPalette.WOOD_HEADER_TEXT, true);

        TicketStock sel = snap.selectedTicket();
        String selBadge =
                sel != null
                        ? sel.labelJa() + " ×" + sel.count()
                        : activeSelectedRarity() + " ×0";
        int badgeStartX = rx + 9 + font.width(shownTitle) + 6;
        int skipLeftX = headerLimitX;
        int badgeMaxW = Math.max(16, skipLeftX - badgeStartX);
        int badgeCol = sel != null ? brightenForDark(sel.colorArgb()) : McUiPalette.DARK_GOLD;
        g.text(font, trim(selBadge, badgeMaxW), badgeStartX, titleY, badgeCol, true);

        // Clickable F9 reduceMotion badge on wood header
        boolean f9Hover =
                mouseX >= f9BadgeX
                        && mouseX < f9BadgeX + f9BadgeW
                        && mouseY >= f9BadgeY
                        && mouseY < f9BadgeY + f9BadgeH;
        McGuiChrome.drawDarkCounter(g, f9BadgeX, f9BadgeY, f9BadgeW, f9BadgeH);
        if (f9Hover || reduceMotion) {
            g.outline(
                    f9BadgeX,
                    f9BadgeY,
                    f9BadgeW,
                    f9BadgeH,
                    reduceMotion ? McUiPalette.DARK_AQUA : McUiPalette.CREATIVE_TAB_GOLD);
        }
        String f9Lbl = reduceMotion ? "F9:軽減" : "F9:通常";
        int f9TxtW = font.width(f9Lbl);
        g.text(
                font,
                f9Lbl,
                f9BadgeX + Math.max(2, (f9BadgeW - f9TxtW) / 2),
                f9BadgeY + Math.max(1, (f9BadgeH - 8) / 2),
                reduceMotion ? McUiPalette.DARK_AQUA : McUiPalette.DARK_TEXT_MUTED,
                true);
        clickBoxes.add(
                new ClickBox(
                        f9BadgeX,
                        f9BadgeY,
                        f9BadgeW,
                        f9BadgeH,
                        () -> {
                            FovClientSettings.toggleReduceMotion();
                            playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                        }));
        hoverTips.add(
                new HoverTip(
                        f9BadgeX,
                        f9BadgeY,
                        f9BadgeW,
                        f9BadgeH,
                        List.of(
                                Component.literal(
                                                "動き軽減 (F9): " + (reduceMotion ? "ON（簡易演出）" : "OFF（フル演出）"))
                                        .withStyle(reduceMotion ? ChatFormatting.AQUA : ChatFormatting.GOLD),
                                Component.literal("クリックまたは F9 キーで切替").withStyle(ChatFormatting.GRAY))));

        // 2. Centerpiece Recessed Showcase Stage
        renderShowcaseStage(g, mouseX, mouseY, reduceMotion);

        // 3. When canReroll is false, render a quiet single-line hint in the hidden reroll band
        int rBottom = panelY + panelH - 6;
        int noticeH = 15;
        int noticeY = rBottom - noticeH;
        int rerollH = compact ? 14 : 16;
        int rerollY = noticeY - 3 - rerollH;
        boolean anyRerollVisible =
                snap.canReroll()
                        && (snap.rerollItemCostMinor() >= 0L
                                || snap.rerollEnchantCostMinor() >= 0L
                                || snap.rerollLevelCostMinor() >= 0L
                                || snap.rerollFullCostMinor() >= 0L);
        if (!anyRerollVisible) {
            String hint =
                    snap.inFlight()
                            ? "サーバーで抽選結果を確定中…"
                            : "単発ガチャ確定後に再抽選ボタンが表示されます";
            int hw = font.width(hint);
            g.text(
                    font,
                    trim(hint, rw),
                    rx + Math.max(0, (rw - hw) / 2),
                    rerollY + Math.max(1, (rerollH - 8) / 2),
                    McUiPalette.TEXT_TITLE,
                    false);
        }

        // 4. Bottom dark notice strip
        McGuiChrome.drawDarkCounter(g, rx, noticeY, rw, noticeH);
        String noticeMsg;
        int noticeCol;
        if (!localNoticeOverride.isEmpty()
                && System.currentTimeMillis() < localNoticeExpiresAtMs) {
            noticeMsg = localNoticeOverride;
            noticeCol = McUiPalette.DARK_YELLOW;
        } else if (!snap.notice().isEmpty()) {
            // B-279 B-2 (GUX04): the server notice is shown verbatim (trimmed to width below);
            // a failure notice is never replaced by a success-style "開封完了" summary just
            // because previous outcomes are still present.
            noticeMsg = snap.notice();
            noticeCol = McUiPalette.DARK_YELLOW;
        } else if (raritySelectionPending()) {
            noticeMsg = "券種を切替中… 少しお待ちください";
            noticeCol = McUiPalette.DARK_TEXT_MUTED;
        } else {
            noticeMsg =
                    juice.isAnimating()
                            ? "演出中… [SPACE]で即表示"
                            : "チケットを選んで開封しよう！";
            noticeCol = McUiPalette.DARK_TEXT_MUTED;
        }
        g.text(
                font,
                trim(noticeMsg, rw - 8),
                rx + 4,
                noticeY + Math.max(1, (noticeH - 8) / 2),
                noticeCol,
                true);
    }

    // ======================== Centerpiece Recessed Showcase Stage ========================

    private void renderShowcaseStage(
            GuiGraphicsExtractor g, int mouseX, int mouseY, boolean reduceMotion) {
        McGuiChrome.drawStageWell(g, stageX, stageY, stageW, stageH);

        // Subtle gilded shrine trim lines & corner studs (warm oak gold, non-neon)
        g.fill(stageX + 4, stageY + 2, stageX + stageW - 4, stageY + 3, GILDED_TRIM);
        g.fill(stageX + 4, stageY + stageH - 3, stageX + stageW - 4, stageY + stageH - 2, GILDED_TRIM);
        g.fill(stageX + 3, stageY + 2, stageX + 5, stageY + 4, McUiPalette.CREATIVE_TAB_GOLD);
        g.fill(stageX + stageW - 5, stageY + 2, stageX + stageW - 3, stageY + 4, McUiPalette.CREATIVE_TAB_GOLD);
        g.fill(stageX + 3, stageY + stageH - 4, stageX + 5, stageY + stageH - 2, McUiPalette.CREATIVE_TAB_GOLD);
        g.fill(
                stageX + stageW - 5,
                stageY + stageH - 4,
                stageX + stageW - 3,
                stageY + stageH - 2,
                McUiPalette.CREATIVE_TAB_GOLD);

        int sx = Math.round(juice.shakeX(reduceMotion));
        int sy = Math.round(juice.shakeY(reduceMotion));

        g.enableScissor(stageX + 1, stageY + 1, stageX + stageW - 1, stageY + stageH - 1);
        try {
            if (activeTab == StageTab.HISTORY_CODEX
                    && snapshot != null
                    && snapshot.historyPresent()) {
                // Fix-4 P2-4: the stage-well floor shadow (drawn for the idle pedestal) crosses
                // the footer pager top on this tab and reads as a stray floating dark band.
                // Repaint exactly that rect with the stage gradient before drawing rows/footer.
                eraseStageFloorShadow(g);
                renderStageHistoryCodex(g, mouseX, mouseY);
                return;
            }
            if (activeTab == StageTab.DROP_PITY
                    && snapshot != null
                    && snapshot.dropPitiesPresent()) {
                renderStageDropPity(g);
                return;
            }

            // Render stage-local 2D particles & gentle tier flash BEHIND cards/text so labels are never occluded
            if (!reduceMotion) {
                float fa = juice.flashAlpha();
                if (fa > 0.01f) {
                    int alpha = Math.min(52, Math.round(fa * 110f));
                    g.fill(
                            stageX + 1,
                            stageY + 1,
                            stageX + stageW - 1,
                            stageY + stageH - 1,
                            withAlpha(juice.flashColorArgb(), alpha));
                }
                renderStageParticles(g, sx, sy);
            }

            Phase phase = juice.phase();
            switch (phase) {
                case IDLE -> renderStageIdle(g, sx, sy);
                case SPINNING, FAKEOUT_HOLD -> renderStageReel(g, sx, sy, reduceMotion);
                case REVEAL -> {
                    if (juice.isMultiReveal()) {
                        renderStageMultiReveal(g, sx, sy, mouseX, mouseY);
                    } else {
                        renderStageSingleReveal(g, sx, sy, mouseX, mouseY);
                    }
                }
            }
        } finally {
            g.disableScissor();
        }
    }

    private static final String[] DROP_PITY_SOURCE_IDS = {
        "CHEST", "SILK", "FISHING", "CRAZY_MOB", "SLOT"
    };
    private static final String[] DROP_PITY_SOURCE_LABELS = {
        "宝箱開封", "シルク採掘", "釣り・投網", "イカれ討伐", "スロットおまけ"
    };
    private static final int[] DROP_PITY_DEFAULT_THRESHOLDS = {10, 10, 50, 10, 35};

    private void renderStageDropPity(GuiGraphicsExtractor g) {
        if (layout == null) {
            computeLayout();
        }
        GachaSnapshot snap = snapshot;
        if (!snap.dropPityEnabled()) {
            drawCenteredText(
                    g,
                    trim("現在、入手天井機能は無効化されています", stageW - 16),
                    stageX + stageW / 2,
                    stageY + stageH / 2 - 4,
                    McUiPalette.DARK_YELLOW,
                    true);
            return;
        }
        for (int i = 0; i < DROP_PITY_SOURCE_IDS.length; i++) {
            Rect row = GachaLayoutMath.dropPityRowRect(layout, i);
            GachaSnapshot.DropPity pity = snap.dropPityFor(DROP_PITY_SOURCE_IDS[i]);
            int miss = pity != null ? pity.missStreak() : 0;
            boolean pityOff = pity != null && pity.threshold() <= 0;
            int threshold =
                    pity != null && pity.threshold() > 0
                            ? pity.threshold()
                            : DROP_PITY_DEFAULT_THRESHOLDS[i];
            String valueStr = pity != null ? pity.progressLabel() : miss + "/" + threshold;
            int valueW = font.width(valueStr);
            int remaining = threshold - miss;
            int valueCol =
                    pityOff
                            ? McUiPalette.DARK_TEXT_MUTED
                            : (remaining <= 1
                                    ? McUiPalette.DARK_GREEN
                                    : McUiPalette.DARK_TEXT_PRIMARY);
            g.text(
                    font,
                    trim(DROP_PITY_SOURCE_LABELS[i], Math.max(10, row.w() - valueW - 6)),
                    row.x(),
                    row.y(),
                    McUiPalette.DARK_TEXT_PRIMARY,
                    true);
            g.text(font, valueStr, row.x() + row.w() - valueW, row.y(), valueCol, true);
            float ratio =
                    pityOff
                            ? 0.0f
                            : (threshold > 0 ? Math.min(1.0f, miss / (float) threshold) : 0.0f);
            int barCol =
                    pityOff
                            ? McUiPalette.DARK_TEXT_MUTED
                            : (remaining <= 1 ? McUiPalette.BAR_GOOD : McUiPalette.CREATIVE_TAB_GOLD);
            McGuiChrome.drawProgressBar(g, row.x(), row.y() + 10, row.w(), 6, ratio, barCol);
        }
        Rect note = GachaLayoutMath.dropPityNoteRect(layout);
        g.text(
                font,
                trim("※ 釣り天井は運により 12〜50 回で変動します", note.w()),
                note.x(),
                note.y() + 1,
                McUiPalette.DARK_TEXT_MUTED,
                true);
    }

    // ======================== B-279 History / Codex Stage (3rd tab) ========================

    // C-08: page size is shared with FuguGachaLayoutTest via GachaLayoutMath.
    private static final int HISTORY_PAGE_SIZE = GachaLayoutMath.HISTORY_CODEX_PAGE_SIZE;
    private static final DateTimeFormatter HISTORY_DATETIME_FMT =
            DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm").withZone(ZoneId.systemDefault());

    /** One collected-unique prize aggregated from the newest-30 history window. */
    private record CollectedPrize(String label, String rarity, int count) {}

    /**
     * One codex display row: left label variants (full / compact / bare, picked per measured
     * width at render) + right-aligned value + left rarity ribbon color + hover tooltip lines.
     * Non-rarity rows carry the same string in all three left slots.
     */
    private record CodexDisplayRow(
            String left,
            String leftCompact,
            String leftBare,
            String right,
            int rightColorArgb,
            int ribbonArgb,
            List<Component> tooltip) {}

    private static CodexDisplayRow codexRow(
            String left, String right, int rightColorArgb, int ribbonArgb, List<Component> tooltip) {
        return new CodexDisplayRow(left, left, left, right, rightColorArgb, ribbonArgb, tooltip);
    }

    /**
     * Repaints the stage-well floor-shadow rect ({@link GachaLayoutMath#stageFloorShadowRect})
     * with the same vertical stage gradient, removing the stray dark band above the footer
     * pager on the history/codex tab (Fix-4 P2-4). Other stages keep the pedestal shadow.
     */
    private void eraseStageFloorShadow(GuiGraphicsExtractor g) {
        Rect shadow = GachaLayoutMath.stageFloorShadowRect(stageX, stageY, stageW, stageH);
        if (shadow.w() <= 0 || shadow.h() <= 0) {
            return;
        }
        int topColor = stageGradientColorAt(shadow.y());
        int bottomColor = stageGradientColorAt(shadow.bottom() - 1);
        g.fillGradient(shadow.x(), shadow.y(), shadow.right(), shadow.bottom(), topColor, bottomColor);
    }

    private int stageGradientColorAt(int y) {
        float t = stageH <= 0 ? 0f : (y - stageY) / (float) stageH;
        return blendArgb(McUiPalette.STAGE_BG_TOP, McUiPalette.STAGE_BG_BOTTOM, t);
    }

    /**
     * History/codex stage: header (title + 履歴/図鑑 toggle boxes), paged rows (10 per page),
     * and a footer pager. This screen has no scroll implementation, so paging uses the stone
     * small-button boxes below; geometry mirrors {@code FuguGachaLayoutTest} pager assertions.
     */
    private void renderStageHistoryCodex(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        GachaSnapshot snap = snapshot;
        if (snap == null) {
            return;
        }
        List<CollectedPrize> collected = collectUniquePrizes(snap.history());
        // C-01: the title / collection total follows the server codex definition (retained
        // history of at most 300 pulls), while the list below is only the newest-30 window.
        int codexCollectedTotal = PureRules.codexCollectedTotal(snap.codex());
        List<CodexDisplayRow> codexRows =
                codexPageSelected ? buildCodexRows(snap, collected) : List.of();
        int totalRows = codexPageSelected ? codexRows.size() : snap.history().size();
        int pages = pageCount(totalRows, HISTORY_PAGE_SIZE);
        if (codexPageSelected) {
            codexPage = GachaLayoutMath.clamp(codexPage, 0, pages - 1);
        } else {
            historyPage = GachaLayoutMath.clamp(historyPage, 0, pages - 1);
        }
        int page = codexPageSelected ? codexPage : historyPage;
        // C-08: stride / rows-top / footer-Y are shared with the layout test via GachaLayoutMath.
        int stride = GachaLayoutMath.historyCodexStride(stageH);
        int rowsY = GachaLayoutMath.historyCodexRowsY(stageY);
        int footerY = GachaLayoutMath.historyCodexFooterY(stageY, stageH);

        // Header: title left, 履歴/図鑑 toggle boxes right (inside the stage well).
        int headerY = stageY + 4;
        int toggleW = 36;
        int toggleH = 12;
        int codexToggleX = stageX + stageW - 6 - toggleW;
        int historyToggleX = codexToggleX - 2 - toggleW;
        boolean historyToggleHovered =
                mouseX >= historyToggleX
                        && mouseX < historyToggleX + toggleW
                        && mouseY >= headerY
                        && mouseY < headerY + toggleH;
        boolean codexToggleHovered =
                mouseX >= codexToggleX
                        && mouseX < codexToggleX + toggleW
                        && mouseY >= headerY
                        && mouseY < headerY + toggleH;
        drawStageSmallButton(
                g, historyToggleX, headerY, toggleW, toggleH, "履歴",
                !codexPageSelected, true, historyToggleHovered);
        drawStageSmallButton(
                g, codexToggleX, headerY, toggleW, toggleH, "図鑑",
                codexPageSelected, true, codexToggleHovered);
        clickBoxes.add(
                new ClickBox(
                        historyToggleX,
                        headerY,
                        toggleW,
                        toggleH,
                        () -> {
                            if (codexPageSelected) {
                                codexPageSelected = false;
                                playUiSound("minecraft:ui.button.click", 0.45f, 1.30f);
                            }
                        }));
        clickBoxes.add(
                new ClickBox(
                        codexToggleX,
                        headerY,
                        toggleW,
                        toggleH,
                        () -> {
                            if (!codexPageSelected) {
                                codexPageSelected = true;
                                playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                            }
                        }));
        String title =
                codexPageSelected
                        ? "景品図鑑（収集 " + codexCollectedTotal + "種）"
                        : "抽選履歴（直近 " + snap.history().size() + "件）";
        int titleMaxW = Math.max(16, historyToggleX - (stageX + 6) - 6);
        g.text(
                font,
                trim(title, titleMaxW),
                stageX + 6,
                headerY + 2,
                McUiPalette.DARK_GOLD,
                true);

        if (codexPageSelected) {
            renderCodexPage(g, codexRows, page, rowsY, stride);
        } else {
            renderHistoryPage(g, snap, page, rowsY, stride);
        }

        // Footer pager: prev / 「N / M頁」 / next (button paging; this screen has no scroll).
        int pagerW = 42;
        int pagerH = GachaLayoutMath.HISTORY_CODEX_FOOTER_H;
        int prevX = stageX + 6;
        int nextX = stageX + stageW - 6 - pagerW;
        boolean canPrev = page > 0;
        boolean canNext = page < pages - 1;
        boolean prevHovered =
                canPrev
                        && mouseX >= prevX
                        && mouseX < prevX + pagerW
                        && mouseY >= footerY
                        && mouseY < footerY + pagerH;
        boolean nextHovered =
                canNext
                        && mouseX >= nextX
                        && mouseX < nextX + pagerW
                        && mouseY >= footerY
                        && mouseY < footerY + pagerH;
        drawStageSmallButton(g, prevX, footerY, pagerW, pagerH, "< 前", false, canPrev, prevHovered);
        drawStageSmallButton(g, nextX, footerY, pagerW, pagerH, "次 >", false, canNext, nextHovered);
        if (canPrev) {
            clickBoxes.add(
                    new ClickBox(
                            prevX,
                            footerY,
                            pagerW,
                            pagerH,
                            () -> {
                                if (stepActivePage(-1)) {
                                    playUiSound("minecraft:ui.button.click", 0.45f, 1.25f);
                                }
                            }));
        }
        if (canNext) {
            clickBoxes.add(
                    new ClickBox(
                            nextX,
                            footerY,
                            pagerW,
                            pagerH,
                            () -> {
                                if (stepActivePage(1)) {
                                    playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                                }
                            }));
        }
        String pageLabel = (codexPageSelected ? "図鑑 " : "履歴 ") + (page + 1) + " / " + pages + "頁";
        int labelMaxW = Math.max(16, nextX - (prevX + pagerW) - 8);
        drawCenteredText(
                g,
                trim(pageLabel, labelMaxW),
                (prevX + pagerW + nextX) / 2,
                footerY + 2,
                McUiPalette.DARK_TEXT_MUTED,
                true);
    }

    private void renderHistoryPage(
            GuiGraphicsExtractor g, GachaSnapshot snap, int page, int rowsY, int stride) {
        List<HistoryEntry> history = snap.history();
        int innerX = stageX + 6;
        int innerW = stageW - 12;
        if (history.isEmpty()) {
            drawCenteredText(
                    g,
                    "まだ抽選履歴がありません",
                    stageX + stageW / 2,
                    rowsY + 20,
                    McUiPalette.DARK_TEXT_MUTED,
                    true);
            return;
        }
        int from = page * HISTORY_PAGE_SIZE;
        int to = Math.min(history.size(), from + HISTORY_PAGE_SIZE);
        for (int i = from; i < to; i++) {
            HistoryEntry entry = history.get(i);
            int rowY = rowsY + (i - from) * stride;
            // Fix-4 P1-1: fixed columns — [tier ribbon][source badge][center][date at right edge].
            // The badge and date are drawn in full on every row; only the center segment shrinks
            // (see PureRules.fitHistoryCenterText), and the full row stays in the hover tooltip.
            g.fill(
                    innerX,
                    rowY + 1,
                    innerX + GachaLayoutMath.HISTORY_ROW_RIBBON_W,
                    rowY + stride - 1,
                    GachaSnapshot.tierColorArgb(entry.tier()));
            String badgeText = "[" + PureRules.sourceBadgeJa(entry.source()) + "]";
            int badgeX = innerX + GachaLayoutMath.historyRowBadgeXOffset();
            g.text(font, badgeText, badgeX, rowY, McUiPalette.DARK_GOLD, true);
            String dateText = PureRules.historyDateText(entry.createdMs());
            int dateW = font.width(dateText);
            int centerMaxW =
                    GachaLayoutMath.historyCenterMaxWidth(innerW, font.width(badgeText), dateW);
            String centerText =
                    PureRules.historyCenterText(entry, centerMaxW, s -> font.width(s));
            int centerX = badgeX + font.width(badgeText) + GachaLayoutMath.HISTORY_ROW_CENTER_GAP;
            g.text(font, centerText, centerX, rowY, McUiPalette.DARK_TEXT_PRIMARY, true);
            g.text(
                    font,
                    dateText,
                    innerX + innerW - dateW,
                    rowY,
                    McUiPalette.DARK_TEXT_MUTED,
                    true);
            hoverTips.add(new HoverTip(innerX, rowY, innerW, stride, buildHistoryTooltip(entry)));
        }
    }

    private void renderCodexPage(
            GuiGraphicsExtractor g, List<CodexDisplayRow> rows, int page, int rowsY, int stride) {
        int innerX = stageX + 6;
        int innerW = stageW - 12;
        if (rows.isEmpty()) {
            drawCenteredText(
                    g,
                    "図鑑データがありません",
                    stageX + stageW / 2,
                    rowsY + 20,
                    McUiPalette.DARK_TEXT_MUTED,
                    true);
            return;
        }
        int from = page * HISTORY_PAGE_SIZE;
        int to = Math.min(rows.size(), from + HISTORY_PAGE_SIZE);
        for (int i = from; i < to; i++) {
            CodexDisplayRow row = rows.get(i);
            int rowY = rowsY + (i - from) * stride;
            // Fix-4 P1-2/P3-6: left rarity ribbon + per-row variant pick so every numeric band
            // fits the left budget next to the compressed right column (trim is only a last
            // resort for custom over-long server labels; the full text stays in the tooltip).
            if (row.ribbonArgb() != 0) {
                g.fill(
                        innerX,
                        rowY + 1,
                        innerX + GachaLayoutMath.CODEX_ROW_RIBBON_W,
                        rowY + stride - 1,
                        row.ribbonArgb());
            }
            int rightTextW = row.right().isEmpty() ? 0 : font.width(row.right());
            int leftBudget = GachaLayoutMath.codexLeftMaxWidth(innerW, rightTextW);
            String leftText =
                    PureRules.pickCodexLeftLabel(
                            row.left(),
                            row.leftCompact(),
                            row.leftBare(),
                            leftBudget,
                            s -> font.width(s));
            g.text(
                    font,
                    trim(leftText, Math.max(12, leftBudget)),
                    innerX + GachaLayoutMath.CODEX_ROW_TEXT_OFFSET,
                    rowY,
                    McUiPalette.DARK_TEXT_PRIMARY,
                    true);
            int rightW = rightTextW == 0 ? 0 : rightTextW + GachaLayoutMath.CODEX_ROW_RIGHT_GAP;
            if (rightW > 0) {
                int rwText = font.width(row.right());
                g.text(
                        font,
                        row.right(),
                        innerX + innerW - rwText,
                        rowY,
                        row.rightColorArgb(),
                        true);
            }
            if (row.tooltip() != null && !row.tooltip().isEmpty()) {
                hoverTips.add(new HoverTip(innerX, rowY, innerW, stride, row.tooltip()));
            }
        }
    }

    private static List<CodexDisplayRow> buildCodexRows(
            GachaSnapshot snap, List<CollectedPrize> collected) {
        List<CodexDisplayRow> rows = new ArrayList<>();
        // Rarity band rows (server order), then gokujo won-mark rows, then collected uniques.
        // Fix-4 P1-2: short rarity label + 主/上 short band variants + compressed "N回" right
        // column, so all 11 bands fit at 360px (full wording stays in the hover tooltip).
        for (CodexEntry c : snap.codex()) {
            if (!c.gokujoPrizeId().isEmpty()) {
                continue;
            }
            PureRules.CodexLeftVariants variants = PureRules.codexRarityLeftVariants(c);
            rows.add(
                    new CodexDisplayRow(
                            variants.full(),
                            variants.compact(),
                            variants.bare(),
                            PureRules.codexOwnedRightLabel(c.ownedCount()),
                            c.ownedCount() > 0
                                    ? McUiPalette.DARK_GREEN
                                    : McUiPalette.DARK_TEXT_MUTED,
                            brightenForDark(PureRules.rarityColorArgb(c.rarity())),
                            codexRarityTooltip(c)));
        }
        for (CodexEntry c : snap.codex()) {
            if (c.gokujoPrizeId().isEmpty()) {
                continue;
            }
            rows.add(
                    codexRow(
                            (c.won() ? "★ " : "") + c.labelJa(),
                            c.won() ? "当選済み" : "未当選",
                            c.won() ? McUiPalette.DARK_GOLD : McUiPalette.DARK_TEXT_MUTED,
                            brightenForDark(PureRules.rarityColorArgb(c.rarity())),
                            gokujoCodexTooltip(c)));
        }
        // C-01: summary total = server codex definition (ownedCount over the retained history
        // of at most 300 pulls + won gokujo prize rows); the list below is scoped to the
        // newest-30 history window and labelled as such so the two counts are not conflated.
        int collectedTotal = PureRules.codexCollectedTotal(snap.codex());
        rows.add(
                codexRow(
                        "収集済みユニーク景品",
                        collectedTotal + "種",
                        McUiPalette.DARK_GOLD,
                        McUiPalette.CREATIVE_TAB_GOLD,
                        List.of(
                                Component.literal("サーバーの図鑑集計（保持最大300件）による収集数です")
                                        .withStyle(ChatFormatting.GRAY),
                                Component.literal("極上景品の当選済み種数を含みます")
                                        .withStyle(ChatFormatting.GRAY),
                                Component.literal("下の一覧は直近30件のみ表示します")
                                        .withStyle(ChatFormatting.GRAY),
                                Component.literal(PureRules.REFERENCE_DISPLAY_NOTE_JA)
                                        .withStyle(ChatFormatting.GRAY))));
        rows.add(
                codexRow(
                        "直近30件から抽出した収集景品",
                        collected.size() + "種",
                        McUiPalette.DARK_TEXT_MUTED,
                        McUiPalette.CREATIVE_TAB_GOLD,
                        List.of(
                                Component.literal("直近30件の抽選履歴から抽出した収集景品です")
                                        .withStyle(ChatFormatting.GRAY),
                                Component.literal("上の収集数は保持最大300件のサーバー集計です")
                                        .withStyle(ChatFormatting.GRAY),
                                Component.literal(PureRules.REFERENCE_DISPLAY_NOTE_JA)
                                        .withStyle(ChatFormatting.GRAY))));
        for (CollectedPrize p : collected) {
            rows.add(
                    codexRow(
                            "・" + p.label(),
                            p.count() + "回",
                            McUiPalette.DARK_TEXT_PRIMARY,
                            brightenForDark(PureRules.rarityColorArgb(p.rarity())),
                            List.of(
                                    Component.literal(p.label())
                                            .withStyle(ChatFormatting.GOLD),
                                    Component.literal(
                                                    "券種: "
                                                            + GachaSnapshot.rarityShortLabelJa(
                                                                    p.rarity(), p.rarity()))
                                            .withStyle(ChatFormatting.GRAY),
                                    Component.literal("直近30件中 " + p.count() + " 回入手")
                                            .withStyle(ChatFormatting.GRAY),
                                    Component.literal(PureRules.REFERENCE_DISPLAY_NOTE_JA)
                                            .withStyle(ChatFormatting.GRAY))));
        }
        return rows;
    }

    private static List<Component> codexRarityTooltip(CodexEntry c) {
        List<Component> lines = new ArrayList<>();
        lines.add(
                Component.literal(c.labelJa())
                        .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        if (c.mainMax() > 0 || c.upsideMax() > 0) {
            lines.add(
                    Component.literal(
                                    "主帯 "
                                            + PureRules.codexBandRangeJa(c.mainMin(), c.mainMax())
                                            + " / 上振れ "
                                            + PureRules.codexBandRangeJa(c.upsideMin(), c.upsideMax()))
                            .withStyle(ChatFormatting.AQUA));
        }
        lines.add(
                Component.literal("当選数: " + c.ownedCount() + " 件")
                        .withStyle(c.ownedCount() > 0 ? ChatFormatting.GREEN : ChatFormatting.GRAY));
        lines.add(
                Component.literal(PureRules.REFERENCE_DISPLAY_NOTE_JA)
                        .withStyle(ChatFormatting.GRAY));
        return lines;
    }

    private static List<Component> gokujoCodexTooltip(CodexEntry c) {
        List<Component> lines = new ArrayList<>();
        lines.add(
                Component.literal(c.labelJa())
                        .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        lines.add(
                Component.literal(c.won() ? "★ 当選済みです" : "まだ当選していません")
                        .withStyle(c.won() ? ChatFormatting.GREEN : ChatFormatting.GRAY));
        lines.add(
                Component.literal(PureRules.REFERENCE_DISPLAY_NOTE_JA)
                        .withStyle(ChatFormatting.GRAY));
        return lines;
    }

    /** Unique prizes (item name x enchant name) aggregated from the history window, newest first. */
    private static List<CollectedPrize> collectUniquePrizes(List<HistoryEntry> history) {
        Map<String, CollectedPrize> byKey = new LinkedHashMap<>();
        if (history == null) {
            return List.of();
        }
        for (HistoryEntry e : history) {
            String name =
                    !e.gokujoPrizeName().isEmpty() ? e.gokujoPrizeName() : e.itemNameJa();
            String key = name + "\n" + e.enchantNameJa();
            CollectedPrize prev = byKey.get(key);
            // Fix-4 P1-2: shortened enchant in the unique list label (full name in tooltip via key).
            String label = PureRules.collectedPrizeLabel(name, e.enchantNameJa());
            if (prev == null) {
                byKey.put(key, new CollectedPrize(label, e.rarity(), 1));
            } else {
                byKey.put(key, new CollectedPrize(prev.label(), prev.rarity(), prev.count() + 1));
            }
        }
        return new ArrayList<>(byKey.values());
    }

    private static List<Component> buildHistoryTooltip(HistoryEntry e) {
        List<Component> lines = new ArrayList<>();
        String name = !e.gokujoPrizeName().isEmpty() ? e.gokujoPrizeName() : e.itemNameJa();
        lines.add(
                Component.literal(name).withStyle(tierChatColor(e.tier()), ChatFormatting.BOLD));
        lines.add(
                Component.literal(
                                "券種: "
                                        + GachaSnapshot.rarityShortLabelJa(e.rarity(), e.rarity())
                                        + " / ランク: ["
                                        + e.tier()
                                        + "] "
                                        + GachaSnapshot.tierLabelJa(e.tier()))
                        .withStyle(tierChatColor(e.tier())));
        if (e.enchantLevel() > 0 && !e.enchantNameJa().isEmpty()) {
            lines.add(
                    Component.literal(
                                    "エンチャント: " + e.enchantNameJa() + " Lv." + e.enchantLevel())
                            .withStyle(ChatFormatting.AQUA));
        }
        if (!e.gokujoPrizeName().isEmpty()) {
            lines.add(
                    Component.literal("★ 極上当選: " + e.gokujoPrizeName())
                            .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        }
        lines.add(
                Component.literal("入手元: " + sourceLabelJa(e.source()))
                        .withStyle(ChatFormatting.GRAY));
        lines.add(
                Component.literal(
                                "日時: "
                                        + HISTORY_DATETIME_FMT.format(
                                                Instant.ofEpochMilli(e.createdMs())))
                        .withStyle(ChatFormatting.GRAY));
        if (e.upside()) {
            lines.add(Component.literal("✦ 上振れ").withStyle(ChatFormatting.GOLD));
        }
        if (e.pity()) {
            lines.add(Component.literal("✦ 天井発動（上振れ確定）").withStyle(ChatFormatting.GOLD));
        }
        if (e.freeSpin()) {
            lines.add(Component.literal("✦ 無料スピン").withStyle(ChatFormatting.GREEN));
        }
        lines.add(
                Component.literal(PureRules.REFERENCE_DISPLAY_NOTE_JA)
                        .withStyle(ChatFormatting.GRAY));
        return lines;
    }

    private static String sourceLabelJa(String source) {
        if (source == null || source.isBlank()) {
            return "不明";
        }
        return switch (source.trim().toUpperCase(Locale.ROOT)) {
            case "COIN" -> "コイン抽選";
            case "TICKET" -> "チケット開封";
            case "MULTI" -> "まとめて開封";
            case "FREE" -> "無料スピン";
            case "REROLL" -> "再抽選";
            case "GOKUJO" -> "極上抽選";
            default -> source;
        };
    }

    private static int pageCount(int total, int pageSize) {
        return Math.max(1, (Math.max(0, total) + pageSize - 1) / pageSize);
    }

    private boolean stepActivePage(int delta) {
        return codexPageSelected ? stepCodexPage(delta) : stepHistoryPage(delta);
    }

    private boolean stepHistoryPage(int delta) {
        if (snapshot == null) {
            return false;
        }
        int pages = pageCount(snapshot.history().size(), HISTORY_PAGE_SIZE);
        int next = GachaLayoutMath.clamp(historyPage + delta, 0, pages - 1);
        if (next == historyPage) {
            return false;
        }
        historyPage = next;
        return true;
    }

    private boolean stepCodexPage(int delta) {
        if (snapshot == null) {
            return false;
        }
        int total = buildCodexRows(snapshot, collectUniquePrizes(snapshot.history())).size();
        int pages = pageCount(total, HISTORY_PAGE_SIZE);
        int next = GachaLayoutMath.clamp(codexPage + delta, 0, pages - 1);
        if (next == codexPage) {
            return false;
        }
        codexPage = next;
        return true;
    }

    /** Small light-stone button drawn inside the dark stage well (pager / sub-page toggle). */
    private void drawStageSmallButton(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int h,
            String label,
            boolean selected,
            boolean enabled,
            boolean hovered) {
        int bg;
        if (!enabled) {
            bg = McUiPalette.DISABLED_BTN_BG;
        } else if (selected) {
            bg = SELECTED_PILL_BG;
        } else {
            bg = hovered ? McUiPalette.CARD_BG_HOVER : McUiPalette.CARD_BG;
        }
        int outline;
        if (selected) {
            outline = McUiPalette.CREATIVE_TAB_GOLD;
        } else if (!enabled) {
            outline = McUiPalette.DISABLED_BTN_OUTLINE;
        } else {
            outline = hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.CARD_OUTLINE;
        }
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
        if (selected || enabled) {
            g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.CARD_BEVEL_LIGHT);
            g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.CARD_BEVEL_DARK);
        }
        g.outline(x, y, w, h, outline);
        int ink =
                !enabled
                        ? McUiPalette.TEXT_ON_DISABLED
                        : (selected ? McUiPalette.TEXT_PRICE_GOLD : McUiPalette.TEXT_PRIMARY);
        int tw = font.width(label);
        g.text(font, label, x + Math.max(1, (w - tw) / 2), y + Math.max(1, (h - 8) / 2), ink, false);
    }

    private void renderStageIdle(GuiGraphicsExtractor g, int sx, int sy) {
        GachaSnapshot snap = snapshot;
        String selRarity = activeSelectedRarity();
        TicketStock sel = snap.selectedTicket();
        String selName = sel != null ? sel.labelJa() : selRarity;
        int held = sel != null ? sel.count() : 0;
        int selAccent = sel != null ? brightenForDark(sel.colorArgb()) : McUiPalette.DARK_GOLD;

        if (layout == null) {
            computeLayout();
        }
        int cx = stageX + stageW / 2 + sx;
        Rect itemRect = GachaLayoutMath.idleItemRect(layout, sx, sy);
        int topY = GachaLayoutMath.idleTopY(layout, sy);

        // Selected rarity header pill on dark shrine backdrop
        String pillText = "✦ " + selName + "チケット  所持 ×" + held + " ✦";
        drawCenteredText(g, trim(pillText, stageW - 16), cx, topY, selAccent, true);

        // Subtle warm lantern glow behind pedestal (non-neon, layer B inside the scissor)
        int glowCx = itemRect.x() + itemRect.w() / 2;
        int glowCy = itemRect.y() + itemRect.h() / 2;
        g.fill(glowCx - 34, glowCy - 18, glowCx + 34, glowCy + 16, McUiPalette.STALL_LANTERN_GLOW_OUTER);
        g.fill(glowCx - 22, glowCy - 13, glowCx + 22, glowCy + 12, McUiPalette.STALL_LANTERN_GLOW_INNER);

        // Gilded shrine pedestal (bottom 6px of the 60x34 item rect)
        int plinthY = itemRect.bottom() - 6;
        g.fill(itemRect.x(), plinthY, itemRect.right(), plinthY + 6, 0xFF3E352B);
        g.fill(itemRect.x(), plinthY, itemRect.right(), plinthY + 1, McUiPalette.CREATIVE_TAB_GOLD);
        g.outline(itemRect.x(), plinthY, 60, 6, McUiPalette.WOOD_BORDER_DARK);

        // 2.0x scaled selected ticket / relic icon, kept inside the item rect while bobbing
        ItemStack pedestalIcon = ticketPedestalIcon(selRarity);
        int bob = FovClientSettings.reduceMotion() ? 0 : (int) Math.round(Math.sin(idlePulseSec * 2.6));
        drawScaledItem(g, pedestalIcon, itemRect.x() + 14, itemRect.y() + 1 + bob, 2.0f);

        // Lectern parchment info box (dark ink, shadow=false!), height reaches the safe bottom
        Rect boxRect = GachaLayoutMath.idleInfoBoxRect(layout, sx, sy);
        int boxX = boxRect.x();
        int boxW = boxRect.w();
        int boxY = boxRect.y();
        int boxH = boxRect.h();
        McGuiChrome.drawParchmentSpeechBox(g, boxX, boxY, boxW, boxH, 0, snap.inFlight(), false);

        int lineX = boxX + 8;
        int maxLineW = boxW - 16;
        int stepY = boxH >= 74 ? 14 : 12;
        int ly = boxY + (boxH >= 74 ? 8 : 6);

        String l1 = "選択中: " + selName + "（所持 " + held + "枚）";
        g.text(font, trim(l1, maxLineW), lineX, ly, McUiPalette.PARCHMENT_TEXT, false);
        ly += stepY;

        String l2 = "排出目安: " + bandHintJa(selRarity);
        g.text(font, trim(l2, maxLineW), lineX, ly, McUiPalette.TEXT_SECONDARY, false);
        ly += stepY;

        // B-279 B-7 (EC87) / Fix-5: coin pulls are always COMMON; the selected ticket's pity
        // stays on the ticket shelf / pity meter, not on this price line. The price is the
        // server-confirmed pullCostMinor; while it is unknown, show 価格不明 (no fallback).
        String l3 =
                PureRules.coinPriceKnown(snap)
                        ? "コイン1回: "
                                + GachaSnapshot.formatYen(snap.pullCostMinor(), snap.scale())
                                + "（コモン）"
                        : "コイン1回: 価格不明（コモン）";
        g.text(font, trim(l3, maxLineW), lineX, ly, McUiPalette.PARCHMENT_THINKING, false);
        ly += stepY;

        if (ly + 8 <= boxY + boxH - 3) {
            String l4 =
                    snap.inFlight()
                            ? "抽選処理中… そのままお待ちください"
                            : ("GOKUJO".equalsIgnoreCase(selRarity)
                                    ? "極上チケットは1枚ずつ開封で実物景品を抽選！"
                                    : "10連でまとめて豪華開封！ [SPACE]で演出スキップ");
            int l4Col = snap.inFlight() ? McUiPalette.PARCHMENT_THINKING : McUiPalette.TEXT_SELL_GREEN;
            g.text(font, trim(l4, maxLineW), lineX, ly, l4Col, false);
        }
    }

    private void renderStageReel(GuiGraphicsExtractor g, int sx, int sy, boolean reduceMotion) {
        boolean fakeoutHold = juice.phase() == Phase.FAKEOUT_HOLD;
        boolean cracked = juice.isFakeoutCracked();
        String dispTier = fakeoutHold ? juice.fakeoutDisplayTier() : juice.showcaseTier();
        int borderAccent =
                fakeoutHold
                        ? (cracked ? GachaSnapshot.tierColorArgb(juice.showcaseTier()) : GachaSnapshot.tierColorArgb(dispTier))
                        : McUiPalette.CREATIVE_TAB_GOLD;

        if (layout == null) {
            computeLayout();
        }
        int cx = stageX + stageW / 2 + sx;
        int topY = GachaLayoutMath.reelTopY(layout, sy);

        if (fakeoutHold) {
            if (cracked) {
                drawCenteredScaledText(
                        g,
                        trim("✦ 昇格演出!! ✦", Math.round((stageW - 16) / 1.25f)),
                        cx,
                        topY,
                        1.25f,
                        GILDED_GOLD,
                        true);
            } else {
                drawCenteredText(
                        g,
                        trim("…何かが強く輝いている…！", stageW - 16),
                        cx,
                        topY,
                        McUiPalette.DARK_YELLOW,
                        true);
            }
        } else {
            drawCenteredText(g, "✦ 運命の抽選中… ✦", cx, topY, McUiPalette.DARK_GOLD, true);
        }

        // Scissor-clipped horizontal reel track (B-248 clamp formulas; pointers/outline stay
        // inside the reel frame parent rect [reelX-1, reelY-3, reelW+2, reelH+6])
        Rect reel = GachaLayoutMath.reelRect(layout, sx, sy);
        int reelX = reel.x();
        int reelW = reel.w();
        int reelH = reel.h();
        int reelY = reel.y();

        g.fill(reelX, reelY, reelX + reelW, reelY + reelH, 0xFF131211);
        g.outline(reelX, reelY, reelW, reelH, borderAccent);
        if (fakeoutHold && cracked) {
            g.outline(reelX - 1, reelY - 1, reelW + 2, reelH + 2, GILDED_GOLD);
        }

        List<String> strip = juice.reelStripMaterials();
        int stripSize = Math.max(1, strip.size());
        float scrollPos = juice.reelScrollPos();
        int pitch = 40;
        int cellW = 34;
        int cellH = 42;
        int reelCenterX = reelX + reelW / 2;
        int cellY = reelY + (reelH - cellH) / 2;

        g.enableScissor(
                Math.max(stageX + 1, reelX + 1),
                Math.max(stageY + 1, reelY + 1),
                Math.min(stageX + stageW - 1, reelX + reelW - 1),
                Math.min(stageY + stageH - 1, reelY + reelH - 1));
        try {
            for (int i = 0; i < stripSize; i++) {
                float rel = i - scrollPos;
                int itemCenterX = reelCenterX + Math.round(rel * pitch);
                int x0 = itemCenterX - cellW / 2;
                if (x0 + cellW < reelX || x0 > reelX + reelW) {
                    continue;
                }
                boolean isCenter = Math.abs(rel) < 0.48f;
                int cellBg = isCenter ? 0xFF2D2720 : 0xFF1E1C1A;
                int cellOutline = isCenter ? borderAccent : 0xFF45403B;
                g.fill(x0, cellY, x0 + cellW, cellY + cellH, cellBg);
                g.outline(x0, cellY, cellW, cellH, cellOutline);

                int slotX = itemCenterX - 9;
                int slotY = cellY + (cellH - 18) / 2;
                McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, isCenter, false);

                String mat = strip.get(i);
                ItemStack stack = resolveItemStack(mat, 1);
                if (isCenter || i == GachaJuiceEngine.TARGET_REEL_INDEX) {
                    stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
                }
                g.item(stack, slotX + 1, slotY + 1);

                // Dramatic shatter crack lines across the locked center slot during FAKEOUT_HOLD
                if (fakeoutHold && isCenter && !reduceMotion) {
                    int crackCol = cracked ? GILDED_GOLD : 0xAAFFFFFF;
                    g.fill(x0 + 4, cellY + 6, x0 + cellW - 5, cellY + 7, crackCol);
                    g.fill(itemCenterX - 1, cellY + 3, itemCenterX + 1, cellY + cellH - 3, crackCol);
                    if (cracked) {
                        g.fill(x0 + 2, cellY + 2, x0 + cellW - 2, cellY + cellH - 2, withAlpha(borderAccent, 64));
                    }
                }
            }
        } finally {
            // Pops the inner reel scissor back to the outer stage scissor on MC's ScissorStack
            g.disableScissor();
        }

        // Golden center pointer arrows (top ▼ & bottom ▲)
        drawCenterPointers(g, reelCenterX, reelY, reelH, cracked ? GILDED_GOLD : McUiPalette.CREATIVE_TAB_GOLD);

        // Bottom caption (design: y = reelY+54+5, bottom <= stageY+stageH-3)
        int botY = GachaLayoutMath.reelCaptionY(layout, sx, sy);
        if (botY + 9 <= stageY + stageH - 3) {
            if (fakeoutHold) {
                String msg =
                        cracked
                                ? "[" + GachaSnapshot.tierLabelJa(juice.showcaseTier()) + "] ランクへ昇格確定!!"
                                : "[" + GachaSnapshot.tierLabelJa(dispTier) + "] …と思いきや！？";
                int col = cracked ? GachaSnapshot.tierColorArgb(juice.showcaseTier()) : McUiPalette.DARK_TEXT_PRIMARY;
                drawCenteredText(g, trim(msg, stageW - 16), cx, botY, col, true);
            } else {
                drawCenteredText(
                        g,
                        "[SPACE] または「スキップ」で演出短縮",
                        cx,
                        botY,
                        McUiPalette.DARK_TEXT_MUTED,
                        true);
            }
        }
    }

    private void renderStageSingleReveal(
            GuiGraphicsExtractor g, int sx, int sy, int mouseX, int mouseY) {
        List<PullOutcome> outcomes = juice.outcomes();
        if (outcomes.isEmpty()) {
            renderStageIdle(g, sx, sy);
            return;
        }
        PullOutcome o = outcomes.get(0);
        String tier = o.tier().isEmpty() ? juice.showcaseTier() : o.tier();
        int tierCol = GachaSnapshot.tierColorArgb(tier);
        if (layout == null) {
            computeLayout();
        }
        boolean compactStage = layout.compact();
        int cx = stageX + stageW / 2;

        // 1. Opaque tier badge pill (design rect y=stageY+4, h=12 compact / 13 max)
        String tierBadge = "✦ " + tier + " · " + GachaSnapshot.tierLabelJa(tier) + " ✦";
        int pillW = Math.min(stageW - 20, font.width(tierBadge) + 14);
        Rect pillRect = GachaLayoutMath.singlePillRect(layout, pillW);
        g.fill(pillRect.x(), pillRect.y(), pillRect.right(), pillRect.bottom(), 0xFF1A1918);
        g.outline(pillRect.x(), pillRect.y(), pillRect.w(), pillRect.h(), tierCol);
        drawCenteredText(
                g,
                trim(tierBadge, pillW - 6),
                pillRect.x() + pillW / 2,
                pillRect.y() + Math.max(1, (pillRect.h() - 9) / 2),
                tierCol,
                true);

        // 2. Symmetrical radiant tier spotlight (design rect) + 2.5x scaled winning item
        Rect spot = GachaLayoutMath.singleSpotRect(layout);
        int itemCy = spot.y() + spot.h() / 2;
        float glow = juice.revealGlow01();
        int aOuter = Math.round(24f * glow);
        int aMid = Math.round(40f * glow);
        int aInner = Math.round(58f * glow);
        g.fill(cx - 44, itemCy - 23, cx + 44, itemCy + 23, withAlpha(tierCol, aOuter));
        g.fill(cx - 32, itemCy - 20, cx + 32, itemCy + 20, withAlpha(tierCol, aMid));
        g.fill(cx - 20, itemCy - 14, cx + 20, itemCy + 14, withAlpha(GILDED_GOLD, aInner));

        // Framed shrine pedestal ring = the spotlight rect itself
        g.outline(spot.x(), spot.y(), spot.w(), spot.h(), withAlpha(tierCol, 190));

        ItemStack winStack = resolveItemStack(o.material(), 1);
        if (o.enchantLevel() > 0 || o.gokujoWin()) {
            winStack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
        }
        float scale = 2.5f * juice.revealScale();
        float iconPx = 16.0f * scale;
        int iconHalf = Math.round(iconPx * 0.5f);
        int itemCx = cx;
        int itemCyClamped = itemCy;
        if (iconPx <= spot.w()) {
            itemCx =
                    GachaLayoutMath.clamp(
                            Math.round(cx + sx * 0.35f), spot.x() + iconHalf, spot.right() - iconHalf);
        }
        if (iconPx <= spot.h()) {
            itemCyClamped =
                    GachaLayoutMath.clamp(
                            Math.round(itemCy + sy * 0.35f),
                            spot.y() + iconHalf,
                            spot.bottom() - iconHalf);
        }
        drawScaledItem(g, winStack, itemCx - iconHalf, itemCyClamped - iconHalf, scale);
        hoverTips.add(new HoverTip(spot.x(), spot.y(), spot.w(), spot.h(), buildOutcomeTooltip(o)));

        // 3. Opaque dark plaque (design rect: y=spotBottom+3, h reaches stageY+stageH-4)
        Rect plaque = GachaLayoutMath.singlePlaqueRect(layout);
        int nameY = plaque.y() + 4;
        g.fill(plaque.x(), plaque.y(), plaque.right(), plaque.bottom(), 0xFF191816);
        g.outline(plaque.x(), plaque.y(), plaque.w(), plaque.h(), withAlpha(tierCol, 150));
        String itemTitle =
                o.gokujoWin() && !o.gokujoPrizeName().isEmpty()
                        ? "極上当選: " + o.gokujoPrizeName()
                        : (!o.itemNameJa().isEmpty() ? o.itemNameJa() : winStack.getHoverName().getString());
        drawCenteredScaledText(
                g,
                trim(itemTitle, Math.round((stageW - 20) / 1.12f)),
                cx,
                nameY,
                1.12f,
                McUiPalette.DARK_TEXT_PRIMARY,
                true);

        int enchY = nameY + (compactStage ? 14 : 16);
        String enchLine;
        int enchCol;
        if (o.gokujoWin()) {
            enchLine = "★ 実物リターン景品当選！管理者が対応します ★";
            enchCol = GILDED_GOLD;
        } else if ("GOKUJO".equalsIgnoreCase(o.ticketRarity()) && o.enchantLevel() == 0) {
            enchLine = "極上抽選: ハズレ（次の挑戦に期待！）";
            enchCol = McUiPalette.DARK_TEXT_MUTED;
        } else {
            enchLine = o.enchantNameJa() + " Lv." + o.enchantLevel();
            enchCol = tierCol;
        }
        drawCenteredText(g, trim(enchLine, stageW - 18), cx, enchY, enchCol, true);

        // Badges row ([天井発動] / [無料スピン!] / [✦ 昇格演出])
        int badgeY = enchY + (compactStage ? 12 : 14);
        if (badgeY + 12 <= stageY + stageH - 3) {
            List<String> badges = new ArrayList<>();
            List<Integer> badgeCols = new ArrayList<>();
            if (o.pity() || juice.pityTriggered()) {
                badges.add("[天井発動]");
                badgeCols.add(McUiPalette.DARK_GOLD);
            }
            if (o.freeSpin() || juice.freeSpinTriggered()) {
                badges.add("[無料スピン!]");
                badgeCols.add(McUiPalette.DARK_GREEN);
            }
            if (juice.fakeoutUpgrade()) {
                badges.add("[✦ 昇格演出]");
                badgeCols.add(GILDED_GOLD);
            }
            if (badges.isEmpty()) {
                String sub = "チケット帯: " + GachaSnapshot.rarityShortLabelJa(o.ticketRarity(), o.ticketRarity());
                drawCenteredText(g, sub, cx, badgeY + 2, McUiPalette.DARK_TEXT_MUTED, true);
            } else {
                int totalW = 0;
                for (int i = 0; i < badges.size(); i++) {
                    if (i > 0) totalW += 4;
                    totalW += font.width(badges.get(i)) + 8;
                }
                int bx = cx - totalW / 2;
                for (int i = 0; i < badges.size(); i++) {
                    String bTxt = badges.get(i);
                    int bCol = badgeCols.get(i);
                    int bw = font.width(bTxt) + 8;
                    g.fill(bx, badgeY, bx + bw, badgeY + 12, 0xDD1A1918);
                    g.outline(bx, badgeY, bw, 12, bCol);
                    g.text(font, bTxt, bx + 4, badgeY + 2, bCol, true);
                    bx += bw + 4;
                }
            }
        }
    }

    private void renderStageMultiReveal(
            GuiGraphicsExtractor g, int sx, int sy, int mouseX, int mouseY) {
        List<PullOutcome> outcomes = juice.outcomes();
        if (outcomes.isEmpty()) {
            renderStageIdle(g, sx, sy);
            return;
        }
        if (layout == null) {
            computeLayout();
        }
        int cx = stageX + stageW / 2 + sx;
        int gridCount = Math.min(10, outcomes.size());
        boolean hasBonus11 = outcomes.size() > 10;
        int bestIdx = GachaSnapshot.bestOutcomeIndex(outcomes);
        String topTier = juice.showcaseTier();
        int topTierCol = GachaSnapshot.tierColorArgb(topTier);

        // 1. Opaque top summary header (design rect y=stageY+4 h=10; blocks particles)
        Rect headerRect = GachaLayoutMath.multiHeaderRect(layout);
        g.fill(headerRect.x(), headerRect.y(), headerRect.right(), headerRect.bottom(), 0xFF191816);
        // Fix-4 P2-5: pick a header variant that fits the stage width (no trailing "✦..." at
        // narrow sizes); trim() below is only a safety net for unexpected tier strings.
        String headerTxt =
                PureRules.multiHeaderText(
                        gridCount, topTier, juice.fakeoutUpgrade(), stageW - 18, s -> font.width(s));
        drawCenteredText(
                g, trim(headerTxt, stageW - 18), stageX + stageW / 2, headerRect.y() + 1, topTierCol, true);

        // 2. 5 cols x 2 rows gallery (design: wellY=stageY+16, wellH=footY-4-wellY,
        //    footY clamped so the well stays >= 76px and the footer ends inside S_safe)
        Rect footRect = GachaLayoutMath.multiFootRect(layout, sx, sy);
        int footH = footRect.h();
        int footY = footRect.y();
        Rect wellRect = GachaLayoutMath.multiWellRect(layout, sx, sy);
        int wellX = wellRect.x();
        int wellW = wellRect.w();
        int wellY = wellRect.y();
        int wellH = wellRect.h();
        McGuiChrome.drawInsetWell(g, wellX, wellY, wellW, wellH, McUiPalette.WELL_BG);

        int pad = 3;
        int colGap = 3;
        int rowGap = 3;
        int innerW = wellW - pad * 2;
        int innerH = wellH - pad * 2;
        int cellW = (innerW - colGap * 4) / 5;
        int cellH = (innerH - rowGap) / 2;
        int usedGridW = cellW * 5 + colGap * 4;
        int startX = wellX + pad + Math.max(0, (innerW - usedGridW) / 2);
        int startY = wellY + pad;
        boolean showSubTier = cellH >= 48;

        for (int i = 0; i < gridCount; i++) {
            PullOutcome o = outcomes.get(i);
            int col = i % 5;
            int row = i / 5;
            int cellX = startX + col * (cellW + colGap);
            int cellY = startY + row * (cellH + rowGap);
            boolean hovered =
                    mouseX >= cellX && mouseX < cellX + cellW && mouseY >= cellY && mouseY < cellY + cellH;
            boolean isBest = i == bestIdx;
            int oTierCol = GachaSnapshot.tierColorArgb(o.tier());

            McGuiChrome.drawDenseSlotTile(g, cellX, cellY, cellW, cellH, hovered, false);
            // Top 2px rarity accent bar + subtle gold highlight for best pull
            g.fill(cellX + 1, cellY + 1, cellX + cellW - 1, cellY + 3, oTierCol);
            if (isBest && !hovered) {
                g.outline(cellX, cellY, cellW, cellH, GILDED_GOLD);
            }

            int slotX = cellX + (cellW - 18) / 2;
            int slotY = cellY + (showSubTier ? 5 : 4);
            McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, hovered, false);

            ItemStack stack = resolveItemStack(o.material(), 1);
            if (o.enchantLevel() > 0 || o.gokujoWin()) {
                stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
            }
            g.item(stack, slotX + 1, slotY + 1);
            McGuiChrome.drawVanillaItemSlotOverlay(g, slotX, slotY, hovered);

            // Gold star badge on best pull (dark micro-pill + bright star shadow=true)
            if (isBest) {
                g.fill(cellX + 2, cellY + 4, cellX + 11, cellY + 13, 0xDD1E1D1B);
                g.text(font, "★", cellX + 3, cellY + 5, GILDED_GOLD, true);
            }
            // Pity or Free-spin right corner micro-badge
            if (o.pity() || o.freeSpin()) {
                g.fill(cellX + cellW - 11, cellY + 4, cellX + cellW - 2, cellY + 13, 0xDD1E1D1B);
                g.text(
                        font,
                        o.pity() ? "天" : "無",
                        cellX + cellW - 10,
                        cellY + 5,
                        o.pity() ? McUiPalette.DARK_GOLD : McUiPalette.DARK_GREEN,
                        true);
            }

            // Bottom dark micro-tag showing Lv.XXX (or tier for GOKUJO)
            String tagText =
                    o.gokujoWin()
                            ? "極上!"
                            : (o.enchantLevel() > 0 ? "Lv." + o.enchantLevel() : GachaSnapshot.tierShortLabelJa(o.tier()));
            int tagY = slotY + 19;
            int tagH = Math.min(11, Math.max(9, cellY + cellH - tagY - (showSubTier ? 10 : 2)));
            McGuiChrome.drawMicroPriceTag(g, font, cellX + 2, tagY, cellW - 4, tagH, tagText, oTierCol);

            if (showSubTier) {
                String shortTier = GachaSnapshot.tierShortLabelJa(o.tier());
                int tw = font.width(shortTier);
                g.text(
                        font,
                        trim(shortTier, cellW - 4),
                        cellX + Math.max(2, (cellW - tw) / 2),
                        tagY + tagH + 1,
                        McUiPalette.TEXT_PRIMARY,
                        false);
            }

            hoverTips.add(new HoverTip(cellX, cellY, cellW, cellH, buildOutcomeTooltip(o)));
        }

        // 3. Dedicated bottom strip: 11th bonus free-spin golden slot OR best-pull summary
        if (hasBonus11) {
            PullOutcome bonus = outcomes.get(10);
            int bX = wellX;
            int bW = wellW;
            boolean bHov = mouseX >= bX && mouseX < bX + bW && mouseY >= footY && mouseY < footY + footH;
            g.fill(bX, footY, bX + bW, footY + footH, bHov ? 0xFF3A2D16 : 0xFF282012);
            g.outline(bX, footY, bW, footH, GILDED_GOLD);

            ItemStack bonusStack = resolveItemStack(bonus.material(), 1);
            bonusStack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
            drawScaledItem(g, bonusStack, bX + 3, footY + 3, 0.75f);

            String bonusTxt =
                    "★ 無料+1: " + bonus.itemNameJa() + " · " + bonus.enchantNameJa() + " Lv." + bonus.enchantLevel();
            g.text(
                    font,
                    trim(bonusTxt, bW - 22),
                    bX + 18,
                    footY + Math.max(1, (footH - 8) / 2),
                    GILDED_GOLD,
                    true);
            hoverTips.add(new HoverTip(bX, footY, bW, footH, buildOutcomeTooltip(bonus)));
        } else {
            PullOutcome best = bestIdx >= 0 ? outcomes.get(bestIdx) : outcomes.get(0);
            String bestSummary =
                    "★最高: " + best.itemNameJa() + " · " + best.enchantNameJa() + " Lv." + best.enchantLevel();
            drawCenteredText(g, trim(bestSummary, wellW), cx, footY + 5, McUiPalette.DARK_GOLD, true);
        }
    }

    private void renderStageParticles(GuiGraphicsExtractor g, int sx, int sy) {
        int cx = stageX + stageW / 2 + sx;
        int cy = stageY + stageH / 2 + sy;
        boolean inReveal = juice.phase() == Phase.REVEAL;
        boolean multiReveal = juice.isMultiReveal();
        for (Particle p : juice.particles()) {
            int alpha = Math.round(p.alpha01() * 255f);
            if (alpha <= 10) {
                continue;
            }
            int px = cx + Math.round(p.x);
            int py = cy + Math.round(p.y);
            int sz = Math.max(1, Math.round(p.size));
            // Keep particles completely clear of reveal text bands for zero text occlusion
            if (inReveal) {
                if (multiReveal) {
                    if (py - sz <= stageY + 20 || py + sz >= stageY + stageH - 24) {
                        continue;
                    }
                } else {
                    if (py - sz <= stageY + 24 || py + sz >= stageY + 76) {
                        continue;
                    }
                }
            }
            int col = withAlpha(p.colorArgb, alpha);
            if (p.kind == ParticleKind.SPARKLE) {
                g.fill(px - sz, py, px + sz + 1, py + 1, col);
                g.fill(px, py - sz, px + 1, py + sz + 1, col);
            } else if (p.kind == ParticleKind.GOLD_MOTE) {
                int cw = Math.max(1, Math.round(sz * Math.abs((float) Math.cos(p.spin))));
                g.fill(px - cw, py - sz / 2, px + cw + 1, py + sz / 2 + 1, col);
            } else {
                g.fill(px - sz / 2, py - sz / 2, px + sz / 2 + 1, py + sz / 2 + 1, col);
            }
        }
    }

    private static void drawCenterPointers(
            GuiGraphicsExtractor g, int centerX, int reelY, int reelH, int goldArgb) {
        // Top downward pointer ▼
        g.fill(centerX - 4, reelY - 3, centerX + 5, reelY - 1, goldArgb);
        g.fill(centerX - 3, reelY - 1, centerX + 4, reelY + 1, goldArgb);
        g.fill(centerX - 2, reelY + 1, centerX + 3, reelY + 3, goldArgb);
        g.fill(centerX - 1, reelY + 3, centerX + 2, reelY + 5, goldArgb);

        // Bottom upward pointer ▲
        int bot = reelY + reelH;
        g.fill(centerX - 1, bot - 5, centerX + 2, bot - 3, goldArgb);
        g.fill(centerX - 2, bot - 3, centerX + 3, bot - 1, goldArgb);
        g.fill(centerX - 3, bot - 1, centerX + 4, bot + 1, goldArgb);
        g.fill(centerX - 4, bot + 1, centerX + 5, bot + 3, goldArgb);
    }

    // ======================== Tooltips ========================

    private void registerButtonHoverTips() {
        GachaSnapshot snap = snapshot;
        String selRarity = activeSelectedRarity();
        // C-06: tooltip counts follow the pending-aware active rarity, like the multi button.
        int held = PureRules.ticketCountFor(snap.tickets(), selRarity);
        boolean isGokujo = "GOKUJO".equalsIgnoreCase(selRarity);
        String unitCost = GachaSnapshot.formatYen(snap.ticketCostMinor(), snap.scale());

        if (buy1Btn != null) {
            hoverTips.add(
                    new HoverTip(
                            buy1Btn.getX(),
                            buy1Btn.getY(),
                            buy1Btn.getWidth(),
                            buy1Btn.getHeight(),
                            List.of(
                                    Component.literal("コモンチケット ×1 購入").withStyle(ChatFormatting.GOLD),
                                    Component.literal("価格: " + unitCost).withStyle(ChatFormatting.YELLOW),
                                    Component.literal("本日購入: " + snap.dailyBought() + " / " + snap.dailyCap())
                                            .withStyle(ChatFormatting.GRAY))));
        }
        if (buy5Btn != null) {
            int batch = buy5BatchCount(snap);
            List<Component> buy5Lines =
                    batch <= 0
                            ? List.of(
                                    Component.literal("コモンチケットまとめ買い").withStyle(ChatFormatting.GOLD),
                                    Component.literal("本日の購入上限に達しました").withStyle(ChatFormatting.RED),
                                    Component.literal("今日 " + snap.dailyBought() + " / " + snap.dailyCap())
                                            .withStyle(ChatFormatting.RED))
                            : List.of(
                                    Component.literal("コモンチケット ×" + batch + " まとめ買い")
                                            .withStyle(ChatFormatting.GOLD),
                                    Component.literal(
                                                    "価格: "
                                                            + GachaSnapshot.formatYen(
                                                                    snap.ticketCostMinor() * batch,
                                                                    snap.scale())
                                                            + (batch < 5 ? "（本日の残り購入枠）" : ""))
                                            .withStyle(ChatFormatting.YELLOW),
                                    Component.literal("今日 " + snap.dailyBought() + " / " + snap.dailyCap())
                                            .withStyle(ChatFormatting.GREEN));
            hoverTips.add(
                    new HoverTip(
                            buy5Btn.getX(),
                            buy5Btn.getY(),
                            buy5Btn.getWidth(),
                            buy5Btn.getHeight(),
                            buy5Lines));
        }
        if (claimBtn != null) {
            hoverTips.add(
                    new HoverTip(
                            claimBtn.getX(),
                            claimBtn.getY(),
                            claimBtn.getWidth(),
                            claimBtn.getHeight(),
                            List.of(
                                    Component.literal("未受取景品の回収").withStyle(ChatFormatting.GOLD),
                                    Component.literal(
                                                    snap.pendingCount() > 0
                                                            ? "未受取が " + snap.pendingCount() + " 件あります（クリックで受取）"
                                                            : "未受取の景品はありません")
                                            .withStyle(
                                                    snap.pendingCount() > 0
                                                            ? ChatFormatting.GREEN
                                                            : ChatFormatting.GRAY))));
        }
        if (resumeBtn != null) {
            hoverTips.add(
                    new HoverTip(
                            resumeBtn.getX(),
                            resumeBtn.getY(),
                            resumeBtn.getWidth(),
                            resumeBtn.getHeight(),
                            List.of(
                                    Component.literal("未確定ガチャの再開").withStyle(ChatFormatting.GOLD),
                                    Component.literal(
                                                    snap.hasResumeSession()
                                                            ? "進行中のガチャセッションを再開します"
                                                            : "再開可能なセッションはありません")
                                            .withStyle(
                                                    snap.hasResumeSession()
                                                            ? ChatFormatting.YELLOW
                                                            : ChatFormatting.GRAY))));
        }
        if (multiPullBtn != null) {
            List<Component> lines = new ArrayList<>();
            lines.add(
                    Component.literal(
                                    held >= 2
                                            ? "まとめて"
                                                    + Math.min(GachaSnapshot.MAX_BATCH_COUNT, held)
                                                    + "連開封"
                                            : "まとめて開封")
                            .withStyle(ChatFormatting.GOLD));
            if (isGokujo) {
                lines.add(Component.literal("極上チケットは1枚ずつ開封専用のため10連不可です").withStyle(ChatFormatting.RED));
            } else if (held < 2) {
                lines.add(Component.literal(held == 1 ? "2枚以上でまとめて開封できます（1枚はチケ1回）" : "選択中のチケットを所持していません").withStyle(ChatFormatting.RED));
            } else {
                int actual = Math.min(GachaSnapshot.MAX_BATCH_COUNT, held);
                lines.add(Component.literal("選択中のチケットを最大 " + actual + " 枚まとめて豪華開封！").withStyle(ChatFormatting.GREEN));
                lines.add(Component.literal("無料スピン当選時は +1 枠ボーナス表示").withStyle(ChatFormatting.AQUA));
            }
            hoverTips.add(
                    new HoverTip(
                            multiPullBtn.getX(),
                            multiPullBtn.getY(),
                            multiPullBtn.getWidth(),
                            multiPullBtn.getHeight(),
                            lines));
        }
        if (gachaTabBtn != null && gachaTabBtn.visible) {
            hoverTips.add(
                    new HoverTip(
                            gachaTabBtn.getX(),
                            gachaTabBtn.getY(),
                            gachaTabBtn.getWidth(),
                            gachaTabBtn.getHeight(),
                            List.of(
                                    Component.literal("ガチャ本体ビュー").withStyle(ChatFormatting.GOLD),
                                    Component.literal("抽選ステージと確定・再抽選ボタン").withStyle(ChatFormatting.GRAY))));
        }
        if (dropPityTabBtn != null && dropPityTabBtn.visible) {
            hoverTips.add(
                    new HoverTip(
                            dropPityTabBtn.getX(),
                            dropPityTabBtn.getY(),
                            dropPityTabBtn.getWidth(),
                            dropPityTabBtn.getHeight(),
                            List.of(
                                    Component.literal("入手天井ビュー（5経路）").withStyle(ChatFormatting.GOLD),
                                    Component.literal(
                                                    snap.dropPityEnabled()
                                                            ? "宝箱10/シルク10/釣り12〜50/イカれ10/スロット35"
                                                            : "現在、入手天井機能は無効化されています")
                                            .withStyle(
                                                    snap.dropPityEnabled()
                                                            ? ChatFormatting.GRAY
                                                            : ChatFormatting.YELLOW))));
        }
        if (historyTabBtn != null && historyTabBtn.visible) {
            hoverTips.add(
                    new HoverTip(
                            historyTabBtn.getX(),
                            historyTabBtn.getY(),
                            historyTabBtn.getWidth(),
                            historyTabBtn.getHeight(),
                            List.of(
                                    Component.literal("履歴・図鑑ビュー").withStyle(ChatFormatting.GOLD),
                                    Component.literal("抽選履歴（直近30件・10件/頁）と景品図鑑（レベル帯・極上当選・収集品）")
                                            .withStyle(ChatFormatting.GRAY))));
        }
        if (confirmSessionBtn != null && confirmSessionBtn.visible) {
            hoverTips.add(
                    new HoverTip(
                            confirmSessionBtn.getX(),
                            confirmSessionBtn.getY(),
                            confirmSessionBtn.getWidth(),
                            confirmSessionBtn.getHeight(),
                            List.of(
                                    Component.literal("この結果で確定して受取").withStyle(ChatFormatting.GOLD),
                                    Component.literal("未確定セッションを明示確定します（再抽選は確定前に）")
                                            .withStyle(ChatFormatting.GRAY))));
        }
        if (snap.canReroll()) {
            addRerollTip(rerollItemBtn, "品目のみ再抽選", snap.rerollItemCostMinor(), snap);
            addRerollTip(rerollEnchantBtn, "エンチャント種別のみ再抽選", snap.rerollEnchantCostMinor(), snap);
            addRerollTip(rerollLevelBtn, "エンチャントレベルのみ再抽選", snap.rerollLevelCostMinor(), snap);
            addRerollTip(rerollFullBtn, "品目・エンチャント・Lvを全部再抽選", snap.rerollFullCostMinor(), snap);
        }
    }

    private void addRerollTip(Button btn, String title, long costMinor, GachaSnapshot snap) {
        if (btn == null || !btn.visible || costMinor < 0L) {
            return;
        }
        String fee =
                costMinor == 0L ? "無料" : GachaSnapshot.formatYen(costMinor, snap.scale());
        hoverTips.add(
                new HoverTip(
                        btn.getX(),
                        btn.getY(),
                        btn.getWidth(),
                        btn.getHeight(),
                        List.of(
                                Component.literal(title).withStyle(ChatFormatting.GOLD),
                                Component.literal("費用: " + fee).withStyle(ChatFormatting.YELLOW))));
    }

    private List<Component> buildTicketTooltip(TicketStock t, boolean selected) {
        List<Component> lines = new ArrayList<>();
        lines.add(
                Component.literal(t.labelJa() + "チケット [" + t.rarity() + "]")
                        .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        lines.add(
                Component.literal("所持数: " + t.count() + " 枚")
                        .withStyle(t.count() > 0 ? ChatFormatting.GREEN : ChatFormatting.GRAY));
        lines.add(
                Component.literal(bandHintJa(t.rarity())).withStyle(ChatFormatting.AQUA));
        lines.add(
                Component.literal(selected ? "現在選択中" : "クリックしてこのレアを選択")
                        .withStyle(selected ? ChatFormatting.YELLOW : ChatFormatting.GRAY));
        return lines;
    }

    private List<Component> buildOutcomeTooltip(PullOutcome o) {
        List<Component> lines = new ArrayList<>();
        ItemStack icon = resolveItemStack(o.material(), 1);
        String name = !o.itemNameJa().isEmpty() ? o.itemNameJa() : icon.getHoverName().getString();
        lines.add(Component.literal(name).withStyle(tierChatColor(o.tier()), ChatFormatting.BOLD));
        lines.add(
                Component.literal(
                                "ランク: [" + o.tier() + "] " + GachaSnapshot.tierLabelJa(o.tier()))
                        .withStyle(tierChatColor(o.tier())));
        if (o.gokujoWin()) {
            lines.add(
                    Component.literal("★ 極上当選: " + o.gokujoPrizeName())
                            .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        } else if (o.enchantLevel() > 0) {
            lines.add(
                    Component.literal("エンチャント: " + o.enchantNameJa() + " Lv." + o.enchantLevel())
                            .withStyle(ChatFormatting.AQUA));
        }
        if (!o.ticketRarity().isEmpty()) {
            lines.add(Component.literal("開封チケット: " + o.ticketRarity()).withStyle(ChatFormatting.GRAY));
        }
        if (o.pity()) {
            lines.add(Component.literal("✦ 天井発動（上振れ確定）").withStyle(ChatFormatting.GOLD));
        }
        if (o.freeSpin()) {
            lines.add(Component.literal("✦ 無料スピン追加報酬！").withStyle(ChatFormatting.GREEN));
        }
        return lines;
    }

    // ======================== Input & Lifecycle ========================

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            double mx = event.x();
            double my = event.y();
            for (int i = clickBoxes.size() - 1; i >= 0; i--) {
                ClickBox box = clickBoxes.get(i);
                if (box.contains(mx, my)) {
                    box.action().run();
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (!fuguCanReturnToMenu()) {
                return true;
            }
            onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_F9) {
            FovClientSettings.toggleReduceMotion();
            playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
            return true;
        }
        if (key == GLFW.GLFW_KEY_F8) {
            dispatchPaidAction(GachaNetworking::classic, "minecraft:ui.button.click", 0.50f, 1.10f);
            return true;
        }
        if (key == GLFW.GLFW_KEY_SPACE
                || key == GLFW.GLFW_KEY_ENTER
                || key == GLFW.GLFW_KEY_KP_ENTER) {
            if (juice.isAnimating()) {
                juice.skipAnimation();
                playUiSound("minecraft:ui.button.click", 0.50f, 1.40f);
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        notifyServerCloseOnce();
        if (minecraft != null) {
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        notifyServerCloseOnce();
        super.removed();
    }

    private void notifyServerCloseOnce() {
        if (!serverClosed && !closeNotified) {
            closeNotified = true;
            GachaNetworking.close();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ======================== clientBot Visual QA Test Hooks ========================

    public void selectRarityForTest(String rarity) {
        if (rarity == null || rarity.isBlank()) {
            return;
        }
        String norm = rarity.trim().toUpperCase(Locale.ROOT);
        if (juice.phase() == Phase.REVEAL) {
            juice.clearToIdle();
        }
        GachaNetworking.selectRarity(norm);
        if (snapshot != null) {
            snapshot =
                    new GachaSnapshot(
                            snapshot.open(),
                            snapshot.seq(),
                            snapshot.eventId(),
                            snapshot.balanceMinor(),
                            snapshot.scale(),
                            snapshot.pullCostMinor(),
                            snapshot.ticketCostMinor(),
                            snapshot.pityCount(),
                            snapshot.pityThreshold(),
                            snapshot.dailyBought(),
                            snapshot.dailyCap(),
                            snapshot.pendingCount(),
                            snapshot.hasResumeSession(),
                            snapshot.inFlight(),
                            snapshot.tickets(),
                            norm,
                            snapshot.animPhase(),
                            snapshot.showcaseTier(),
                            snapshot.fakeoutUpgrade(),
                            snapshot.pityTriggered(),
                            snapshot.freeSpinTriggered(),
                            snapshot.reelStripMaterials(),
                            snapshot.outcomes(),
                            snapshot.canReroll(),
                            snapshot.rerollItemCostMinor(),
                            snapshot.rerollEnchantCostMinor(),
                            snapshot.rerollLevelCostMinor(),
                            snapshot.notice(),
                            snapshot.upsidePityInclusive(),
                            snapshot.dropPitiesPresent(),
                            snapshot.dropPityEnabled(),
                            snapshot.dropPities(),
                            snapshot.connectionEpoch(),
                            snapshot.screenGen(),
                            snapshot.lastAckRequestId(),
                            snapshot.lastAckStatus(),
                            snapshot.activeSessionId(),
                            snapshot.activeSessionVersion(),
                            snapshot.rerollFullCostMinor(),
                            snapshot.historyPresent(),
                            snapshot.history(),
                            snapshot.codex(),
                            snapshot.balanceOk(),
                            snapshot.enchantMaxLevel(),
                            snapshot.bandHints(),
                            snapshot.selectionEchoRequestId());
            clearPendingRaritySelection();
            syncWidgets();
        }
    }

    public void triggerDemoSingleRevealForTest(String tier, boolean fakeout) {
        String normTier = (tier == null || tier.isBlank()) ? "LEGENDARY" : tier.trim().toUpperCase(Locale.ROOT);
        boolean isGokujo = "GOKUJO".equals(normTier);
        PullOutcome demo =
                isGokujo
                        ? new PullOutcome(
                                "NETHER_STAR", "ネザースター", "", 0, "GOKUJO", "GOKUJO", false, false, true, "極上限定グッズ")
                        : new PullOutcome(
                                "MYTHIC".equals(normTier) ? "NETHERITE_SWORD" : "DIAMOND_SWORD",
                                "MYTHIC".equals(normTier) ? "ネザライトの剣" : "ダイヤモンドの剣",
                                "ダメージ増加",
                                "MYTHIC".equals(normTier) ? 1850 : ("LEGENDARY".equals(normTier) ? 1280 : 240),
                                normTier,
                                normTier,
                                "LEGENDARY".equals(normTier) || "MYTHIC".equals(normTier),
                                "MYTHIC".equals(normTier),
                                false,
                                "");
        showLocalNotice("★ " + GachaSnapshot.tierLabelJa(normTier) + " 昇格確定！ ★");
        activeTab = StageTab.GACHA;
        juice.triggerDemo(normTier, fakeout, List.of(), List.of(demo), true);
        syncWidgets();
    }

    public void triggerDemoMultiRevealForTest() {
        List<PullOutcome> demoList =
                List.of(
                        new PullOutcome("IRON_SWORD", "鉄の剣", "ダメージ増加", 42, "COMMON", "EPIC", false, false, false, ""),
                        new PullOutcome("BOW", "弓", "射撃ダメージ増加", 98, "UNCOMMON", "EPIC", false, false, false, ""),
                        new PullOutcome("DIAMOND_PICKAXE", "ダイヤのツルハシ", "効率強化", 145, "RARE", "EPIC", false, false, false, ""),
                        new PullOutcome("TRIDENT", "トライデント", "忠誠", 210, "EPIC", "EPIC", false, false, false, ""),
                        new PullOutcome("DIAMOND_CHESTPLATE", "ダイヤのチェストプレート", "ダメージ軽減", 78, "UNCOMMON", "EPIC", false, false, false, ""),
                        new PullOutcome("NETHERITE_AXE", "ネザライトの斧", "効率強化", 260, "EPIC", "EPIC", false, false, false, ""),
                        new PullOutcome("CROSSBOW", "クロスボウ", "高速装填", 120, "RARE", "EPIC", false, false, false, ""),
                        new PullOutcome("NETHERITE_SWORD", "ネザライトの剣", "ダメージ増加", 1580, "MYTHIC", "LEGENDARY", true, false, false, ""),
                        new PullOutcome("MACE", "メイス", "重撃", 720, "LEGENDARY", "LEGENDARY", false, false, false, ""),
                        new PullOutcome("ELYTRA", "エリトラ", "耐久力", 180, "RARE", "EPIC", false, false, false, ""),
                        new PullOutcome("TOTEM_OF_UNDYING", "不死のトーテム", "幸運", 880, "LEGENDARY", "LEGENDARY", false, true, false, ""));
        showLocalNotice("★ 10連+無料1枠 開封完了！ホバーで詳細");
        activeTab = StageTab.GACHA;
        juice.triggerDemo("MYTHIC", true, List.of(), demoList, true);
        syncWidgets();
    }

    /** Logical (GUI-scaled) screen width for bot dimension assertions. */
    public int logicalWidthForTest() {
        return width;
    }

    public int logicalHeightForTest() {
        return height;
    }

    /** Current B-248 layout record for bot/geometry assertions (null before first init). */
    public Layout layoutForTest() {
        return layout;
    }

    /** Switches to the B-248 drop-pity tab (demo/visual-QA hook; no server traffic). */
    public void showDropPityTabForTest() {
        activeTab = StageTab.DROP_PITY;
        localNoticeOverride = "";
        juice.clearToIdle();
        syncWidgets();
    }

    /**
     * Demo-only drop-pity view hook (DEMO_VISUAL_ONLY): injects five present rows into the local
     * snapshot copy so the narrow-layout shot can render the tab. Never used for live values.
     */
    public void triggerDemoDropPityForTest() {
        if (snapshot == null) {
            snapshot = GachaSnapshot.EMPTY;
        }
        snapshot =
                snapshot.withDropPities(
                        true,
                        true,
                        List.of(
                                new GachaSnapshot.DropPity("CHEST", 7, 10),
                                new GachaSnapshot.DropPity("SILK", 3, 10),
                                new GachaSnapshot.DropPity("FISHING", 21, 24),
                                new GachaSnapshot.DropPity("CRAZY_MOB", 9, 10),
                                new GachaSnapshot.DropPity("SLOT", 34, 35)));
        activeTab = StageTab.DROP_PITY;
        localNoticeOverride = "";
        juice.clearToIdle();
        showLocalNotice("★ 入手天井デモ表示（DEMO_VISUAL_ONLY）");
        if (layout != null && !layout.tabPresent()) {
            rebuildWidgets();
            return;
        }
        syncWidgets();
    }

    /** B-279: switches to the history/codex tab on its history sub-page, page 1 (no server traffic). */
    public void showHistoryTabForTest() {
        selectHistoryCodexTab(false);
        historyPage = 0;
    }

    /** B-279: switches to the history/codex tab on its codex sub-page, page 1 (no server traffic). */
    public void showCodexTabForTest() {
        selectHistoryCodexTab(true);
        codexPage = 0;
    }

    /** B-279: advances the history sub-page by one (clamped; bot/visual-QA hook). */
    public void nextHistoryPageForTest() {
        stepHistoryPage(1);
    }

    /** B-279: returns the history sub-page by one (clamped; bot/visual-QA hook). */
    public void prevHistoryPageForTest() {
        stepHistoryPage(-1);
    }

    /** B-279: advances the codex sub-page by one (clamped; bot/visual-QA hook). */
    public void nextCodexPageForTest() {
        stepCodexPage(1);
    }

    /** B-279: returns the codex sub-page by one (clamped; bot/visual-QA hook). */
    public void prevCodexPageForTest() {
        stepCodexPage(-1);
    }

    public int historyPageForTest() {
        return historyPage;
    }

    public int codexPageForTest() {
        return codexPage;
    }

    /**
     * Demo-only history/codex hook (DEMO_VISUAL_ONLY): injects 12 demo history rows (two pages)
     * and demo codex rows (11 rarity bands incl. GOKUJO + 4 gokujo won marks) into the local
     * snapshot copy so the 11/12/13 shots can render the new tab. Never used for live values.
     */
    public void triggerDemoHistoryCodexForTest() {
        if (snapshot == null) {
            snapshot = GachaSnapshot.EMPTY;
        }
        long now = System.currentTimeMillis();
        long hour = 3_600_000L;
        List<HistoryEntry> demoHistory =
                List.of(
                        new HistoryEntry("EPIC", "ダイヤモンドの剣", "ダメージ増加", 145, "RARE", "TICKET", now - hour, false, false, false, ""),
                        new HistoryEntry("LEGENDARY", "ネザライトの剣", "ダメージ増加", 1280, "LEGENDARY", "REROLL", now - 2 * hour, false, true, false, ""),
                        new HistoryEntry("COMMON", "石の剣", "ダメージ増加", 7, "COMMON", "COIN", now - 3 * hour, false, false, false, ""),
                        new HistoryEntry("GOKUJO", "ネザースター", "", 0, "GOKUJO", "GOKUJO", now - 4 * hour, false, false, false, "極上限定グッズ"),
                        new HistoryEntry("MORIMORI", "ネザライトの斧", "効率強化", 1900, "MYTHIC", "TICKET", now - 5 * hour, true, false, false, ""),
                        new HistoryEntry("RARE", "ダイヤモンドのツルハシ", "効率強化", 66, "RARE", "MULTI", now - 6 * hour, false, false, true, ""),
                        new HistoryEntry("UNCOMMON", "弓", "射撃ダメージ増加", 30, "UNCOMMON", "MULTI", now - 7 * hour, false, false, false, ""),
                        new HistoryEntry("EPIC", "ダイヤモンドのチェストプレート", "ダメージ軽減", 210, "EPIC", "TICKET", now - 8 * hour, false, false, false, ""),
                        new HistoryEntry("GODLIKE", "トライデント", "忠誠", 1200, "LEGENDARY", "TICKET", now - 9 * hour, false, false, false, ""),
                        new HistoryEntry("POTETO", "焼きジャガイモ", "", 0, "COMMON", "FREE", now - 10 * hour, false, false, false, ""),
                        new HistoryEntry("RARE", "エリトラ", "耐久力", 45, "RARE", "COIN", now - 11 * hour, false, false, false, ""),
                        new HistoryEntry("ULTIMATE", "メイス", "重撃", 500, "EPIC", "MULTI", now - 12 * hour, true, false, false, ""));
        List<CodexEntry> demoCodex =
                List.of(
                        new CodexEntry("DIRT", "ダート", 1, 4, 5, 5, 12, "", false),
                        new CodexEntry("POTETO", "ポテト", 1, 6, 7, 7, 8, "", false),
                        new CodexEntry("COMMON", "コモン", 1, 9, 10, 10, 20, "", false),
                        new CodexEntry("UNCOMMON", "アンコモン", 12, 30, 31, 45, 6, "", false),
                        new CodexEntry("RARE", "レア", 28, 58, 59, 95, 4, "", false),
                        new CodexEntry("EPIC", "エピック", 70, 150, 151, 280, 3, "", false),
                        new CodexEntry("ULTIMATE", "アルティメット", 200, 420, 421, 700, 2, "", false),
                        new CodexEntry("LEGENDARY", "レジェンダリー", 500, 1000, 1001, 1550, 1, "", false),
                        new CodexEntry("GODLIKE", "ゴッド", 1000, 1550, 1551, 1900, 0, "", false),
                        new CodexEntry("MORIMORI", "かんたもりもり", 1500, 1850, 1851, 2048, 0, "", false),
                        new CodexEntry("GOKUJO", "極上", 0, 0, 0, 0, 1, "", false),
                        new CodexEntry("GOKUJO", "極上限定グッズ", 0, 0, 0, 0, 0, "demo_gokujo_goods", true),
                        new CodexEntry("GOKUJO", "極上限定フィギュア", 0, 0, 0, 0, 0, "demo_gokujo_figure", true),
                        new CodexEntry("GOKUJO", "極上限定ポスター", 0, 0, 0, 0, 0, "demo_gokujo_poster", false),
                        new CodexEntry("GOKUJO", "極上限定タペストリー", 0, 0, 0, 0, 0, "demo_gokujo_tapestry", false));
        List<BandHint> demoHints = new ArrayList<>();
        for (CodexEntry c : demoCodex) {
            if (c.gokujoPrizeId().isEmpty() && c.mainMax() > 0) {
                demoHints.add(
                        new BandHint(c.rarity(), c.mainMin(), c.mainMax(), c.upsideMin(), c.upsideMax()));
            }
        }
        snapshot = snapshot.withB279Tail(true, demoHistory, demoCodex, true, 2048, demoHints);
        activeTab = StageTab.HISTORY_CODEX;
        codexPageSelected = false;
        historyPage = 0;
        codexPage = 0;
        juice.clearToIdle();
        showLocalNotice("★ 履歴・図鑑デモ表示（DEMO_VISUAL_ONLY）");
        if (layout != null && (historyTabBtn == null || !layout.tabPresent())) {
            rebuildWidgets();
            return;
        }
        syncWidgets();
    }

    // ======================== Utilities ========================

    private static int buy5BatchCount(GachaSnapshot snap) {
        if (snap == null) {
            return 5;
        }
        if (snap.dailyCap() <= 0) {
            return 5;
        }
        int remaining = Math.max(0, snap.dailyCap() - snap.dailyBought());
        return Math.min(5, remaining);
    }

    private String activeSelectedRarity() {
        // Evaluate pending first: raritySelectionPending() may expire/clear the field.
        boolean pendingActive = raritySelectionPending();
        String snapshotSelected = snapshot == null ? "" : snapshot.selectedRarity();
        return PureRules.activeRarity(pendingRaritySelection, pendingActive, snapshotSelected);
    }

    /**
     * B-279 B-1 (GUX03) / Fix-5: true while an optimistic rarity switch awaits its causally
     * matching server echo. On the {@code PureRules.PENDING_RARITY_TIMEOUT_MS} timeout the
     * pending selection is explicitly reverted to the last confirmed snapshot {@code
     * selectedRarity} (the paid actions stay locked until then, never released by the
     * unconfirmed rarity) and the revert notice is shown once; old servers never echo, so
     * their pending selection always ends here and only the confirmed selection stays valid.
     */
    private boolean raritySelectionPending() {
        if (pendingRaritySelection == null || pendingRaritySelection.isEmpty()) {
            return false;
        }
        if (PureRules.pendingExpired(pendingRaritySinceMs, System.currentTimeMillis())) {
            // Revert only applies while the same connection/generation the press was sent
            // under is still current; a generation change already discards via snapshot.
            GachaClientState clientState = GachaClientState.get();
            boolean sameGeneration =
                    !PureRules.pendingGenerationMismatch(
                            pendingRarityEpoch,
                            pendingRarityScreenGen,
                            clientState.activeConnectionEpoch(),
                            clientState.actionScreenGen());
            clearPendingRaritySelection();
            if (sameGeneration) {
                showLocalNotice("選択の確認が取れませんでした — 直前の選択に戻します");
            }
            return false;
        }
        return true;
    }

    /**
     * B-279 B-1 (GUX03) / Fix-5: ticket-pill click sends {@code SELECT_RARITY} carrying a
     * fresh request id and records the pending selection (rarity + request id + connection
     * epoch + screen generation captured before the send) only when the send succeeded.
     * Paid/session actions stay locked (see {@link #syncWidgets()}) until the causally
     * matching server echo arrives ({@link #onSnapshotUpdated}) or the 2s timeout reverts to
     * the last confirmed snapshot selection. A failed send clears any pending selection and
     * shows the reason.
     */
    private void requestRaritySelection(String rarity) {
        if (rarity == null || rarity.isBlank()) {
            return;
        }
        if (juice.phase() == Phase.REVEAL) {
            juice.clearToIdle();
        }
        GachaClientState clientState = GachaClientState.get();
        long pressEpoch = clientState.activeConnectionEpoch();
        long pressScreenGen = clientState.actionScreenGen();
        GachaNetworking.SelectSendResult sent = GachaNetworking.selectRarityWithRequestId(rarity);
        GachaNetworking.SendResult result = sent == null ? null : sent.result();
        boolean sendOk = result != null && result.isOk();
        if (sendOk) {
            pendingRaritySelection = rarity;
            pendingRarityRequestId = sent.requestId();
            pendingRarityEpoch = pressEpoch;
            pendingRarityScreenGen = pressScreenGen;
            pendingRaritySinceMs = System.currentTimeMillis();
            playUiSound("minecraft:ui.button.click", 0.45f, 1.30f);
        } else {
            if (PureRules.shouldClearPendingAfterSend(sendOk)) {
                clearPendingRaritySelection();
            }
            showLocalNotice(result == null ? "送信に失敗しました" : result.noticeJa());
        }
        syncWidgets();
    }

    /**
     * B-279 B-6 (GUX09): plays the operation sound only when the send actually succeeded; on
     * failure shows the Japanese reason in the notice strip instead of sounding as if the
     * operation worked.
     */
    private void dispatchPaidAction(
            Supplier<GachaNetworking.SendResult> send, String soundId, float volume, float pitch) {
        GachaNetworking.SendResult result = send.get();
        if (result != null && result.isOk()) {
            playUiSound(soundId, volume, pitch);
        } else {
            showLocalNotice(result == null ? "送信に失敗しました" : result.noticeJa());
        }
    }

    /** Shows a screen-local notice (send failures etc.) above the server notice for a few seconds. */
    private void showLocalNotice(String message) {
        localNoticeOverride = message == null ? "" : message;
        localNoticeExpiresAtMs = System.currentTimeMillis() + 4_000L;
    }

    /** B-279 B-8 (EC94): band hint from the live server config when sent, legacy wording otherwise. */
    private String bandHintJa(String rarity) {
        if (snapshot == null) {
            return GachaSnapshot.rarityBandHintJa(rarity);
        }
        return snapshot.rarityBandHintJaFromConfig(rarity);
    }

    /** Switches to the history/codex tab on the given sub-page (false = history, true = codex). */
    private void selectHistoryCodexTab(boolean codexPage) {
        activeTab = StageTab.HISTORY_CODEX;
        codexPageSelected = codexPage;
        localNoticeOverride = "";
        juice.clearToIdle();
        playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
        syncWidgets();
    }

    private static List<TicketStock> effectiveTickets(GachaSnapshot snap) {
        if (snap != null && !snap.tickets().isEmpty()) {
            return snap.tickets();
        }
        return List.of(
                new TicketStock("DIRT", "ダート", 0, 0x8B7355),
                new TicketStock("POTETO", "ポテト", 0, 0xE8C84A),
                new TicketStock("COMMON", "コモン", 0, 0xB8C0CC),
                new TicketStock("UNCOMMON", "アンコモン", 0, 0x55FF55),
                new TicketStock("RARE", "レア", 0, 0x55FFFF),
                new TicketStock("EPIC", "エピック", 0, 0xE066FF),
                new TicketStock("ULTIMATE", "アルティメット", 0, 0xAA44FF),
                new TicketStock("LEGENDARY", "レジェンダリー", 0, 0xFFAA00),
                new TicketStock("GODLIKE", "ゴッド", 0, 0x00D4D4),
                new TicketStock("MORIMORI", "かんたもりもり", 0, 0x32CD32),
                new TicketStock("GOKUJO", "極上", 0, 0xFF4455));
    }

    private static ItemStack ticketPedestalIcon(String rarity) {
        String norm = rarity == null ? "COMMON" : rarity.trim().toUpperCase(Locale.ROOT);
        Item item =
                switch (norm) {
                    case "GOKUJO" -> Items.NETHER_STAR;
                    case "MORIMORI" -> Items.ENCHANTED_GOLDEN_APPLE;
                    case "GODLIKE" -> Items.HEART_OF_THE_SEA;
                    case "LEGENDARY" -> Items.TOTEM_OF_UNDYING;
                    case "ULTIMATE" -> Items.DRAGON_BREATH;
                    case "EPIC" -> Items.AMETHYST_SHARD;
                    case "RARE" -> Items.DIAMOND;
                    case "UNCOMMON" -> Items.EMERALD;
                    case "POTETO" -> Items.BAKED_POTATO;
                    case "DIRT" -> Items.DIRT;
                    default -> Items.PAPER;
                };
        ItemStack stack = new ItemStack(item);
        if ("GOKUJO".equals(norm) || "GODLIKE".equals(norm) || "EPIC".equals(norm) || "ULTIMATE".equals(norm)) {
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
        }
        return stack;
    }

    private static ItemStack resolveItemStack(String material, int amount) {
        int safeAmt = Math.max(1, Math.min(64, amount));
        if (material == null || material.isBlank()) {
            return new ItemStack(Items.PAPER, safeAmt);
        }
        String norm = material.trim().toLowerCase(Locale.ROOT);
        Identifier id = norm.contains(":") ? Identifier.tryParse(norm) : Identifier.tryBuild("minecraft", norm);
        if (id == null) {
            return new ItemStack(Items.PAPER, safeAmt);
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.PAPER);
        if (item == Items.AIR) {
            item = Items.PAPER;
        }
        return new ItemStack(item, safeAmt);
    }

    private static ChatFormatting tierChatColor(String tier) {
        if (tier == null) {
            return ChatFormatting.GRAY;
        }
        return switch (tier.trim().toUpperCase(Locale.ROOT)) {
            case "GOKUJO" -> ChatFormatting.RED;
            case "MYTHIC" -> ChatFormatting.LIGHT_PURPLE;
            case "LEGENDARY" -> ChatFormatting.GOLD;
            case "EPIC" -> ChatFormatting.DARK_PURPLE;
            case "RARE" -> ChatFormatting.AQUA;
            case "UNCOMMON" -> ChatFormatting.GREEN;
            default -> ChatFormatting.GRAY;
        };
    }

    private void drawCenteredText(
            GuiGraphicsExtractor g, String text, int centerX, int y, int argb, boolean shadow) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int textW = font.width(text);
        int cx = clampedStageCenterX(centerX, textW);
        g.text(font, text, cx - textW / 2, y, argb, shadow);
    }

    /** Stage-local centered-text clamp (design: cx into S_safe by half text width). */
    private int clampedStageCenterX(int rawCx, int textW) {
        if (layout == null || stageW <= 0) {
            return rawCx;
        }
        return GachaLayoutMath.clampCenterX(layout, rawCx, textW);
    }

    private void drawCenteredScaledText(
            GuiGraphicsExtractor g,
            String text,
            int centerX,
            int y,
            float scale,
            int argb,
            boolean shadow) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int scaledW = Math.round(font.width(text) * scale);
        int cx = clampedStageCenterX(centerX, scaledW);
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(cx - scaledW * 0.5f, y);
            pose.scale(scale, scale);
            g.text(font, text, 0, 0, argb, shadow);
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

    private String trim(String text, int maxWidth) {
        if (text == null || maxWidth <= 4) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return ellipsis;
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }

    private void playUiSound(String soundId, float volume, float pitch) {
        if (minecraft == null || minecraft.getSoundManager() == null || soundId == null || soundId.isBlank()) {
            return;
        }
        Identifier id = Identifier.tryParse(soundId);
        if (id == null) {
            return;
        }
        SoundEvent ev = BuiltInRegistries.SOUND_EVENT.getOptional(id).orElse(null);
        if (ev != null) {
            minecraft.getSoundManager().play(SimpleSoundInstance.forUI(ev, pitch, volume));
        }
    }

    private static int withAlpha(int argb, int alpha) {
        return ((Math.max(0, Math.min(255, alpha))) << 24) | (argb & 0x00FFFFFF);
    }

    private static int brightenForDark(int argb) {
        int r = Math.min(255, ((argb >>> 16) & 0xFF) + 45);
        int g = Math.min(255, ((argb >>> 8) & 0xFF) + 45);
        int b = Math.min(255, (argb & 0xFF) + 45);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int blendArgb(int a, int b, float t) {
        float u = Math.max(0f, Math.min(1f, t));
        int ar = (a >>> 16) & 0xFF;
        int ag = (a >>> 8) & 0xFF;
        int ab = a & 0xFF;
        int br = (b >>> 16) & 0xFF;
        int bg = (b >>> 8) & 0xFF;
        int bb = b & 0xFF;
        int rr = Math.round(ar + (br - ar) * u);
        int rg = Math.round(ag + (bg - ag) * u);
        int rb = Math.round(ab + (bb - ab) * u);
        return 0xFF000000 | (rr << 16) | (rg << 8) | rb;
    }
}

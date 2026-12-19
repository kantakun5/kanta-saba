package dev.fugu.gacha;

import java.util.Locale;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.format.NamedTextColor;

/**
 * Pure presentation math for the held-ticket ceremony (B-291/B-292): big on-screen text
 * reveals the item, enchant and level in three steps (the level step is teased briefly
 * before it is revealed), then the result. The floating 3D display and the chat click
 * buttons are described by the constants/pure helpers here.
 *
 * <p>Every value here is deterministic and Bukkit-state free so unit tests can pin the
 * timeline, colours and wording without a server. The draw itself never depends on this
 * class — it only describes how the already-fixed result is presented.
 */
public final class GachaReelCeremony {
    private GachaReelCeremony() {}

    /** Disclosure step revealed by the big on-screen title, in order. */
    public enum Step {
        ITEM,
        ENCHANT,
        LEVEL
    }

    public static final String OPENING_TITLE = "✦ ガチャ開封 ✦";
    public static final String SPINNING_BAR_TEXT = "✦ ガチャ抽選中…";
    public static final String STEP_ITEM_LABEL = "① アイテム";
    public static final String STEP_ENCHANT_LABEL = "② エンチャント";
    public static final String STEP_LEVEL_LABEL = "③ レベル";
    public static final String STEP_ITEM_BAR = "① アイテム確定";
    public static final String STEP_ENCHANT_BAR = "② エンチャント確定";
    public static final String STEP_LEVEL_BAR = "③ レベル確定";

    /** Level-tease (溜め) big-title value shown before {@code Lv.<level>} is revealed. */
    public static final String LEVEL_TEASE_TITLE = "…";

    /** Boss-bar text while the level step is teased ({@code ③ レベル抽選中…}). */
    public static final String LEVEL_TEASE_BAR = "③ レベル抽選中…";

    /** Scale of the floating 3D item display shown in front of the player. */
    public static final float DISPLAY_SCALE = 2.2f;

    /** Vertical bob amplitude (blocks) of the floating 3D item display. */
    public static final double DISPLAY_BOB_AMPLITUDE = 0.10;

    /** Bob period (ticks) of the floating 3D item display. */
    public static final int DISPLAY_BOB_PERIOD_TICKS = 28;

    /** Chat click-button command for accepting the revealed result. */
    public static final String CMD_ACCEPT = "/gacha accept";

    /** Chat click-button command for opening the reroll menu (no argument). */
    public static final String CMD_REROLL = "/gacha reroll";

    /** Chat click-button command for cancelling the reroll menu. */
    public static final String CMD_REROLL_CANCEL = "/gacha reroll cancel";

    public static final int MAX_TICKS = 60;
    private static final int MAX_SUBTITLE_LENGTH = 48;
    private static final int MAX_STEP_LENGTH = 24;
    private static final int MAX_CHAT_LENGTH = 96;

    /**
     * One ceremony timeline. Invariant:
     * {@code 0 <= itemReveal < enchantReveal < levelTease < levelReveal < finishTick
     * < totalTicks <= 60} with {@code totalTicks} in {@code 1..60}.
     */
    public record Timeline(
            GachaTicketItems.Rarity rarity,
            boolean upside,
            boolean pityForced,
            boolean freeSpin,
            int totalTicks,
            int itemReveal,
            int enchantReveal,
            int levelTease,
            int levelReveal,
            int finishTick,
            boolean dramatic,
            int fanfareBeats,
            int particleBurst) {

        public Timeline {
            if (rarity == null) {
                rarity = GachaTicketItems.Rarity.DIRT;
            }
            if (totalTicks < 1 || totalTicks > MAX_TICKS) {
                throw new IllegalArgumentException("totalTicks out of range: " + totalTicks);
            }
            if (!(0 <= itemReveal && itemReveal < enchantReveal && enchantReveal < levelTease
                    && levelTease < levelReveal && levelReveal < finishTick
                    && finishTick < totalTicks)) {
                throw new IllegalArgumentException("reveal ticks out of order");
            }
            if (fanfareBeats < 0 || particleBurst < 0) {
                throw new IllegalArgumentException("counts must not be negative");
            }
        }
    }

    /** Normal 44 ticks / high 54 / supreme 60 (design §2). Null rarity falls back to DIRT. */
    public static Timeline timelineFor(
            GachaTicketItems.Rarity rarity, boolean upside, boolean pityForced, boolean freeSpin) {
        GachaTicketItems.Rarity r = rarity == null ? GachaTicketItems.Rarity.DIRT : rarity;
        boolean epic = isEpicOrAbove(r);
        boolean supreme =
                r == GachaTicketItems.Rarity.LEGENDARY
                        || r == GachaTicketItems.Rarity.GODLIKE
                        || r == GachaTicketItems.Rarity.MORIMORI
                        || r == GachaTicketItems.Rarity.GOKUJO
                        || (epic && upside);
        boolean high = epic || upside || pityForced || freeSpin;
        int total = supreme ? 60 : high ? 54 : 44;
        int levelReveal = supreme ? 44 : high ? 38 : 34;
        return new Timeline(
                r,
                upside,
                pityForced,
                freeSpin,
                total,
                8,
                17,
                26,
                levelReveal,
                total - 1,
                total >= 54,
                fanfareBeats(r, upside),
                particleBurst(r, upside, pityForced));
    }

    /**
     * Vertical bob offset (blocks) of the floating 3D display at {@code tick}:
     * {@code sin(tick * 2π / 28) * 0.10} — 0 at tick 0, peak {@code +0.10} at tick 7,
     * period 28 ticks.
     */
    public static double displayBobOffset(int tick) {
        return Math.sin(tick * (2.0 * Math.PI / DISPLAY_BOB_PERIOD_TICKS))
                * DISPLAY_BOB_AMPLITUDE;
    }

    /**
     * Chat click-button command for one reroll mode ({@code /gacha reroll full} etc.).
     * A null mode reads as the bare menu command {@link #CMD_REROLL}.
     */
    public static String rerollCommand(GachaRerollMode mode) {
        if (mode == null) {
            return CMD_REROLL;
        }
        return "/gacha reroll " + mode.name().toLowerCase(Locale.ROOT);
    }

    /**
     * Big-title value for one disclosure step: the item/enchant name (trimmed to 24 chars,
     * null/blank reads as {@code ？}) or {@code Lv.<level>} for the level step.
     */
    public static String stepTitle(Step step, String itemName, String enchantName, int level) {
        Step s = step == null ? Step.ITEM : step;
        return switch (s) {
            case ITEM -> trimStepValue(itemName);
            case ENCHANT -> trimStepValue(enchantName);
            case LEVEL -> "Lv." + Math.max(0, level);
        };
    }

    /** Subtitle label for one step ({@code ① アイテム} / {@code ② エンチャント} / {@code ③ レベル}). */
    public static String stepLabel(Step step) {
        Step s = step == null ? Step.ITEM : step;
        return switch (s) {
            case ITEM -> STEP_ITEM_LABEL;
            case ENCHANT -> STEP_ENCHANT_LABEL;
            case LEVEL -> STEP_LEVEL_LABEL;
        };
    }

    /** Boss-bar text once a step is revealed ({@code ① アイテム確定} etc.). */
    public static String stepBarText(Step step) {
        Step s = step == null ? Step.ITEM : step;
        return switch (s) {
            case ITEM -> STEP_ITEM_BAR;
            case ENCHANT -> STEP_ENCHANT_BAR;
            case LEVEL -> STEP_LEVEL_BAR;
        };
    }

    /** Big-title value colour per step: item WHITE, enchant AQUA, level GOLD. */
    public static NamedTextColor stepValueColor(Step step) {
        Step s = step == null ? Step.ITEM : step;
        return switch (s) {
            case ITEM -> NamedTextColor.WHITE;
            case ENCHANT -> NamedTextColor.AQUA;
            case LEVEL -> NamedTextColor.GOLD;
        };
    }

    /** Step subtitle label colour (always GOLD). */
    public static NamedTextColor stepLabelColor(Step step) {
        return NamedTextColor.GOLD;
    }

    private static String trimStepValue(String value) {
        String text = value == null || value.isBlank() ? "？" : value.trim();
        if (text.length() > MAX_STEP_LENGTH) {
            text = text.substring(0, MAX_STEP_LENGTH - 1) + "…";
        }
        return text;
    }

    public static boolean isEpicOrAbove(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return false;
        }
        return switch (rarity) {
            case EPIC, ULTIMATE, LEGENDARY, GODLIKE, MORIMORI, GOKUJO -> true;
            default -> false;
        };
    }

    /** Existing per-rarity fanfare beats (mirrors the long-standing {@code GachaFx} table). */
    public static int fanfareBeats(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return 2;
        }
        return switch (rarity) {
            case EPIC -> 3;
            case ULTIMATE -> 4;
            case LEGENDARY -> 5;
            case GODLIKE -> 6;
            case MORIMORI -> 8;
            case GOKUJO -> 10;
            default -> 2;
        };
    }

    /** Upside adds 2 beats; the total is capped at 12 (GOKUJO ceiling). */
    public static int fanfareBeats(GachaTicketItems.Rarity rarity, boolean upside) {
        int beats = fanfareBeats(rarity) + (upside ? 2 : 0);
        return Math.min(12, beats);
    }

    public static int particleBurst(GachaTicketItems.Rarity rarity, boolean upside) {
        return particleBurst(rarity, upside, false);
    }

    /** Per-rarity burst size; upside and pity-forced hits add 8. */
    public static int particleBurst(
            GachaTicketItems.Rarity rarity, boolean upside, boolean pityForced) {
        int base;
        if (rarity == null) {
            base = 16;
        } else {
            base =
                    switch (rarity) {
                        case RARE -> 20;
                        case EPIC -> 28;
                        case ULTIMATE -> 32;
                        case LEGENDARY -> 40;
                        case GODLIKE -> 44;
                        case MORIMORI -> 48;
                        case GOKUJO -> 60;
                        default -> 16;
                    };
        }
        return base + ((upside || pityForced) ? 8 : 0);
    }

    public static NamedTextColor titleColor(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return NamedTextColor.WHITE;
        }
        return switch (rarity) {
            case UNCOMMON, MORIMORI -> NamedTextColor.GREEN;
            case RARE -> NamedTextColor.AQUA;
            case EPIC -> NamedTextColor.LIGHT_PURPLE;
            case ULTIMATE -> NamedTextColor.DARK_PURPLE;
            case LEGENDARY -> NamedTextColor.GOLD;
            case GODLIKE -> NamedTextColor.DARK_AQUA;
            case GOKUJO -> NamedTextColor.RED;
            default -> NamedTextColor.WHITE;
        };
    }

    /** Boss-bar colour mapped from the rarity tier ({@code BossBar.Color} has no GRAY, so low tiers use WHITE). */
    public static BossBar.Color bossBarColor(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return BossBar.Color.WHITE;
        }
        return switch (rarity) {
            case UNCOMMON, MORIMORI -> BossBar.Color.GREEN;
            case RARE, GODLIKE -> BossBar.Color.BLUE;
            case EPIC, ULTIMATE -> BossBar.Color.PURPLE;
            case LEGENDARY -> BossBar.Color.YELLOW;
            case GOKUJO -> BossBar.Color.RED;
            default -> BossBar.Color.WHITE;
        };
    }

    public static NamedTextColor resultTitleColor(
            GachaTicketItems.Rarity rarity, boolean upside, boolean pityForced) {
        if (rarity == GachaTicketItems.Rarity.GOKUJO) {
            return NamedTextColor.RED;
        }
        if (pityForced) {
            return NamedTextColor.GOLD;
        }
        return titleColor(rarity);
    }

    /**
     * Result title naming the rarity plainly (no decoration): both flags read
     * {@code 天井発動・上振れ！}, pity alone {@code 天井発動！}, upside alone
     * {@code 上振れ！}, otherwise {@code 開封！}. GOKUJO follows the same rule.
     */
    public static String resultTitle(
            GachaTicketItems.Rarity rarity, boolean upside, boolean pityForced) {
        GachaTicketItems.Rarity r = rarity == null ? GachaTicketItems.Rarity.DIRT : rarity;
        String label = rarityLabelPlain(r);
        if (pityForced && upside) {
            return label + " 天井発動・上振れ！";
        }
        if (pityForced) {
            return label + " 天井発動！";
        }
        if (upside) {
            return label + " 上振れ！";
        }
        return label + " 開封！";
    }

    /** {@code 景品和名 ／ エンチャント和名 Lv.<level>} plus the free-spin suffix, trimmed when long. */
    public static String resultSubtitle(
            String itemName, String enchantName, int level, boolean freeSpin) {
        String item = itemName == null || itemName.isBlank() ? "？" : itemName.trim();
        String enchant = enchantName == null || enchantName.isBlank() ? "？" : enchantName.trim();
        String text =
                item + " ／ " + enchant + " Lv." + Math.max(0, level) + (freeSpin ? " ／ 無料スピン" : "");
        if (text.length() > MAX_SUBTITLE_LENGTH) {
            text = text.substring(0, MAX_SUBTITLE_LENGTH - 1) + "…";
        }
        return text;
    }

    /**
     * One-line chat record of the result ({@code ✦ <resultTitle> ／ <resultSubtitle>}),
     * capped at 96 chars. 上振れ時は『上振れ！』、天井時は『天井発動！』、両立時は
     * 『天井発動・上振れ！』を含む。
     */
    public static String resultChatLine(
            GachaTicketItems.Rarity rarity,
            boolean upside,
            boolean pityForced,
            String itemName,
            String enchantName,
            int level,
            boolean freeSpin) {
        String text =
                "✦ "
                        + resultTitle(rarity, upside, pityForced)
                        + " ／ "
                        + resultSubtitle(itemName, enchantName, level, freeSpin);
        if (text.length() > MAX_CHAT_LENGTH) {
            text = text.substring(0, MAX_CHAT_LENGTH - 1) + "…";
        }
        return text;
    }

    /** Opening subtitle: {@code <レア和名>チケット 1枚} (plain label supplied by the caller). */
    public static String openingSubtitle(String plainRarityLabel) {
        if (plainRarityLabel == null || plainRarityLabel.isBlank()) {
            return "チケット 1枚";
        }
        return plainRarityLabel.trim() + "チケット 1枚";
    }

    /** Rarity label with legacy {@code §} colour codes stripped; never empty. */
    public static String rarityLabelPlain(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return "？";
        }
        String plain = stripLegacy(rarity.rarityLabel());
        return plain.isBlank() ? "？" : plain;
    }

    /** Real firework count on reveal: low tiers none, EPIC..LEGENDARY 1, GODLIKE/MORIMORI 2, GOKUJO 3. */
    public static int fireworkCount(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return 0;
        }
        return switch (rarity) {
            case EPIC, ULTIMATE, LEGENDARY -> 1;
            case GODLIKE, MORIMORI -> 2;
            case GOKUJO -> 3;
            default -> 0;
        };
    }

    /** Firework primary colour as an RGB int, matched to the rarity tier. */
    public static int fireworkRgb(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return 0xFFFFFF;
        }
        return switch (rarity) {
            case EPIC -> 0xFF55FF;
            case ULTIMATE -> 0xAA00AA;
            case LEGENDARY -> 0xFFAA00;
            case GODLIKE -> 0x00AAAA;
            case MORIMORI -> 0x55FF55;
            case GOKUJO -> 0xFF5555;
            default -> 0xFFFFFF;
        };
    }

    /** Spin progress clamped to {@code [0, 1]}; a non-positive total reads as 0. */
    public static float progress(int tick, int totalTicks) {
        if (totalTicks <= 0) {
            return 0f;
        }
        float value = (float) tick / (float) totalTicks;
        if (value < 0f) {
            return 0f;
        }
        return Math.min(1f, value);
    }

    private static String stripLegacy(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }
}

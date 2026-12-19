package dev.fugu.gacha;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.format.NamedTextColor;

/**
 * Pure presentation math for the held-ticket 3-reel ceremony (B-290).
 *
 * <p>Every value here is deterministic and Bukkit-state free so unit tests can pin the
 * timeline, colours and wording without a server. The draw itself never depends on this
 * class — it only describes how the already-fixed result is presented.
 */
public final class GachaReelCeremony {
    private GachaReelCeremony() {}

    public static final String OPENING_TITLE = "✦ ガチャ開封 ✦";
    public static final String SPINNING_BAR_TEXT = "✦ ガチャ抽選中…";
    public static final String FAKEOUT_START_TITLE = "…何かが光っている…！";
    public static final String FAKEOUT_START_SUBTITLE = "まだ終わらない…";
    public static final String FAKEOUT_UPGRADE_TITLE = "✦ 昇格!! ✦";
    public static final String FAKEOUT_UPGRADE_SUBTITLE = "大当たりの予感…！";

    public static final int MAX_TICKS = 60;
    private static final int MAX_SUBTITLE_LENGTH = 48;

    /**
     * One ceremony timeline. {@code fakeoutStart}/{@code fakeoutUpgrade} are {@code -1}
     * when the tier does not use them. Invariant:
     * {@code 0 <= itemStop < enchantStop < fakeoutStart? < fakeoutUpgrade? < levelStop < totalTicks <= 60}.
     */
    public record Timeline(
            GachaTicketItems.Rarity rarity,
            boolean upside,
            boolean pityForced,
            boolean freeSpin,
            int totalTicks,
            int itemStop,
            int enchantStop,
            int fakeoutStart,
            int fakeoutUpgrade,
            int levelStop,
            boolean fakeout,
            boolean dramatic,
            int fanfareBeats,
            int particleBurst) {

        public Timeline {
            if (rarity == null) {
                rarity = GachaTicketItems.Rarity.DIRT;
            }
            if (totalTicks <= 0 || totalTicks > MAX_TICKS) {
                throw new IllegalArgumentException("totalTicks out of range: " + totalTicks);
            }
            if (!(0 <= itemStop && itemStop < enchantStop && enchantStop < levelStop
                    && levelStop < totalTicks)) {
                throw new IllegalArgumentException("stop ticks out of order");
            }
            if (fakeoutStart >= 0 && !(enchantStop < fakeoutStart && fakeoutStart < levelStop)) {
                throw new IllegalArgumentException("fakeoutStart out of order");
            }
            if (fakeoutUpgrade >= 0
                    && !(fakeoutStart >= 0 && fakeoutStart < fakeoutUpgrade
                            && fakeoutUpgrade < levelStop)) {
                throw new IllegalArgumentException("fakeoutUpgrade out of order");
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
        int fakeStart = total >= 54 ? 36 : -1;
        int fakeUpgrade = total >= 60 ? 44 : -1;
        return new Timeline(
                r,
                upside,
                pityForced,
                freeSpin,
                total,
                16,
                28,
                fakeStart,
                fakeUpgrade,
                total - 1,
                total >= 54,
                total >= 60,
                fanfareBeats(r, upside),
                particleBurst(r, upside, pityForced));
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

    /** Priority: GOKUJO &gt; pity &gt; upside &gt; plain rarity opening. */
    public static String resultTitle(
            GachaTicketItems.Rarity rarity, boolean upside, boolean pityForced) {
        GachaTicketItems.Rarity r = rarity == null ? GachaTicketItems.Rarity.DIRT : rarity;
        if (r == GachaTicketItems.Rarity.GOKUJO) {
            return "✦ 極上開封 ✦";
        }
        if (pityForced) {
            return "✦ 天井発動！ ✦";
        }
        if (upside) {
            return "✦ 上振れ！ ✦";
        }
        return "✦ " + rarityLabelPlain(r) + " 開封！ ✦";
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

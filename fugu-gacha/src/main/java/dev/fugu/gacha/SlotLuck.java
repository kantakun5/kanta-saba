package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Runtime test overrides for slot odds. Production rolls ({@code SlotMath.roll(Random)}) ignore this.
 * Resets on plugin reload — not written to config.
 */
public final class SlotLuck {
    public static final SlotLuck NONE = new SlotLuck(true);
    private static final SlotLuck LIVE = new SlotLuck(false);

    private final boolean frozen;
    private volatile double coinBoost = 1.0;
    private volatile Double coinWinPercent;
    private volatile SlotMath.Symbol forceSymbol;
    private volatile GachaTicketItems.Rarity forceTicket;
    private volatile double ticketBoost = 1.0;
    private volatile Boolean forcePeka;

    private SlotLuck(boolean frozen) {
        this.frozen = frozen;
    }

    static SlotLuck isolated() {
        return new SlotLuck(false);
    }

    public static SlotLuck current() {
        return LIVE;
    }

    public boolean active() {
        return forceSymbol != null
                || forceTicket != null
                || coinBoost != 1.0
                || coinWinPercent != null
                || ticketBoost != 1.0
                || forcePeka != null;
    }

    public double coinBoost() {
        return coinBoost;
    }

    public OptionalDouble coinWinPercent() {
        return coinWinPercent == null ? OptionalDouble.empty() : OptionalDouble.of(coinWinPercent);
    }

    public SlotMath.Symbol forceSymbol() {
        return forceSymbol;
    }

    public GachaTicketItems.Rarity forceTicket() {
        return forceTicket;
    }

    public double ticketBoost() {
        return ticketBoost;
    }

    public Optional<Boolean> forcePeka() {
        return Optional.ofNullable(forcePeka);
    }

    public void reset() {
        if (frozen) {
            return;
        }
        coinBoost = 1.0;
        coinWinPercent = null;
        forceSymbol = null;
        forceTicket = null;
        ticketBoost = 1.0;
        forcePeka = null;
    }

    public List<String> statusLines() {
        List<String> lines = new ArrayList<>();
        if (!active()) {
            lines.add("§7テスト運: §f本番確率（変更なし）");
            lines.add("§8/slot luck x10 | 50% | totem | ticket ultimate | peka | off");
            return lines;
        }
        lines.add("§cテスト運 有効 §8(リロードで解除 / /slot luck off)");
        if (forceSymbol != null) {
            lines.add("§7コイン: §f強制 " + forceSymbol.label() + "×3");
        } else if (coinWinPercent != null) {
            lines.add("§7コイン当たり率: §f" + formatNum(coinWinPercent) + "%");
        } else if (coinBoost != 1.0) {
            lines.add("§7コイン重み: §f×" + formatNum(coinBoost));
        }
        if (forceTicket != null) {
            lines.add("§7チケット: §f強制 " + GachaJaNames.ticketRarity(forceTicket) + "×" + SlotMath.TICKET_PAYOUT);
        } else if (ticketBoost != 1.0) {
            lines.add("§7チケット確率: §f×" + formatNum(ticketBoost));
        }
        if (forcePeka != null) {
            lines.add("§7ペカ: §f" + (forcePeka ? "強制ON" : "強制OFF"));
        }
        return lines;
    }

    public String shortLabel() {
        if (!active()) {
            return "本番";
        }
        List<String> bits = new ArrayList<>();
        if (forceSymbol != null) {
            bits.add("強制" + forceSymbol.label());
        } else if (coinWinPercent != null) {
            bits.add("当たり" + formatNum(coinWinPercent) + "%");
        } else if (coinBoost != 1.0) {
            bits.add("コイン×" + formatNum(coinBoost));
        }
        if (forceTicket != null) {
            bits.add("チケット" + SlotAnnounce.stripSection(GachaJaNames.ticketRarity(forceTicket)));
        } else if (ticketBoost != 1.0) {
            bits.add("チケット×" + formatNum(ticketBoost));
        }
        if (Boolean.TRUE.equals(forcePeka)) {
            bits.add("ペカON");
        } else if (Boolean.FALSE.equals(forcePeka)) {
            bits.add("ペカOFF");
        }
        return String.join(" / ", bits);
    }

    /** Apply /slot luck args (without the {@code luck} token). Returns chat lines. */
    public List<String> apply(String[] args) {
        if (frozen) {
            return List.of("§cこの運テーブルは変更できません");
        }
        if (args == null || args.length == 0) {
            return statusLines();
        }
        String head = args[0].toLowerCase(Locale.ROOT);
        switch (head) {
            case "off", "reset", "live", "normal", "clear" -> {
                reset();
                return List.of("§aテスト運を解除した（本番確率）");
            }
            case "ticket", "tickets", "おまけ" -> {
                return applyTicket(args);
            }
            case "peka", "ペカ" -> {
                return applyPeka(args);
            }
            default -> {
                return applyCoin(head);
            }
        }
    }

    private List<String> applyCoin(String token) {
        Double pct = parsePercent(token);
        if (pct != null) {
            forceSymbol = null;
            coinBoost = 1.0;
            coinWinPercent = clamp(pct, 0.0, 100.0);
            return List.of("§aコイン当たり率を " + formatNum(coinWinPercent) + "% にした（テスト）");
        }
        Double boost = parseBoost(token);
        if (boost != null) {
            forceSymbol = null;
            coinWinPercent = null;
            coinBoost = clamp(boost, 0.01, 10_000.0);
            return List.of("§aコイン当たり重みを ×" + formatNum(coinBoost) + " にした（テスト）");
        }
        Optional<SlotMath.Symbol> symbol = parseSymbol(token);
        if (symbol.isPresent()) {
            forceSymbol = symbol.get();
            coinBoost = 1.0;
            coinWinPercent = null;
            return List.of("§a次から " + forceSymbol.label() + "×3 を強制する（テスト）");
        }
        return List.of(
                "§c不明: " + token,
                "§8/slot luck off | x10 | 50% | totem | ticket ultimate | peka");
    }

    private List<String> applyTicket(String[] args) {
        if (args.length < 2) {
            return List.of("§c/slot luck ticket <レア|x10|off>");
        }
        String token = args[1].toLowerCase(Locale.ROOT);
        if (token.equals("off") || token.equals("reset") || token.equals("clear")) {
            forceTicket = null;
            ticketBoost = 1.0;
            return List.of("§aチケット運を解除した");
        }
        Double boost = parseBoost(token);
        if (boost != null) {
            forceTicket = null;
            ticketBoost = clamp(boost, 0.01, 10_000.0);
            return List.of("§aチケット確率を ×" + formatNum(ticketBoost) + " にした（テスト）");
        }
        Optional<GachaTicketItems.Rarity> rarity = parseTicket(token);
        if (rarity.isPresent()) {
            forceTicket = rarity.get();
            ticketBoost = 1.0;
            return List.of(
                    "§aおまけを "
                            + GachaJaNames.ticketRarity(forceTicket)
                            + "×"
                            + SlotMath.TICKET_PAYOUT
                            + " 強制（テスト）");
        }
        return List.of("§c不明なチケット: " + args[1]);
    }

    private List<String> applyPeka(String[] args) {
        String token = args.length < 2 ? "on" : args[1].toLowerCase(Locale.ROOT);
        switch (token) {
            case "on", "true", "yes", "強制" -> {
                forcePeka = true;
                return List.of("§aペカを強制ONにした（テスト）");
            }
            case "off", "false", "no" -> {
                forcePeka = false;
                return List.of("§aペカを強制OFFにした（テスト）");
            }
            case "auto", "reset", "clear" -> {
                forcePeka = null;
                return List.of("§aペカは通常抽選に戻した");
            }
            default -> {
                return List.of("§c/slot luck peka on|off|auto");
            }
        }
    }

    static Double parsePercent(String raw) {
        if (raw == null || !raw.endsWith("%")) {
            return null;
        }
        try {
            return Double.parseDouble(raw.substring(0, raw.length() - 1).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static Double parseBoost(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.toLowerCase(Locale.ROOT).trim();
        if (s.startsWith("x") || s.startsWith("×")) {
            s = s.substring(1);
        } else if (s.endsWith("x") || s.endsWith("×")) {
            s = s.substring(0, s.length() - 1);
        } else if (s.startsWith("boost")) {
            s = s.substring("boost".length()).trim();
        } else {
            return null;
        }
        if (s.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static Optional<SlotMath.Symbol> parseSymbol(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String s = raw.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
        return switch (s) {
            case "apple", "ringo", "りんご", "リンゴ" -> Optional.of(SlotMath.Symbol.APPLE);
            case "emerald", "emerarudo", "エメラルド" -> Optional.of(SlotMath.Symbol.EMERALD);
            case "bell", "beru", "ベル" -> Optional.of(SlotMath.Symbol.BELL);
            case "firework", "fireworks", "hanabi", "花火" -> Optional.of(SlotMath.Symbol.FIREWORK);
            case "diamond", "dia", "ダイヤ", "ダイヤモンド" -> Optional.of(SlotMath.Symbol.DIAMOND);
            case "gold", "goldblock", "kin", "金", "金ブロック", "きん" -> Optional.of(SlotMath.Symbol.GOLD);
            case "totem", "トーテム" -> Optional.of(SlotMath.Symbol.TOTEM);
            default -> Optional.empty();
        };
    }

    static Optional<GachaTicketItems.Rarity> parseTicket(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        Optional<GachaTicketItems.Rarity> direct = GachaTicketItems.Rarity.parse(raw);
        if (direct.isPresent()) {
            return direct;
        }
        String s = raw.toLowerCase(Locale.ROOT).replace("_", "");
        return switch (s) {
            case "dirt", "ダート" -> Optional.of(GachaTicketItems.Rarity.DIRT);
            case "poteto", "potato", "ポテト" -> Optional.of(GachaTicketItems.Rarity.POTETO);
            case "common", "コモン" -> Optional.of(GachaTicketItems.Rarity.COMMON);
            case "uncommon", "アンコモン" -> Optional.of(GachaTicketItems.Rarity.UNCOMMON);
            case "rare", "レア" -> Optional.of(GachaTicketItems.Rarity.RARE);
            case "epic", "エピック" -> Optional.of(GachaTicketItems.Rarity.EPIC);
            case "ultimate", "アルティメット" -> Optional.of(GachaTicketItems.Rarity.ULTIMATE);
            case "legendary", "レジェンダリー" -> Optional.of(GachaTicketItems.Rarity.LEGENDARY);
            case "godlike", "god", "ゴッド" -> Optional.of(GachaTicketItems.Rarity.GODLIKE);
            case "morimori", "かんたもりもり", "もりもり" -> Optional.of(GachaTicketItems.Rarity.MORIMORI);
            case "gokujo", "極上" -> Optional.of(GachaTicketItems.Rarity.GOKUJO);
            default -> Optional.empty();
        };
    }

    static List<String> tabHints(String[] args) {
        if (args.length <= 1) {
            return List.of(
                    "off",
                    "x10",
                    "x50",
                    "20%",
                    "50%",
                    "100%",
                    "apple",
                    "bell",
                    "gold",
                    "totem",
                    "ticket",
                    "peka");
        }
        String head = args[0].toLowerCase(Locale.ROOT);
        if (head.equals("ticket") || head.equals("tickets") || head.equals("おまけ")) {
            return List.of(
                    "off",
                    "x10",
                    "dirt",
                    "epic",
                    "ultimate",
                    "legendary",
                    "godlike",
                    "morimori");
        }
        if (head.equals("peka") || head.equals("ペカ")) {
            return List.of("on", "off", "auto");
        }
        return List.of();
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static String formatNum(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-9) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format(Locale.ROOT, "%.2f", v);
    }
}

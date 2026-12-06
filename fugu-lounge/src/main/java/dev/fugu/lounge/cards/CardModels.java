package dev.fugu.lounge.cards;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Shared immutable pure-Java card, UNO, game-type, and seat models.
 */
public final class CardModels {
    private CardModels() {}

    public enum CardGameType {
        UNO("UNO", 2, 6, false),
        DAIFUGO("大富豪", 2, 6, false),
        OLD_MAID("ババ抜き", 2, 6, false),
        SEVENS("7並べ", 2, 6, false),
        SPEED("スピード", 2, 2, false),
        TEXAS_HOLDEM("テキサスホールデム", 2, 6, true);

        private final String displayNameJp;
        private final int minPlayers;
        private final int maxPlayers;
        private final boolean pokerTable;

        CardGameType(String displayNameJp, int minPlayers, int maxPlayers, boolean pokerTable) {
            this.displayNameJp = displayNameJp;
            this.minPlayers = minPlayers;
            this.maxPlayers = maxPlayers;
            this.pokerTable = pokerTable;
        }

        public String displayNameJp() {
            return displayNameJp;
        }

        public int minPlayers() {
            return minPlayers;
        }

        public int maxPlayers() {
            return maxPlayers;
        }

        public boolean isPokerTable() {
            return pokerTable;
        }
    }

    public enum BotDifficulty {
        EASY,
        NORMAL,
        HARD
    }

    public enum Suit {
        SPADE('S', "♠"),
        HEART('H', "♥"),
        DIAMOND('D', "♦"),
        CLUB('C', "♣");

        private final char code;
        private final String symbol;

        Suit(char code, String symbol) {
            this.code = code;
            this.symbol = symbol;
        }

        public char code() {
            return code;
        }

        public String symbol() {
            return symbol;
        }

        public static Suit fromCode(char ch) {
            char upper = Character.toUpperCase(ch);
            for (Suit suit : values()) {
                if (suit.code == upper) {
                    return suit;
                }
            }
            throw new IllegalArgumentException("Unknown suit code: " + ch);
        }
    }

    public enum Rank {
        TWO(2, "2"),
        THREE(3, "3"),
        FOUR(4, "4"),
        FIVE(5, "5"),
        SIX(6, "6"),
        SEVEN(7, "7"),
        EIGHT(8, "8"),
        NINE(9, "9"),
        TEN(10, "T"),
        JACK(11, "J"),
        QUEEN(12, "Q"),
        KING(13, "K"),
        ACE(14, "A");

        private final int value;
        private final String code;

        Rank(int value, String code) {
            this.value = value;
            this.code = code;
        }

        public int value() {
            return value;
        }

        public String code() {
            return code;
        }

        /** Returns 1 for Ace and 2..13 for 2..K (used in 7並べ). */
        public int sevensValue() {
            return this == ACE ? 1 : value;
        }

        /** Returns 0 for 3 up to 12 for 2 (standard Daifugo order). */
        public int daifugoOrder() {
            return (value - 3 + 13) % 13;
        }

        public static Rank fromCode(String raw) {
            Objects.requireNonNull(raw, "raw");
            String upper = raw.trim().toUpperCase(Locale.ROOT);
            for (Rank rank : values()) {
                if (rank.code.equals(upper)) {
                    return rank;
                }
            }
            if ("10".equals(upper)) {
                return TEN;
            }
            throw new IllegalArgumentException("Unknown rank code: " + raw);
        }
    }

    public enum JokerKind {
        NONE,
        RED,
        BLACK
    }

    public record PlayingCard(Suit suit, Rank rank, JokerKind jokerKind) {
        public PlayingCard {
            Objects.requireNonNull(jokerKind, "jokerKind");
            if (jokerKind == JokerKind.NONE) {
                Objects.requireNonNull(suit, "suit");
                Objects.requireNonNull(rank, "rank");
            } else if (suit != null || rank != null) {
                throw new IllegalArgumentException("Joker card must have null suit and rank");
            }
        }

        public static PlayingCard of(Suit suit, Rank rank) {
            return new PlayingCard(suit, rank, JokerKind.NONE);
        }

        public static PlayingCard redJoker() {
            return new PlayingCard(null, null, JokerKind.RED);
        }

        public static PlayingCard blackJoker() {
            return new PlayingCard(null, null, JokerKind.BLACK);
        }

        public boolean isJoker() {
            return jokerKind != JokerKind.NONE;
        }

        public String code() {
            return switch (jokerKind) {
                case RED -> "JR";
                case BLACK -> "JB";
                case NONE -> "" + suit.code() + rank.code();
            };
        }

        public String displayName() {
            return switch (jokerKind) {
                case RED -> "JOKER(赤)";
                case BLACK -> "JOKER(黒)";
                case NONE -> suit.symbol() + (rank == Rank.TEN ? "10" : rank.code());
            };
        }

        public static PlayingCard parse(String code) {
            Objects.requireNonNull(code, "code");
            String norm = code.trim().toUpperCase(Locale.ROOT);
            if ("JR".equals(norm)) {
                return redJoker();
            }
            if ("JB".equals(norm)) {
                return blackJoker();
            }
            if (norm.length() < 2) {
                throw new IllegalArgumentException("Invalid playing card code: " + code);
            }
            Suit suit = Suit.fromCode(norm.charAt(0));
            Rank rank = Rank.fromCode(norm.substring(1));
            return of(suit, rank);
        }

        public static List<PlayingCard> standardDeck52() {
            List<PlayingCard> deck = new ArrayList<>(52);
            for (Suit suit : Suit.values()) {
                for (Rank rank : Rank.values()) {
                    deck.add(of(suit, rank));
                }
            }
            return Collections.unmodifiableList(deck);
        }

        public static List<PlayingCard> standardDeck53() {
            List<PlayingCard> deck = new ArrayList<>(53);
            deck.addAll(standardDeck52());
            deck.add(redJoker());
            return Collections.unmodifiableList(deck);
        }

        public static List<PlayingCard> standardDeck54() {
            List<PlayingCard> deck = new ArrayList<>(54);
            deck.addAll(standardDeck52());
            deck.add(redJoker());
            deck.add(blackJoker());
            return Collections.unmodifiableList(deck);
        }
    }

    public enum UnoColor {
        RED('R', "赤"),
        BLUE('B', "青"),
        GREEN('G', "緑"),
        YELLOW('Y', "黄"),
        WILD('W', "ワイルド");

        private final char code;
        private final String displayNameJp;

        UnoColor(char code, String displayNameJp) {
            this.code = code;
            this.displayNameJp = displayNameJp;
        }

        public char code() {
            return code;
        }

        public String displayNameJp() {
            return displayNameJp;
        }

        public boolean isColored() {
            return this != WILD;
        }

        public static List<UnoColor> standardColors() {
            return List.of(RED, BLUE, GREEN, YELLOW);
        }

        public static UnoColor fromCode(char ch) {
            char upper = Character.toUpperCase(ch);
            for (UnoColor c : values()) {
                if (c.code == upper) {
                    return c;
                }
            }
            throw new IllegalArgumentException("Unknown UNO color code: " + ch);
        }
    }

    public enum UnoValue {
        ZERO("0", 0),
        ONE("1", 1),
        TWO("2", 2),
        THREE("3", 3),
        FOUR("4", 4),
        FIVE("5", 5),
        SIX("6", 6),
        SEVEN("7", 7),
        EIGHT("8", 8),
        NINE("9", 9),
        SKIP("SK", 20),
        REVERSE("RV", 20),
        DRAW_TWO("D2", 20),
        WILD("WD", 50),
        WILD_DRAW_FOUR("W4", 50);

        private final String code;
        private final int points;

        UnoValue(String code, int points) {
            this.code = code;
            this.points = points;
        }

        public String code() {
            return code;
        }

        public int points() {
            return points;
        }

        public boolean isWild() {
            return this == WILD || this == WILD_DRAW_FOUR;
        }

        public boolean isAction() {
            return this == SKIP || this == REVERSE || this == DRAW_TWO || isWild();
        }

        public static UnoValue fromCode(String raw) {
            Objects.requireNonNull(raw, "raw");
            String upper = raw.trim().toUpperCase(Locale.ROOT);
            for (UnoValue v : values()) {
                if (v.code.equals(upper)) {
                    return v;
                }
            }
            throw new IllegalArgumentException("Unknown UNO value code: " + raw);
        }
    }

    public record UnoCard(UnoColor color, UnoValue value) {
        public UnoCard {
            Objects.requireNonNull(color, "color");
            Objects.requireNonNull(value, "value");
            if (value.isWild() && color != UnoColor.WILD) {
                throw new IllegalArgumentException("Wild card must have UnoColor.WILD");
            }
            if (!value.isWild() && color == UnoColor.WILD) {
                throw new IllegalArgumentException("Non-wild card cannot have UnoColor.WILD");
            }
        }

        public String code() {
            return "U:" + color.code() + value.code();
        }

        public static UnoCard parse(String code) {
            Objects.requireNonNull(code, "code");
            String norm = code.trim().toUpperCase(Locale.ROOT);
            if (!norm.startsWith("U:") || norm.length() < 4) {
                throw new IllegalArgumentException("Invalid UNO card code: " + code);
            }
            UnoColor color = UnoColor.fromCode(norm.charAt(2));
            UnoValue value = UnoValue.fromCode(norm.substring(3));
            return new UnoCard(color, value);
        }

        public static List<UnoCard> officialDeck108() {
            List<UnoCard> deck = new ArrayList<>(108);
            for (UnoColor color : UnoColor.standardColors()) {
                deck.add(new UnoCard(color, UnoValue.ZERO));
                UnoValue[] doubled = {
                    UnoValue.ONE, UnoValue.TWO, UnoValue.THREE, UnoValue.FOUR,
                    UnoValue.FIVE, UnoValue.SIX, UnoValue.SEVEN, UnoValue.EIGHT,
                    UnoValue.NINE, UnoValue.SKIP, UnoValue.REVERSE, UnoValue.DRAW_TWO
                };
                for (UnoValue v : doubled) {
                    deck.add(new UnoCard(color, v));
                    deck.add(new UnoCard(color, v));
                }
            }
            for (int i = 0; i < 4; i++) {
                deck.add(new UnoCard(UnoColor.WILD, UnoValue.WILD));
                deck.add(new UnoCard(UnoColor.WILD, UnoValue.WILD_DRAW_FOUR));
            }
            return Collections.unmodifiableList(deck);
        }
    }

    public record SeatPlayer(UUID id, String name, boolean bot, BotDifficulty botDifficulty) {
        public SeatPlayer {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            if (name.isBlank()) {
                throw new IllegalArgumentException("name must not be blank");
            }
            if (bot && botDifficulty == null) {
                botDifficulty = BotDifficulty.NORMAL;
            }
        }

        public static SeatPlayer human(UUID id, String name) {
            return new SeatPlayer(id, name, false, null);
        }

        public static SeatPlayer bot(String name, BotDifficulty difficulty) {
            return new SeatPlayer(UUID.nameUUIDFromBytes(("bot:" + name).getBytes()), name, true, difficulty);
        }
    }
}

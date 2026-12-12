package dev.fugu.lounge.blackjack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure-Java playing card representation for Fugu Lounge 3D Blackjack tables.
 * Model IDs strictly follow the B-216 resource-pack contract:
 * {@code bj_card_{s,h,d,c}_{a,2,3,4,5,6,7,8,9,t,j,q,k}} and {@value #MODEL_BACK}.
 */
public record BlackjackCard(Suit suit, Rank rank) {
    public static final String MODEL_BACK = "bj_card_back";
    public static final int DECK_SIZE = 52;

    public BlackjackCard {
        Objects.requireNonNull(suit, "suit");
        Objects.requireNonNull(rank, "rank");
    }

    public enum Suit {
        SPADES("s", "♠", false),
        HEARTS("h", "♥", true),
        DIAMONDS("d", "♦", true),
        CLUBS("c", "♣", false);

        private final String code;
        private final String symbol;
        private final boolean red;

        Suit(String code, String symbol, boolean red) {
            this.code = code;
            this.symbol = symbol;
            this.red = red;
        }

        public String code() {
            return code;
        }

        public String symbol() {
            return symbol;
        }

        public boolean isRed() {
            return red;
        }

        public static Optional<Suit> fromCode(String raw) {
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            for (Suit suit : values()) {
                if (suit.code.equals(normalized)) {
                    return Optional.of(suit);
                }
            }
            return Optional.empty();
        }
    }

    public enum Rank {
        ACE("a", "A", 11),
        TWO("2", "2", 2),
        THREE("3", "3", 3),
        FOUR("4", "4", 4),
        FIVE("5", "5", 5),
        SIX("6", "6", 6),
        SEVEN("7", "7", 7),
        EIGHT("8", "8", 8),
        NINE("9", "9", 9),
        TEN("t", "10", 10),
        JACK("j", "J", 10),
        QUEEN("q", "Q", 10),
        KING("k", "K", 10);

        private final String code;
        private final String label;
        private final int blackjackValue;

        Rank(String code, String label, int blackjackValue) {
            this.code = code;
            this.label = label;
            this.blackjackValue = blackjackValue;
        }

        public String code() {
            return code;
        }

        public String label() {
            return label;
        }

        public int blackjackValue() {
            return blackjackValue;
        }

        public boolean isTenValue() {
            return blackjackValue == 10;
        }

        public boolean isAce() {
            return this == ACE;
        }

        public static Optional<Rank> fromCode(String raw) {
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            for (Rank rank : values()) {
                if (rank.code.equals(normalized)) {
                    return Optional.of(rank);
                }
            }
            return Optional.empty();
        }
    }

    /** Resource-pack custom item model ID: {@code bj_card_{s,h,d,c}_{a,2..9,t,j,q,k}}. */
    public String modelId() {
        return "bj_card_" + suit.code() + "_" + rank.code();
    }

    /** Human-readable short card label such as {@code A♠} or {@code 10♥}. */
    public String label() {
        return rank.label() + suit.symbol();
    }

    public int blackjackValue() {
        return rank.blackjackValue();
    }

    public boolean isTenValue() {
        return rank.isTenValue();
    }

    public boolean isAce() {
        return rank.isAce();
    }

    public boolean isRed() {
        return suit.isRed();
    }

    /** Returns an unmodifiable 52-card standard deck in canonical Suit x Rank order. */
    public static List<BlackjackCard> standardDeck() {
        List<BlackjackCard> deck = new ArrayList<>(DECK_SIZE);
        for (Suit suit : Suit.values()) {
            for (Rank rank : Rank.values()) {
                deck.add(new BlackjackCard(suit, rank));
            }
        }
        return Collections.unmodifiableList(deck);
    }

    /** Returns an unmodifiable unshuffled multi-deck shoe containing {@code decks * 52} cards. */
    public static List<BlackjackCard> multiDeckShoe(int decks) {
        if (decks <= 0) {
            throw new IllegalArgumentException("decks must be positive: " + decks);
        }
        List<BlackjackCard> standard = standardDeck();
        List<BlackjackCard> shoe = new ArrayList<>(decks * DECK_SIZE);
        for (int i = 0; i < decks; i++) {
            shoe.addAll(standard);
        }
        return Collections.unmodifiableList(shoe);
    }

    /** Parses a face-up card model ID ({@code bj_card_<suit>_<rank>}) into a {@link BlackjackCard}. */
    public static Optional<BlackjackCard> fromModelId(String modelId) {
        if (modelId == null || !modelId.startsWith("bj_card_")) {
            return Optional.empty();
        }
        String suffix = modelId.substring("bj_card_".length());
        int underscore = suffix.indexOf('_');
        if (underscore <= 0 || underscore >= suffix.length() - 1) {
            return Optional.empty();
        }
        Optional<Suit> suit = Suit.fromCode(suffix.substring(0, underscore));
        Optional<Rank> rank = Rank.fromCode(suffix.substring(underscore + 1));
        if (suit.isEmpty() || rank.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new BlackjackCard(suit.get(), rank.get()));
    }

    @Override
    public String toString() {
        return label();
    }
}

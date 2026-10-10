package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** Pure BJ rules (D-054 thin): 6-deck shoe, S17, BJ 3:2, no split/insurance. */
public final class BlackjackMath {
    public enum Suit {
        S,
        H,
        D,
        C
    }

    public record Card(int rank, Suit suit) {
        /** rank 1=A … 13=K */
        public int blackjackValue() {
            if (rank == 1) {
                return 11;
            }
            if (rank >= 10) {
                return 10;
            }
            return rank;
        }

        public String label() {
            String r =
                    switch (rank) {
                        case 1 -> "A";
                        case 11 -> "J";
                        case 12 -> "Q";
                        case 13 -> "K";
                        default -> Integer.toString(rank);
                    };
            String s =
                    switch (suit) {
                        case S -> "♠";
                        case H -> "♥";
                        case D -> "♦";
                        case C -> "♣";
                    };
            return r + s;
        }
    }

    public record HandValue(int total, boolean soft) {}

    public enum Outcome {
        PLAYER_BJ,
        DEALER_BJ,
        PLAYER_WIN,
        DEALER_WIN,
        PUSH,
        PLAYER_BUST,
        DEALER_BUST
    }

    private BlackjackMath() {}

    public static List<Card> freshShoe(int decks) {
        List<Card> shoe = new ArrayList<>(decks * 52);
        for (int d = 0; d < decks; d++) {
            for (Suit suit : Suit.values()) {
                for (int rank = 1; rank <= 13; rank++) {
                    shoe.add(new Card(rank, suit));
                }
            }
        }
        Collections.shuffle(shoe, ThreadLocalRandom.current());
        return shoe;
    }

    public static Card draw(List<Card> shoe) {
        if (shoe.isEmpty()) {
            throw new IllegalStateException("shoe empty");
        }
        return shoe.remove(shoe.size() - 1);
    }

    public static HandValue value(List<Card> cards) {
        int total = 0;
        int aces = 0;
        for (Card c : cards) {
            total += c.blackjackValue();
            if (c.rank() == 1) {
                aces++;
            }
        }
        while (total > 21 && aces > 0) {
            total -= 10;
            aces--;
        }
        boolean soft = false;
        if (aces > 0) {
            // an ace still counted as 11
            soft = true;
            for (Card c : cards) {
                if (c.rank() == 1) {
                    // if we reduced this ace, soft is false for that ace
                }
            }
            // Recalculate soft: soft if any ace counted as 11
            int hard = 0;
            int aceCount = 0;
            for (Card c : cards) {
                if (c.rank() == 1) {
                    aceCount++;
                    hard += 1;
                } else {
                    hard += c.blackjackValue();
                }
            }
            soft = aceCount > 0 && hard + 10 == total;
        }
        return new HandValue(total, soft);
    }

    public static boolean isBlackjack(List<Card> cards) {
        return cards.size() == 2 && value(cards).total() == 21;
    }

    public static boolean isBust(List<Card> cards) {
        return value(cards).total() > 21;
    }

    /** Dealer draws until hard 17+ or soft 17 stand (S17). */
    public static void dealerPlay(List<Card> shoe, List<Card> dealer) {
        while (true) {
            HandValue v = value(dealer);
            if (v.total() > 21) {
                return;
            }
            if (v.total() > 17) {
                return;
            }
            if (v.total() == 17) {
                // S17: stand on soft 17
                return;
            }
            dealer.add(draw(shoe));
        }
    }

    public static Outcome resolve(List<Card> player, List<Card> dealer) {
        boolean pBj = isBlackjack(player);
        boolean dBj = isBlackjack(dealer);
        if (pBj && dBj) {
            return Outcome.PUSH;
        }
        if (pBj) {
            return Outcome.PLAYER_BJ;
        }
        if (dBj) {
            return Outcome.DEALER_BJ;
        }
        if (isBust(player)) {
            return Outcome.PLAYER_BUST;
        }
        if (isBust(dealer)) {
            return Outcome.DEALER_BUST;
        }
        int pv = value(player).total();
        int dv = value(dealer).total();
        if (pv > dv) {
            return Outcome.PLAYER_WIN;
        }
        if (pv < dv) {
            return Outcome.DEALER_WIN;
        }
        return Outcome.PUSH;
    }

    /** Net credit to player in minor units after release of held stake(s). */
    public static long payoutCreditMinor(Outcome outcome, long stakeMinor) {
        return switch (outcome) {
            case PLAYER_BJ -> stakeMinor + (stakeMinor * 3L) / 2L; // return stake + 3:2
            case PLAYER_WIN, DEALER_BUST -> stakeMinor * 2L; // return stake + 1:1
            case PUSH -> stakeMinor; // return stake only
            case DEALER_WIN, DEALER_BJ, PLAYER_BUST -> 0L;
        };
    }

    public static String formatHand(List<Card> cards) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cards.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(cards.get(i).label());
        }
        HandValue v = value(cards);
        sb.append(" (").append(v.total()).append(v.soft() ? " soft" : "").append(')');
        return sb.toString();
    }

    public static long majorToMinor(String text, int scale) {
        double major = Double.parseDouble(text);
        return CoinflipMath.majorToMinor(major, scale);
    }

    public static String formatMinor(long minor, int scale) {
        long div = 1L;
        for (int i = 0; i < scale; i++) {
            div *= 10L;
        }
        long whole = minor / div;
        long frac = Math.abs(minor % div);
        if (scale == 0) {
            return Long.toString(whole);
        }
        String f = Long.toString(frac);
        while (f.length() < scale) {
            f = "0" + f;
        }
        return whole + "." + f;
    }
}

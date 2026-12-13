package dev.fugu.lounge.cards;

import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.Rank;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.CardModels.Suit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

/**
 * Pure-Java Daifugo (大富豪) engine supporting Revolution, 8-Clear, Suit Shibari, Stairs w/ Joker, Spade-3 Counter, and Forbidden Finish.
 */
public final class DaifugoEngine {
    public record DaifugoRulesConfig(
            boolean revolution,
            boolean eightClear,
            boolean shibari,
            boolean stairs,
            boolean spadeThreeCounter,
            boolean forbiddenFinish) {
        public static final DaifugoRulesConfig DEFAULT =
                new DaifugoRulesConfig(true, true, true, true, true, true);
    }

    public enum ComboType {
        SINGLE,
        PAIR,
        TRIPLE,
        QUAD,
        STAIRS
    }

    public record PlayValidation(
            boolean valid,
            String reason,
            ComboType comboType,
            int strength,
            EnumSet<Suit> suits,
            boolean triggersRevolution,
            boolean triggersEightClear,
            boolean triggersSpadeThreeCounter,
            boolean triggersShibari,
            boolean forbiddenFinish) {
        static PlayValidation invalid(String reason) {
            return new PlayValidation(false, reason, null, -1, EnumSet.noneOf(Suit.class), false, false, false, false, false);
        }
    }

    private final DaifugoRulesConfig rules;
    private final List<SeatPlayer> players;
    private final List<List<PlayingCard>> hands;
    private final boolean[] finishedSeat;
    private final boolean[] forfeitedSeat;
    private final boolean[] passedThisTrick;
    private final List<Integer> normalFinishOrder = new ArrayList<>();
    private final List<Integer> foulFinishOrder = new ArrayList<>();

    private int currentSeat;
    private int lastPlayedSeat = -1;
    private ComboType fieldComboType = null;
    private int fieldSize = 0;
    private int fieldStrength = -1;
    private List<PlayingCard> fieldCards = List.of();
    private EnumSet<Suit> lastPlaySuits = EnumSet.noneOf(Suit.class);
    private EnumSet<Suit> lockedSuits = null;
    private boolean revolutionActive = false;
    private boolean finished = false;
    private String lastEvent = "";

    public DaifugoEngine(List<SeatPlayer> players, DaifugoRulesConfig rules, Random rng) {
        Objects.requireNonNull(players, "players");
        this.rules = Objects.requireNonNull(rules, "rules");
        Objects.requireNonNull(rng, "rng");
        if (players.size() < 2 || players.size() > 6) {
            throw new IllegalArgumentException("Daifugo requires 2..6 players");
        }
        this.players = List.copyOf(players);
        int n = players.size();
        this.hands = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            this.hands.add(new ArrayList<>());
        }
        this.finishedSeat = new boolean[n];
        this.forfeitedSeat = new boolean[n];
        this.passedThisTrick = new boolean[n];

        List<PlayingCard> deck = new ArrayList<>(PlayingCard.standardDeck54());
        Collections.shuffle(deck, rng);
        int starter = 0;
        PlayingCard diamondThree = PlayingCard.of(Suit.DIAMOND, Rank.THREE);
        for (int i = 0; i < deck.size(); i++) {
            int seat = i % n;
            PlayingCard card = deck.get(i);
            hands.get(seat).add(card);
            if (card.equals(diamondThree)) {
                starter = seat;
            }
        }
        for (List<PlayingCard> hand : hands) {
            sortHand(hand);
        }
        this.currentSeat = starter;
        this.lastEvent = "大富豪開始！" + players.get(starter).name() + " からスタート";
    }

    /** Package-private deterministic constructor for tests. */
    DaifugoEngine(List<SeatPlayer> players, DaifugoRulesConfig rules, List<List<PlayingCard>> initialHands, int startingSeat) {
        this.rules = Objects.requireNonNull(rules, "rules");
        this.players = List.copyOf(players);
        int n = players.size();
        this.hands = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            List<PlayingCard> copy = new ArrayList<>(initialHands.get(i));
            sortHand(copy);
            this.hands.add(copy);
        }
        this.finishedSeat = new boolean[n];
        this.forfeitedSeat = new boolean[n];
        this.passedThisTrick = new boolean[n];
        this.currentSeat = startingSeat;
        this.lastEvent = "大富豪開始！";
    }

    public DaifugoRulesConfig rules() {
        return rules;
    }

    public List<SeatPlayer> players() {
        return players;
    }

    public int currentSeat() {
        return currentSeat;
    }

    public int lastPlayedSeat() {
        return lastPlayedSeat;
    }

    public ComboType fieldComboType() {
        return fieldComboType;
    }

    public List<PlayingCard> fieldCards() {
        return fieldCards;
    }

    public Set<Suit> lockedSuits() {
        return lockedSuits == null ? Set.of() : Collections.unmodifiableSet(lockedSuits);
    }

    public boolean isShibariActive() {
        return lockedSuits != null;
    }

    public boolean isRevolutionActive() {
        return revolutionActive;
    }

    public boolean isFinished() {
        return finished;
    }

    public boolean isSeatFinished(int seat) {
        validateSeat(seat);
        return finishedSeat[seat];
    }

    public boolean isSeatForfeited(int seat) {
        validateSeat(seat);
        return forfeitedSeat[seat];
    }

    /**
     * Mid-game forfeit ([G8-M43-07]): hand discarded, seat fixed at the worst
     * rank (foul order), permanently skipped. If it held the field, the trick
     * flows; if it was acting, the forfeit counts as a pass for flow purposes.
     */
    public boolean eliminateOrForfeitSeat(int seat) {
        validateSeat(seat);
        if (finished || forfeitedSeat[seat] || finishedSeat[seat]) {
            return false;
        }
        boolean wasCurrent = seat == currentSeat;
        boolean wasFieldLeader = seat == lastPlayedSeat && fieldComboType != null;
        forfeitedSeat[seat] = true;
        finishedSeat[seat] = true;
        foulFinishOrder.add(seat);
        hands.get(seat).clear();
        passedThisTrick[seat] = true;
        lastEvent = players.get(seat).name() + " が棄権しました（最下位確定）";

        if (checkMatchOver()) {
            return true;
        }
        if (wasFieldLeader) {
            clearField();
            lastPlayedSeat = -1;
            currentSeat = nextActiveSeat(seat);
            lastEvent = players.get(seat).name() + " が棄権し、場が流れました";
            return true;
        }
        if (wasCurrent) {
            if (fieldComboType == null) {
                currentSeat = nextActiveSeat(seat);
            } else {
                advanceTurnOrClear(seat);
            }
        }
        return true;
    }

    public String lastEvent() {
        return lastEvent;
    }

    public List<PlayingCard> hand(int seat) {
        validateSeat(seat);
        return Collections.unmodifiableList(hands.get(seat));
    }

    public int handSize(int seat) {
        validateSeat(seat);
        return hands.get(seat).size();
    }

    public List<Integer> rankings() {
        List<Integer> order = new ArrayList<>(players.size());
        order.addAll(normalFinishOrder);
        // First foul finisher gets worst rank (added in reverse) or lowest slots
        for (int i = foulFinishOrder.size() - 1; i >= 0; i--) {
            order.add(foulFinishOrder.get(i));
        }
        return Collections.unmodifiableList(order);
    }

    public String rankTitle(int seat) {
        validateSeat(seat);
        if (!finished) {
            return finishedSeat[seat] ? (foulFinishOrder.contains(seat) ? "反則(大貧民)" : "上がり") : "対戦中";
        }
        int idx = rankings().indexOf(seat);
        int n = players.size();
        return switch (n) {
            case 2 -> idx == 0 ? "大富豪" : "大貧民";
            case 3 -> switch (idx) {
                case 0 -> "大富豪";
                case 1 -> "平民";
                default -> "大貧民";
            };
            case 4 -> switch (idx) {
                case 0 -> "大富豪";
                case 1 -> "富豪";
                case 2 -> "貧民";
                default -> "大貧民";
            };
            case 5 -> switch (idx) {
                case 0 -> "大富豪";
                case 1 -> "富豪";
                case 2 -> "平民";
                case 3 -> "貧民";
                default -> "大貧民";
            };
            default -> switch (idx) {
                case 0 -> "大富豪";
                case 1 -> "富豪";
                case 2, 3 -> "平民";
                case 4 -> "貧民";
                default -> "大貧民";
            };
        };
    }

    public PlayValidation validatePlay(int seat, List<Integer> handIndices) {
        validateSeat(seat);
        Objects.requireNonNull(handIndices, "handIndices");
        if (finished) {
            return PlayValidation.invalid("ゲームは終了しています");
        }
        if (seat != currentSeat) {
            return PlayValidation.invalid("あなたのターンではありません");
        }
        if (finishedSeat[seat] || passedThisTrick[seat]) {
            return PlayValidation.invalid("このターンは行動できません");
        }
        if (handIndices.isEmpty()) {
            return PlayValidation.invalid("カードが選択されていません");
        }
        List<PlayingCard> hand = hands.get(seat);
        Set<Integer> seen = new HashSet<>();
        List<PlayingCard> selected = new ArrayList<>(handIndices.size());
        for (int idx : handIndices) {
            if (idx < 0 || idx >= hand.size()) {
                return PlayValidation.invalid("不正なカード位置: " + idx);
            }
            if (!seen.add(idx)) {
                return PlayValidation.invalid("同じカードが重複しています");
            }
            selected.add(hand.get(idx));
        }

        int size = selected.size();
        List<PlayingCard> normals = new ArrayList<>();
        int jokers = 0;
        for (PlayingCard c : selected) {
            if (c.isJoker()) {
                jokers++;
            } else {
                normals.add(c);
            }
        }

        ComboType comboType;
        int strength;
        EnumSet<Suit> suitSet = EnumSet.noneOf(Suit.class);
        for (PlayingCard c : normals) {
            suitSet.add(c.suit());
        }

        boolean isSpadeThreeCounter = false;
        if (size == 1) {
            comboType = ComboType.SINGLE;
            PlayingCard only = selected.get(0);
            strength = only.isJoker() ? 13 : cardStrength(only.rank(), revolutionActive);
            if (fieldComboType != null) {
                if (fieldComboType != ComboType.SINGLE) {
                    return PlayValidation.invalid("場の枚数/役と一致しません");
                }
                if (rules.spadeThreeCounter()
                        && fieldCards.size() == 1
                        && fieldCards.get(0).isJoker()
                        && only.equals(PlayingCard.of(Suit.SPADE, Rank.THREE))) {
                    isSpadeThreeCounter = true;
                } else {
                    if (strength <= fieldStrength) {
                        return PlayValidation.invalid("場のカードより強くありません");
                    }
                    if (lockedSuits != null && !only.isJoker() && !lockedSuits.contains(only.suit())) {
                        return PlayValidation.invalid("スート縛りに違反しています");
                    }
                }
            }
        } else {
            boolean canBeStairs = rules.stairs() && size >= 3 && canFormStairs(normals, jokers);
            boolean canBeGroup = size <= 4 && canFormGroup(normals);
            if (!canBeStairs && !canBeGroup) {
                return PlayValidation.invalid("有効な組み合わせ（ペア/階段）ではありません");
            }

            if (fieldComboType == ComboType.STAIRS) {
                if (!canBeStairs || size != fieldSize) {
                    return PlayValidation.invalid("場と同じ枚数の階段が必要です");
                }
                comboType = ComboType.STAIRS;
                strength = stairsStrength(normals, size, revolutionActive);
            } else if (fieldComboType != null) {
                if (!canBeGroup || size != fieldSize || fieldComboType == ComboType.SINGLE) {
                    return PlayValidation.invalid("場の枚数/役と一致しません");
                }
                comboType = groupComboForSize(size);
                strength = normals.isEmpty() ? 13 : cardStrength(normals.get(0).rank(), revolutionActive);
            } else {
                // Empty field: prefer GROUP unless only STAIRS is valid (or normals >= 2 distinct ranks)
                if (canBeGroup && (normals.size() <= 1 ? true : !canBeStairs)) {
                    comboType = groupComboForSize(size);
                    strength = normals.isEmpty() ? 13 : cardStrength(normals.get(0).rank(), revolutionActive);
                } else if (canBeStairs) {
                    comboType = ComboType.STAIRS;
                    strength = stairsStrength(normals, size, revolutionActive);
                } else {
                    comboType = groupComboForSize(size);
                    strength = normals.isEmpty() ? 13 : cardStrength(normals.get(0).rank(), revolutionActive);
                }
            }

            if (fieldComboType != null) {
                if (strength <= fieldStrength) {
                    return PlayValidation.invalid("場のカードより強くありません");
                }
                if (lockedSuits != null) {
                    if (comboType == ComboType.STAIRS) {
                        Suit stairSuit = normals.get(0).suit();
                        if (!lockedSuits.contains(stairSuit)) {
                            return PlayValidation.invalid("スート縛りに違反しています");
                        }
                    } else {
                        for (PlayingCard c : normals) {
                            if (!lockedSuits.contains(c.suit())) {
                                return PlayValidation.invalid("スート縛りに違反しています");
                            }
                        }
                    }
                }
            }
        }

        boolean triggersRevolution = rules.revolution() && size >= 4;
        boolean triggersEightClear = rules.eightClear() && normals.stream().anyMatch(c -> c.rank() == Rank.EIGHT);
        boolean triggersShibari = false;
        if (rules.shibari()
                && fieldComboType != null
                && lockedSuits == null
                && !isSpadeThreeCounter
                && !triggersEightClear) {
            if (comboType == ComboType.STAIRS && !normals.isEmpty()) {
                if (lastPlaySuits.equals(suitSet)) {
                    triggersShibari = true;
                }
            } else if (jokers == 0 && lastPlaySuits.size() == size && suitSet.equals(lastPlaySuits)) {
                triggersShibari = true;
            }
        }

        boolean isWinningPlay = (size == hand.size());
        boolean forbiddenFinish = false;
        if (rules.forbiddenFinish() && isWinningPlay) {
            boolean effectiveRev = revolutionActive ^ triggersRevolution;
            Rank forbiddenTop = effectiveRev ? Rank.THREE : Rank.TWO;
            forbiddenFinish = jokers > 0
                    || normals.stream().anyMatch(c ->
                            (rules.eightClear() && c.rank() == Rank.EIGHT) || c.rank() == forbiddenTop);
        }

        return new PlayValidation(
                true,
                "OK",
                comboType,
                strength,
                suitSet,
                triggersRevolution,
                triggersEightClear,
                isSpadeThreeCounter,
                triggersShibari,
                forbiddenFinish);
    }

    public PlayValidation play(int seat, List<Integer> handIndices) {
        PlayValidation v = validatePlay(seat, handIndices);
        if (!v.valid()) {
            throw new IllegalArgumentException(v.reason());
        }
        List<PlayingCard> hand = hands.get(seat);
        List<Integer> sortedDesc = new ArrayList<>(handIndices);
        sortedDesc.sort(Comparator.reverseOrder());
        List<PlayingCard> played = new ArrayList<>(sortedDesc.size());
        for (int idx : sortedDesc) {
            played.add(hand.remove(idx));
        }
        Collections.reverse(played);
        sortHand(played);

        if (v.triggersRevolution()) {
            revolutionActive = !revolutionActive;
        }

        String playerName = players.get(seat).name();
        if (hand.isEmpty()) {
            finishedSeat[seat] = true;
            if (v.forbiddenFinish()) {
                foulFinishOrder.add(seat);
                clearField();
                lastEvent = playerName + " が反則上がり（大貧民確定）！";
                if (!checkMatchOver()) {
                    currentSeat = nextActiveSeat(seat);
                }
                return v;
            } else {
                normalFinishOrder.add(seat);
                if (v.triggersEightClear() || v.triggersSpadeThreeCounter()) {
                    clearField();
                    lastEvent = playerName + " が上がり！";
                    if (!checkMatchOver()) {
                        currentSeat = nextActiveSeat(seat);
                    }
                } else {
                    applyFieldPlay(seat, played, v);
                    lastEvent = playerName + " が上がり！";
                    if (!checkMatchOver()) {
                        int next = nextNonPassedActiveSeat(seat);
                        if (next == -1) {
                            clearField();
                            next = nextActiveSeat(seat);
                        }
                        currentSeat = next;
                    }
                }
                return v;
            }
        }

        if (v.triggersEightClear() || v.triggersSpadeThreeCounter()) {
            clearField();
            lastEvent = playerName + (v.triggersSpadeThreeCounter() ? " がスペ3返し！場が流れました" : " が8切り！場が流れました");
            currentSeat = seat;
            return v;
        }

        applyFieldPlay(seat, played, v);
        StringBuilder ev = new StringBuilder(playerName).append(" が ");
        for (int i = 0; i < played.size(); i++) {
            if (i > 0) ev.append(" ");
            ev.append(played.get(i).code());
        }
        if (v.triggersRevolution()) ev.append(" 【革命！】");
        if (v.triggersShibari()) ev.append(" 【縛り！】");
        lastEvent = ev.toString();
        advanceTurnOrClear(seat);
        return v;
    }

    public void pass(int seat) {
        validateSeat(seat);
        if (finished) {
            throw new IllegalStateException("ゲームは終了しています");
        }
        if (seat != currentSeat) {
            throw new IllegalStateException("Not seat " + seat + "'s turn");
        }
        if (fieldComboType == null) {
            throw new IllegalStateException("親（空の場）はパスできません");
        }
        passedThisTrick[seat] = true;
        lastEvent = players.get(seat).name() + " がパスしました";
        advanceTurnOrClear(seat);
    }

    public List<List<Integer>> suggestLegalPlays(int seat) {
        validateSeat(seat);
        if (finished || seat != currentSeat) {
            return List.of();
        }
        List<PlayingCard> hand = hands.get(seat);
        List<List<Integer>> candidates = new ArrayList<>();
        List<Integer> jokerIndices = new ArrayList<>();
        Map<Rank, List<Integer>> byRank = new EnumMap<>(Rank.class);
        Map<Suit, List<Integer>> bySuit = new EnumMap<>(Suit.class);
        for (int i = 0; i < hand.size(); i++) {
            PlayingCard c = hand.get(i);
            if (c.isJoker()) {
                jokerIndices.add(i);
            } else {
                byRank.computeIfAbsent(c.rank(), k -> new ArrayList<>()).add(i);
                bySuit.computeIfAbsent(c.suit(), k -> new ArrayList<>()).add(i);
            }
        }

        // Singles
        for (int i = 0; i < hand.size(); i++) {
            addIfValid(seat, List.of(i), candidates);
        }
        // Groups of 2..4 (with 0..2 jokers)
        for (List<Integer> sameRank : byRank.values()) {
            generateSubsetsWithJokers(seat, sameRank, jokerIndices, 2, 4, candidates);
        }
        if (jokersCount(jokerIndices) >= 2) {
            addIfValid(seat, List.of(jokerIndices.get(0), jokerIndices.get(1)), candidates);
        }
        // Stairs of size 3..hand.size()
        if (rules.stairs()) {
            for (List<Integer> sameSuit : bySuit.values()) {
                for (int len = 3; len <= sameSuit.size() + jokerIndices.size(); len++) {
                    generateStairCandidates(seat, sameSuit, jokerIndices, len, candidates);
                }
            }
        }

        // Deduplicate & sort
        Set<List<Integer>> unique = new LinkedHashSet<>();
        for (List<Integer> c : candidates) {
            List<Integer> copy = new ArrayList<>(c);
            Collections.sort(copy);
            unique.add(copy);
        }
        List<List<Integer>> result = new ArrayList<>(unique);
        result.sort((a, b) -> {
            PlayValidation va = validatePlay(seat, a);
            PlayValidation vb = validatePlay(seat, b);
            int foulCmp = Boolean.compare(va.forbiddenFinish(), vb.forbiddenFinish());
            if (foulCmp != 0) return foulCmp;
            int sizeCmp = Integer.compare(a.size(), b.size());
            if (sizeCmp != 0) return sizeCmp;
            return Integer.compare(va.strength(), vb.strength());
        });
        return result;
    }

    public Set<Integer> legalSingleOrComboStarterIndices(int seat) {
        Set<Integer> indices = new LinkedHashSet<>();
        for (List<Integer> combo : suggestLegalPlays(seat)) {
            indices.addAll(combo);
        }
        return indices;
    }

    public void stepBot(int seat, Random rng) {
        validateSeat(seat);
        Objects.requireNonNull(rng, "rng");
        if (finished || seat != currentSeat) {
            return;
        }
        List<List<Integer>> legal = suggestLegalPlays(seat);
        if (legal.isEmpty()) {
            pass(seat);
            return;
        }
        List<List<Integer>> nonFoul = new ArrayList<>();
        for (List<Integer> play : legal) {
            if (!validatePlay(seat, play).forbiddenFinish()) {
                nonFoul.add(play);
            }
        }
        if (nonFoul.isEmpty()) {
            if (fieldComboType != null) {
                pass(seat);
                return;
            }
            play(seat, legal.get(0));
            return;
        }
        BotDifficulty diff = players.get(seat).botDifficulty() != null
                ? players.get(seat).botDifficulty()
                : BotDifficulty.NORMAL;
        if (diff == BotDifficulty.EASY) {
            play(seat, nonFoul.get(rng.nextInt(nonFoul.size())));
            return;
        }
        // Prefer finishing, then multi-card plays / 8-clear / weakest valid play
        List<Integer> best = nonFoul.get(0);
        int bestScore = Integer.MIN_VALUE;
        int handSz = hands.get(seat).size();
        for (List<Integer> play : nonFoul) {
            PlayValidation v = validatePlay(seat, play);
            int score = 0;
            if (play.size() == handSz) score += 1000;
            if (v.triggersSpadeThreeCounter()) score += 120;
            if (v.triggersEightClear()) score += 60;
            if (v.triggersRevolution() && countWeakCards(seat) > countStrongCards(seat)) score += 90;
            score += play.size() * 18;
            score -= v.strength() * 3;
            if (score > bestScore) {
                bestScore = score;
                best = play;
            }
        }
        play(seat, best);
    }

    private int countWeakCards(int seat) {
        int weak = 0;
        for (PlayingCard c : hands.get(seat)) {
            if (!c.isJoker() && cardStrength(c.rank(), revolutionActive) <= 5) weak++;
        }
        return weak;
    }

    private int countStrongCards(int seat) {
        int strong = 0;
        for (PlayingCard c : hands.get(seat)) {
            if (c.isJoker() || cardStrength(c.rank(), revolutionActive) >= 8) strong++;
        }
        return strong;
    }

    private static int jokersCount(List<Integer> jokerIndices) {
        return jokerIndices.size();
    }

    private void addIfValid(int seat, List<Integer> indices, List<List<Integer>> out) {
        if (validatePlay(seat, indices).valid()) {
            out.add(indices);
        }
    }

    private void generateSubsetsWithJokers(
            int seat,
            List<Integer> sameRank,
            List<Integer> jokers,
            int minSize,
            int maxSize,
            List<List<Integer>> out) {
        int rCount = sameRank.size();
        int jCount = jokers.size();
        for (int mask = 1; mask < (1 << rCount); mask++) {
            List<Integer> base = new ArrayList<>();
            for (int i = 0; i < rCount; i++) {
                if ((mask & (1 << i)) != 0) base.add(sameRank.get(i));
            }
            for (int j = 0; j <= jCount; j++) {
                int total = base.size() + j;
                if (total >= minSize && total <= maxSize) {
                    List<Integer> combo = new ArrayList<>(base);
                    for (int k = 0; k < j; k++) combo.add(jokers.get(k));
                    addIfValid(seat, combo, out);
                }
            }
        }
    }

    private void generateStairCandidates(
            int seat,
            List<Integer> sameSuit,
            List<Integer> jokers,
            int len,
            List<List<Integer>> out) {
        List<PlayingCard> hand = hands.get(seat);
        // For each possible window [start .. start + len - 1] in 0..12
        for (int start = 0; start <= 13 - len; start++) {
            List<Integer> found = new ArrayList<>();
            int neededJokers = 0;
            for (int ord = start; ord < start + len; ord++) {
                int matchIdx = -1;
                for (int idx : sameSuit) {
                    if (hand.get(idx).rank().daifugoOrder() == ord) {
                        matchIdx = idx;
                        break;
                    }
                }
                if (matchIdx >= 0) {
                    found.add(matchIdx);
                } else {
                    neededJokers++;
                }
            }
            if (!found.isEmpty() && neededJokers <= jokers.size() && found.size() + neededJokers == len) {
                for (int j = 0; j < neededJokers; j++) {
                    found.add(jokers.get(j));
                }
                addIfValid(seat, found, out);
            }
        }
    }

    private void applyFieldPlay(int seat, List<PlayingCard> played, PlayValidation v) {
        this.lastPlayedSeat = seat;
        this.fieldComboType = v.comboType();
        this.fieldSize = played.size();
        this.fieldStrength = v.strength();
        this.fieldCards = List.copyOf(played);
        if (v.triggersShibari()) {
            this.lockedSuits = EnumSet.copyOf(v.suits());
        }
        this.lastPlaySuits = v.suits().isEmpty() ? EnumSet.noneOf(Suit.class) : EnumSet.copyOf(v.suits());
    }

    private void advanceTurnOrClear(int fromSeat) {
        if (checkMatchOver()) {
            return;
        }
        int next = nextNonPassedActiveSeat(fromSeat);
        if (next == -1 || next == lastPlayedSeat) {
            int leader = (!finishedSeat[lastPlayedSeat]) ? lastPlayedSeat : nextActiveSeat(lastPlayedSeat);
            clearField();
            currentSeat = leader;
            lastEvent = "場が流れました！" + players.get(leader).name() + " が親です";
            return;
        }
        currentSeat = next;
    }

    private void clearField() {
        fieldComboType = null;
        fieldSize = 0;
        fieldStrength = -1;
        fieldCards = List.of();
        lastPlaySuits = EnumSet.noneOf(Suit.class);
        lockedSuits = null;
        for (int i = 0; i < passedThisTrick.length; i++) {
            passedThisTrick[i] = false;
        }
    }

    private boolean checkMatchOver() {
        int activeCount = 0;
        int lastAlive = -1;
        for (int i = 0; i < players.size(); i++) {
            if (!finishedSeat[i]) {
                activeCount++;
                lastAlive = i;
            }
        }
        if (activeCount <= 1) {
            if (activeCount == 1) {
                finishedSeat[lastAlive] = true;
                normalFinishOrder.add(lastAlive);
            }
            finished = true;
            lastEvent = "大富豪決着！";
            return true;
        }
        return false;
    }

    private int nextActiveSeat(int from) {
        int n = players.size();
        for (int step = 1; step <= n; step++) {
            int s = (from + step) % n;
            if (!finishedSeat[s]) return s;
        }
        return -1;
    }

    private int nextNonPassedActiveSeat(int from) {
        int n = players.size();
        for (int step = 1; step <= n; step++) {
            int s = (from + step) % n;
            if (!finishedSeat[s] && !passedThisTrick[s]) {
                return s;
            }
        }
        return -1;
    }

    private static int cardStrength(Rank rank, boolean revolution) {
        int ord = rank.daifugoOrder();
        return revolution ? (12 - ord) : ord;
    }

    private static boolean canFormGroup(List<PlayingCard> normals) {
        if (normals.isEmpty()) {
            return true;
        }
        Rank r = normals.get(0).rank();
        for (int i = 1; i < normals.size(); i++) {
            if (normals.get(i).rank() != r) {
                return false;
            }
        }
        return true;
    }

    private static boolean canFormStairs(List<PlayingCard> normals, int jokers) {
        if (normals.isEmpty()) {
            return false;
        }
        Suit suit = normals.get(0).suit();
        Set<Integer> orders = new HashSet<>();
        for (PlayingCard c : normals) {
            if (c.suit() != suit) return false;
            if (!orders.add(c.rank().daifugoOrder())) return false;
        }
        int len = normals.size() + jokers;
        if (len > 13) return false;
        for (int start = 0; start <= 13 - len; start++) {
            boolean allInWindow = true;
            for (int o : orders) {
                if (o < start || o >= start + len) {
                    allInWindow = false;
                    break;
                }
            }
            if (allInWindow) return true;
        }
        return false;
    }

    private static int stairsStrength(List<PlayingCard> normals, int len, boolean revolution) {
        Set<Integer> orders = new HashSet<>();
        for (PlayingCard c : normals) {
            orders.add(c.rank().daifugoOrder());
        }
        int bestStart = -1;
        int bestStrength = -1;
        for (int start = 0; start <= 13 - len; start++) {
            boolean allInWindow = true;
            for (int o : orders) {
                if (o < start || o >= start + len) {
                    allInWindow = false;
                    break;
                }
            }
            if (allInWindow) {
                int s = revolution ? (12 - start) : start;
                if (s > bestStrength) {
                    bestStrength = s;
                    bestStart = start;
                }
            }
        }
        return bestStart >= 0 ? bestStrength : -1;
    }

    private static ComboType groupComboForSize(int size) {
        return switch (size) {
            case 2 -> ComboType.PAIR;
            case 3 -> ComboType.TRIPLE;
            case 4 -> ComboType.QUAD;
            default -> ComboType.SINGLE;
        };
    }

    private static void sortHand(List<PlayingCard> hand) {
        hand.sort(Comparator
                .comparing((PlayingCard c) -> c.isJoker() ? 1 : 0)
                .thenComparingInt(c -> c.isJoker() ? 99 : c.rank().daifugoOrder())
                .thenComparingInt(c -> c.isJoker() ? c.jokerKind().ordinal() : c.suit().ordinal()));
    }

    private void validateSeat(int seat) {
        if (seat < 0 || seat >= players.size()) {
            throw new IndexOutOfBoundsException("Invalid seat: " + seat);
        }
    }
}

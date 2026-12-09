package dev.fugu.companion.client.lounge;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Pure-Java 60fps card-table animation and juice state for {@code FuguCardTableScreen}:
 * flying card deals/plays, flying poker chip tosses, capped gold/emerald sparks, and banner toasts,
 * with full {@code reduceMotion} accessibility compliance.
 */
public final class LoungeCardJuiceEngine {
    public static final int MAX_SPARK_PARTICLES = 64;
    public static final int MAX_FLYING_CARDS = 24;
    public static final int MAX_FLYING_CHIPS = 24;
    public static final float DEFAULT_BANNER_DURATION_SEC = 2.4f;

    public static final int COLOR_GOLD = 0xFFD8A030;
    public static final int COLOR_GOLD_BRIGHT = 0xFFF4D060;
    public static final int COLOR_EMERALD = 0xFF3FA86A;
    public static final int COLOR_CRIMSON = 0xFFC84848;
    public static final int COLOR_BRASS = 0xFFD4A84A;

    public static final class FlyingCard {
        private final String cardCode;
        private final float startX;
        private final float startY;
        private final float endX;
        private final float endY;
        private final float durationSec;
        private float ageSec;

        public FlyingCard(
                String cardCode,
                float startX,
                float startY,
                float endX,
                float endY,
                float durationSec) {
            this.cardCode = cardCode == null ? "BACK" : cardCode;
            this.startX = startX;
            this.startY = startY;
            this.endX = endX;
            this.endY = endY;
            this.durationSec = Math.max(0.05f, durationSec);
        }

        public String cardCode() {
            return cardCode;
        }

        public float progress01() {
            return Math.max(0f, Math.min(1f, ageSec / durationSec));
        }

        public float eased01() {
            float t = progress01();
            float inv = 1.0f - t;
            return 1.0f - inv * inv * inv;
        }

        public float x() {
            return startX + (endX - startX) * eased01();
        }

        public float y() {
            return startY + (endY - startY) * eased01();
        }

        public float scale() {
            return 1.12f - 0.12f * eased01();
        }

        public float alpha() {
            float t = progress01();
            return t > 0.85f ? Math.max(0f, (1.0f - t) / 0.15f) : 1.0f;
        }

        public boolean isFinished() {
            return ageSec >= durationSec;
        }
    }

    public static final class FlyingChip {
        private final int colorRgb;
        private final float startX;
        private final float startY;
        private final float endX;
        private final float endY;
        private final float durationSec;
        private float ageSec;

        public FlyingChip(
                int colorRgb,
                float startX,
                float startY,
                float endX,
                float endY,
                float durationSec) {
            this.colorRgb = colorRgb;
            this.startX = startX;
            this.startY = startY;
            this.endX = endX;
            this.endY = endY;
            this.durationSec = Math.max(0.05f, durationSec);
        }

        public int colorRgb() {
            return colorRgb;
        }

        public float progress01() {
            return Math.max(0f, Math.min(1f, ageSec / durationSec));
        }

        public float eased01() {
            float t = progress01();
            float inv = 1.0f - t;
            return 1.0f - inv * inv * inv;
        }

        public float x() {
            return startX + (endX - startX) * eased01();
        }

        public float y() {
            float arc = (float) Math.sin(progress01() * Math.PI) * 12.0f;
            return startY + (endY - startY) * eased01() - arc;
        }

        public float alpha() {
            float t = progress01();
            return t > 0.85f ? Math.max(0f, (1.0f - t) / 0.15f) : 1.0f;
        }

        public boolean isFinished() {
            return ageSec >= durationSec;
        }
    }

    public static final class SparkParticle {
        public float x;
        public float y;
        public float vx;
        public float vy;
        public float gravity;
        public float size;
        public int colorArgb;
        public float ageSec;
        public float maxLifeSec;

        public float alpha01() {
            if (maxLifeSec <= 0f) {
                return 0f;
            }
            float remain = 1.0f - (ageSec / maxLifeSec);
            return Math.max(0f, Math.min(1f, remain * 1.4f));
        }
    }

    private final List<FlyingCard> flyingCards = new ArrayList<>();
    private final List<FlyingChip> flyingChips = new ArrayList<>();
    private final List<SparkParticle> sparks = new ArrayList<>(MAX_SPARK_PARTICLES);
    private final Random rng;

    private int lastProcessedSeq;
    private String bannerText = "";
    private int bannerAccentArgb = COLOR_BRASS;
    private float bannerRemainingSec;
    private float bannerTotalSec;

    private float anchorCenterX = 230f;
    private float anchorCenterY = 120f;
    private float anchorHandY = 230f;
    private float anchorPotX = 230f;
    private float anchorPotY = 96f;

    public LoungeCardJuiceEngine() {
        this(new Random());
    }

    public LoungeCardJuiceEngine(Random rng) {
        this.rng = rng == null ? new Random() : rng;
    }

    public void setAnchors(
            float centerX, float centerY, float handY, float potX, float potY) {
        this.anchorCenterX = centerX;
        this.anchorCenterY = centerY;
        this.anchorHandY = handY;
        this.anchorPotX = potX;
        this.anchorPotY = potY;
    }

    public void reset() {
        flyingCards.clear();
        flyingChips.clear();
        sparks.clear();
        lastProcessedSeq = 0;
        clearBanner();
    }

    public void clearBanner() {
        bannerText = "";
        bannerAccentArgb = COLOR_BRASS;
        bannerRemainingSec = 0f;
        bannerTotalSec = 0f;
    }

    public void primeSeq(int seq) {
        this.lastProcessedSeq = Math.max(0, seq);
    }

    /**
     * Processes a snapshot transition. Whenever {@code next.statusBannerSeq()} advances, spawns
     * the matching banner toast, flying card/chip particles, or celebration sparks.
     */
    public boolean onSnapshot(
            LoungeSnapshot prev, LoungeSnapshot next, boolean reduceMotion) {
        if (next == null) {
            return false;
        }
        int prevSeq = prev == null ? 0 : Math.max(0, prev.statusBannerSeq());
        int baseline = Math.max(prevSeq, lastProcessedSeq);
        if (next.statusBannerSeq() <= baseline) {
            return false;
        }
        lastProcessedSeq = next.statusBannerSeq();

        String kind = next.lastEventKind().trim().toUpperCase(Locale.ROOT);
        int accent = accentForEvent(kind);
        if (!next.statusBanner().isBlank()) {
            showBanner(next.statusBanner(), accent, DEFAULT_BANNER_DURATION_SEC);
        }

        if (reduceMotion) {
            flyingCards.clear();
            flyingChips.clear();
            sparks.clear();
            return true;
        }

        switch (kind) {
            case "WIN", "ROUND_WIN", "HAND_WIN", "UNO_CALL", "REVOLUTION", "EIGHT_CLEAR" ->
                    spawnCelebrationSparks(anchorCenterX, anchorCenterY, 28);
            case "PLAY_CARD", "CARD_PLAY", "SPEED_PLAY" -> {
                String cardCode = firstCenterCard(next);
                spawnFlyingCard(cardCode, anchorCenterX, anchorHandY, anchorCenterX, anchorCenterY, 0.28f);
            }
            case "DRAW_CARD", "DEAL" ->
                    spawnFlyingCard("BACK", anchorCenterX - 36f, anchorCenterY, anchorCenterX, anchorHandY, 0.28f);
            case "POKER_BET", "POKER_CALL", "POKER_RAISE", "POKER_ALL_IN", "CHIP_BET" -> {
                int chipColor = "POKER_ALL_IN".equals(kind) ? COLOR_GOLD : COLOR_EMERALD;
                spawnFlyingChip(chipColor, anchorCenterX, anchorHandY - 12f, anchorPotX, anchorPotY, 0.30f);
            }
            default -> {} // Banner toast only
        }
        return true;
    }

    public void tick(float dtSec, boolean reduceMotion) {
        float dt = Math.max(0f, Math.min(0.1f, dtSec));
        if (bannerRemainingSec > 0f) {
            bannerRemainingSec = Math.max(0f, bannerRemainingSec - dt);
            if (bannerRemainingSec <= 0f) {
                bannerText = "";
                bannerTotalSec = 0f;
            }
        }

        if (reduceMotion) {
            flyingCards.clear();
            flyingChips.clear();
            sparks.clear();
            return;
        }

        Iterator<FlyingCard> cardIt = flyingCards.iterator();
        while (cardIt.hasNext()) {
            FlyingCard card = cardIt.next();
            card.ageSec += dt;
            if (card.isFinished()) {
                cardIt.remove();
            }
        }

        Iterator<FlyingChip> chipIt = flyingChips.iterator();
        while (chipIt.hasNext()) {
            FlyingChip chip = chipIt.next();
            chip.ageSec += dt;
            if (chip.isFinished()) {
                chipIt.remove();
            }
        }

        Iterator<SparkParticle> sparkIt = sparks.iterator();
        while (sparkIt.hasNext()) {
            SparkParticle p = sparkIt.next();
            p.ageSec += dt;
            if (p.ageSec >= p.maxLifeSec) {
                sparkIt.remove();
                continue;
            }
            p.vy += p.gravity * dt;
            p.vx *= (1.0f - Math.min(0.25f, dt * 0.9f));
            p.x += p.vx * dt;
            p.y += p.vy * dt;
        }
    }

    public void spawnFlyingCard(
            String cardCode,
            float startX,
            float startY,
            float endX,
            float endY,
            float durationSec) {
        if (flyingCards.size() >= MAX_FLYING_CARDS) {
            flyingCards.remove(0);
        }
        flyingCards.add(new FlyingCard(cardCode, startX, startY, endX, endY, durationSec));
    }

    public void spawnFlyingChip(
            int colorRgb,
            float startX,
            float startY,
            float endX,
            float endY,
            float durationSec) {
        if (flyingChips.size() >= MAX_FLYING_CHIPS) {
            flyingChips.remove(0);
        }
        flyingChips.add(new FlyingChip(colorRgb, startX, startY, endX, endY, durationSec));
    }

    public void spawnCelebrationSparks(float cx, float cy, int count) {
        int n = Math.max(0, count);
        for (int i = 0; i < n; i++) {
            if (sparks.size() >= MAX_SPARK_PARTICLES) {
                sparks.remove(0);
            }
            SparkParticle p = new SparkParticle();
            p.x = cx + (rng.nextFloat() - 0.5f) * 24f;
            p.y = cy + (rng.nextFloat() - 0.5f) * 12f;
            double angle = rng.nextDouble() * Math.PI * 2.0;
            float speed = 45f + rng.nextFloat() * 115f;
            p.vx = (float) Math.cos(angle) * speed;
            p.vy = (float) Math.sin(angle) * speed - 65f;
            p.gravity = 190f;
            p.size = 2.0f + rng.nextFloat() * 2.0f;
            p.maxLifeSec = 0.7f + rng.nextFloat() * 0.7f;
            p.colorArgb =
                    switch (rng.nextInt(3)) {
                        case 0 -> COLOR_GOLD;
                        case 1 -> COLOR_GOLD_BRIGHT;
                        default -> COLOR_EMERALD;
                    };
            sparks.add(p);
        }
    }

    public void showBanner(String text, int accentArgb, float durationSec) {
        this.bannerText = text == null ? "" : text;
        this.bannerAccentArgb = accentArgb;
        float clamped = Math.max(0.1f, Math.min(DEFAULT_BANNER_DURATION_SEC, durationSec));
        this.bannerTotalSec = clamped;
        this.bannerRemainingSec = clamped;
    }

    public List<FlyingCard> flyingCards() {
        return List.copyOf(flyingCards);
    }

    public List<FlyingChip> flyingChips() {
        return List.copyOf(flyingChips);
    }

    public List<SparkParticle> sparks() {
        return List.copyOf(sparks);
    }

    public boolean isBannerActive() {
        return bannerRemainingSec > 0f && !bannerText.isBlank();
    }

    public String bannerText() {
        return bannerText;
    }

    public int bannerAccentArgb() {
        return bannerAccentArgb;
    }

    public float bannerRemainingSec() {
        return bannerRemainingSec;
    }

    public float bannerAlpha01() {
        if (!isBannerActive() || bannerTotalSec <= 0f) {
            return 0f;
        }
        float elapsed = bannerTotalSec - bannerRemainingSec;
        float fadeIn = Math.min(1f, elapsed / 0.14f);
        float fadeOut = Math.min(1f, bannerRemainingSec / 0.35f);
        return Math.max(0f, Math.min(fadeIn, fadeOut));
    }

    private static int accentForEvent(String kind) {
        return switch (kind) {
            case "WIN", "ROUND_WIN", "HAND_WIN", "UNO_CALL" -> COLOR_GOLD;
            case "EIGHT_CLEAR" -> COLOR_EMERALD;
            case "REVOLUTION", "FOUL", "PENALTY" -> COLOR_CRIMSON;
            default -> COLOR_BRASS;
        };
    }

    private static String firstCenterCard(LoungeSnapshot snap) {
        if (snap.table() != null && !snap.table().centerCards().isEmpty()) {
            List<String> cards = snap.table().centerCards();
            return cards.get(cards.size() - 1);
        }
        return "BACK";
    }
}

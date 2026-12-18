package dev.fugu.companion.fabric.client.onboarding;

import dev.fugu.companion.client.onboarding.OnboardingLayoutMath;

/**
 * Thin adapter over the companion-client {@link OnboardingLayoutMath} (verified C1 API:
 * {@code Rect computeMiniHud/computeToast/computeWelcomePanel} with
 * {@code x()/y()/width()/height()} record accessors). Fabric screens/overlays consume
 * only this bridge so layout math stays in one pure module.
 */
public final class OnboardingLayoutBridge {

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean isEmpty() {
            return width <= 0 || height <= 0;
        }

        public boolean intersects(Rect other) {
            return other != null
                    && !isEmpty()
                    && !other.isEmpty()
                    && x < other.right()
                    && right() > other.x()
                    && y < other.bottom()
                    && bottom() > other.y();
        }
    }

    private OnboardingLayoutBridge() {}

    public static Rect computeMiniHud(int screenW, int screenH) {
        return convert(OnboardingLayoutMath.computeMiniHud(screenW, screenH));
    }

    public static Rect computeToast(int screenW, int screenH) {
        return convert(OnboardingLayoutMath.computeToast(screenW, screenH));
    }

    public static Rect computeWelcomePanel(int screenW, int screenH) {
        return convert(OnboardingLayoutMath.computeWelcomePanel(screenW, screenH));
    }

    private static Rect convert(OnboardingLayoutMath.Rect rect) {
        if (rect == null) {
            return new Rect(0, 0, 0, 0);
        }
        return new Rect(rect.x(), rect.y(), rect.width(), rect.height());
    }
}

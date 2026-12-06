package dev.fugu.fishing;

/**
 * Weather condition required for catching a fish species.
 */
public enum WeatherReq {
    ANY("全天候"),
    RAIN("雨天"),
    THUNDER("雷雨");

    private final String jaLabel;

    WeatherReq(String jaLabel) {
        this.jaLabel = jaLabel;
    }

    public String jaLabel() {
        return jaLabel;
    }

    public boolean matches(boolean storm, boolean thunder) {
        return switch (this) {
            case ANY -> true;
            case RAIN -> storm || thunder;
            case THUNDER -> thunder;
        };
    }
}

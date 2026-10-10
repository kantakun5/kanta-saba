package dev.fugu.contracts.version;

/**
 * Versioned API surface identifier.
 */
public record ApiVersion(int major, int minor) {
    public ApiVersion {
        if (major < 0 || minor < 0) {
            throw new IllegalArgumentException("version components must be non-negative");
        }
    }

    public static final ApiVersion V1_0 = new ApiVersion(1, 0);

    public boolean isCompatibleWith(ApiVersion required) {
        return this.major == required.major && this.minor >= required.minor;
    }

    @Override
    public String toString() {
        return major + "." + minor;
    }

    public static ApiVersion parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("ApiVersion must be non-blank");
        }
        String[] parts = raw.split("\\.", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("ApiVersion must be major.minor: " + raw);
        }
        try {
            return new ApiVersion(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("ApiVersion parse failed: " + raw, ex);
        }
    }
}

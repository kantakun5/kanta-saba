package dev.fugu.contracts.ids;

final class IdSupport {
    private IdSupport() {}

    static String requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must be non-blank");
        }
        return value;
    }
}

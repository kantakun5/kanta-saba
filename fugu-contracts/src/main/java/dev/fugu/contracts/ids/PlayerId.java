package dev.fugu.contracts.ids;

public record PlayerId(String value) {
    public PlayerId {
        value = IdSupport.requireNonBlank(value, "PlayerId");
    }

    @Override
    public String toString() {
        return value;
    }
}

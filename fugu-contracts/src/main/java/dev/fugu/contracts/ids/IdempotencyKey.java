package dev.fugu.contracts.ids;

public record IdempotencyKey(String value) {
    public IdempotencyKey {
        value = IdSupport.requireNonBlank(value, "IdempotencyKey");
    }

    @Override
    public String toString() {
        return value;
    }
}

package dev.fugu.contracts.ids;

public record CorrelationId(String value) {
    public CorrelationId {
        value = IdSupport.requireNonBlank(value, "CorrelationId");
    }

    @Override
    public String toString() {
        return value;
    }
}

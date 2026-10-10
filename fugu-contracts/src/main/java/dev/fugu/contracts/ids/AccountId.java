package dev.fugu.contracts.ids;

public record AccountId(String value) {
    public AccountId {
        value = IdSupport.requireNonBlank(value, "AccountId");
    }

    @Override
    public String toString() {
        return value;
    }
}

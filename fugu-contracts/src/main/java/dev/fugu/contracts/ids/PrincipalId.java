package dev.fugu.contracts.ids;

public record PrincipalId(String value) {
    public PrincipalId {
        value = IdSupport.requireNonBlank(value, "PrincipalId");
    }

    @Override
    public String toString() {
        return value;
    }
}

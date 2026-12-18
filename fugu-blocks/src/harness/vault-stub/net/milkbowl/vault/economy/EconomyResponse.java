package net.milkbowl.vault.economy;

/**
 * Minimal Vault-API-compatible response type for the B-233b
 * {@code VaultApiOnlyStub} fixture (Lane V). Only the surface that
 * {@code FuguCore} links against is reproduced: the four-argument constructor
 * and the {@code FAILURE} / {@code NOT_IMPLEMENTED} / {@code SUCCESS} response
 * kinds it constructs. This is a test fixture, not the real Vault plugin.
 */
public class EconomyResponse {

    public enum ResponseType {
        SUCCESS,
        FAILURE,
        NOT_IMPLEMENTED,
        BANK_FULL,
        BANK_EXPIRED,
        BANK_NOT_FOUND,
        ACCOUNT_NOT_FOUND,
        INSUFFICIENT_FUNDS
    }

    public double amount;
    public double balance;
    public ResponseType type;
    public String errorMessage;

    public EconomyResponse(double amount, double balance, ResponseType type, String errorMessage) {
        this.amount = amount;
        this.balance = balance;
        this.type = type;
        this.errorMessage = errorMessage;
    }

    public boolean transactionSuccess() {
        return type == ResponseType.SUCCESS;
    }
}

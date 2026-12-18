package net.milkbowl.vault.economy;

import java.util.Collections;
import java.util.List;
import org.bukkit.OfflinePlayer;

/**
 * Fail-closed default {@link Economy} implementation for the B-233b
 * {@code VaultApiOnlyStub} fixture (Lane V). Every money-moving operation
 * returns {@link EconomyResponse.ResponseType#NOT_IMPLEMENTED}; balances read
 * as zero. The stub exists only so {@code FuguCore} can resolve the Vault API
 * classes while no provider is registered (N-INNER-02b) — it must never be
 * used as a real economy backend.
 */
public abstract class AbstractEconomy implements Economy {

    private static EconomyResponse notImplemented() {
        return new EconomyResponse(0.0D, 0.0D, EconomyResponse.ResponseType.NOT_IMPLEMENTED,
                "VaultApiOnlyStub: no economy provider (fixture only)");
    }

    @Override public String format(String amount) {
        return amount == null ? "" : amount;
    }

    @Override public boolean hasAccount(OfflinePlayer player) {
        return false;
    }

    @Override public boolean hasAccount(String playerName) {
        return false;
    }

    @Override public boolean hasAccount(OfflinePlayer player, String world) {
        return false;
    }

    @Override public boolean hasAccount(String playerName, String world) {
        return false;
    }

    @Override public double getBalance(OfflinePlayer player) {
        return 0.0D;
    }

    @Override public double getBalance(String playerName) {
        return 0.0D;
    }

    @Override public double getBalance(OfflinePlayer player, String world) {
        return 0.0D;
    }

    @Override public double getBalance(String playerName, String world) {
        return 0.0D;
    }

    @Override public boolean has(OfflinePlayer player, double amount) {
        return false;
    }

    @Override public boolean has(String playerName, double amount) {
        return false;
    }

    @Override public boolean has(OfflinePlayer player, String world, double amount) {
        return false;
    }

    @Override public boolean has(String playerName, String world, double amount) {
        return false;
    }

    @Override public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) {
        return notImplemented();
    }

    @Override public EconomyResponse withdrawPlayer(String playerName, double amount) {
        return notImplemented();
    }

    @Override public EconomyResponse withdrawPlayer(OfflinePlayer player, String world, double amount) {
        return notImplemented();
    }

    @Override public EconomyResponse withdrawPlayer(String playerName, String world, double amount) {
        return notImplemented();
    }

    @Override public EconomyResponse depositPlayer(OfflinePlayer player, double amount) {
        return notImplemented();
    }

    @Override public EconomyResponse depositPlayer(String playerName, double amount) {
        return notImplemented();
    }

    @Override public EconomyResponse depositPlayer(OfflinePlayer player, String world, double amount) {
        return notImplemented();
    }

    @Override public EconomyResponse depositPlayer(String playerName, String world, double amount) {
        return notImplemented();
    }

    @Override public boolean createPlayerAccount(OfflinePlayer player) {
        return false;
    }

    @Override public boolean createPlayerAccount(String playerName) {
        return false;
    }

    @Override public boolean createPlayerAccount(OfflinePlayer player, String world) {
        return false;
    }

    @Override public boolean createPlayerAccount(String playerName, String world) {
        return false;
    }

    @Override public int playerAccountCount() {
        return 0;
    }

    @Override public double maxPlayerBalance() {
        return 0.0D;
    }

    @Override public double maxBalance() {
        return 0.0D;
    }

    @Override public List<String> getBanks() {
        return Collections.emptyList();
    }

    @Override public boolean isBankOwner(String bank, OfflinePlayer player) {
        return false;
    }

    @Override public boolean isBankOwner(String bank, String playerName) {
        return false;
    }

    @Override public boolean isBankMember(String bank, OfflinePlayer player) {
        return false;
    }

    @Override public boolean isBankMember(String bank, String playerName) {
        return false;
    }

    @Override public EconomyResponse getBankBalance(String bank) {
        return notImplemented();
    }

    @Override public EconomyResponse hasBankBalance(String bank, double amount) {
        return notImplemented();
    }

    @Override public EconomyResponse createBank(String bank, String player) {
        return notImplemented();
    }

    @Override public EconomyResponse createBank(String bank, OfflinePlayer player) {
        return notImplemented();
    }

    @Override public EconomyResponse deleteBank(String bank) {
        return notImplemented();
    }

    @Override public EconomyResponse bankBalance(String bank) {
        return notImplemented();
    }

    @Override public EconomyResponse bankHas(String bank, double amount) {
        return notImplemented();
    }

    @Override public EconomyResponse bankWithdraw(String bank, double amount) {
        return notImplemented();
    }

    @Override public EconomyResponse bankDeposit(String bank, double amount) {
        return notImplemented();
    }

    @Override public String getBankOwner(String bank) {
        return "";
    }

    @Override public List<String> bankMembers(String bank) {
        return Collections.emptyList();
    }
}

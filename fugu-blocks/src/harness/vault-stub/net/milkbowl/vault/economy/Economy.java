package net.milkbowl.vault.economy;

import java.util.List;
import org.bukkit.OfflinePlayer;

/**
 * Minimal Vault-API-compatible {@code Economy} interface for the B-233b
 * {@code VaultApiOnlyStub} fixture (Lane V, N-INNER-02b).
 *
 * <p>Purpose: let {@code FuguCore} resolve {@code net.milkbowl.vault.economy.Economy}
 * at class-load time (its {@code enforceVaultExclusive} references the class
 * literal) while <b>no</b> {@code Vault}/{@code VaultUnlocked} plugin is present,
 * so {@code FuguVaultEconomyRegistrar} skips provider registration and
 * {@code ServicesManager.getRegistrations(Economy.class)} stays empty — the
 * exact precondition for inner gate rank 2 {@code GATE_INNER_VAULT_MISSING}.
 * This stub never registers an {@code Economy} provider itself.
 *
 * <p>The method set mirrors the classic Vault Economy API that the bundled
 * {@code VaultUnlocked-2.20.2.jar} exposes; {@code AbstractEconomy} supplies
 * fail-closed defaults. Fixture only — never ship with production.
 */
public interface Economy {

    boolean isEnabled();

    String getName();

    boolean hasBankSupport();

    int fractionalDigits();

    String format(String amount);

    String format(double amount);

    String currencyNameSingular();

    String currencyNamePlural();

    boolean hasAccount(OfflinePlayer player);

    boolean hasAccount(String playerName);

    boolean hasAccount(OfflinePlayer player, String world);

    boolean hasAccount(String playerName, String world);

    double getBalance(OfflinePlayer player);

    double getBalance(String playerName);

    double getBalance(OfflinePlayer player, String world);

    double getBalance(String playerName, String world);

    boolean has(OfflinePlayer player, double amount);

    boolean has(String playerName, double amount);

    boolean has(OfflinePlayer player, String world, double amount);

    boolean has(String playerName, String world, double amount);

    EconomyResponse withdrawPlayer(OfflinePlayer player, double amount);

    EconomyResponse withdrawPlayer(String playerName, double amount);

    EconomyResponse withdrawPlayer(OfflinePlayer player, String world, double amount);

    EconomyResponse withdrawPlayer(String playerName, String world, double amount);

    EconomyResponse depositPlayer(OfflinePlayer player, double amount);

    EconomyResponse depositPlayer(String playerName, double amount);

    EconomyResponse depositPlayer(OfflinePlayer player, String world, double amount);

    EconomyResponse depositPlayer(String playerName, String world, double amount);

    boolean createPlayerAccount(OfflinePlayer player);

    boolean createPlayerAccount(String playerName);

    boolean createPlayerAccount(OfflinePlayer player, String world);

    boolean createPlayerAccount(String playerName, String world);

    int playerAccountCount();

    double maxPlayerBalance();

    double maxBalance();

    List<String> getBanks();

    boolean isBankOwner(String bank, OfflinePlayer player);

    boolean isBankOwner(String bank, String playerName);

    boolean isBankMember(String bank, OfflinePlayer player);

    boolean isBankMember(String bank, String playerName);

    EconomyResponse getBankBalance(String bank);

    EconomyResponse hasBankBalance(String bank, double amount);

    EconomyResponse createBank(String bank, String player);

    EconomyResponse createBank(String bank, OfflinePlayer player);

    EconomyResponse deleteBank(String bank);

    EconomyResponse bankBalance(String bank);

    EconomyResponse bankHas(String bank, double amount);

    EconomyResponse bankWithdraw(String bank, double amount);

    EconomyResponse bankDeposit(String bank, double amount);

    String getBankOwner(String bank);

    List<String> bankMembers(String bank);
}

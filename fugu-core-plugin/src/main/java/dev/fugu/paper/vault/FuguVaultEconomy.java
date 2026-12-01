package dev.fugu.paper.vault;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.vault.VaultAmountConverter;
import dev.fugu.vault.VaultBridgeEconomy;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;
import net.milkbowl.vault.economy.AbstractEconomy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

/**
 * Classic Vault {@link net.milkbowl.vault.economy.Economy} provider backed by Fugu Core.
 *
 * <p>Reads are live against Core. Synchronous deposit/withdraw fail closed (D-017) with
 * {@link EconomyResponse.ResponseType#FAILURE} — never throws into third-party plugins.
 */
public final class FuguVaultEconomy extends AbstractEconomy {
    private final VaultBridgeEconomy bridge;
    private final Supplier<ControlContext> controlContext;
    private final int fractionalDigits;
    private final String currencySingular;
    private final String currencyPlural;
    private final Logger logger;
    private volatile boolean enabled;

    public FuguVaultEconomy(
            VaultBridgeEconomy bridge,
            Supplier<ControlContext> controlContext,
            int fractionalDigits,
            String currencySingular,
            String currencyPlural,
            Logger logger) {
        this.bridge = Objects.requireNonNull(bridge, "bridge");
        this.controlContext = Objects.requireNonNull(controlContext, "controlContext");
        if (fractionalDigits < 0) {
            throw new IllegalArgumentException("fractionalDigits must be >= 0");
        }
        this.fractionalDigits = fractionalDigits;
        this.currencySingular = Objects.requireNonNull(currencySingular, "currencySingular");
        this.currencyPlural = Objects.requireNonNull(currencyPlural, "currencyPlural");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.enabled = true;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public boolean isEnabled() {
        return enabled && controlContext.get() != null;
    }

    @Override
    public String getName() {
        return "FuguCore";
    }

    @Override
    public boolean hasBankSupport() {
        return false;
    }

    @Override
    public int fractionalDigits() {
        return fractionalDigits;
    }

    @Override
    public String format(double amount) {
        return String.format(java.util.Locale.ROOT, "%." + fractionalDigits + "f %s", amount, currencyPlural);
    }

    @Override
    public String currencyNamePlural() {
        return currencyPlural;
    }

    @Override
    public String currencyNameSingular() {
        return currencySingular;
    }

    @Override
    public boolean hasAccount(String playerName) {
        return resolveUuid(playerName) != null;
    }

    @Override
    public boolean hasAccount(String playerName, String worldName) {
        return hasAccount(playerName);
    }

    @Override
    public boolean hasAccount(OfflinePlayer player) {
        return player != null && player.getUniqueId() != null;
    }

    @Override
    public boolean hasAccount(OfflinePlayer player, String worldName) {
        return hasAccount(player);
    }

    @Override
    public double getBalance(String playerName) {
        UUID uuid = resolveUuid(playerName);
        if (uuid == null) {
            return 0.0d;
        }
        return balanceOf(uuid);
    }

    @Override
    public double getBalance(String playerName, String world) {
        return getBalance(playerName);
    }

    @Override
    public double getBalance(OfflinePlayer player) {
        if (player == null || player.getUniqueId() == null) {
            return 0.0d;
        }
        return balanceOf(player.getUniqueId());
    }

    @Override
    public double getBalance(OfflinePlayer player, String world) {
        return getBalance(player);
    }

    @Override
    public boolean has(String playerName, double amount) {
        return getBalance(playerName) >= amount;
    }

    @Override
    public boolean has(String playerName, String worldName, double amount) {
        return has(playerName, amount);
    }

    @Override
    public boolean has(OfflinePlayer player, double amount) {
        return getBalance(player) >= amount;
    }

    @Override
    public boolean has(OfflinePlayer player, String worldName, double amount) {
        return has(player, amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(String playerName, double amount) {
        return refuseWrite("withdrawPlayer", playerName, amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(String playerName, String worldName, double amount) {
        return refuseWrite("withdrawPlayer", playerName, amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) {
        return refuseWrite("withdrawPlayer", player, amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer player, String worldName, double amount) {
        return refuseWrite("withdrawPlayer", player, amount);
    }

    @Override
    public EconomyResponse depositPlayer(String playerName, double amount) {
        return refuseWrite("depositPlayer", playerName, amount);
    }

    @Override
    public EconomyResponse depositPlayer(String playerName, String worldName, double amount) {
        return refuseWrite("depositPlayer", playerName, amount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, double amount) {
        return refuseWrite("depositPlayer", player, amount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, String worldName, double amount) {
        return refuseWrite("depositPlayer", player, amount);
    }

    @Override
    public EconomyResponse createBank(String name, String player) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse createBank(String name, OfflinePlayer player) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse deleteBank(String name) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse bankBalance(String name) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse bankHas(String name, double amount) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse bankWithdraw(String name, double amount) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse bankDeposit(String name, double amount) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse isBankOwner(String name, String playerName) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse isBankOwner(String name, OfflinePlayer player) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse isBankMember(String name, String playerName) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse isBankMember(String name, OfflinePlayer player) {
        return bankUnsupported();
    }

    @Override
    public List<String> getBanks() {
        return Collections.emptyList();
    }

    @Override
    public boolean createPlayerAccount(String playerName) {
        return hasAccount(playerName);
    }

    @Override
    public boolean createPlayerAccount(String playerName, String worldName) {
        return createPlayerAccount(playerName);
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer player) {
        return hasAccount(player);
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer player, String worldName) {
        return createPlayerAccount(player);
    }

    private double balanceOf(UUID uuid) {
        ControlContext ctx = controlContext.get();
        if (ctx == null) {
            return 0.0d;
        }
        try {
            return bridge.getBalance(new PlayerId(uuid.toString()), ctx).doubleValue();
        } catch (RuntimeException ex) {
            logger.warning("Vault getBalance failed for " + uuid + ": " + ex.getMessage());
            return 0.0d;
        }
    }

    private EconomyResponse refuseWrite(String api, OfflinePlayer player, double amount) {
        // BUG-138, BUG-140: Read balance directly via OfflinePlayer UUID without sync Mojang lookup or NPE.
        double balance = (player == null || player.getUniqueId() == null) ? 0.0d : balanceOf(player.getUniqueId());
        return refuseWriteWithBalance(api, balance, amount);
    }

    private EconomyResponse refuseWrite(String api, String playerName, double amount) {
        double balance = playerName == null ? 0.0d : getBalance(playerName);
        return refuseWriteWithBalance(api, balance, amount);
    }

    private EconomyResponse refuseWriteWithBalance(String api, double balance, double amount) {
        try {
            VaultAmountConverter.fromDoubleExact(Math.max(0.0d, amount), fractionalDigits);
        } catch (IllegalArgumentException ex) {
            return new EconomyResponse(
                    0.0d, balance, EconomyResponse.ResponseType.FAILURE, "inexact amount: " + amount);
        }
        // Validate-only then fail closed (D-017). Do not throw — Vault callers expect EconomyResponse.
        return new EconomyResponse(
                0.0d,
                balance,
                EconomyResponse.ResponseType.FAILURE,
                "Fugu refuses sync " + api + " (D-017); use Core async reward/ops");
    }

    private static EconomyResponse bankUnsupported() {
        return new EconomyResponse(
                0.0d, 0.0d, EconomyResponse.ResponseType.NOT_IMPLEMENTED, "banks not supported");
    }

    static UUID resolveUuid(String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return null;
        }
        OfflinePlayer online = Bukkit.getPlayerExact(playerName);
        if (online != null) {
            return online.getUniqueId();
        }
        OfflinePlayer offline = Bukkit.getOfflinePlayerIfCached(playerName);
        if (offline != null && offline.getUniqueId() != null) {
            return offline.getUniqueId();
        }
        // BUG-138: Never invoke blocking Mojang HTTP lookup on online-mode servers.
        if (!Bukkit.getOnlineMode()) {
            OfflinePlayer derived = Bukkit.getOfflinePlayer(playerName);
            return derived == null ? null : derived.getUniqueId();
        }
        return null;
    }

    public static String nameOf(OfflinePlayer player) {
        return VaultPlayerNames.nameOf(player);
    }
}

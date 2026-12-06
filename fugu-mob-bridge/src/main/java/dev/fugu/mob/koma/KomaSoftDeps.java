package dev.fugu.mob.koma;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.gacha.FuguGachaPlugin;
import dev.fugu.gacha.GachaTicketItems;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.random.RandomGenerator;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Isolated soft-dependency bridges for FuguCombat, FuguPotions, FuguGacha, and FuguCore.
 * Uses target plugin classloaders for reflective lookups to avoid circular {@code softdepend}.
 */
public final class KomaSoftDeps {
    private static final Logger LOGGER = Logger.getLogger(KomaSoftDeps.class.getName());
    private static final String COMBAT_SERVICE_CLASS = "dev.fugu.combat.RaidCombatRewardService";
    private static final String POTION_SERVICE_CLASS = "dev.fugu.potions.PotionItemService";

    private KomaSoftDeps() {}

    public static boolean isCombatAvailable() {
        if (Bukkit.getServer() == null || Bukkit.getPluginManager() == null) {
            return false;
        }
        Plugin combat = Bukkit.getPluginManager().getPlugin("FuguCombat");
        if (combat == null || !combat.isEnabled()) {
            return false;
        }
        try {
            Class<?> svcClass =
                    Class.forName(COMBAT_SERVICE_CLASS, false, combat.getClass().getClassLoader());
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(svcClass);
            return rsp != null && rsp.getProvider() != null;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return false;
        }
    }

    public static boolean grantProofs(UUID playerId, int proofs) {
        if (playerId == null || proofs <= 0 || Bukkit.getServer() == null) {
            return false;
        }
        Plugin combat = Bukkit.getPluginManager().getPlugin("FuguCombat");
        if (combat == null || !combat.isEnabled()) {
            return false;
        }
        try {
            Class<?> svcClass =
                    Class.forName(COMBAT_SERVICE_CLASS, false, combat.getClass().getClassLoader());
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(svcClass);
            if (rsp == null || rsp.getProvider() == null) {
                return false;
            }
            Method method =
                    svcClass.getMethod(
                            "grantRaidExtractionBonus", UUID.class, long.class, int.class);
            Object res = method.invoke(rsp.getProvider(), playerId, 0L, proofs);
            return Boolean.TRUE.equals(res);
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError ignored) {
            return false;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LOGGER.warning("KomaSoftDeps.grantProofs failed for " + playerId + ": " + ex.getMessage());
            return false;
        }
    }

    public static boolean openCombatSkillRoll(
            Player player, int tier, boolean fromBoss, String idempotencyKey) {
        if (player == null
                || !player.isOnline()
                || player.isDead()
                || tier <= 0
                || idempotencyKey == null
                || idempotencyKey.isBlank()
                || Bukkit.getServer() == null) {
            return false;
        }
        Plugin combat = Bukkit.getPluginManager().getPlugin("FuguCombat");
        if (combat == null || !combat.isEnabled()) {
            return false;
        }
        try {
            Class<?> svcClass =
                    Class.forName(COMBAT_SERVICE_CLASS, false, combat.getClass().getClassLoader());
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(svcClass);
            if (rsp == null || rsp.getProvider() == null) {
                return false;
            }
            Method method =
                    svcClass.getMethod(
                            "openSealedSkillTome",
                            Player.class,
                            int.class,
                            boolean.class,
                            String.class);
            Object result = method.invoke(rsp.getProvider(), player, tier, fromBoss, idempotencyKey);
            if (result == null) {
                return false;
            }
            Class<?> resClass = result.getClass();
            boolean ok = Boolean.TRUE.equals(resClass.getMethod("ok").invoke(result));
            if (ok) {
                String skillName = String.valueOf(resClass.getMethod("skillName").invoke(result));
                String rarityDisplay =
                        String.valueOf(resClass.getMethod("rarityDisplay").invoke(result));
                int level = ((Number) resClass.getMethod("level").invoke(result)).intValue();
                String placement = String.valueOf(resClass.getMethod("placement").invoke(result));
                player.sendMessage(
                        "§d§l✦ コマバトルスキル獲得！ §r"
                                + rarityDisplay
                                + " §f"
                                + skillName
                                + " §7Lv."
                                + level
                                + " §8("
                                + placement
                                + ")");
            } else {
                String message = String.valueOf(resClass.getMethod("message").invoke(result));
                if (message != null && !message.isBlank() && !"null".equals(message)) {
                    player.sendMessage("§e[スキル付与] §7" + message);
                }
            }
            return ok;
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError ignored) {
            return false;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LOGGER.warning("KomaSoftDeps.openCombatSkillRoll failed: " + ex.getMessage());
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    public static ItemStack createRandomExtremePotion(RandomGenerator rng, int count) {
        if (count < 1 || Bukkit.getServer() == null) {
            return null;
        }
        Plugin potions = Bukkit.getPluginManager().getPlugin("FuguPotions");
        if (potions == null || !potions.isEnabled()) {
            return null;
        }
        RandomGenerator random = rng == null ? ThreadLocalRandom.current() : rng;
        try {
            Class<?> svcClass =
                    Class.forName(POTION_SERVICE_CLASS, false, potions.getClass().getClassLoader());
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(svcClass);
            if (rsp == null || rsp.getProvider() == null) {
                return null;
            }
            Object svc = rsp.getProvider();
            List<String> kinds = (List<String>) svcClass.getMethod("kinds").invoke(svc);
            if (kinds == null || kinds.isEmpty()) {
                return null;
            }
            String chosen = kinds.get(random.nextInt(kinds.size()));
            int clamped = Math.max(1, Math.min(99, count));
            return (ItemStack)
                    svcClass.getMethod("create", String.class, int.class)
                            .invoke(svc, chosen, clamped);
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError ignored) {
            return null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LOGGER.warning("KomaSoftDeps.createRandomExtremePotion failed: " + ex.getMessage());
            return null;
        }
    }

    public static ItemStack createGachaTicket(String rarityName, int count) {
        if (rarityName == null || rarityName.isBlank() || count < 1 || Bukkit.getServer() == null) {
            return null;
        }
        Plugin gacha = Bukkit.getPluginManager().getPlugin("FuguGacha");
        if (gacha == null) {
            return null;
        }
        try {
            return GachaBridge.createTicket(rarityName, count);
        } catch (LinkageError | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "KomaSoftDeps.createGachaTicket failed", ex);
            return null;
        }
    }

    public static boolean deliverGachaTicket(Player player, String rarityName, int count) {
        if (player == null
                || !player.isOnline()
                || player.isDead()
                || rarityName == null
                || rarityName.isBlank()
                || count < 1
                || Bukkit.getServer() == null) {
            return false;
        }
        Plugin gacha = Bukkit.getPluginManager().getPlugin("FuguGacha");
        if (gacha == null || !gacha.isEnabled()) {
            return false;
        }
        try {
            return GachaBridge.deliverTicket(gacha, player, rarityName, count);
        } catch (LinkageError | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "KomaSoftDeps.deliverGachaTicket failed", ex);
            return false;
        }
    }

    public static CompletableFuture<Boolean> grantCoinsAsync(
            UUID playerId, int coins, String idempotencyKey, String reason) {
        if (playerId == null
                || coins <= 0
                || idempotencyKey == null
                || idempotencyKey.isBlank()
                || Bukkit.getServer() == null) {
            return CompletableFuture.completedFuture(false);
        }
        try {
            return CoreBridge.grantCoinsAsync(playerId, coins, idempotencyKey, reason);
        } catch (LinkageError | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "KomaSoftDeps.grantCoinsAsync failed", ex);
            return CompletableFuture.completedFuture(false);
        }
    }

    private static final class GachaBridge {
        private GachaBridge() {}

        static ItemStack createTicket(String rarityName, int count) {
            Optional<GachaTicketItems.Rarity> rarity = GachaTicketItems.Rarity.parse(rarityName);
            if (rarity.isEmpty()) {
                return null;
            }
            return GachaTicketItems.create(rarity.get(), Math.min(64, count));
        }

        static boolean deliverTicket(Plugin plugin, Player player, String rarityName, int count) {
            if (!(plugin instanceof FuguGachaPlugin gacha) || gacha.pullService() == null) {
                return false;
            }
            Optional<GachaTicketItems.Rarity> rarityOpt = GachaTicketItems.Rarity.parse(rarityName);
            if (rarityOpt.isEmpty()) {
                return false;
            }
            GachaTicketItems.Rarity rarity = rarityOpt.get();
            int remaining = count;
            while (remaining > 0) {
                int batch = Math.min(64, remaining);
                ItemStack stack = GachaTicketItems.create(rarity, batch);
                gacha.pullService().deliverOrPending(player, stack);
                remaining -= batch;
            }
            return true;
        }
    }

    private static final class CoreBridge {
        private static final CurrencyId FUGU_COIN = new CurrencyId("fugu_coin");
        private static final AccountId UNUSED_SINK = new AccountId("unused:sink");

        private CoreBridge() {}

        static CompletableFuture<Boolean> grantCoinsAsync(
                UUID playerId, int coins, String idempotencyKey, String reason) {
            RegisteredServiceProvider<ControlPlaneService> planeRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            if (planeRsp == null
                    || planeRsp.getProvider() == null
                    || currencyRsp == null
                    || currencyRsp.getProvider() == null) {
                return CompletableFuture.completedFuture(false);
            }
            ControlPlaneService.StatusResult status = planeRsp.getProvider().status();
            if (status == null
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                return CompletableFuture.completedFuture(false);
            }
            ControlContext ctx = status.adoptedContext().get();
            long minor = Math.multiplyExact((long) coins, 100L);
            String finalReason = (reason == null || reason.isBlank()) ? "koma_reward" : reason;
            CurrencyService.PostingRequest req =
                    new CurrencyService.PostingRequest(
                            new IdempotencyKey(idempotencyKey),
                            new PlayerId(playerId.toString()),
                            UNUSED_SINK,
                            Money.ofMinor(FUGU_COIN, minor),
                            ctx,
                            finalReason);
            return currencyRsp
                    .getProvider()
                    .postSourceRewardAsync(req)
                    .handle(
                            (res, err) -> {
                                if (err != null) {
                                    LOGGER.log(
                                            Level.WARNING,
                                            "Koma coin async posting threw for " + playerId,
                                            err);
                                    return false;
                                }
                                if (res == null || res.errorCode() != FuguErrorCode.OK) {
                                    LOGGER.warning(
                                            "Koma coin async posting failed for "
                                                    + playerId
                                                    + " code="
                                                    + (res == null ? "null" : res.errorCode()));
                                    return false;
                                }
                                return true;
                            });
        }
    }
}

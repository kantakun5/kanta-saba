package dev.fugu.mob.koma;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Delivers Koma Battle prizes and consolation rewards idempotently with full pending fallback for
 * items, coins, hunter proofs, gacha tickets, and combat skill rolls.
 */
public final class KomaRewardDeliverer {
    public record PendingCoinCall(
            UUID playerId,
            int coins,
            String idempotencyKey,
            String reason,
            CompletableFuture<Boolean> future) {}

    private final KomaPendingStore pendingStore;
    private final Logger logger;

    public KomaRewardDeliverer(KomaPendingStore pendingStore, Logger logger) {
        this.pendingStore = pendingStore;
        this.logger = logger;
    }

    public void deliverEntry(String encounterId, KomaParticipant winner, KomaEntry entry) {
        deliverEntry(encounterId, winner, entry, null);
    }

    void deliverEntry(
            String encounterId,
            KomaParticipant winner,
            KomaEntry entry,
            List<PendingCoinCall> coinCallsOut) {
        if (encounterId == null
                || winner == null
                || entry == null
                || KomaBattleRules.DEMO_RIVAL_UUID.equals(winner.playerId())) {
            return;
        }
        UUID playerId = winner.playerId();
        String baseKey = "koma:" + encounterId + ":" + playerId + ":entry:" + entry.id();
        if (pendingStore.isRewardDelivered(baseKey)) {
            return;
        }

        Player online = Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
        boolean liveRecipient = online != null && online.isOnline() && !online.isDead();
        boolean deliveredToPending = false;

        if (entry.coins() > 0) {
            String coinKey = baseKey + ":coin";
            CompletableFuture<Boolean> future =
                    KomaSoftDeps.grantCoinsAsync(playerId, entry.coins(), coinKey, "koma_reward");
            trackCoinFuture(playerId, entry.coins(), coinKey, "koma_reward", future, coinCallsOut);
        }

        if (entry.proofs() > 0) {
            boolean ok = KomaSoftDeps.grantProofs(playerId, entry.proofs());
            if (!ok) {
                pendingStore.enqueueProofs(playerId, entry.proofs(), baseKey + ":proofs");
                deliveredToPending = true;
            }
        }

        if (entry.gachaTicketRarity() != null
                && !entry.gachaTicketRarity().isBlank()
                && entry.gachaTicketCount() > 0) {
            boolean sent =
                    liveRecipient
                            && KomaSoftDeps.deliverGachaTicket(
                                    online, entry.gachaTicketRarity(), entry.gachaTicketCount());
            if (!sent) {
                ItemStack ticket =
                        KomaSoftDeps.createGachaTicket(
                                entry.gachaTicketRarity(), entry.gachaTicketCount());
                if (ticket != null) {
                    deliveredToPending |=
                            deliverItemOrPending(
                                    online,
                                    playerId,
                                    encounterId,
                                    entry.displayName(),
                                    ticket);
                } else {
                    pendingStore.enqueueTicket(
                            playerId,
                            entry.gachaTicketRarity(),
                            entry.gachaTicketCount(),
                            baseKey + ":ticket");
                    deliveredToPending = true;
                }
            }
        }

        if (entry.itemReward() != null && !entry.itemReward().getType().isAir()) {
            deliveredToPending |=
                    deliverItemOrPending(
                            online,
                            playerId,
                            encounterId,
                            entry.displayName(),
                            entry.itemReward().clone());
        }

        if (entry.combatSkillRollTier() > 0) {
            String skillKey = baseKey + ":skill";
            boolean ok =
                    liveRecipient
                            && KomaSoftDeps.openCombatSkillRoll(
                                    online,
                                    entry.combatSkillRollTier(),
                                    entry.combatSkillFromBoss(),
                                    skillKey);
            if (!ok) {
                pendingStore.enqueueSkill(
                        playerId,
                        entry.combatSkillRollTier(),
                        entry.combatSkillFromBoss(),
                        skillKey);
                deliveredToPending = true;
            }
        }

        pendingStore.markRewardDelivered(baseKey);

        if (online != null && online.isOnline()) {
            String tierTag =
                    switch (entry.tier()) {
                        case GRAND -> "§6§l[大当たり] ";
                        case MEDIUM -> "§d§l[中当たり] ";
                        case SMALL -> "§b[小当たり] ";
                    };
            online.sendMessage("§e§l✦ コマバトル獲得！ " + tierTag + "§r" + entry.displayName());
            if (deliveredToPending) {
                online.sendMessage("§e一部または全ての報酬を保留に退避しました → §f/loot claim");
            }
            Sound sound =
                    entry.tier() == KomaTier.GRAND
                            ? Sound.UI_TOAST_CHALLENGE_COMPLETE
                            : Sound.ENTITY_PLAYER_LEVELUP;
            online.playSound(
                    online.getLocation(), sound, 0.8f, entry.tier() == KomaTier.GRAND ? 1.1f : 1.3f);
        }
    }

    public void deliverConsolation(
            String encounterId, KomaParticipant participant, int coins, int proofs) {
        deliverConsolation(encounterId, participant, coins, proofs, null);
    }

    void deliverConsolation(
            String encounterId,
            KomaParticipant participant,
            int coins,
            int proofs,
            List<PendingCoinCall> coinCallsOut) {
        if (encounterId == null
                || participant == null
                || (coins <= 0 && proofs <= 0)
                || KomaBattleRules.DEMO_RIVAL_UUID.equals(participant.playerId())) {
            return;
        }
        UUID playerId = participant.playerId();
        String baseKey = "koma:" + encounterId + ":" + playerId + ":consolation";
        if (pendingStore.isRewardDelivered(baseKey)) {
            return;
        }
        if (coins > 0) {
            String coinKey = baseKey + ":coin";
            CompletableFuture<Boolean> future =
                    KomaSoftDeps.grantCoinsAsync(playerId, coins, coinKey, "koma_consolation");
            trackCoinFuture(playerId, coins, coinKey, "koma_consolation", future, coinCallsOut);
        }
        if (proofs > 0) {
            boolean ok = KomaSoftDeps.grantProofs(playerId, proofs);
            if (!ok) {
                pendingStore.enqueueProofs(playerId, proofs, baseKey + ":proofs");
            }
        }
        pendingStore.markRewardDelivered(baseKey);

        Player online = Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
        if (online != null && online.isOnline()) {
            StringBuilder msg = new StringBuilder("§7[コマバトル] §e敗者慰労報酬: ");
            if (coins > 0) {
                msg.append("§6+").append(coins).append("コイン");
            }
            if (proofs > 0) {
                if (coins > 0) {
                    msg.append(" §7/ ");
                }
                msg.append("§b狩人の証 +").append(proofs);
            }
            online.sendMessage(msg.toString());
        }
    }

    /**
     * Grants {@code stack} directly into {@code player}'s inventory or enqueues into
     * {@link KomaPendingStore} when offline, dead, or full. Returns {@code true} if any part went to
     * pending storage.
     */
    public boolean deliverItemOrPending(
            Player player, UUID playerId, String encounterId, String label, ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0 || playerId == null) {
            return false;
        }
        if (player != null
                && player.isOnline()
                && !player.isDead()
                && KomaInventoryFit.canFit(player.getInventory(), stack)) {
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
            if (leftover.isEmpty()) {
                return false;
            }
            for (ItemStack rest : leftover.values()) {
                if (rest != null && !rest.getType().isAir() && rest.getAmount() > 0) {
                    pendingStore.enqueue(playerId, encounterId, label, rest);
                }
            }
            return true;
        }
        pendingStore.enqueue(playerId, encounterId, label, stack.clone());
        logger.fine("Queued Koma reward to pending store player=" + playerId + " label=" + label);
        return true;
    }

    void awaitOrPersistCoins(List<PendingCoinCall> calls, long timeoutMillis) {
        if (calls == null || calls.isEmpty()) {
            return;
        }
        List<CompletableFuture<?>> rawFutures = new ArrayList<>(calls.size());
        for (PendingCoinCall call : calls) {
            if (call.future() != null && !call.future().isDone()) {
                rawFutures.add(call.future());
            }
        }
        if (!rawFutures.isEmpty()) {
            try {
                CompletableFuture.allOf(rawFutures.toArray(CompletableFuture[]::new))
                        .get(Math.max(100L, timeoutMillis), TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                // Unfinished/failed calls are persisted below.
            }
        }
        for (PendingCoinCall call : calls) {
            boolean ok =
                    call.future() != null
                            && call.future().isDone()
                            && !call.future().isCompletedExceptionally()
                            && Boolean.TRUE.equals(call.future().getNow(false));
            if (!ok) {
                pendingStore.enqueueCoins(
                        call.playerId(), call.coins(), call.idempotencyKey(), call.reason());
            }
        }
    }

    private void trackCoinFuture(
            UUID playerId,
            int coins,
            String idempotencyKey,
            String reason,
            CompletableFuture<Boolean> future,
            List<PendingCoinCall> coinCallsOut) {
        if (coinCallsOut != null) {
            coinCallsOut.add(new PendingCoinCall(playerId, coins, idempotencyKey, reason, future));
        }
        if (future == null) {
            pendingStore.enqueueCoins(playerId, coins, idempotencyKey, reason);
            return;
        }
        future.whenComplete(
                (ok, err) -> {
                    if (err != null || !Boolean.TRUE.equals(ok)) {
                        pendingStore.enqueueCoins(playerId, coins, idempotencyKey, reason);
                    }
                });
    }
}

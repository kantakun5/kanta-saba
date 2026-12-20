package dev.fugu.paper.reward;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.paper.ticket.GachaTicketRarity;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import dev.fugu.vault.VaultAmountConverter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.advancement.Advancement;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Grants fugu coins + optional gacha tickets for vanilla advancements. */
public final class AchievementRewardService {
    private static final AccountId SOURCE = new AccountId("system:source");
    private static final int BACKFILL_BATCH = 8;
    private static final int MAX_CACHED_PLAYERS = 4096;

    private final JavaPlugin plugin;
    private final CurrencyService currency;
    private final RewardGrantService grants;
    private final ControlContext controlContext;
    private final CurrencyId currencyId;
    private final int currencyScale;
    private final AchievementRewardConfig config;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, Set<String>> grantedKeysCache = new ConcurrentHashMap<>();

    public AchievementRewardService(
            JavaPlugin plugin,
            CurrencyService currency,
            RewardGrantService grants,
            ControlContext controlContext,
            CurrencyId currencyId,
            int currencyScale,
            AchievementRewardConfig config,
            Logger logger) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.currency = Objects.requireNonNull(currency, "currency");
        this.grants = Objects.requireNonNull(grants, "grants");
        this.controlContext = Objects.requireNonNull(controlContext, "controlContext");
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        this.currencyScale = currencyScale;
        this.config = Objects.requireNonNull(config, "config");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    AchievementRewardService(
            CurrencyService currency,
            RewardGrantService grants,
            ControlContext controlContext,
            CurrencyId currencyId,
            int currencyScale,
            AchievementRewardConfig config,
            Logger logger) {
        this.plugin = null;
        this.currency = Objects.requireNonNull(currency, "currency");
        this.grants = Objects.requireNonNull(grants, "grants");
        this.controlContext = Objects.requireNonNull(controlContext, "controlContext");
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        this.currencyScale = currencyScale;
        this.config = Objects.requireNonNull(config, "config");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public AchievementRewardConfig config() {
        return config;
    }

    static boolean isEligibleGameMode(GameMode mode) {
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    private static boolean tracks(Player player) {
        return player != null && isEligibleGameMode(player.getGameMode());
    }

    /** Called when a player completes any advancement. */
    public GrantResult onAdvancementDone(Player player, String advancementKey) {
        if (!tracks(player)) {
            return GrantResult.skipped(advancementKey);
        }
        return config.rewardFor(advancementKey)
                .map(spec -> grant(player, advancementKey, spec, true))
                .orElseGet(() -> GrantResult.skipped(advancementKey));
    }

    /** Backfill already-completed vanilla advancements without stalling join. */
    public void syncCompletedRewards(Player player) {
        if (!tracks(player)) {
            return;
        }
        List<String> keys = listCompletedRewardKeys(player);
        if (keys.isEmpty()) {
            return;
        }
        drainBackfill(player, keys, 0, 0, 0L, 0, null, null);
    }

    void syncCompletedRewards(Player player, List<String> completedKeys) {
        if (!tracks(player) || completedKeys == null || completedKeys.isEmpty()) {
            return;
        }
        Set<String> known = grantedKeysCache.get(player.getUniqueId());
        List<String> uncached = new ArrayList<>();
        for (String key : completedKeys) {
            if (config.rewardFor(key).isEmpty()) {
                continue;
            }
            if (known != null && known.contains(AchievementRewardConfig.normalizeKey(key))) {
                continue;
            }
            uncached.add(key);
        }
        if (uncached.isEmpty()) {
            return;
        }
        drainBackfill(player, uncached, 0, 0, 0L, 0, null, null);
    }

    public List<Entry> snapshot(Player player) {
        return snapshot(player, null);
    }

    public List<Entry> snapshot(Player player, String categoryFilter) {
        String filter =
                categoryFilter == null || categoryFilter.isBlank()
                        ? null
                        : categoryFilter.trim().toLowerCase(Locale.ROOT);
        List<Entry> entries = new ArrayList<>();
        Iterator<Advancement> it = Bukkit.advancementIterator();
        while (it.hasNext()) {
            Advancement advancement = it.next();
            String key = advancement.getKey().toString();
            if (filter != null && !filter.equals(AchievementRewardConfig.categoryOf(key))) {
                continue;
            }
            Optional<AchievementRewardConfig.RewardSpec> spec = config.rewardFor(key);
            if (spec.isEmpty()) {
                continue;
            }
            AchievementRewardConfig.RewardSpec reward = spec.get();
            entries.add(
                    new Entry(
                            key,
                            AchievementRewardConfig.categoryOf(key),
                            reward.coinMinor(),
                            reward.ticketRarity(),
                            reward.ticketCount(),
                            player.getAdvancementProgress(advancement).isDone()));
        }
        entries.sort((a, b) -> a.advancementKey().compareTo(b.advancementKey()));
        return entries;
    }

    private void drainBackfill(
            Player player,
            List<String> keys,
            int index,
            int granted,
            long totalMinor,
            int totalTickets,
            String lastGrantedKey,
            AchievementRewardConfig.RewardSpec lastSpec) {
        if (player == null || !player.isOnline() || !tracks(player)) {
            return;
        }
        UUID uuid = player.getUniqueId();
        int next = index;
        int grantedAcc = granted;
        long minorAcc = totalMinor;
        int ticketAcc = totalTickets;
        String lastKey = lastGrantedKey;
        AchievementRewardConfig.RewardSpec last = lastSpec;
        int n = 0;
        while (next < keys.size() && n < BACKFILL_BATCH) {
            String key = keys.get(next);
            next++;
            n++;
            Optional<AchievementRewardConfig.RewardSpec> spec = config.rewardFor(key);
            if (spec.isEmpty()) {
                continue;
            }
            GrantResult result = grant(player, key, spec.get(), false);
            if (result.granted() && !result.replay()) {
                grantedAcc++;
                minorAcc += result.coinMinor();
                ticketAcc += result.ticketCount();
                lastKey = key;
                last =
                        new AchievementRewardConfig.RewardSpec(
                                result.coinMinor(),
                                result.ticketCount() > 0 ? spec.get().ticketRarity() : null,
                                result.ticketCount());
            }
        }
        if (next < keys.size() && plugin != null) {
            int grantedNext = grantedAcc;
            long minorNext = minorAcc;
            int ticketNext = ticketAcc;
            String lastKeyNext = lastKey;
            AchievementRewardConfig.RewardSpec lastNext = last;
            int indexNext = next;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () ->
                                    drainBackfill(
                                            Bukkit.getPlayer(uuid),
                                            keys,
                                            indexNext,
                                            grantedNext,
                                            minorNext,
                                            ticketNext,
                                            lastKeyNext,
                                            lastNext),
                            1L);
            return;
        }
        notifyBackfill(player, grantedAcc, minorAcc, ticketAcc, lastKey, last);
    }

    private void notifyBackfill(
            Player player,
            int granted,
            long totalMinor,
            int totalTickets,
            String lastGrantedKey,
            AchievementRewardConfig.RewardSpec lastSpec) {
        if (granted == 1 && lastGrantedKey != null && lastSpec != null) {
            notifyPlayer(player, lastGrantedKey, lastSpec);
        } else if (granted > 1) {
            StringBuilder msg = new StringBuilder("§6[実績] §7過去の達成分");
            boolean hasPrev = false;
            if (totalMinor > 0L) {
                msg.append(" §e+").append(formatCoin(totalMinor)).append(" ふぐコイン");
                hasPrev = true;
            }
            if (totalTickets > 0) {
                if (hasPrev) {
                    msg.append(" §7+");
                }
                msg.append(" ガチャ券 ").append(totalTickets).append("枚");
            }
            msg.append(" §7(").append(granted).append("件)");
            player.sendMessage(msg.toString());
        }
    }

    private List<String> listCompletedRewardKeys(Player player) {
        Set<String> known = grantedKeysCache.get(player.getUniqueId());
        List<String> keys = new ArrayList<>();
        Iterator<Advancement> it = Bukkit.advancementIterator();
        while (it.hasNext()) {
            Advancement advancement = it.next();
            String key = advancement.getKey().toString();
            if (config.rewardFor(key).isEmpty()) {
                continue;
            }
            if (known != null && known.contains(AchievementRewardConfig.normalizeKey(key))) {
                continue;
            }
            if (player.getAdvancementProgress(advancement).isDone()) {
                keys.add(key);
            }
        }
        return keys;
    }

    private boolean isCachedGranted(UUID uuid, String normalizedKey) {
        Set<String> known = grantedKeysCache.get(uuid);
        return known != null && known.contains(normalizedKey);
    }

    private void markGranted(UUID uuid, String normalizedKey) {
        if (!grantedKeysCache.containsKey(uuid) && grantedKeysCache.size() >= MAX_CACHED_PLAYERS) {
            grantedKeysCache.clear();
        }
        grantedKeysCache.computeIfAbsent(uuid, k -> ConcurrentHashMap.newKeySet()).add(normalizedKey);
    }

    private GrantResult grant(
            Player player,
            String advancementKey,
            AchievementRewardConfig.RewardSpec spec,
            boolean notify) {
        String normalizedKey = AchievementRewardConfig.normalizeKey(advancementKey);
        if (isCachedGranted(player.getUniqueId(), normalizedKey)) {
            return GrantResult.ok(advancementKey, 0L, 0, true);
        }
        PlayerId playerId = new PlayerId(player.getUniqueId().toString());
        String idemBase =
                AchievementRewardConfig.idempotencyKey(playerId.value(), advancementKey);
        String reason =
                "achievement_"
                        + normalizedKey
                                .replace(':', '_')
                                .replace('/', '_');

        boolean coinReplay = false;
        if (spec.coinMinor() > 0L) {
            CurrencyService.PostingResult coin =
                    currency.postSourceReward(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idemBase),
                                    playerId,
                                    SOURCE,
                                    Money.ofMinor(currencyId, spec.coinMinor()),
                                    controlContext,
                                    reason));
            if (coin.errorCode() == FuguErrorCode.IDEMPOTENCY_CONFLICT) {
                // Reward config changed after player already claimed coin; treat as already granted.
                coinReplay = true;
            } else if (coin.errorCode() != FuguErrorCode.OK) {
                logger.warning(
                        "achievement coin failed player="
                                + player.getName()
                                + " advancement="
                                + advancementKey
                                + " code="
                                + coin.errorCode());
                return GrantResult.failed(advancementKey, spec, coin.errorCode());
            } else {
                coinReplay = coin.replay();
            }
        }

        boolean ticketReplay = false;
        if (spec.hasTicket()) {
            RewardDefinition ticketDef =
                    new RewardDefinition(
                            "achievement_ticket_"
                                    + spec.ticketRarity().name().toLowerCase(Locale.ROOT)
                                    + "_"
                                    + normalizedKey
                                            .replace(':', '_')
                                            .replace('/', '_'),
                            1,
                            currencyId.value(),
                            0L,
                            "item",
                            spec.ticketRarity().entitlementPayloadJson(spec.ticketCount()));
            OperationService.OperationResult ticket =
                    grants.grant(
                            new IdempotencyKey(
                                    AchievementRewardConfig.ticketIdempotencyKey(
                                            playerId.value(), advancementKey)),
                            playerId,
                            ticketDef,
                            controlContext);
            if (ticket.errorCode() == FuguErrorCode.IDEMPOTENCY_CONFLICT) {
                // Ticket config changed after player already claimed ticket; treat as already granted.
                ticketReplay = true;
            } else if (!ticket.errorCode().isOk()) {
                logger.warning(
                        "achievement ticket failed player="
                                + player.getName()
                                + " advancement="
                                + advancementKey
                                + " code="
                                + ticket.errorCode());
                return GrantResult.failed(advancementKey, spec, ticket.errorCode());
            } else {
                ticketReplay = ticket.replay();
            }
        }

        markGranted(player.getUniqueId(), normalizedKey);
        long effectiveCoinMinor = coinReplay ? 0L : spec.coinMinor();
        int effectiveTicketCount = ticketReplay ? 0 : (spec.hasTicket() ? spec.ticketCount() : 0);
        boolean allReplay = effectiveCoinMinor <= 0L && effectiveTicketCount <= 0;
        if (!allReplay && notify) {
            AchievementRewardConfig.RewardSpec effectiveSpec =
                    new AchievementRewardConfig.RewardSpec(
                            effectiveCoinMinor,
                            effectiveTicketCount > 0 ? spec.ticketRarity() : null,
                            effectiveTicketCount);
            notifyPlayer(player, advancementKey, effectiveSpec);
        }
        String logMsg =
                "achievement reward ok player="
                        + player.getName()
                        + " advancement="
                        + advancementKey
                        + " minor="
                        + effectiveCoinMinor
                        + " ticket="
                        + (effectiveTicketCount > 0
                                ? spec.ticketRarity().name() + "x" + effectiveTicketCount
                                : "none")
                        + " replay="
                        + allReplay;
        if (allReplay) {
            logger.fine(logMsg);
        } else {
            logger.info(logMsg);
        }
        return GrantResult.ok(advancementKey, effectiveCoinMinor, effectiveTicketCount, allReplay);
    }

    private void notifyPlayer(
            Player player, String advancementKey, AchievementRewardConfig.RewardSpec spec) {
        if (!spec.hasAnyReward()) {
            return;
        }
        String label = displayName(advancementKey);
        StringBuilder msg =
                new StringBuilder("§6[実績] §f")
                        .append(label)
                        .append(" §7を達成！");
        boolean hasPrev = false;
        if (spec.coinMinor() > 0L) {
            msg.append(" §e+").append(formatCoin(spec.coinMinor())).append(" ふぐコイン");
            hasPrev = true;
        }
        if (spec.hasTicket()) {
            if (hasPrev) {
                msg.append(" §7+");
            }
            msg.append(" ")
                    .append(spec.ticketRarity().rarityLabel())
                    .append("ガチャ券×")
                    .append(spec.ticketCount())
                    .append(" §8(/fugu mailbox で受取)");
        }
        player.sendMessage(msg.toString());
    }

    private String formatCoin(long coinMinor) {
        BigDecimal major = VaultAmountConverter.toMajorExact(coinMinor, currencyScale);
        return major.stripTrailingZeros().toPlainString();
    }

    static String displayName(String advancementKey) {
        int slash = advancementKey.lastIndexOf('/');
        String tail = slash >= 0 ? advancementKey.substring(slash + 1) : advancementKey;
        return tail.replace('_', ' ');
    }

    public static String categoryLabel(String category) {
        return switch (category) {
            case "story" -> "ストーリー";
            case "adventure" -> "冒険";
            case "nether" -> "ネザー";
            case "end" -> "エンド";
            case "husbandry" -> "農業";
            case "guide" -> "冒険ガイド";
            default -> category;
        };
    }

    public record Entry(
            String advancementKey,
            String category,
            long coinMinor,
            GachaTicketRarity ticketRarity,
            int ticketCount,
            boolean completed) {
        public boolean hasTicket() {
            return ticketRarity != null && ticketCount > 0;
        }
    }

    public record GrantResult(
            String advancementKey,
            long coinMinor,
            int ticketCount,
            boolean granted,
            boolean replay,
            FuguErrorCode errorCode) {
        static GrantResult skipped(String key) {
            return new GrantResult(key, 0L, 0, false, false, null);
        }

        static GrantResult ok(
                String key, long effectiveCoinMinor, int effectiveTicketCount, boolean replay) {
            return new GrantResult(
                    key,
                    effectiveCoinMinor,
                    effectiveTicketCount,
                    true,
                    replay,
                    FuguErrorCode.OK);
        }

        static GrantResult failed(
                String key, AchievementRewardConfig.RewardSpec spec, FuguErrorCode code) {
            return new GrantResult(
                    key,
                    spec.coinMinor(),
                    spec.hasTicket() ? spec.ticketCount() : 0,
                    false,
                    false,
                    code);
        }
    }
}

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
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.advancement.Advancement;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Grants fugu coins + optional gacha tickets for vanilla advancements. */
public final class AchievementRewardService {
    private static final AccountId SOURCE = new AccountId("system:source");
    private static final int BACKFILL_BATCH = 8;

    private final Plugin plugin;
    private final CurrencyService currency;
    private final RewardGrantService grants;
    private final ControlContext controlContext;
    private final CurrencyId currencyId;
    private final int currencyScale;
    private final AchievementRewardConfig config;
    private final Logger logger;

    public AchievementRewardService(
            JavaPlugin plugin,
            CurrencyService currency,
            RewardGrantService grants,
            ControlContext controlContext,
            CurrencyId currencyId,
            int currencyScale,
            AchievementRewardConfig config,
            Logger logger) {
        this(
                (Plugin) plugin,
                currency,
                grants,
                controlContext,
                currencyId,
                currencyScale,
                config,
                logger);
    }

    /** Test seam: any {@link Plugin} is enough (only the scheduler is used). */
    AchievementRewardService(
            Plugin plugin,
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

    public AchievementRewardConfig config() {
        return config;
    }

    /** B-133: achievement rewards are paid only in SURVIVAL / ADVENTURE. */
    public static boolean isEligibleGameMode(GameMode mode) {
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    /** B-133: shared skip predicate for both the join backfill and the live advancement hook. */
    static boolean shouldSkipPayout(Player player) {
        return player == null || !isEligibleGameMode(player.getGameMode());
    }

    /** Called when a player completes any advancement. */
    public GrantResult onAdvancementDone(Player player, String advancementKey) {
        if (shouldSkipPayout(player)) {
            return GrantResult.skipped(advancementKey);
        }
        return config.rewardFor(advancementKey)
                .map(spec -> grant(player, advancementKey, spec, true))
                .orElseGet(() -> GrantResult.skipped(advancementKey));
    }

    /** Backfill already-completed vanilla advancements without stalling join. */
    public void syncCompletedRewards(Player player) {
        if (shouldSkipPayout(player)) {
            return;
        }
        List<String> keys = listCompletedRewardKeys(player);
        if (keys.isEmpty()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        drainBackfill(uuid, keys, 0, 0, 0L, 0, null, null);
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
            UUID uuid,
            List<String> keys,
            int index,
            int granted,
            long totalMinor,
            int totalTickets,
            String lastGrantedKey,
            AchievementRewardConfig.RewardSpec lastSpec) {
        Player player = Bukkit.getPlayer(uuid);
        if (player == null || !player.isOnline()) {
            return;
        }
        // B-133 P2-01: re-check per batch; the player may have switched to CREATIVE/SPECTATOR.
        if (shouldSkipPayout(player)) {
            return;
        }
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
                last = spec.get();
            }
        }
        if (next < keys.size()) {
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
                                            uuid,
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
            StringBuilder msg =
                    new StringBuilder("§6[実績] §7過去の達成分 §e+")
                            .append(formatCoin(totalMinor))
                            .append(" ふぐコイン");
            if (totalTickets > 0) {
                msg.append(" §7+ ガチャ券 ").append(totalTickets).append("枚");
            }
            msg.append(" §7(").append(granted).append("件)");
            player.sendMessage(msg.toString());
        }
    }

    private List<String> listCompletedRewardKeys(Player player) {
        List<String> keys = new ArrayList<>();
        Iterator<Advancement> it = Bukkit.advancementIterator();
        while (it.hasNext()) {
            Advancement advancement = it.next();
            String key = advancement.getKey().toString();
            if (config.rewardFor(key).isEmpty()) {
                continue;
            }
            if (player.getAdvancementProgress(advancement).isDone()) {
                keys.add(key);
            }
        }
        return keys;
    }

    private GrantResult grant(
            Player player,
            String advancementKey,
            AchievementRewardConfig.RewardSpec spec,
            boolean notify) {
        // B-133 P2-01 final barrier: never pay while the player is outside SURVIVAL/ADVENTURE.
        if (shouldSkipPayout(player)) {
            return GrantResult.skipped(advancementKey);
        }
        PlayerId playerId = new PlayerId(player.getUniqueId().toString());
        String idemBase =
                AchievementRewardConfig.idempotencyKey(playerId.value(), advancementKey);
        String reason =
                "achievement_"
                        + AchievementRewardConfig.normalizeKey(advancementKey)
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
            if (coin.errorCode() != FuguErrorCode.OK) {
                logger.warning(
                        "achievement coin failed player="
                                + player.getName()
                                + " advancement="
                                + advancementKey
                                + " code="
                                + coin.errorCode());
                return GrantResult.failed(advancementKey, spec, coin.errorCode());
            }
            coinReplay = coin.replay();
        }

        boolean ticketReplay = false;
        if (spec.hasTicket()) {
            RewardDefinition ticketDef =
                    new RewardDefinition(
                            "achievement_ticket_"
                                    + spec.ticketRarity().name().toLowerCase(Locale.ROOT)
                                    + "_"
                                    + AchievementRewardConfig.normalizeKey(advancementKey)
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
            if (!ticket.errorCode().isOk()) {
                logger.warning(
                        "achievement ticket failed player="
                                + player.getName()
                                + " advancement="
                                + advancementKey
                                + " code="
                                + ticket.errorCode());
                return GrantResult.failed(advancementKey, spec, ticket.errorCode());
            }
            ticketReplay = ticket.replay();
        }

        boolean allReplay =
                (spec.coinMinor() <= 0L || coinReplay) && (!spec.hasTicket() || ticketReplay);
        if (!allReplay && notify) {
            notifyPlayer(player, advancementKey, spec);
        }
        logger.info(
                "achievement reward ok player="
                        + player.getName()
                        + " advancement="
                        + advancementKey
                        + " minor="
                        + spec.coinMinor()
                        + " ticket="
                        + (spec.hasTicket()
                                ? spec.ticketRarity().name() + "x" + spec.ticketCount()
                                : "none")
                        + " replay="
                        + allReplay);
        return GrantResult.ok(advancementKey, spec, allReplay);
    }

    private void notifyPlayer(
            Player player, String advancementKey, AchievementRewardConfig.RewardSpec spec) {
        String label = displayName(advancementKey);
        StringBuilder msg =
                new StringBuilder("§6[実績] §f")
                        .append(label)
                        .append(" §7を達成！ §e+")
                        .append(formatCoin(spec.coinMinor()))
                        .append(" ふぐコイン");
        if (spec.hasTicket()) {
            msg.append(" §7+ ")
                    .append(spec.ticketRarity().rarityLabel())
                    .append("ガチャ券×")
                    .append(spec.ticketCount());
            msg.append(" §8(/fugu mailbox で受取)");
        }
        player.sendMessage(msg.toString());
    }

    private String formatCoin(long coinMinor) {
        BigDecimal major = VaultAmountConverter.toMajorExact(coinMinor, currencyScale);
        return major.stripTrailingZeros().toPlainString();
    }

    public static String displayName(String advancementKey) {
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
                String key, AchievementRewardConfig.RewardSpec spec, boolean replay) {
            return new GrantResult(
                    key,
                    spec.coinMinor(),
                    spec.hasTicket() ? spec.ticketCount() : 0,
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

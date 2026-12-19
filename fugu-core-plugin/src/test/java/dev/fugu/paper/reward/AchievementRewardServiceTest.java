package dev.fugu.paper.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.FuguCore;
import dev.fugu.paper.ticket.GachaTicketRarity;
import dev.fugu.rewards.RewardGrantService;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class AchievementRewardServiceTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final UUID PLAYER_UUID =
            UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");
    private static final PlayerId PLAYER_ID = new PlayerId(PLAYER_UUID.toString());

    @Test
    void creativeAndSpectatorDoNotReceiveRewards() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            AchievementRewardConfig config =
                    new AchievementRewardConfig(
                            Map.of(
                                    "minecraft:story/mine_stone",
                                    new AchievementRewardConfig.RewardSpec(50_000L, null, 0)));
            AchievementRewardService service =
                    new AchievementRewardService(
                            core.currency(),
                            new RewardGrantService(core.operations()),
                            ctx,
                            COIN,
                            2,
                            config,
                            Logger.getLogger("test-achv-gm"));

            Player creative = fakePlayer(PLAYER_UUID, GameMode.CREATIVE);
            Player spectator = fakePlayer(PLAYER_UUID, GameMode.SPECTATOR);
            Player adventure = fakePlayer(PLAYER_UUID, GameMode.ADVENTURE);

            assertFalse(service.onAdvancementDone(creative, "minecraft:story/mine_stone").granted());
            service.syncCompletedRewards(spectator, List.of("minecraft:story/mine_stone"));
            assertEquals(0L, balanceOf(core, ctx));

            assertTrue(service.onAdvancementDone(adventure, "minecraft:story/mine_stone").granted());
            assertEquals(50_000L, balanceOf(core, ctx));
        }
    }

    @Test
    void idempotencyConflictTreatedAsGrantedWithoutWarningSpamAndContinues() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            Logger logger = Logger.getLogger("test-achv-conflict-" + System.nanoTime());
            logger.setUseParentHandlers(false);
            List<LogRecord> warnings = new ArrayList<>();
            logger.addHandler(
                    new Handler() {
                        @Override
                        public void publish(LogRecord record) {
                            if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                                warnings.add(record);
                            }
                        }

                        @Override
                        public void flush() {}

                        @Override
                        public void close() {}
                    });

            AchievementRewardConfig initialConfig =
                    new AchievementRewardConfig(
                            Map.of(
                                    "minecraft:story/mine_stone",
                                    new AchievementRewardConfig.RewardSpec(10_000L, null, 0)));
            AchievementRewardService initialService =
                    new AchievementRewardService(
                            core.currency(),
                            new RewardGrantService(core.operations()),
                            ctx,
                            COIN,
                            2,
                            initialConfig,
                            logger);
            Player survival = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL);
            assertTrue(initialService.onAdvancementDone(survival, "minecraft:story/mine_stone").granted());

            // Config changes coin amount and adds a ticket + another advancement.
            AchievementRewardConfig updatedConfig =
                    new AchievementRewardConfig(
                            Map.of(
                                    "minecraft:story/mine_stone",
                                    new AchievementRewardConfig.RewardSpec(
                                            20_000L, GachaTicketRarity.COMMON, 1),
                                    "minecraft:story/smelt_iron",
                                    new AchievementRewardConfig.RewardSpec(30_000L, null, 0)));
            AchievementRewardService updatedService =
                    new AchievementRewardService(
                            core.currency(),
                            new RewardGrantService(core.operations()),
                            ctx,
                            COIN,
                            2,
                            updatedConfig,
                            logger);

            updatedService.syncCompletedRewards(
                    survival,
                    List.of("minecraft:story/mine_stone", "minecraft:story/smelt_iron"));

            assertTrue(warnings.isEmpty());
            // 10_000 from initial mine_stone + 30_000 from smelt_iron
            assertEquals(40_000L, balanceOf(core, ctx));
            List<EntitlementService.MailboxEntry> mail =
                    core.entitlements()
                            .listMailbox(new EntitlementService.MailboxRequest(PLAYER_ID, ctx))
                            .entries();
            assertEquals(1, mail.size());
            assertTrue(mail.get(0).payloadJson().contains(GachaTicketRarity.COMMON.itemId()));
        }
    }

    @Test
    void repeatBackfillSkipsCachedKeysWithoutCallingCurrencyService() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            AtomicInteger postCalls = new AtomicInteger(0);
            CurrencyService countingCurrency =
                    new CurrencyService() {
                        @Override
                        public BalanceResult getBalance(BalanceRequest request) {
                            return core.currency().getBalance(request);
                        }

                        @Override
                        public PostingResult postSourceReward(PostingRequest request) {
                            postCalls.incrementAndGet();
                            return core.currency().postSourceReward(request);
                        }
                    };
            AchievementRewardConfig config =
                    new AchievementRewardConfig(
                            Map.of(
                                    "minecraft:story/mine_stone",
                                    new AchievementRewardConfig.RewardSpec(10_000L, null, 0)));
            AchievementRewardService service =
                    new AchievementRewardService(
                            countingCurrency,
                            new RewardGrantService(core.operations()),
                            ctx,
                            COIN,
                            2,
                            config,
                            Logger.getLogger("test-achv-cache"));

            Player survival = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL);
            service.syncCompletedRewards(survival, List.of("minecraft:story/mine_stone"));
            service.syncCompletedRewards(survival, List.of("minecraft:story/mine_stone"));
            assertEquals(1, postCalls.get());
        }
    }

    @Test
    void partialReplayNotificationOmitsAlreadyGrantedCoinAmount() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            AchievementRewardConfig initialConfig =
                    new AchievementRewardConfig(
                            Map.of(
                                    "minecraft:story/mine_stone",
                                    new AchievementRewardConfig.RewardSpec(10_000L, null, 0)));
            AchievementRewardService initialService =
                    new AchievementRewardService(
                            core.currency(),
                            new RewardGrantService(core.operations()),
                            ctx,
                            COIN,
                            2,
                            initialConfig,
                            Logger.getLogger("test-achv-notify-1"));
            List<String> messages = new ArrayList<>();
            Player survival = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL, messages);
            assertTrue(initialService.onAdvancementDone(survival, "minecraft:story/mine_stone").granted());
            messages.clear();

            // Config adds a ticket while coin is already granted (IDEMPOTENCY_CONFLICT -> coinReplay).
            AchievementRewardConfig updatedConfig =
                    new AchievementRewardConfig(
                            Map.of(
                                    "minecraft:story/mine_stone",
                                    new AchievementRewardConfig.RewardSpec(
                                            20_000L, GachaTicketRarity.COMMON, 1)));
            AchievementRewardService updatedService =
                    new AchievementRewardService(
                            core.currency(),
                            new RewardGrantService(core.operations()),
                            ctx,
                            COIN,
                            2,
                            updatedConfig,
                            Logger.getLogger("test-achv-notify-2"));
            AchievementRewardService.GrantResult res =
                    updatedService.onAdvancementDone(survival, "minecraft:story/mine_stone");
            assertTrue(res.granted());
            assertFalse(res.replay());
            assertEquals(0L, res.coinMinor());
            assertEquals(1, res.ticketCount());
            assertEquals(1, messages.size());
            assertFalse(messages.get(0).contains("ふぐコイン"));
            assertFalse(messages.get(0).contains("+0"));
            assertTrue(messages.get(0).contains("ガチャ券×1"));
        }
    }

    @Test
    void categoryLabelIncludesAdventureGuideAndKeepsExistingLabels() {
        assertEquals("ストーリー", AchievementRewardService.categoryLabel("story"));
        assertEquals("冒険", AchievementRewardService.categoryLabel("adventure"));
        assertEquals("ネザー", AchievementRewardService.categoryLabel("nether"));
        assertEquals("エンド", AchievementRewardService.categoryLabel("end"));
        assertEquals("農業", AchievementRewardService.categoryLabel("husbandry"));
        assertEquals("冒険ガイド", AchievementRewardService.categoryLabel("guide"));
        assertEquals("unknown", AchievementRewardService.categoryLabel("unknown"));
    }

    private static long balanceOf(FuguCore core, ControlContext ctx) {
        return core.currency()
                .getBalance(new CurrencyService.BalanceRequest(PLAYER_ID, COIN, ctx))
                .balance()
                .orElseThrow()
                .amountMinor();
    }

    private static Player fakePlayer(UUID uuid, GameMode mode) {
        return fakePlayer(uuid, mode, null);
    }

    private static Player fakePlayer(UUID uuid, GameMode mode, List<String> messages) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            if ("sendMessage".equals(method.getName())
                                    && messages != null
                                    && args != null
                                    && args.length >= 1
                                    && args[0] instanceof String text) {
                                messages.add(text);
                                return null;
                            }
                            return switch (method.getName()) {
                                case "getUniqueId" -> uuid;
                                case "getGameMode" -> mode;
                                case "getName" -> "Tester";
                                case "isOnline" -> true;
                                case "equals" -> proxy == args[0];
                                case "hashCode" -> System.identityHashCode(proxy);
                                default -> null;
                            };
                        });
    }

    private static ControlContext activate(FuguCore core) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane()
                        .adoptContract(
                                new ControlPlaneService.AdoptRequest(
                                        new DeploymentId("deploy-achv-test"), 1L, true));
        assertTrue(adopted.errorCode().isOk());
        return adopted.adoptedContext();
    }
}

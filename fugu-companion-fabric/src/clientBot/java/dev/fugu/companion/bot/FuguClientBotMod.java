package dev.fugu.companion.bot;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Entrypoint for the isolated clientBot test-runner mod. */
public final class FuguClientBotMod implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");

    @Override
    public void onInitializeClient() {
        String scenario = System.getProperty("fugu.bot.scenario", "").trim();
        if (scenario.isEmpty()) {
            return;
        }
        FrameCaptureRecorder.registerIfRequested();
        String envOut = System.getenv("FUGU_BOT_OUT");
        String outDir = (envOut != null && !envOut.trim().isEmpty())
                ? envOut.trim()
                : System.getProperty("fugu.bot.out", "").trim();
        String host = System.getProperty("fugu.bot.host", "127.0.0.1").trim();
        String port = System.getProperty("fugu.bot.port", "1123").trim();
        String user = System.getProperty("fugu.bot.user", "fugubot1").trim();
        LOG.info(
                "Starting clientBot scenario={} out={} target={}:{} user={}",
                scenario,
                outDir,
                host,
                port,
                user);
        if ("tab-overhaul-ui".equals(scenario)) {
            TabOverhaulUiBotScenario runner =
                    new TabOverhaulUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("b188-ui".equals(scenario)) {
            B188UiBotScenario runner =
                    new B188UiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("b202-forge-ui".equals(scenario)) {
            B202ForgeUiBotScenario runner =
                    new B202ForgeUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("ashvald-boss".equals(scenario)) {
            AshvaldBossBotScenario runner =
                    new AshvaldBossBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("boss-wave-b".equals(scenario)) {
            BossWaveBBotScenario runner =
                    new BossWaveBBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("boss-models".equals(scenario)) {
            BossModelsShowcaseBotScenario runner =
                    new BossModelsShowcaseBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("chat-voice-ui".equals(scenario)) {
            // Respect a launch -Dfugu.voice.testSource value if one was passed.
            if (System.getProperty("fugu.voice.testSource") == null) {
                System.setProperty("fugu.voice.testSource", "tone");
            }
            ChatVoiceUiBotScenario runner = new ChatVoiceUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("chat-buttons-ui".equals(scenario)) {
            ChatButtonsUiBotScenario runner =
                    new ChatButtonsUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("chat-input-ui".equals(scenario)) {
            ChatInputUiBotScenario runner =
                    new ChatInputUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("discord-emoji".equals(scenario)) {
            DiscordEmojiBotScenario runner =
                    new DiscordEmojiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("pet-ui".equals(scenario)) {
            PetUiBotScenario runner = new PetUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("cooking-ui".equals(scenario)) {
            CookingUiBotScenario runner = new CookingUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("fishing-ui".equals(scenario)) {
            FishingUiBotScenario runner = new FishingUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("minion-overhaul-ui".equals(scenario)) {
            MinionOverhaulUiBotScenario runner =
                    new MinionOverhaulUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("minion-overhaul-enabled-ui".equals(scenario)) {
            MinionOverhaulEnabledUiBotScenario runner =
                    new MinionOverhaulEnabledUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("minion-overhaul-native-stop".equals(scenario)) {
            MinionOverhaulNativeStopBotScenario runner =
                    new MinionOverhaulNativeStopBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("pet-backpacks".equals(scenario)) {
            PetBackpacksBotScenario runner =
                    new PetBackpacksBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("jukebox-v2".equals(scenario)) {
            JukeboxV2BotScenario runner = new JukeboxV2BotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("koma-battle-ui".equals(scenario)) {
            KomaBattleUiBotScenario runner =
                    new KomaBattleUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("lounge-cards-ui".equals(scenario)) {
            LoungeCardsUiBotScenario runner =
                    new LoungeCardsUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("lounge-roulette-ui".equals(scenario)) {
            LoungeRouletteUiBotScenario runner =
                    new LoungeRouletteUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("lounge-b228a-ui".equals(scenario)) {
            LoungeB228aUiBotScenario runner =
                    new LoungeB228aUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("lounge-lifegame-ui".equals(scenario)) {
            LoungeLifeGameUiBotScenario runner =
                    new LoungeLifeGameUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("lounge-lifegame-peer".equals(scenario)) {
            LoungeLifeGamePeerBotScenario runner =
                    new LoungeLifeGamePeerBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("b245c-life-ui".equals(scenario)) {
            LifeUiBotScenario runner = new LifeUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("life-mastery".equals(scenario)) {
            LifeMasteryBotScenario runner = new LifeMasteryBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("b245b-slice1-ui".equals(scenario)) {
            LifeSlice1UiBotScenario runner = new LifeSlice1UiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("b245c-life-peer".equals(scenario)) {
            LifePeerBotScenario runner = new LifePeerBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("navigation-wave-d".equals(scenario)) {
            NavigationWaveDBotScenario runner =
                    new NavigationWaveDBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("navigation-wave-d-peer".equals(scenario)) {
            NavigationWaveDPeerBotScenario runner =
                    new NavigationWaveDPeerBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("navigation-wave-b".equals(scenario)) {
            NavigationWaveBBotScenario runner =
                    new NavigationWaveBBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("navigation-wave-b-peer".equals(scenario)) {
            NavigationWaveBPeerBotScenario runner =
                    new NavigationWaveBPeerBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("jukebox-menu".equals(scenario)) {
            JukeboxMenuBotScenario runner = new JukeboxMenuBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("jukebox-hud-customizer".equals(scenario)) {
            JukeboxHudCustomizerBotScenario runner =
                    new JukeboxHudCustomizerBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("jukebox-sub-import".equals(scenario)) {
            JukeboxSubImportBotScenario runner =
                    new JukeboxSubImportBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("jukebox-discover".equals(scenario)) {
            JukeboxDiscoverBotScenario runner =
                    new JukeboxDiscoverBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("casino-reborn".equals(scenario)) {
            CasinoUiBotScenario runner = new CasinoUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("workbench-panel".equals(scenario)) {
            WorkbenchPanelBotScenario runner =
                    new WorkbenchPanelBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("alchemy-ui".equals(scenario)) {
            AlchemyUiBotScenario runner =
                    new AlchemyUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("auction-gacha-ui".equals(scenario)) {
            AuctionGachaUiBotScenario runner =
                    new AuctionGachaUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("jukebox-host".equals(scenario)) {
            JukeboxHostBotScenario runner = new JukeboxHostBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("market-ui".equals(scenario)) {
            MarketUiBotScenario runner = new MarketUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("raid-menu-ui".equals(scenario)) {
            RaidMenuUiBotScenario runner = new RaidMenuUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("raid-reborn".equals(scenario)) {
            RaidRebornBotScenario runner = new RaidRebornBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("shop-ui-v2".equals(scenario)) {
            ShopUiV2BotScenario runner = new ShopUiV2BotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("economy-shop".equals(scenario)) {
            EconomyShopBotScenario runner = new EconomyShopBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("combat-p6".equals(scenario)) {
            CombatP6BotScenario runner = new CombatP6BotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("combat-p5".equals(scenario)) {
            CombatP5BotScenario runner = new CombatP5BotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("combat-p4".equals(scenario)) {
            CombatP4BotScenario runner = new CombatP4BotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("combat-p3".equals(scenario)) {
            CombatP3BotScenario runner = new CombatP3BotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("b272-actionbar".equals(scenario)) {
            ActionBarArbiterBotScenario runner =
                    new ActionBarArbiterBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("b243a-qol-showcase".equals(scenario)) {
            B243aQolShowcaseBotScenario runner =
                    new B243aQolShowcaseBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("chat-ai-ui".equals(scenario)) {
            ChatAiUiBotScenario runner = new ChatAiUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("combat-b241".equals(scenario)) {
            CombatB241BotScenario runner =
                    new CombatB241BotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("b238-trader-ui".equals(scenario)) {
            Trader3dCatalogUiBotScenario runner =
                    new Trader3dCatalogUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("gacha-held-ticket-reveal".equals(scenario)) {
            GachaHeldTicketRevealBotScenario runner =
                    new GachaHeldTicketRevealBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("b234b-tv-showcase".equals(scenario)) {
            TvShowcaseBotScenario runner =
                    new TvShowcaseBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("tv-playback".equals(scenario)) {
            TvPlaybackBotScenario runner =
                    new TvPlaybackBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("fugu-map-ui".equals(scenario)) {
            MapUiBotScenario runner = new MapUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("voice-input-settings-ui".equals(scenario)) {
            VoiceInputSettingsBotScenario runner =
                    new VoiceInputSettingsBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("adventure-guide-ui".equals(scenario)) {
            AdventureGuideUiBotScenario runner =
                    new AdventureGuideUiBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("adventure-hub-plaza".equals(scenario)) {
            AdventureHubPlazaBotScenario runner =
                    new AdventureHubPlazaBotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("ui-overlap-wave1".equals(scenario)) {
            UiOverlapWave1BotScenario runner =
                    new UiOverlapWave1BotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        if ("ui-overlap-wave2".equals(scenario)) {
            if (!java.util.Set.of("fugubot1", "fugubot2", "fugubot3").contains(user)) {
                LOG.error("Disallowed bot username for ui-overlap-wave2: {} (not registered)", user);
                return;
            }
            UiOverlapWave2BotScenario runner =
                    new UiOverlapWave2BotScenario(scenario, outDir, host, port, user);
            ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
            ClientPlayConnectionEvents.DISCONNECT.register(
                    (handler, client) -> runner.onDisconnect(client));
            return;
        }
        CombatP1BotScenario runner = new CombatP1BotScenario(scenario, outDir, host, port, user);
        ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> runner.onDisconnect(client));
    }
}

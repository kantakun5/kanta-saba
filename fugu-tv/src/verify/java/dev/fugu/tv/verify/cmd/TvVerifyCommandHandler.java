package dev.fugu.tv.verify.cmd;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.tv.FuguTvPlugin;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.cmd.TvCommand;
import dev.fugu.tv.cmd.TvVerifyDelegate;
import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import dev.fugu.tv.purchase.TvEconomyBridge;
import dev.fugu.tv.purchase.TvPurchaseService;
import dev.fugu.tv.purchase.TvTraderUnlockBridge;
import dev.fugu.tv.purchase.TvVerifyExtension;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Verify-JAR command handler (design section 6.1), physically absent from the
 * general JAR. Layer 3 commands are online-player self-service only (console
 * refused, no other-player argument accepted, other players' orders/tokens
 * never disclosed); layer 1 commands ({@code fund}, {@code admin-diag}) are
 * console/RCON-only with every player refused, OP included. Every external
 * decision re-checks the ephemeral gate fresh; a past VALID result is never
 * reused, and no dispatch counter is ever pre-incremented here (the purchase
 * service increments only at actual bridge entry).
 */
public final class TvVerifyCommandHandler implements TvVerifyDelegate {

    /** Production/test wiring surface. All values are read fresh per command. */
    public interface VerifyContext {
        TvPurchaseService purchaseService();
        TvEconomyBridge economyBridge();
        TvTraderUnlockBridge traderBridge();
        Optional<TvVerifyExtension> verifyExtension();
        String bootInstanceId();
        boolean readyNormal();
        Optional<ControlContext> adoptedContext();
        boolean currencyMatches();
        boolean traderUnlocked(UUID player);
        int freeSlots(UUID player);
        Optional<UUID> resolvePlayerUuid(String name);
        Map<String, String> coreRuntimeFlags();
        CurrencyService currencyService();
        EntitlementService entitlementService();
        ItemTradeLogService tradeLogService();
        TraderStateService traderService();
        Optional<FuguTvPlugin.AdminStatusSnapshot> adminSnapshot();
        default Executor asyncExecutor() { return Runnable::run; }
        default long nowMs() { return System.currentTimeMillis(); }
        default long quoteTtlMs() { return TvPluginConfig.builder().build().quoteTtlMs(); }
        default String catalogGeneration() { return TvPluginConfig.builder().build().catalogGeneration(); }
        default String currencyId() { return TvPluginConfig.builder().build().currencyId(); }
        default int currencyScale() { return TvPluginConfig.builder().build().currencyScale(); }
        default int audioDefaultRadiusBlocks() { return TvPluginConfig.builder().build().audioDefaultRadius(); }
        default int audioMinRadiusBlocks() { return TvPluginConfig.builder().build().audioMinRadius(); }
        default int audioMaxRadiusBlocks() { return TvPluginConfig.builder().build().audioMaxRadius(); }
        /** tv-evidence-io for the async named-pipe gate validation; null fails real-gate validation closed. */
        default ExecutorService evidenceExecutor() { return null; }
        /** Current connection id per player; blank means no live TV session. */
        default String connectionIdOf(UUID player) { return ""; }
        /**
         * DRAINING gate for the reserve INSERT: false while the dispatch gate
         * cannot accept new work or mutations are paused (zero DB writes then).
         * Production reads the live DispatchGate fresh per call.
         */
        default boolean mutationsAccepting() { return true; }
        /**
         * Inventory free-slot read. The default (tests) calls {@link #freeSlots}
         * directly; production hops to the Paper main thread (Bukkit inventory
         * is main-thread state) and completes there.
         */
        default CompletableFuture<Integer> freeSlotsAsync(UUID player) {
            return CompletableFuture.completedFuture(freeSlots(player));
        }
        /**
         * Builds the delivery payload ({@code item_b64} included). Production
         * creates the real ItemStack via FuguTvPlugin#tvItems() on the main
         * thread; unit tests (no Material bootstrap) override with a fake.
         */
        default String buildDeliveryPayloadJson(TvFurnitureSpec spec, String issuedToken) { return null; }
        /** Payload preverification seam; the production default is the strict verifier. */
        default boolean verifyDeliveryPayload(String payloadJson, TvFurnitureSpec spec, String issuedToken) {
            return TvPurchaseService.preverifyPayload(payloadJson, spec, issuedToken);
        }
        default Optional<ControlPlaneService.StatusResult> controlStatus() {
            var bridge = economyBridge();
            return bridge == null ? Optional.empty() : bridge.controlStatus();
        }
    }

    private record Quote(String quoteId, String skuId, UUID playerUuid, long unitPriceMinor,
            long expiresAtMs, String quoteRequestId, String catalogGeneration, long createdSeq) {}

    public static final List<String> CORE_RUNTIME_FLAG_KEYS = TvCommand.CORE_RUNTIME_FLAG_KEYS;

    /** Hard upper bound for outstanding quotes; expired entries are evicted before the bound bites. */
    public static final int MAX_QUOTES = 256;

    private volatile VerifyContext context;
    private final Map<String, Quote> quotes = new ConcurrentHashMap<>();
    private final AtomicLong quoteSeq = new AtomicLong();

    /** Reflective-wiring constructor: fail-closed until {@link #bindContext}. */
    public TvVerifyCommandHandler() {}

    public TvVerifyCommandHandler(VerifyContext context) {
        this.context = context;
    }

    /** Production constructor adapting live plugin getters (main-source types only). */
    public TvVerifyCommandHandler(FuguTvPlugin plugin) {
        this.context = pluginContext(plugin);
    }

    public void bindContext(VerifyContext context) {
        this.context = context;
    }

    static VerifyContext pluginContext(FuguTvPlugin plugin) {
        return new VerifyContext() {
            @Override public TvPurchaseService purchaseService() { return plugin.purchaseService(); }
            @Override public TvEconomyBridge economyBridge() { return plugin.economyBridge(); }
            @Override public TvTraderUnlockBridge traderBridge() { return plugin.traderUnlockBridge(); }
            @Override public Optional<TvVerifyExtension> verifyExtension() { return plugin.verifyExtension(); }
            @Override public String bootInstanceId() { return plugin.bootInstanceId(); }
            @Override public boolean readyNormal() {
                return plugin.startupRecoveryPhase() == dev.fugu.tv.config.StartupRecoveryPhase.READY_NORMAL;
            }
            @Override public Optional<ControlContext> adoptedContext() {
                var bridge = plugin.economyBridge();
                return bridge == null ? Optional.empty() : bridge.adoptedContextIfActive();
            }
            @Override public boolean currencyMatches() {
                var bridge = plugin.economyBridge();
                return bridge != null && bridge.fuguCoreCurrencyMatches();
            }
            @Override public boolean traderUnlocked(UUID player) {
                // FuguVillagerBridgePlugin#traders() returns a TraderCatalog
                // (get(String) -> Optional), not a Map, so the shared bridge's
                // Map-based presence check never matches live. Verify the
                // catalog's blocks entry directly, then the TraderStateService
                // unlock state. Fail-closed on any reflective failure.
                if (player == null) {
                    return false;
                }
                try {
                    var villager = Bukkit.getPluginManager().getPlugin("FuguVillagerBridge");
                    if (villager == null) {
                        return false;
                    }
                    Object catalog = villager.getClass().getMethod("traders").invoke(villager);
                    if (catalog == null) {
                        return false;
                    }
                    Object def = catalog.getClass().getMethod("get", String.class)
                            .invoke(catalog, TvTraderUnlockBridge.BLOCKS_TRADER_ID);
                    boolean present = def instanceof Optional<?> opt ? opt.isPresent() : def != null;
                    if (!present) {
                        return false;
                    }
                } catch (Throwable e) {
                    return false;
                }
                var trader = service(TraderStateService.class);
                return trader != null
                        && trader.isUnlocked(new PlayerId(player.toString()), TvTraderUnlockBridge.BLOCKS_TRADER_ID);
            }
            @Override public int freeSlots(UUID player) {
                if (player == null) {
                    return 0;
                }
                Player online = Bukkit.getPlayer(player);
                var fm = plugin.furnitureManager();
                if (online == null || fm == null) {
                    return 0;
                }
                return fm.hasFreeNormalSlot(online) ? 1 : 0;
            }
            @Override public Optional<UUID> resolvePlayerUuid(String name) {
                if (name == null) {
                    return Optional.empty();
                }
                Player online = Bukkit.getPlayerExact(name);
                return online == null ? Optional.empty() : Optional.of(online.getUniqueId());
            }
            @Override public Map<String, String> coreRuntimeFlags() { return TvCommand.readCoreRuntimeFlags(); }
            @Override public CurrencyService currencyService() { return service(CurrencyService.class); }
            @Override public EntitlementService entitlementService() { return service(EntitlementService.class); }
            @Override public ItemTradeLogService tradeLogService() { return service(ItemTradeLogService.class); }
            @Override public TraderStateService traderService() { return service(TraderStateService.class); }
            @Override public Optional<FuguTvPlugin.AdminStatusSnapshot> adminSnapshot() {
                // /tv list serves the playback snapshot cache only; placement
                // and pickup commits republish into it via the writer-side
                // status refresh. Triggering that async refresh from this
                // diagnostic read keeps subsequent list results accurate
                // without waiting for the periodic (~100s) timer refresh.
                try {
                    plugin.refreshStatusCacheAsync();
                } catch (Throwable ignored) {
                    // Refresh is best-effort; the snapshot cache stays as-is.
                }
                return Optional.ofNullable(plugin.adminStatusSnapshot());
            }
            @Override public Executor asyncExecutor() {
                var exec = plugin.coreIoExecutor();
                return exec == null ? Runnable::run : exec;
            }
            @Override public ExecutorService evidenceExecutor() {
                return plugin.evidenceIoExecutor();
            }
            @Override public String connectionIdOf(UUID player) {
                var registry = plugin.actorSessionRegistry();
                return registry == null || player == null ? "" : registry.connectionIdOf(player);
            }
            @Override public boolean mutationsAccepting() {
                var gate = plugin.dispatchGate();
                return gate != null && gate.canAcceptNewWork(plugin.bootInstanceId())
                        && !gate.mutationsPaused();
            }
            @Override public CompletableFuture<Integer> freeSlotsAsync(UUID player) {
                // Inventory reads are main-thread state: hop to the Paper main
                // thread when called from an async executor, complete there.
                CompletableFuture<Integer> cf = new CompletableFuture<>();
                Runnable read = () -> {
                    try {
                        cf.complete(freeSlots(player));
                    } catch (Throwable t) {
                        cf.complete(0);
                    }
                };
                try {
                    if (Bukkit.isPrimaryThread()) {
                        read.run();
                    } else {
                        Bukkit.getScheduler().runTask(plugin, read);
                    }
                } catch (Throwable t) {
                    cf.complete(0);
                }
                return cf;
            }
            @Override public String buildDeliveryPayloadJson(TvFurnitureSpec spec, String issuedToken) {
                try {
                    var items = plugin.tvItems();
                    if (items == null || spec == null || issuedToken == null) {
                        return null;
                    }
                    var stack = items.create(spec, issuedToken);
                    String itemB64 = java.util.Base64.getEncoder().encodeToString(stack.serializeAsBytes());
                    return "{\"id\":\"" + spec.skuId() + "\",\"count\":1,\"item_b64\":\"" + itemB64 + "\"}";
                } catch (Throwable t) {
                    return null;
                }
            }
            @Override public String currencyId() {
                var cfg = plugin.pluginConfig();
                return cfg != null ? cfg.currencyId() : TvPluginConfig.builder().build().currencyId();
            }
            @Override public int currencyScale() {
                var cfg = plugin.pluginConfig();
                return cfg != null ? cfg.currencyScale() : TvPluginConfig.builder().build().currencyScale();
            }
            @Override public long quoteTtlMs() {
                var cfg = plugin.pluginConfig();
                return cfg != null ? cfg.quoteTtlMs() : TvPluginConfig.builder().build().quoteTtlMs();
            }
            @Override public String catalogGeneration() {
                var cfg = plugin.pluginConfig();
                return cfg != null ? cfg.catalogGeneration()
                        : TvPluginConfig.builder().build().catalogGeneration();
            }
            @Override public int audioDefaultRadiusBlocks() {
                var cfg = plugin.pluginConfig();
                return cfg != null ? cfg.audioDefaultRadius()
                        : TvPluginConfig.builder().build().audioDefaultRadius();
            }
            @Override public int audioMinRadiusBlocks() {
                var cfg = plugin.pluginConfig();
                return cfg != null ? cfg.audioMinRadius()
                        : TvPluginConfig.builder().build().audioMinRadius();
            }
            @Override public int audioMaxRadiusBlocks() {
                var cfg = plugin.pluginConfig();
                return cfg != null ? cfg.audioMaxRadius()
                        : TvPluginConfig.builder().build().audioMaxRadius();
            }

            private <T> T service(Class<T> type) {
                try {
                    var reg = Bukkit.getServicesManager().getRegistration(type);
                    return reg == null ? null : reg.getProvider();
                } catch (Throwable e) {
                    return null;
                }
            }
        };
    }

    // ---------------- dispatch ----------------

    /**
     * Console-sender wrapper mirroring every {@code /tv verify} console message
     * to the server log ({@code logs/latest.log} via Bukkit logger) in addition
     * to the original sender. RCON responses only carry what is buffered when
     * the blocking command dispatch finishes, so the asynchronous verify
     * replies would otherwise never reach an RCON client; the log mirror lets
     * log readers (and the harness) observe them. Player senders are never
     * wrapped. Logging failures are swallowed (e.g. no Bukkit server in unit
     * tests) and never change command behaviour.
     */
    private static TvCommand.TvSender consoleLogMirror(TvCommand.TvSender delegate) {
        return new TvCommand.TvSender() {
            @Override public boolean isConsole() { return delegate.isConsole(); }
            @Override public java.util.UUID uuid() { return delegate.uuid(); }
            @Override public String name() { return delegate.name(); }
            @Override public boolean isOp() { return delegate.isOp(); }
            @Override public boolean hasPermission(String node) { return delegate.hasPermission(node); }
            @Override public boolean online() { return delegate.online(); }
            @Override public boolean dead() { return delegate.dead(); }
            @Override public String worldName() { return delegate.worldName(); }
            @Override public double x() { return delegate.x(); }
            @Override public double y() { return delegate.y(); }
            @Override public double z() { return delegate.z(); }
            @Override public void sendMessage(String message) {
                delegate.sendMessage(message);
                try {
                    Bukkit.getLogger().info(message);
                } catch (Throwable ignored) {
                    // No live Bukkit server (unit tests) or logger unavailable: swallow.
                }
            }
            @Override public java.util.Set<String> listeningChannels() { return delegate.listeningChannels(); }
            @Override public Player bukkitPlayer() { return delegate.bukkitPlayer(); }
        };
    }

    @Override
    public boolean handle(TvCommand.TvSender sender, String[] args) {
        if (sender != null) {
            boolean console = false;
            try {
                console = sender.isConsole();
            } catch (Throwable ignored) {
                console = false;
            }
            if (console) {
                sender = consoleLogMirror(sender);
            }
        }
        VerifyContext ctx = context;
        if (ctx == null || sender == null) {
            if (sender != null) {
                sender.sendMessage("tv verify: unavailable");
            }
            return true;
        }
        if (args == null || args.length == 0) {
            sender.sendMessage("tv verify: unknown or unavailable command");
            return true;
        }
        String sub = args[0].toLowerCase(java.util.Locale.ROOT);
        String[] rest = tail(args);
        return switch (sub) {
            case "fund" -> handleFund(ctx, sender, rest);
            case "admin-diag" -> handleAdminDiag(ctx, sender, rest);
            case "quote" -> handleQuote(ctx, sender, rest);
            case "buy" -> handleBuy(ctx, sender, rest);
            case "order" -> handleOrder(ctx, sender, rest);
            case "my-mailbox" -> handleMyMailbox(ctx, sender, rest);
            case "my-token-status" -> handleMyTokenStatus(ctx, sender, rest);
            default -> {
                sender.sendMessage("tv verify: unknown or unavailable command");
                yield true;
            }
        };
    }

    private static String[] tail(String[] a) {
        String[] out = new String[Math.max(0, a.length - 1)];
        System.arraycopy(a, 1, out, 0, out.length);
        return out;
    }

    // ---------------- layer gates ----------------

    private boolean gateValidMain(VerifyContext ctx) {
        var ext = ctx.verifyExtension();
        return ext != null && ext.isPresent() && ext.get().gateValidMain();
    }

    private boolean gateValidForCurrentPhase(VerifyContext ctx) {
        var ext = ctx.verifyExtension();
        if (ext == null || ext.isEmpty()) {
            return false;
        }
        String phase = ext.get().gatePhase();
        return phase != null && !phase.isBlank() && ext.get().gateValidForPhase(phase);
    }

    /**
     * Fresh gate validation off the main thread: with the real verify gate
     * bound this is {@code validateFreshAsync(evidenceExecutor, inputs)} —
     * the named-pipe read and every other gate condition run on
     * tv-evidence-io, bounded, never synchronously on the Paper main thread.
     */
    private CompletableFuture<Boolean> gateFreshAsync(VerifyContext ctx, boolean requireMain) {
        var extOpt = ctx.verifyExtension();
        if (extOpt == null || extOpt.isEmpty()) {
            return CompletableFuture.completedFuture(false);
        }
        var ext = extOpt.get();
        String phase = requireMain ? "main" : ext.gatePhase();
        if (phase == null || phase.isBlank()) {
            return CompletableFuture.completedFuture(false);
        }
        ExecutorService exec;
        try {
            exec = ctx.evidenceExecutor();
        } catch (Throwable e) {
            exec = null;
        }
        if (ext instanceof TvVerifyExtensionImpl impl) {
            return impl.gateValidForPhaseAsync(exec, phase);
        }
        if (exec == null) {
            return CompletableFuture.completedFuture(false);
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                return ext.gateValidForPhase(phase);
            } catch (Throwable e) {
                return false;
            }
        }, exec);
    }

    private Executor coreExec(VerifyContext ctx) {
        Executor exec = ctx.asyncExecutor();
        return exec == null ? Runnable::run : exec;
    }

    /** Main-thread layer-3 precheck (console/permission/self); gate validity is async. */
    private boolean layer3PlayerPrecheck(TvCommand.TvSender sender, String label) {
        if (sender.isConsole()) {
            sender.sendMessage("tv verify " + label + ": player-only command");
            return false;
        }
        if (!sender.hasPermission("fugu.tv.use") || sender.uuid() == null) {
            sender.sendMessage("tv verify " + label + ": rejected");
            return false;
        }
        return true;
    }

    /** Main-thread layer-1 precheck (console only); gate validity is async. */
    private boolean layer1ConsolePrecheck(TvCommand.TvSender sender, String label) {
        if (!sender.isConsole()) {
            sender.sendMessage("tv verify " + label + ": console-only command");
            return false;
        }
        return true;
    }

    /** Fresh actorInvalidated for dispatch: offline or connection changed since capture. */
    private boolean actorInvalidated(VerifyContext ctx, TvCommand.TvSender sender, UUID buyer,
            String capturedConnectionId) {
        if (sender == null || buyer == null || !sender.online()) {
            return true;
        }
        String now = ctx.connectionIdOf(buyer);
        return capturedConnectionId == null || capturedConnectionId.isBlank()
                || now == null || now.isBlank() || !capturedConnectionId.equals(now);
    }

    private static ControlContext controlContextOf(TvPurchaseService.AuthContext auth) {
        if (auth == null || auth.adoptedDeploymentId() == null) {
            return null;
        }
        return new ControlContext(new DeploymentId(auth.adoptedDeploymentId()), auth.adoptedControlEpoch());
    }

    // ---------------- layer 3: self service ----------------

    private boolean handleQuote(VerifyContext ctx, TvCommand.TvSender sender, String[] args) {
        if (!layer3PlayerPrecheck(sender, "quote")) {
            return true;
        }
        if (args.length != 1) {
            sender.sendMessage("tv verify quote: rejected");
            return true;
        }
        var spec = TvFurnitureSpec.fromSkuId(args[0]).orElse(null);
        if (spec == null) {
            sender.sendMessage("tv verify quote: rejected");
            return true;
        }
        UUID buyer = sender.uuid();
        String capturedConnectionId = ctx.connectionIdOf(buyer);
        long priceMinor = spec.priceMinorForScale(ctx.currencyScale());
        // Point 1 (quote): gate async on evidence-io, inventory on main, then
        // balance/control-status fresh on the core executor.
        gateFreshAsync(ctx, true).thenCompose(valid -> {
            if (!Boolean.TRUE.equals(valid)) {
                sender.sendMessage("tv verify quote: rejected");
                return CompletableFuture.<Void>completedFuture(null);
            }
            return ctx.freeSlotsAsync(buyer).thenAcceptAsync(slots -> {
                String generation = ctx.catalogGeneration();
                var auth = buildAuth(ctx, sender, buyer, priceMinor, slots == null ? 0 : slots, true,
                        generation != null && !generation.isBlank(), null, null, capturedConnectionId, true);
                if (!TvPurchaseService.quoteCheck(auth)) {
                    sender.sendMessage("tv verify quote: rejected");
                    return;
                }
                String quoteId = UUID.randomUUID().toString();
                long now = ctx.nowMs();
                long expires = now + Math.max(1L, ctx.quoteTtlMs());
                putQuote(ctx, new Quote(quoteId, spec.skuId(), buyer, priceMinor, expires,
                        "quote-" + quoteId, generation, quoteSeq.incrementAndGet()));
                sender.sendMessage("tv verify quote: quoteId=" + quoteId + " skuId=" + spec.skuId()
                        + " unitPriceMinor=" + priceMinor + " currencyId=" + ctx.currencyId()
                        + " currencyScale=" + ctx.currencyScale()
                        + " expiresAtEpochMs=" + expires);
            }, coreExec(ctx));
        }).exceptionally(e -> {
            sender.sendMessage("tv verify quote: rejected");
            return null;
        });
        return true;
    }

    private boolean handleBuy(VerifyContext ctx, TvCommand.TvSender sender, String[] args) {
        if (!layer3PlayerPrecheck(sender, "buy")) {
            return true;
        }
        if (args.length != 2) {
            sender.sendMessage("tv verify buy: rejected");
            return true;
        }
        String skuId = args[0];
        String quoteId = args[1];
        long now = ctx.nowMs();
        evictExpiredQuotes(now);
        Quote quote = quotes.get(quoteId);
        // Any mismatch (unknown, expired, foreign, other SKU) yields the same refusal:
        // another player's quote is never disclosed.
        if (quote == null || !quote.playerUuid().equals(sender.uuid()) || !quote.skuId().equals(skuId)
                || quote.expiresAtMs() < now) {
            sender.sendMessage("tv verify buy: rejected");
            return true;
        }
        var service = ctx.purchaseService();
        if (service == null || !ctx.readyNormal()) {
            sender.sendMessage("tv verify buy: rejected");
            return true;
        }
        var spec = TvFurnitureSpec.fromSkuId(skuId).orElse(null);
        if (spec == null) {
            sender.sendMessage("tv verify buy: rejected");
            return true;
        }
        UUID buyer = sender.uuid();
        String stableOrderId = "tv-order-" + UUID.randomUUID();
        // issuedToken is fixed first; the real ItemStack payload (item_b64) is
        // generated from it on the main thread via FuguTvPlugin#tvItems().
        String issuedToken = UUID.randomUUID().toString();
        String payload = ctx.buildDeliveryPayloadJson(spec, issuedToken);
        if (payload == null) {
            sender.sendMessage("tv verify buy: rejected");
            return true;
        }
        // Payload preverification itself runs asynchronously at point 2 (below);
        // reserveOrder re-verifies strictly before inserting regardless.
        String capturedConnectionId = ctx.connectionIdOf(buyer);
        // Points 2-4 run off the main thread: gate async (evidence-io),
        // inventory reads hop back to main, balance/status/DB on core-io.
        gateFreshAsync(ctx, true).thenCompose(valid -> {
            if (!Boolean.TRUE.equals(valid)) {
                sender.sendMessage("tv verify buy: rejected");
                return CompletableFuture.<Void>completedFuture(null);
            }
            boolean catalogMatchesNow = quote.catalogGeneration() != null
                    && quote.catalogGeneration().equals(ctx.catalogGeneration());
            boolean notExpiredNow = ctx.nowMs() <= quote.expiresAtMs();
            return ctx.freeSlotsAsync(buyer)
                    .thenApplyAsync(slots -> buildAuth(ctx, sender, buyer, quote.unitPriceMinor(),
                            slots == null ? 0 : slots,
                            ctx.verifyDeliveryPayload(payload, spec, issuedToken),
                            catalogMatchesNow, null, null, capturedConnectionId, notExpiredNow),
                            coreExec(ctx))
                    .thenCompose(auth2 -> buyAfterReserveAuth(ctx, sender, quote, spec, payload,
                            stableOrderId, issuedToken, capturedConnectionId, auth2));
        }).exceptionally(e -> {
            sender.sendMessage("tv verify buy: rejected");
            return null;
        });
        return true;
    }

    /** Points 2 (reserveOrder 3-arg) -> 3 (charge) -> 4 (mail), each freshly authorized. */
    private CompletableFuture<Void> buyAfterReserveAuth(VerifyContext ctx, TvCommand.TvSender sender,
            Quote quote, TvFurnitureSpec spec, String payload,
            String stableOrderId, String issuedToken, String capturedConnectionId,
            TvPurchaseService.AuthContext reserveAuth) {
        UUID buyer = sender.uuid();
        // Point-2 payload preverification (computed async) carries into points 3/4.
        boolean payloadOk = reserveAuth.payloadPreverified();
        if (!TvPurchaseService.reserveCheck(reserveAuth)) {
            sender.sendMessage("tv verify buy: rejected");
            return CompletableFuture.completedFuture(null);
        }
        String reservedDep = reserveAuth.adoptedDeploymentId();
        long reservedEpoch = reserveAuth.adoptedControlEpoch();
        var service = ctx.purchaseService();
        var draft = new TvPurchaseService.OrderDraft(
                stableOrderId, nullToEmpty(ctx.bootInstanceId()), buyer.toString(), buyer.toString(),
                quote.quoteRequestId(), "submit-" + stableOrderId, quote.skuId(), quote.unitPriceMinor(),
                quote.catalogGeneration(),
                termsFingerprint(spec, quote.unitPriceMinor(), ctx.currencyId(), ctx.currencyScale()),
                quote.quoteId(), quote.expiresAtMs(),
                "charge-" + stableOrderId, "delivery-" + stableOrderId, "refund-" + stableOrderId,
                reservedDep, reservedEpoch,
                "tv_purchase", "tv_refund", payload, issuedToken, "VERIFY_ORDER", "mailbox", ctx.nowMs());
        Executor core = coreExec(ctx);
        // DRAINING re-check immediately before the reservation INSERT: while
        // draining, zero DB writes (not even the reserve row).
        if (!ctx.mutationsAccepting()) {
            sender.sendMessage("tv verify buy: rejected");
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.supplyAsync(
                        () -> {
                            if (!ctx.mutationsAccepting()) {
                                throw new IllegalStateException("draining");
                            }
                            return service.reserveOrder(draft, reserveAuth, () -> gateValidMain(ctx));
                        }, core)
                .thenCompose(reserved -> {
                    if (!"CHARGE_NOT_SUBMITTED".equals(reserved.state())) {
                        sender.sendMessage("tv verify buy: rejected");
                        return CompletableFuture.<Void>completedFuture(null);
                    }
                    // Point 3: fresh re-check immediately before the charge CAS.
                    // Catalog generation and expiry are recomputed here, at this
                    // call site, never reused from an earlier point.
                    return ctx.freeSlotsAsync(buyer)
                            .thenApplyAsync(slots -> buildAuth(ctx, sender, buyer, quote.unitPriceMinor(),
                                    slots == null ? 0 : slots, payloadOk, catalogMatchesNow(ctx, quote),
                                    reservedDep, reservedEpoch, capturedConnectionId,
                                    quoteNotExpiredNow(ctx, quote)), core)
                            .thenApplyAsync(auth3 -> service.chargeOrder(stableOrderId, auth3,
                                    actorInvalidated(ctx, sender, buyer, capturedConnectionId),
                                    controlContextOf(auth3)), core)
                            .thenCompose(charge -> {
                                if (!"CHARGED_DELIVERY_PENDING".equals(charge.state())) {
                                    sender.sendMessage("tv verify buy: rejected state=" + charge.state());
                                    return CompletableFuture.<Void>completedFuture(null);
                                }
                                // Point 4: fresh re-check immediately before the mail CAS.
                                // Catalog generation and expiry are recomputed here, at this
                                // call site, never reused from point 3 or earlier.
                                return ctx.freeSlotsAsync(buyer)
                                        .thenApplyAsync(slots4 -> buildAuth(ctx, sender, buyer, 0L,
                                                slots4 == null ? 0 : slots4, payloadOk,
                                                catalogMatchesNow(ctx, quote),
                                                reservedDep, reservedEpoch, capturedConnectionId,
                                                quoteNotExpiredNow(ctx, quote)), core)
                                        .thenAcceptAsync(auth4 -> {
                                            var mail = service.deliverPurchaseMail(stableOrderId, auth4,
                                                    actorInvalidated(ctx, sender, buyer, capturedConnectionId),
                                                    controlContextOf(auth4));
                                            quotes.remove(quote.quoteId());
                                            if ("DELIVERED".equals(mail.state())) {
                                                // DELIVERED = mailbox right created by Core; never claim receipt.
                                                sender.sendMessage("tv verify buy: accepted orderId=" + stableOrderId
                                                        + " state=DELIVERED mailboxRight=created recipientClaimed=false");
                                            } else {
                                                sender.sendMessage("tv verify buy: state=" + mail.state()
                                                        + " orderId=" + stableOrderId);
                                            }
                                        }, core);
                            });
                });
    }

    private boolean handleOrder(VerifyContext ctx, TvCommand.TvSender sender, String[] args) {
        if (!layer3PlayerPrecheck(sender, "order")) {
            return true;
        }
        if (args.length != 1 || ctx.purchaseService() == null) {
            sendOrderNotFound(sender);
            return true;
        }
        String orderId = args[0];
        UUID self = sender.uuid();
        gateFreshAsync(ctx, true).thenAcceptAsync(valid -> {
            if (!Boolean.TRUE.equals(valid)) {
                sender.sendMessage("tv verify order: rejected");
                return;
            }
            runAsync(ctx, () -> {
            var row = loadOrderRow(ctx, orderId);
            if (row == null || !self.toString().equals(str(row, "buyer_uuid"))) {
                sendOrderNotFound(sender);
                return;
            }
            sender.sendMessage("tv verify order: orderId=" + orderId + " state=" + str(row, "state")
                    + " skuId=" + str(row, "sku_id") + " unitPriceMinor=" + lng(row, "unit_price_minor"));
            });
        }, coreExec(ctx));
        return true;
    }

    private boolean handleMyMailbox(VerifyContext ctx, TvCommand.TvSender sender, String[] args) {
        if (!layer3PlayerPrecheck(sender, "my-mailbox")) {
            return true;
        }
        if (args.length != 0) {
            sender.sendMessage("tv verify my-mailbox: rejected");
            return true;
        }
        UUID self = sender.uuid();
        gateFreshAsync(ctx, true).thenAcceptAsync(valid -> {
            if (!Boolean.TRUE.equals(valid)) {
                sender.sendMessage("tv verify my-mailbox: rejected");
                return;
            }
            runAsync(ctx, () -> {
            var bridge = ctx.economyBridge();
            var adopted = ctx.adoptedContext();
            if (bridge == null || adopted.isEmpty()) {
                sender.sendMessage("tv verify my-mailbox: rejected");
                return;
            }
            EntitlementService.MailboxResult result;
            try {
                result = bridge.listMailbox(new PlayerId(self.toString()), adopted.get());
            } catch (RuntimeException e) {
                sender.sendMessage("tv verify my-mailbox: rejected");
                return;
            }
            if (result == null || result.errorCode() != FuguErrorCode.OK) {
                sender.sendMessage("tv verify my-mailbox: rejected");
                return;
            }
            var entries = new ArrayList<>(result.entries() == null ? List.of() : result.entries());
            entries.sort(Comparator.comparing(e -> String.valueOf(e.entitlementId())));
            sender.sendMessage("tv verify my-mailbox: count=" + entries.size()
                    + " observedStatusScope=AVAILABLE_ONLY");
            for (var entry : entries) {
                sender.sendMessage("tv verify my-mailbox: entitlementId=" + entry.entitlementId()
                        + " status=" + entry.status() + " type=" + entry.entitlementType()
                        + " payloadSha256=" + sha256Hex(entry.payloadJson() == null ? "" : entry.payloadJson())
                        + " mailboxRight=AVAILABLE recipientClaimed=false");
            }
            });
        }, coreExec(ctx));
        return true;
    }

    private boolean handleMyTokenStatus(VerifyContext ctx, TvCommand.TvSender sender, String[] args) {
        if (!layer3PlayerPrecheck(sender, "my-token-status")) {
            return true;
        }
        if (args.length != 0 || ctx.purchaseService() == null || ctx.purchaseService().database() == null) {
            sender.sendMessage("tv verify my-token-status: rejected");
            return true;
        }
        UUID self = sender.uuid();
        gateFreshAsync(ctx, true).thenAcceptAsync(valid -> {
            if (!Boolean.TRUE.equals(valid)) {
                sender.sendMessage("tv verify my-token-status: rejected");
                return;
            }
            runAsync(ctx, () -> {
            try {
                var db = ctx.purchaseService().database();
                var orders = db.query("SELECT stable_order_id, state, issued_token FROM tv_orders "
                        + "WHERE buyer_uuid=? ORDER BY created_at_ms DESC", self.toString());
                if (orders.isEmpty()) {
                    sender.sendMessage("tv verify my-token-status: none");
                    return;
                }
                for (var row : orders) {
                    String token = str(row, "issued_token");
                    long placed = token.isBlank() ? 0L : db.queryLong(
                            "SELECT COUNT(*) FROM tv_installations WHERE placement_token=?", token);
                    String status = placed > 0 ? "PLACED" : "ISSUED";
                    sender.sendMessage("tv verify my-token-status: orderId=" + str(row, "stable_order_id")
                            + " orderState=" + str(row, "state") + " tokenStatus=" + status);
                }
            } catch (Exception e) {
                sender.sendMessage("tv verify my-token-status: rejected");
            }
            });
        }, coreExec(ctx));
        return true;
    }

    // ---------------- layer 1: console ----------------

    private boolean handleFund(VerifyContext ctx, TvCommand.TvSender sender, String[] args) {
        if (!layer1ConsolePrecheck(sender, "fund")) {
            return true;
        }
        if (args.length != 3) {
            sender.sendMessage("tv verify fund: rejected");
            return true;
        }
        String playerName = args[0];
        String outerRunId = args[1];
        String stage = args[2];
        // Player resolution is Bukkit state: capture it on the main thread.
        var target = ctx.resolvePlayerUuid(playerName);
        if (target.isEmpty()) {
            sender.sendMessage("tv verify fund: rejected");
            return true;
        }
        UUID targetUuid = target.get();
        String capturedTargetConnection = ctx.connectionIdOf(targetUuid);
        gateFreshAsync(ctx, true).thenCompose(valid -> {
            if (!Boolean.TRUE.equals(valid)) {
                sender.sendMessage("tv verify fund: rejected");
                return CompletableFuture.<Void>completedFuture(null);
            }
            // DRAINING re-check #1 (same as buy): immediately before the async
            // dispatch is even submitted; while draining, zero DB writes.
            if (!ctx.mutationsAccepting()) {
                sender.sendMessage("tv verify fund: rejected");
                return CompletableFuture.<Void>completedFuture(null);
            }
            return CompletableFuture.runAsync(() -> {
                var service = ctx.purchaseService();
                var adopted = adoptedFromStatus(ctx);
                if (service == null || adopted == null || !ctx.readyNormal()) {
                    sender.sendMessage("tv verify fund: rejected");
                    return;
                }
                // Target disconnect/supersede invalidates the dispatch actor.
                boolean targetInvalidated = capturedTargetConnection == null
                        || capturedTargetConnection.isBlank()
                        || !capturedTargetConnection.equals(ctx.connectionIdOf(targetUuid));
                // Fresh auth snapshot for this single dispatch; singleton/CAS/API accounting
                // lives entirely inside TvPurchaseService.fundVerify (no pre-increment here).
                var auth = TvPurchaseService.AuthContext.builder()
                        .online(true)
                        .connectionMatches(!targetInvalidated)
                        .gateValidMain(gateValidMain(ctx))
                        .controlActive(true)
                        .currencyMatches(ctx.currencyMatches())
                        .adopted(adopted.deploymentId().value(), adopted.controlEpoch())
                        .reserved(adopted.deploymentId().value(), adopted.controlEpoch())
                        .recipientUuid(targetUuid)
                        .deliveryAmountMinor(0L)
                        .payloadPreverified(true)
                        .build();
                var draft = new TvPurchaseService.FundDraft(
                        nullToEmpty(ctx.bootInstanceId()),
                        outerRunId + "|" + stage,
                        outerRunId, stage, targetUuid.toString(),
                        "tv-verify-fund-" + outerRunId,
                        adopted.deploymentId().value(), adopted.controlEpoch(),
                        ctx.nowMs());
                // DRAINING re-check #2 (same as buy): immediately before the
                // fundVerify call whose first statement inserts the funding row;
                // a drain that began after check #1 still writes nothing.
                if (!ctx.mutationsAccepting()) {
                    sender.sendMessage("tv verify fund: rejected");
                    return;
                }
                var outcome = service.fundVerify(draft, auth, targetInvalidated, adopted);
                if (outcome.singletonRejected()) {
                    sender.sendMessage("tv verify fund: rejected singleton");
                } else {
                    sender.sendMessage("tv verify fund: state=" + outcome.state());
                }
            }, coreExec(ctx));
        }).exceptionally(e -> {
            sender.sendMessage("tv verify fund: rejected");
            return null;
        });
        return true;
    }

    /** Fresh adopted context from a control-status read (call on an async executor). */
    private ControlContext adoptedFromStatus(VerifyContext ctx) {
        var statusOpt = ctx.controlStatus();
        if (statusOpt.isEmpty()) {
            return null;
        }
        var st = statusOpt.get();
        if (st.errorCode() != FuguErrorCode.OK || st.localState() != CoreLocalState.ACTIVE) {
            return null;
        }
        return st.adoptedContext().orElse(null);
    }

    private boolean handleAdminDiag(VerifyContext ctx, TvCommand.TvSender sender, String[] args) {
        if (!layer1ConsolePrecheck(sender, "admin-diag")) {
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage("tv verify admin-diag: unknown or unavailable command");
            return true;
        }
        String sub = args[0].toLowerCase(java.util.Locale.ROOT);
        String[] rest = tail(args);
        // Bukkit reads (Core config flags, exact player resolution) stay on the
        // main thread; Core balance/mailbox/trade reads run async after the gate.
        Map<String, String> capturedFlags = ctx.coreRuntimeFlags();
        Map<String, Optional<UUID>> capturedPlayers = Map.of(
                "fugubot1", ctx.resolvePlayerUuid("fugubot1"),
                "fugubot2", ctx.resolvePlayerUuid("fugubot2"));
        gateFreshAsync(ctx, false).thenAcceptAsync(valid -> {
            if (!Boolean.TRUE.equals(valid)) {
                sender.sendMessage("tv verify admin-diag: rejected");
                return;
            }
            switch (sub) {
                case "runtime-state" -> sendRuntimeState(ctx, sender, capturedFlags);
                case "snapshot" -> sendSnapshot(ctx, sender);
                case "trade-volume" -> sendTradeVolume(ctx, sender, rest);
                case "core-business-snapshot" ->
                        sendCoreBusinessSnapshot(ctx, sender, rest, capturedPlayers);
                default -> sender.sendMessage("tv verify admin-diag: unknown or unavailable command");
            }
        }, coreExec(ctx)).exceptionally(e -> {
            sender.sendMessage("tv verify admin-diag: rejected");
            return null;
        });
        return true;
    }

    /**
     * Control-plane 3-point match (deploymentId / controlEpoch / state ACTIVE),
     * re-read fresh from ControlPlaneService.status() on the calling (async)
     * thread and compared against the adopted context.
     */
    private String controlMatchLine(VerifyContext ctx, String prefix) {
        var statusOpt = ctx.controlStatus();
        var adoptedNow = ctx.adoptedContext();
        boolean stateActive = statusOpt.isPresent()
                && statusOpt.get().errorCode() == FuguErrorCode.OK
                && statusOpt.get().localState() == CoreLocalState.ACTIVE;
        var statusAdopted = statusOpt.isPresent()
                ? statusOpt.get().adoptedContext() : Optional.<ControlContext>empty();
        boolean depMatch = stateActive && statusAdopted.isPresent() && adoptedNow.isPresent()
                && statusAdopted.get().deploymentId().equals(adoptedNow.get().deploymentId());
        boolean epochMatch = stateActive && statusAdopted.isPresent() && adoptedNow.isPresent()
                && statusAdopted.get().controlEpoch() == adoptedNow.get().controlEpoch();
        return prefix + " stateActive=" + stateActive
                + " deploymentIdMatch=" + depMatch + " controlEpochMatch=" + epochMatch
                + " state=" + (stateActive ? "ACTIVE" : "INACTIVE_OR_UNAVAILABLE")
                + " deploymentId=" + adoptedNow.map(c -> c.deploymentId().value()).orElse("UNAVAILABLE")
                + " controlEpoch=" + adoptedNow.map(ControlContext::controlEpoch).orElse(-1L);
    }

    private void sendRuntimeState(VerifyContext ctx, TvCommand.TvSender sender, Map<String, String> capturedFlags) {
        Map<String, String> flags = capturedFlags != null ? capturedFlags : ctx.coreRuntimeFlags();
        for (String key : CORE_RUNTIME_FLAG_KEYS) {
            sender.sendMessage("tv verify admin-diag runtime-state coreRuntimeConfigFlags." + key + "="
                    + (flags == null ? "UNAVAILABLE" : flags.getOrDefault(key, "UNAVAILABLE")));
        }
        sender.sendMessage("tv verify admin-diag runtime-state coreRuntimeConfigFlags.currency-id="
                + (flags == null ? "UNAVAILABLE" : flags.getOrDefault("currency-id", "UNAVAILABLE"))
                + " currency-scale="
                + (flags == null ? "UNAVAILABLE" : flags.getOrDefault("currency-scale", "UNAVAILABLE")));
        var ext = ctx.verifyExtension();
        sender.sendMessage("tv verify admin-diag runtime-state gatePhase="
                + (ext == null || ext.isEmpty() ? "" : ext.get().gatePhase()));
        sender.sendMessage(controlMatchLine(ctx, "tv verify admin-diag runtime-state control:"));
        sender.sendMessage("tv verify admin-diag runtime-state audioRadiusBlocks default="
                + ctx.audioDefaultRadiusBlocks() + " min=" + ctx.audioMinRadiusBlocks()
                + " max=" + ctx.audioMaxRadiusBlocks());
        ctx.adminSnapshot().ifPresent(snap -> sender.sendMessage(
                "tv verify admin-diag runtime-state verifyHarnessCompiled=" + snap.verifyHarnessCompiled()
                        + " releaseChannel=" + snap.releaseChannel() + " dbMode=" + snap.dbMode()));
    }

    private void sendSnapshot(VerifyContext ctx, TvCommand.TvSender sender) {
        var snap = ctx.adminSnapshot().orElse(null);
        if (snap == null) {
            sender.sendMessage("tv verify admin-diag snapshot: unavailable");
            return;
        }
        sender.sendMessage("tv verify admin-diag snapshot: bootInstanceId=" + nullToEmpty(snap.bootInstanceId())
                + " launchNonce=" + nullToEmpty(snap.launchNonce())
                + " startupRecoveryPhase=" + snap.startupRecoveryPhase()
                + " shutdownPhase=" + snap.shutdownPhase() + " shutdownWinner=" + snap.shutdownWinner()
                + " unresolvedCoreCallsRemaining=" + snap.unresolvedCoreCallsRemaining()
                + " trackedActiveOpsRemaining=" + snap.trackedActiveOpsRemaining());
        sender.sendMessage("tv verify admin-diag snapshot: effectiveFeatures=" + snap.effectiveFeatures());
        sender.sendMessage("tv verify admin-diag snapshot: persistedCasReservations="
                + snap.persistedCasReservations() + " bootApiInvocations=" + snap.bootApiInvocations());
    }

    private void sendTradeVolume(VerifyContext ctx, TvCommand.TvSender sender, String[] args) {
        if (args.length != 2) {
            sender.sendMessage("tv verify admin-diag trade-volume: rejected");
            return;
        }
        long fromMs;
        long toMs;
        try {
            fromMs = Long.parseLong(args[0]);
            toMs = Long.parseLong(args[1]);
        } catch (NumberFormatException e) {
            sender.sendMessage("tv verify admin-diag trade-volume: rejected");
            return;
        }
        var log = ctx.tradeLogService();
        if (log == null) {
            sender.sendMessage("tv verify admin-diag trade-volume: apiOk=false errorCode=UNAVAILABLE");
            return;
        }
        try {
            var volumes = log.volumeBetween(Instant.ofEpochMilli(fromMs), Instant.ofEpochMilli(toMs));
            var sorted = new ArrayList<>(volumes == null ? List.of() : volumes);
            sorted.sort(Comparator.comparing(v -> String.valueOf(v.targetId())));
            StringBuilder sb = new StringBuilder("tv verify admin-diag trade-volume: apiOk=true");
            for (var v : sorted) {
                sb.append(" ").append(v.targetId()).append("=").append(v.amountMinor());
            }
            sender.sendMessage(sb.toString());
        } catch (RuntimeException e) {
            sender.sendMessage("tv verify admin-diag trade-volume: apiOk=false errorCode=EXCEPTION");
        }
    }

    private void sendCoreBusinessSnapshot(VerifyContext ctx, TvCommand.TvSender sender, String[] args,
            Map<String, Optional<UUID>> capturedPlayers) {
        if (args.length != 2) {
            sender.sendMessage("tv verify admin-diag core-business-snapshot: rejected");
            return;
        }
        Instant from;
        Instant to;
        try {
            from = Instant.parse(args[0]);
            to = Instant.parse(args[1]);
        } catch (RuntimeException e) {
            sender.sendMessage("tv verify admin-diag core-business-snapshot: rejected");
            return;
        }
        if (!from.isBefore(to)) {
            sender.sendMessage("tv verify admin-diag core-business-snapshot: rejected");
            return;
        }
        sender.sendMessage("tv verify admin-diag core-business-snapshot: observationLimits"
                + " mailboxScope=AVAILABLE_ONLY tradeScope=FIXED_WINDOW_AGGREGATE"
                + " entitlementMeaning=mailbox_right_created_not_claimed");
        for (String playerName : List.of("fugubot1", "fugubot2")) {
            sendPlayerBusiness(ctx, sender, playerName, from, to,
                    capturedPlayers == null ? Optional.empty()
                            : capturedPlayers.getOrDefault(playerName, Optional.empty()));
        }
        // Fixed-window trade aggregate (anonymous, player-independent).
        var log = ctx.tradeLogService();
        if (log == null) {
            sender.sendMessage("tv verify admin-diag core-business-snapshot trade: apiOk=false errorCode=UNAVAILABLE");
        } else {
            try {
                var volumes = log.volumeBetween(from, to);
                var sorted = new ArrayList<>(volumes == null ? List.of() : volumes);
                sorted.sort(Comparator.comparing(v -> String.valueOf(v.targetId())));
                StringBuilder sb = new StringBuilder(
                        "tv verify admin-diag core-business-snapshot trade: apiOk=true observedScope=FIXED_WINDOW_AGGREGATE");
                for (var v : sorted) {
                    sb.append(" ").append(v.targetId()).append("=").append(v.amountMinor());
                }
                sender.sendMessage(sb.toString());
            } catch (RuntimeException e) {
                sender.sendMessage("tv verify admin-diag core-business-snapshot trade: apiOk=false errorCode=EXCEPTION");
            }
        }
        // Two-axis counters, never reset and never synthesized as zero when unavailable.
        var service = ctx.purchaseService();
        if (service == null) {
            // Read-only restart-check never constructs TvPurchaseService;
            // fall back to the plugin status cache, which republishes the
            // same persisted DB sums on the writer refresh.
            Map<String, Long> cached = ctx.adminSnapshot()
                    .map(s -> s.persistedCasReservations()).orElse(null);
            if (cached != null && !cached.isEmpty()) {
                sender.sendMessage("tv verify admin-diag core-business-snapshot persistedCasReservations="
                        + cached);
            } else {
                sender.sendMessage("tv verify admin-diag core-business-snapshot persistedCasReservations: UNAVAILABLE");
            }
        } else {
            try {
                sender.sendMessage("tv verify admin-diag core-business-snapshot persistedCasReservations="
                        + service.persistedCasReservations());
            } catch (RuntimeException e) {
                sender.sendMessage("tv verify admin-diag core-business-snapshot persistedCasReservations: UNAVAILABLE");
            }
        }
        var bridge = ctx.economyBridge();
        if (bridge == null) {
            sender.sendMessage("tv verify admin-diag core-business-snapshot bootApiInvocations: UNAVAILABLE");
        } else {
            sender.sendMessage("tv verify admin-diag core-business-snapshot bootApiInvocations="
                    + bridge.bootApiInvocations());
        }
        // Control-plane 3-point match: deploymentId / controlEpoch / state ACTIVE.
        sender.sendMessage(controlMatchLine(ctx, "tv verify admin-diag core-business-snapshot control:"));
        ctx.adminSnapshot().ifPresent(snap -> sender.sendMessage(
                "tv verify admin-diag core-business-snapshot boot: bootInstanceId=" + nullToEmpty(snap.bootInstanceId())
                        + " launchNonce=" + nullToEmpty(snap.launchNonce())));
    }

    private void sendPlayerBusiness(VerifyContext ctx, TvCommand.TvSender sender, String playerName,
            Instant from, Instant to, Optional<UUID> resolvedUuid) {
        var uuidOpt = resolvedUuid != null ? resolvedUuid : ctx.resolvePlayerUuid(playerName);
        var adopted = ctx.adoptedContext();
        if (uuidOpt.isEmpty()) {
            sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                    + " balance: apiOk=false errorCode=PLAYER_UNRESOLVED");
            sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                    + " mailbox: apiOk=false errorCode=PLAYER_UNRESOLVED observedStatusScope=AVAILABLE_ONLY");
            return;
        }
        UUID uuid = uuidOpt.get();
        // Balance projection.
        var currency = ctx.currencyService();
        if (currency == null || adopted.isEmpty()) {
            sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                    + " balance: apiOk=false errorCode="
                    + (currency == null ? "UNAVAILABLE" : "NO_ADOPTED_CONTEXT"));
        } else {
            try {
                var result = currency.getBalance(new CurrencyService.BalanceRequest(
                        new PlayerId(uuid.toString()), new CurrencyId(ctx.currencyId()), adopted.get()));
                if (result != null && result.errorCode() == FuguErrorCode.OK && result.balance().isPresent()) {
                    var money = result.balance().get();
                    sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                            + " balance: apiOk=true errorCode=OK currencyId=" + money.currencyId().value()
                            + " scale=" + ctx.currencyScale() + " amountMinor=" + money.amountMinor());
                } else {
                    sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                            + " balance: apiOk=false errorCode="
                            + (result == null ? "NULL_RESULT" : String.valueOf(result.errorCode())));
                }
            } catch (RuntimeException e) {
                sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                        + " balance: apiOk=false errorCode=EXCEPTION");
            }
        }
        // Mailbox projection: AVAILABLE rows only; a created right is not recipient claim.
        var entitlement = ctx.entitlementService();
        if (entitlement == null || adopted.isEmpty()) {
            sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                    + " mailbox: apiOk=false errorCode="
                    + (entitlement == null ? "UNAVAILABLE" : "NO_ADOPTED_CONTEXT")
                    + " observedStatusScope=AVAILABLE_ONLY");
        } else {
            try {
                var result = entitlement.listMailbox(new EntitlementService.MailboxRequest(
                        new PlayerId(uuid.toString()), adopted.get()));
                if (result != null && result.errorCode() == FuguErrorCode.OK) {
                    var entries = new ArrayList<>(result.entries() == null ? List.of() : result.entries());
                    entries.sort(Comparator.comparing(e -> String.valueOf(e.entitlementId())));
                    sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                            + " mailbox: apiOk=true errorCode=OK observedStatusScope=AVAILABLE_ONLY count="
                            + entries.size());
                    for (var entry : entries) {
                        sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                                + " mailboxEntry: entitlementId=" + entry.entitlementId()
                                + " status=" + entry.status() + " type=" + entry.entitlementType()
                                + " payloadSha256=" + sha256Hex(entry.payloadJson() == null ? "" : entry.payloadJson())
                                + " mailboxRight=created recipientClaimed=false");
                    }
                } else {
                    sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                            + " mailbox: apiOk=false errorCode="
                            + (result == null ? "NULL_RESULT" : String.valueOf(result.errorCode()))
                            + " observedStatusScope=AVAILABLE_ONLY");
                }
            } catch (RuntimeException e) {
                sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                        + " mailbox: apiOk=false errorCode=EXCEPTION observedStatusScope=AVAILABLE_ONLY");
            }
        }
        // Trader projection for this player.
        var trader = ctx.traderService();
        if (trader == null) {
            sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                    + " trader: apiOk=false errorCode=UNAVAILABLE");
        } else {
            try {
                var playerId = new PlayerId(uuid.toString());
                boolean unlocked = trader.isUnlocked(playerId, "blocks");
                var unlockedSet = trader.unlockedTraders(playerId);
                var state = trader.get(playerId, "blocks");
                sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                        + " trader: apiOk=true blocksUnlocked=" + unlocked
                        + " unlocked=" + (unlockedSet == null ? List.of() : new ArrayList<>(unlockedSet).stream().sorted().toList())
                        + " reputation=" + (state == null ? "UNAVAILABLE" : state.reputation()));
            } catch (RuntimeException e) {
                sender.sendMessage("tv verify admin-diag core-business-snapshot player=" + playerName
                        + " trader: apiOk=false errorCode=EXCEPTION");
            }
        }
    }

    // ---------------- helpers ----------------

    /**
     * Builds one fresh 4-point authorization snapshot. Callable only off the
     * main thread: it performs the balance read and the control-status read
     * (deploymentId/controlEpoch/state==ACTIVE 3-point match). Connection and
     * catalog-generation are really compared against the captured values;
     * reserved deployment/epoch default to the freshly adopted context unless
     * the caller captured a reservation to compare against.
     */
    private TvPurchaseService.AuthContext buildAuth(VerifyContext ctx, TvCommand.TvSender sender,
            UUID recipient, long requiredMinor, int freeSlots, boolean payloadPreverified,
            boolean catalogMatches, String reservedDeploymentId, Long reservedControlEpoch,
            String capturedConnectionId, boolean quoteNotExpired) {
        ControlContext adoptedCtx = adoptedFromStatus(ctx);
        long balance = -1L;
        var bridge = ctx.economyBridge();
        if (bridge != null && adoptedCtx != null && recipient != null) {
            try {
                var result = bridge.getBalance(new PlayerId(recipient.toString()),
                        new CurrencyId(ctx.currencyId()), adoptedCtx);
                if (result != null && result.errorCode() == FuguErrorCode.OK && result.balance().isPresent()) {
                    balance = result.balance().get().amountMinor();
                }
            } catch (RuntimeException ignored) {
                balance = -1L;
            }
        }
        String nowConnection = recipient == null ? "" : ctx.connectionIdOf(recipient);
        boolean connectionMatches = capturedConnectionId != null && !capturedConnectionId.isBlank()
                && capturedConnectionId.equals(nowConnection);
        var builder = TvPurchaseService.AuthContext.builder()
                .online(sender != null && sender.online())
                .connectionMatches(connectionMatches)
                .gateValidMain(gateValidMain(ctx))
                .controlActive(adoptedCtx != null)
                .currencyMatches(ctx.currencyMatches())
                .traderUnlocked(ctx.traderUnlocked(recipient))
                .balanceMinor(balance)
                .requiredMinor(requiredMinor)
                .freeSlots(freeSlots)
                .catalogMatches(catalogMatches)
                .quoteNotExpired(quoteNotExpired)
                .recipientUuid(recipient)
                .deliveryAmountMinor(0L)
                .payloadPreverified(payloadPreverified);
        if (adoptedCtx != null) {
            builder.adopted(adoptedCtx.deploymentId().value(), adoptedCtx.controlEpoch());
            if (reservedDeploymentId != null) {
                builder.reserved(reservedDeploymentId, reservedControlEpoch);
            } else {
                builder.reserved(adoptedCtx.deploymentId().value(), adoptedCtx.controlEpoch());
            }
        } else if (reservedDeploymentId != null) {
            builder.reserved(reservedDeploymentId, reservedControlEpoch);
        }
        return builder.build();
    }

    /** Evicts every expired quote so the map can never grow without bound. */
    private void evictExpiredQuotes(long nowMs) {
        quotes.values().removeIf(q -> q.expiresAtMs() < nowMs);
    }

    /**
     * Stores one quote after evicting expired entries and enforcing
     * {@link #MAX_QUOTES}: at the bound the earliest-expiring quote is dropped
     * first, so outstanding quotes stay bounded at all times.
     */
    private void putQuote(VerifyContext ctx, Quote quote) {
        // Serialized on the quotes map itself: expired-eviction, the bound
        // check/oldest-drop loop and the put are one atomic block, so racing
        // quote issuances can never push the map past MAX_QUOTES.
        synchronized (quotes) {
            evictExpiredQuotes(ctx.nowMs());
            while (quotes.size() >= MAX_QUOTES) {
                Quote oldest = null;
                for (Quote candidate : quotes.values()) {
                    if (oldest == null || candidate.expiresAtMs() < oldest.expiresAtMs()
                            || (candidate.expiresAtMs() == oldest.expiresAtMs()
                                    && candidate.createdSeq() < oldest.createdSeq())) {
                        oldest = candidate;
                    }
                }
                if (oldest == null) {
                    break;
                }
                quotes.remove(oldest.quoteId(), oldest);
            }
            quotes.put(quote.quoteId(), quote);
        }
    }

    /** Fresh catalog-generation match for purchase points 3/4 (recomputed per call site). */
    private boolean catalogMatchesNow(VerifyContext ctx, Quote quote) {
        return quote.catalogGeneration() != null
                && quote.catalogGeneration().equals(ctx.catalogGeneration());
    }

    /** Fresh quote-expiry check for purchase points 3/4 (recomputed per call site). */
    private boolean quoteNotExpiredNow(VerifyContext ctx, Quote quote) {
        return ctx.nowMs() <= quote.expiresAtMs();
    }

    private Map<String, Object> loadOrderRow(VerifyContext ctx, String orderId) {
        try {
            var rows = ctx.purchaseService().database().query(
                    "SELECT * FROM tv_orders WHERE stable_order_id=?", orderId);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private void runAsync(VerifyContext ctx, Runnable task) {
        Executor exec = ctx.asyncExecutor();
        if (exec == null) {
            task.run();
        } else {
            exec.execute(task);
        }
    }

    private static void sendOrderNotFound(TvCommand.TvSender sender) {
        sender.sendMessage("tv verify order: not found");
    }

    private static String termsFingerprint(TvFurnitureSpec spec, long unitPriceMinor,
            String currencyId, int currencyScale) {
        return sha256Hex(spec.skuId() + "|" + currencyId + "|" + currencyScale + "|"
                + unitPriceMinor + "|" + spec.sizeType().name());
    }

    static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            return "";
        }
    }

    private static String str(Map<String, Object> row, String col) {
        Object v = row == null ? null : row.get(col);
        return v == null ? "" : String.valueOf(v);
    }

    private static long lng(Map<String, Object> row, String col) {
        Object v = row == null ? null : row.get(col);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    // Referenced to keep the control-status type visible in this compilation unit's
    // documentation surface (status equality is asserted via adoptedContext lines).
    @SuppressWarnings("unused")
    private static Class<?> controlStatusType() {
        return ControlPlaneService.StatusResult.class;
    }
}

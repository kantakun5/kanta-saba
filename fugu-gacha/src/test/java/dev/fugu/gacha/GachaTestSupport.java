package dev.fugu.gacha;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

/** Shared test doubles and Bukkit server proxy helpers for fugu-gacha safety tests. */
final class GachaTestSupport {
    private static final Field SERVER_FIELD = resolveServerField();

    private GachaTestSupport() {}

    static final class ServerHandle implements AutoCloseable {
        private final Server previous;
        private final Map<Class<?>, RegisteredServiceProvider<?>> services = new ConcurrentHashMap<>();
        private final Map<UUID, Player> onlinePlayers = new ConcurrentHashMap<>();
        private final Map<UUID, World> worldsById = new ConcurrentHashMap<>();
        private final Map<String, World> worldsByName = new ConcurrentHashMap<>();
        private final Map<String, Plugin> pluginsByName = new ConcurrentHashMap<>();
        private final List<Runnable> timerTasks = new ArrayList<>();
        private final Server server;

        ServerHandle() {
            ServicesManager servicesManager = stubServicesManager();
            BukkitScheduler scheduler = stubScheduler();
            PluginManager pluginManager = stubPluginManager();
            Messenger messenger = proxy(Messenger.class, (m, a) -> null);
            this.server =
                    proxy(
                            Server.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getServicesManager" -> servicesManager;
                                        case "getScheduler" -> scheduler;
                                        case "getPluginManager" -> pluginManager;
                                        case "getMessenger" -> messenger;
                                        case "getLogger" -> Logger.getLogger("test-server");
                                        case "getPlayer" -> {
                                            if (args.length == 1 && args[0] instanceof UUID id) {
                                                yield onlinePlayers.get(id);
                                            }
                                            yield null;
                                        }
                                        case "getOfflinePlayer" -> {
                                            UUID id = args[0] instanceof UUID u ? u : UUID.randomUUID();
                                            yield proxy(
                                                    OfflinePlayer.class,
                                                    (om, oa) ->
                                                            switch (om.getName()) {
                                                                case "getUniqueId" -> id;
                                                                case "getName" -> "Offline-" + id.toString().substring(0, 4);
                                                                default -> null;
                                                            });
                                        }
                                        case "getOnlinePlayers" -> new ArrayList<>(onlinePlayers.values());
                                        case "getWorld" -> {
                                            if (args.length == 1 && args[0] instanceof UUID id) {
                                                yield worldsById.get(id);
                                            }
                                            if (args.length == 1 && args[0] instanceof String name) {
                                                yield worldsByName.get(name);
                                            }
                                            yield null;
                                        }
                                        case "broadcast" -> 0;
                                        default -> null;
                                    });
            try {
                this.previous = (Server) SERVER_FIELD.get(null);
                SERVER_FIELD.set(null, server);
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException("Cannot install test Bukkit.server", ex);
            }
        }

        Server server() {
            return server;
        }

        <T> void registerService(Class<T> type, T provider, Plugin plugin) {
            services.put(type, new RegisteredServiceProvider<>(type, provider, ServicePriority.Normal, plugin));
        }

        void registerPlayer(Player player) {
            onlinePlayers.put(player.getUniqueId(), player);
        }

        void unregisterPlayer(UUID playerId) {
            onlinePlayers.remove(playerId);
        }

        void registerWorld(World world) {
            worldsById.put(world.getUID(), world);
            worldsByName.put(world.getName(), world);
        }

        void registerPlugin(String name, Plugin plugin) {
            pluginsByName.put(name, plugin);
        }

        List<Runnable> timerTasks() {
            return List.copyOf(timerTasks);
        }

        @Override
        public void close() {
            try {
                SERVER_FIELD.set(null, previous);
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException("Cannot restore Bukkit.server", ex);
            }
        }

        @SuppressWarnings("unchecked")
        private ServicesManager stubServicesManager() {
            return proxy(
                    ServicesManager.class,
                    (method, args) ->
                            switch (method.getName()) {
                                case "getRegistration" -> services.get(args[0]);
                                case "register" -> {
                                    services.put(
                                            (Class<?>) args[0],
                                            new RegisteredServiceProvider<>(
                                                    (Class<Object>) args[0],
                                                    args[1],
                                                    (ServicePriority) args[2 + 1],
                                                    (Plugin) args[2]));
                                    yield null;
                                }
                                case "isProvidedFor" -> services.containsKey(args[0]);
                                default -> null;
                            });
        }

        private BukkitScheduler stubScheduler() {
            return proxy(
                    BukkitScheduler.class,
                    (method, args) ->
                            switch (method.getName()) {
                                case "runTask", "runTaskAsynchronously" -> {
                                    if (args.length >= 2 && args[1] instanceof Runnable task) {
                                        task.run();
                                    }
                                    yield dummyTask();
                                }
                                case "runTaskLater", "runTaskLaterAsynchronously" -> dummyTask();
                                case "runTaskTimer", "runTaskTimerAsynchronously" -> {
                                    if (args.length >= 2 && args[1] instanceof Runnable task) {
                                        timerTasks.add(task);
                                    }
                                    yield dummyTask();
                                }
                                default -> null;
                            });
        }

        private PluginManager stubPluginManager() {
            return proxy(
                    PluginManager.class,
                    (method, args) ->
                            switch (method.getName()) {
                                case "getPlugin" -> pluginsByName.get(args[0]);
                                default -> null;
                            });
        }

        private static BukkitTask dummyTask() {
            return proxy(BukkitTask.class, (m, a) -> "isCancelled".equals(m.getName()) ? false : null);
        }
    }

    static Plugin stubPlugin(File dataFolder, YamlConfiguration config, Server server) {
        Logger logger = Logger.getLogger("fugu-gacha-test");
        return proxy(
                Plugin.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getDataFolder" -> dataFolder;
                            case "getConfig" -> config;
                            case "getLogger" -> logger;
                            case "getServer" -> server;
                            case "getName", "namespace" -> "fugugacha";
                            case "isEnabled" -> true;
                            default -> null;
                        });
    }

    static final class StubItemStack extends ItemStack {
        private final Material material;
        private int amount;
        private ItemMeta meta;

        StubItemStack(Material material, int amount, ItemMeta meta) {
            super();
            this.material = material;
            this.amount = amount;
            this.meta = meta;
        }

        @Override
        public Material getType() {
            return material;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public int getMaxStackSize() {
            return material.getMaxStackSize();
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            this.meta = itemMeta;
            return true;
        }

        @Override
        public boolean isSimilar(ItemStack other) {
            if (other == null || other.getType() != material) {
                return false;
            }
            if (hasItemMeta() != other.hasItemMeta()) {
                return false;
            }
            if (!hasItemMeta()) {
                return true;
            }
            String r1 = GachaTicketPdc.readRarityName(this).orElse("");
            String r2 = GachaTicketPdc.readRarityName(other).orElse("");
            return r1.equals(r2);
        }

        @Override
        public ItemStack clone() {
            return new StubItemStack(material, amount, meta);
        }
    }

    static ItemStack stubItem(Material material, int amount) {
        return new StubItemStack(material, amount, null);
    }

    static ItemStack stubTicket(GachaTicketItems.Rarity rarity, int amount) {
        Map<NamespacedKey, Object> pdcMap = new HashMap<>();
        pdcMap.put(GachaTicketItems.RARITY_KEY, rarity.name());
        pdcMap.put(GachaTicketItems.IDENTITY_KEY, rarity.itemId());
        PersistentDataContainer pdc = stubPdc(pdcMap);
        ItemMeta meta =
                proxy(
                        ItemMeta.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "getEnchants" -> Map.<Enchantment, Integer>of();
                                    default -> null;
                                });
        return new StubItemStack(Material.PAPER, amount, meta);
    }

    static GachaPendingStore.ItemCodec stubItemCodec() {
        return new GachaPendingStore.ItemCodec() {
            @Override
            public void write(ConfigurationSection section, String key, ItemStack stack) {
                section.set(key + ".material", stack.getType().name());
                section.set(key + ".amount", stack.getAmount());
                Optional<String> rarity = GachaTicketPdc.readRarityName(stack);
                section.set(key + ".ticketRarity", rarity.orElse(null));
            }

            @Override
            public ItemStack read(ConfigurationSection section, String key) {
                ConfigurationSection sub = section.getConfigurationSection(key);
                if (sub == null) {
                    return null;
                }
                String matRaw = sub.getString("material");
                int amount = sub.getInt("amount", 1);
                if (matRaw == null) {
                    return null;
                }
                String ticketRarity = sub.getString("ticketRarity");
                if (ticketRarity != null) {
                    return stubTicket(GachaTicketItems.Rarity.valueOf(ticketRarity), amount);
                }
                return stubItem(Material.valueOf(matRaw), amount);
            }
        };
    }

    static PersistentDataContainer stubPdc(Map<NamespacedKey, Object> backing) {
        return proxy(
                PersistentDataContainer.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "set" -> {
                                backing.put((NamespacedKey) args[0], args[2]);
                                yield null;
                            }
                            case "remove" -> {
                                backing.remove(args[0]);
                                yield null;
                            }
                            case "get" -> backing.get(args[0]);
                            case "has" -> backing.containsKey(args[0]);
                            case "getKeys" -> new HashSet<>(backing.keySet());
                            default -> null;
                        });
    }

    static final class TestPlayer {
        final UUID uuid;
        final String name;
        final ItemStack[] storage = new ItemStack[36];
        ItemStack[] diskStorage = new ItemStack[36];
        final Map<NamespacedKey, Object> pdcMap = new HashMap<>();
        Map<NamespacedKey, Object> diskPdc = new HashMap<>();
        final List<String> messages = new ArrayList<>();
        final Player player;
        final PlayerInventory inventory;
        boolean online = true;
        boolean dead = false;
        boolean saveDataFail = false;
        int saveDataCalls = 0;
        World world;
        Location location;
        Entity vehicle;
        Pose pose = Pose.STANDING;
        GameMode gameMode = GameMode.SURVIVAL;

        TestPlayer(UUID uuid, String name) {
            this.uuid = uuid;
            this.name = name;
            PersistentDataContainer pdc = stubPdc(pdcMap);
            this.inventory =
                    proxy(
                            PlayerInventory.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getStorageContents" -> storage.clone();
                                        case "getContents" -> storage.clone();
                                        case "getItem" -> {
                                            if (args[0] instanceof Integer idx) {
                                                yield idx >= 0 && idx < storage.length ? storage[idx] : null;
                                            }
                                            if (args[0] == EquipmentSlot.HAND) {
                                                yield storage[0];
                                            }
                                            yield null;
                                        }
                                        case "setItem" -> {
                                            if (args[0] instanceof Integer idx && idx >= 0 && idx < storage.length) {
                                                storage[idx] = (ItemStack) args[1];
                                            } else if (args[0] == EquipmentSlot.HAND) {
                                                storage[0] = (ItemStack) args[1];
                                            }
                                            yield null;
                                        }
                                        case "addItem" -> addItems((ItemStack[]) args[0]);
                                        case "removeItem" -> removeItems((ItemStack[]) args[0]);
                                        default -> null;
                                    });
            this.player =
                    proxy(
                            Player.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getUniqueId" -> this.uuid;
                                        case "getName" -> this.name;
                                        case "isOnline" -> this.online;
                                        case "isDead" -> this.dead;
                                        case "getInventory" -> this.inventory;
                                        case "getPersistentDataContainer" -> pdc;
                                        case "getWorld" -> this.world;
                                        case "getLocation" -> this.location;
                                        case "isInsideVehicle" -> this.vehicle != null;
                                        case "getVehicle" -> this.vehicle;
                                        case "leaveVehicle" -> {
                                            boolean had = this.vehicle != null;
                                            this.vehicle = null;
                                            yield had;
                                        }
                                        case "getPose" -> this.pose;
                                        case "getGameMode" -> this.gameMode;
                                        case "saveData" -> {
                                            saveDataCalls++;
                                            if (saveDataFail) {
                                                throw new IllegalStateException("simulated saveData failure");
                                            }
                                            flushDisk();
                                            yield null;
                                        }
                                        case "sendMessage" -> {
                                            if (args.length > 0 && args[0] instanceof String s) {
                                                messages.add(s);
                                            }
                                            yield null;
                                        }
                                        default -> null;
                                    });
        }

        void flushDisk() {
            diskStorage = new ItemStack[36];
            for (int i = 0; i < 36; i++) {
                diskStorage[i] = storage[i] == null ? null : storage[i].clone();
            }
            diskPdc = new HashMap<>(pdcMap);
        }

        /** Discards un-flushed in-memory inventory & PDC, keeping only what saveData() flushed. */
        TestPlayer simulateCrashRestart() {
            TestPlayer restarted = new TestPlayer(uuid, name);
            restarted.world = this.world;
            restarted.location = this.location;
            for (int i = 0; i < 36; i++) {
                restarted.storage[i] = diskStorage[i] == null ? null : diskStorage[i].clone();
                restarted.diskStorage[i] = diskStorage[i] == null ? null : diskStorage[i].clone();
            }
            restarted.pdcMap.putAll(diskPdc);
            restarted.diskPdc.putAll(diskPdc);
            return restarted;
        }

        void fillAllSlots(Material mat) {
            for (int i = 0; i < storage.length; i++) {
                storage[i] = stubItem(mat, mat.getMaxStackSize());
            }
            flushDisk();
        }

        void clearSlots() {
            for (int i = 0; i < storage.length; i++) {
                storage[i] = null;
            }
            flushDisk();
        }

        int countMaterial(Material mat) {
            int total = 0;
            for (ItemStack slot : storage) {
                if (slot != null && slot.getType() == mat) {
                    total += slot.getAmount();
                }
            }
            return total;
        }

        private HashMap<Integer, ItemStack> addItems(ItemStack... items) {
            HashMap<Integer, ItemStack> leftover = new HashMap<>();
            for (int k = 0; k < items.length; k++) {
                ItemStack src = items[k];
                if (src == null || src.getType().isAir()) {
                    continue;
                }
                int remaining = src.getAmount();
                int max = src.getMaxStackSize();
                for (int i = 0; i < storage.length && remaining > 0; i++) {
                    if (storage[i] != null && storage[i].isSimilar(src) && storage[i].getAmount() < max) {
                        int add = Math.min(remaining, max - storage[i].getAmount());
                        storage[i].setAmount(storage[i].getAmount() + add);
                        remaining -= add;
                    }
                }
                for (int i = 0; i < storage.length && remaining > 0; i++) {
                    if (storage[i] == null || storage[i].getType().isAir()) {
                        int add = Math.min(remaining, max);
                        ItemStack copy = src.clone();
                        copy.setAmount(add);
                        storage[i] = copy;
                        remaining -= add;
                    }
                }
                if (remaining > 0) {
                    ItemStack rem = src.clone();
                    rem.setAmount(remaining);
                    leftover.put(k, rem);
                }
            }
            return leftover;
        }

        private HashMap<Integer, ItemStack> removeItems(ItemStack... items) {
            HashMap<Integer, ItemStack> notRemoved = new HashMap<>();
            for (int k = 0; k < items.length; k++) {
                ItemStack target = items[k];
                if (target == null || target.getType().isAir()) {
                    continue;
                }
                int remaining = target.getAmount();
                for (int i = 0; i < storage.length && remaining > 0; i++) {
                    if (storage[i] != null && storage[i].isSimilar(target)) {
                        int take = Math.min(remaining, storage[i].getAmount());
                        int left = storage[i].getAmount() - take;
                        storage[i] = left <= 0 ? null : storage[i];
                        if (storage[i] != null) {
                            storage[i].setAmount(left);
                        }
                        remaining -= take;
                    }
                }
                if (remaining > 0) {
                    ItemStack rem = target.clone();
                    rem.setAmount(remaining);
                    notRemoved.put(k, rem);
                }
            }
            return notRemoved;
        }
    }

    static World stubWorld(UUID uid, String name) {
        return proxy(
                World.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getUID" -> uid;
                            case "getName" -> name;
                            case "getBlockAt" -> {
                                if (args.length == 3) {
                                    yield stubBlock(
                                            (World) null, (Integer) args[0], (Integer) args[1], (Integer) args[2]);
                                }
                                yield null;
                            }
                            default -> null;
                        });
    }

    static World stubBlockWorld(UUID uid, String name) {
        World[] holder = new World[1];
        World world =
                proxy(
                        World.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getUID" -> uid;
                                    case "getName" -> name;
                                    case "getBlockAt" -> {
                                        if (args.length == 3) {
                                            yield stubBlock(
                                                    holder[0],
                                                    (Integer) args[0],
                                                    (Integer) args[1],
                                                    (Integer) args[2]);
                                        }
                                        yield null;
                                    }
                                    default -> null;
                                });
        holder[0] = world;
        return world;
    }

    static Block stubBlock(World world, int x, int y, int z) {
        return proxy(
                Block.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getWorld" -> world;
                            case "getX" -> x;
                            case "getY" -> y;
                            case "getZ" -> z;
                            case "getLocation" -> new Location(world, x, y, z);
                            case "getRelative" -> {
                                if (args.length == 1 && args[0] instanceof BlockFace face) {
                                    yield stubBlock(
                                            world,
                                            x + face.getModX(),
                                            y + face.getModY(),
                                            z + face.getModZ());
                                }
                                if (args.length == 3) {
                                    yield stubBlock(
                                            world,
                                            x + (Integer) args[0],
                                            y + (Integer) args[1],
                                            z + (Integer) args[2]);
                                }
                                yield null;
                            }
                            case "getType" -> Material.DARK_OAK_STAIRS;
                            default -> null;
                        });
    }

    static ArmorStand stubArmorStand(
            World world, Location loc, List<Entity> passengers, boolean[] validFlag) {
        return proxy(
                ArmorStand.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getWorld" -> world;
                            case "getLocation" -> loc.clone();
                            case "isValid" -> validFlag[0];
                            case "getPassengers" -> List.copyOf(passengers);
                            case "removePassenger" -> {
                                passengers.remove(args[0]);
                                yield true;
                            }
                            case "remove" -> {
                                validFlag[0] = false;
                                passengers.clear();
                                yield null;
                            }
                            default -> null;
                        });
    }

    static final class TestControlPlane implements ControlPlaneService {
        boolean active = true;
        ControlContext ctx = new ControlContext(new DeploymentId("test-deployment"), 1L);

        @Override
        public AdoptResult adoptContract(AdoptRequest request) {
            return AdoptResult.ok(ctx, CoreLocalState.ACTIVE);
        }

        @Override
        public StatusResult status() {
            if (!active) {
                return new StatusResult(FuguErrorCode.MAINTENANCE_REQUIRED, CoreLocalState.MAINTENANCE, Optional.empty());
            }
            return new StatusResult(FuguErrorCode.OK, CoreLocalState.ACTIVE, Optional.of(ctx));
        }
    }

    static final class TestCurrencyService implements CurrencyService {
        static final class HoldState {
            final OperationId opId;
            final PlayerId buyer;
            final PlayerId seller;
            final Money amount;
            final String reason;
            String status = "HELD";
            String settlementIdem;

            HoldState(OperationId opId, PlayerId buyer, PlayerId seller, Money amount, String reason) {
                this.opId = opId;
                this.buyer = buyer;
                this.seller = seller;
                this.amount = amount;
                this.reason = reason;
            }
        }

        final Map<String, Long> balances = new ConcurrentHashMap<>();
        final Map<String, HoldState> holds = new LinkedHashMap<>();
        final Map<String, PostingResult> idemResults = new ConcurrentHashMap<>();
        final List<HoldRequest> holdCalls = new ArrayList<>();
        final List<CaptureRequest> captureCalls = new ArrayList<>();
        final List<ReleaseRequest> releaseCalls = new ArrayList<>();
        final List<TransferRequest> transferCalls = new ArrayList<>();

        Supplier<CompletableFuture<PostingResult>> holdOverride;
        int holdFailuresRemaining = 0;
        FuguErrorCode holdFailCode = FuguErrorCode.INTERNAL;
        int captureFailuresRemaining = 0;
        FuguErrorCode captureFailCode = FuguErrorCode.INTERNAL;
        boolean forceCaptureReplay = false;
        int releaseFailuresRemaining = 0;
        FuguErrorCode releaseFailCode = FuguErrorCode.INTERNAL;
        int transferFailuresRemaining = 0;
        FuguErrorCode transferFailCode = FuguErrorCode.QUEUE_FULL;
        boolean offline = false;

        void setBalance(UUID playerId, long minor) {
            balances.put(playerId.toString(), minor);
        }

        long balance(UUID playerId) {
            return balances.getOrDefault(playerId.toString(), 0L);
        }

        void seedOpenHold(String opId, UUID buyer, UUID seller, long amountMinor, String reason) {
            holds.put(
                    opId,
                    new HoldState(
                            new OperationId(opId),
                            new PlayerId(buyer.toString()),
                            new PlayerId(seller.toString()),
                            Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId("fugu_coin"), amountMinor),
                            reason));
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(Money.ofMinor(request.currencyId(), balance(UUID.fromString(request.playerId().value()))));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            return PostingResult.committed(new OperationId(UUID.randomUUID().toString()), false);
        }

        @Override
        public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
            holdCalls.add(request);
            if (holdOverride != null) {
                return holdOverride.get();
            }
            if (offline) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
            }
            if (holdFailuresRemaining > 0) {
                holdFailuresRemaining--;
                return CompletableFuture.completedFuture(PostingResult.error(holdFailCode));
            }
            PostingResult existing = idemResults.get("hold:" + request.idempotencyKey().value());
            if (existing != null) {
                return CompletableFuture.completedFuture(
                        PostingResult.ok(existing.operationId().orElseThrow(), existing.status().orElseThrow(), true));
            }
            long bal = balances.getOrDefault(request.buyerId().value(), 0L);
            if (bal < request.amount().amountMinor()) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(request.buyerId().value(), bal - request.amount().amountMinor());
            OperationId opId = new OperationId("op-" + UUID.randomUUID());
            holds.put(
                    opId.value(),
                    new HoldState(opId, request.buyerId(), request.sellerId(), request.amount(), request.reason()));
            PostingResult res = PostingResult.held(opId, false);
            idemResults.put("hold:" + request.idempotencyKey().value(), res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            captureCalls.add(request);
            if (offline) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
            }
            if (captureFailuresRemaining > 0) {
                captureFailuresRemaining--;
                return CompletableFuture.completedFuture(PostingResult.error(captureFailCode));
            }
            HoldState hold = holds.get(request.holdOperationId().value());
            if (hold == null) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.NOT_FOUND));
            }
            if ("CAPTURED".equals(hold.status)) {
                if (request.idempotencyKey().value().equals(hold.settlementIdem)) {
                    return CompletableFuture.completedFuture(PostingResult.committed(hold.opId, true));
                }
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT));
            }
            if (!"HELD".equals(hold.status)) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            hold.status = "CAPTURED";
            hold.settlementIdem = request.idempotencyKey().value();
            balances.merge(hold.seller.value(), hold.amount.amountMinor(), Long::sum);
            return CompletableFuture.completedFuture(PostingResult.committed(hold.opId, forceCaptureReplay));
        }

        @Override
        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
            releaseCalls.add(request);
            if (offline) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
            }
            if (releaseFailuresRemaining > 0) {
                releaseFailuresRemaining--;
                return CompletableFuture.completedFuture(PostingResult.error(releaseFailCode));
            }
            HoldState hold = holds.get(request.holdOperationId().value());
            if (hold == null) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.NOT_FOUND));
            }
            if ("RELEASED".equals(hold.status)) {
                if (request.idempotencyKey().value().equals(hold.settlementIdem)) {
                    return CompletableFuture.completedFuture(PostingResult.released(hold.opId, true));
                }
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT));
            }
            if (!"HELD".equals(hold.status)) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            hold.status = "RELEASED";
            hold.settlementIdem = request.idempotencyKey().value();
            balances.merge(hold.buyer.value(), hold.amount.amountMinor(), Long::sum);
            return CompletableFuture.completedFuture(PostingResult.released(hold.opId, false));
        }

        @Override
        public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
            transferCalls.add(request);
            if (offline) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
            }
            if (transferFailuresRemaining > 0) {
                transferFailuresRemaining--;
                return CompletableFuture.completedFuture(PostingResult.error(transferFailCode));
            }
            PostingResult existing = idemResults.get("tx:" + request.idempotencyKey().value());
            if (existing != null) {
                return CompletableFuture.completedFuture(
                        PostingResult.committed(existing.operationId().orElseThrow(), true));
            }
            OperationId opId = new OperationId("tx-" + UUID.randomUUID());
            balances.merge(request.fromPlayerId().value(), -request.amount().amountMinor(), Long::sum);
            balances.merge(request.toPlayerId().value(), request.amount().amountMinor(), Long::sum);
            PostingResult res = PostingResult.committed(opId, false);
            idemResults.put("tx:" + request.idempotencyKey().value(), res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public List<OpenHold> listOpenHolds(PlayerId buyerId, ControlContext controlContext) {
            if (offline) {
                throw new IllegalStateException("Core offline");
            }
            List<OpenHold> out = new ArrayList<>();
            for (HoldState h : holds.values()) {
                if ("HELD".equals(h.status) && h.buyer.equals(buyerId)) {
                    out.add(new OpenHold(h.opId, h.buyer, h.seller, h.amount, h.reason));
                }
            }
            return out;
        }
    }

    static <T> T proxy(Class<T> type, BiFunction<Method, Object[], Object> handler) {
        InvocationHandler invocation =
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "toString" -> "Test" + type.getSimpleName();
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> null;
                        };
                    }
                    Object res = handler.apply(method, args == null ? new Object[0] : args);
                    return res != null ? res : defaultValue(method.getReturnType());
                };
        return type.cast(
                Proxy.newProxyInstance(
                        GachaTestSupport.class.getClassLoader(), new Class<?>[] {type}, invocation));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    private static Field resolveServerField() {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot access Bukkit.server", ex);
        }
    }
}

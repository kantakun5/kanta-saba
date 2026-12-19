package dev.fugu.villager;

import dev.fugu.api.trader.TraderEquipmentProvider;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;

/**
 * Live {@link TraderEquipmentProvider} registry (B-238 design §3.2).
 *
 * <p>Resolves the seven allowlisted provider plugins (Lounge/Fishing/Market/TV → {@code blocks},
 * Potions → {@code potion}, Cooking → {@code food}, Combat → {@code weapons}) through the Bukkit
 * {@code ServicesManager} only — no module ever depends on another provider module directly.
 * Provider epochs mirror the Core-owned {@code CoreOperationControlRegistry} algorithm (first
 * activation = 1, activation flip = +1, invalidation = +1 inactive) by observing the same
 * register/unregister events the Core plugin observes; catalog generations bump on every
 * snapshot refresh/invalidation so stale quotes fail Phase C.
 */
public final class TraderEquipmentRegistry implements Listener {

    /** Fixed seven-provider allowlist: providerId -> owning traderId (design §3.2, B-234b-2 TV). */
    public static final Map<String, String> PROVIDER_TRADER_ALLOWLIST =
            Map.of(
                    "fugu-lounge", "blocks",
                    "fugu-fishing", "blocks",
                    "fugu-market", "blocks",
                    "fugu-potions", "potion",
                    "fugu-cooking", "food",
                    "fugu-combat", "weapons",
                    "fugu-tv", "blocks");

    /** Expected Bukkit plugin names per providerId (identity check at registration). */
    private static final Map<String, String> PROVIDER_PLUGIN_NAMES =
            Map.of(
                    "fugu-lounge", "FuguLounge",
                    "fugu-fishing", "FuguFishing",
                    "fugu-market", "FuguMarket",
                    "fugu-potions", "FuguPotions",
                    "fugu-cooking", "FuguCooking",
                    "fugu-combat", "FuguCombat",
                    "fugu-tv", "FuguTv");

    public record ProviderSnapshot(
            TraderEquipmentProvider provider,
            Map<String, TraderEquipmentProvider.EquipmentOffer> offersByStableKey,
            long providerRegEpoch,
            long catalogGeneration,
            boolean active) {}

    private final Object lock = new Object();
    private final Map<String, ProviderSnapshot> snapshots = new LinkedHashMap<>();
    private final Map<String, Long> providerEpochs = new LinkedHashMap<>();
    private final Map<String, Long> catalogGenerations = new LinkedHashMap<>();
    private final Map<String, Boolean> providerActive = new LinkedHashMap<>();

    public TraderEquipmentRegistry() {}

    // -------------------------------------------------------------------------------------------------
    // Bukkit service events (production path)
    // -------------------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServiceRegister(ServiceRegisterEvent event) {
        var registration = event.getProvider();
        if (registration == null || registration.getService() != TraderEquipmentProvider.class) {
            return;
        }
        if (registration.getProvider() instanceof TraderEquipmentProvider provider) {
            applyRegistration(provider, registration.getPlugin());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServiceUnregister(ServiceUnregisterEvent event) {
        var registration = event.getProvider();
        if (registration == null || registration.getService() != TraderEquipmentProvider.class) {
            return;
        }
        if (registration.getProvider() instanceof TraderEquipmentProvider provider) {
            String providerId = safeProviderId(provider);
            if (providerId != null) {
                invalidateLocal(providerId);
            }
        }
    }

    /** Startup/enable-time adoption of already-registered providers (event-order independent). */
    public void refreshFromServicesManager(ServicesManager services) {
        if (services == null) {
            return;
        }
        for (var registration : services.getRegistrations(TraderEquipmentProvider.class)) {
            if (registration.getProvider() instanceof TraderEquipmentProvider provider) {
                applyRegistration(provider, registration.getPlugin());
            }
        }
    }

    /**
     * Registration path with Bukkit identity checks: the registering plugin must be the expected
     * enabled plugin and share the provider implementation's class loader.
     */
    public void applyRegistration(TraderEquipmentProvider provider, Plugin plugin) {
        if (provider == null) {
            return;
        }
        String providerId = safeProviderId(provider);
        if (providerId == null || !PROVIDER_TRADER_ALLOWLIST.containsKey(providerId)) {
            return;
        }
        if (plugin != null) {
            String expectedName = PROVIDER_PLUGIN_NAMES.get(providerId);
            if (!plugin.isEnabled()
                    || (expectedName != null && !expectedName.equals(plugin.getName()))
                    || plugin.getClass().getClassLoader()
                            != provider.getClass().getClassLoader()) {
                return;
            }
        }
        refreshSnapshot(List.of(provider));
    }

    // -------------------------------------------------------------------------------------------------
    // Snapshot management
    // -------------------------------------------------------------------------------------------------

    /**
     * Replaces the validated snapshot for the given providers. Unknown providers, trader
     * mismatches, and duplicate stableKeys are excluded (duplicates invalidate every provider
     * offering the colliding key). Also used by unit tests with fake providers (no Bukkit
     * plugin checks).
     */
    public void refreshSnapshot(Collection<TraderEquipmentProvider> providers) {
        synchronized (lock) {
            Map<String, TraderEquipmentProvider> byId = new LinkedHashMap<>();
            if (providers != null) {
                for (TraderEquipmentProvider provider : providers) {
                    String providerId = provider == null ? null : safeProviderId(provider);
                    if (providerId == null || !PROVIDER_TRADER_ALLOWLIST.containsKey(providerId)) {
                        continue;
                    }
                    byId.put(providerId, provider);
                }
            }

            // Validate catalogs and collect stableKey owners for duplicate detection.
            Map<String, List<String>> ownersByKey = new LinkedHashMap<>();
            Map<String, Map<String, TraderEquipmentProvider.EquipmentOffer>> validated =
                    new LinkedHashMap<>();
            for (Map.Entry<String, TraderEquipmentProvider> entry : byId.entrySet()) {
                String providerId = entry.getKey();
                String expectedTrader = PROVIDER_TRADER_ALLOWLIST.get(providerId);
                Map<String, TraderEquipmentProvider.EquipmentOffer> offers = new LinkedHashMap<>();
                boolean valid = true;
                List<TraderEquipmentProvider.EquipmentOffer> catalog;
                try {
                    catalog = entry.getValue().catalogOffers();
                } catch (RuntimeException ex) {
                    catalog = null;
                    valid = false;
                }
                if (catalog == null) {
                    valid = false;
                    catalog = List.of();
                }
                for (TraderEquipmentProvider.EquipmentOffer offer : catalog) {
                    if (offer == null
                            || !providerId.equals(offer.providerId())
                            || !expectedTrader.equals(offer.traderId())
                            || offer.stableKey() == null
                            || offer.stableKey().isBlank()
                            || offer.bundleAmount() != 1
                            || offer.maxOrderQty() != 1
                            || offer.priceMinor() < 1L
                            || offer.priceMinor()
                                    > dev.fugu.api.trader.TraderEquipmentService
                                            .MAX_EQUIPMENT_PRICE_MINOR) {
                        valid = false;
                        continue;
                    }
                    if (offers.putIfAbsent(offer.stableKey(), offer) != null) {
                        valid = false;
                    }
                    ownersByKey.computeIfAbsent(offer.stableKey(), k -> new ArrayList<>()).add(providerId);
                }
                if (valid) {
                    validated.put(providerId, Map.copyOf(offers));
                }
            }

            Set<String> duplicatedProviders = new LinkedHashSet<>();
            for (List<String> owners : ownersByKey.values()) {
                if (owners.size() > 1) {
                    duplicatedProviders.addAll(owners);
                }
            }

            for (Map.Entry<String, TraderEquipmentProvider> entry : byId.entrySet()) {
                String providerId = entry.getKey();
                boolean valid = validated.containsKey(providerId) && !duplicatedProviders.contains(providerId);
                long epoch = nextEpochOnActivation(providerId);
                long generation = catalogGenerations.getOrDefault(providerId, 0L) + 1L;
                catalogGenerations.put(providerId, generation);
                providerEpochs.put(providerId, epoch);
                providerActive.put(providerId, valid);
                snapshots.put(
                        providerId,
                        new ProviderSnapshot(
                                entry.getValue(),
                                valid ? validated.get(providerId) : Map.of(),
                                epoch,
                                generation,
                                valid));
            }
        }
    }

    /**
     * Local half of catalog invalidation (design §3.2): immediate in-memory lock — the provider
     * becomes inactive with a bumped epoch before any durable sweep runs. The coordinator calls
     * {@code OperationAuthorizationService.invalidateProvider} for the Core half and sweeps the
     * durable quote rows asynchronously.
     */
    public void invalidateLocal(String providerId) {
        if (providerId == null) {
            return;
        }
        synchronized (lock) {
            long epoch = providerEpochs.getOrDefault(providerId, 0L) + 1L;
            providerEpochs.put(providerId, epoch);
            providerActive.put(providerId, false);
            catalogGenerations.put(providerId, catalogGenerations.getOrDefault(providerId, 0L) + 1L);
            ProviderSnapshot prev = snapshots.get(providerId);
            if (prev != null) {
                snapshots.put(
                        providerId,
                        new ProviderSnapshot(
                                prev.provider(),
                                Map.of(),
                                epoch,
                                catalogGenerations.get(providerId),
                                false));
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Reads (lock-light snapshots)
    // -------------------------------------------------------------------------------------------------

    public Optional<ProviderSnapshot> snapshot(String providerId) {
        synchronized (lock) {
            ProviderSnapshot snap = snapshots.get(providerId);
            return snap != null && snap.active() ? Optional.of(snap) : Optional.empty();
        }
    }

    public Optional<TraderEquipmentProvider.EquipmentOffer> findOffer(String providerId, String stableKey) {
        return snapshot(providerId)
                .map(snap -> snap.offersByStableKey().get(stableKey))
                .filter(offer -> offer != null);
    }

    public boolean isProviderActive(String providerId) {
        synchronized (lock) {
            return Boolean.TRUE.equals(providerActive.get(providerId))
                    && snapshots.get(providerId) != null
                    && snapshots.get(providerId).active();
        }
    }

    /** Core-mirroring provider epoch (0 when never registered). */
    public long providerEpoch(String providerId) {
        synchronized (lock) {
            return providerEpochs.getOrDefault(providerId, 0L);
        }
    }

    public long catalogGeneration(String providerId) {
        synchronized (lock) {
            return catalogGenerations.getOrDefault(providerId, 0L);
        }
    }

    /**
     * All active offers owned by one trader, sorted by stableKey for a deterministic shelf
     * order shared by the Companion snapshot, the classic GUI, and search slot indices.
     */
    public List<TraderEquipmentProvider.EquipmentOffer> offersForTrader(String traderId) {
        if (traderId == null) {
            return List.of();
        }
        List<TraderEquipmentProvider.EquipmentOffer> out = new ArrayList<>();
        for (ProviderSnapshot snapshot : activeSnapshots().values()) {
            for (TraderEquipmentProvider.EquipmentOffer offer : snapshot.offersByStableKey().values()) {
                if (traderId.equals(offer.traderId())) {
                    out.add(offer);
                }
            }
        }
        out.sort(java.util.Comparator.comparing(TraderEquipmentProvider.EquipmentOffer::stableKey));
        return List.copyOf(out);
    }

    /** Offers whose stableKey is not already represented by a legacy shelf section (dedup 0). */
    public static List<TraderEquipmentProvider.EquipmentOffer> unrepresentedOffers(
            Collection<TraderEquipmentProvider.EquipmentOffer> offers,
            Collection<String> representedStableKeys) {
        if (offers == null || offers.isEmpty()) {
            return List.of();
        }
        Set<String> represented =
                representedStableKeys == null ? Set.of() : new LinkedHashSet<>(representedStableKeys);
        List<TraderEquipmentProvider.EquipmentOffer> out = new ArrayList<>();
        for (TraderEquipmentProvider.EquipmentOffer offer : offers) {
            if (offer != null && !represented.contains(offer.stableKey())) {
                out.add(offer);
            }
        }
        return List.copyOf(out);
    }

    /** Cooking utensils still shown in the legacy cooking section (not shadowed by registry). */
    public static List<String> displayedCookingUtensils(
            boolean cookingIncluded,
            boolean cookingAvailable,
            Collection<String> allUtensilIds,
            Collection<TraderEquipmentProvider.EquipmentOffer> registryOffersForTrader) {
        if (!cookingIncluded || !cookingAvailable || allUtensilIds == null) {
            return List.of();
        }
        Set<String> registryKeys = new LinkedHashSet<>();
        if (registryOffersForTrader != null) {
            for (TraderEquipmentProvider.EquipmentOffer offer : registryOffersForTrader) {
                if (offer != null) {
                    registryKeys.add(offer.stableKey());
                }
            }
        }
        List<String> out = new ArrayList<>();
        for (String utensilId : allUtensilIds) {
            if (utensilId != null
                    && !registryKeys.contains(CookingSoftDep.equipmentStableKey(utensilId))) {
                out.add(utensilId);
            }
        }
        return List.copyOf(out);
    }

    /** Canonical display names for the 24 equipment SKUs (design §2.1); fallback humanizes. */
    public static String equipmentDisplayName(String stableKey) {
        if (stableKey == null || stableKey.isBlank()) {
            return "";
        }
        return switch (stableKey) {
            case "EQ:fugu-lounge:billiards" -> "ビリヤード台";
            case "EQ:fugu-lounge:darts" -> "ダーツボード";
            case "EQ:fugu-lounge:card_table" -> "カード卓";
            case "EQ:fugu-lounge:poker_table" -> "ポーカー卓";
            case "EQ:fugu-lounge:roulette_table" -> "ルーレット卓";
            case "EQ:fugu-lounge:blackjack_table" -> "ブラックジャック卓";
            case "EQ:fugu-lounge:life_game_table" -> "フグ人生ゲーム卓";
            case "EQ:fugu-fishing:aquarium" -> "ガラス水槽キット";
            case "EQ:fugu-fishing:gyotaku" -> "魚拓フレーム";
            case "EQ:fugu-market:board_1x1" -> "壁掛け株価ボード（1×1）";
            case "EQ:fugu-market:board_2x2" -> "壁掛け株価ボード（2×2）";
            case "EQ:fugu-market:board_6x2" -> "壁掛け株価ボード（6×2）";
            case "EQ:fugu-market:board_2x6" -> "壁掛け株価ボード（2×6）";
            case "EQ:fugu-market:board_4x4" -> "壁掛け株価ボード（4×4）";
            case "EQ:fugu-potions:alchemy_cauldron" -> "禁断の錬金炉";
            case "EQ:fugu-cooking:iron_skillet" -> "鉄フライパン";
            case "EQ:fugu-cooking:cutting_board" -> "檜まな板＆包丁台";
            case "EQ:fugu-cooking:stone_oven" -> "れんが石窯オーブン";
            case "EQ:fugu-cooking:cafe_counter" -> "喫茶・スイーツ台";
            case "EQ:fugu-cooking:smoker_hearth" -> "囲炉裏・燻製器";
            case "EQ:fugu-combat:training_dummy" -> "訓練かかし";
            case "EQ:fugu-tv:tv_small_1x1" -> "Fugu TV 1x1";
            case "EQ:fugu-tv:tv_wide_3x2" -> "Fugu TV 3x2";
            case "EQ:fugu-tv:tv_theater_4x3" -> "Fugu TV 4x3";
            default -> {
                int colon = stableKey.lastIndexOf(':');
                String token = colon >= 0 ? stableKey.substring(colon + 1) : stableKey;
                yield token.replace('_', ' ');
            }
        };
    }

    /** Immutable copy of the currently active provider snapshots. */
    public Map<String, ProviderSnapshot> activeSnapshots() {
        synchronized (lock) {
            Map<String, ProviderSnapshot> out = new LinkedHashMap<>();
            for (Map.Entry<String, ProviderSnapshot> entry : snapshots.entrySet()) {
                if (entry.getValue().active()) {
                    out.put(entry.getKey(), entry.getValue());
                }
            }
            return Map.copyOf(out);
        }
    }

    private long nextEpochOnActivation(String providerId) {
        Long prev = providerEpochs.get(providerId);
        if (prev == null) {
            return 1L;
        }
        boolean wasActive = Boolean.TRUE.equals(providerActive.get(providerId));
        return wasActive ? prev : prev + 1L;
    }

    private static String safeProviderId(TraderEquipmentProvider provider) {
        try {
            String id = provider.providerId();
            return id == null ? null : id.trim().toLowerCase(Locale.ROOT);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}

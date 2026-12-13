package dev.fugu.discord.hub.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.FuguIdentityLookupService.IdentityLookupStatus;
import dev.fugu.api.map.FuguIdentityLookupService.MinecraftIdentityResolution;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.PersonId;
import dev.fugu.contracts.ids.PrincipalId;
import dev.fugu.discord.hub.link.AllowlistDiscordLinkSource;
import dev.fugu.discord.hub.presence.PresenceBridge;
import dev.fugu.identity.IdentityRegistry;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiscordHubIdentityLookupServiceTest {
    @TempDir Path temp;

    private static final String DISCORD_1 = "606298990576664596";
    private static final String DISCORD_2 = "706298990576664597";

    @Test
    void resolvesLinkedUnlinkedNotInGuildBannedAndUnavailableStates() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id1.db"))) {
            UUID mcUuid = UUID.fromString("11111111-1111-1111-1111-111111111111");
            PersonId person = new PersonId("person-1");
            registry.bind(LinkIdentityAdopter.mcPrincipal(mcUuid), person);
            registry.bind(LinkIdentityAdopter.discordPrincipal(DISCORD_1), person);

            AllowlistDiscordLinkSource linkSource = new AllowlistDiscordLinkSource();
            linkSource.put(mcUuid, DISCORD_1);

            AtomicReference<Optional<Boolean>> guildState =
                    new AtomicReference<>(Optional.of(true));
            Set<UUID> bannedUuids = ConcurrentHashMap.newKeySet();
            Map<String, UUID> reverseMap = new ConcurrentHashMap<>();
            reverseMap.put(DISCORD_1, mcUuid);

            DiscordHubIdentityLookupService service =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> linkSource,
                            id -> guildState.get(),
                            id -> Optional.ofNullable(reverseMap.get(id)),
                            id -> Optional.of("AliceDisplay"),
                            bannedUuids::contains,
                            uuid -> Optional.of("AliceMc"),
                            () -> 1_700_000_000_000L,
                            Logger.getLogger("lookup-test-1"));

            // Linked
            MinecraftIdentityResolution linked = service.resolveMinecraftByDiscordId(DISCORD_1);
            assertEquals(IdentityLookupStatus.LINKED, linked.status());
            assertEquals(Optional.of(mcUuid), linked.mcUuid());
            assertEquals(Optional.of("AliceMc"), linked.mcName());
            assertEquals(Optional.of(DISCORD_1), linked.discordId());
            assertEquals(Optional.of("AliceDisplay"), linked.discordName());
            assertTrue(service.trackedMcUuids().contains(mcUuid));

            // Invalid / blank snowflake -> UNLINKED
            assertEquals(
                    IdentityLookupStatus.UNLINKED,
                    service.resolveMinecraftByDiscordId(null).status());
            assertEquals(
                    IdentityLookupStatus.UNLINKED,
                    service.resolveMinecraftByDiscordId("   ").status());
            assertEquals(
                    IdentityLookupStatus.UNLINKED,
                    service.resolveMinecraftByDiscordId("abc123").status());

            // Banned -> BANNED
            bannedUuids.add(mcUuid);
            MinecraftIdentityResolution banned = service.resolveMinecraftByDiscordId(DISCORD_1);
            assertEquals(IdentityLookupStatus.BANNED, banned.status());
            assertEquals(Optional.of(mcUuid), banned.mcUuid());
            assertEquals(Optional.of(DISCORD_1), banned.discordId());
            bannedUuids.remove(mcUuid);

            // Not in guild -> NOT_IN_GUILD
            guildState.set(Optional.of(false));
            assertEquals(
                    IdentityLookupStatus.NOT_IN_GUILD,
                    service.resolveMinecraftByDiscordId(DISCORD_1).status());
            assertFalse(service.isGuildMember(DISCORD_1));

            // JDA absent / guild check empty -> UNAVAILABLE
            guildState.set(Optional.empty());
            assertEquals(
                    IdentityLookupStatus.UNAVAILABLE,
                    service.resolveMinecraftByDiscordId(DISCORD_1).status());
            assertFalse(service.isGuildMember(DISCORD_1));

            // Fail-closed after unlink even if IdentityRegistry still holds stale rows
            guildState.set(Optional.of(true));
            assertTrue(service.isGuildMember(DISCORD_1));
            AllowlistDiscordLinkSource emptySource = new AllowlistDiscordLinkSource();
            reverseMap.clear();
            DiscordHubIdentityLookupService afterUnlink =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> emptySource,
                            id -> Optional.of(true),
                            id -> Optional.empty(),
                            id -> Optional.of("AliceDisplay"),
                            uuid -> false,
                            uuid -> Optional.of("AliceMc"),
                            System::currentTimeMillis,
                            Logger.getLogger("lookup-test-1b"));
            MinecraftIdentityResolution staleRejected =
                    afterUnlink.resolveMinecraftByDiscordId(DISCORD_1);
            assertEquals(IdentityLookupStatus.UNLINKED, staleRejected.status());
            assertTrue(staleRejected.mcUuid().isEmpty());
        }
    }

    @Test
    void detectsConflictsAcrossRegistryLinkSourceAndReverseLookup() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id2.db"))) {
            UUID mc1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
            UUID mc2 = UUID.fromString("22222222-2222-2222-2222-222222222222");
            UUID mc3 = UUID.fromString("33333333-3333-3333-3333-333333333333");

            // Person with two mc:* principals -> CONFLICT
            PersonId multiMc = new PersonId("person-multi-mc");
            registry.bind(LinkIdentityAdopter.discordPrincipal(DISCORD_1), multiMc);
            registry.bind(LinkIdentityAdopter.mcPrincipal(mc1), multiMc);
            registry.bind(LinkIdentityAdopter.mcPrincipal(mc2), multiMc);

            DiscordHubIdentityLookupService multiService =
                    new DiscordHubIdentityLookupService(
                            registry,
                            AllowlistDiscordLinkSource::new,
                            id -> Optional.of(true),
                            id -> Optional.of(mc1),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("lookup-test-conflict-1"));
            assertEquals(
                    IdentityLookupStatus.CONFLICT,
                    multiService.resolveMinecraftByDiscordId(DISCORD_1).status());

            // Single mc:*, but DiscordLinkSource points to another Discord ID -> CONFLICT
            PersonId singleMc = new PersonId("person-single-mc");
            registry.bind(LinkIdentityAdopter.discordPrincipal(DISCORD_2), singleMc);
            registry.bind(LinkIdentityAdopter.mcPrincipal(mc3), singleMc);
            AllowlistDiscordLinkSource mismatchSource = new AllowlistDiscordLinkSource();
            mismatchSource.put(mc3, DISCORD_1);

            DiscordHubIdentityLookupService sourceMismatchService =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> mismatchSource,
                            id -> Optional.of(true),
                            id -> Optional.of(mc3),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("lookup-test-conflict-2"));
            assertEquals(
                    IdentityLookupStatus.CONFLICT,
                    sourceMismatchService.resolveMinecraftByDiscordId(DISCORD_2).status());

            // Unregistered discord ID in registry, but discordToMc points to mc1 already bound to another person -> CONFLICT
            String unregisteredDiscord = "806298990576664598";
            AllowlistDiscordLinkSource matchingUnregSource = new AllowlistDiscordLinkSource();
            matchingUnregSource.put(mc1, unregisteredDiscord);
            DiscordHubIdentityLookupService unregConflict =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> matchingUnregSource,
                            id -> Optional.of(true),
                            id -> Optional.of(mc1),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("lookup-test-conflict-3"));
            assertEquals(
                    IdentityLookupStatus.CONFLICT,
                    unregConflict.resolveMinecraftByDiscordId(unregisteredDiscord).status());

            // Unregistered discord ID with fresh MC UUID -> LINKED
            UUID mcFresh = UUID.fromString("44444444-4444-4444-4444-444444444444");
            AllowlistDiscordLinkSource freshSource = new AllowlistDiscordLinkSource();
            freshSource.put(mcFresh, unregisteredDiscord);
            DiscordHubIdentityLookupService freshLinked =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> freshSource,
                            id -> Optional.of(true),
                            id -> Optional.of(mcFresh),
                            id -> Optional.of("FreshUser"),
                            uuid -> false,
                            uuid -> Optional.of("FreshMc"),
                            System::currentTimeMillis,
                            Logger.getLogger("lookup-test-fresh"));
            MinecraftIdentityResolution res =
                    freshLinked.resolveMinecraftByDiscordId(unregisteredDiscord);
            assertEquals(IdentityLookupStatus.LINKED, res.status());
            assertEquals(Optional.of(mcFresh), res.mcUuid());
        }
    }

    @Test
    void reverseDiscordLookupBanFailClosedAndBoundedTrackedSet() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id3.db"))) {
            UUID mcFromSource = UUID.fromString("11111111-1111-1111-1111-111111111111");
            UUID mcFromRegistry = UUID.fromString("22222222-2222-2222-2222-222222222222");
            UUID mcMultiDiscord = UUID.fromString("33333333-3333-3333-3333-333333333333");

            String discord3 = "806298990576664598";
            String discord4 = "906298990576664599";

            PersonId regOnlyPerson = new PersonId("person-reg-only");
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.mcPrincipal(mcFromRegistry), regOnlyPerson));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(DISCORD_2), regOnlyPerson));

            PersonId multiDiscordPerson = new PersonId("person-multi-dc");
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(
                            LinkIdentityAdopter.mcPrincipal(mcMultiDiscord), multiDiscordPerson));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(discord3), multiDiscordPerson));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(discord4), multiDiscordPerson));

            AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
            source.put(mcFromSource, DISCORD_1);
            // Also put mcFromRegistry -> DISCORD_1? No, leave absent to test registry fallback.

            AtomicBoolean throwBan = new AtomicBoolean(false);
            DiscordHubIdentityLookupService service =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> source,
                            id -> Optional.of(true),
                            id -> Optional.empty(),
                            id -> Optional.empty(),
                            uuid -> {
                                if (throwBan.get()) {
                                    throw new IllegalStateException("ban db error");
                                }
                                return false;
                            },
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("lookup-test-3"));

            // Public SPI fails closed when live DiscordLinkSource lacks the UUID (never falls back to IdentityRegistry).
            assertEquals(Optional.of(DISCORD_1), service.resolveDiscordByMinecraftUuid(mcFromSource));
            assertTrue(service.trackedMcUuids().contains(mcFromSource));
            assertEquals(Optional.empty(), service.resolveDiscordByMinecraftUuid(mcFromRegistry));
            assertEquals(Optional.empty(), service.resolveDiscordByMinecraftUuid(mcMultiDiscord));
            assertEquals(Optional.empty(), service.resolveDiscordByMinecraftUuid(null));

            // Internal revocation helper retains single-binding IdentityRegistry fallback.
            assertEquals(Optional.of(DISCORD_1), service.findDiscordIdForRevocation(mcFromSource));
            assertEquals(Optional.of(DISCORD_2), service.findDiscordIdForRevocation(mcFromRegistry));
            assertEquals(Optional.empty(), service.findDiscordIdForRevocation(mcMultiDiscord));

            // Ban check fail-closed & non-banned observer invocation
            AtomicInteger nonBannedNotifications = new AtomicInteger();
            service.setNonBannedObserver(uuid -> nonBannedNotifications.incrementAndGet());
            assertFalse(service.isMinecraftBanned(null));
            assertFalse(service.isMinecraftBanned(mcFromSource));
            assertEquals(1, nonBannedNotifications.get());
            throwBan.set(true);
            assertTrue(service.isMinecraftBanned(mcFromSource));
            assertEquals(1, nonBannedNotifications.get());

            // Bounded tracked UUID set (<= 1024)
            for (int i = 0; i < 1100; i++) {
                service.trackMcUuid(UUID.randomUUID());
            }
            assertEquals(
                    DiscordHubIdentityLookupService.MAX_TRACKED_MC_UUIDS,
                    service.trackedMcUuids().size());
        }
    }

    @Test
    void concurrentLookupsAreThreadSafeOnSharedSqliteRegistry() throws Exception {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id-concurrent.db"))) {
            List<UUID> uuids = new ArrayList<>();
            List<String> discords = new ArrayList<>();
            AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
            Map<String, UUID> reverse = new ConcurrentHashMap<>();
            for (int i = 0; i < 16; i++) {
                UUID mc = UUID.randomUUID();
                String dc = String.format("6062989905766645%02d", i);
                PersonId person = new PersonId("person-" + i);
                registry.bind(LinkIdentityAdopter.mcPrincipal(mc), person);
                registry.bind(LinkIdentityAdopter.discordPrincipal(dc), person);
                source.put(mc, dc);
                reverse.put(dc, mc);
                uuids.add(mc);
                discords.add(dc);
            }

            DiscordHubIdentityLookupService service =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> source,
                            id -> Optional.of(true),
                            id -> Optional.ofNullable(reverse.get(id)),
                            id -> Optional.of("User-" + id.substring(16)),
                            uuid -> false,
                            uuid -> Optional.of("Mc-" + uuid.toString().substring(0, 6)),
                            System::currentTimeMillis,
                            Logger.getLogger("lookup-test-concurrent"));

            int threads = 8;
            int iterations = 40;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Throwable> errors = new CopyOnWriteArrayList<>();
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                futures.add(
                        pool.submit(
                                () -> {
                                    try {
                                        start.await(5, TimeUnit.SECONDS);
                                        for (int iter = 0; iter < iterations; iter++) {
                                            int idx = (tid + iter) % uuids.size();
                                            MinecraftIdentityResolution r =
                                                    service.resolveMinecraftByDiscordId(
                                                            discords.get(idx));
                                            assertEquals(IdentityLookupStatus.LINKED, r.status());
                                            assertEquals(Optional.of(uuids.get(idx)), r.mcUuid());
                                            assertEquals(
                                                    Optional.of(discords.get(idx)),
                                                    service.resolveDiscordByMinecraftUuid(
                                                            uuids.get(idx)));
                                        }
                                    } catch (Throwable ex) {
                                        errors.add(ex);
                                    }
                                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
            pool.shutdownNow();
            assertTrue(errors.isEmpty(), () -> "Concurrent errors: " + errors);
        }
    }

    @Test
    void resolveDiscordByMinecraftUuidFailsClosedOnUnlinkConflictsAndNullLinkSource() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id-rev-fc.db"))) {
            UUID mc1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
            UUID mc2 = UUID.fromString("22222222-2222-2222-2222-222222222222");
            UUID mcDiffPerson = UUID.fromString("33333333-3333-3333-3333-333333333333");
            UUID mcMultiMc = UUID.fromString("44444444-4444-4444-4444-444444444444");
            UUID mcMultiDc = UUID.fromString("55555555-5555-5555-5555-555555555555");
            UUID mcMalformed = UUID.fromString("66666666-6666-6666-6666-666666666666");
            String dc3 = "806298990576664598";
            String dc4 = "906298990576664599";
            String dc5 = "616298990576664501";
            String dc6 = "626298990576664502";

            AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
            source.put(mc1, DISCORD_1);
            source.put(mcDiffPerson, DISCORD_2);
            source.put(mcMultiMc, dc3);
            source.put(mcMultiDc, dc4);
            source.put(mcMalformed, dc6);

            // 1. DiscordSRV reverse mismatch -> Optional.empty()
            DiscordHubIdentityLookupService srvMismatch =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> source,
                            id -> Optional.of(true),
                            id -> DISCORD_1.equals(id) ? Optional.of(mc2) : Optional.empty(),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("rev-fc-1"));
            assertEquals(Optional.empty(), srvMismatch.resolveDiscordByMinecraftUuid(mc1));

            // 2. Null linkSource -> Optional.empty()
            DiscordHubIdentityLookupService nullSource =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> null,
                            id -> Optional.of(true),
                            id -> Optional.empty(),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("rev-fc-2"));
            assertEquals(Optional.empty(), nullSource.resolveDiscordByMinecraftUuid(mc1));

            // 3. Different person_id for mc and discord -> Optional.empty()
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.mcPrincipal(mcDiffPerson), new PersonId("p-a")));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(
                            LinkIdentityAdopter.discordPrincipal(DISCORD_2), new PersonId("p-b")));

            // 4. Multiple mc:* on same person -> Optional.empty()
            PersonId pMultiMc = new PersonId("p-multi-mc");
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.mcPrincipal(mcMultiMc), pMultiMc));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.mcPrincipal(mc2), pMultiMc));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(dc3), pMultiMc));

            // 5. Multiple discord:* on same person -> Optional.empty()
            PersonId pMultiDc = new PersonId("p-multi-dc");
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.mcPrincipal(mcMultiDc), pMultiDc));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(dc4), pMultiDc));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(dc5), pMultiDc));

            // 6. Malformed mc:* principal on same person -> Optional.empty()
            PersonId pMalformed = new PersonId("p-malformed-mc");
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.mcPrincipal(mcMalformed), pMalformed));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(new PrincipalId("mc:not-a-uuid"), pMalformed));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(dc6), pMalformed));

            DiscordHubIdentityLookupService service =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> source,
                            id -> Optional.of(true),
                            id -> Optional.empty(),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("rev-fc-3"));
            assertEquals(Optional.empty(), service.resolveDiscordByMinecraftUuid(mcDiffPerson));
            assertEquals(Optional.empty(), service.resolveDiscordByMinecraftUuid(mcMultiMc));
            assertEquals(Optional.empty(), service.resolveDiscordByMinecraftUuid(mcMultiDc));
            assertEquals(Optional.empty(), service.resolveDiscordByMinecraftUuid(mcMalformed));
            assertEquals(Optional.of(DISCORD_1), service.resolveDiscordByMinecraftUuid(mc1));
        }
    }

    @Test
    void resolveMinecraftDetectsRegistryConflictsNullLinkSourceSnowflakeBoundsAndLogMasking() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id-edge.db"))) {
            UUID mc1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
            UUID mc2 = UUID.fromString("22222222-2222-2222-2222-222222222222");
            UUID mc3 = UUID.fromString("33333333-3333-3333-3333-333333333333");
            String dcMulti = "636298990576664503";
            String dcOther = "646298990576664504";
            String dcMalformed = "656298990576664505";
            String dcNullSrc = "666298990576664506";

            // multiple_discord_principals
            PersonId pMultiDc = new PersonId("edge-multi-dc");
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(dcMulti), pMultiDc));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(dcOther), pMultiDc));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.mcPrincipal(mc1), pMultiDc));

            // malformed_mc_principal
            PersonId pMalformed = new PersonId("edge-malformed-mc");
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(dcMalformed), pMalformed));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(new PrincipalId("mc:bad-uuid"), pMalformed));

            // valid registry row for null linkSource + discordsrv_uuid_mismatch
            PersonId pValid = new PersonId("edge-valid");
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.discordPrincipal(dcNullSrc), pValid));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(LinkIdentityAdopter.mcPrincipal(mc2), pValid));

            AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
            source.put(mc1, dcMulti);
            source.put(mc2, dcNullSrc);

            DiscordHubIdentityLookupService service =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> source,
                            id -> Optional.of(true),
                            id -> dcNullSrc.equals(id) ? Optional.of(mc3) : Optional.empty(),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("edge-lookup-1"));

            MinecraftIdentityResolution multiDcRes = service.resolveMinecraftByDiscordId(dcMulti);
            assertEquals(IdentityLookupStatus.CONFLICT, multiDcRes.status());
            assertEquals("multiple_discord_principals", multiDcRes.detail());

            MinecraftIdentityResolution malformedRes =
                    service.resolveMinecraftByDiscordId(dcMalformed);
            assertEquals(IdentityLookupStatus.CONFLICT, malformedRes.status());
            assertEquals("malformed_mc_principal", malformedRes.detail());

            MinecraftIdentityResolution uuidMismatchRes =
                    service.resolveMinecraftByDiscordId(dcNullSrc);
            assertEquals(IdentityLookupStatus.CONFLICT, uuidMismatchRes.status());
            assertEquals("discordsrv_uuid_mismatch", uuidMismatchRes.detail());

            // linkSource == null && reverseUuid.isEmpty() -> UNAVAILABLE (fail-closed)
            DiscordHubIdentityLookupService nullLinkSourceService =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> null,
                            id -> Optional.of(true),
                            id -> Optional.empty(),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("edge-lookup-nullsrc"));
            MinecraftIdentityResolution nullSrcRes =
                    nullLinkSourceService.resolveMinecraftByDiscordId(dcNullSrc);
            assertEquals(IdentityLookupStatus.UNAVAILABLE, nullSrcRes.status());
            assertEquals("link_source_unavailable", nullSrcRes.detail());

            // uint64 upper bound checks
            assertTrue(DiscordHubIdentityLookupService.isValidDiscordSnowflake("18446744073709551615"));
            assertFalse(DiscordHubIdentityLookupService.isValidDiscordSnowflake("18446744073709551616"));
            assertFalse(DiscordHubIdentityLookupService.isValidDiscordSnowflake("99999999999999999999"));
            assertEquals(
                    IdentityLookupStatus.UNLINKED,
                    service.resolveMinecraftByDiscordId("18446744073709551616").status());
            assertFalse(service.isGuildMember("18446744073709551616"));

            // Exception log must mask Discord snowflake, never emit raw ID, and never attach Throwable.
            List<LogRecord> loggedRecords = new CopyOnWriteArrayList<>();
            Logger leakCheckLogger = Logger.getLogger("edge-leak-" + UUID.randomUUID());
            leakCheckLogger.setUseParentHandlers(false);
            leakCheckLogger.setLevel(Level.ALL);
            leakCheckLogger.addHandler(
                    new Handler() {
                        @Override
                        public void publish(LogRecord record) {
                            if (record != null) {
                                loggedRecords.add(record);
                            }
                        }

                        @Override
                        public void flush() {}

                        @Override
                        public void close() {}
                    });
            DiscordHubIdentityLookupService throwingService =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> source,
                            id -> {
                                throw new IllegalStateException("guild boom " + id);
                            },
                            id -> Optional.empty(),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            leakCheckLogger);
            assertEquals(
                    IdentityLookupStatus.UNAVAILABLE,
                    throwingService.resolveMinecraftByDiscordId(DISCORD_1).status());
            assertFalse(throwingService.isGuildMember(DISCORD_1));

            DiscordHubIdentityLookupService lookupThrowingService =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> source,
                            id -> Optional.of(true),
                            id -> {
                                throw new IllegalStateException("reverse boom " + id);
                            },
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            leakCheckLogger);
            assertEquals(
                    IdentityLookupStatus.UNAVAILABLE,
                    lookupThrowingService.resolveMinecraftByDiscordId(DISCORD_1).status());
            assertFalse(loggedRecords.isEmpty());
            assertTrue(loggedRecords.stream().allMatch(r -> r.getThrown() == null));
            assertTrue(
                    loggedRecords.stream()
                            .map(LogRecord::getMessage)
                            .noneMatch(msg -> msg == null || msg.contains(DISCORD_1)));
            assertTrue(
                    loggedRecords.stream()
                            .map(LogRecord::getMessage)
                            .allMatch(
                                    msg ->
                                            msg.contains(PresenceBridge.maskDiscordId(DISCORD_1))
                                                    && msg.contains("cause=IllegalStateException")));
        }
    }

    @Test
    void concurrentRegistryWritesAndLookupsAreThreadSafe() throws Exception {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id-rw-conc.db"))) {
            AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
            Map<String, UUID> reverse = new ConcurrentHashMap<>();
            DiscordHubIdentityLookupService service =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> source,
                            id -> Optional.of(true),
                            id -> Optional.ofNullable(reverse.get(id)),
                            id -> Optional.of("User"),
                            uuid -> false,
                            uuid -> Optional.of("McUser"),
                            System::currentTimeMillis,
                            Logger.getLogger("lookup-test-rw-concurrent"));

            int writers = 3;
            int readers = 5;
            int perWriter = 15;
            ExecutorService pool = Executors.newFixedThreadPool(writers + readers);
            CountDownLatch start = new CountDownLatch(1);
            List<Throwable> errors = new CopyOnWriteArrayList<>();
            List<Future<?>> futures = new ArrayList<>();
            List<String> seededDiscords = new CopyOnWriteArrayList<>();
            List<UUID> seededUuids = new CopyOnWriteArrayList<>();

            for (int w = 0; w < writers; w++) {
                final int wid = w;
                futures.add(
                        pool.submit(
                                () -> {
                                    try {
                                        start.await(5, TimeUnit.SECONDS);
                                        for (int i = 0; i < perWriter; i++) {
                                            UUID mc = UUID.randomUUID();
                                            String dc =
                                                    String.format(
                                                            "70629899057666%02d%02d", wid, i);
                                            PersonId person = new PersonId("rw-p-" + wid + "-" + i);
                                            assertEquals(
                                                    FuguErrorCode.OK,
                                                    registry.bind(
                                                            LinkIdentityAdopter.mcPrincipal(mc),
                                                            person));
                                            assertEquals(
                                                    FuguErrorCode.OK,
                                                    registry.bind(
                                                            LinkIdentityAdopter.discordPrincipal(
                                                                    dc),
                                                            person));
                                            source.put(mc, dc);
                                            reverse.put(dc, mc);
                                            seededDiscords.add(dc);
                                            seededUuids.add(mc);
                                        }
                                    } catch (Throwable ex) {
                                        errors.add(ex);
                                    }
                                }));
            }
            for (int r = 0; r < readers; r++) {
                futures.add(
                        pool.submit(
                                () -> {
                                    try {
                                        start.await(5, TimeUnit.SECONDS);
                                        for (int iter = 0; iter < 50; iter++) {
                                            for (String dc : seededDiscords) {
                                                IdentityLookupStatus status =
                                                        service.resolveMinecraftByDiscordId(dc)
                                                                .status();
                                                assertTrue(
                                                        status == IdentityLookupStatus.LINKED
                                                                || status
                                                                        == IdentityLookupStatus
                                                                                .UNLINKED);
                                            }
                                            for (UUID mc : seededUuids) {
                                                service.resolveDiscordByMinecraftUuid(mc);
                                                service.findDiscordIdForRevocation(mc);
                                            }
                                        }
                                    } catch (Throwable ex) {
                                        errors.add(ex);
                                    }
                                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(20, TimeUnit.SECONDS);
            }
            pool.shutdownNow();
            assertTrue(errors.isEmpty(), () -> "Concurrent RW errors: " + errors);
        }
    }
}

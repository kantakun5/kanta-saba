package dev.fugu.playerux.onboarding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReturnDigestServiceTest {

    private static final Logger LOG = Logger.getLogger("ReturnDigestServiceTest");
    private static final long SIX_HOURS_MS = 6L * 60L * 60L * 1000L;

    private static final ReturnDigestService.DigestContext ALL_OK =
            new ReturnDigestService.DigestContext(true, true, true, true);

    private static final class Fixture {
        final OnboardingStore store;
        final AtomicLong clock = new AtomicLong(10_000_000_000L);
        final AtomicInteger consumeCalls = new AtomicInteger();
        boolean summaryPending = true;
        int mailCount = 3;
        boolean signUnread = true;
        final ReturnDigestService service;

        Fixture(Path path) {
            store = new OnboardingStore(path, LOG);
            service =
                    new ReturnDigestService(
                            store,
                            uuid -> mailCount,
                            uuid -> summaryPending,
                            new ReturnDigestService.SignShopProbe() {
                                @Override
                                public boolean hasUnreadOfflineSales(UUID playerId) {
                                    return signUnread;
                                }

                                @Override
                                public int consumeUnreadForDigest(UUID playerId) {
                                    consumeCalls.incrementAndGet();
                                    return signUnread ? 5 : 0;
                                }
                            },
                            clock::get,
                            true,
                            6L);
        }

        UUID playerQuitAgo(long absenceMs) {
            UUID id = UUID.randomUUID();
            store.getOrCreate(id, true).setLastQuitAt(clock.get() - absenceMs);
            return id;
        }
    }

    @Test
    void sixHourBoundaryAndLinkSelection(@TempDir Path dir) {
        Fixture f = new Fixture(dir.resolve("onboarding.yml"));
        try {
            UUID exactly = f.playerQuitAgo(SIX_HOURS_MS);
            assertEquals(
                    List.of(
                            ReturnDigestService.DigestLink.MATOME,
                            ReturnDigestService.DigestLink.MAIL,
                            ReturnDigestService.DigestLink.SIGN_SHOP),
                    f.service.prepareLinks(exactly, ALL_OK));

            UUID justUnder = f.playerQuitAgo(SIX_HOURS_MS - 1L);
            assertEquals(List.of(), f.service.prepareLinks(justUnder, ALL_OK));

            UUID noQuit = UUID.randomUUID();
            f.store.getOrCreate(noQuit, true);
            assertEquals(List.of(), f.service.prepareLinks(noQuit, ALL_OK));
        } finally {
            f.store.close();
        }
    }

    @Test
    void linkTogglingByProbePermissionAndCommandPresence(@TempDir Path dir) {
        Fixture f = new Fixture(dir.resolve("onboarding.yml"));
        try {
            UUID id = f.playerQuitAgo(SIX_HOURS_MS + 1L);
            f.summaryPending = false;
            assertEquals(
                    List.of(ReturnDigestService.DigestLink.MAIL, ReturnDigestService.DigestLink.SIGN_SHOP),
                    f.service.prepareLinks(id, ALL_OK));
            f.summaryPending = true;
            // Permission or missing /matome command hides the summary link despite a pending summary.
            assertEquals(
                    List.of(ReturnDigestService.DigestLink.MAIL, ReturnDigestService.DigestLink.SIGN_SHOP),
                    f.service.prepareLinks(
                            id, new ReturnDigestService.DigestContext(false, true, true, true)));
            assertEquals(
                    List.of(ReturnDigestService.DigestLink.MAIL, ReturnDigestService.DigestLink.SIGN_SHOP),
                    f.service.prepareLinks(
                            id, new ReturnDigestService.DigestContext(true, false, true, true)));
            f.mailCount = 0;
            assertEquals(
                    List.of(ReturnDigestService.DigestLink.MATOME, ReturnDigestService.DigestLink.SIGN_SHOP),
                    f.service.prepareLinks(id, ALL_OK));
            f.signUnread = false;
            assertEquals(
                    List.of(ReturnDigestService.DigestLink.MATOME),
                    f.service.prepareLinks(id, ALL_OK));
            // Nothing available -> no message at all (empty link list).
            f.summaryPending = false;
            assertEquals(List.of(), f.service.prepareLinks(id, ALL_OK));
            // Missing commands hide their links too.
            f.summaryPending = true;
            f.mailCount = 2;
            f.signUnread = true;
            assertEquals(
                    List.of(),
                    f.service.prepareLinks(
                            id, new ReturnDigestService.DigestContext(true, true, false, false))
                            .stream().filter(l -> l != ReturnDigestService.DigestLink.MATOME).toList());
        } finally {
            f.store.close();
        }
    }

    @Test
    void signShopConsumeOnlyWhenLinkWasSent(@TempDir Path dir) {
        Fixture f = new Fixture(dir.resolve("onboarding.yml"));
        try {
            UUID id = f.playerQuitAgo(SIX_HOURS_MS);
            List<ReturnDigestService.DigestLink> links = f.service.prepareLinks(id, ALL_OK);
            assertEquals(0, f.consumeCalls.get());
            assertEquals(5, f.service.consumeSignShopIfIncluded(id, links));
            assertEquals(1, f.consumeCalls.get());
            // Without the sign-shop link the probe is never consumed.
            assertEquals(
                    0,
                    f.service.consumeSignShopIfIncluded(
                            id, List.of(ReturnDigestService.DigestLink.MAIL)));
            assertEquals(1, f.consumeCalls.get());
        } finally {
            f.store.close();
        }
    }

    @Test
    void disabledServiceNeverPreparesLinks(@TempDir Path dir) {
        OnboardingStore store = new OnboardingStore(dir.resolve("onboarding.yml"), LOG);
        try {
            AtomicLong clock = new AtomicLong(10_000_000_000L);
            ReturnDigestService disabled =
                    new ReturnDigestService(
                            store, uuid -> 9, uuid -> true,
                            new ReturnDigestService.SignShopProbe() {
                                @Override
                                public boolean hasUnreadOfflineSales(UUID playerId) {
                                    return true;
                                }

                                @Override
                                public int consumeUnreadForDigest(UUID playerId) {
                                    return 1;
                                }
                            },
                            clock::get, false, 6L);
            UUID id = UUID.randomUUID();
            store.getOrCreate(id, true).setLastQuitAt(clock.get() - SIX_HOURS_MS - 1L);
            assertEquals(List.of(), disabled.prepareLinks(id, ALL_OK));
        } finally {
            store.close();
        }
    }

    @Test
    void digestMessageHasFixedLabelsAndCommands() {
        String plain =
                PlainTextComponentSerializer.plainText()
                        .serialize(
                                ReturnDigestMessages.build(
                                        List.of(
                                                ReturnDigestService.DigestLink.MATOME,
                                                ReturnDigestService.DigestLink.MAIL,
                                                ReturnDigestService.DigestLink.SIGN_SHOP)));
        assertTrue(plain.contains("おかえりなさい！"), plain);
        assertTrue(plain.contains("[📖 不在まとめ(/matome)]"), plain);
        assertTrue(plain.contains("[📬 未受取の郵便を受け取る(/fugu claim)]"), plain);
        assertTrue(plain.contains("[🏪 看板店の売上履歴(/fugushop sales)]"), plain);
        assertEquals("/matome", ReturnDigestService.DigestLink.MATOME.command());
        assertEquals("/fugu claim", ReturnDigestService.DigestLink.MAIL.command());
        assertEquals("/fugushop sales", ReturnDigestService.DigestLink.SIGN_SHOP.command());
        assertTrue(ReturnDigestService.isLongAbsence(1_000L, 1_000L + SIX_HOURS_MS, SIX_HOURS_MS));
        assertTrue(!ReturnDigestService.isLongAbsence(0L, SIX_HOURS_MS, SIX_HOURS_MS));
    }
}

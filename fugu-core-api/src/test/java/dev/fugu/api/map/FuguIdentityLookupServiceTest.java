package dev.fugu.api.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FuguIdentityLookupServiceTest {
    private static final UUID MC = UUID.fromString("00000000-0000-0000-0000-000000000041");

    @Test
    void enumShapes() {
        assertEquals(7, FuguIdentityLookupService.IdentityLookupStatus.values().length);
        assertEquals(
                FuguIdentityLookupService.IdentityLookupStatus.LINKED,
                FuguIdentityLookupService.IdentityLookupStatus.valueOf("LINKED"));
        assertEquals(
                FuguIdentityLookupService.IdentityLookupStatus.UNAVAILABLE,
                FuguIdentityLookupService.IdentityLookupStatus.valueOf("UNAVAILABLE"));
        assertEquals(4, FuguIdentityLookupService.IdentityRevocationReason.values().length);
        assertEquals(
                FuguIdentityLookupService.IdentityRevocationReason.KICKED_CONFLICT,
                FuguIdentityLookupService.IdentityRevocationReason.valueOf("KICKED_CONFLICT"));
    }

    @Test
    void resolutionRejectsNullComponents() {
        FuguIdentityLookupService.MinecraftIdentityResolution linked =
                new FuguIdentityLookupService.MinecraftIdentityResolution(
                        FuguIdentityLookupService.IdentityLookupStatus.LINKED,
                        Optional.of(MC),
                        Optional.of("Steve"),
                        Optional.of("12345"),
                        Optional.of("steve-on-discord"),
                        "ok");
        assertEquals(Optional.of(MC), linked.mcUuid());
        assertEquals("ok", linked.detail());

        assertThrows(
                NullPointerException.class,
                () ->
                        new FuguIdentityLookupService.MinecraftIdentityResolution(
                                null, Optional.empty(), Optional.empty(), Optional.empty(),
                                Optional.empty(), "x"));
        assertThrows(
                NullPointerException.class,
                () ->
                        new FuguIdentityLookupService.MinecraftIdentityResolution(
                                FuguIdentityLookupService.IdentityLookupStatus.UNLINKED,
                                null, Optional.empty(), Optional.empty(), Optional.empty(), "x"));
        assertThrows(
                NullPointerException.class,
                () ->
                        new FuguIdentityLookupService.MinecraftIdentityResolution(
                                FuguIdentityLookupService.IdentityLookupStatus.UNLINKED,
                                Optional.empty(), null, Optional.empty(), Optional.empty(), "x"));
        assertThrows(
                NullPointerException.class,
                () ->
                        new FuguIdentityLookupService.MinecraftIdentityResolution(
                                FuguIdentityLookupService.IdentityLookupStatus.UNLINKED,
                                Optional.empty(), Optional.empty(), null, Optional.empty(), "x"));
        assertThrows(
                NullPointerException.class,
                () ->
                        new FuguIdentityLookupService.MinecraftIdentityResolution(
                                FuguIdentityLookupService.IdentityLookupStatus.UNLINKED,
                                Optional.empty(), Optional.empty(), Optional.empty(), null, "x"));
        assertThrows(
                NullPointerException.class,
                () ->
                        new FuguIdentityLookupService.MinecraftIdentityResolution(
                                FuguIdentityLookupService.IdentityLookupStatus.UNLINKED,
                                Optional.empty(), Optional.empty(), Optional.empty(),
                                Optional.empty(), null));
    }

    @Test
    void revocationListenerAndServiceStubAreUsable() {
        AtomicInteger calls = new AtomicInteger();
        List<FuguIdentityLookupService.IdentityRevocationReason> reasons = new ArrayList<>();
        FuguIdentityLookupService.IdentityRevocationListener listener =
                (mcUuid, discordId, reason, occurredAtMs) -> {
                    calls.incrementAndGet();
                    reasons.add(reason);
                };
        listener.onIdentityRevoked(
                Optional.of(MC),
                Optional.of("12345"),
                FuguIdentityLookupService.IdentityRevocationReason.BANNED,
                777L);
        assertEquals(1, calls.get());
        assertEquals(
                List.of(FuguIdentityLookupService.IdentityRevocationReason.BANNED), reasons);

        FuguIdentityLookupService.MinecraftIdentityResolution resolution =
                new FuguIdentityLookupService.MinecraftIdentityResolution(
                        FuguIdentityLookupService.IdentityLookupStatus.LINKED,
                        Optional.of(MC),
                        Optional.of("Steve"),
                        Optional.of("12345"),
                        Optional.of("steve"),
                        "ok");
        FuguIdentityLookupService service =
                new FuguIdentityLookupService() {
                    @Override
                    public MinecraftIdentityResolution resolveMinecraftByDiscordId(
                            String discordUserId) {
                        return resolution;
                    }

                    @Override
                    public Optional<String> resolveDiscordByMinecraftUuid(UUID mcUuid) {
                        return Optional.of("12345");
                    }

                    @Override
                    public boolean isGuildMember(String discordUserId) {
                        return true;
                    }

                    @Override
                    public boolean isMinecraftBanned(UUID mcUuid) {
                        return false;
                    }

                    @Override
                    public void addRevocationListener(IdentityRevocationListener listener) {}

                    @Override
                    public void removeRevocationListener(IdentityRevocationListener listener) {}
                };

        assertEquals(resolution, service.resolveMinecraftByDiscordId("12345"));
        assertEquals(Optional.of("12345"), service.resolveDiscordByMinecraftUuid(MC));
        assertTrue(service.isGuildMember("12345"));
        assertFalse(service.isMinecraftBanned(MC));
        service.addRevocationListener(listener);
        service.removeRevocationListener(listener);
    }
}

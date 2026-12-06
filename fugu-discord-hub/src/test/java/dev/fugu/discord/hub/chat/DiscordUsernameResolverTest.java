package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class DiscordUsernameResolverTest {
    @Test
    void ttlExpiryTriggersRequeryAndInvalidateClearsImmediately() {
        AtomicLong now = new AtomicLong(1_000L);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<Optional<String>> nextValue = new AtomicReference<>(Optional.of("alice"));
        DiscordUsernameResolver resolver =
                new DiscordUsernameResolver(Logger.getLogger("test"), 60_000L, now::get);
        resolver.setLookup(
                uuid -> {
                    calls.incrementAndGet();
                    return nextValue.get();
                });
        UUID id = UUID.randomUUID();

        assertEquals(Optional.of("alice"), resolver.resolve(id));
        assertEquals(1, calls.get());
        // Cached within TTL.
        now.addAndGet(30_000L);
        assertEquals(Optional.of("alice"), resolver.resolve(id));
        assertEquals(1, calls.get());

        // Expired after TTL.
        nextValue.set(Optional.of("alice_new"));
        now.addAndGet(40_000L);
        assertEquals(Optional.of("alice_new"), resolver.resolve(id));
        assertEquals(2, calls.get());

        // Invalidate forces immediate requery.
        nextValue.set(Optional.of("alice_v3"));
        resolver.invalidate(id);
        assertEquals(Optional.of("alice_v3"), resolver.resolve(id));
        assertEquals(3, calls.get());
    }

    @Test
    void negativeCacheExpiresIn15SecondsAndSnowflakesAreRejected() {
        AtomicLong now = new AtomicLong(10_000L);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<Optional<String>> nextValue =
                new AtomicReference<>(Optional.of("123456789012345678"));
        DiscordUsernameResolver resolver =
                new DiscordUsernameResolver(Logger.getLogger("test"), 600_000L, now::get);
        resolver.setLookup(
                uuid -> {
                    calls.incrementAndGet();
                    return nextValue.get();
                });
        UUID id = UUID.randomUUID();

        // Snowflake rejected and stored as negative cache for 15s.
        assertTrue(resolver.resolve(id).isEmpty());
        assertEquals(1, calls.get());
        now.addAndGet(10_000L);
        assertTrue(resolver.resolve(id).isEmpty());
        assertEquals(1, calls.get());

        // After 15s negative cache expires.
        nextValue.set(Optional.of("bob"));
        now.addAndGet(6_000L);
        assertEquals(Optional.of("bob"), resolver.resolve(id));
        assertEquals(2, calls.get());

        // Direct put of snowflake is also ignored.
        resolver.put(id, "606298990576664596");
        assertEquals(Optional.of("bob"), resolver.resolve(id));
    }

    @Test
    void zeroTtlDisablesBothPositiveAndNegativeCaching() {
        AtomicLong now = new AtomicLong(1_000L);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<Optional<String>> nextValue = new AtomicReference<>(Optional.empty());
        DiscordUsernameResolver resolver =
                new DiscordUsernameResolver(Logger.getLogger("test"), 0L, now::get);
        resolver.setLookup(
                uuid -> {
                    calls.incrementAndGet();
                    return nextValue.get();
                });
        UUID id = UUID.randomUUID();

        assertTrue(resolver.resolve(id).isEmpty());
        assertEquals(1, calls.get());

        nextValue.set(Optional.of("charlie"));
        assertEquals(Optional.of("charlie"), resolver.resolve(id));
        assertEquals(2, calls.get());

        nextValue.set(Optional.of("charlie_v2"));
        assertEquals(Optional.of("charlie_v2"), resolver.resolve(id));
        assertEquals(3, calls.get());
    }
}

package dev.fugu.tv.core.security;

import java.net.InetAddress;
import java.util.List;

/** Injectable DNS lookup used by {@link TvUrlSafety}. Implementations must not be consulted for IP literals. */
@FunctionalInterface
public interface DnsResolver {
    List<InetAddress> resolve(String hostname) throws Exception;
}

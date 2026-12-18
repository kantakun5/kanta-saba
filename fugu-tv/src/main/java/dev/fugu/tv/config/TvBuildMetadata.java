package dev.fugu.tv.config;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Build-channel metadata read from the per-JAR generated
 * {@code META-INF/fugu-tv-build.properties} (exactly one per physical JAR).
 * General JAR: {@code verify-harness-compiled=false, release-channel=wave2a-general}.
 * Verify JAR: {@code verify-harness-compiled=true, release-channel=wave2a-verify-only}.
 */
public final class TvBuildMetadata {
    public static final String RESOURCE_PATH = "/META-INF/fugu-tv-build.properties";
    public static final String CHANNEL_GENERAL = "wave2a-general";
    public static final String CHANNEL_VERIFY = "wave2a-verify-only";

    private final boolean verifyHarnessCompiled;
    private final String releaseChannel;
    private final String version;

    public TvBuildMetadata(boolean verifyHarnessCompiled, String releaseChannel, String version) {
        this.verifyHarnessCompiled = verifyHarnessCompiled;
        this.releaseChannel = releaseChannel == null || releaseChannel.isBlank() ? CHANNEL_GENERAL : releaseChannel;
        this.version = version == null || version.isBlank() ? "0.1.0-TV" : version;
    }

    public static TvBuildMetadata load() {
        Properties p = new Properties();
        try (InputStream in = TvBuildMetadata.class.getResourceAsStream(RESOURCE_PATH)) {
            if (in != null) {
                p.load(in);
            }
        } catch (IOException ignored) {
            // fall through to fail-closed general defaults
        }
        boolean compiled = Boolean.parseBoolean(p.getProperty("verify-harness-compiled", "false"));
        String channel = p.getProperty("release-channel", CHANNEL_GENERAL);
        // Channel/compiled must agree; disagreement is treated as general (fail-closed for verify features).
        if (compiled != CHANNEL_VERIFY.equals(channel)) {
            compiled = false;
            channel = CHANNEL_GENERAL;
        }
        return new TvBuildMetadata(compiled, channel, p.getProperty("version", "0.1.0-TV"));
    }

    public static TvBuildMetadata generalDefault() {
        return new TvBuildMetadata(false, CHANNEL_GENERAL, "0.1.0-TV");
    }

    public static TvBuildMetadata verifyDefault() {
        return new TvBuildMetadata(true, CHANNEL_VERIFY, "0.1.0-TV");
    }

    public boolean verifyHarnessCompiled() {
        return verifyHarnessCompiled;
    }

    public boolean isVerifyHarnessCompiled() {
        return verifyHarnessCompiled;
    }

    public String releaseChannel() {
        return releaseChannel;
    }

    public String version() {
        return version;
    }
}

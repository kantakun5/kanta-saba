package dev.fugu.blockgen.worker;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Startup configuration. The shared secret is validated by {@link WorkerSecret} before
 * construction through {@link #parse(String[])} / {@link #create}; {@link #toString()} never
 * prints it. Bind and AI endpoints are loopback-only.
 */
public record WorkerConfig(
        String bindHost,
        int port,
        String secret,
        URI aiBaseUrl,
        String aiModel,
        Path workDir,
        boolean production,
        boolean allowDevSecret) {

    public static final String DEFAULT_BIND_HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 8789;
    public static final String DEFAULT_AI_BASE_URL = "http://127.0.0.1:28895/v1";
    public static final String DEFAULT_AI_MODEL = "gemini-4-hydrogen-high";

    public WorkerConfig {
        validateBindHost(bindHost);
        if (port < 0 || port > 65535) throw new IllegalArgumentException("port out of range");
        // Always re-validate through WorkerSecret so direct construction (bypassing
        // parse()) also refuses the dev placeholder / short production secrets.
        secret = WorkerSecret.resolveOrThrow(production, secret, null, allowDevSecret);
        if (secret.isBlank()) throw new IllegalArgumentException("secret must not be blank");
        aiBaseUrl = validateAiBaseUrl(aiBaseUrl);
        if (aiModel == null || aiModel.isBlank() || aiModel.length() > 128) {
            throw new IllegalArgumentException("ai model invalid");
        }
        for (int i = 0; i < aiModel.length(); i++) {
            char c = aiModel.charAt(i);
            if (c < 0x21 || c > 0x7E) throw new IllegalArgumentException("ai model invalid");
        }
        Objects.requireNonNull(workDir, "workDir");
        workDir = WorkDirValidator.normalize(workDir);
    }

    /** Convenience constructor defaulting bind host to loopback. */
    public WorkerConfig(int port, String secret, URI aiBaseUrl, String aiModel, Path workDir, boolean production) {
        this(DEFAULT_BIND_HOST, port, secret, aiBaseUrl, aiModel, workDir, production, false);
    }

    /** Convenience constructor with explicit bind host (validated loopback-only). */
    public WorkerConfig(String bindHost, int port, String secret, URI aiBaseUrl, String aiModel,
                        Path workDir, boolean production) {
        this(bindHost, port, secret, aiBaseUrl, aiModel, workDir, production, false);
    }

    public static WorkerConfig create(
            String bindHost, int port, String secret, URI aiBaseUrl, String aiModel,
            Path workDir, boolean production) {
        return new WorkerConfig(bindHost, port, secret, aiBaseUrl, aiModel, workDir, production, false);
    }

    public static WorkerConfig parse(String[] args) {
        int port = DEFAULT_PORT;
        String inlineSecret = null;
        Path secretFile = null;
        boolean allowDev = false;
        boolean production = false;
        URI aiBaseUrl = URI.create(DEFAULT_AI_BASE_URL);
        String aiModel = DEFAULT_AI_MODEL;
        Path workDir = Path.of(System.getProperty("java.io.tmpdir"), "fugu-blockgen-worker");

        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--port" -> port = parsePort(value(args, ++i, a));
                case "--secret" -> inlineSecret = value(args, ++i, a);
                case "--secret-file" -> secretFile = parsePathValue(value(args, ++i, a));
                case "--allow-dev-secret" -> allowDev = true;
                case "--production" -> production = true;
                case "--ai-base-url" -> aiBaseUrl = parseUriValue(value(args, ++i, a));
                case "--ai-model" -> aiModel = value(args, ++i, a);
                case "--work-dir" -> workDir = parsePathValue(value(args, ++i, a));
                default -> throw new IllegalArgumentException("unknown argument");
            }
        }
        String secret = WorkerSecret.resolveOrThrow(production, inlineSecret, secretFile, allowDev);
        return new WorkerConfig(DEFAULT_BIND_HOST, port, secret, aiBaseUrl, aiModel, workDir, production, allowDev);
    }

    private static String value(String[] args, int idx, String flag) {
        if (idx >= args.length) throw new IllegalArgumentException(flag + " requires a value");
        return args[idx];
    }

    // Fixed messages only: never embed the raw argument (which may sit next to
    // secret-bearing flags) in exception text.
    private static Path parsePathValue(String raw) {
        try {
            return Path.of(raw);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("invalid path argument");
        }
    }

    private static URI parseUriValue(String raw) {
        try {
            return URI.create(raw);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid ai base url");
        }
    }

    private static int parsePort(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("port must be an integer");
        }
    }

    public static void validateBindHost(String bindHost) {
        if (bindHost == null || bindHost.isBlank()) {
            throw new IllegalArgumentException("bind host must be loopback");
        }
        try {
            InetAddress[] addrs = InetAddress.getAllByName(bindHost.trim());
            if (addrs.length == 0) {
                throw new IllegalArgumentException("bind host must be loopback");
            }
            for (InetAddress addr : addrs) {
                if (!addr.isLoopbackAddress()) {
                    throw new IllegalArgumentException("bind host must be loopback");
                }
            }
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("bind host must be loopback");
        }
    }

    /**
     * Validates/normalizes the AI bridge base URL: {@code http} scheme only, loopback host
     * only (resolved address {@code isLoopbackAddress()}), and no userinfo/query/fragment.
     */
    public static URI validateAiBaseUrl(URI uri) {
        if (uri == null) throw new IllegalArgumentException("ai base url must not be null");
        if (!"http".equals(uri.getScheme())) throw new IllegalArgumentException("ai base url must use http");
        if (uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("ai base url must not carry userinfo/query/fragment");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) throw new IllegalArgumentException("ai base url host must be loopback");
        try {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            if (addrs.length == 0) {
                throw new IllegalArgumentException("ai base url host must be loopback");
            }
            // ::1 and 127.0.0.1/localhost resolutions are loopback; 0.0.0.0 is not.
            // Every resolved address must be loopback (no mixed-resolution bypass).
            for (InetAddress addr : addrs) {
                if (!addr.isLoopbackAddress()) {
                    throw new IllegalArgumentException("ai base url host must be loopback");
                }
            }
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("ai base url host must be loopback");
        }
        String normalized = uri.toString();
        while (normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length() - 1);
        return URI.create(normalized);
    }

    public URI aiChatCompletionsUrl() {
        return URI.create(aiBaseUrl.toString() + "/chat/completions");
    }

    @Override
    public String toString() {
        return "WorkerConfig[bindHost=" + bindHost + ", port=" + port + ", secret=<redacted>"
                + ", aiBaseUrl=" + aiBaseUrl + ", aiModel=" + aiModel + ", workDir=" + workDir
                + ", production=" + production + "]";
    }
}

package dev.fugu.blockgen.worker;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A running worker instance. {@link #close()} flips readiness to not-ready first,
 * cancels in-flight work with bounded teardown, then stops HTTP and executors.
 */
public final class RunningWorker implements AutoCloseable {
    private final WorkerConfig config;
    private final BlockGenCoordinator coordinator;
    private final BlockGenWorkerServer server;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    RunningWorker(WorkerConfig config, BlockGenCoordinator coordinator, BlockGenWorkerServer server) {
        this.config = config;
        this.coordinator = coordinator;
        this.server = server;
    }

    /** Validates the work directory, builds the coordinator/server and starts listening. */
    public static RunningWorker start(WorkerConfig config, BlockAstGenerator generator) throws IOException {
        java.util.Objects.requireNonNull(config, "config");
        java.util.Objects.requireNonNull(generator, "generator");
        Path validated = WorkDirValidator.validateAndCreate(config.workDir());
        WorkerConfig effective = new WorkerConfig(
                config.bindHost(), config.port(), config.secret(), config.aiBaseUrl(),
                config.aiModel(), validated, config.production(), config.allowDevSecret(),
                config.aiEffort(), config.itemCatalog());
        BlockGenCoordinator coordinator = new BlockGenCoordinator(config.aiEffort());
        BlockGenWorkerServer server;
        try {
            server = new BlockGenWorkerServer(effective, coordinator, generator);
        } catch (IOException | RuntimeException e) {
            coordinator.close();
            throw e;
        }
        RunningWorker worker = new RunningWorker(effective, coordinator, server);
        server.start();
        return worker;
    }

    public static RunningWorker start(WorkerConfig config) throws IOException {
        return start(config, new AgLocalChatClient(config));
    }

    public WorkerConfig config() { return config; }
    public BlockGenCoordinator coordinator() { return coordinator; }
    public int port() { return server.port(); }
    public boolean isReady() { return !closed.get() && coordinator.isReady(); }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        // Readiness flips via coordinator shutdown; in-flight tasks are cancelled
        // (bounded) and HTTP exchanges are allowed to finish during server stop.
        try {
            coordinator.close();
        } finally {
            server.stop();
        }
    }
}

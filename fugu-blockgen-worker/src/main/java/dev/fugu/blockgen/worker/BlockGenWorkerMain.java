package dev.fugu.blockgen.worker;

import java.util.concurrent.CountDownLatch;

/** Entry point: {@code 127.0.0.1:8789} loopback worker with graceful JVM shutdown. */
public final class BlockGenWorkerMain {
    private BlockGenWorkerMain() {}

    public static void main(String[] args) throws Exception {
        WorkerConfig config;
        RunningWorker worker;
        try {
            config = WorkerConfig.parse(args);
            worker = RunningWorker.start(config);
        } catch (IllegalArgumentException e) {
            // Fixed message only: never echo exception text, which could be
            // derived from raw CLI argument values.
            System.err.println("FuguBlockGenWorker startup refused: invalid configuration");
            System.exit(2);
            return;
        }
        System.out.println("FuguBlockGenWorker listening on 127.0.0.1:" + worker.port());
        CountDownLatch latch = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                worker.close();
            } finally {
                latch.countDown();
            }
        }, "blockgen-worker-shutdown"));
        latch.await();
    }

    /** Test/embedding factory: starts a worker without registering JVM hooks or exiting. */
    public static RunningWorker start(WorkerConfig config, BlockAstGenerator generator) throws java.io.IOException {
        return RunningWorker.start(config, generator);
    }
}

package dev.fugu.core.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SingleWriterSqliteEngineTest {
    @TempDir Path tempDir;

    @Test
    void closeDrainsQueuedTasksBeforeClosing() throws Exception {
        Path db = tempDir.resolve("drain.db");
        String jdbc = "jdbc:sqlite:" + db.toAbsolutePath();
        SingleWriterSqliteEngine engine = new SingleWriterSqliteEngine(jdbc, 32);
        engine.submitAndJoin(() -> {
            try (Statement st = engine.connection().createStatement()) {
                st.execute("CREATE TABLE items (id INTEGER PRIMARY KEY) STRICT");
            }
            return null;
        });

        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CompletableFuture<Integer> first = engine.submit(() -> {
            firstEntered.countDown();
            assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
            return 0;
        });
        assertTrue(firstEntered.await(5, TimeUnit.SECONDS));

        List<CompletableFuture<Integer>> queued = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            int id = i;
            queued.add(engine.submit(() -> {
                try (Statement st = engine.connection().createStatement()) {
                    st.executeUpdate("INSERT INTO items(id) VALUES (" + id + ")");
                }
                return id;
            }));
        }

        Thread closer = new Thread(engine::close, "test-closer");
        closer.start();
        Thread.sleep(60);
        releaseFirst.countDown();
        closer.join(5_000);
        assertFalse(closer.isAlive());

        assertEquals(0, first.get(5, TimeUnit.SECONDS));
        for (int i = 0; i < queued.size(); i++) {
            assertEquals(i + 1, queued.get(i).get(5, TimeUnit.SECONDS));
        }

        try (Connection reader = DriverManager.getConnection(jdbc);
                Statement st = reader.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM items")) {
            assertTrue(rs.next());
            assertEquals(5, rs.getInt(1));
        }
    }

    @Test
    void submitAfterCloseFailsImmediately() {
        SingleWriterSqliteEngine engine =
                new SingleWriterSqliteEngine("jdbc:sqlite:file:closed-" + System.nanoTime() + "?mode=memory&cache=shared", 8);
        engine.close();
        CompletableFuture<String> rejected = engine.submit(() -> "never");
        assertTrue(rejected.isDone());
        ExecutionException ex = assertThrows(ExecutionException.class, () -> rejected.get(1, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, ex.getCause());
    }

    @Test
    void afterCommitRunsOnlyAfterCommitAndDiscardsOnRollback() throws Exception {
        Path db = tempDir.resolve("hooks.db");
        String jdbc = "jdbc:sqlite:" + db.toAbsolutePath();
        try (SingleWriterSqliteEngine engine = new SingleWriterSqliteEngine(jdbc, 8)) {
            engine.submitAndJoin(() -> {
                try (Statement st = engine.connection().createStatement()) {
                    st.execute("CREATE TABLE items (id INTEGER PRIMARY KEY) STRICT");
                }
                return null;
            });

            AtomicInteger committedVisibleCount = new AtomicInteger(-1);
            AtomicBoolean rollbackHookRan = new AtomicBoolean(false);

            engine.submitAndJoin(() -> {
                try (Statement st = engine.connection().createStatement()) {
                    st.executeUpdate("INSERT INTO items(id) VALUES (42)");
                }
                engine.afterCommit(() -> {
                    try (Connection reader = DriverManager.getConnection(jdbc);
                            Statement st = reader.createStatement();
                            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM items WHERE id = 42")) {
                        rs.next();
                        committedVisibleCount.set(rs.getInt(1));
                    } catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                });
                return null;
            });
            assertEquals(1, committedVisibleCount.get());

            assertThrows(IllegalStateException.class, () -> engine.submitAndJoin(() -> {
                try (Statement st = engine.connection().createStatement()) {
                    st.executeUpdate("INSERT INTO items(id) VALUES (99)");
                }
                engine.afterCommit(() -> rollbackHookRan.set(true));
                throw new IllegalStateException("boom");
            }));
            assertFalse(rollbackHookRan.get());
        }
    }

    @Test
    void afterCommitClearsThreadLocalBeforeRunningHooksAndIgnoresHookErrors() throws Exception {
        Path db = tempDir.resolve("hook-isolation.db");
        String jdbc = "jdbc:sqlite:" + db.toAbsolutePath();
        try (SingleWriterSqliteEngine engine = new SingleWriterSqliteEngine(jdbc, 8)) {
            engine.submitAndJoin(() -> {
                try (Statement st = engine.connection().createStatement()) {
                    st.execute("CREATE TABLE items (id INTEGER PRIMARY KEY) STRICT");
                }
                return null;
            });

            AtomicBoolean nestedRejected = new AtomicBoolean(false);
            AtomicBoolean secondHookRan = new AtomicBoolean(false);
            String res = engine.submitAndJoin(() -> {
                try (Statement st = engine.connection().createStatement()) {
                    st.executeUpdate("INSERT INTO items(id) VALUES (7)");
                }
                engine.afterCommit(() -> {
                    try {
                        engine.afterCommit(() -> {});
                    } catch (IllegalStateException expected) {
                        nestedRejected.set(true);
                    }
                });
                engine.afterCommit(() -> {
                    throw new AssertionError("observer error must not fail committed tx");
                });
                engine.afterCommit(() -> secondHookRan.set(true));
                return "ok";
            });
            assertEquals("ok", res);
            assertTrue(nestedRejected.get());
            assertTrue(secondHookRan.get());
        }
    }
}

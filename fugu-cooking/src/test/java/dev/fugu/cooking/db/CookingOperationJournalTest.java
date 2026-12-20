package dev.fugu.cooking.db;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import dev.fugu.cooking.FuguCookingPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-271 revised §8.1/§8.3/§8.7: operation-lifecycle journal in its own file
 * ({@code cooking-durability-ops.tsv}, header {@code FUGUCOOKOPS1}). These cases migrated
 * from the former {@code OP_*} tests in {@link DurabilityJournalPreservationTest}: revision
 * forbids {@code OP_*} lines in the legacy durability journal (an old reader/compaction
 * could erase unknown lines), so the lifecycle now lives here with fsync + readback, a
 * single writer lock, strict load (degrade + non-overwriting preservation copy, writes
 * refused), staged parent/child ops, and the distinct refund outcomes
 * {@code REFUND_PENDING} (intended, not yet sent) vs {@code DENIED/REFUND_NOT_SENT}
 * (authoritatively never sent) vs {@code UNKNOWN/REFUND_UNKNOWN} (sent, outcome unknown).
 */
class CookingOperationJournalTest {
    @TempDir
    Path temp;

    private static List<String> preservationCopies(Path opsPath) throws IOException {
        try (Stream<Path> stream = Files.list(opsPath.getParent())) {
            return stream.filter(p -> p.getFileName().toString()
                    .startsWith(opsPath.getFileName().toString() + ".corrupt-"))
                    .map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private static Path markerPath(Path opsPath) {
        return opsPath.resolveSibling(CookingOperationJournal.MARKER_FILE_NAME);
    }

    private static Path pendingPath(Path opsPath) {
        return opsPath.resolveSibling(CookingOperationJournal.PENDING_FILE_NAME);
    }

    private static Path nextPath(Path opsPath) {
        return opsPath.resolveSibling(CookingOperationJournal.NEXT_FILE_NAME);
    }

    /** Whether any sibling object (including a dangling symlink) is present at {@code path}. */
    private static boolean existsNoFollow(Path path) {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
    }

    /** Legacy c2181385 .tmp content (detection-only now; the journal never writes it). */
    private static String expectedLegacyTmpContent(long expectedSizeBefore, byte[] lineBytes)
            throws Exception {
        String hash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(lineBytes));
        return "FUGUCOOKOPS-PENDING1\t" + expectedSizeBefore + "\t" + lineBytes.length
                + "\t" + hash + "\n";
    }

    private static final String MARKER_PREFIX = CookingOperationJournal.HEADER + "-EXISTS";

    /** Fixed pending-form marker content for one attempted line (Dot 受付244d64ef). */
    private static String expectedPendingMarkerContent(String tokenOrDash,
            long expectedSizeBefore, byte[] lineBytes) throws Exception {
        String hash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(lineBytes));
        return MARKER_PREFIX + "\tPENDING1\t" + tokenOrDash + "\t" + expectedSizeBefore
                + "\t" + lineBytes.length + "\t" + hash + "\n";
    }

    /** Token field ({@code "-"} for static) of a normal-form marker text. */
    private static String markerTokenOfNormal(String normalMarkerText) {
        if ((MARKER_PREFIX + "\n").equals(normalMarkerText)) {
            return "-";
        }
        assertTrue(normalMarkerText.startsWith(MARKER_PREFIX + "\t")
                && normalMarkerText.endsWith("\n"), "normal marker form expected");
        return normalMarkerText.substring(MARKER_PREFIX.length() + 1,
                normalMarkerText.length() - 1);
    }

    /** Asserts the marker holds exactly the pending form for the line and no .tmp exists. */
    private static void assertPendingMarker(Path opsPath, String tokenOrDash,
            long expectedSizeBefore, byte[] lineBytes) throws Exception {
        assertEquals(expectedPendingMarkerContent(tokenOrDash, expectedSizeBefore, lineBytes),
                Files.readString(markerPath(opsPath), StandardCharsets.UTF_8),
                "marker must remain in pending form for the unconfirmed line");
        assertFalse(Files.exists(pendingPath(opsPath)),
                "append path must never create the legacy .tmp sibling");
    }

    /**
     * Restart fence for a leftover pending boundary (Dot 受付244d64ef: pending-form
     * marker, or a legacy .tmp trace; Dot 受付2e7a8185 P1 also a leftover .next staging
     * file): a fresh instance degrades as {@code unconfirmed-tail}, adopts no operation
     * (not even a complete tail line), refuses writes and generation, leaves journal,
     * marker, any .tmp and any .next byte-identical (presence included), keeps them
     * after close, and leaves a preservation copy equal to the current journal.
     * Expectation basis: without the durable boundary the next start could adopt a tail
     * whose confirmation was never proven.
     */
    private static void assertRestartDegradesUnconfirmedTail(Path opsPath) throws Exception {
        byte[] journalBefore = Files.readAllBytes(opsPath);
        byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
        boolean tmpExisted = Files.exists(pendingPath(opsPath));
        byte[] tmpBefore = tmpExisted ? Files.readAllBytes(pendingPath(opsPath)) : null;
        boolean nextExisted = existsNoFollow(nextPath(opsPath));
        byte[] nextBefore = nextExisted && Files.isRegularFile(nextPath(opsPath))
                && !Files.isSymbolicLink(nextPath(opsPath))
                ? Files.readAllBytes(nextPath(opsPath)) : null;
        List<String> copiesBefore = preservationCopies(opsPath);
        UUID probeOp = UUID.randomUUID();
        try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
            assertTrue(restarted.isDegraded(), "leftover pending boundary must degrade at load");
            assertEquals("unconfirmed-tail", restarted.issue());
            assertEquals(tmpExisted, restarted.pendingExistedAtLoad(),
                    "pendingExistedAtLoad reflects only the legacy .tmp trace");
            assertEquals(nextExisted, restarted.nextExistedAtLoad(),
                    "nextExistedAtLoad reflects the .next staging trace");
            assertFalse(restarted.isEstablished());
            assertEquals(-1L, restarted.generation());
            assertTrue(restarted.readOperations().isEmpty(),
                    "no operation content may be adopted while unconfirmed-tail is fenced");
            assertFalse(restarted.beginOperation(probeOp.toString(), "DELIVERY", "-", "-",
                    UUID.randomUUID().toString(), "after-unconfirmed-tail", 0L,
                    1_700_004_000_000L),
                    "beginOperation stays refused while unconfirmed-tail is fenced");
        }
        assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                "restart must not retry, truncate or rewrite the fenced journal");
        assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                "restart and close must leave the marker (pending or normal) untouched");
        assertEquals(tmpExisted, Files.exists(pendingPath(opsPath)),
                "restart must not create or delete the legacy .tmp sibling");
        if (tmpExisted) {
            assertArrayEquals(tmpBefore, Files.readAllBytes(pendingPath(opsPath)),
                    "restart and close must leave the legacy .tmp trace untouched");
        }
        assertEquals(nextExisted, existsNoFollow(nextPath(opsPath)),
                "restart must not create the .next staging file or delete a leftover one");
        if (nextBefore != null) {
            assertArrayEquals(nextBefore, Files.readAllBytes(nextPath(opsPath)),
                    "restart and close must leave a leftover .next byte-identical");
        }
        List<String> copiesAfter = preservationCopies(opsPath);
        assertTrue(copiesAfter.size() > copiesBefore.size(),
                "restart must leave a new preservation copy: " + copiesAfter);
        assertTrue(copiesAfter.stream().anyMatch(name -> {
            try {
                return Arrays.equals(journalBefore,
                        Files.readAllBytes(opsPath.resolveSibling(name)));
            } catch (IOException ex) {
                return false;
            }
        }), "a preservation copy must equal the fenced journal verbatim");
    }

    /**
     * True-first-run establishment for direct-journal fixtures (Dot監査 4482520f): a fresh
     * {@link CookingOperationJournal} no longer creates its header on first append, so direct
     * tests must durably initialize (header + OP_INIT + bound existence marker) first — the
     * same establishment {@link CookingDatabase} performs only on a proven true first run.
     * Reopens of an already-established file stay on the plain constructor (load establishes).
     */
    private static CookingOperationJournal establishedJournal(Path opsPath) {
        CookingOperationJournal journal = new CookingOperationJournal(opsPath);
        assertTrue(journal.initializeDurably(),
                "true first run must durably initialize header+INIT+marker");
        return journal;
    }

    /**
     * Fake single real handle for injection tests (Dot 受付e0986325, replacing the former
     * guard/probe fake): wraps the production Windows handle so identity, reads and writes
     * stay real, while deterministically injecting a null/throwing bound identity at
     * establishment, a different/failing same-handle identity re-read after establishment,
     * or write/flush/readback failures. It records call counts and whether {@code close()}
     * released the delegate. There is no probe: the delegate is the one handle used for
     * identity re-read, write and read-back alike.
     */
    private static final class FakeJournalHandle implements CookingOperationJournal.JournalHandle {
        private final CookingOperationJournal.JournalHandle delegate;
        private final Path path;
        private Object boundIdentity;
        private Object currentIdentityOverride;
        private boolean failCurrentIdentity;
        private boolean failBoundIdentityCall;
        private boolean failWrite;
        private boolean shortWrite;
        private boolean failFlush;
        private boolean corruptOnFlush;
        private boolean failFlushWithTruncation;
        private long truncateToOnFlushFailure;
        private boolean tamperPendingMarkerOnFlush;
        private boolean breakIdentityOnFlush;
        private boolean failReadAllAfterFlush;
        private boolean readAllFailureArmed;
        private boolean closedHandle;
        private int currentIdentityCalls;
        private int writeCalls;
        private int readAllCalls;
        private int flushCalls;

        FakeJournalHandle(CookingOperationJournal.JournalHandle delegate, Path path) {
            this.delegate = delegate;
            this.path = path;
            this.boundIdentity = delegate.boundIdentity();
        }

        void useDifferentCurrentIdentity() {
            this.currentIdentityOverride = "different-entity-identity";
        }

        void useFailingCurrentIdentity() {
            this.failCurrentIdentity = true;
        }

        void useNullBoundIdentity() {
            this.boundIdentity = null;
        }

        void useFailingBoundIdentityCall() {
            this.failBoundIdentityCall = true;
        }

        void useFailingWrite() {
            this.failWrite = true;
        }

        /** Write lands only the first half of the line, then throws (short/torn write). */
        void useShortWrite() {
            this.shortWrite = true;
        }

        void tamperPendingMarkerOnFlush() {
            this.tamperPendingMarkerOnFlush = true;
        }

        /** Same-handle identity re-read starts mismatching only after the append write. */
        void breakIdentityOnFlush() {
            this.breakIdentityOnFlush = true;
        }

        /** Read-back through this handle throws once the append flush has run. */
        void failReadAllAfterFlush() {
            this.failReadAllAfterFlush = true;
        }

        /** Flush throws after writeAt landed, leaving the complete line unflushed. */
        void useFailingFlush() {
            this.failFlush = true;
        }

        void useCorruptingFlush() {
            this.corruptOnFlush = true;
        }

        void failFlushTruncatingTo(long cut) {
            this.failFlushWithTruncation = true;
            this.truncateToOnFlushFailure = cut;
        }

        boolean isClosedHandle() {
            return closedHandle;
        }

        int currentIdentityCalls() {
            return currentIdentityCalls;
        }

        int writeCalls() {
            return writeCalls;
        }

        int readAllCalls() {
            return readAllCalls;
        }

        int flushCalls() {
            return flushCalls;
        }

        @Override
        public Object boundIdentity() {
            if (failBoundIdentityCall) {
                throw new IllegalStateException("test seam bound identity failure");
            }
            return boundIdentity;
        }

        @Override
        public Object currentIdentity() throws IOException {
            currentIdentityCalls++;
            if (failCurrentIdentity) {
                throw new IOException("test seam same-handle identity re-read failure");
            }
            return currentIdentityOverride != null
                    ? currentIdentityOverride : delegate.currentIdentity();
        }

        @Override
        public long size() throws IOException {
            return delegate.size();
        }

        @Override
        public byte[] readAll() throws IOException {
            readAllCalls++;
            if (readAllFailureArmed) {
                throw new IOException("test seam readback failure");
            }
            return delegate.readAll();
        }

        @Override
        public void writeAt(long offset, byte[] bytes) throws IOException {
            writeCalls++;
            if (failWrite) {
                throw new IOException("test seam write failure");
            }
            if (shortWrite) {
                delegate.writeAt(offset, Arrays.copyOf(bytes, bytes.length / 2));
                throw new IOException("test seam short write failure");
            }
            delegate.writeAt(offset, bytes);
        }

        @Override
        public void flush() throws IOException {
            flushCalls++;
            if (failFlush) {
                throw new IOException("test seam flush failure");
            }
            if (failFlushWithTruncation) {
                // Model a torn sync: the unflushed tail never reaches stable storage.
                try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
                    channel.truncate(truncateToOnFlushFailure);
                }
                throw new IOException("test seam flush failure");
            }
            if (corruptOnFlush) {
                // Durable bytes are not the verified prefix+line: read-back must mismatch.
                Files.write(path, "JUNK\n".getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.APPEND);
            }
            if (tamperPendingMarkerOnFlush) {
                // Foreign rewrite of the pending marker to another valid pending form
                // (expected-size field changed): the mid-append exact-pending check
                // must reject it and leave the tampered marker untouched.
                Path marker = path.resolveSibling(CookingOperationJournal.MARKER_FILE_NAME);
                String[] parts = Files.readString(marker, StandardCharsets.UTF_8)
                        .split("\t", -1);
                parts[3] = String.valueOf(Long.parseLong(parts[3]) + 1L);
                Files.write(marker, String.join("\t", parts)
                        .getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            }
            if (breakIdentityOnFlush) {
                this.currentIdentityOverride = "different-after-flush-identity";
            }
            if (failReadAllAfterFlush) {
                this.readAllFailureArmed = true;
            }
            delegate.flush();
        }

        @Override
        public void close() {
            closedHandle = true;
            delegate.close();
        }
    }

    /**
     * Handle factory wrapping the production factory: every open/create returns one
     * {@link FakeJournalHandle} around the real handle (counted, so tests can prove a
     * single handle served identity re-read + write + read-back). Preset flags apply the
     * establishment-time injections before the journal binds the handle.
     */
    private static final class FakeHandleFactory implements CookingOperationJournal.HandleFactory {
        private final CookingOperationJournal.HandleFactory delegateFactory =
                CookingOperationJournal.DEFAULT_HANDLE_FACTORY;
        private FakeJournalHandle createdHandle;
        private int handlesCreated;
        private boolean nullBoundIdentity;
        private boolean failingBoundIdentityCall;
        private boolean corruptingFlush;

        void presetNullBoundIdentity() {
            this.nullBoundIdentity = true;
        }

        void presetFailingBoundIdentityCall() {
            this.failingBoundIdentityCall = true;
        }

        void presetCorruptingFlush() {
            this.corruptingFlush = true;
        }

        FakeJournalHandle createdHandle() {
            return createdHandle;
        }

        int handlesCreated() {
            return handlesCreated;
        }

        @Override
        public CookingOperationJournal.JournalHandle openExisting(Path path) throws IOException {
            return wrap(delegateFactory.openExisting(path), path);
        }

        @Override
        public CookingOperationJournal.JournalHandle createNew(Path path) throws IOException {
            return wrap(delegateFactory.createNew(path), path);
        }

        private FakeJournalHandle wrap(CookingOperationJournal.JournalHandle delegate, Path path) {
            FakeJournalHandle handle = new FakeJournalHandle(delegate, path);
            if (nullBoundIdentity) {
                handle.useNullBoundIdentity();
            }
            if (failingBoundIdentityCall) {
                handle.useFailingBoundIdentityCall();
            }
            if (corruptingFlush) {
                handle.useCorruptingFlush();
            }
            createdHandle = handle;
            handlesCreated++;
            return handle;
        }
    }

    /**
     * Pending-marker rewrite store wrapping the production store (Dot 受付244d64ef):
     * normally delegates durably to the real marker file and records every (pending)
     * content it was asked to write. The pending rewrite can be armed to fail before
     * writing, fail after a full write, or corrupt the marker after writing — modelling
     * open/write, force and read-back failures of the pending form. This seam now
     * handles the pending form only (Dot 受付2e7a8185 P1): the normal form is restored
     * exclusively through {@link FakeNormalMarkerRestoreStore}, so this fake must never
     * be asked to write a normal marker.
     */
    private static final class FakeMarkerRewriteStore
            implements CookingOperationJournal.MarkerRewriteStore {
        private enum FailureMode {
            NONE,
            FAIL_BEFORE_WRITE,
            FAIL_AFTER_FULL_WRITE,
            CORRUPT_AFTER_WRITE
        }

        private final CookingOperationJournal.MarkerRewriteStore delegate =
                CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE;
        private final List<String> recordedContents = new ArrayList<>();
        private FailureMode pendingFailure = FailureMode.NONE;
        private int pendingWriteCalls;

        void failPendingBeforeWrite() {
            this.pendingFailure = FailureMode.FAIL_BEFORE_WRITE;
        }

        void failPendingAfterWrite() {
            this.pendingFailure = FailureMode.FAIL_AFTER_FULL_WRITE;
        }

        void corruptPendingAfterWrite() {
            this.pendingFailure = FailureMode.CORRUPT_AFTER_WRITE;
        }

        int pendingWriteCalls() {
            return pendingWriteCalls;
        }

        List<String> recordedContents() {
            return List.copyOf(recordedContents);
        }

        @Override
        public void rewrite(Path markerFile, byte[] content) throws IOException {
            String text = new String(content, StandardCharsets.UTF_8);
            recordedContents.add(text);
            pendingWriteCalls++;
            switch (pendingFailure) {
                case FAIL_BEFORE_WRITE -> throw new IOException(
                        "test seam marker rewrite failure");
                case FAIL_AFTER_FULL_WRITE -> {
                    delegate.rewrite(markerFile, content);
                    throw new IOException("test seam marker force/readback failure");
                }
                case CORRUPT_AFTER_WRITE -> {
                    delegate.rewrite(markerFile, content);
                    Files.write(markerFile, "JUNK\n".getBytes(StandardCharsets.UTF_8),
                            StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                }
                case NONE -> delegate.rewrite(markerFile, content);
            }
        }
    }

    /**
     * Atomic normal-marker restore store wrapping the production store (Dot
     * 受付2e7a8185 P1): normally delegates to the real {@code .next} staging + atomic
     * move and records every normal content it was asked to commit. Failure modes model
     * each restore stage: {@code CREATE_NEW} collision/failure, torn/partial {@code .next}
     * write, force/read-back failure after a full {@code .next} write, a corrupted
     * {@code .next} read-back, an ordinary move failure, and
     * {@link AtomicMoveNotSupportedException}. Every armed failure leaves the marker in
     * pending form and (where a {@code .next} was staged) the {@code .next} file in
     * place — exactly what the production store must do.
     */
    private static final class FakeNormalMarkerRestoreStore
            implements CookingOperationJournal.NormalMarkerRestoreStore {
        private enum FailureMode {
            NONE,
            FAIL_BEFORE_CREATE,
            CREATE_COLLISION,
            PARTIAL_NEXT_WRITE_THEN_THROW,
            FAIL_AFTER_FULL_CREATE,
            CORRUPT_NEXT_AFTER_CREATE,
            FAIL_MOVE,
            ATOMIC_MOVE_NOT_SUPPORTED
        }

        private final CookingOperationJournal.NormalMarkerRestoreStore delegate =
                CookingOperationJournal.DEFAULT_NORMAL_MARKER_RESTORE_STORE;
        private final List<String> recordedContents = new ArrayList<>();
        private FailureMode failure = FailureMode.NONE;
        private int restoreCalls;

        void failBeforeCreate() {
            this.failure = FailureMode.FAIL_BEFORE_CREATE;
        }

        void createCollision() {
            this.failure = FailureMode.CREATE_COLLISION;
        }

        void partialNextWriteThenThrow() {
            this.failure = FailureMode.PARTIAL_NEXT_WRITE_THEN_THROW;
        }

        void failAfterFullCreate() {
            this.failure = FailureMode.FAIL_AFTER_FULL_CREATE;
        }

        void corruptNextAfterCreate() {
            this.failure = FailureMode.CORRUPT_NEXT_AFTER_CREATE;
        }

        void failMove() {
            this.failure = FailureMode.FAIL_MOVE;
        }

        void atomicMoveNotSupported() {
            this.failure = FailureMode.ATOMIC_MOVE_NOT_SUPPORTED;
        }

        int restoreCalls() {
            return restoreCalls;
        }

        List<String> recordedContents() {
            return List.copyOf(recordedContents);
        }

        private static void writeNext(Path nextFile, byte[] content) throws IOException {
            Files.write(nextFile, content,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        }

        @Override
        public void restore(Path markerFile, Path nextFile, byte[] content) throws IOException {
            recordedContents.add(new String(content, StandardCharsets.UTF_8));
            restoreCalls++;
            switch (failure) {
                case NONE -> delegate.restore(markerFile, nextFile, content);
                case FAIL_BEFORE_CREATE -> throw new IOException(
                        "test seam next create failure");
                case CREATE_COLLISION -> {
                    Files.write(nextFile, "JUNK\n".getBytes(StandardCharsets.UTF_8),
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    throw new FileAlreadyExistsException(nextFile.toString());
                }
                case PARTIAL_NEXT_WRITE_THEN_THROW -> {
                    writeNext(nextFile, Arrays.copyOf(content, content.length / 2));
                    throw new IOException("test seam next write failure");
                }
                case FAIL_AFTER_FULL_CREATE -> {
                    writeNext(nextFile, content);
                    throw new IOException("test seam next force/readback failure");
                }
                case CORRUPT_NEXT_AFTER_CREATE -> {
                    writeNext(nextFile, content);
                    Files.write(nextFile, "JUNK\n".getBytes(StandardCharsets.UTF_8),
                            StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                    throw new IOException("test seam next readback mismatch");
                }
                case FAIL_MOVE -> {
                    writeNext(nextFile, content);
                    throw new IOException("test seam atomic move failure");
                }
                case ATOMIC_MOVE_NOT_SUPPORTED -> {
                    writeNext(nextFile, content);
                    throw new AtomicMoveNotSupportedException(nextFile.toString(),
                            markerFile.toString(), "test seam atomic move unsupported");
                }
            }
        }
    }

    /**
     * Tri-state lookup wrapping the production lookup (Dot 受付244d64ef): per-file-name
     * overrides return a fixed {@link CookingOperationJournal.FileState} (notably
     * {@code UNKNOWN}, modelling a permission/I/O failure that cannot prove absence);
     * everything else delegates to the real attribute read. Overrides can be armed
     * after establishment to exercise runtime revalidation. A per-file-name call
     * sequence additionally models a state that changes between two lookups of the
     * same file (Dot 受付f9492460).
     */
    private static final class FakeFileStateLookup
            implements CookingOperationJournal.FileStateLookup {
        private final CookingOperationJournal.FileStateLookup delegate =
                CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP;
        private final Map<String, CookingOperationJournal.FileState> overrides =
                new HashMap<>();
        private String sequencedFileName;
        private List<CookingOperationJournal.FileState> sequencedStates = List.of();
        private int sequencedCalls;

        /**
         * Per-call sequence for one file name (Dot 受付f9492460): the n-th lookup of
         * that file returns the n-th entry, and the last entry repeats thereafter --
         * modelling a marker that is PRESENT at the adoption checks but ABSENT or
         * UNKNOWN by verification time. Takes precedence over {@link #overrides}.
         */
        void sequenceLookupsFor(Path path,
                List<CookingOperationJournal.FileState> sequence) {
            this.sequencedFileName = path.getFileName().toString();
            this.sequencedStates = List.copyOf(sequence);
            this.sequencedCalls = 0;
        }

        int sequencedCalls() {
            return sequencedCalls;
        }

        void override(Path path, CookingOperationJournal.FileState state) {
            overrides.put(path.getFileName().toString(), state);
        }

        void returnUnknownFor(Path path) {
            override(path, CookingOperationJournal.FileState.UNKNOWN);
        }

        void clearOverrides() {
            overrides.clear();
        }

        @Override
        public CookingOperationJournal.FileState lookup(Path path) {
            if (sequencedFileName != null && !sequencedStates.isEmpty()
                    && sequencedFileName.equals(path.getFileName().toString())) {
                CookingOperationJournal.FileState state = sequencedStates.get(
                        Math.min(sequencedCalls, sequencedStates.size() - 1));
                sequencedCalls++;
                return state;
            }
            CookingOperationJournal.FileState state =
                    overrides.get(path.getFileName().toString());
            return state != null ? state : delegate.lookup(path);
        }
    }

    /**
     * Factory whose open/create always fails — the test-seam equivalent of a non-Windows
     * platform or unavailable FFM (the production handle throws the same {@link IOException}
     * before creating anything), so establishment must fail closed with no journal/marker.
     */
    private static CookingOperationJournal.HandleFactory handleOpenFailingFactory() {
        return new CookingOperationJournal.HandleFactory() {
            @Override
            public CookingOperationJournal.JournalHandle openExisting(Path path) throws IOException {
                throw new IOException("test seam handle open failure");
            }

            @Override
            public CookingOperationJournal.JournalHandle createNew(Path path) throws IOException {
                throw new IOException("test seam handle open failure");
            }
        };
    }

    @Test
    void lifecycleTransitionsAndRestartProcessingReadsUnknown() throws Exception {
        Path opsPath = temp.resolve("op-lifecycle/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long now = 1_700_000_600_000L;
        String chargeKey = "cook-sink-ai_overflow-" + opId;
        String refundKey = "cook-refund-ai_overflow-" + opId;

        try (CookingOperationJournal journal = establishedJournal(opsPath)) {
            assertFalse(journal.isDegraded());
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", chargeKey, refundKey,
                    player.toString(), "ai_overflow", 100L, now));
            assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                    journal.readOperation(opId.toString()).orElseThrow().status());
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", chargeKey, refundKey,
                    player.toString(), "ai_overflow", 100L, now),
                    "identical re-begin is an idempotent replay, never a second OP_BEGIN line");
            assertFalse(journal.beginOperation(opId.toString(), "AI_CHARGE", chargeKey, refundKey,
                    player.toString(), "ai_overflow", 50L, now),
                    "conflicting payload for the same opId is refused");
            assertTrue(journal.markOperationProcessing(opId.toString()));
            assertTrue(journal.markOperationProcessing(opId.toString()),
                    "already-processing replay writes no duplicate line");
            assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                    journal.readOperation(opId.toString()).orElseThrow().status());
        }

        List<String> lines = Files.readAllLines(opsPath, StandardCharsets.UTF_8);
        assertEquals(CookingOperationJournal.HEADER, lines.get(0),
                "first line is the FUGUCOOKOPS1 version header");
        assertEquals(1L, lines.stream().filter(line -> line.startsWith("OP_BEGIN\t")).count());
        assertEquals(1L, lines.stream().filter(line -> line.startsWith("OP_PROCESSING\t")).count());

        // Crash/restart while PROCESSING: retained as effective UNKNOWN, never auto-resumed.
        try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
            CookingOperationJournal.OperationRecord afterRestart =
                    restarted.readOperation(opId.toString()).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, afterRestart.status());
            assertEquals("PROCESSING_RESTART", afterRestart.reasonCode());
            assertFalse(restarted.isOperationUnknownRecorded(opId.toString()),
                    "a loaded PROCESSING record is not a recorded OP_UNKNOWN line");

            // Authoritative same-key reconciliation may confirm it; terminal states are immutable.
            assertTrue(restarted.markOperationConfirmed(opId.toString()));
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                    restarted.readOperation(opId.toString()).orElseThrow().status());
            assertFalse(restarted.markOperationUnknown(opId.toString(), "CHARGE_UNKNOWN"));
            assertFalse(restarted.markOperationDenied(opId.toString(), "UNCHARGED"));
        }

        // Reopen (revision: the ops journal is append-only and never compacted; retention
        // survives restart by design rather than by compaction preservation).
        try (CookingOperationJournal reopened = new CookingOperationJournal(opsPath)) {
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                    reopened.readOperation(opId.toString()).orElseThrow().status());
            assertFalse(reopened.isDegraded());
        }
    }

    @Test
    void unknownRecordedRetainedAndDeniedIsTerminal() throws Exception {
        Path opsPath = temp.resolve("op-unknown/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID deliveryOp = UUID.randomUUID();
        UUID purchaseOp = UUID.randomUUID();
        long now = 1_700_000_700_000L;

        try (CookingOperationJournal journal = establishedJournal(opsPath)) {
            assertTrue(journal.beginOperation(deliveryOp.toString(), "DELIVERY", "-", "-",
                    player.toString(), "delivery-1", 0L, now));
            assertTrue(journal.markOperationProcessing(deliveryOp.toString()));
            assertTrue(journal.markOperationUnknown(deliveryOp.toString(), "JOURNAL_PROGRESS_FAILED"));
            assertTrue(journal.beginOperation(purchaseOp.toString(), "ONLINE_PURCHASE",
                    "cook-sink-seasoning_secret_dashi-" + purchaseOp, "-",
                    player.toString(), "seasoning_secret_dashi", 200L, now + 1));
            assertTrue(journal.markOperationDenied(purchaseOp.toString(), "VALIDATION_FAILED"));
        }

        try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
            CookingOperationJournal.OperationRecord unknown =
                    restarted.readOperation(deliveryOp.toString()).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, unknown.status());
            assertEquals("JOURNAL_PROGRESS_FAILED", unknown.reasonCode());
            assertTrue(restarted.isOperationUnknownRecorded(deliveryOp.toString()),
                    "recorded OP_UNKNOWN survives restart for receipt-based reconciliation");
            assertFalse(restarted.markOperationProcessing(deliveryOp.toString()),
                    "a recorded UNKNOWN operation never re-enters PROCESSING");
            assertTrue(restarted.markOperationConfirmed(deliveryOp.toString()),
                    "authoritative reconciliation (receipts) may confirm UNKNOWN");

            CookingOperationJournal.OperationRecord denied =
                    restarted.readOperation(purchaseOp.toString()).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.DENIED, denied.status());
            assertEquals("VALIDATION_FAILED", denied.reasonCode());
            assertFalse(restarted.markOperationConfirmed(purchaseOp.toString()),
                    "DENIED is terminal and immutable");
            assertEquals(1, restarted.findOperationsByChargeKey(
                    "cook-sink-seasoning_secret_dashi-" + purchaseOp).size());
        }
    }

    @Test
    void corruptDuplicateAndPartialLinesDegradeWithPreservationCopy() throws Exception {
        Path opsPath = temp.resolve("op-corrupt/cooking-durability-ops.tsv");
        Files.createDirectories(opsPath.getParent());
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        String beginLine = "OP_BEGIN\t" + opId + "\t-\tAI_CHARGE\tAI_CHARGE\tcook-sink-x\tcook-refund-x\t-"
                + "\t" + player + "\tai_overflow\t100\t1700000800000\n";
        Files.writeString(opsPath,
                CookingOperationJournal.HEADER + "\n"
                        + beginLine
                        + beginLine // duplicate OP_BEGIN
                        + "OP_CONFIRMED\t" + UUID.randomUUID() + "\n" // unknown op
                        + "OP_UNKNOWN\t" + opId + "\tBAD-REASON\n" // invalid reason code
                        + "OP_PROCESSING\t" + opId + "\textra\n", // wrong field count
                StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(opsPath);

        try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
            assertTrue(journal.isDegraded(), "strict load degrades on the first corrupt line");
            assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-", "-",
                    player.toString(), "d2", 0L, 1_700_000_800_001L),
                    "a degraded journal refuses every write");
            assertFalse(journal.markOperationConfirmed(opId.toString()));
        }
        assertArrayEquals(before, Files.readAllBytes(opsPath),
                "the degraded original is never overwritten");
        List<String> copies = preservationCopies(opsPath);
        assertEquals(1, copies.size(), "one non-overwriting preservation copy: " + copies);
        assertArrayEquals(before,
                Files.readAllBytes(opsPath.resolveSibling(copies.get(0))),
                "preservation copy is byte-identical to the corrupt original");

        // Torn final line (no newline): degraded at load, complete lines stay readable
        // only as recorded diagnostics; nothing is auto-executed or rewritten.
        Path partialPath = temp.resolve("op-partial/cooking-durability-ops.tsv");
        Files.createDirectories(partialPath.getParent());
        try (CookingOperationJournal partial = establishedJournal(partialPath)) {
            assertTrue(partial.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, 1_700_000_800_000L));
        }
        Files.writeString(partialPath, "OP_PROCESSING\t" + opId,
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        byte[] partialBefore = Files.readAllBytes(partialPath);
        try (CookingOperationJournal reopened = new CookingOperationJournal(partialPath)) {
            assertTrue(reopened.isDegraded(), "a truncated tail degrades the ops journal");
            assertFalse(reopened.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-", "-",
                    player.toString(), "d2", 0L, 1_700_000_800_001L));
        }
        assertArrayEquals(partialBefore, Files.readAllBytes(partialPath));
    }

    @Test
    void blockedJournalRegistersNothing() throws Exception {
        // §8.7 fsync-failure boundary: a directory-blocked journal refuses every transition
        // and registers nothing in memory (no auto-retry is possible).
        Path opsPath = temp.resolve("op-blocked/ops-as-directory");
        Files.createDirectories(opsPath);
        UUID opId = UUID.randomUUID();

        try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
            assertTrue(journal.isDegraded());
            assertFalse(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", UUID.randomUUID().toString(), "ai_overflow", 100L,
                    1_700_000_900_000L));
            assertTrue(journal.readOperation(opId.toString()).isEmpty(),
                    "a failed OP_BEGIN must not register the operation");
            assertFalse(journal.markOperationProcessing(opId.toString()));
            assertFalse(journal.markOperationConfirmed(opId.toString()));
            assertFalse(journal.markOperationUnknown(opId.toString(), "CHARGE_UNKNOWN"));
        }
        assertTrue(Files.isDirectory(opsPath));
    }

    @Test
    void fsyncFailureDegradesAndUnsavableUnknownKeepsProcessingBasis() throws Exception {
        // §8.7 boundary (c) + "UNKNOWN itself cannot be saved": after the side effect,
        // confirm AND unknown both fail and the flush failure leaves the durable pending
        // boundary; on restart the journal fences as unconfirmed-tail and adopts nothing
        // (see the expectation change below) -- the last durable PROCESSING survives only
        // in the preserved original bytes, never re-written or auto-retried.
        // Expectation change (Dot 受付e0986325): the former FileChannel Fsync seam is gone
        // because the journal has no channel -- the same torn-flush failure is now injected
        // through the single real handle's flush() (truncate the unflushed tail, then throw),
        // which must likewise never claim the confirm.
        Path opsPath = temp.resolve("op-fsync-fail/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeHandleFactory factory = new FakeHandleFactory();

        try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
            assertTrue(journal.initializeDurably());
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, 1_700_001_000_000L));
            assertTrue(journal.markOperationProcessing(opId.toString()));
            factory.createdHandle().failFlushTruncatingTo(Files.size(opsPath));
            assertFalse(journal.markOperationConfirmed(opId.toString()),
                    "a confirm that cannot be flushed through the real handle is never claimed");
            assertFalse(journal.markOperationUnknown(opId.toString(), "CONFIRM_FAILED"),
                    "an UNKNOWN that cannot be saved degrades instead of being re-written");
            assertTrue(journal.isDegraded());
            assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                    journal.readRecordedOperation(opId.toString()).orElseThrow().status(),
                    "memory keeps the last durable PROCESSING record as the retention basis");
        }

        // Expectation change (Dot 受付c2181385): the flush failure happened after the
        // append started, so the durable pending boundary remains (close must not clear
        // it) and the restart fences the whole journal as unconfirmed-tail adopting
        // nothing -- the earlier PROCESSING basis survives only in the preserved
        // original bytes for manual reconciliation, never as adopted state.
        assertTrue(Files.isRegularFile(markerPath(opsPath)),
                "flush failure after write start must leave the marker present");
        assertFalse(Files.exists(pendingPath(opsPath)),
                "append path must never create the legacy .tmp sibling");
        assertRestartDegradesUnconfirmedTail(opsPath);
        assertTrue(Files.readString(opsPath, StandardCharsets.UTF_8)
                        .contains("OP_PROCESSING\t" + opId),
                "the preserved original still carries the PROCESSING retention basis");
    }

    @Test
    void readbackMismatchRegistersNothing() throws Exception {
        // Flush succeeds but the durable bytes are not exactly prefix+line: the append is
        // not claimed, nothing is registered, and the journal degrades permanently here.
        // Expectation change (Dot 受付e0986325): the former channel-corrupting Fsync seam is
        // replaced by corrupting flush() on the single real handle (append JUNK through the
        // file, then flush) -- initializeDurably's same-handle read-back must still mismatch.
        Path opsPath = temp.resolve("op-readback/cooking-durability-ops.tsv");
        UUID opId = UUID.randomUUID();
        FakeHandleFactory factory = new FakeHandleFactory();
        factory.presetCorruptingFlush();

        try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
            // Corrupting flush also breaks durable initialization (header+INIT read-back
            // through the same handle), so establishment itself must degrade and refuse.
            assertFalse(journal.initializeDurably());
            assertFalse(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", UUID.randomUUID().toString(), "ai_overflow", 100L,
                    1_700_001_100_000L));
            assertTrue(journal.isDegraded());
            assertTrue(journal.readOperation(opId.toString()).isEmpty(),
                    "a readback mismatch must not register the operation");
        }
    }

    @Test
    void handleReadbackMismatchAfterFlushDoesNotConfirmAppend() throws Exception {
        // Dot 受付e0986325 additional ⑤: an established journal whose durable bytes stop
        // matching (flush leaves JUNK after the appended line) is read back through the
        // same handle, mismatches, degrades as readback-mismatch, and claims nothing --
        // the attempted operation is absent and the prior recorded operation is unchanged.
        Path opsPath = temp.resolve("op-handle-readback/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID firstOp = UUID.randomUUID();
        UUID nextOp = UUID.randomUUID();
        long now = 1_700_001_150_000L;
        FakeHandleFactory factory = new FakeHandleFactory();

        try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
            assertTrue(journal.initializeDurably());
            assertTrue(journal.beginOperation(firstOp.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            String markerToken = markerTokenOfNormal(
                    Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
            long sizeBefore = Files.size(opsPath);
            byte[] attemptedLine = ("OP_BEGIN\t" + nextOp + "\t-\tDELIVERY\tDELIVERY\t-\t-\t-\t"
                    + player + "\tafter-readback-mismatch\t0\t" + (now + 1) + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            factory.createdHandle().useCorruptingFlush();
            assertFalse(journal.beginOperation(nextOp.toString(), "DELIVERY", "-", "-",
                    player.toString(), "after-readback-mismatch", 0L, now + 1),
                    "append whose same-handle read-back mismatches is never claimed");
            assertTrue(journal.isDegraded());
            assertEquals("readback-mismatch", journal.issue());
            assertEquals(-1L, journal.generation());
            assertTrue(journal.readOperation(nextOp.toString()).isEmpty(),
                    "memory unchanged: mismatched operation is not recorded");
            assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                    journal.readRecordedOperation(firstOp.toString()).orElseThrow().status(),
                    "memory unchanged: prior recorded operation is untouched");
            // Dot 受付244d64ef: the append had started, so the marker remains in pending
            // form as durable UNKNOWN evidence (verified restart fencing is covered by
            // the dedicated pending-boundary cases below).
            assertPendingMarker(opsPath, markerToken, sizeBefore, attemptedLine);
        }
    }

    @Test
    void handleWriteFailureDoesNotConfirmOrModifyFile() throws Exception {
        // Dot 受付e0986325 write-failure seam: WriteFile through the single handle fails
        // before any byte lands; the append degrades as append-failed with the file and
        // memory byte/state-identical (no claimed success, nothing registered).
        Path opsPath = temp.resolve("op-handle-write-fail/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID firstOp = UUID.randomUUID();
        UUID nextOp = UUID.randomUUID();
        long now = 1_700_001_160_000L;
        FakeHandleFactory factory = new FakeHandleFactory();

        try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
            assertTrue(journal.initializeDurably());
            assertTrue(journal.beginOperation(firstOp.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            byte[] durableBefore = Files.readAllBytes(opsPath);
            String markerToken = markerTokenOfNormal(
                    Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
            byte[] attemptedLine = ("OP_BEGIN\t" + nextOp + "\t-\tDELIVERY\tDELIVERY\t-\t-\t-\t"
                    + player + "\tafter-write-failure\t0\t" + (now + 1) + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            factory.createdHandle().useFailingWrite();
            assertFalse(journal.beginOperation(nextOp.toString(), "DELIVERY", "-", "-",
                    player.toString(), "after-write-failure", 0L, now + 1));
            assertTrue(journal.isDegraded());
            assertEquals("append-failed", journal.issue());
            assertArrayEquals(durableBefore, Files.readAllBytes(opsPath),
                    "failed write leaves the journal byte-identical");
            assertTrue(journal.readOperation(nextOp.toString()).isEmpty(),
                    "memory unchanged: failed operation is not recorded");
            assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                    journal.readRecordedOperation(firstOp.toString()).orElseThrow().status());
            // Dot 受付244d64ef: even though no byte landed, the append had started, so
            // the marker remains in pending form and fences the next start.
            assertPendingMarker(opsPath, markerToken, durableBefore.length, attemptedLine);
        }
    }

    @Test
    void appendFromOtherThreadUsesOneRealHandleAcrossIdentityWriteAndReadback() throws Exception {
        // Dot 受付e0986325 additional ①②: appends submitted to an ExecutorService (a
        // different thread than the opener/closer) succeed through the one real handle --
        // direct proof the shared arena + handle downcalls are not thread-confined -- and
        // that single handle (exactly one created, wrapping the production handle) serves
        // same-handle identity re-reads, writes and read-backs. No separate probe exists:
        // the JournalHandle seam has no probe method and the journal has no guard type.
        assertTrue(Arrays.stream(CookingOperationJournal.JournalHandle.class.getDeclaredMethods())
                        .noneMatch(method -> method.getName().toLowerCase(Locale.ROOT)
                                .contains("probe")),
                "no probe method may exist on the single-handle seam");
        assertTrue(Arrays.stream(CookingOperationJournal.class.getDeclaredClasses())
                        .noneMatch(type -> type.getSimpleName().toLowerCase(Locale.ROOT)
                                .contains("probe") || type.getSimpleName().contains("Guard")),
                "former guard/probe types must be gone");
        Path opsPath = temp.resolve("op-cross-thread/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long now = 1_700_001_170_000L;
        FakeHandleFactory factory = new FakeHandleFactory();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        String normalMarker = null;
        try {
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
                assertTrue(journal.initializeDurably());
                normalMarker = Files.readString(markerPath(opsPath),
                        StandardCharsets.UTF_8);
                Future<Boolean> begun = executor.submit(() -> {
                    return journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                            "cook-refund-x", player.toString(), "ai_overflow", 100L, now);
                });
                assertTrue(begun.get(30, TimeUnit.SECONDS),
                        "beginOperation from a worker thread must succeed on the shared arena");
                Future<Boolean> processing = executor.submit(() -> {
                    return journal.markOperationProcessing(opId.toString());
                });
                assertTrue(processing.get(30, TimeUnit.SECONDS),
                        "markOperationProcessing from a worker thread must succeed");
                assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status());
                assertEquals(1, factory.handlesCreated(),
                        "exactly one real handle was created for establishment + appends");
                FakeJournalHandle handle = factory.createdHandle();
                assertTrue(handle.currentIdentityCalls() > 0,
                        "same handle served the identity re-reads");
                assertTrue(handle.writeCalls() > 0, "same handle served the writes");
                assertTrue(handle.flushCalls() > 0, "same handle served the flushes");
                assertTrue(handle.readAllCalls() > 0,
                        "same handle served the pre-checks and read-backs");
                assertFalse(handle.isClosedHandle(), "handle stays held until close()");
            }
            assertTrue(factory.createdHandle().isClosedHandle(),
                    "close() released the one real handle (CloseHandle + arena)");
            assertFalse(Files.exists(pendingPath(opsPath)),
                    "Dot 受付244d64ef: successful appends never create the legacy .tmp");
            assertEquals(normalMarker,
                    Files.readString(markerPath(opsPath), StandardCharsets.UTF_8),
                    "successful cross-thread appends restore the normal marker form");
            assertFalse(existsNoFollow(nextPath(opsPath)),
                    "successful atomic restores from other threads leave no .next behind");
        } finally {
            executor.shutdownNow();
        }
        try (CookingOperationJournal reopened = new CookingOperationJournal(opsPath)) {
            assertFalse(reopened.isDegraded());
            CookingOperationJournal.OperationRecord afterRestart =
                    reopened.readOperation(opId.toString()).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, afterRestart.status());
            assertEquals("PROCESSING_RESTART", afterRestart.reasonCode());
        }
    }

    @Test
    void secondLiveWriterIsDegradedAndRefused() throws Exception {
        // §8.1 single-writer: a second live instance on the same file is degraded and
        // refuses writes; the owner keeps working; after close a new instance is healthy.
        Path opsPath = temp.resolve("op-writer/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();

        try (CookingOperationJournal owner = establishedJournal(opsPath)) {
            assertTrue(owner.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, 1_700_001_200_000L));
            try (CookingOperationJournal second = new CookingOperationJournal(opsPath)) {
                assertTrue(second.isDegraded(), "second live writer must be degraded");
                assertEquals("writer-conflict", second.issue());
                assertFalse(second.beginOperation(UUID.randomUUID().toString(), "DELIVERY",
                        "-", "-", player.toString(), "d1", 0L, 1_700_001_200_001L));
                assertFalse(second.markOperationProcessing(opId.toString()));
            }
            assertTrue(owner.markOperationProcessing(opId.toString()),
                    "the owning writer is unaffected by the refused second instance");
        }

        try (CookingOperationJournal reopened = new CookingOperationJournal(opsPath)) {
            assertFalse(reopened.isDegraded(), "after the owner closes, a new writer is healthy");
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN,
                    reopened.readOperation(opId.toString()).orElseThrow().status());
        }
    }

    @Test
    void generationExpiresWhenFileChangesExternally() throws Exception {
        // §8.7 generation-expiry boundaries (a)/(b): capture the generation at ACCEPTED;
        // an external change before PROCESSING expires it and writes are refused.
        Path opsPath = temp.resolve("op-generation/cooking-durability-ops.tsv");
        UUID opId = UUID.randomUUID();

        try (CookingOperationJournal journal = establishedJournal(opsPath)) {
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", UUID.randomUUID().toString(), "ai_overflow", 100L,
                    1_700_001_300_000L));
            long generation = journal.generation();
            assertTrue(journal.isGenerationCurrent(generation));
            Files.writeString(opsPath, "OP_UNKNOWN\t" + opId + "\tEXTERNAL\n",
                    StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            assertFalse(journal.markOperationProcessing(opId.toString()),
                    "external bytes invalidate the verified generation before the send");
            assertTrue(journal.isDegraded());
            assertFalse(journal.isGenerationCurrent(generation),
                    "the captured generation expired");
        }
    }

    @Test
    void stagedChildrenRefundPendingNotSentCompensatedAndHeldUnknownAreDistinct() throws Exception {
        // §8.1/§8.3 revised: parent + staged children with fixed keys; REFUND_PENDING
        // (intended, not sent) vs DENIED/REFUND_NOT_SENT (authoritatively never sent) vs
        // UNKNOWN/REFUND_UNKNOWN (sent, outcome unknown) are three distinct outcomes;
        // COMPENSATED is recorded on the parent only after the compensation child confirms.
        Path opsPath = temp.resolve("op-staged/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID parentOp = UUID.randomUUID();
        long now = 1_700_001_400_000L;
        String chargeKey = "cook-sink-ai_overflow-" + parentOp;
        String refundKey = "cook-refund-ai_overflow-" + parentOp;

        try (CookingOperationJournal journal = establishedJournal(opsPath)) {
            assertTrue(journal.beginOperation(parentOp.toString(), "AI_CHARGE", chargeKey, refundKey,
                    player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(parentOp.toString()));

            String quotaOp = CookingOperationJournal.stageOpId(parentOp.toString(), "QUOTA");
            assertTrue(journal.beginOperation(quotaOp, parentOp.toString(), "QUOTA", "QUOTA",
                    "-", "-", parentOp.toString(), player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(quotaOp));
            assertTrue(journal.markOperationConfirmed(quotaOp));
            assertEquals(1, journal.findChildren(parentOp.toString()).size());
            assertEquals(1, journal.findOperationsByChargeKey(chargeKey).size(),
                    "staged children without the charge key never inflate charge-key lookups");

            // Compensation child: REFUND_PENDING before its single send.
            String refundChild = CookingOperationJournal.refundCompensationOpId(refundKey);
            assertTrue(journal.beginOperation(refundChild, parentOp.toString(), "REFUND", "REFUND",
                    "-", refundKey, refundKey, player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(refundChild));
            assertTrue(journal.markRefundPending(refundChild));
            assertTrue(journal.isRefundPendingRecorded(refundChild),
                    "intended-not-yet-sent is durably distinct from unknown");
            assertFalse(journal.isOperationUnknownRecorded(refundChild));
            assertFalse(journal.isRefundConfirmedNotSent(refundChild));
            assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                    journal.readOperation(refundChild).orElseThrow().status());
            assertFalse(journal.markCompensated(parentOp.toString(), refundChild),
                    "COMPENSATED requires the compensation child to be CONFIRMED first");
            assertTrue(journal.markOperationConfirmed(refundChild));
            assertTrue(journal.markCompensated(parentOp.toString(), refundChild));
            CookingOperationJournal.OperationRecord compensated =
                    journal.readOperation(parentOp.toString()).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.COMPENSATED, compensated.status());
            assertEquals(refundChild, compensated.compensatedBy());
            assertEquals(chargeKey, compensated.chargeKey(),
                    "COMPENSATED does not erase the parent's original recorded effect");

            // Confirmed-not-sent refund: DENIED/REFUND_NOT_SENT, never UNKNOWN.
            UUID notSentChild = UUID.randomUUID();
            assertTrue(journal.beginOperation(notSentChild.toString(), parentOp.toString(),
                    "REFUND", "REFUND", "-", "cook-refund-not-sent", "cook-refund-not-sent",
                    player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(notSentChild.toString()));
            assertTrue(journal.markRefundNotSentConfirmed(notSentChild.toString()));
            assertTrue(journal.isRefundConfirmedNotSent(notSentChild.toString()));
            assertFalse(journal.isOperationUnknownRecorded(notSentChild.toString()));

            // Sent-but-unknown refund: held, never resumable, never "not sent".
            UUID unknownChild = UUID.randomUUID();
            assertTrue(journal.beginOperation(unknownChild.toString(), parentOp.toString(),
                    "REFUND", "REFUND", "-", "cook-refund-unknown", "cook-refund-unknown",
                    player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(unknownChild.toString()));
            assertTrue(journal.markRefundPending(unknownChild.toString()));
            assertTrue(journal.markOperationUnknown(unknownChild.toString(), "REFUND_UNKNOWN"));
            assertFalse(journal.isRefundConfirmedNotSent(unknownChild.toString()),
                    "unknown and confirmed-not-sent must never be conflated");
            assertFalse(journal.markOperationProcessing(unknownChild.toString()),
                    "a commit-unknown refund is held, never re-sent");

            // Definitive-failure refund: the one UNKNOWN allowed to resume + resend once.
            UUID failedChild = UUID.randomUUID();
            assertTrue(journal.beginOperation(failedChild.toString(), parentOp.toString(),
                    "REFUND", "REFUND", "-", "cook-refund-failed", "cook-refund-failed",
                    player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(failedChild.toString()));
            assertTrue(journal.markOperationUnknown(failedChild.toString(), "REFUND_FAILED"));
            assertTrue(journal.markOperationProcessing(failedChild.toString()),
                    "only a definitive REFUND_FAILED may resume for a same-key resend");
            assertTrue(journal.markRefundPending(failedChild.toString()));
        }
    }

    @Test
    void compensatedRequiresAllRelatedStagesResolvedAndNeverOverwritesConfirmedStage()
            throws Exception {
        // §8.1 revised (Dot 442df3e2): a confirmed original stage is never overwritten;
        // the separate compensation child's CONFIRMED is appended, and the parent aggregate
        // becomes COMPENSATED only once every related stage is resolved. While any related
        // stage is PROCESSING/ACCEPTED/UNKNOWN the parent stays UNKNOWN.
        Path opsPath = temp.resolve("op-compensated-gate/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID parentOp = UUID.randomUUID();
        long now = 1_700_001_500_000L;
        String chargeKey = "cook-sink-ai_overflow-" + parentOp;
        String refundKey = "cook-refund-ai_overflow-" + parentOp;

        try (CookingOperationJournal journal = establishedJournal(opsPath)) {
            assertTrue(journal.beginOperation(parentOp.toString(), "AI_CHARGE", chargeKey,
                    refundKey, player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(parentOp.toString()));

            // Original QUOTA stage: CONFIRMED (terminal, must never be overwritten).
            String quotaOp = CookingOperationJournal.stageOpId(parentOp.toString(), "QUOTA");
            assertTrue(journal.beginOperation(quotaOp, parentOp.toString(), "QUOTA", "QUOTA",
                    "-", "-", parentOp.toString(), player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(quotaOp));
            assertTrue(journal.markOperationConfirmed(quotaOp));

            // GENERATE stage still PROCESSING, DELIVERY stage only ACCEPTED: both unresolved.
            String generateOp = CookingOperationJournal.stageOpId(parentOp.toString(), "GENERATE");
            assertTrue(journal.beginOperation(generateOp, parentOp.toString(), "GENERATE",
                    "GENERATE", "-", "-", parentOp.toString(), player.toString(),
                    "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(generateOp));
            String deliveryOp = CookingOperationJournal.stageOpId(parentOp.toString(), "DELIVERY");
            assertTrue(journal.beginOperation(deliveryOp, parentOp.toString(), "DELIVERY",
                    "DELIVERY", "-", "-", parentOp.toString(), player.toString(),
                    "ai_overflow", 100L, now));

            // Separate compensation child: CONFIRMED, but that alone is not enough.
            String refundChild = CookingOperationJournal.refundCompensationOpId(refundKey);
            assertTrue(journal.beginOperation(refundChild, parentOp.toString(), "REFUND",
                    "REFUND", "-", refundKey, refundKey, player.toString(), "ai_overflow",
                    100L, now));
            assertTrue(journal.markOperationProcessing(refundChild));
            assertTrue(journal.markRefundPending(refundChild));
            assertTrue(journal.markOperationConfirmed(refundChild));

            assertTrue(journal.markOperationUnknown(parentOp.toString(), "GENERATION_UNKNOWN"));
            assertFalse(journal.markCompensated(parentOp.toString(), refundChild),
                    "PROCESSING/ACCEPTED related stages hold the parent UNKNOWN");
            CookingOperationJournal.OperationRecord held =
                    journal.readOperation(parentOp.toString()).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, held.status(),
                    "parent stays UNKNOWN while a related stage is unresolved");
            assertEquals("GENERATION_UNKNOWN", held.reasonCode());

            // GENERATE now recorded UNKNOWN: still unresolved, still no COMPENSATED.
            assertTrue(journal.markOperationUnknown(generateOp, "AI_PATH_FAILED"));
            assertFalse(journal.markCompensated(parentOp.toString(), refundChild),
                    "an UNKNOWN related stage holds the parent UNKNOWN");
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN,
                    journal.readOperation(parentOp.toString()).orElseThrow().status());
            assertEquals(0L, Files.readAllLines(opsPath, StandardCharsets.UTF_8).stream()
                    .filter(line -> line.startsWith("OP_COMPENSATED\t")).count(),
                    "no COMPENSATED line is appended while a stage is unresolved");

            // The confirmed QUOTA stage cannot be overwritten by any transition,
            // including a compensation recorded directly on it.
            assertFalse(journal.markOperationUnknown(quotaOp, "QUOTA_UNKNOWN"));
            assertFalse(journal.markOperationDenied(quotaOp, "QUOTA_DENIED"));
            assertFalse(journal.markOperationProcessing(quotaOp));
            UUID quotaRefund = UUID.randomUUID();
            assertTrue(journal.beginOperation(quotaRefund.toString(), quotaOp, "REFUND",
                    "REFUND", "-", "cook-refund-quota", "cook-refund-quota",
                    player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(quotaRefund.toString()));
            assertTrue(journal.markOperationConfirmed(quotaRefund.toString()));
            assertFalse(journal.markCompensated(quotaOp, quotaRefund.toString()),
                    "a CONFIRMED original stage is never overwritten with COMPENSATED");
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                    journal.readOperation(quotaOp).orElseThrow().status());

            // Authoritatively resolve every related stage: only now COMPENSATED is granted.
            assertTrue(journal.markOperationDenied(generateOp, "AI_FAILED"));
            assertTrue(journal.markOperationDenied(deliveryOp, "DELIVERY_NOT_SENT"));
            assertTrue(journal.markCompensated(parentOp.toString(), refundChild),
                    "all stages resolved + compensation child CONFIRMED");
            CookingOperationJournal.OperationRecord compensated =
                    journal.readOperation(parentOp.toString()).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.COMPENSATED,
                    compensated.status());
            assertEquals(refundChild, compensated.compensatedBy());
            assertEquals(chargeKey, compensated.chargeKey(),
                    "the parent's original recorded effect is not erased");
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                    journal.readOperation(quotaOp).orElseThrow().status(),
                    "the confirmed original stage keeps its CONFIRMED result");
            assertEquals(CookingOperationJournal.OperationStatus.DENIED,
                    journal.readOperation(generateOp).orElseThrow().status());
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                    journal.readOperation(refundChild).orElseThrow().status());
        }

        try (CookingOperationJournal reopened = new CookingOperationJournal(opsPath)) {
            assertFalse(reopened.isDegraded(),
                    "the gated COMPENSATED history reloads cleanly");
            assertEquals(CookingOperationJournal.OperationStatus.COMPENSATED,
                    reopened.readOperation(parentOp.toString()).orElseThrow().status());
            String quotaOp = CookingOperationJournal.stageOpId(parentOp.toString(), "QUOTA");
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                    reopened.readOperation(quotaOp).orElseThrow().status());
        }
    }

    @Test
    void compensatedLineWithUnresolvedSiblingDegradesOnLoad() throws Exception {
        // §8.1 revised load-side mirror: an OP_COMPENSATED line recorded while a related
        // stage was still UNKNOWN is an illegal transition; strict load degrades, keeps
        // the original byte-identical, and makes one preservation copy.
        Path opsPath = temp.resolve("op-compensated-illegal/cooking-durability-ops.tsv");
        Files.createDirectories(opsPath.getParent());
        UUID player = UUID.randomUUID();
        UUID parentOp = UUID.randomUUID();
        String generateOp = CookingOperationJournal.stageOpId(parentOp.toString(), "GENERATE");
        String refundKey = "cook-refund-ai_overflow-" + parentOp;
        String refundChild = CookingOperationJournal.refundCompensationOpId(refundKey);
        long now = 1_700_001_600_000L;
        String text = CookingOperationJournal.HEADER + "\n"
                + "OP_BEGIN\t" + parentOp + "\t-\tAI_CHARGE\tAI_CHARGE\tcook-sink-ai_overflow-"
                + parentOp + "\t" + refundKey + "\t-\t" + player + "\tai_overflow\t100\t" + now
                + "\n"
                + "OP_BEGIN\t" + generateOp + "\t" + parentOp + "\tGENERATE\tGENERATE\t-\t-\t"
                + parentOp + "\t" + player + "\tai_overflow\t100\t" + now + "\n"
                + "OP_PROCESSING\t" + generateOp + "\n"
                + "OP_UNKNOWN\t" + generateOp + "\tAI_PATH_FAILED\n"
                + "OP_BEGIN\t" + refundChild + "\t" + parentOp + "\tREFUND\tREFUND\t-\t"
                + refundKey + "\t" + refundKey + "\t" + player + "\tai_overflow\t100\t" + now
                + "\n"
                + "OP_PROCESSING\t" + refundChild + "\n"
                + "OP_CONFIRMED\t" + refundChild + "\n"
                + "OP_COMPENSATED\t" + parentOp + "\t" + refundChild + "\n";
        Files.writeString(opsPath, text, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(opsPath);

        try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
            assertTrue(journal.isDegraded(),
                    "COMPENSATED with an unresolved sibling degrades the journal at load");
            assertFalse(journal.markCompensated(parentOp.toString(), refundChild));
        }
        assertArrayEquals(before, Files.readAllBytes(opsPath),
                "the degraded original is never overwritten");
        List<String> copies = preservationCopies(opsPath);
        assertEquals(1, copies.size(), "one non-overwriting preservation copy: " + copies);
        assertArrayEquals(before,
                Files.readAllBytes(opsPath.resolveSibling(copies.get(0))),
                "preservation copy is byte-identical to the illegal original");
    }

    @Test
    void appendOnlyEvidenceSurvivesCloseAndReopenWithNoCompactionApi() throws Exception {
        // §8.3 latest: the operation journal is append-only and is never compacted —
        // unresolved/confirmed/compensated records and their fixed keys are the
        // non-reuse evidence and must survive close + restart byte-for-byte. There is
        // deliberately no compaction entry point to call.
        assertTrue(Arrays.stream(CookingOperationJournal.class.getDeclaredMethods())
                        .noneMatch(method -> method.getName().toLowerCase(Locale.ROOT)
                                .contains("compact")),
                "no compaction API may exist on the append-only operation journal");

        Path opsPath = temp.resolve("op-append-only/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID confirmedOp = UUID.randomUUID();
        UUID unknownOp = UUID.randomUUID();
        UUID parentOp = UUID.randomUUID();
        String chargeKey1 = "cook-sink-appendonly-" + confirmedOp;
        String refundKey1 = "cook-refund-appendonly-" + confirmedOp;
        String chargeKey2 = "cook-sink-appendonly-" + parentOp;
        String refundKey2 = "cook-refund-appendonly-" + parentOp;
        String refundChild = CookingOperationJournal.refundCompensationOpId(refundKey2);
        long now = 1_700_001_100_000L;
        byte[] afterBuild;
        int lineCount;

        try (CookingOperationJournal journal = establishedJournal(opsPath)) {
            assertTrue(journal.beginOperation(confirmedOp.toString(), "AI_CHARGE", chargeKey1,
                    refundKey1, player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(confirmedOp.toString()));
            assertTrue(journal.markOperationConfirmed(confirmedOp.toString()));

            assertTrue(journal.beginOperation(unknownOp.toString(), "DELIVERY", "-", "-",
                    player.toString(), "delivery-appendonly", 0L, now));
            assertTrue(journal.markOperationProcessing(unknownOp.toString()));
            assertTrue(journal.markOperationUnknown(unknownOp.toString(), "JOURNAL_PROGRESS_FAILED"));

            assertTrue(journal.beginOperation(parentOp.toString(), "AI_CHARGE", chargeKey2,
                    refundKey2, player.toString(), "ai_overflow", 50L, now));
            assertTrue(journal.markOperationProcessing(parentOp.toString()));
            assertTrue(journal.beginOperation(refundChild, parentOp.toString(), "REFUND", "REFUND",
                    "-", refundKey2, refundKey2, player.toString(), "ai_overflow", 50L, now));
            assertTrue(journal.markOperationProcessing(refundChild));
            assertTrue(journal.markRefundPending(refundChild));
            assertTrue(journal.markOperationConfirmed(refundChild));
            assertTrue(journal.markCompensated(parentOp.toString(), refundChild));
            afterBuild = Files.readAllBytes(opsPath);
            lineCount = Files.readAllLines(opsPath, StandardCharsets.UTF_8).size();
        }
        assertArrayEquals(afterBuild, Files.readAllBytes(opsPath),
                "close() must not rewrite a single line");
        assertFalse(Files.exists(opsPath.resolveSibling(
                opsPath.getFileName() + ".compact.tmp")), "no compaction temp file may exist");
        assertFalse(Files.exists(pendingPath(opsPath)),
                "Dot 受付244d64ef: no legacy .tmp exists after successful appends");
        assertTrue(Files.readString(markerPath(opsPath), StandardCharsets.UTF_8)
                        .startsWith(MARKER_PREFIX + "\t")
                        && !Files.readString(markerPath(opsPath), StandardCharsets.UTF_8)
                                .contains("\tPENDING1\t"),
                "marker is back in normal form after successful appends");

        try (CookingOperationJournal reopened = new CookingOperationJournal(opsPath)) {
            assertFalse(reopened.isDegraded());
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                    reopened.readOperation(confirmedOp.toString()).orElseThrow().status());
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN,
                    reopened.readOperation(unknownOp.toString()).orElseThrow().status());
            assertTrue(reopened.isOperationUnknownRecorded(unknownOp.toString()),
                    "the unresolved record survives restart as retained evidence");
            CookingOperationJournal.OperationRecord compensated =
                    reopened.readOperation(parentOp.toString()).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.COMPENSATED, compensated.status());
            assertEquals(refundChild, compensated.compensatedBy());
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                    reopened.readOperation(refundChild).orElseThrow().status());

            // Key non-reuse evidence survives the restart: both fixed keys still resolve
            // to their recorded operations after reload.
            assertEquals(1, reopened.findOperationsByChargeKey(chargeKey1).size());
            assertTrue(reopened.findOperationsByChargeKey(chargeKey2).stream()
                    .anyMatch(op -> op.opId().equals(parentOp.toString())
                            && op.status() == CookingOperationJournal.OperationStatus.COMPENSATED));
            assertTrue(reopened.findOperationsByRefundKey(refundKey2).stream()
                    .anyMatch(op -> op.opId().equals(refundChild)));

            // Idempotent replay writes nothing; a conflicting reuse of the op is refused.
            assertTrue(reopened.beginOperation(confirmedOp.toString(), "AI_CHARGE", chargeKey1,
                    refundKey1, player.toString(), "ai_overflow", 100L, now));
            assertFalse(reopened.beginOperation(confirmedOp.toString(), "AI_CHARGE", chargeKey1,
                    refundKey1, player.toString(), "ai_overflow", 1L, now));
        }
        assertArrayEquals(afterBuild, Files.readAllBytes(opsPath),
                "reopen + idempotent replay must not add or erase lines");
        assertEquals(lineCount, Files.readAllLines(opsPath, StandardCharsets.UTF_8).size());
    }

    // ---- Dot監査 4482520f: true-first-run strictness, marker, runtime/restart loss ----

    private static Path establishDbWithPendingRow(Path caseDir, UUID player, String rowId, long now)
            throws Exception {
        Path dbPath = caseDir.resolve("cooking.db");
        Path opsPath = caseDir.resolve(CookingOperationJournal.FILE_NAME);
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            assertTrue(db.operationJournal().isEstablished());
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    rowId, player.toString(), "custom", "thing", 1, 0L, now));
            assertTrue(db.operationJournal().beginOperation(UUID.randomUUID().toString(),
                    "DELIVERY", "-", "-", player.toString(), rowId, 0L, now));
        }
        return opsPath;
    }

    @Test
    void realHandleBlocksRuntimeDeletionAndReplacementThenRestartMissingDegrades()
            throws Exception {
        // Dot 受付e0986325 (supersedes the former guard/probe premise): while the single
        // real read/write handle is held, the OS itself refuses delete and
        // REPLACE_EXISTING move of the journal (FILE_SHARE_DELETE is not shared), leaving
        // file, marker, memory and generation untouched and normal appends working. The
        // marker file is a separate file, so deleting it still degrades (marker-missing).
        // Only after close() releases the handle can the journal be deleted; a fresh
        // instance then sees the surviving marker and degrades as missing-journal.
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long now = 1_700_002_600_000L;

        Path opsPath = temp.resolve("op-runtime-delete-marker/cooking-durability-ops.tsv");
        Path replacement = opsPath.resolveSibling(
                opsPath.getFileName().toString() + ".replacement-guard");
        try (CookingOperationJournal journal = establishedJournal(opsPath)) {
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            byte[] durableBefore = Files.readAllBytes(opsPath);
            byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
            Files.write(replacement, durableBefore);
            assertThrows(IOException.class, () -> Files.delete(opsPath),
                    "real journal handle held: OS must refuse runtime deletion of the journal");
            assertThrows(IOException.class,
                    () -> Files.move(replacement, opsPath, StandardCopyOption.REPLACE_EXISTING),
                    "real journal handle held: OS must refuse runtime replacement of the journal");
            assertArrayEquals(durableBefore, Files.readAllBytes(opsPath),
                    "blocked delete/move leave the journal byte-identical");
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                    "blocked delete/move leave the marker byte-identical");
            assertFalse(journal.isDegraded(),
                    "blocked external delete/move must not degrade the live journal");
            assertNull(journal.issue());
            assertEquals(1L, journal.generation(), "generation is unchanged by blocked attacks");
            assertTrue(journal.markOperationProcessing(opId.toString()),
                    "normal appends continue on the guarded journal");
            assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                    journal.readRecordedOperation(opId.toString()).orElseThrow().status());
        }
        // Guard released by close(): deletion now succeeds, the marker survives, and a
        // fresh instance degrades as missing-journal without recreating anything.
        byte[] markerAfterClose = Files.readAllBytes(markerPath(opsPath));
        Files.delete(opsPath);
        try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
            assertTrue(restarted.isDegraded());
            assertEquals("missing-journal", restarted.issue());
            assertFalse(restarted.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "d-after-delete", 0L, now + 1));
            assertFalse(Files.exists(opsPath), "restart must not recreate the lost journal");
            assertArrayEquals(markerAfterClose, Files.readAllBytes(markerPath(opsPath)),
                    "surviving marker is left byte-identical");
        }

        // Marker deletion while live (marker is not guarded): still refuses and degrades,
        // while the guarded journal file itself remains byte-identical.
        Path markerDelPath = temp.resolve("op-runtime-delete-both/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = establishedJournal(markerDelPath)) {
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            byte[] journalBefore = Files.readAllBytes(markerDelPath);
            Files.delete(markerPath(markerDelPath));
            assertThrows(IOException.class, () -> Files.delete(markerDelPath),
                    "guard still blocks journal deletion after marker loss");
            assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "d-after-marker-delete", 0L, now + 1));
            assertTrue(journal.isDegraded());
            assertEquals("marker-missing-runtime", journal.issue());
            assertArrayEquals(journalBefore, Files.readAllBytes(markerDelPath),
                    "refused append writes nothing to the guarded journal");
            assertFalse(Files.exists(markerPath(markerDelPath)),
                    "plain append must not recreate a deleted marker");
        }
    }

    @Test
    void runtimeJournalTruncationLeavesStoredDbRowsUntouchedAndRefusesConfirms() throws Exception {
        // ① (DB side, Dot 受付e0986325): the real handle now blocks live deletion of the journal
        // at the OS level, but in-place truncation remains possible (WRITE is shared), so
        // the DB-side retention proof uses truncation: after it degrades the journal,
        // stored pending rows are unchanged and delete/confirm/compaction refuse through
        // the existing DB lifecycle gate (isOperationLifecycleBlocked -> isDegraded).
        Path caseDir = temp.resolve("op-runtime-delete-db");
        Path opsPath = caseDir.resolve(CookingOperationJournal.FILE_NAME);
        UUID player = UUID.randomUUID();
        long now = 1_700_002_700_000L;
        try (CookingDatabase db = new CookingDatabase(caseDir.resolve("cooking.db"))) {
            assertTrue(db.operationJournal().isEstablished());
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "runtime-del-row", player.toString(), "custom", "thing", 1, 0L, now));
            assertTrue(db.operationJournal().beginOperation(UUID.randomUUID().toString(),
                    "DELIVERY", "-", "-", player.toString(), "runtime-del-row", 0L, now));
            assertThrows(IOException.class, () -> Files.delete(opsPath),
                    "real journal handle held: OS refuses live deletion of the ops journal");
            byte[] headerBytes = (CookingOperationJournal.HEADER + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(opsPath, StandardOpenOption.WRITE)) {
                channel.truncate(headerBytes.length);
            }
            assertFalse(db.operationJournal().beginOperation(UUID.randomUUID().toString(),
                    "DELIVERY", "-", "-", player.toString(), "after-truncate", 0L, now + 1),
                    "next append after runtime truncation must refuse");
            assertTrue(db.operationJournal().isDegraded());
            assertEquals("journal-altered-runtime", db.operationJournal().issue());
            assertTrue(db.isOperationLifecycleBlocked(),
                    "degraded guard-bound journal blocks dependent side effects via the gate");
            assertArrayEquals(headerBytes, Files.readAllBytes(opsPath),
                    "refused append must not rewrite the truncated fragment");
            assertEquals(1, db.listPendingDeliveries(player).size(),
                    "stored DB rows are unchanged by the refused append");
            assertFalse(db.deletePendingDelivery("runtime-del-row"),
                    "confirm/delete stays refused while ops-degraded");
            assertFalse(db.compactDurabilityJournal(),
                    "compaction stays refused while ops-degraded");
            assertEquals(1, db.listPendingDeliveries(player).size());
        }
    }

    @Test
    void restartMissingJournalWithHistoryEvidenceDegradesWithoutRecreation() throws Exception {
        // ②: journal lost before restart while history evidence remains (marker kept; both
        // deleted with a pending DB row; legacy-journal records; a corrupt sibling trace;
        // marker-only). Every variant ops-degrades, creates no empty journal, and refuses
        // writes/compaction while safe reads still work.
        UUID player = UUID.randomUUID();
        long now = 1_700_002_750_000L;

        // (a) marker remains, journal deleted, DB has a pending row.
        Path dirA = temp.resolve("op-restart-missing-marker");
        Path opsA = establishDbWithPendingRow(dirA, player, "restart-row-a", now);
        Files.delete(opsA);
        try (CookingDatabase db = new CookingDatabase(dirA.resolve("cooking.db"))) {
            assertTrue(db.operationJournal().isDegraded());
            assertEquals("missing-journal", db.operationJournal().issue());
            assertTrue(FuguCookingPlugin.isStartupPublicationBlocked(db));
            assertFalse(Files.exists(opsA), "restart must not recreate the lost journal empty");
            assertTrue(Files.exists(markerPath(opsA)));
            assertFalse(db.operationJournal().beginOperation(UUID.randomUUID().toString(),
                    "DELIVERY", "-", "-", player.toString(), "after-restart", 0L, now + 1));
            assertFalse(Files.exists(opsA));
            assertFalse(db.compactDurabilityJournal());
            assertEquals(1, db.listPendingDeliveries(player).size(),
                    "read diagnostics still work while degraded");
            assertFalse(db.deletePendingDelivery("restart-row-a"));
        }

        // (b) journal + marker + lock all deleted; only the existing DB (pending row) proves
        // this is not a first run.
        Path dirB = temp.resolve("op-restart-missing-db-evidence");
        Path opsB = establishDbWithPendingRow(dirB, player, "restart-row-b", now);
        Files.delete(opsB);
        Files.delete(markerPath(opsB));
        Files.deleteIfExists(opsB.resolveSibling(CookingOperationJournal.FILE_NAME + ".lock"));
        try (CookingDatabase db = new CookingDatabase(dirB.resolve("cooking.db"))) {
            assertTrue(db.operationJournal().isDegraded());
            assertEquals("missing-journal", db.operationJournal().issue());
            assertTrue(FuguCookingPlugin.isStartupPublicationBlocked(db));
            assertFalse(Files.exists(opsB));
            assertFalse(Files.exists(markerPath(opsB)),
                    "restart must not fabricate a marker retroactively");
            assertFalse(db.operationJournal().beginOperation(UUID.randomUUID().toString(),
                    "DELIVERY", "-", "-", player.toString(), "after-restart", 0L, now + 1));
            assertFalse(Files.exists(opsB));
            assertFalse(db.compactDurabilityJournal());
            assertEquals(1, db.listPendingDeliveries(player).size());
            assertFalse(db.deletePendingDelivery("restart-row-b"));
        }

        // (c) legacy durability journal holds records; no DB and no ops journal yet.
        Path dirC = temp.resolve("op-restart-missing-legacy");
        Files.createDirectories(dirC);
        Path legacyC = dirC.resolve("cooking-durability-journal.jsonl");
        Files.writeString(legacyC, "DELIVERY_PROG\t42\t1\n", StandardCharsets.UTF_8);
        byte[] legacyCBefore = Files.readAllBytes(legacyC);
        Path opsC = dirC.resolve(CookingOperationJournal.FILE_NAME);
        try (CookingDatabase db = new CookingDatabase(dirC.resolve("cooking.db"))) {
            assertTrue(db.operationJournal().isDegraded());
            assertEquals("missing-journal", db.operationJournal().issue());
            assertTrue(FuguCookingPlugin.isStartupPublicationBlocked(db));
            assertFalse(Files.exists(opsC));
            assertFalse(Files.exists(markerPath(opsC)));
            assertFalse(db.operationJournal().beginOperation(UUID.randomUUID().toString(),
                    "DELIVERY", "-", "-", player.toString(), "after-restart", 0L, now + 1));
            assertFalse(Files.exists(opsC));
            assertFalse(db.compactDurabilityJournal());
            assertArrayEquals(legacyCBefore, Files.readAllBytes(legacyC));
        }

        // (d) a corrupt sibling trace (preservation copy) with no DB/ops/marker at all.
        Path dirD = temp.resolve("op-restart-missing-corrupt-sibling");
        Files.createDirectories(dirD);
        Files.writeString(dirD.resolve(CookingOperationJournal.FILE_NAME + ".corrupt-123"),
                "preserved\n", StandardCharsets.UTF_8);
        Path opsD = dirD.resolve(CookingOperationJournal.FILE_NAME);
        try (CookingDatabase db = new CookingDatabase(dirD.resolve("cooking.db"))) {
            assertTrue(db.operationJournal().isDegraded());
            assertEquals("missing-journal", db.operationJournal().issue());
            assertFalse(Files.exists(opsD));
            assertFalse(Files.exists(markerPath(opsD)));
            assertFalse(db.operationJournal().beginOperation(UUID.randomUUID().toString(),
                    "DELIVERY", "-", "-", player.toString(), "after-restart", 0L, now + 1));
            assertFalse(Files.exists(opsD));
        }

        // (e) marker-only: DB and journal both deleted before restart, marker remains.
        Path dirE = temp.resolve("op-restart-missing-marker-only");
        Path opsE = establishDbWithPendingRow(dirE, player, "restart-row-e", now);
        Files.delete(opsE);
        Files.delete(dirE.resolve("cooking.db"));
        Files.deleteIfExists(dirE.resolve("cooking.db-wal"));
        Files.deleteIfExists(dirE.resolve("cooking.db-shm"));
        try (CookingDatabase db = new CookingDatabase(dirE.resolve("cooking.db"))) {
            assertTrue(db.operationJournal().isDegraded());
            assertEquals("missing-journal", db.operationJournal().issue());
            assertFalse(Files.exists(opsE), "marker-only restart must not recreate the journal");
            assertTrue(Files.exists(markerPath(opsE)));
            assertFalse(db.operationJournal().beginOperation(UUID.randomUUID().toString(),
                    "DELIVERY", "-", "-", player.toString(), "after-restart", 0L, now + 1));
            assertFalse(Files.exists(opsE));
        }
    }

    @Test
    void runtimeTruncateSameSizeReplacementUnestablishedAppendAndMarkerDamageRefuse()
            throws Exception {
        // ③: truncate / same-size replacement / unestablished append / marker damage, at
        // runtime and across restart, all refuse with fixed reasons and write nothing.
        UUID player = UUID.randomUUID();
        long now = 1_700_002_800_000L;

        // Truncate to a header-only fragment while live.
        Path truncPath = temp.resolve("op-runtime-truncate/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = establishedJournal(truncPath)) {
            UUID opId = UUID.randomUUID();
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            byte[] headerBytes = (CookingOperationJournal.HEADER + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(truncPath,
                    StandardOpenOption.WRITE)) {
                channel.truncate(headerBytes.length);
            }
            assertFalse(journal.markOperationProcessing(opId.toString()),
                    "truncate to a header-only fragment must refuse the next append");
            assertEquals("journal-altered-runtime", journal.issue());
            assertArrayEquals(headerBytes, Files.readAllBytes(truncPath),
                    "refused append must not rewrite the fragment");
        }

        // Same-size replacement while live (one digit changed; length identical).
        Path swapPath = temp.resolve("op-runtime-samesize/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = establishedJournal(swapPath)) {
            UUID opId = UUID.randomUUID();
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            String text = Files.readString(swapPath, StandardCharsets.UTF_8);
            String swapped = text.replace("\t100\t", "\t900\t");
            assertEquals(text.length(), swapped.length());
            Files.write(swapPath, swapped.getBytes(StandardCharsets.UTF_8));
            assertFalse(journal.markOperationProcessing(opId.toString()),
                    "same-size replacement must refuse the next append");
            assertEquals("journal-altered-runtime", journal.issue());
            assertArrayEquals(swapped.getBytes(StandardCharsets.UTF_8),
                    Files.readAllBytes(swapPath),
                    "refused append must not overwrite the replacement bytes");
        }

        // Unestablished append: a plain constructor on a fresh path creates nothing.
        Path freshPath = temp.resolve("op-unestablished/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = new CookingOperationJournal(freshPath)) {
            assertFalse(journal.isEstablished());
            assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "never-established", 0L, now));
            assertEquals("journal-not-established", journal.issue());
            assertFalse(Files.exists(freshPath),
                    "unestablished append must create no journal file");
            assertFalse(Files.exists(markerPath(freshPath)),
                    "unestablished append must create no marker");
        }

        // Marker deletion while live: refuse, never recreate.
        Path markerDelPath = temp.resolve("op-runtime-marker-delete/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = establishedJournal(markerDelPath)) {
            UUID opId = UUID.randomUUID();
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            Files.delete(markerPath(markerDelPath));
            assertFalse(journal.markOperationProcessing(opId.toString()));
            assertEquals("marker-missing-runtime", journal.issue());
            assertFalse(Files.exists(markerPath(markerDelPath)),
                    "plain append must not recreate a deleted marker");
        }

        // Marker corruption while live: refuse, never repair.
        Path markerCorruptPath =
                temp.resolve("op-runtime-marker-corrupt/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = establishedJournal(markerCorruptPath)) {
            UUID opId = UUID.randomUUID();
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            byte[] opsBefore = Files.readAllBytes(markerCorruptPath);
            Files.writeString(markerPath(markerCorruptPath), "tampered\n",
                    StandardCharsets.UTF_8);
            assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "after-marker-corrupt", 0L, now + 1));
            assertEquals("marker-altered-runtime", journal.issue());
            assertEquals("tampered\n",
                    Files.readString(markerPath(markerCorruptPath), StandardCharsets.UTF_8),
                    "corrupt marker must not be repaired by a plain append");
            assertArrayEquals(opsBefore, Files.readAllBytes(markerCorruptPath));
        }

        // Restart onto a header-only fragment whose token marker survives: bad-init.
        Path fragPath = temp.resolve("op-restart-fragment/cooking-durability-ops.tsv");
        UUID fragOp = UUID.randomUUID();
        try (CookingOperationJournal journal = establishedJournal(fragPath)) {
            assertTrue(journal.beginOperation(fragOp.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
        }
        byte[] headerOnly = (CookingOperationJournal.HEADER + "\n")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(fragPath, headerOnly);
        try (CookingOperationJournal journal = new CookingOperationJournal(fragPath)) {
            assertTrue(journal.isDegraded(),
                    "token marker with a header-only fragment must degrade at load");
            assertEquals("bad-init", journal.issue());
            assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "after-fragment", 0L, now + 1));
            assertArrayEquals(headerOnly, Files.readAllBytes(fragPath));
        }

        // Restart with a corrupted marker: marker-altered, journal bytes untouched.
        Path markerRestartPath =
                temp.resolve("op-restart-marker-corrupt/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = establishedJournal(markerRestartPath)) {
            assertTrue(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "marker-restart-op", 0L, now));
        }
        byte[] opsBeforeRestart = Files.readAllBytes(markerRestartPath);
        Files.writeString(markerPath(markerRestartPath), "tampered\n", StandardCharsets.UTF_8);
        try (CookingOperationJournal journal = new CookingOperationJournal(markerRestartPath)) {
            assertTrue(journal.isDegraded());
            assertEquals("marker-altered", journal.issue());
            assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "after-restart-marker-corrupt", 0L, now + 1));
        }
        assertArrayEquals(opsBeforeRestart, Files.readAllBytes(markerRestartPath));
    }

    @Test
    void identicalContentReplacementIsBlockedByHandleAndSameHandleIdentityMismatchRefuses()
            throws Exception {
        // Dot 受付e0986325 (supersedes the former separate-probe premise):
        // (1) with the real Windows write handle held, the OS refuses the
        // REPLACE_EXISTING move of a byte-identical replacement outright, so the live
        // journal stays healthy and appendable; (2) if re-reading that same handle ever
        // yields a different identity than the bound one (injected through the handle
        // seam -- same-handle re-read returning another ID), the next append refuses
        // before the first byte with identity-unbound, file/memory unchanged.
        // No path-derived identity (fileKey/creationTime/content/size) is consulted and
        // no separate probe handle exists.
        UUID player = UUID.randomUUID();
        long now = 1_700_003_100_000L;

        Path opsPath = temp.resolve("op-runtime-identity-replace/cooking-durability-ops.tsv");
        UUID opId = UUID.randomUUID();
        try (CookingOperationJournal journal = establishedJournal(opsPath)) {
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            byte[] durableBytes = Files.readAllBytes(opsPath);
            Path replacement = opsPath.resolveSibling(
                    opsPath.getFileName().toString() + ".replacement-identity");
            Files.write(replacement, durableBytes);
            assertThrows(IOException.class,
                    () -> Files.move(replacement, opsPath, StandardCopyOption.REPLACE_EXISTING),
                    "real journal handle held: OS must refuse replacing the journal with another file entity");
            assertArrayEquals(durableBytes, Files.readAllBytes(opsPath),
                    "blocked replacement leaves the journal byte-identical");
            assertFalse(journal.isDegraded());
            assertNull(journal.issue());
            assertTrue(journal.markOperationProcessing(opId.toString()),
                    "own appends continue on the same held real entity");
        }

        // Seam injection (additional ③): same-handle re-read returns a different identity.
        Path seamPath = temp.resolve("op-same-handle-identity-mismatch/cooking-durability-ops.tsv");
        UUID seamOp = UUID.randomUUID();
        UUID nextOpId = UUID.randomUUID();
        FakeHandleFactory factory = new FakeHandleFactory();
        try (CookingOperationJournal journal = new CookingOperationJournal(seamPath, factory)) {
            assertTrue(journal.initializeDurably());
            assertTrue(journal.beginOperation(seamOp.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            byte[] durableBytes = Files.readAllBytes(seamPath);
            factory.createdHandle().useDifferentCurrentIdentity();
            assertFalse(journal.beginOperation(nextOpId.toString(), "DELIVERY", "-", "-",
                    player.toString(), "after-identity-mismatch", 0L, now + 1),
                    "same-handle identity re-read mismatch must refuse before writing");
            assertTrue(journal.isDegraded());
            assertEquals("identity-unbound", journal.issue());
            assertEquals(-1L, journal.generation(),
                    "generation expires, so dependent side effects stay gated off");
            assertArrayEquals(durableBytes, Files.readAllBytes(seamPath),
                    "refused append writes zero bytes");
            assertTrue(journal.readOperation(nextOpId.toString()).isEmpty(),
                    "memory unchanged: refused operation is not recorded");
            assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                    journal.readRecordedOperation(seamOp.toString()).orElseThrow().status(),
                    "memory unchanged: existing recorded operation is untouched");
            assertFalse(journal.markOperationProcessing(seamOp.toString()),
                    "further writes stay refused while degraded");
            assertFalse(factory.createdHandle().isClosedHandle(),
                    "real handle stays held (and blocking) until close()");
        }
        assertTrue(factory.createdHandle().isClosedHandle(),
                "close() must release the real handle");
    }

    @Test
    void generationAndIdempotentReplayRevalidateAfterRuntimeAlteration() throws Exception {
        // P2 follow-up (Dot 5cbcc32f) under the Dot 受付e0986325 real handle: live deletion is
        // now refused by the OS while the handle is held (a), so generation/replay
        // revalidation is exercised through the remaining live alteration that WRITE
        // sharing permits — in-place truncation/external bytes (b)-(d) — which must
        // degrade exactly as runtime deletion did before. Close-then-delete restart
        // detection is covered by the handle/deletion tests above.
        UUID player = UUID.randomUUID();
        long now = 1_700_003_000_000L;
        byte[] headerBytes = (CookingOperationJournal.HEADER + "\n")
                .getBytes(StandardCharsets.UTF_8);

        // (a) Generation check: OS-blocked deletion leaves the generation current.
        Path genPath = temp.resolve("op-generation-runtime-delete/cooking-durability-ops.tsv");
        UUID genOp = UUID.randomUUID();
        try (CookingOperationJournal journal = establishedJournal(genPath)) {
            assertTrue(journal.beginOperation(genOp.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            long generation = journal.generation();
            assertEquals(1L, generation);
            assertTrue(journal.isGenerationCurrent(generation));
            assertThrows(IOException.class, () -> Files.delete(genPath),
                    "real journal handle held: OS must refuse runtime deletion");
            assertTrue(journal.isGenerationCurrent(generation),
                    "generation remains current after the blocked deletion");
            assertFalse(journal.isDegraded());
            assertTrue(Files.isRegularFile(genPath));
            // In-place truncation (WRITE-shared) does expire the generation.
            try (FileChannel channel = FileChannel.open(genPath, StandardOpenOption.WRITE)) {
                channel.truncate(headerBytes.length);
            }
            assertFalse(journal.isGenerationCurrent(generation),
                    "generation check must revalidate instead of returning stale true");
            assertEquals(-1L, journal.generation());
            assertTrue(journal.isDegraded());
            assertEquals("journal-altered-runtime", journal.issue());
            assertArrayEquals(headerBytes, Files.readAllBytes(genPath));
        }

        // (b) Identical-payload begin replay after in-place truncation.
        Path replayPath = temp.resolve("op-replay-runtime-delete/cooking-durability-ops.tsv");
        UUID replayOp = UUID.randomUUID();
        try (CookingOperationJournal journal = establishedJournal(replayPath)) {
            assertTrue(journal.beginOperation(replayOp.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            try (FileChannel channel = FileChannel.open(replayPath, StandardOpenOption.WRITE)) {
                channel.truncate(headerBytes.length);
            }
            assertFalse(journal.beginOperation(replayOp.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now),
                    "begin replay must revalidate instead of trusting memory");
            assertTrue(journal.isDegraded());
            assertEquals("journal-altered-runtime", journal.issue());
            assertArrayEquals(headerBytes, Files.readAllBytes(replayPath));
        }

        // (c) Already-PROCESSING / already-CONFIRMED replays after external alteration.
        Path processingPath =
                temp.resolve("op-processing-replay-runtime-delete/cooking-durability-ops.tsv");
        UUID processingOp = UUID.randomUUID();
        try (CookingOperationJournal journal = establishedJournal(processingPath)) {
            assertTrue(journal.beginOperation(processingOp.toString(), "AI_CHARGE",
                    "cook-sink-x", "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(processingOp.toString()));
            Files.writeString(processingPath, "OP_UNKNOWN\t" + processingOp + "\tEXTERNAL\n",
                    StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            assertFalse(journal.markOperationProcessing(processingOp.toString()),
                    "processing replay must revalidate instead of trusting memory");
            assertTrue(journal.isDegraded());
            assertEquals("journal-altered-runtime", journal.issue());
        }

        Path confirmedPath =
                temp.resolve("op-confirmed-replay-runtime-delete/cooking-durability-ops.tsv");
        UUID confirmedOp = UUID.randomUUID();
        try (CookingOperationJournal journal = establishedJournal(confirmedPath)) {
            assertTrue(journal.beginOperation(confirmedOp.toString(), "AI_CHARGE",
                    "cook-sink-x", "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(confirmedOp.toString()));
            assertTrue(journal.markOperationConfirmed(confirmedOp.toString()));
            try (FileChannel channel = FileChannel.open(confirmedPath, StandardOpenOption.WRITE)) {
                channel.truncate(headerBytes.length);
            }
            assertFalse(journal.markOperationConfirmed(confirmedOp.toString()),
                    "confirmed replay must revalidate instead of trusting memory");
            assertTrue(journal.isDegraded());
            assertEquals("journal-altered-runtime", journal.issue());
            assertArrayEquals(headerBytes, Files.readAllBytes(confirmedPath));
        }
    }

    @Test
    void sameHandleIdentityReReadFailureRefusesAppendBeforeWriting() throws Exception {
        // Dot 受付e0986325 append-time loss (replaces the former probe-failure case): the
        // same-handle identity re-read now fails (IOException) -- there is no separate
        // probe to fall back to, the bound identity cannot be proven, so the append
        // refuses before the first byte as identity-unbound: degrade, zero appended
        // bytes, generation expired (dependent side effects stay gated), memory untouched.
        UUID player = UUID.randomUUID();
        long now = 1_700_003_200_000L;
        Path appendPath = temp.resolve("op-handle-identity-failure/cooking-durability-ops.tsv");
        UUID opId = UUID.randomUUID();
        UUID nextOpId = UUID.randomUUID();
        FakeHandleFactory factory = new FakeHandleFactory();
        try (CookingOperationJournal journal = new CookingOperationJournal(appendPath, factory)) {
            assertTrue(journal.initializeDurably());
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            byte[] durableBytes = Files.readAllBytes(appendPath);
            factory.createdHandle().useFailingCurrentIdentity();
            assertFalse(journal.beginOperation(nextOpId.toString(), "DELIVERY", "-", "-",
                    player.toString(), "after-identity-failure", 0L, now + 1),
                    "append without a provable handle-bound identity must refuse before writing");
            assertTrue(journal.isDegraded());
            assertEquals("identity-unbound", journal.issue());
            assertEquals(-1L, journal.generation());
            assertArrayEquals(durableBytes, Files.readAllBytes(appendPath),
                    "refused append writes zero bytes and leaves the file unchanged");
            assertTrue(journal.readOperation(nextOpId.toString()).isEmpty(),
                    "memory unchanged: refused operation is not recorded");
            assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                    journal.readRecordedOperation(opId.toString()).orElseThrow().status(),
                    "memory unchanged: existing recorded operation is untouched");
        }
        assertTrue(factory.createdHandle().isClosedHandle(),
                "close() must release the real handle");
    }

    @Test
    void handleEstablishmentFailureFailsClosedWithoutWriting() throws Exception {
        // Dot 受付e0986325 establishment loss (injected through the handle seam;
        // additional ④): a real handle that cannot be opened (incl. the non-Windows /
        // FFM-unavailable equivalent), or whose bound identity is unavailable (null or
        // throwing), at initialization and at load, all fail closed as
        // exclusive-guard-failed: degraded, never established, marker never created, zero
        // operation lines, and refused appends write nothing further. Dependent side
        // effects stay off because generation() is expired and every transition refuses
        // (the same isDegraded gate CookingDatabase consults). The writer-lock (.lock)
        // file created by the constructor is a separate file and is not the journal.
        UUID player = UUID.randomUUID();
        long now = 1_700_003_200_001L;
        CookingOperationJournal.HandleFactory throwingFactory = handleOpenFailingFactory();

        // (a) Initialization-time: handle open throws before CREATE_NEW, so (expectation
        // change vs. the former guard-after-create flow) not even an empty journal file
        // exists; no marker, no operation line ever. Nothing is created or appended.
        Path initPath = temp.resolve("op-handle-unavailable-init/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = new CookingOperationJournal(
                initPath, throwingFactory)) {
            assertFalse(journal.initializeDurably(),
                    "durable initialization without the real handle must fail closed");
            assertTrue(journal.isDegraded());
            assertEquals("exclusive-guard-failed", journal.issue());
            assertFalse(journal.isEstablished());
            assertEquals(-1L, journal.generation());
            assertFalse(Files.exists(markerPath(initPath)),
                    "existence marker must not be created when the handle is unavailable");
            assertFalse(Files.exists(initPath),
                    "CREATE_NEW never ran: no journal file may be created when open fails");
            assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "after-handle-init-fail", 0L, now + 1));
            assertFalse(Files.exists(initPath),
                    "a refused append after failed initialization creates nothing");
            assertFalse(Files.exists(markerPath(initPath)));
        }

        // (b) Initialization-time: CREATE_NEW opens but its bound identity is unavailable
        // (null injected on the wrapping handle). The unusable handle must be closed
        // again before anything is written, marker never created.
        FakeHandleFactory nullIdFactory = new FakeHandleFactory();
        nullIdFactory.presetNullBoundIdentity();
        Path nullInitPath = temp.resolve("op-handle-null-id-init/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = new CookingOperationJournal(
                nullInitPath, nullIdFactory)) {
            assertFalse(journal.initializeDurably());
            assertTrue(journal.isDegraded());
            assertEquals("exclusive-guard-failed", journal.issue());
            assertFalse(journal.isEstablished());
            assertFalse(Files.exists(markerPath(nullInitPath)));
            assertTrue(nullIdFactory.createdHandle().isClosedHandle(),
                    "a handle with no bound identity must be released at establishment");
            byte[] initBytes = Files.isRegularFile(nullInitPath)
                    ? Files.readAllBytes(nullInitPath) : new byte[0];
            assertFalse(new String(initBytes, StandardCharsets.UTF_8).contains("OP_BEGIN"),
                    "no operation line may be written without a bound identity");
            assertEquals(0, initBytes.length,
                    "identity is bound before the first write: the created file stays empty");
        }

        // (c) Initialization-time: reading the bound identity throws. Same fail-closed.
        FakeHandleFactory throwingIdFactory = new FakeHandleFactory();
        throwingIdFactory.presetFailingBoundIdentityCall();
        Path throwInitPath = temp.resolve("op-handle-throwing-id-init/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = new CookingOperationJournal(
                throwInitPath, throwingIdFactory)) {
            assertFalse(journal.initializeDurably());
            assertTrue(journal.isDegraded());
            assertEquals("exclusive-guard-failed", journal.issue());
            assertFalse(journal.isEstablished());
            assertFalse(Files.exists(markerPath(throwInitPath)));
            assertTrue(throwingIdFactory.createdHandle().isClosedHandle(),
                    "a handle whose identity read fails must be released");
        }

        // (d) Load-time: an already-established journal reopened with a handle that cannot
        // be opened (non-Windows / FFM-unavailable equivalent) degrades before consuming
        // content; bytes unchanged, writes refused.
        Path loadPath = temp.resolve("op-handle-unavailable-load/cooking-durability-ops.tsv");
        UUID loadOp = UUID.randomUUID();
        try (CookingOperationJournal journal = establishedJournal(loadPath)) {
            assertTrue(journal.beginOperation(loadOp.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
        }
        byte[] establishedBytes = Files.readAllBytes(loadPath);
        try (CookingOperationJournal journal = new CookingOperationJournal(
                loadPath, throwingFactory)) {
            assertTrue(journal.isDegraded(),
                    "load without the real handle must degrade (exclusive-guard-failed)");
            assertEquals("exclusive-guard-failed", journal.issue());
            assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "after-handle-load-fail", 0L, now + 1));
            assertTrue(journal.readOperation(loadOp.toString()).isEmpty(),
                    "a handle-less load consumes no operation history");
        }
        assertArrayEquals(establishedBytes, Files.readAllBytes(loadPath),
                "load-time handle failure must not modify the established journal");
    }

    @Test
    void trueFirstRunInitializesDurablyAndPreMarkerJournalDegradesWithoutBackfill() throws Exception {
        // ④: proven true first run durably initializes header+INIT+marker, subsequent
        // appends succeed, and restarts are clean. ⑤ (Dot 受付65da006d): a valid pre-marker
        // journal (older build's first-append shape) with a certainly-absent marker is
        // isolated instead -- marker-missing-legacy, no adoption, no static-marker
        // backfill -- and the legacy reader/compaction still never touches the ops file
        // (no OP_* in legacy).
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long now = 1_700_002_900_000L;

        Path opsPath = temp.resolve("op-true-first/cooking-durability-ops.tsv");
        try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
            assertFalse(journal.isEstablished());
            assertFalse(Files.exists(opsPath));
            assertFalse(Files.exists(markerPath(opsPath)));
            assertTrue(journal.initializeDurably(), "proven true first run initializes");
            assertTrue(journal.initializeDurably(),
                    "already-established revalidation is idempotent");
            assertTrue(journal.isEstablished());
            assertTrue(Files.isRegularFile(markerPath(opsPath)));
            List<String> lines = Files.readAllLines(opsPath, StandardCharsets.UTF_8);
            assertEquals(CookingOperationJournal.HEADER, lines.get(0));
            assertTrue(lines.get(1).startsWith("OP_INIT\t"), lines.get(1));
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(opId.toString()));
        }
        try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
            assertFalse(restarted.isDegraded());
            assertTrue(restarted.isEstablished());
            CookingOperationJournal.OperationRecord afterRestart =
                    restarted.readOperation(opId.toString()).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, afterRestart.status());
            assertEquals("PROCESSING_RESTART", afterRestart.reasonCode());
            assertTrue(restarted.markOperationConfirmed(opId.toString()),
                    "append after a clean restart succeeds");
        }
        try (CookingOperationJournal reopened = new CookingOperationJournal(opsPath)) {
            assertFalse(reopened.isDegraded());
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                    reopened.readOperation(opId.toString()).orElseThrow().status());
        }

        // DB-level true first run: constructor establishes journal+marker before publication.
        Path dbDir = temp.resolve("op-true-first-db");
        Path dbPath = dbDir.resolve("cooking.db");
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            assertFalse(db.isOperationLifecycleBlocked());
            assertFalse(FuguCookingPlugin.isStartupPublicationBlocked(db));
            assertTrue(db.operationJournal().isEstablished());
            assertTrue(Files.isRegularFile(
                    dbPath.resolveSibling(CookingOperationJournal.FILE_NAME)));
            assertTrue(Files.isRegularFile(
                    dbPath.resolveSibling(CookingOperationJournal.MARKER_FILE_NAME)));
        }

        // Pre-marker legacy fixture: header + OP_BEGIN written directly (no INIT, no marker).
        // Dot 受付65da006d: marker absence alone never adopts or backfills, for either
        // generation -- degrade as marker-missing-legacy, content not adopted, journal and
        // (absent) marker unchanged, dependent operations stopped, re-load inert.
        Path legacyOpsPath = temp.resolve("op-premarker/cooking-durability-ops.tsv");
        Files.createDirectories(legacyOpsPath.getParent());
        UUID legacyOp = UUID.randomUUID();
        byte[] legacyBytes = (CookingOperationJournal.HEADER + "\n"
                + "OP_BEGIN\t" + legacyOp + "\t-\tAI_CHARGE\tAI_CHARGE\tcook-sink-x"
                + "\tcook-refund-x\t-\t" + player + "\tai_overflow\t100\t" + now + "\n")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(legacyOpsPath, legacyBytes);
        assertFalse(Files.exists(markerPath(legacyOpsPath)));
        try (CookingOperationJournal journal = new CookingOperationJournal(legacyOpsPath)) {
            assertTrue(journal.isDegraded());
            assertEquals("marker-missing-legacy", journal.issue());
            assertTrue(journal.fileExistedAtLoad());
            assertFalse(journal.markerExistedAtLoad());
            assertFalse(journal.isEstablished());
            assertEquals(-1L, journal.generation());
            assertTrue(journal.readOperations().isEmpty(),
                    "pre-marker content is never adopted without its marker");
            assertTrue(journal.readOperation(legacyOp.toString()).isEmpty());
            assertFalse(journal.readRecordedOperation(legacyOp.toString()).isPresent());
            assertFalse(journal.initializeDurably());
            assertEquals("marker-missing-legacy", journal.issue(),
                    "initialize must not backfill a legacy marker");
            assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "after-marker-missing-legacy", 0L, now + 1));
            assertFalse(journal.markOperationProcessing(legacyOp.toString()));
            assertFalse(Files.exists(markerPath(legacyOpsPath)),
                    "marker is never recreated on marker absence alone");
        }
        assertFalse(Files.exists(markerPath(legacyOpsPath)));
        assertArrayEquals(legacyBytes, Files.readAllBytes(legacyOpsPath),
                "original pre-marker journal is byte-identical (never rewritten by the fence)");
        assertEquals(1, preservationCopies(legacyOpsPath).size(),
                "same-handle preservation copy of the fenced legacy journal");
        assertArrayEquals(legacyBytes, Files.readAllBytes(
                legacyOpsPath.resolveSibling(preservationCopies(legacyOpsPath).get(0))));
        // Re-load of the still-marker-less legacy journal: same fixed degradation, still
        // no backfill/adoption and no journal/marker side effect (one more copy only).
        try (CookingOperationJournal restarted = new CookingOperationJournal(legacyOpsPath)) {
            assertTrue(restarted.isDegraded());
            assertEquals("marker-missing-legacy", restarted.issue());
            assertFalse(restarted.isEstablished());
            assertTrue(restarted.readOperation(legacyOp.toString()).isEmpty());
        }
        assertFalse(Files.exists(markerPath(legacyOpsPath)),
                "re-load must not backfill the legacy marker either");
        assertArrayEquals(legacyBytes, Files.readAllBytes(legacyOpsPath));

        // Header-only pre-marker fragment (no INIT, no operations) + absent marker:
        // the same marker-missing-legacy isolation (never a static-marker backfill).
        Path headerOnlyPath = temp.resolve("op-premarker-header-only/cooking-durability-ops.tsv");
        Files.createDirectories(headerOnlyPath.getParent());
        byte[] headerOnlyBytes = (CookingOperationJournal.HEADER + "\n")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(headerOnlyPath, headerOnlyBytes);
        try (CookingOperationJournal journal = new CookingOperationJournal(headerOnlyPath)) {
            assertTrue(journal.isDegraded());
            assertEquals("marker-missing-legacy", journal.issue());
            assertFalse(journal.isEstablished());
            assertTrue(journal.readOperations().isEmpty());
            assertFalse(Files.exists(markerPath(headerOnlyPath)));
        }
        assertFalse(Files.exists(markerPath(headerOnlyPath)));
        assertArrayEquals(headerOnlyBytes, Files.readAllBytes(headerOnlyPath));

        // Legacy reader compat: legacy appends/compaction leave the ops file byte-identical
        // and the legacy file never gains OP_* lines.
        Path dir = temp.resolve("op-legacy-compat");
        Path legacyPath = dir.resolve("cooking-durability-journal.jsonl");
        Path opsCompatPath = dir.resolve(CookingOperationJournal.FILE_NAME);
        try (CookingOperationJournal journal = establishedJournal(opsCompatPath)) {
            assertTrue(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY", "-",
                    "-", player.toString(), "compat-op", 0L, now));
        }
        byte[] opsBefore = Files.readAllBytes(opsCompatPath);
        DurabilityJournal legacy = new DurabilityJournal(legacyPath);
        assertTrue(legacy.appendDeliveryProgress(7L, 1));
        assertTrue(legacy.compact(Set.of(), Set.of(), Set.of()));
        assertArrayEquals(opsBefore, Files.readAllBytes(opsCompatPath),
                "legacy appends/compaction must not modify the operation journal file");
        assertTrue(Files.readAllLines(legacyPath, StandardCharsets.UTF_8).stream()
                        .noneMatch(line -> line.startsWith("OP_")),
                "the legacy journal must never contain operation-lifecycle lines");
    }

    // ---- Dot 受付244d64ef: pending boundary inside the permanent marker (unconfirmed tail) ----

    @Test
    void successfulAppendRestoresNormalMarkerAndLeavesNoTmp() throws Exception {
        // Expectation basis (Dot 受付244d64ef ①, Dot 受付2e7a8185 P1): every successful
        // append goes normal -> pending (in-place pending rewrite, recorded by the
        // wrapping rewrite store) -> normal (only via the .next-staged atomic restore,
        // recorded by the restore store; never an in-place normal rewrite), creates no
        // legacy .tmp and leaves no .next behind, and a clean restart adopts the
        // journal normally. The .tmp name itself stays the legacy trace
        // CookingDatabase already detects.
        assertEquals(CookingOperationJournal.FILE_NAME + ".tmp",
                CookingOperationJournal.PENDING_FILE_NAME,
                "legacy .tmp sibling name kept for CookingDatabase trace detection");
        assertEquals(CookingOperationJournal.MARKER_FILE_NAME + ".next",
                CookingOperationJournal.NEXT_FILE_NAME,
                ".next staging sibling of the permanent marker");
        assertEquals(CookingOperationJournal.FILE_NAME + ".exists.next",
                CookingOperationJournal.NEXT_FILE_NAME);
        Path opsPath = temp.resolve("op-pending-success/cooking-durability-ops.tsv");
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long now = 1_700_004_100_000L;
        FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
        FakeNormalMarkerRestoreStore restoreStore = new FakeNormalMarkerRestoreStore();
        try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                CookingOperationJournal.DEFAULT_HANDLE_FACTORY, markerStore, restoreStore,
                CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
            assertTrue(journal.initializeDurably());
            String normalMarker = Files.readString(markerPath(opsPath),
                    StandardCharsets.UTF_8);
            String token = markerTokenOfNormal(normalMarker);
            assertFalse(Files.exists(pendingPath(opsPath)),
                    "initialization itself creates no legacy .tmp");
            assertFalse(existsNoFollow(nextPath(opsPath)),
                    "initialization itself creates no .next staging file");
            assertEquals(nextPath(opsPath), journal.nextPath());
            assertTrue(markerStore.recordedContents().isEmpty(),
                    "marker creation at initialization is not an append rewrite");
            assertTrue(restoreStore.recordedContents().isEmpty(),
                    "no atomic restore is attempted by initialization");

            long sizeBeforeBegin = Files.size(opsPath);
            assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                    "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            assertFalse(Files.exists(pendingPath(opsPath)),
                    "no legacy .tmp after verified OP_BEGIN");
            assertFalse(existsNoFollow(nextPath(opsPath)),
                    "successful atomic move consumes .next after verified OP_BEGIN");
            assertEquals(normalMarker,
                    Files.readString(markerPath(opsPath), StandardCharsets.UTF_8),
                    "normal marker restored after verified OP_BEGIN");
            long sizeBeforeProcessing = Files.size(opsPath);
            byte[] beginLine = Arrays.copyOfRange(Files.readAllBytes(opsPath),
                    Math.toIntExact(sizeBeforeBegin), Math.toIntExact(sizeBeforeProcessing));

            assertTrue(journal.markOperationProcessing(opId.toString()));
            assertFalse(Files.exists(pendingPath(opsPath)),
                    "no legacy .tmp after verified OP_PROCESSING");
            assertFalse(existsNoFollow(nextPath(opsPath)),
                    "successful atomic move consumes .next after verified OP_PROCESSING");
            assertEquals(normalMarker,
                    Files.readString(markerPath(opsPath), StandardCharsets.UTF_8),
                    "normal marker restored after verified OP_PROCESSING");
            long sizeBeforeConfirm = Files.size(opsPath);
            byte[] processingLine = Arrays.copyOfRange(Files.readAllBytes(opsPath),
                    Math.toIntExact(sizeBeforeProcessing), Math.toIntExact(sizeBeforeConfirm));

            assertTrue(journal.markOperationConfirmed(opId.toString()));
            assertFalse(Files.exists(pendingPath(opsPath)),
                    "no legacy .tmp after verified OP_CONFIRMED");
            assertFalse(existsNoFollow(nextPath(opsPath)),
                    "successful atomic move consumes .next after verified OP_CONFIRMED");
            assertEquals(normalMarker,
                    Files.readString(markerPath(opsPath), StandardCharsets.UTF_8),
                    "normal marker restored after verified OP_CONFIRMED");
            byte[] confirmLine = Arrays.copyOfRange(Files.readAllBytes(opsPath),
                    Math.toIntExact(sizeBeforeConfirm), Math.toIntExact(Files.size(opsPath)));

            // Per append: pending form rewritten in place first (rewrite store records
            // pending contents only), normal form committed only after verification
            // through the .next atomic restore (restore store records normal contents).
            assertEquals(List.of(
                    expectedPendingMarkerContent(token, sizeBeforeBegin, beginLine),
                    expectedPendingMarkerContent(token, sizeBeforeProcessing, processingLine),
                    expectedPendingMarkerContent(token, sizeBeforeConfirm, confirmLine)),
                    markerStore.recordedContents(),
                    "each append rewrites only the pending form in place, before writing");
            assertEquals(3, markerStore.pendingWriteCalls());
            assertEquals(List.of(normalMarker, normalMarker, normalMarker),
                    restoreStore.recordedContents(),
                    "each append restores the normal form only via the atomic .next restore");
            assertEquals(3, restoreStore.restoreCalls());
        }
        assertFalse(Files.exists(pendingPath(opsPath)));
        assertFalse(existsNoFollow(nextPath(opsPath)),
                "no .next staging file remains after successful appends and close");
        try (CookingOperationJournal reopened = new CookingOperationJournal(opsPath)) {
            assertFalse(reopened.isDegraded());
            assertFalse(reopened.pendingExistedAtLoad());
            assertFalse(reopened.nextExistedAtLoad());
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                    reopened.readOperation(opId.toString()).orElseThrow().status());
        }
    }

    @Test
    void completeTailWithPendingMarkerOrLegacyTmpDegradesUnconfirmedTailAndAdoptsNothing()
            throws Exception {
        // Dot 受付244d64ef ②: a complete, otherwise-valid tail line plus a leftover
        // pending boundary must NOT be adopted on the next start — whether the boundary
        // is the marker's pending form or a legacy .tmp trace. The medium state is
        // UNKNOWN: journal bytes, tail, marker and .tmp stay untouched, a preservation
        // copy equals the fenced journal, and dependent operations stay gated off.
        UUID player = UUID.randomUUID();

        // (a) Pending-form marker.
        {
            Path opsPath = temp.resolve("op-pending-valid-tail/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            UUID opId = UUID.randomUUID();
            long now = 1_700_004_200_000L;
            String markerToken;
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
            }
            long sizeBeforeTail = Files.size(opsPath);
            byte[] tailLine = ("OP_PROCESSING\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(opsPath, tailLine, StandardOpenOption.APPEND);
            Files.writeString(markerPath(opsPath),
                    expectedPendingMarkerContent(markerToken, sizeBeforeTail, tailLine),
                    StandardCharsets.UTF_8);
            byte[] journalBefore = Files.readAllBytes(opsPath);
            byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));

            try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
                assertTrue(restarted.isDegraded());
                assertEquals("unconfirmed-tail", restarted.issue());
                assertFalse(restarted.pendingExistedAtLoad(),
                        "the fence here is the pending marker, not a .tmp trace");
                assertFalse(restarted.isEstablished());
                assertEquals(-1L, restarted.generation());
                assertTrue(restarted.readOperation(opId.toString()).isEmpty(),
                        "the complete tail line is not adopted while unconfirmed");
                assertTrue(restarted.readOperations().isEmpty(),
                        "no journal content is adopted while unconfirmed-tail is fenced");
                assertFalse(restarted.beginOperation(UUID.randomUUID().toString(), "DELIVERY",
                        "-", "-", player.toString(), "after-unconfirmed", 0L, now + 1));
                assertFalse(restarted.markOperationProcessing(opId.toString()));
            }
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                    "fenced restart must not append, truncate or recreate the journal");
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                    "fenced restart must not restore or rewrite the pending marker");
            assertFalse(Files.exists(pendingPath(opsPath)),
                    "fenced restart must not create the legacy .tmp");
            List<String> copies = preservationCopies(opsPath);
            assertEquals(1, copies.size(),
                    "one preservation copy of the fenced journal: " + copies);
            assertArrayEquals(journalBefore,
                    Files.readAllBytes(opsPath.resolveSibling(copies.get(0))),
                    "preservation copy equals the current fenced journal verbatim");

            // Dependent-operation gate: reopening through CookingDatabase stays blocked.
            Path dbPath = opsPath.getParent().resolve("cooking.db");
            try (CookingDatabase db = new CookingDatabase(dbPath)) {
                assertTrue(db.operationJournal().isDegraded());
                assertEquals("unconfirmed-tail", db.operationJournal().issue());
                assertEquals(-1L, db.operationJournal().generation());
                assertTrue(db.isOperationLifecycleBlocked(),
                        "CookingDatabase lifecycle gate must stop dependent operations");
                assertTrue(FuguCookingPlugin.isStartupPublicationBlocked(db),
                        "startup publication must stay blocked while unconfirmed-tail is fenced");
                assertFalse(db.operationJournal().beginOperation(UUID.randomUUID().toString(),
                        "DELIVERY", "-", "-", player.toString(), "db-after-unconfirmed",
                        0L, now + 2));
            }
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                    "DB reopen must not modify the fenced journal");
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                    "DB reopen must not clear the pending marker");
        }

        // (b) Legacy .tmp trace (marker in normal form).
        {
            Path opsPath = temp.resolve("op-legacy-tmp-valid-tail/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            UUID opId = UUID.randomUUID();
            long now = 1_700_004_210_000L;
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            }
            long sizeBeforeTail = Files.size(opsPath);
            byte[] tailLine = ("OP_PROCESSING\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(opsPath, tailLine, StandardOpenOption.APPEND);
            Files.writeString(pendingPath(opsPath),
                    expectedLegacyTmpContent(sizeBeforeTail, tailLine),
                    StandardCharsets.UTF_8);
            byte[] journalBefore = Files.readAllBytes(opsPath);
            byte[] tmpBefore = Files.readAllBytes(pendingPath(opsPath));
            byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));

            try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
                assertTrue(restarted.isDegraded());
                assertEquals("unconfirmed-tail", restarted.issue());
                assertTrue(restarted.pendingExistedAtLoad());
                assertFalse(restarted.isEstablished());
                assertEquals(-1L, restarted.generation());
                assertTrue(restarted.readOperation(opId.toString()).isEmpty(),
                        "the complete tail line is not adopted behind a legacy .tmp");
                assertTrue(restarted.readOperations().isEmpty());
                assertFalse(restarted.markOperationProcessing(opId.toString()));
            }
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                    "fenced restart must not append, truncate or recreate the journal");
            assertArrayEquals(tmpBefore, Files.readAllBytes(pendingPath(opsPath)),
                    "fenced restart must not delete or rewrite the legacy .tmp");
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                    "fenced restart must not rewrite the normal marker");
            assertEquals(1, preservationCopies(opsPath).size(),
                    "one preservation copy of the fenced journal");
        }
    }

    @Test
    void externalPendingMarkerOrLegacyTmpWhileLiveDegradesGenerationAndReplays()
            throws Exception {
        // runtimeIntegrityFailureLocked() fences: a pending-form marker (a) or a legacy
        // .tmp (b) appearing externally on a live journal expires the generation and
        // refuses replays/appends before any journal byte is written.
        UUID player = UUID.randomUUID();
        long now = 1_700_004_300_000L;

        // (a) External pending-form marker.
        {
            Path opsPath =
                    temp.resolve("op-pending-external-live/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertEquals(1L, journal.generation());
                byte[] journalBefore = Files.readAllBytes(opsPath);
                String token = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                byte[] foreignPending = expectedPendingMarkerContent(token,
                        journalBefore.length, ("OP_PROCESSING\t" + opId + "\n")
                                .getBytes(StandardCharsets.UTF_8))
                        .getBytes(StandardCharsets.UTF_8);
                Files.write(markerPath(opsPath), foreignPending);
                assertEquals(-1L, journal.generation(),
                        "generation revalidation must see the external pending marker");
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertFalse(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now),
                        "idempotent replay must revalidate instead of trusting memory");
                assertFalse(journal.markOperationProcessing(opId.toString()));
                assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                        "refused appends write zero journal bytes");
                assertArrayEquals(foreignPending, Files.readAllBytes(markerPath(opsPath)),
                        "externally placed pending marker is left untouched");
                assertFalse(Files.exists(pendingPath(opsPath)));
                // Degraded instance: generation/replay paths above must not have
                // rewritten the foreign pending marker back to normal.
                assertArrayEquals(foreignPending, Files.readAllBytes(markerPath(opsPath)));
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (b) External legacy .tmp trace.
        {
            Path opsPath =
                    temp.resolve("op-tmp-external-live/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            byte[] tmpBytes = "FUGUCOOKOPS-PENDING1\t0\t1\t00\n"
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertEquals(1L, journal.generation());
                byte[] journalBefore = Files.readAllBytes(opsPath);
                byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
                Files.write(pendingPath(opsPath), tmpBytes);
                assertEquals(-1L, journal.generation(),
                        "generation revalidation must see the external legacy .tmp");
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertFalse(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now),
                        "idempotent replay must revalidate instead of trusting memory");
                assertFalse(journal.markOperationProcessing(opId.toString()));
                assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                        "refused appends write zero journal bytes");
                assertArrayEquals(tmpBytes, Files.readAllBytes(pendingPath(opsPath)),
                        "externally placed legacy .tmp is left untouched");
                assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                        "normal marker is not rewritten by refused appends");
            }
            assertTrue(Files.exists(pendingPath(opsPath)),
                    "close() must never clear an unconfirmed legacy .tmp");
            assertRestartDegradesUnconfirmedTail(opsPath);
        }
    }

    @Test
    void postWriteFailuresLeavePendingAndRestartDegradesUnconfirmedTail() throws Exception {
        // Dot 受付244d64ef ③: failures after the append started (flush throw with the
        // complete line landed, flush throw truncating the tail short, corrupting flush
        // readback mismatch, write throw, short write, readback throw, foreign pending
        // marker rewrite, post-write identity failure) never claim the append in
        // memory, leave the marker in pending form, and fence the next start as
        // unconfirmed-tail without any auto-retry.
        UUID player = UUID.randomUUID();
        long now = 1_700_004_400_000L;

        // (a) Flush throws after writeAt landed the complete line.
        {
            Path opsPath = temp.resolve("op-pending-flush-complete/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            byte[] confirmLine = ("OP_CONFIRMED\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertTrue(journal.markOperationProcessing(opId.toString()));
                long sizeBefore = Files.size(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                factory.createdHandle().useFailingFlush();
                assertFalse(journal.markOperationConfirmed(opId.toString()),
                        "unflushed append is never claimed");
                assertEquals("append-failed", journal.issue());
                assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status(),
                        "memory keeps the last confirmed PROCESSING state");
                assertTrue(Files.readString(opsPath, StandardCharsets.UTF_8)
                                .endsWith(new String(confirmLine, StandardCharsets.UTF_8)),
                        "the complete line landed but stays unconfirmed behind the boundary");
                assertPendingMarker(opsPath, markerToken, sizeBefore, confirmLine);
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (b) Flush throws and the tail is truncated short (torn sync).
        {
            Path opsPath = temp.resolve("op-pending-flush-short/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            byte[] confirmLine = ("OP_CONFIRMED\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertTrue(journal.markOperationProcessing(opId.toString()));
                byte[] journalBefore = Files.readAllBytes(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                factory.createdHandle().failFlushTruncatingTo(journalBefore.length);
                assertFalse(journal.markOperationConfirmed(opId.toString()));
                assertEquals("append-failed", journal.issue());
                assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                        "torn flush leaves the pre-append prefix; nothing is auto-retried");
                assertPendingMarker(opsPath, markerToken, journalBefore.length, confirmLine);
                assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status());
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (c) Flush succeeds but readback mismatches (corrupting flush).
        {
            Path opsPath = temp.resolve("op-pending-readback/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            byte[] confirmLine = ("OP_CONFIRMED\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertTrue(journal.markOperationProcessing(opId.toString()));
                long sizeBefore = Files.size(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                factory.createdHandle().useCorruptingFlush();
                assertFalse(journal.markOperationConfirmed(opId.toString()));
                assertEquals("readback-mismatch", journal.issue());
                assertTrue(Files.readString(opsPath, StandardCharsets.UTF_8)
                                .endsWith(new String(confirmLine, StandardCharsets.UTF_8) + "JUNK\n"),
                        "readback-mismatched bytes stay preserved, never truncated away");
                assertPendingMarker(opsPath, markerToken, sizeBefore, confirmLine);
                assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status());
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (d) Write throws before any byte lands -- the append had still started behind
        // the pending marker, so the marker remains pending and fences the restart.
        {
            Path opsPath = temp.resolve("op-pending-write-fail/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            byte[] confirmLine = ("OP_CONFIRMED\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertTrue(journal.markOperationProcessing(opId.toString()));
                byte[] journalBefore = Files.readAllBytes(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                factory.createdHandle().useFailingWrite();
                assertFalse(journal.markOperationConfirmed(opId.toString()));
                assertEquals("append-failed", journal.issue());
                assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                        "failed write lands zero journal bytes");
                assertPendingMarker(opsPath, markerToken, journalBefore.length, confirmLine);
                assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status());
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (e) Short write: only half the line lands, then the write throws.
        {
            Path opsPath = temp.resolve("op-pending-short-write/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            byte[] confirmLine = ("OP_CONFIRMED\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertTrue(journal.markOperationProcessing(opId.toString()));
                byte[] journalBefore = Files.readAllBytes(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                factory.createdHandle().useShortWrite();
                assertFalse(journal.markOperationConfirmed(opId.toString()),
                        "a short torn write is never claimed");
                assertEquals("append-failed", journal.issue());
                byte[] expectedJournal = Arrays.copyOf(journalBefore,
                        journalBefore.length + confirmLine.length / 2);
                System.arraycopy(confirmLine, 0, expectedJournal, journalBefore.length,
                        confirmLine.length / 2);
                assertArrayEquals(expectedJournal, Files.readAllBytes(opsPath),
                        "only the torn prefix landed; nothing is auto-retried or truncated away");
                assertPendingMarker(opsPath, markerToken, journalBefore.length, confirmLine);
                assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status());
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (f) Read-back throws after a complete flushed write.
        {
            Path opsPath = temp.resolve("op-pending-readback-throw/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            byte[] confirmLine = ("OP_CONFIRMED\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertTrue(journal.markOperationProcessing(opId.toString()));
                long sizeBefore = Files.size(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                factory.createdHandle().failReadAllAfterFlush();
                assertFalse(journal.markOperationConfirmed(opId.toString()),
                        "an unreadable read-back is never claimed");
                assertEquals("readback-failed", journal.issue());
                assertTrue(Files.readString(opsPath, StandardCharsets.UTF_8)
                                .endsWith(new String(confirmLine, StandardCharsets.UTF_8)),
                        "the complete line landed but stays unconfirmed behind the marker");
                assertPendingMarker(opsPath, markerToken, sizeBefore, confirmLine);
                assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status());
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (g) Pending marker is foreignly rewritten (to another valid pending form)
        // during the write: the exact-pending check rejects it and leaves it as found.
        {
            Path opsPath = temp.resolve("op-pending-marker-tamper/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            byte[] confirmLine = ("OP_CONFIRMED\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertTrue(journal.markOperationProcessing(opId.toString()));
                long sizeBefore = Files.size(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                factory.createdHandle().tamperPendingMarkerOnFlush();
                assertFalse(journal.markOperationConfirmed(opId.toString()),
                        "a foreignly rewritten pending marker is never claimed");
                assertEquals("marker-altered-runtime", journal.issue());
                assertTrue(Files.readString(opsPath, StandardCharsets.UTF_8)
                                .endsWith(new String(confirmLine, StandardCharsets.UTF_8)),
                        "the complete line landed but stays unconfirmed");
                String tampered = Files.readString(markerPath(opsPath),
                        StandardCharsets.UTF_8);
                assertTrue(tampered.contains("\tPENDING1\t")
                                && !tampered.equals(expectedPendingMarkerContent(
                                        markerToken, sizeBefore, confirmLine)),
                        "the tampered pending marker is left exactly as found, never restored");
                assertFalse(Files.exists(pendingPath(opsPath)));
                assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status());
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (h) Same-handle identity starts mismatching only after the write flushes.
        {
            Path opsPath = temp.resolve("op-pending-identity-after/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            byte[] confirmLine = ("OP_CONFIRMED\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath, factory)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertTrue(journal.markOperationProcessing(opId.toString()));
                long sizeBefore = Files.size(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                factory.createdHandle().breakIdentityOnFlush();
                assertFalse(journal.markOperationConfirmed(opId.toString()),
                        "a post-write identity failure is never claimed");
                assertEquals("identity-unbound", journal.issue());
                assertTrue(Files.readString(opsPath, StandardCharsets.UTF_8)
                                .endsWith(new String(confirmLine, StandardCharsets.UTF_8)),
                        "the complete line landed but stays unconfirmed");
                assertPendingMarker(opsPath, markerToken, sizeBefore, confirmLine);
                assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status());
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }
    }

    @Test
    void pendingMarkerWriteFailureWritesZeroJournalBytesAndDegrades() throws Exception {
        // Dot 受付244d64ef ④: the pending-form rewrite happens before the first journal
        // byte, so its failure (open/write, force/readback, or a corrupted read-back)
        // is a write-nothing refusal (pending-marker-failed) and the journal stays
        // byte-identical. (a) Failure before any marker byte lands leaves the normal
        // marker, so the prefix still loads cleanly. (b) Failure after the pending
        // bytes landed leaves a pending marker fencing the restart. (c) A corrupted
        // read-back leaves an invalid marker that degrades without adopting anything.
        UUID player = UUID.randomUUID();
        long now = 1_700_004_500_000L;

        // (a) Pending rewrite throws before touching the marker.
        {
            Path opsPath = temp.resolve("op-pending-write-fail-early/cooking-durability-ops.tsv");
            UUID firstOp = UUID.randomUUID();
            UUID nextOp = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    factory, markerStore, CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(firstOp.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertFalse(Files.exists(pendingPath(opsPath)));
                byte[] journalBefore = Files.readAllBytes(opsPath);
                byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
                int pendingBefore = markerStore.pendingWriteCalls();
                markerStore.failPendingBeforeWrite();
                assertFalse(journal.beginOperation(nextOp.toString(), "DELIVERY", "-", "-",
                        player.toString(), "after-pending-write-fail", 0L, now + 1));
                assertTrue(journal.isDegraded());
                assertEquals("pending-marker-failed", journal.issue());
                assertEquals(pendingBefore + 1, markerStore.pendingWriteCalls(),
                        "pending rewrite was attempted before any journal byte");
                assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                        "pending-write failure writes zero journal bytes");
                assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                        "a rewrite that never landed leaves the normal marker untouched");
                assertFalse(Files.exists(pendingPath(opsPath)));
                assertTrue(journal.readOperation(nextOp.toString()).isEmpty());
                assertEquals(-1L, journal.generation());
            }
            try (CookingOperationJournal reopened = new CookingOperationJournal(opsPath)) {
                assertFalse(reopened.isDegraded(),
                        "zero bytes were written and the marker stayed normal, so the prefix loads");
                assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                        reopened.readOperation(firstOp.toString()).orElseThrow().status());
                assertTrue(reopened.readOperation(nextOp.toString()).isEmpty());
            }
        }

        // (b) Pending rewrite lands its bytes, then force/readback fails.
        {
            Path opsPath = temp.resolve("op-pending-write-fail-late/cooking-durability-ops.tsv");
            UUID firstOp = UUID.randomUUID();
            UUID nextOp = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
            byte[] attemptedLine = ("OP_BEGIN\t" + nextOp + "\t-\tDELIVERY\tDELIVERY\t-\t-\t-\t"
                    + player + "\tafter-pending-write-fail\t0\t" + (now + 1) + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    factory, markerStore, CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(firstOp.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                byte[] journalBefore = Files.readAllBytes(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                markerStore.failPendingAfterWrite();
                assertFalse(journal.beginOperation(nextOp.toString(), "DELIVERY", "-", "-",
                        player.toString(), "after-pending-write-fail", 0L, now + 1));
                assertTrue(journal.isDegraded());
                assertEquals("pending-marker-failed", journal.issue());
                assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                        "pending-write failure writes zero journal bytes");
                assertPendingMarker(opsPath, markerToken, journalBefore.length, attemptedLine);
                assertTrue(journal.readOperation(nextOp.toString()).isEmpty());
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (c) Pending rewrite read-back is corrupted.
        {
            Path opsPath = temp.resolve("op-pending-write-corrupt/cooking-durability-ops.tsv");
            UUID firstOp = UUID.randomUUID();
            UUID nextOp = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    factory, markerStore, CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(firstOp.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                byte[] journalBefore = Files.readAllBytes(opsPath);
                markerStore.corruptPendingAfterWrite();
                assertFalse(journal.beginOperation(nextOp.toString(), "DELIVERY", "-", "-",
                        player.toString(), "after-pending-write-fail", 0L, now + 1));
                assertEquals("pending-marker-failed", journal.issue());
                assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                        "corrupted pending read-back writes zero journal bytes");
                assertTrue(journal.readOperation(nextOp.toString()).isEmpty());
            }
            byte[] journalBeforeRestart = Files.readAllBytes(opsPath);
            byte[] markerBeforeRestart = Files.readAllBytes(markerPath(opsPath));
            try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
                assertTrue(restarted.isDegraded(),
                        "a corrupted marker degrades at load without adopting anything");
                assertEquals("marker-altered", restarted.issue());
                assertTrue(restarted.readOperations().isEmpty());
                assertFalse(restarted.beginOperation(UUID.randomUUID().toString(), "DELIVERY",
                        "-", "-", player.toString(), "after-corrupt-marker", 0L, now + 2));
            }
            assertArrayEquals(journalBeforeRestart, Files.readAllBytes(opsPath));
            assertArrayEquals(markerBeforeRestart, Files.readAllBytes(markerPath(opsPath)));
            assertFalse(Files.exists(pendingPath(opsPath)));
        }
    }

    @Test
    void pendingMarkerAtomicRestoreFailureLeavesAppendUnconfirmedAndRestartFenced()
            throws Exception {
        // Dot 受付244d64ef ⑤ as revised by Dot 受付2e7a8185 P1: write + flush + readback
        // all succeed, but committing the normal marker form via .next + ATOMIC_MOVE
        // fails at some stage (CREATE_NEW, partial .next write, force/read-back, move,
        // atomic-move-unsupported). The append must stay unclaimed in memory (even
        // though the complete line is durable), the marker must stay in exact pending
        // form (never a complete-looking normal marker), any staged .next must stay in
        // place undeleted, and the restart must fence the tail as unconfirmed-tail
        // instead of adopting it (never marker-altered: the marker itself is intact).
        UUID player = UUID.randomUUID();
        long now = 1_700_004_600_000L;

        // (a) .next CREATE_NEW fails before creating anything: pending form intact,
        // no .next left by this attempt.
        {
            Path opsPath = temp.resolve("op-pending-clear-fail/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
            FakeNormalMarkerRestoreStore restoreStore = new FakeNormalMarkerRestoreStore();
            byte[] processingLine = ("OP_PROCESSING\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    factory, markerStore, restoreStore,
                    CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                long sizeBefore = Files.size(opsPath);
                String normalMarker = Files.readString(markerPath(opsPath),
                        StandardCharsets.UTF_8);
                String markerToken = markerTokenOfNormal(normalMarker);
                int restoresBefore = restoreStore.restoreCalls();
                restoreStore.failBeforeCreate();
                assertFalse(journal.markOperationProcessing(opId.toString()),
                        "an append whose normal marker cannot be staged is never claimed");
                assertTrue(journal.isDegraded());
                assertEquals("pending-marker-clear-failed", journal.issue());
                assertEquals(restoresBefore + 1, restoreStore.restoreCalls(),
                        "atomic restore was attempted only after readback verification");
                assertEquals(normalMarker, restoreStore.recordedContents().get(
                        restoreStore.recordedContents().size() - 1),
                        "restore was asked to commit exactly the normal form");
                assertEquals(-1L, journal.generation());
                assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status(),
                        "memory does not apply the unconfirmed PROCESSING line");
                assertTrue(Files.readString(opsPath, StandardCharsets.UTF_8)
                                .endsWith(new String(processingLine,
                                        StandardCharsets.UTF_8)),
                        "the complete line is durable but fenced behind the pending marker");
                assertPendingMarker(opsPath, markerToken, sizeBefore, processingLine);
                assertFalse(existsNoFollow(nextPath(opsPath)),
                        "a CREATE_NEW that never created leaves no .next behind");
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (b) .next CREATE_NEW collides with a pre-existing staging file: the foreign
        // .next is left exactly as found and the marker stays pending.
        {
            Path opsPath =
                    temp.resolve("op-pending-clear-collision/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
            FakeNormalMarkerRestoreStore restoreStore = new FakeNormalMarkerRestoreStore();
            byte[] processingLine = ("OP_PROCESSING\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    factory, markerStore, restoreStore,
                    CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                long sizeBefore = Files.size(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                restoreStore.createCollision();
                assertFalse(journal.markOperationProcessing(opId.toString()),
                        "a CREATE_NEW collision on .next never claims the append");
                assertEquals("pending-marker-clear-failed", journal.issue());
                assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status(),
                        "memory does not apply the unconfirmed PROCESSING line");
                assertTrue(Files.readString(opsPath, StandardCharsets.UTF_8)
                                .endsWith(new String(processingLine,
                                        StandardCharsets.UTF_8)),
                        "the complete line is durable but fenced behind the pending marker");
                assertPendingMarker(opsPath, markerToken, sizeBefore, processingLine);
                assertArrayEquals("JUNK\n".getBytes(StandardCharsets.UTF_8),
                        Files.readAllBytes(nextPath(opsPath)),
                        "the colliding .next is left byte-identical, never deleted");
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (c) .next write lands only partially, then throws: the torn .next stays.
        {
            Path opsPath =
                    temp.resolve("op-pending-clear-partial/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
            FakeNormalMarkerRestoreStore restoreStore = new FakeNormalMarkerRestoreStore();
            byte[] processingLine = ("OP_PROCESSING\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    factory, markerStore, restoreStore,
                    CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                long sizeBefore = Files.size(opsPath);
                String normalMarker = Files.readString(markerPath(opsPath),
                        StandardCharsets.UTF_8);
                String markerToken = markerTokenOfNormal(normalMarker);
                restoreStore.partialNextWriteThenThrow();
                assertFalse(journal.markOperationProcessing(opId.toString()),
                        "a torn .next write never claims the append");
                assertEquals("pending-marker-clear-failed", journal.issue());
                assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status(),
                        "memory does not apply the unconfirmed PROCESSING line");
                assertPendingMarker(opsPath, markerToken, sizeBefore, processingLine);
                byte[] normalBytes = normalMarker.getBytes(StandardCharsets.UTF_8);
                assertArrayEquals(Arrays.copyOf(normalBytes, normalBytes.length / 2),
                        Files.readAllBytes(nextPath(opsPath)),
                        "the partial .next is left in place, never deleted or completed");
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (d) .next is fully written but its force/read-back fails: pending intact,
        // the fully staged .next stays behind (never moved, never deleted).
        {
            Path opsPath =
                    temp.resolve("op-pending-clear-force/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
            FakeNormalMarkerRestoreStore restoreStore = new FakeNormalMarkerRestoreStore();
            byte[] processingLine = ("OP_PROCESSING\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    factory, markerStore, restoreStore,
                    CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                long sizeBefore = Files.size(opsPath);
                String normalMarker = Files.readString(markerPath(opsPath),
                        StandardCharsets.UTF_8);
                String markerToken = markerTokenOfNormal(normalMarker);
                restoreStore.failAfterFullCreate();
                assertFalse(journal.markOperationProcessing(opId.toString()),
                        "a .next force/read-back failure never claims the append");
                assertEquals("pending-marker-clear-failed", journal.issue());
                assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status(),
                        "memory does not apply the unconfirmed PROCESSING line");
                assertPendingMarker(opsPath, markerToken, sizeBefore, processingLine);
                assertArrayEquals(normalMarker.getBytes(StandardCharsets.UTF_8),
                        Files.readAllBytes(nextPath(opsPath)),
                        "the fully staged .next stays behind, never moved or deleted");
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (e) .next read-back is corrupted after staging: pending intact, corrupt
        // .next stays behind and is never adopted as a normal marker.
        {
            Path opsPath =
                    temp.resolve("op-pending-clear-corrupt/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
            FakeNormalMarkerRestoreStore restoreStore = new FakeNormalMarkerRestoreStore();
            byte[] processingLine = ("OP_PROCESSING\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    factory, markerStore, restoreStore,
                    CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                long sizeBefore = Files.size(opsPath);
                String markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
                restoreStore.corruptNextAfterCreate();
                assertFalse(journal.markOperationProcessing(opId.toString()),
                        "a corrupted .next read-back never claims the append");
                assertEquals("pending-marker-clear-failed", journal.issue());
                assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status(),
                        "memory does not apply the unconfirmed PROCESSING line");
                assertPendingMarker(opsPath, markerToken, sizeBefore, processingLine);
                assertArrayEquals("JUNK\n".getBytes(StandardCharsets.UTF_8),
                        Files.readAllBytes(nextPath(opsPath)),
                        "the corrupted .next is left byte-identical, never deleted");
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (f) The atomic move itself fails: pending intact, verified .next stays.
        {
            Path opsPath =
                    temp.resolve("op-pending-clear-move/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
            FakeNormalMarkerRestoreStore restoreStore = new FakeNormalMarkerRestoreStore();
            byte[] processingLine = ("OP_PROCESSING\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    factory, markerStore, restoreStore,
                    CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                long sizeBefore = Files.size(opsPath);
                String normalMarker = Files.readString(markerPath(opsPath),
                        StandardCharsets.UTF_8);
                String markerToken = markerTokenOfNormal(normalMarker);
                restoreStore.failMove();
                assertFalse(journal.markOperationProcessing(opId.toString()),
                        "a failed atomic move never claims the append");
                assertEquals("pending-marker-clear-failed", journal.issue());
                assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status(),
                        "memory does not apply the unconfirmed PROCESSING line");
                assertPendingMarker(opsPath, markerToken, sizeBefore, processingLine);
                assertArrayEquals(normalMarker.getBytes(StandardCharsets.UTF_8),
                        Files.readAllBytes(nextPath(opsPath)),
                        "the verified .next stays behind after a failed move");
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (g) ATOMIC_MOVE is unsupported: fail-closed (no non-atomic fallback),
        // pending intact, verified .next stays behind.
        {
            Path opsPath =
                    temp.resolve("op-pending-clear-atomic/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeHandleFactory factory = new FakeHandleFactory();
            FakeMarkerRewriteStore markerStore = new FakeMarkerRewriteStore();
            FakeNormalMarkerRestoreStore restoreStore = new FakeNormalMarkerRestoreStore();
            byte[] processingLine = ("OP_PROCESSING\t" + opId + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    factory, markerStore, restoreStore,
                    CookingOperationJournal.DEFAULT_FILE_STATE_LOOKUP)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                long sizeBefore = Files.size(opsPath);
                String normalMarker = Files.readString(markerPath(opsPath),
                        StandardCharsets.UTF_8);
                String markerToken = markerTokenOfNormal(normalMarker);
                restoreStore.atomicMoveNotSupported();
                assertFalse(journal.markOperationProcessing(opId.toString()),
                        "AtomicMoveNotSupportedException fails closed, never falls back");
                assertEquals("pending-marker-clear-failed", journal.issue());
                assertEquals(CookingOperationJournal.OperationStatus.ACCEPTED,
                        journal.readRecordedOperation(opId.toString()).orElseThrow().status(),
                        "memory does not apply the unconfirmed PROCESSING line");
                assertPendingMarker(opsPath, markerToken, sizeBefore, processingLine);
                assertArrayEquals(normalMarker.getBytes(StandardCharsets.UTF_8),
                        Files.readAllBytes(nextPath(opsPath)),
                        "the verified .next stays behind when atomic move is unsupported");
            }
            assertRestartDegradesUnconfirmedTail(opsPath);
        }
    }

    @Test
    void pendingMarkerOrLegacyTmpBlocksInitializeAdoptAndMarkerBackfill() throws Exception {
        // Dot 受付244d64ef ⑥: a leftover pending boundary -- legacy .tmp trace (a)-(d)
        // or pending-form marker (e)-(h) -- fences every creation-like publication:
        // true-first-run initializeDurably, pristine adoption, and the load-time marker
        // backfill, without creating a journal/marker, deleting/restoring the boundary,
        // or modifying the journal (a present journal still gets its preservation copy
        // through the one real handle).
        byte[] pendingBytes = "FUGUCOOKOPS-PENDING1\t0\t1\t00\n"
                .getBytes(StandardCharsets.UTF_8);

        // (a) Legacy .tmp present before construction: load fences it, initialize refuses.
        {
            Path opsPath = temp.resolve("op-pending-init-preexisting/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            Files.write(pendingPath(opsPath), pendingBytes);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertTrue(journal.pendingExistedAtLoad());
                assertFalse(journal.initializeDurably());
                assertEquals("unconfirmed-tail", journal.issue(),
                        "initialize on the fenced instance keeps the boundary reason");
                assertFalse(journal.isEstablished());
                assertFalse(Files.exists(opsPath), "no journal may be created over the boundary");
                assertFalse(Files.exists(markerPath(opsPath)),
                        "no marker may be backfilled over the boundary");
                assertArrayEquals(pendingBytes, Files.readAllBytes(pendingPath(opsPath)));
            }
            assertArrayEquals(pendingBytes, Files.readAllBytes(pendingPath(opsPath)),
                    "close must not clear the pending boundary");
        }

        // (b) Live unestablished instance, pending appears, initializeDurably refuses
        // the true-first-run creation branch.
        {
            Path opsPath = temp.resolve("op-pending-init-fresh/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                Files.write(pendingPath(opsPath), pendingBytes);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertFalse(Files.exists(opsPath));
                assertFalse(Files.exists(markerPath(opsPath)));
                assertArrayEquals(pendingBytes, Files.readAllBytes(pendingPath(opsPath)));
            }
        }

        // (c) Pristine header-only journal appeared after load, pending present:
        // adoption (and its marker backfill) is refused, journal untouched.
        {
            Path opsPath = temp.resolve("op-pending-adopt/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            byte[] pristine = (CookingOperationJournal.HEADER + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertFalse(journal.isEstablished());
                Files.write(opsPath, pristine);
                Files.write(pendingPath(opsPath), pendingBytes);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertFalse(journal.isEstablished(), "pristine journal must not be adopted");
                assertFalse(Files.exists(markerPath(opsPath)),
                        "adoption must not backfill the marker over the boundary");
                assertArrayEquals(pristine, Files.readAllBytes(opsPath),
                        "journal bytes are unchanged by the refused adoption");
                assertArrayEquals(pendingBytes, Files.readAllBytes(pendingPath(opsPath)));
            }
        }

        // (d) Valid pre-marker journal + pending at load: no marker backfill, no
        // adoption of the recorded operation.
        {
            Path opsPath = temp.resolve("op-pending-premarker/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            UUID player = UUID.randomUUID();
            UUID legacyOp = UUID.randomUUID();
            byte[] journalBytes = (CookingOperationJournal.HEADER + "\n"
                    + "OP_BEGIN\t" + legacyOp + "\t-\tAI_CHARGE\tAI_CHARGE\tcook-sink-x"
                    + "\tcook-refund-x\t-\t" + player + "\tai_overflow\t100\t1700004700000\n")
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(opsPath, journalBytes);
            Files.write(pendingPath(opsPath), pendingBytes);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertTrue(journal.readOperation(legacyOp.toString()).isEmpty(),
                        "pre-marker content is not adopted behind the boundary");
                assertFalse(Files.exists(markerPath(opsPath)),
                        "load must not backfill the marker while fenced");
                assertArrayEquals(journalBytes, Files.readAllBytes(opsPath));
                assertArrayEquals(pendingBytes, Files.readAllBytes(pendingPath(opsPath)));
            }
        }

        // (e) Pending-form marker + established journal at construction: load fences
        // it, initialize refuses, journal/marker untouched, preservation copy made.
        {
            Path opsPath =
                    temp.resolve("op-pending-marker-init/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            UUID player = UUID.randomUUID();
            UUID opId = UUID.randomUUID();
            String markerToken;
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L,
                        1_700_004_700_000L));
                markerToken = markerTokenOfNormal(
                        Files.readString(markerPath(opsPath), StandardCharsets.UTF_8));
            }
            byte[] pendingMarker = expectedPendingMarkerContent(markerToken, 0L,
                    ("OP_CONFIRMED\t" + opId + "\n").getBytes(StandardCharsets.UTF_8))
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(markerPath(opsPath), pendingMarker);
            byte[] journalBefore = Files.readAllBytes(opsPath);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertFalse(journal.pendingExistedAtLoad());
                assertFalse(journal.initializeDurably());
                assertEquals("unconfirmed-tail", journal.issue(),
                        "initialize on the fenced instance keeps the boundary reason");
                assertFalse(journal.isEstablished());
                assertTrue(journal.readOperations().isEmpty(),
                        "no content is adopted behind the pending marker");
                assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                        "no journal may be created, adopted or rewritten over the marker");
                assertArrayEquals(pendingMarker, Files.readAllBytes(markerPath(opsPath)),
                        "initialize must not restore/delete the pending marker");
            }
            assertArrayEquals(pendingMarker, Files.readAllBytes(markerPath(opsPath)),
                    "close must not clear the pending marker");
            assertFalse(Files.exists(pendingPath(opsPath)));
            assertEquals(1, preservationCopies(opsPath).size(),
                    "one preservation copy of the fenced journal");
        }

        // (f) Live unestablished instance, pending marker appears (no journal yet):
        // initializeDurably refuses the true-first-run creation branch.
        {
            Path opsPath =
                    temp.resolve("op-pending-marker-init-fresh/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            byte[] pendingMarker = expectedPendingMarkerContent("-", 0L,
                    "OP_BEGIN\n".getBytes(StandardCharsets.UTF_8))
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                Files.write(markerPath(opsPath), pendingMarker);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertFalse(Files.exists(opsPath),
                        "no journal may be created over a pending marker");
                assertArrayEquals(pendingMarker, Files.readAllBytes(markerPath(opsPath)),
                        "pending marker is left untouched");
                assertFalse(Files.exists(pendingPath(opsPath)));
            }
        }

        // (g) Pre-marker journal + pending marker at load: no marker backfill/restore,
        // no adoption of the recorded operation, preservation copy made.
        {
            Path opsPath =
                    temp.resolve("op-pending-marker-premarker/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            UUID player = UUID.randomUUID();
            UUID legacyOp = UUID.randomUUID();
            byte[] journalBytes = (CookingOperationJournal.HEADER + "\n"
                    + "OP_BEGIN\t" + legacyOp + "\t-\tAI_CHARGE\tAI_CHARGE\tcook-sink-x"
                    + "\tcook-refund-x\t-\t" + player + "\tai_overflow\t100\t1700004800000\n")
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(opsPath, journalBytes);
            byte[] pendingMarker = expectedPendingMarkerContent("-", journalBytes.length,
                    ("OP_PROCESSING\t" + legacyOp + "\n").getBytes(StandardCharsets.UTF_8))
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(markerPath(opsPath), pendingMarker);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertTrue(journal.readOperation(legacyOp.toString()).isEmpty(),
                        "pre-marker content is not adopted behind the pending marker");
                assertArrayEquals(pendingMarker, Files.readAllBytes(markerPath(opsPath)),
                        "load must not backfill over or restore the pending marker");
                assertArrayEquals(journalBytes, Files.readAllBytes(opsPath));
                assertFalse(Files.exists(pendingPath(opsPath)));
            }
            assertEquals(1, preservationCopies(opsPath).size(),
                    "one preservation copy of the fenced journal");
        }

        // (h) Pristine header-only journal appeared after load, pending marker
        // present: adoption (and its marker backfill/restore) is refused, journal and
        // pending marker untouched, preservation copy made through the real handle.
        {
            Path opsPath =
                    temp.resolve("op-pending-marker-adopt/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            byte[] pristine = (CookingOperationJournal.HEADER + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            byte[] pendingMarker = expectedPendingMarkerContent("-", 0L,
                    "OP_BEGIN\n".getBytes(StandardCharsets.UTF_8))
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertFalse(journal.isEstablished());
                Files.write(opsPath, pristine);
                Files.write(markerPath(opsPath), pendingMarker);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertFalse(journal.isEstablished(), "pristine journal must not be adopted");
                assertArrayEquals(pristine, Files.readAllBytes(opsPath),
                        "journal bytes are unchanged by the refused adoption");
                assertArrayEquals(pendingMarker, Files.readAllBytes(markerPath(opsPath)),
                        "adoption must not backfill/restore over the pending marker");
                assertFalse(Files.exists(pendingPath(opsPath)));
            }
            assertEquals(1, preservationCopies(opsPath).size(),
                    "adopt refusal preserves the pristine journal through the real handle");
        }
    }

    @Test
    void unknownFileStateDegradesWithoutWritingOrBackfill() throws Exception {
        // Dot 受付244d64ef ⑥ (tri-state): an UNKNOWN existence lookup (permission/I/O
        // state that cannot prove absence) degrades as file-state-unknown with zero
        // writes -- no adoption, no marker backfill, no first-run creation -- for the
        // journal, the marker and the legacy .tmp alike, at load and at runtime.
        UUID player = UUID.randomUUID();
        long now = 1_700_005_000_000L;

        // (a) Marker UNKNOWN at load on an established journal.
        {
            Path opsPath = temp.resolve("op-unknown-marker-load/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            }
            byte[] journalBefore = Files.readAllBytes(opsPath);
            byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
            FakeFileStateLookup stateLookup = new FakeFileStateLookup();
            stateLookup.returnUnknownFor(markerPath(opsPath));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, stateLookup)) {
                assertTrue(journal.isDegraded());
                assertEquals("file-state-unknown", journal.issue());
                assertFalse(journal.isEstablished());
                assertEquals(-1L, journal.generation());
                assertTrue(journal.readOperations().isEmpty(),
                        "nothing is adopted while the marker state is unknown");
                assertFalse(journal.initializeDurably());
                assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY",
                        "-", "-", player.toString(), "after-unknown", 0L, now + 1));
            }
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                    "UNKNOWN marker state writes zero journal bytes");
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                    "UNKNOWN marker state rewrites no marker");
            assertFalse(Files.exists(pendingPath(opsPath)));
        }

        // (b) Journal UNKNOWN at load.
        {
            Path opsPath = temp.resolve("op-unknown-journal-load/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            }
            byte[] journalBefore = Files.readAllBytes(opsPath);
            byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
            FakeFileStateLookup stateLookup = new FakeFileStateLookup();
            stateLookup.returnUnknownFor(opsPath);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, stateLookup)) {
                assertTrue(journal.isDegraded());
                assertEquals("file-state-unknown", journal.issue());
                assertTrue(journal.fileExistedAtLoad() == false,
                        "UNKNOWN is never decided into present at load");
                assertTrue(journal.readOperations().isEmpty());
                assertFalse(journal.initializeDurably());
            }
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath));
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)));
        }

        // (c) Legacy .tmp UNKNOWN at load.
        {
            Path opsPath = temp.resolve("op-unknown-tmp-load/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            }
            byte[] journalBefore = Files.readAllBytes(opsPath);
            byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
            FakeFileStateLookup stateLookup = new FakeFileStateLookup();
            stateLookup.returnUnknownFor(pendingPath(opsPath));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, stateLookup)) {
                assertTrue(journal.isDegraded());
                assertEquals("file-state-unknown", journal.issue());
                assertFalse(journal.pendingExistedAtLoad(),
                        "UNKNOWN is never decided into present for the .tmp trace");
                assertTrue(journal.readOperations().isEmpty());
                assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY",
                        "-", "-", player.toString(), "after-unknown-tmp", 0L, now + 1));
            }
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath));
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)));
            assertFalse(Files.exists(pendingPath(opsPath)),
                    "the lookup override itself creates nothing");
        }

        // (d) Pre-marker journal + marker UNKNOWN at load: absence is not certain, so
        // no marker backfill happens and nothing is adopted.
        {
            Path opsPath = temp.resolve("op-unknown-marker-premarker/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            UUID legacyOp = UUID.randomUUID();
            byte[] journalBytes = (CookingOperationJournal.HEADER + "\n"
                    + "OP_BEGIN\t" + legacyOp + "\t-\tAI_CHARGE\tAI_CHARGE\tcook-sink-x"
                    + "\tcook-refund-x\t-\t" + player + "\tai_overflow\t100\t" + now + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(opsPath, journalBytes);
            assertFalse(Files.exists(markerPath(opsPath)));
            FakeFileStateLookup stateLookup = new FakeFileStateLookup();
            stateLookup.returnUnknownFor(markerPath(opsPath));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, stateLookup)) {
                assertTrue(journal.isDegraded());
                assertEquals("file-state-unknown", journal.issue());
                assertTrue(journal.readOperation(legacyOp.toString()).isEmpty(),
                        "pre-marker content is not adopted while absence is unproven");
                assertFalse(Files.exists(markerPath(opsPath)),
                        "no marker backfill without certain absence");
                assertArrayEquals(journalBytes, Files.readAllBytes(opsPath));
            }
            assertFalse(Files.exists(markerPath(opsPath)),
                    "marker is still absent after close (never backfilled)");
        }

        // (e) Fresh path with journal/marker UNKNOWN: no first-run creation at all.
        {
            Path opsPath = temp.resolve("op-unknown-fresh/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            FakeFileStateLookup stateLookup = new FakeFileStateLookup();
            stateLookup.returnUnknownFor(opsPath);
            stateLookup.returnUnknownFor(markerPath(opsPath));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, stateLookup)) {
                assertTrue(journal.isDegraded());
                assertEquals("file-state-unknown", journal.issue());
                assertFalse(journal.initializeDurably());
                assertFalse(Files.exists(opsPath),
                        "no journal creation while its state is unknown");
                assertFalse(Files.exists(markerPath(opsPath)),
                        "no marker creation while its state is unknown");
            }
            assertFalse(Files.exists(opsPath));
            assertFalse(Files.exists(markerPath(opsPath)));
        }

        // (f) UNKNOWN armed at runtime after establishment: generation expires and
        // appends write zero bytes (marker and journal lookup variants).
        {
            Path opsPath = temp.resolve("op-unknown-runtime/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            FakeFileStateLookup stateLookup = new FakeFileStateLookup();
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, stateLookup)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                byte[] journalBefore = Files.readAllBytes(opsPath);
                byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
                stateLookup.returnUnknownFor(markerPath(opsPath));
                assertEquals(-1L, journal.generation(),
                        "runtime UNKNOWN marker state expires the generation");
                assertTrue(journal.isDegraded());
                assertEquals("file-state-unknown", journal.issue());
                assertFalse(journal.markOperationProcessing(opId.toString()));
                assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                        "runtime UNKNOWN writes zero journal bytes");
                assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                        "runtime UNKNOWN rewrites no marker");
            }

            Path journalUnknownPath =
                    temp.resolve("op-unknown-runtime-journal/cooking-durability-ops.tsv");
            UUID secondOp = UUID.randomUUID();
            FakeFileStateLookup journalLookup = new FakeFileStateLookup();
            try (CookingOperationJournal journal = new CookingOperationJournal(
                    journalUnknownPath, CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, journalLookup)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(secondOp.toString(), "AI_CHARGE",
                        "cook-sink-x", "cook-refund-x", player.toString(), "ai_overflow",
                        100L, now));
                byte[] journalBefore = Files.readAllBytes(journalUnknownPath);
                journalLookup.returnUnknownFor(journalUnknownPath);
                assertFalse(journal.markOperationProcessing(secondOp.toString()),
                        "runtime UNKNOWN journal state refuses the append");
                assertEquals("file-state-unknown", journal.issue());
                assertArrayEquals(journalBefore, Files.readAllBytes(journalUnknownPath),
                        "refused append writes zero journal bytes");
            }
        }
    }

    // ---- Dot 受付2e7a8185 P1: .next staging fence + marker-missing (both generations, 受付65da006d) ----

    @Test
    void nextLeftoverBlocksLoadInitAdoptBackfillAndRuntimeWithoutModification()
            throws Exception {
        // A leftover .next staging object is unconfirmed-tail evidence in exactly the
        // same way as a pending marker / legacy .tmp: load, true-first-run init,
        // pristine adoption, marker backfill and runtime revalidation all fence it
        // (UNKNOWN as file-state-unknown), adopt nothing, create nothing, delete
        // nothing -- journal, marker and .next stay byte-identical. Existence is only
        // checked; .next is never deleted by any later start.
        UUID player = UUID.randomUUID();
        long now = 1_700_005_100_000L;
        byte[] nextJunk = "JUNK\n".getBytes(StandardCharsets.UTF_8);

        // (a) Normal marker + real .next file at load.
        {
            Path opsPath = temp.resolve("op-next-load/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            }
            Files.write(nextPath(opsPath), nextJunk);
            byte[] journalBefore = Files.readAllBytes(opsPath);
            byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
            try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
                assertTrue(restarted.isDegraded());
                assertEquals("unconfirmed-tail", restarted.issue());
                assertTrue(restarted.nextExistedAtLoad());
                assertFalse(restarted.pendingExistedAtLoad());
                assertFalse(restarted.isEstablished());
                assertEquals(-1L, restarted.generation());
                assertTrue(restarted.readOperations().isEmpty(),
                        "a normal-looking marker behind a .next leftover adopts nothing");
                assertTrue(restarted.readOperation(opId.toString()).isEmpty());
                assertFalse(restarted.initializeDurably());
                assertEquals("unconfirmed-tail", restarted.issue());
                assertFalse(restarted.beginOperation(UUID.randomUUID().toString(), "DELIVERY",
                        "-", "-", player.toString(), "after-next", 0L, now + 1));
            }
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath));
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                    "normal marker is left untouched behind the .next fence");
            assertArrayEquals(nextJunk, Files.readAllBytes(nextPath(opsPath)),
                    ".next leftover is never deleted or rewritten");
            assertFalse(Files.exists(pendingPath(opsPath)));
            List<String> copies = preservationCopies(opsPath);
            assertEquals(1, copies.size(), "one preservation copy: " + copies);
            assertArrayEquals(journalBefore,
                    Files.readAllBytes(opsPath.resolveSibling(copies.get(0))));
        }

        // (b) Legacy pre-marker journal + .next at load: no marker backfill, no adoption.
        {
            Path opsPath = temp.resolve("op-next-premarker/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            UUID legacyOp = UUID.randomUUID();
            byte[] journalBytes = (CookingOperationJournal.HEADER + "\n"
                    + "OP_BEGIN\t" + legacyOp + "\t-\tAI_CHARGE\tAI_CHARGE\tcook-sink-x"
                    + "\tcook-refund-x\t-\t" + player + "\tai_overflow\t100\t" + now + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(opsPath, journalBytes);
            Files.write(nextPath(opsPath), nextJunk);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertTrue(journal.nextExistedAtLoad());
                assertTrue(journal.readOperation(legacyOp.toString()).isEmpty(),
                        "pre-marker content is not adopted behind a .next leftover");
                assertFalse(journal.initializeDurably());
                assertFalse(Files.exists(markerPath(opsPath)),
                        "backfill must not occur while .next fences the load");
                assertArrayEquals(journalBytes, Files.readAllBytes(opsPath));
                assertArrayEquals(nextJunk, Files.readAllBytes(nextPath(opsPath)));
            }
            assertFalse(Files.exists(markerPath(opsPath)));
            assertArrayEquals(nextJunk, Files.readAllBytes(nextPath(opsPath)),
                    "close must not delete the .next leftover");
        }

        // (c) Fresh live instance: .next appears, true-first-run creation is refused.
        {
            Path opsPath = temp.resolve("op-next-init-fresh/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                Files.write(nextPath(opsPath), nextJunk);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertFalse(Files.exists(opsPath),
                        "no journal may be created over a .next leftover");
                assertFalse(Files.exists(markerPath(opsPath)));
                assertArrayEquals(nextJunk, Files.readAllBytes(nextPath(opsPath)));
            }
        }

        // (d) Pristine header-only journal appeared after load + .next: adoption
        // (and its marker backfill) is refused, journal and .next untouched.
        {
            Path opsPath = temp.resolve("op-next-adopt/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            byte[] pristine = (CookingOperationJournal.HEADER + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertFalse(journal.isEstablished());
                Files.write(opsPath, pristine);
                Files.write(nextPath(opsPath), nextJunk);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertFalse(journal.isEstablished(), "pristine journal must not be adopted");
                assertFalse(Files.exists(markerPath(opsPath)),
                        "adoption must not backfill the marker over a .next leftover");
                assertArrayEquals(pristine, Files.readAllBytes(opsPath));
                assertArrayEquals(nextJunk, Files.readAllBytes(nextPath(opsPath)));
            }
            assertArrayEquals(nextJunk, Files.readAllBytes(nextPath(opsPath)));
        }

        // (e) .next appears externally on a live established journal: generation
        // expires, replays/appends write zero bytes, everything stays untouched.
        {
            Path opsPath = temp.resolve("op-next-runtime/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertEquals(1L, journal.generation());
                byte[] journalBefore = Files.readAllBytes(opsPath);
                byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
                Files.write(nextPath(opsPath), nextJunk);
                assertEquals(-1L, journal.generation(),
                        "generation revalidation must see the external .next");
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertFalse(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now),
                        "idempotent replay must revalidate instead of trusting memory");
                assertFalse(journal.markOperationProcessing(opId.toString()));
                assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                        "refused appends write zero journal bytes");
                assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                        "normal marker is not rewritten by refused appends");
                assertArrayEquals(nextJunk, Files.readAllBytes(nextPath(opsPath)),
                        "external .next is left untouched");
            }
            assertArrayEquals(nextJunk, Files.readAllBytes(nextPath(opsPath)),
                    "close() must never delete a .next leftover");
            assertRestartDegradesUnconfirmedTail(opsPath);
        }

        // (f) UNKNOWN .next state (lookup injection): file-state-unknown everywhere,
        // never decided absent -- at load, at init/backfill time, and at runtime.
        {
            // (f1) Established journal, .next UNKNOWN at load.
            Path opsPath = temp.resolve("op-next-unknown-load/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            }
            byte[] journalBefore = Files.readAllBytes(opsPath);
            byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
            FakeFileStateLookup lookup = new FakeFileStateLookup();
            lookup.returnUnknownFor(nextPath(opsPath));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, lookup)) {
                assertTrue(journal.isDegraded());
                assertEquals("file-state-unknown", journal.issue());
                assertFalse(journal.nextExistedAtLoad(),
                        "UNKNOWN is never decided into present at load");
                assertFalse(journal.isEstablished());
                assertTrue(journal.readOperations().isEmpty());
                assertFalse(journal.initializeDurably());
                assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY",
                        "-", "-", player.toString(), "after-next-unknown", 0L, now + 1));
            }
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath));
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)));
            assertFalse(existsNoFollow(nextPath(opsPath)),
                    "the UNKNOWN lookup override itself creates no .next");

            // (f2) UNKNOWN armed at runtime after establishment.
            Path runtimePath = temp.resolve("op-next-unknown-runtime/cooking-durability-ops.tsv");
            UUID runtimeOp = UUID.randomUUID();
            FakeFileStateLookup runtimeLookup = new FakeFileStateLookup();
            try (CookingOperationJournal journal = new CookingOperationJournal(runtimePath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, runtimeLookup)) {
                assertTrue(journal.initializeDurably());
                assertTrue(journal.beginOperation(runtimeOp.toString(), "AI_CHARGE",
                        "cook-sink-x", "cook-refund-x", player.toString(), "ai_overflow",
                        100L, now));
                byte[] runtimeJournalBefore = Files.readAllBytes(runtimePath);
                byte[] runtimeMarkerBefore = Files.readAllBytes(markerPath(runtimePath));
                runtimeLookup.returnUnknownFor(nextPath(runtimePath));
                assertEquals(-1L, journal.generation(),
                        "runtime UNKNOWN .next state expires the generation");
                assertEquals("file-state-unknown", journal.issue());
                assertFalse(journal.markOperationProcessing(runtimeOp.toString()));
                assertArrayEquals(runtimeJournalBefore, Files.readAllBytes(runtimePath),
                        "runtime UNKNOWN writes zero journal bytes");
                assertArrayEquals(runtimeMarkerBefore, Files.readAllBytes(markerPath(runtimePath)));
                assertFalse(existsNoFollow(nextPath(runtimePath)));
            }

            // (f3) Fresh live instance, .next UNKNOWN armed before init: the
            // true-first-run creation branch itself must refuse (not just load).
            Path freshPath = temp.resolve("op-next-unknown-fresh/cooking-durability-ops.tsv");
            Files.createDirectories(freshPath.getParent());
            FakeFileStateLookup freshLookup = new FakeFileStateLookup();
            try (CookingOperationJournal journal = new CookingOperationJournal(freshPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, freshLookup)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                freshLookup.returnUnknownFor(nextPath(freshPath));
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("file-state-unknown", journal.issue());
                assertFalse(Files.exists(freshPath));
                assertFalse(Files.exists(markerPath(freshPath)));
                assertFalse(existsNoFollow(nextPath(freshPath)));
            }

            // (f4) Pre-marker journal + .next UNKNOWN: no backfill, no adoption.
            Path preMarkerPath = temp.resolve("op-next-unknown-premarker/cooking-durability-ops.tsv");
            Files.createDirectories(preMarkerPath.getParent());
            UUID legacyOp = UUID.randomUUID();
            byte[] journalBytes = (CookingOperationJournal.HEADER + "\n"
                    + "OP_BEGIN\t" + legacyOp + "\t-\tAI_CHARGE\tAI_CHARGE\tcook-sink-x"
                    + "\tcook-refund-x\t-\t" + player + "\tai_overflow\t100\t" + now + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(preMarkerPath, journalBytes);
            FakeFileStateLookup preMarkerLookup = new FakeFileStateLookup();
            preMarkerLookup.returnUnknownFor(nextPath(preMarkerPath));
            try (CookingOperationJournal journal = new CookingOperationJournal(preMarkerPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, preMarkerLookup)) {
                assertEquals("file-state-unknown", journal.issue());
                assertTrue(journal.readOperation(legacyOp.toString()).isEmpty());
                assertFalse(Files.exists(markerPath(preMarkerPath)),
                        "no marker backfill without certain .next absence");
                assertArrayEquals(journalBytes, Files.readAllBytes(preMarkerPath));
            }
            assertFalse(Files.exists(markerPath(preMarkerPath)));

            // (f5) PRESENT override injection (models a symlink/other staging object
            // without creating one): fences as unconfirmed-tail at load.
            Path presentPath = temp.resolve("op-next-present-override/cooking-durability-ops.tsv");
            try (CookingOperationJournal journal = establishedJournal(presentPath)) {
                assertTrue(journal.beginOperation(UUID.randomUUID().toString(), "AI_CHARGE",
                        "cook-sink-x", "cook-refund-x", player.toString(), "ai_overflow",
                        100L, now));
            }
            byte[] presentJournalBefore = Files.readAllBytes(presentPath);
            byte[] presentMarkerBefore = Files.readAllBytes(markerPath(presentPath));
            FakeFileStateLookup presentLookup = new FakeFileStateLookup();
            presentLookup.override(nextPath(presentPath),
                    CookingOperationJournal.FileState.PRESENT);
            try (CookingOperationJournal journal = new CookingOperationJournal(presentPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, presentLookup)) {
                assertTrue(journal.isDegraded());
                assertEquals("unconfirmed-tail", journal.issue());
                assertTrue(journal.nextExistedAtLoad());
                assertTrue(journal.readOperations().isEmpty());
                assertFalse(journal.initializeDurably());
            }
            assertArrayEquals(presentJournalBefore, Files.readAllBytes(presentPath));
            assertArrayEquals(presentMarkerBefore, Files.readAllBytes(markerPath(presentPath)));
            assertFalse(existsNoFollow(nextPath(presentPath)),
                    "the PRESENT lookup override itself creates no .next");
        }
    }

    @Test
    void markerMissingDegradesWithoutBackfillForCurrentAndLegacyGenerations()
            throws Exception {
        // Dot 受付2e7a8185 P1 + 受付65da006d: a certainly-absent marker on an existing
        // journal is isolated damage for BOTH generations, never migration material:
        // an OP_INIT journal degrades as marker-missing-current and a legacy pre-marker
        // journal (no OP_INIT) likewise as marker-missing-legacy -- neither recreates/
        // backfills the marker nor adopts content (journal preserved unchanged through
        // the same real handle, dependent operations stopped, repeated load inert).
        // UNKNOWN remains file-state-unknown. Only a proven true-first-run
        // initializeDurably() creates journal+INIT+marker (see the true-first-run case
        // above, which stays green).
        UUID player = UUID.randomUUID();
        long now = 1_700_005_200_000L;

        // (a) Current-generation journal with operations, marker deleted.
        {
            Path opsPath = temp.resolve("op-marker-missing-current/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
                assertTrue(journal.markOperationProcessing(opId.toString()));
            }
            byte[] journalBefore = Files.readAllBytes(opsPath);
            Files.delete(markerPath(opsPath));
            try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
                assertTrue(restarted.isDegraded());
                assertEquals("marker-missing-current", restarted.issue());
                assertTrue(restarted.fileExistedAtLoad());
                assertFalse(restarted.markerExistedAtLoad());
                assertFalse(restarted.isEstablished());
                assertEquals(-1L, restarted.generation());
                assertTrue(restarted.readOperations().isEmpty(),
                        "current-generation content is not adopted without its marker");
                assertTrue(restarted.readOperation(opId.toString()).isEmpty());
                assertFalse(restarted.initializeDurably());
                assertEquals("marker-missing-current", restarted.issue(),
                        "initialize must not backfill a current-generation marker");
                assertFalse(restarted.beginOperation(UUID.randomUUID().toString(), "DELIVERY",
                        "-", "-", player.toString(), "after-marker-missing", 0L, now + 1));
                assertFalse(Files.exists(markerPath(opsPath)),
                        "marker is never recreated for a missing current generation");
            }
            assertFalse(Files.exists(markerPath(opsPath)));
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                    "original journal is byte-identical (never rewritten by the fence)");
            assertFalse(Files.exists(pendingPath(opsPath)));
            assertFalse(existsNoFollow(nextPath(opsPath)));
            List<String> copies = preservationCopies(opsPath);
            assertEquals(1, copies.size(),
                    "same-handle preservation copy of the fenced journal: " + copies);
            assertArrayEquals(journalBefore,
                    Files.readAllBytes(opsPath.resolveSibling(copies.get(0))),
                    "preservation copy equals the fenced journal verbatim");
        }

        // (b) Header+OP_INIT-only current generation, marker deleted before any op.
        {
            Path opsPath = temp.resolve("op-marker-missing-init/cooking-durability-ops.tsv");
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.initializeDurably());
            }
            byte[] journalBefore = Files.readAllBytes(opsPath);
            Files.delete(markerPath(opsPath));
            try (CookingOperationJournal restarted = new CookingOperationJournal(opsPath)) {
                assertTrue(restarted.isDegraded());
                assertEquals("marker-missing-current", restarted.issue());
                assertFalse(restarted.isEstablished());
                assertTrue(restarted.readOperations().isEmpty());
            }
            assertFalse(Files.exists(markerPath(opsPath)),
                    "even a pristine INIT-only generation gets no marker backfill");
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath));
            assertEquals(1, preservationCopies(opsPath).size());
        }

        // (c) Legacy pre-marker journal (no OP_INIT) + absent marker: Dot 受付65da006d
        // isolates it exactly like the current generation -- degrade as
        // marker-missing-legacy, never backfill the static marker, never adopt content.
        {
            Path opsPath = temp.resolve("op-marker-missing-legacy/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            UUID legacyOp = UUID.randomUUID();
            byte[] journalBefore = (CookingOperationJournal.HEADER + "\n"
                    + "OP_BEGIN\t" + legacyOp + "\t-\tAI_CHARGE\tAI_CHARGE\tcook-sink-x"
                    + "\tcook-refund-x\t-\t" + player + "\tai_overflow\t100\t" + now + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(opsPath, journalBefore);
            assertFalse(Files.exists(markerPath(opsPath)));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertTrue(journal.isDegraded());
                assertEquals("marker-missing-legacy", journal.issue());
                assertTrue(journal.fileExistedAtLoad());
                assertFalse(journal.markerExistedAtLoad());
                assertFalse(journal.isEstablished());
                assertEquals(-1L, journal.generation());
                assertTrue(journal.readOperations().isEmpty(),
                        "legacy pre-marker content is not adopted without its marker");
                assertTrue(journal.readOperation(legacyOp.toString()).isEmpty());
                assertFalse(journal.initializeDurably());
                assertEquals("marker-missing-legacy", journal.issue(),
                        "initialize must not backfill a legacy marker");
                assertFalse(journal.beginOperation(UUID.randomUUID().toString(), "DELIVERY",
                        "-", "-", player.toString(), "after-marker-missing-legacy", 0L, now + 1));
                assertFalse(Files.exists(markerPath(opsPath)),
                        "static marker is never backfilled on absence alone");
            }
            assertFalse(Files.exists(markerPath(opsPath)));
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath),
                    "original legacy pre-marker journal is byte-identical");
            assertFalse(Files.exists(pendingPath(opsPath)));
            assertFalse(existsNoFollow(nextPath(opsPath)));
            List<String> copies = preservationCopies(opsPath);
            assertEquals(1, copies.size(),
                    "same-handle preservation copy of the fenced legacy journal: " + copies);
            assertArrayEquals(journalBefore,
                    Files.readAllBytes(opsPath.resolveSibling(copies.get(0))),
                    "preservation copy equals the fenced legacy journal verbatim");
            // Re-load still-marker-less: identical fixed degradation, no backfill/adoption.
            try (CookingOperationJournal reopened = new CookingOperationJournal(opsPath)) {
                assertTrue(reopened.isDegraded());
                assertEquals("marker-missing-legacy", reopened.issue());
                assertFalse(reopened.isEstablished());
                assertTrue(reopened.readOperation(legacyOp.toString()).isEmpty());
            }
            assertFalse(Files.exists(markerPath(opsPath)),
                    "re-load must not backfill the legacy marker either");
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath));
        }

        // (d) Marker UNKNOWN (not certainly absent) on a current-generation journal:
        // remains file-state-unknown, never marker-missing-current, no adoption.
        {
            Path opsPath = temp.resolve("op-marker-missing-unknown/cooking-durability-ops.tsv");
            UUID opId = UUID.randomUUID();
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertTrue(journal.beginOperation(opId.toString(), "AI_CHARGE", "cook-sink-x",
                        "cook-refund-x", player.toString(), "ai_overflow", 100L, now));
            }
            byte[] journalBefore = Files.readAllBytes(opsPath);
            byte[] markerBefore = Files.readAllBytes(markerPath(opsPath));
            FakeFileStateLookup lookup = new FakeFileStateLookup();
            lookup.returnUnknownFor(markerPath(opsPath));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, lookup)) {
                assertTrue(journal.isDegraded());
                assertEquals("file-state-unknown", journal.issue(),
                        "UNKNOWN marker state is not decided into absent/missing");
                assertTrue(journal.readOperation(opId.toString()).isEmpty());
            }
            assertArrayEquals(journalBefore, Files.readAllBytes(opsPath));
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(opsPath)),
                    "UNKNOWN marker state rewrites nothing");
        }

        // (e) Pristine journals appearing after load + absent marker: adoption must not
        // backfill either -- header-only degrades marker-missing-legacy and header+INIT
        // marker-missing-current, journal untouched, marker never created.
        {
            Path opsPath = temp.resolve("op-marker-missing-adopt-legacy/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            byte[] pristine = (CookingOperationJournal.HEADER + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                Files.write(opsPath, pristine);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("marker-missing-legacy", journal.issue());
                assertFalse(journal.isEstablished(), "pristine journal must not be adopted");
                assertFalse(Files.exists(markerPath(opsPath)),
                        "adoption must not backfill the marker on absence alone");
                assertArrayEquals(pristine, Files.readAllBytes(opsPath));
            }
            assertFalse(Files.exists(markerPath(opsPath)));
            assertArrayEquals(pristine, Files.readAllBytes(opsPath));

            Path initPath = temp.resolve("op-marker-missing-adopt-current/cooking-durability-ops.tsv");
            Files.createDirectories(initPath.getParent());
            byte[] pristineInit = (CookingOperationJournal.HEADER + "\n"
                    + "OP_INIT\t" + UUID.randomUUID() + "\n").getBytes(StandardCharsets.UTF_8);
            try (CookingOperationJournal journal = new CookingOperationJournal(initPath)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                Files.write(initPath, pristineInit);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("marker-missing-current", journal.issue());
                assertFalse(journal.isEstablished(), "pristine INIT journal must not be adopted");
                assertFalse(Files.exists(markerPath(initPath)),
                        "adoption must not backfill a current-generation marker");
                assertArrayEquals(pristineInit, Files.readAllBytes(initPath));
            }
            assertFalse(Files.exists(markerPath(initPath)));
            assertArrayEquals(pristineInit, Files.readAllBytes(initPath));
        }
    }

    @Test
    void pristineAdoptionNeverCreatesMarkerWhenItVanishesOrTurnsUnknownAfterChecks()
            throws Exception {
        // Dot 受付f9492460: on the pre-existing-journal adoption path the marker check
        // is verification-only (verifyMarkerLocked() holds no CREATE_NEW at all). A
        // marker that is PRESENT at the initialize/adoption checks but ABSENT or
        // UNKNOWN by verification time must create nothing and adopt nothing -- the
        // sequenced lookup below makes that race deterministic: marker lookups are
        // (#1) load=ABSENT, (#2) initializeDurably tri-state, (#3) adoption tri-state
        // and (#4) the pre-verification ABSENT check all PRESENT, then (#5) the
        // verification lookup returns the raced fallback. The marker file itself never
        // exists physically, so any CREATE_NEW backfill would be directly observable.
        CookingOperationJournal.FileState absent = CookingOperationJournal.FileState.ABSENT;
        CookingOperationJournal.FileState present = CookingOperationJournal.FileState.PRESENT;

        // (a) Header-only (legacy generation) pristine journal + marker vanishes
        // between the adoption checks and verification: marker-missing-legacy, no
        // static-marker creation, journal preserved byte-identical through the handle.
        {
            Path opsPath = temp.resolve(
                    "op-adopt-race-absent-legacy/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            byte[] pristine = (CookingOperationJournal.HEADER + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            FakeFileStateLookup lookup = new FakeFileStateLookup();
            lookup.sequenceLookupsFor(markerPath(opsPath),
                    List.of(absent, present, present, present, absent));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, lookup)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                Files.write(opsPath, pristine);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("marker-missing-legacy", journal.issue(),
                        "verification-time absence degrades by generation, never backfills");
                assertFalse(journal.isEstablished(),
                        "raced-absent marker must not adopt the pristine journal");
                assertEquals(-1L, journal.generation());
                assertFalse(Files.exists(markerPath(opsPath)),
                        "verification-only adoption must never CREATE_NEW the marker");
                assertArrayEquals(pristine, Files.readAllBytes(opsPath));
            }
            assertEquals(5, lookup.sequencedCalls(),
                    "sequence consumed exactly through the verification lookup");
            assertFalse(Files.exists(markerPath(opsPath)));
            assertArrayEquals(pristine, Files.readAllBytes(opsPath),
                    "original pristine journal is byte-identical (never rewritten)");
            assertEquals(1, preservationCopies(opsPath).size(),
                    "same-handle preservation copy of the fenced pristine journal");
        }

        // (b) Header+OP_INIT-only (current generation) + marker vanishes at
        // verification: marker-missing-current, no token-marker creation.
        {
            Path opsPath = temp.resolve(
                    "op-adopt-race-absent-current/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            byte[] pristineInit = (CookingOperationJournal.HEADER + "\n"
                    + "OP_INIT\t" + UUID.randomUUID() + "\n").getBytes(StandardCharsets.UTF_8);
            FakeFileStateLookup lookup = new FakeFileStateLookup();
            lookup.sequenceLookupsFor(markerPath(opsPath),
                    List.of(absent, present, present, present, absent));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, lookup)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                Files.write(opsPath, pristineInit);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("marker-missing-current", journal.issue());
                assertFalse(journal.isEstablished());
                assertEquals(-1L, journal.generation());
                assertFalse(Files.exists(markerPath(opsPath)),
                        "raced-absent marker must not be recreated for the INIT generation");
                assertArrayEquals(pristineInit, Files.readAllBytes(opsPath));
            }
            assertEquals(5, lookup.sequencedCalls());
            assertFalse(Files.exists(markerPath(opsPath)));
            assertArrayEquals(pristineInit, Files.readAllBytes(opsPath));
            assertEquals(1, preservationCopies(opsPath).size(),
                    "same-handle preservation copy of the fenced pristine INIT journal");
        }

        // (c) Header+OP_INIT-only + marker turns UNKNOWN at verification: fail-closed
        // (marker-init-failed), still no creation and no adoption.
        {
            Path opsPath = temp.resolve(
                    "op-adopt-race-unknown-current/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            byte[] pristineInit = (CookingOperationJournal.HEADER + "\n"
                    + "OP_INIT\t" + UUID.randomUUID() + "\n").getBytes(StandardCharsets.UTF_8);
            FakeFileStateLookup lookup = new FakeFileStateLookup();
            lookup.sequenceLookupsFor(markerPath(opsPath), List.of(absent, present,
                    present, present, CookingOperationJournal.FileState.UNKNOWN));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, lookup)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                Files.write(opsPath, pristineInit);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("marker-init-failed", journal.issue(),
                        "UNKNOWN at verification fails closed, never decided into absent");
                assertFalse(journal.isEstablished());
                assertFalse(Files.exists(markerPath(opsPath)),
                        "UNKNOWN at verification must not trigger marker creation");
                assertArrayEquals(pristineInit, Files.readAllBytes(opsPath));
            }
            assertEquals(5, lookup.sequencedCalls());
            assertFalse(Files.exists(markerPath(opsPath)));
            assertArrayEquals(pristineInit, Files.readAllBytes(opsPath));
        }

        // (d) Positive control (Dot 受付f9492460): the proven true-first-run path is
        // the sole marker creation path and still works -- initializeDurably() creates
        // journal+INIT+bound marker itself when both files are certainly absent.
        {
            Path opsPath = temp.resolve("op-true-first-after-split/cooking-durability-ops.tsv");
            try (CookingOperationJournal journal = establishedJournal(opsPath)) {
                assertFalse(journal.isDegraded());
                assertTrue(journal.isEstablished());
                assertTrue(Files.isRegularFile(markerPath(opsPath)),
                        "true first run still creates the bound marker");
                List<String> lines = Files.readAllLines(opsPath, StandardCharsets.UTF_8);
                assertEquals(CookingOperationJournal.HEADER, lines.get(0));
                assertTrue(lines.get(1).startsWith("OP_INIT\t"),
                        "true first run still writes the OP_INIT generation line");
                assertEquals(lines.get(1).substring("OP_INIT\t".length()),
                        markerTokenOfNormal(Files.readString(markerPath(opsPath),
                                StandardCharsets.UTF_8)),
                        "created marker is bound to the created generation token");
            }
            assertTrue(Files.isRegularFile(markerPath(opsPath)));
        }
    }

    @Test
    void pristineAdoptionPreservesJournalWhenMarkerVerificationTurnsUnknownOrFails()
            throws Exception {
        // Regression (independent patrol P2): by marker verification the adoption
        // path has already established the real journal handle, so the
        // marker-init-failed degradation must preserve through that same handle
        // (preserve=true), like the raced-absent marker-missing branches. Both
        // races fail closed as marker-init-failed, adopt nothing, create no bound
        // marker, leave the pristine original byte-identical, and leave exactly
        // one preservation copy byte-identical to the original.
        CookingOperationJournal.FileState absent = CookingOperationJournal.FileState.ABSENT;
        CookingOperationJournal.FileState present = CookingOperationJournal.FileState.PRESENT;

        // (a) Marker turns UNKNOWN at verification (FAILED): no marker is created.
        {
            Path opsPath = temp.resolve(
                    "op-adopt-preserve-unknown-current/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            byte[] pristineInit = (CookingOperationJournal.HEADER + "\n"
                    + "OP_INIT\t" + UUID.randomUUID() + "\n").getBytes(StandardCharsets.UTF_8);
            FakeFileStateLookup lookup = new FakeFileStateLookup();
            lookup.sequenceLookupsFor(markerPath(opsPath), List.of(absent, present,
                    present, present, CookingOperationJournal.FileState.UNKNOWN));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, lookup)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                Files.write(opsPath, pristineInit);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("marker-init-failed", journal.issue(),
                        "UNKNOWN at verification fails closed as marker-init-failed");
                assertFalse(journal.isEstablished());
                assertEquals(-1L, journal.generation());
                assertFalse(Files.exists(markerPath(opsPath)),
                        "UNKNOWN at verification must not create the marker");
                assertArrayEquals(pristineInit, Files.readAllBytes(opsPath));
            }
            assertEquals(5, lookup.sequencedCalls());
            assertFalse(Files.exists(markerPath(opsPath)),
                    "marker must remain uncreated after the UNKNOWN race");
            assertArrayEquals(pristineInit, Files.readAllBytes(opsPath),
                    "original pristine journal is byte-identical (never rewritten)");
            List<String> copies = preservationCopies(opsPath);
            assertEquals(1, copies.size(),
                    "same-handle preservation copy of the fenced pristine journal: " + copies);
            assertArrayEquals(pristineInit,
                    Files.readAllBytes(opsPath.resolveSibling(copies.get(0))),
                    "preservation copy equals the pristine journal verbatim");
        }

        // (b) Marker verification FAILED (bound-token mismatch): no bound marker
        // is created over the mismatched marker, which stays byte-identical.
        {
            Path opsPath = temp.resolve(
                    "op-adopt-preserve-failed-current/cooking-durability-ops.tsv");
            Files.createDirectories(opsPath.getParent());
            String token = UUID.randomUUID().toString();
            byte[] pristineInit = (CookingOperationJournal.HEADER + "\n"
                    + "OP_INIT\t" + token + "\n").getBytes(StandardCharsets.UTF_8);
            byte[] mismatchedMarker = (MARKER_PREFIX + "\t" + UUID.randomUUID() + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            FakeFileStateLookup lookup = new FakeFileStateLookup();
            lookup.sequenceLookupsFor(markerPath(opsPath),
                    List.of(absent, present, present, present, present));
            try (CookingOperationJournal journal = new CookingOperationJournal(opsPath,
                    CookingOperationJournal.DEFAULT_HANDLE_FACTORY,
                    CookingOperationJournal.DEFAULT_MARKER_REWRITE_STORE, lookup)) {
                assertFalse(journal.isEstablished());
                assertFalse(journal.isDegraded());
                Files.write(opsPath, pristineInit);
                Files.write(markerPath(opsPath), mismatchedMarker);
                assertFalse(journal.initializeDurably());
                assertTrue(journal.isDegraded());
                assertEquals("marker-init-failed", journal.issue(),
                        "mismatched marker fails closed as marker-init-failed");
                assertFalse(journal.isEstablished());
                assertEquals(-1L, journal.generation());
                assertArrayEquals(mismatchedMarker, Files.readAllBytes(markerPath(opsPath)),
                        "failed verification must not overwrite/create a bound marker");
                assertArrayEquals(pristineInit, Files.readAllBytes(opsPath));
            }
            assertEquals(5, lookup.sequencedCalls());
            assertArrayEquals(mismatchedMarker, Files.readAllBytes(markerPath(opsPath)),
                    "mismatched marker is byte-identical (never rewritten)");
            assertArrayEquals(pristineInit, Files.readAllBytes(opsPath),
                    "original pristine journal is byte-identical (never rewritten)");
            List<String> copies = preservationCopies(opsPath);
            assertEquals(1, copies.size(),
                    "same-handle preservation copy of the fenced pristine journal: " + copies);
            assertArrayEquals(pristineInit,
                    Files.readAllBytes(opsPath.resolveSibling(copies.get(0))),
                    "preservation copy equals the pristine journal verbatim");
        }
    }
}

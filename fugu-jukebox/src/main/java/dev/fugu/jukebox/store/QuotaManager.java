package dev.fugu.jukebox.store;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Atomic byte quota manager across per-job, per-user, and global storage budgets
 * (including active temporary ingest directories) + startup stale temp sweeper (JB-03).
 */
public final class QuotaManager {
    public static final class QuotaExceededException extends IOException {
        private final String reason;

        public QuotaExceededException(String reason) {
            super("Quota exceeded: " + reason);
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }

    public record Reservation(boolean granted, String jobId, UUID userId, long reservedBytes, String rejectReason) {
        public static Reservation ok(String jobId, UUID userId, long bytes) {
            return new Reservation(true, jobId, userId, bytes, "");
        }

        public static Reservation denied(String jobId, UUID userId, String reason) {
            return new Reservation(false, jobId, userId, 0L, reason);
        }
    }

    private record ActiveJob(UUID userId, long reservedBytes) {
    }

    private final long maxJobBytes;
    private final long maxUserBytes;
    private final long maxTotalBytes;

    private final Map<UUID, Long> committedByUser = new HashMap<>();
    private final Map<UUID, Long> reservedByUser = new HashMap<>();
    private final Map<String, ActiveJob> activeJobs = new HashMap<>();
    private long totalCommittedBytes;
    private long totalReservedBytes;

    public QuotaManager(long maxJobBytes, long maxUserBytes, long maxTotalBytes) {
        if (maxJobBytes <= 0L || maxUserBytes <= 0L || maxTotalBytes <= 0L) {
            throw new IllegalArgumentException("Quota limits must be > 0");
        }
        this.maxJobBytes = maxJobBytes;
        this.maxUserBytes = maxUserBytes;
        this.maxTotalBytes = maxTotalBytes;
    }

    public synchronized Reservation tryReserve(UUID userId, String jobId, long bytes) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(jobId, "jobId");
        if (jobId.isBlank() || bytes <= 0L) {
            return Reservation.denied(jobId, userId, "invalid_reservation");
        }
        if (activeJobs.containsKey(jobId)) {
            return Reservation.denied(jobId, userId, "duplicate_job_id");
        }
        if (bytes > maxJobBytes) {
            return Reservation.denied(jobId, userId, "job_quota_exceeded");
        }
        long userCommitted = committedByUser.getOrDefault(userId, 0L);
        long userReserved = reservedByUser.getOrDefault(userId, 0L);
        if (userCommitted + userReserved + bytes > maxUserBytes) {
            return Reservation.denied(jobId, userId, "user_quota_exceeded");
        }
        if (totalCommittedBytes + totalReservedBytes + bytes > maxTotalBytes) {
            return Reservation.denied(jobId, userId, "global_quota_exceeded");
        }
        activeJobs.put(jobId, new ActiveJob(userId, bytes));
        reservedByUser.put(userId, userReserved + bytes);
        totalReservedBytes += bytes;
        return Reservation.ok(jobId, userId, bytes);
    }

    /**
     * Releases a job's temporary reservation and commits the actual persisted media bytes.
     * Fails closed (releases reservation without committing and throws QuotaExceededException)
     * if actual persisted bytes exceed the job's reservation or user/global limits (JB-21).
     */
    public synchronized void commitReservation(String jobId, long persistedBytes) throws QuotaExceededException {
        if (persistedBytes < 0L) {
            throw new IllegalArgumentException("persistedBytes must be >= 0");
        }
        ActiveJob job = activeJobs.remove(jobId);
        if (job == null) {
            return;
        }
        long newUserReserved = Math.max(0L, reservedByUser.getOrDefault(job.userId(), 0L) - job.reservedBytes());
        if (newUserReserved == 0L) {
            reservedByUser.remove(job.userId());
        } else {
            reservedByUser.put(job.userId(), newUserReserved);
        }
        totalReservedBytes = Math.max(0L, totalReservedBytes - job.reservedBytes());

        if (persistedBytes > job.reservedBytes()) {
            throw new QuotaExceededException("commit_exceeds_reservation");
        }
        long userCommitted = committedByUser.getOrDefault(job.userId(), 0L);
        if (userCommitted + newUserReserved + persistedBytes > maxUserBytes) {
            throw new QuotaExceededException("user_quota_exceeded");
        }
        if (totalCommittedBytes + totalReservedBytes + persistedBytes > maxTotalBytes) {
            throw new QuotaExceededException("global_quota_exceeded");
        }
        if (persistedBytes > 0L) {
            committedByUser.merge(job.userId(), persistedBytes, Long::sum);
            totalCommittedBytes += persistedBytes;
        }
    }

    /**
     * Releases a job's reservation without committing any bytes (e.g. failed/cancelled/deduplicated).
     */
    public synchronized void releaseReservation(String jobId) {
        ActiveJob job = activeJobs.remove(jobId);
        if (job == null) {
            return;
        }
        long newUserReserved = Math.max(0L, reservedByUser.getOrDefault(job.userId(), 0L) - job.reservedBytes());
        if (newUserReserved == 0L) {
            reservedByUser.remove(job.userId());
        } else {
            reservedByUser.put(job.userId(), newUserReserved);
        }
        totalReservedBytes = Math.max(0L, totalReservedBytes - job.reservedBytes());
    }

    /**
     * Aggregate single-job byte budget shared across all entries and stages of a job (JB-21).
     */
    public JobByteBudget newJobBudget(long totalAllowedBytes) {
        long capped = Math.max(0L, Math.min(totalAllowedBytes, maxJobBytes));
        return new JobByteBudget(this, capped);
    }

    public static final class JobByteBudget {
        private final QuotaManager quotaManager;
        private final long limitBytes;
        private long consumedBytes;

        JobByteBudget(QuotaManager quotaManager, long limitBytes) {
            this.quotaManager = quotaManager;
            this.limitBytes = Math.max(0L, limitBytes);
        }

        public synchronized long limitBytes() {
            return limitBytes;
        }

        public synchronized long consumedBytes() {
            return consumedBytes;
        }

        public synchronized long remainingBytes() {
            return Math.max(0L, limitBytes - consumedBytes);
        }

        public synchronized void consume(long bytes) throws QuotaExceededException {
            if (bytes < 0L) {
                throw new IllegalArgumentException("bytes must be >= 0");
            }
            if (consumedBytes + bytes > limitBytes) {
                throw new QuotaExceededException("job_aggregate_budget_exceeded");
            }
            consumedBytes += bytes;
        }

        public OutputStream wrapCountedStream(OutputStream delegate) {
            Objects.requireNonNull(delegate, "delegate");
            long rem = remainingBytes();
            OutputStream bounded = quotaManager.wrapCountedStream(delegate, rem);
            return new FilterOutputStream(bounded) {
                @Override
                public void write(int b) throws IOException {
                    consume(1L);
                    out.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    if (len < 0 || off < 0 || off + len > b.length) {
                        throw new IndexOutOfBoundsException();
                    }
                    consume(len);
                    out.write(b, off, len);
                }
            };
        }
    }

    public synchronized void registerExistingBytes(UUID userId, long bytes) {
        if (userId == null || bytes <= 0L) {
            return;
        }
        committedByUser.merge(userId, bytes, Long::sum);
        totalCommittedBytes += bytes;
    }

    public synchronized void releaseCommittedBytes(UUID userId, long bytes) {
        if (userId == null || bytes <= 0L) {
            return;
        }
        long current = committedByUser.getOrDefault(userId, 0L);
        long next = Math.max(0L, current - bytes);
        long delta = current - next;
        if (next == 0L) {
            committedByUser.remove(userId);
        } else {
            committedByUser.put(userId, next);
        }
        totalCommittedBytes = Math.max(0L, totalCommittedBytes - delta);
    }

    public synchronized void setTotalDiskUsageBaseline(long diskBytes, Map<UUID, Long> perUserBytes) {
        committedByUser.clear();
        long sumUsers = 0L;
        if (perUserBytes != null) {
            for (Map.Entry<UUID, Long> e : perUserBytes.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0L) {
                    committedByUser.put(e.getKey(), e.getValue());
                    sumUsers += e.getValue();
                }
            }
        }
        totalCommittedBytes = Math.max(Math.max(0L, diskBytes), sumUsers);
    }

    public synchronized long userUsedBytes(UUID userId) {
        return committedByUser.getOrDefault(userId, 0L) + reservedByUser.getOrDefault(userId, 0L);
    }

    public synchronized long totalUsedBytes() {
        return totalCommittedBytes + totalReservedBytes;
    }

    public synchronized long totalCommittedBytes() {
        return totalCommittedBytes;
    }

    public synchronized long totalReservedBytes() {
        return totalReservedBytes;
    }

    public synchronized int activeReservationCount() {
        return activeJobs.size();
    }

    public long maxJobBytes() {
        return maxJobBytes;
    }

    public long maxUserBytes() {
        return maxUserBytes;
    }

    public long maxTotalBytes() {
        return maxTotalBytes;
    }

    /**
     * Wraps an OutputStream to abort immediately if real written bytes exceed maxBytes (JB-03).
     */
    public OutputStream wrapCountedStream(OutputStream delegate, long maxBytes) {
        Objects.requireNonNull(delegate, "delegate");
        long limit = Math.max(0L, Math.min(maxBytes, maxJobBytes));
        return new FilterOutputStream(delegate) {
            private long written;

            @Override
            public void write(int b) throws IOException {
                if (written + 1L > limit) {
                    throw new QuotaExceededException("stream_byte_limit_exceeded");
                }
                out.write(b);
                written++;
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                if (len < 0 || off < 0 || off + len > b.length) {
                    throw new IndexOutOfBoundsException();
                }
                if (written + len > limit) {
                    throw new QuotaExceededException("stream_byte_limit_exceeded");
                }
                out.write(b, off, len);
                written += len;
            }
        };
    }

    /**
     * Startup sweeper removing stale temporary ingest directories without following symlinks.
     */
    public static int sweepStaleTempDirs(Path tempRoot) {
        if (tempRoot == null || !Files.exists(tempRoot, LinkOption.NOFOLLOW_LINKS)) {
            return 0;
        }
        if (Files.isSymbolicLink(tempRoot) || !Files.isDirectory(tempRoot, LinkOption.NOFOLLOW_LINKS)) {
            return 0;
        }
        int removed = 0;
        try (var stream = Files.list(tempRoot)) {
            for (Path child : stream.toList()) {
                if (deleteTreeNoFollow(child)) {
                    removed++;
                }
            }
        } catch (IOException ignored) {
        }
        return removed;
    }

    public static boolean deleteTreeNoFollow(Path path) {
        if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                return Files.deleteIfExists(path);
            }
            Files.walkFileTree(path, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (attrs.isSymbolicLink()) {
                        try {
                            Files.deleteIfExists(dir);
                        } catch (IOException ignored) {
                        }
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException ignored) {
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                    try {
                        Files.deleteIfExists(dir);
                    } catch (IOException ignored) {
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            return !Files.exists(path, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            return false;
        }
    }

    public static long measureDirectoryBytesNoFollow(Path root) {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return 0L;
        }
        long[] total = {0L};
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return attrs.isSymbolicLink() ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!attrs.isSymbolicLink() && attrs.isRegularFile()) {
                        total[0] += attrs.size();
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
        return total[0];
    }
}

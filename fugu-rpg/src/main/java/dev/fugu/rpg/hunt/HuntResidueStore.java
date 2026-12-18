package dev.fugu.rpg.hunt;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * ハント残滓の永続化（{@code hunt-residue.yml}）。
 *
 * <p>構造:
 * <pre>
 * version: 1
 * players:
 *   "&lt;uuid&gt;":
 *     day: "2026-12-15"
 *     granted: { nikillum: 2 }
 *     awarded:
 *       "2026-12-15": ["enc-1234"]
 *       "2026-12-14": ["enc-1233"]
 *     pending: ["&lt;base64 ItemStack&gt;"]
 * </pre>
 * 旧形式の平坦な {@code awarded_encounters} リストは読み込み時に {@code day} のバケットへ移行する。
 * 冪等キーは当日＋前日の2日分のみ保持し、1プレイヤーあたり最大 {@link #MAX_AWARDED_PER_PLAYER} 件
 * （超過は古い順に削除）へ剪定することで無制限肥大を防ぐ。日付（{@link HuntResidueDayKey} の
 * 02:00境界キー）が変わったら {@code granted} をリセットする。</p>
 *
 * <p>スレッドモデル: ライブ状態（{@link YamlConfiguration}）はメインスレッド専用で全メソッドを
 * {@code synchronized} する。非同期書込は {@link #snapshot()} でcapturedした不変のYAML文字列と
 * 世代番号を使い、{@code writeLock} で単一化＋世代ガードで古いスナップショットの上書きを防ぐ。
 * 通常経路は {@link #saveAsync()}（{@link #DEBOUNCE_MS} デバウンス＋非同期）、
 * {@code onDisable} 経路は {@link #flush()} の同期書込で取りこぼさない。
 * 保存は一時ファイル→原子移動（失敗時は非原子的移動へフォールバック）。
 * 破損ファイルの退避に失敗した場合は元ファイルを守るため一切書込しない。</p>
 */
public final class HuntResidueStore {
    public static final String FILE_NAME = "hunt-residue.yml";
    static final int SCHEMA_VERSION = 1;

    /** saveAsync のデバウンス（ミリ秒）。 */
    public static final long DEBOUNCE_MS = 2000L;
    /** 1プレイヤーが保持する冪等キーの最大件数（当日＋前日の範囲内で古い順に削除）。 */
    public static final int MAX_AWARDED_PER_PLAYER = 200;

    /** 遅延実行の抽象（本番はBukkit非同期スケジューラ、テストはフェイク）。 */
    public interface DelayedScheduler {
        TaskHandle schedule(Runnable task, long delayMillis);
    }

    /** スケジュール済みタスクのキャンセルハンドル。 */
    public interface TaskHandle {
        void cancel();
    }

    /** 破損ファイル退避用の移動処理（テストで失敗を注入できるよう差し替え可能）。 */
    interface CorruptMover {
        void move(Path source, Path target) throws IOException;
    }

    private static final CorruptMover DEFAULT_CORRUPT_MOVER =
            (source, target) -> Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);

    private static volatile ScheduledExecutorService sharedWriter;

    private final Path file;
    private final Logger logger;
    private final YamlConfiguration yaml;
    private final CorruptMover corruptMover;
    private final Object writeLock = new Object();

    private boolean dirty;
    private long generation;
    private volatile long writtenGeneration = -1L;
    private boolean preserveOriginalOnWriteFailure;
    private DelayedScheduler delayedScheduler;
    private TaskHandle pendingHandle;

    /** 不変スナップショット（YAML文字列＋世代番号）。 */
    record Snapshot(String yamlText, long generation) {}

    /**
     * dataFolder ディレクトリを受け取り、その下の {@code hunt-residue.yml}（{@link #FILE_NAME}）を
     * 保存先ファイルとする。ファイル名付きの File を渡すと二重ネストになるため、ディレクトリを渡すこと。
     */
    public HuntResidueStore(File dataFolder, Logger logger) {
        this(Objects.requireNonNull(dataFolder, "dataFolder").toPath().resolve(FILE_NAME), logger);
    }

    public HuntResidueStore(Path file, Logger logger) {
        this(file, logger, DEFAULT_CORRUPT_MOVER);
    }

    HuntResidueStore(Path file, Logger logger, CorruptMover corruptMover) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = logger == null ? Logger.getLogger(HuntResidueStore.class.getName()) : logger;
        this.corruptMover = corruptMover == null ? DEFAULT_CORRUPT_MOVER : corruptMover;
        this.yaml = new YamlConfiguration();
        loadInitial();
    }

    private void loadInitial() {
        yaml.set("version", SCHEMA_VERSION);
        if (Files.isDirectory(file)) {
            // 修正前ビルドが作った旧レイアウト（hunt-residue.yml ディレクトリ内に hunt-residue.yml）が
            // 残っている場合は、安全に正規パスへ移行する（移行できない場合は原本保持で書込拒否）。
            if (!migrateLegacyDirectoryLayout()) {
                dirty = true;
                yaml.set("players", null);
                yaml.set("version", SCHEMA_VERSION);
                return;
            }
        }
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            yaml.load(file.toFile());
            yaml.set("version", SCHEMA_VERSION);
            writtenGeneration = generation;
            migrateLegacyAwarded();
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            logger.log(Level.WARNING, FILE_NAME + " unreadable; backing up corrupt file before reinitializing", ex);
            if (backupCorrupt()) {
                // 破損ファイルは退避済みのため、空の状態から再構築してよい（元の内容は .corrupt-* に残る）。
                writtenGeneration = -1L;
                dirty = true;
            } else {
                // 退避失敗時は元ファイルを保持するため、以降の書込を一切行わない（空上書き防止）。
                preserveOriginalOnWriteFailure = true;
                dirty = true;
            }
            yaml.set("players", null);
            yaml.set("version", SCHEMA_VERSION);
        }
    }

    /**
     * 旧レイアウト移行: {@code hunt-residue.yml} がディレクトリで直下に {@code hunt-residue.yml}
     * ファイル1件だけがある場合、そのファイルを本来のパスへ移動して通常ファイルとして読み込める
     * ようにする。移行できない場合は元ディレクトリを保持し、{@link #preserveOriginalOnWriteFailure}
     * で以降の保存を拒否する（データを消して空初期化しない）。
     */
    private boolean migrateLegacyDirectoryLayout() {
        List<Path> entries;
        try (var stream = Files.list(file)) {
            entries = stream.toList();
        } catch (IOException | RuntimeException ex) {
            preserveOriginalOnWriteFailure = true;
            logger.log(
                    Level.SEVERE,
                    FILE_NAME
                            + " is a directory but its contents could not be inspected; original preserved,"
                            + " writes disabled. Inspect manually: "
                            + file,
                    ex);
            return false;
        }
        boolean onlyLegacyFile =
                entries.size() == 1
                        && entries.get(0).getFileName().toString().equals(FILE_NAME)
                        && Files.isRegularFile(entries.get(0));
        if (!onlyLegacyFile) {
            preserveOriginalOnWriteFailure = true;
            logger.log(
                    Level.SEVERE,
                    FILE_NAME
                            + " is a directory with unexpected contents "
                            + entries
                            + "; original directory preserved untouched, writes disabled. Inspect manually: "
                            + file);
            return false;
        }
        String baseName = file.getFileName() + ".legacy-dir-" + System.currentTimeMillis();
        Path backupDir = file.resolveSibling(baseName);
        int seq = 1;
        while (Files.exists(backupDir)) {
            backupDir = file.resolveSibling(baseName + "-" + seq++);
        }
        try {
            Files.move(file, backupDir);
        } catch (IOException | RuntimeException ex) {
            preserveOriginalOnWriteFailure = true;
            logger.log(
                    Level.SEVERE,
                    FILE_NAME
                            + " legacy directory could not be moved to "
                            + backupDir
                            + "; original preserved, writes disabled",
                    ex);
            return false;
        }
        try {
            Files.move(backupDir.resolve(FILE_NAME), file);
        } catch (IOException | RuntimeException ex) {
            preserveOriginalOnWriteFailure = true;
            try {
                Files.move(backupDir, file);
                logger.log(
                        Level.SEVERE,
                        FILE_NAME
                                + " legacy inner file could not be moved to its proper path; legacy directory"
                                + " restored to original path, writes disabled: "
                                + file,
                        ex);
            } catch (IOException | RuntimeException rollbackEx) {
                ex.addSuppressed(rollbackEx);
                logger.log(
                        Level.SEVERE,
                        FILE_NAME
                                + " legacy inner file could not be moved AND rollback failed; original data"
                                + " remains under backup directory "
                                + backupDir
                                + " — restore it manually to "
                                + file
                                + " (writes disabled)",
                        ex);
            }
            return false;
        }
        try {
            Files.delete(backupDir);
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    FILE_NAME + " legacy layout migrated but empty backup directory remains at " + backupDir,
                    ex);
        }
        logger.log(
                Level.WARNING,
                FILE_NAME
                        + " legacy nested layout migrated: inner file moved to proper path "
                        + file
                        + " (empty backup directory removed: "
                        + backupDir
                        + ")");
        return true;
    }

    /** 旧形式の平坦リストを day バケットへ移行する（読み込み時・コンストラクタ内のみ）。 */
    private void migrateLegacyAwarded() {
        ConfigurationSection players = yaml.getConfigurationSection("players");
        if (players == null) {
            return;
        }
        for (String uuid : players.getKeys(false)) {
            String playerBase = "players." + uuid;
            List<String> flat = yaml.getStringList(playerBase + ".awarded_encounters");
            if (flat.isEmpty()) {
                continue;
            }
            String day = yaml.getString(playerBase + ".day");
            if (day == null || day.isBlank()) {
                day = HuntResidueDayKey.currentDayKey();
            }
            String targetPath = playerBase + ".awarded." + day;
            Set<String> merged = new LinkedHashSet<>(yaml.getStringList(targetPath));
            merged.addAll(flat);
            yaml.set(targetPath, new ArrayList<>(merged));
            yaml.set(playerBase + ".awarded_encounters", null);
            markChangedLocked();
        }
    }

    private boolean backupCorrupt() {
        try {
            Path backup = file.resolveSibling(file.getFileName() + ".corrupt-" + System.currentTimeMillis());
            corruptMover.move(file, backup);
            logger.warning(FILE_NAME + " corrupt file backed up to " + backup.getFileName());
            return true;
        } catch (IOException ex) {
            logger.log(
                    Level.WARNING,
                    FILE_NAME + " corrupt backup failed; original file will be preserved (writes disabled)",
                    ex);
            return false;
        }
    }

    private static String base(UUID playerId) {
        return "players." + playerId;
    }

    private void markChangedLocked() {
        dirty = true;
        generation++;
    }

    /**
     * 日付不一致なら granted をリセットし、冪等キーを当日＋前日の2日分＋上限200件へ剪定する。
     * pending は保持する。
     */
    private void ensureDay(UUID playerId, String todayKey) {
        Objects.requireNonNull(playerId, "playerId");
        if (todayKey == null || todayKey.isBlank()) {
            return;
        }
        String path = base(playerId);
        String stored = yaml.getString(path + ".day");
        if (!todayKey.equals(stored)) {
            yaml.set(path + ".granted", null);
            yaml.set(path + ".day", todayKey);
            markChangedLocked();
        }
        pruneAwardedLocked(playerId, todayKey);
    }

    /** awarded を「当日＋前日」のみ・最大 {@link #MAX_AWARDED_PER_PLAYER} 件（古い順削除）へ剪定する。 */
    private void pruneAwardedLocked(UUID playerId, String todayKey) {
        if (todayKey == null || todayKey.isBlank()) {
            return;
        }
        LocalDate today;
        try {
            today = LocalDate.parse(todayKey.trim());
        } catch (DateTimeParseException ex) {
            return;
        }
        String basePath = base(playerId);
        String awardedPath = basePath + ".awarded";
        ConfigurationSection section = yaml.getConfigurationSection(awardedPath);
        if (section == null) {
            return;
        }
        Set<String> keep = new LinkedHashSet<>();
        keep.add(todayKey.trim());
        keep.add(today.minusDays(1).toString());
        boolean changed = false;
        List<String> dayKeys = new ArrayList<>(section.getKeys(false));
        List<String> sortedDays = new ArrayList<>(dayKeys);
        java.util.Collections.sort(sortedDays);
        for (String day : dayKeys) {
            if (!keep.contains(day)) {
                yaml.set(awardedPath + "." + day, null);
                changed = true;
            }
        }
        // 上限超過は古い日→古いエントリ順に削除する（ISO日付文字列の辞書順＝時系列順）。
        Map<String, List<String>> byDay = new LinkedHashMap<>();
        int total = 0;
        for (String day : sortedDays) {
            if (!keep.contains(day)) {
                continue;
            }
            List<String> entries = new ArrayList<>(yaml.getStringList(awardedPath + "." + day));
            byDay.put(day, entries);
            total += entries.size();
        }
        for (String day : sortedDays) {
            while (total > MAX_AWARDED_PER_PLAYER) {
                List<String> entries = byDay.get(day);
                if (entries == null || entries.isEmpty()) {
                    break;
                }
                entries.remove(0);
                total--;
                changed = true;
                if (entries.isEmpty()) {
                    yaml.set(awardedPath + "." + day, null);
                } else {
                    yaml.set(awardedPath + "." + day, new ArrayList<>(entries));
                }
            }
            if (total <= MAX_AWARDED_PER_PLAYER) {
                break;
            }
        }
        if (changed) {
            markChangedLocked();
        }
    }

    public synchronized int grantedToday(UUID playerId, String bossId, String todayKey) {
        if (playerId == null || bossId == null || bossId.isBlank()) {
            return 0;
        }
        ensureDay(playerId, todayKey);
        return Math.max(0, yaml.getInt(base(playerId) + ".granted." + bossId.trim(), 0));
    }

    public synchronized void addGranted(UUID playerId, String bossId, String todayKey, int delta) {
        if (playerId == null || bossId == null || bossId.isBlank() || delta <= 0) {
            return;
        }
        ensureDay(playerId, todayKey);
        String path = base(playerId) + ".granted." + bossId.trim();
        int current = Math.max(0, yaml.getInt(path, 0));
        int next;
        try {
            next = Math.addExact(current, delta);
        } catch (ArithmeticException overflow) {
            // P2-6: intオーバーフロー時は飽和させ負値化しない。
            next = Integer.MAX_VALUE;
        }
        yaml.set(path, next);
        markChangedLocked();
    }

    /**
     * {@link #addGranted} の取消用に日次枠を減算する（0未満にはしない）。
     * 保留付与トランザクションの保存失敗時に確定を巻き戻すために使う（B-251 P1）。
     */
    public synchronized void subtractGranted(UUID playerId, String bossId, String todayKey, int delta) {
        if (playerId == null || bossId == null || bossId.isBlank() || delta <= 0) {
            return;
        }
        ensureDay(playerId, todayKey);
        String path = base(playerId) + ".granted." + bossId.trim();
        int current = Math.max(0, yaml.getInt(path, 0));
        yaml.set(path, Math.max(0, current - delta));
        markChangedLocked();
    }

    private boolean hasAwardedLocked(UUID playerId, String encounterId) {
        String basePath = base(playerId);
        if (yaml.getStringList(basePath + ".awarded_encounters").contains(encounterId)) {
            return true;
        }
        ConfigurationSection section = yaml.getConfigurationSection(basePath + ".awarded");
        if (section == null) {
            return false;
        }
        for (String day : section.getKeys(false)) {
            if (yaml.getStringList(basePath + ".awarded." + day).contains(encounterId)) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean hasAwarded(UUID playerId, String encounterId) {
        if (playerId == null || encounterId == null || encounterId.isBlank()) {
            return false;
        }
        return hasAwardedLocked(playerId, encounterId);
    }

    /** encounter × player の冪等マーク（当日キー付き）。新規記録なら true、再送なら false。 */
    public synchronized boolean markAwarded(UUID playerId, String encounterId, String todayKey) {
        if (playerId == null || encounterId == null || encounterId.isBlank()) {
            return false;
        }
        String day = todayKey == null || todayKey.isBlank() ? HuntResidueDayKey.currentDayKey() : todayKey.trim();
        ensureDay(playerId, day);
        if (hasAwardedLocked(playerId, encounterId)) {
            return false;
        }
        String path = base(playerId) + ".awarded." + day;
        List<String> entries = new ArrayList<>(yaml.getStringList(path));
        entries.add(encounterId);
        yaml.set(path, entries);
        markChangedLocked();
        pruneAwardedLocked(playerId, day);
        return true;
    }

    /** 互換用: 当日キーは現在日から解決する。 */
    public synchronized boolean markAwarded(UUID playerId, String encounterId) {
        return markAwarded(playerId, encounterId, HuntResidueDayKey.currentDayKey());
    }

    /**
     * 冪等マークを取り消す（保留付与トランザクションの保存失敗時の巻き戻し用・B-251 P1）。
     * 旧形式フラットリストと日次バケットの両方から1件だけ除去する。
     */
    public synchronized boolean removeAwarded(UUID playerId, String encounterId) {
        if (playerId == null || encounterId == null || encounterId.isBlank()) {
            return false;
        }
        String basePath = base(playerId);
        boolean removed = false;
        List<String> flat = new ArrayList<>(yaml.getStringList(basePath + ".awarded_encounters"));
        if (flat.remove(encounterId)) {
            if (flat.isEmpty()) {
                yaml.set(basePath + ".awarded_encounters", null);
            } else {
                yaml.set(basePath + ".awarded_encounters", flat);
            }
            removed = true;
        }
        ConfigurationSection section = yaml.getConfigurationSection(basePath + ".awarded");
        if (section != null) {
            for (String day : new ArrayList<>(section.getKeys(false))) {
                String path = basePath + ".awarded." + day;
                List<String> entries = new ArrayList<>(yaml.getStringList(path));
                if (entries.remove(encounterId)) {
                    if (entries.isEmpty()) {
                        yaml.set(path, null);
                    } else {
                        yaml.set(path, entries);
                    }
                    removed = true;
                }
            }
        }
        if (removed) {
            markChangedLocked();
        }
        return removed;
    }

    /** 保持中の冪等キー総数（テスト／剪定確認用）。 */
    synchronized int awardedCount(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        String basePath = base(playerId);
        int total = yaml.getStringList(basePath + ".awarded_encounters").size();
        ConfigurationSection section = yaml.getConfigurationSection(basePath + ".awarded");
        if (section != null) {
            for (String day : section.getKeys(false)) {
                total += yaml.getStringList(basePath + ".awarded." + day).size();
            }
        }
        return total;
    }

    public synchronized void addPending(UUID playerId, String encodedItem) {
        if (playerId == null || encodedItem == null || encodedItem.isBlank()) {
            return;
        }
        String path = base(playerId) + ".pending";
        List<String> pending = new ArrayList<>(yaml.getStringList(path));
        pending.add(encodedItem);
        yaml.set(path, pending);
        markChangedLocked();
    }

    /**
     * 保留トークンを1件だけ除去する（保留付与トランザクションの保存失敗時の巻き戻し用・B-251 P1）。
     * 同一トークンが複数ある場合は先頭の1件だけを取り除く。
     */
    public synchronized boolean removePending(UUID playerId, String encodedItem) {
        if (playerId == null || encodedItem == null || encodedItem.isBlank()) {
            return false;
        }
        String path = base(playerId) + ".pending";
        List<String> pending = new ArrayList<>(yaml.getStringList(path));
        int index = pending.indexOf(encodedItem);
        if (index < 0) {
            return false;
        }
        pending.remove(index);
        if (pending.isEmpty()) {
            yaml.set(path, null);
        } else {
            yaml.set(path, pending);
        }
        markChangedLocked();
        return true;
    }

    public synchronized List<String> pendingEncoded(UUID playerId) {
        if (playerId == null) {
            return List.of();
        }
        return List.copyOf(yaml.getStringList(base(playerId) + ".pending"));
    }

    public synchronized void replacePending(UUID playerId, List<String> remaining) {
        if (playerId == null) {
            return;
        }
        String path = base(playerId) + ".pending";
        if (remaining == null || remaining.isEmpty()) {
            yaml.set(path, null);
        } else {
            yaml.set(path, new ArrayList<>(remaining));
        }
        markChangedLocked();
    }

    public synchronized boolean isDirty() {
        return dirty;
    }

    public synchronized void setDelayedScheduler(DelayedScheduler scheduler) {
        this.delayedScheduler = scheduler;
    }

    /** 現在の YAML 文字列（テストの往復検証用）。 */
    synchronized String toYamlString() {
        return yaml.saveToString();
    }

    /** ライブ状態の不変スナップショットをcapturedする（メインスレッド想定・短時間ロック）。 */
    synchronized Snapshot snapshot() {
        yaml.set("version", SCHEMA_VERSION);
        return new Snapshot(yaml.saveToString(), generation);
    }

    /**
     * スナップショットを原子的に書く。書込は {@code writeLock} で単一化し、
     * 世代ガードにより古いスナップショットが新しい内容を上書きしない。
     */
    boolean writeSnapshot(Snapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        if (preserveOriginalOnWriteFailure) {
            logger.warning(FILE_NAME + " write skipped to preserve corrupt original file (backup failed)");
            return false;
        }
        synchronized (writeLock) {
            if (snapshot.generation() <= writtenGeneration) {
                return true;
            }
            try {
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
                Files.writeString(tmp, snapshot.yamlText(), StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
                writtenGeneration = snapshot.generation();
            } catch (IOException ex) {
                logger.log(Level.WARNING, FILE_NAME + " save failed", ex);
                return false;
            }
        }
        synchronized (this) {
            if (snapshot.generation() == generation) {
                dirty = false;
            }
        }
        return true;
    }

    /** 非同期書込の実体: 最新スナップショットをcapturedして書く。 */
    void flushAsyncSnapshot() {
        Snapshot snapshot = snapshot();
        writeSnapshot(snapshot);
    }

    private void cancelPendingLocked() {
        if (pendingHandle != null) {
            try {
                pendingHandle.cancel();
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, FILE_NAME + " pending async write cancel failed", ex);
            }
            pendingHandle = null;
        }
    }

    private static TaskHandle scheduleShared(Runnable task, long delayMillis) {
        ScheduledExecutorService executor = sharedWriter;
        if (executor == null || executor.isShutdown()) {
            synchronized (HuntResidueStore.class) {
                executor = sharedWriter;
                if (executor == null || executor.isShutdown()) {
                    executor =
                            Executors.newScheduledThreadPool(
                                    1,
                                    runnable -> {
                                        Thread thread = new Thread(runnable, "hunt-residue-writer");
                                        thread.setDaemon(true);
                                        return thread;
                                    });
                    sharedWriter = executor;
                }
            }
        }
        ScheduledFuture<?> future = executor.schedule(task, Math.max(0L, delayMillis), TimeUnit.MILLISECONDS);
        return () -> future.cancel(false);
    }

    /**
     * デバウンス（{@link #DEBOUNCE_MS}）付き非同期書込を予約する。
     * 連続呼び出しでは前回の予約をキャンセルし、最後の1回だけが書く。
     * スケジューラ未設定時は共有の単一スレッドライタへフォールバックする。
     */
    /** 永続化先ファイル（保留退避ファイルの配置先算出用）。 */
    public Path file() {
        return file;
    }

    public synchronized boolean saveAsync() {
        if (preserveOriginalOnWriteFailure) {
            logger.warning(FILE_NAME + " async write skipped to preserve corrupt original file (backup failed)");
            return false;
        }
        if (!dirty && generation <= writtenGeneration) {
            return true;
        }
        cancelPendingLocked();
        java.util.concurrent.atomic.AtomicReference<TaskHandle> currentHandle =
                new java.util.concurrent.atomic.AtomicReference<>();
        Runnable task =
                () -> {
                    synchronized (HuntResidueStore.this) {
                        // 自分のハンドルが現行なら外す（新しい予約に消されないよう同一性で判定）。
                        // holder は schedule 後に埋まるため、実行時には設定済み。
                        if (pendingHandle != null && pendingHandle == currentHandle.get()) {
                            pendingHandle = null;
                        }
                    }
                    flushAsyncSnapshot();
                };
        TaskHandle handle;
        DelayedScheduler scheduler = delayedScheduler;
        try {
            handle = scheduler != null ? scheduler.schedule(task, DEBOUNCE_MS) : scheduleShared(task, DEBOUNCE_MS);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, FILE_NAME + " async scheduler unavailable, using shared writer", ex);
            try {
                handle = scheduleShared(task, DEBOUNCE_MS);
            } catch (RuntimeException sharedFailure) {
                logger.log(Level.WARNING, FILE_NAME + " async write scheduling failed", sharedFailure);
                return false;
            }
        }
        currentHandle.set(handle);
        pendingHandle = handle;
        return true;
    }

    /** 原子的同期保存（flush／テスト用）。 */
    public synchronized boolean save() {
        Snapshot snapshot = snapshot();
        return writeSnapshot(snapshot);
    }

    /** onDisable 用 flush。保留中の非同期書込をキャンセルし、同期で確実に書く。 */
    public synchronized boolean flush() {
        cancelPendingLocked();
        Snapshot snapshot = snapshot();
        return writeSnapshot(snapshot);
    }
}

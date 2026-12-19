package dev.fugu.raid;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * B-251 レイド残滓の冪等キー＆保留リスト永続化（{@code plugins/FuguRaid/raid-residue.yml}）。
 *
 * <p>構造: {@code version}, {@code awarded_runs}（冪等キーのリング・直近 {@value #MAX_AWARDED_KEYS} 件）,
 * {@code pending}（{@code "<uuid>": [token...]}・メールボックス利用不可時の保留フォールバック。
 * token は {@code <residueId>|<mailKey>} 形式で再配送時も同一メールボックスキーを再利用する）。
 * 原子的書込（一時ファイル → {@code ATOMIC_MOVE}、不可時は通常 move へフォールバック）。
 * 破損時はバックアップ退避（quarantine）＋手動復旧手順付きログし、空上書きしない。退避にも失敗した場合は
 * {@link #isDegraded()} となり保存を拒否する（{@link RaidStatsStore} と同方式）。</p>
 *
 * <p>冪等キー500件リングの前提: 現行経路では同一 (runId, player) の精算はセッション側で一-shotに
 * 制御されており再精算は構造的に不可能なため、リング超過で古いキーが消えても再付与は起きない
 * （メールボックス側の冪等キーが多重防御になる）。</p>
 */
public final class RaidResidueStore {
    public static final int MAX_AWARDED_KEYS = 500;

    private final Path storeFile;
    private final Logger logger;
    private final Set<String> awardedKeys = new LinkedHashSet<>();
    private final Map<UUID, List<String>> pendingByPlayer = new LinkedHashMap<>();
    private volatile boolean readOnlyDegraded;
    private volatile Path lastQuarantinedPath;

    public RaidResidueStore(Path storeFile, Logger logger) {
        this.storeFile = Objects.requireNonNull(storeFile, "storeFile");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public Path storeFile() {
        return storeFile;
    }

    public synchronized boolean isDegraded() {
        return readOnlyDegraded;
    }

    public synchronized Path lastQuarantinedPath() {
        return lastQuarantinedPath;
    }

    public synchronized void load() {
        awardedKeys.clear();
        pendingByPlayer.clear();
        if (!Files.exists(storeFile)) {
            readOnlyDegraded = false;
            return;
        }
        try {
            String content = Files.readString(storeFile, StandardCharsets.UTF_8);
            if (content == null || content.isBlank()) {
                readOnlyDegraded = false;
                return;
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(content);
            if (yaml.contains("version") && (!yaml.isInt("version") || yaml.getInt("version") != 1)) {
                throw new IllegalStateException("Unsupported raid-residue.yml version");
            }
            if (yaml.contains("awarded_runs") && !yaml.isList("awarded_runs")) {
                throw new IllegalStateException("Invalid awarded_runs in raid-residue.yml");
            }
            if (yaml.contains("pending") && !yaml.isConfigurationSection("pending")) {
                throw new IllegalStateException("Invalid pending section in raid-residue.yml");
            }
            for (String key : yaml.getStringList("awarded_runs")) {
                if (key != null && !key.isBlank()) {
                    awardedKeys.add(key);
                }
            }
            trimAwardedKeys();
            ConfigurationSection pendingSec = yaml.getConfigurationSection("pending");
            if (pendingSec != null) {
                for (String key : pendingSec.getKeys(false)) {
                    UUID uuid = UUID.fromString(key);
                    if (!pendingSec.isList(key)) {
                        throw new IllegalStateException("Invalid pending entry for player " + key);
                    }
                    List<String> residueIds = new ArrayList<>();
                    for (String residueId : pendingSec.getStringList(key)) {
                        if (residueId != null && !residueId.isBlank()) {
                            residueIds.add(residueId);
                        }
                    }
                    if (!residueIds.isEmpty()) {
                        pendingByPlayer.put(uuid, residueIds);
                    }
                }
            }
            readOnlyDegraded = false;
        } catch (Exception ex) {
            awardedKeys.clear();
            pendingByPlayer.clear();
            quarantineCorruptStore(ex);
        }
    }

    public synchronized boolean save() {
        if (readOnlyDegraded) {
            logger.severe("Refusing to save raid-residue.yml while readOnlyDegraded: " + storeFile);
            return false;
        }
        Path tmpFile = storeFile.resolveSibling(storeFile.getFileName().toString() + ".tmp");
        try {
            Path parent = storeFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("version", 1);
            yaml.set("awarded_runs", new ArrayList<>(awardedKeys));
            for (Map.Entry<UUID, List<String>> entry : pendingByPlayer.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isEmpty()) {
                    continue;
                }
                yaml.set("pending." + entry.getKey(), new ArrayList<>(entry.getValue()));
            }
            Files.writeString(tmpFile, yaml.saveToString(), StandardCharsets.UTF_8);
            moveAtomicOrReplace(tmpFile, storeFile);
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.SEVERE, "Failed saving raid-residue.yml to " + storeFile, ex);
            return false;
        }
    }

    /**
     * 冪等キーを新規登録する。既付与なら {@code false}（呼び出し側は付与しない）。
     * ディスク書込みはしない。呼び出し側は配送（メールボックス）確定後、または保留追加後に
     * {@link #save()} して永続化する（保存失敗時は成功通知しないこと）。
     * 直近 {@value #MAX_AWARDED_KEYS} 件を超えた古いキーから捨てる（前提はクラス Javadoc 参照）。
     */
    public synchronized boolean tryClaimAward(String awardKey) {
        if (awardKey == null || awardKey.isBlank()) {
            return false;
        }
        if (!awardedKeys.add(awardKey)) {
            return false;
        }
        trimAwardedKeys();
        return true;
    }

    public synchronized boolean hasAwarded(String awardKey) {
        return awardKey != null && awardedKeys.contains(awardKey);
    }

    /**
     * {@link #tryClaimAward} の取消（保留保存失敗時の巻き戻し用・B-251 パトロール）。
     * 取り消したキーは再付与試行で再び取得できるようになる。
     */
    public synchronized boolean removeAwarded(String awardKey) {
        if (awardKey == null || awardKey.isBlank()) {
            return false;
        }
        return awardedKeys.remove(awardKey);
    }

    public synchronized int awardedCount() {
        return awardedKeys.size();
    }

    public synchronized List<String> awardedKeysSnapshot() {
        return List.copyOf(awardedKeys);
    }

    /** メールボックス利用不可時の保留トークン（{@code <residueId>|<mailKey>}）を 1 件追加する。 */
    public synchronized void addPending(UUID playerId, String pendingToken) {
        if (playerId == null || pendingToken == null || pendingToken.isBlank()) {
            return;
        }
        pendingByPlayer.computeIfAbsent(playerId, k -> new ArrayList<>()).add(pendingToken);
    }

    public synchronized List<String> pendingOf(UUID playerId) {
        if (playerId == null) {
            return List.of();
        }
        List<String> pending = pendingByPlayer.get(playerId);
        return pending == null ? List.of() : List.copyOf(pending);
    }

    /** 保留トークンを1件だけ除去する（保留保存失敗時の巻き戻し用）。同一トークンが複数ある場合は先頭1件。 */
    public synchronized boolean removePending(UUID playerId, String pendingToken) {
        if (playerId == null || pendingToken == null || pendingToken.isBlank()) {
            return false;
        }
        List<String> pending = pendingByPlayer.get(playerId);
        if (pending == null || !pending.remove(pendingToken)) {
            return false;
        }
        if (pending.isEmpty()) {
            pendingByPlayer.remove(playerId);
        }
        return true;
    }

    /** 配布後に残った分だけを保留として置き換える（空なら項目ごと除去）。 */
    public synchronized void replacePending(UUID playerId, List<String> remaining) {
        if (playerId == null) {
            return;
        }
        if (remaining == null || remaining.isEmpty()) {
            pendingByPlayer.remove(playerId);
            return;
        }
        pendingByPlayer.put(playerId, new ArrayList<>(remaining));
    }

    private void trimAwardedKeys() {
        while (awardedKeys.size() > MAX_AWARDED_KEYS) {
            Iterator<String> it = awardedKeys.iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
        }
    }

    private void quarantineCorruptStore(Exception cause) {
        String baseName = storeFile.getFileName().toString() + ".corrupt-" + System.currentTimeMillis();
        Path quarantine = storeFile.resolveSibling(baseName);
        int seq = 1;
        while (Files.exists(quarantine)) {
            quarantine = storeFile.resolveSibling(baseName + "-" + seq++);
        }
        try {
            moveAtomicOrReplace(storeFile, quarantine);
            lastQuarantinedPath = quarantine;
            logger.log(
                    Level.SEVERE,
                    "Corrupt raid-residue.yml quarantined from "
                            + storeFile
                            + " to "
                            + quarantine
                            + ". MANUAL RECOVERY: stop the server, repair or restore a backup of the quarantined file "
                            + quarantine.getFileName()
                            + ", then copy/rename it back to "
                            + storeFile.getFileName()
                            + " and restart FuguRaid. Do not edit the file while the server is running.",
                    cause);
        } catch (Exception qEx) {
            readOnlyDegraded = true;
            logger.log(
                    Level.SEVERE,
                    "Failed to quarantine raid-residue.yml; entering readOnlyDegraded. MANUAL RECOVERY: stop the server, inspect "
                            + storeFile
                            + " manually, repair or move it aside, then restart FuguRaid.",
                    qEx);
            logger.log(Level.SEVERE, "Original raid-residue.yml failure", cause);
        }
    }

    private static void moveAtomicOrReplace(Path source, Path target) throws IOException {
        try {
            Files.move(
                    source,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}

package dev.fugu.companion.fabric.client;

import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure text/protocol helpers for the client self-update flow. Kept free of Minecraft
 * classes so the wording, click-command parsing and the stdin REJOIN encoding can be
 * unit-tested with dummy values. Nothing here logs launch arguments.
 */
final class ClientUpdateMessages {
    static final String START_COMMAND = "/fuguupdate start";
    static final String CANCEL_COMMAND = "/fuguupdate cancel";
    static final String START_LABEL = "[更新して再接続]";
    static final String CANCEL_LABEL = "[キャンセル]";
    static final String DEFAULT_MAIN_CLASS = "net.fabricmc.loader.impl.launch.knot.KnotClient";

    static final int MAX_SERVER_LENGTH = 255;
    static final int MAX_SERVER_NAME_LENGTH = 256;
    static final int MAX_ARGS = 200;
    static final int MAX_ARG_LENGTH = 1_048_576;
    static final int MAX_CLASSPATH_LENGTH = 1_048_576;
    static final int MAX_MAIN_CLASS_LENGTH = 4096;
    private static final Pattern SERVER_PATTERN = Pattern.compile("^[A-Za-z0-9.\\-_:\\[\\]]+$");
    private static final Pattern MAIN_CLASS_PATTERN = Pattern.compile("^[A-Za-z0-9_.$]+$");

    static final Set<String> KNOWN_PHASES =
            Set.of(
                    "downloading",
                    "ready",
                    "waiting_exit",
                    "applying",
                    "applied",
                    "launching",
                    "fallback_launcher",
                    "error");

    private ClientUpdateMessages() {}

    enum ClickAction {
        NONE,
        START,
        CANCEL
    }

    static ClickAction parseClickCommand(String command) {
        if (command == null) {
            return ClickAction.NONE;
        }
        String trimmed = command.trim();
        if (trimmed.isEmpty()) {
            return ClickAction.NONE;
        }
        String[] parts = trimmed.split("\\s+");
        if (parts.length != 2 || !"/fuguupdate".equalsIgnoreCase(parts[0])) {
            return ClickAction.NONE;
        }
        if ("start".equalsIgnoreCase(parts[1])) {
            return ClickAction.START;
        }
        if ("cancel".equalsIgnoreCase(parts[1])) {
            return ClickAction.CANCEL;
        }
        return ClickAction.NONE;
    }

    static boolean isKnownPhase(String phase) {
        return phase != null && KNOWN_PHASES.contains(phase.trim());
    }

    /**
     * A polled {@code state.properties} row may only drive HUD/chat when it belongs to the
     * current begin() attempt: same target version, a known phase, and written at or after
     * {@code beginEpochMs}. Stale rows from a previous game/helper session are ignored.
     */
    static boolean isAdoptableState(
            String stateVersion, String targetVersion, String phase, long updatedAtEpochMs, long beginEpochMs) {
        if (stateVersion == null || targetVersion == null) {
            return false;
        }
        if (!stateVersion.trim().equals(targetVersion.trim())) {
            return false;
        }
        if (!isKnownPhase(phase)) {
            return false;
        }
        return beginEpochMs <= 0 || updatedAtEpochMs >= beginEpochMs;
    }

    /** JOIN-time self-update eligibility: a usable session user must exist (values not kept). */
    static boolean isUsableSessionUser(String name, String profileId, String accessToken) {
        return name != null
                && !name.isBlank()
                && profileId != null
                && !profileId.isBlank()
                && accessToken != null
                && !accessToken.isBlank();
    }

    /**
     * Mirror of the helper-side REJOIN validation (Lane 2 {@code RejoinProtocol}).
     * Returns the resolved server name (falling back to {@code server} when the display
     * name is blank/invalid) when the whole launch info is sendable, otherwise empty.
     * Never includes argument values in any diagnostic.
     */
    static Optional<String> validateRejoin(
            String server,
            String serverName,
            String javaExe,
            String workingDir,
            String mainClass,
            String classpath,
            List<String> jvmArgs,
            List<String> gameArgs) {
        if (server == null || server.isEmpty() || server.length() > MAX_SERVER_LENGTH) {
            return Optional.empty();
        }
        if (!SERVER_PATTERN.matcher(server).matches()) {
            return Optional.empty();
        }
        String resolvedName = resolveServerName(server, serverName);
        if (!isAbsolutePath(javaExe) || !isAbsolutePath(workingDir)) {
            return Optional.empty();
        }
        if (mainClass == null
                || mainClass.isEmpty()
                || mainClass.length() > MAX_MAIN_CLASS_LENGTH
                || !MAIN_CLASS_PATTERN.matcher(mainClass).matches()) {
            return Optional.empty();
        }
        if (classpath == null
                || classpath.isEmpty()
                || classpath.length() > MAX_CLASSPATH_LENGTH
                || classpath.indexOf('\0') >= 0) {
            return Optional.empty();
        }
        if (!isValidArgs(jvmArgs) || !isValidArgs(gameArgs)) {
            return Optional.empty();
        }
        return Optional.of(resolvedName);
    }

    static String resolveServerName(String server, String serverName) {
        if (serverName == null || serverName.isBlank()) {
            return server;
        }
        if (serverName.length() > MAX_SERVER_NAME_LENGTH || hasIsoControl(serverName)) {
            return server;
        }
        return serverName;
    }

    private static boolean isAbsolutePath(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_ARG_LENGTH || hasIsoControl(value)) {
            return false;
        }
        try {
            return Path.of(value).isAbsolute();
        } catch (InvalidPathException ex) {
            return false;
        }
    }

    private static boolean isValidArgs(List<String> args) {
        if (args == null) {
            return true;
        }
        if (args.size() > MAX_ARGS) {
            return false;
        }
        for (String arg : args) {
            if (arg == null || arg.length() > MAX_ARG_LENGTH || arg.indexOf('\0') >= 0 || hasIsoControl(arg)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasIsoControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    static String downloading(String currentVersion, String targetVersion, long downloaded, long total) {
        return "更新 v"
                + blankTo(currentVersion, "?")
                + " → v"
                + blankTo(targetVersion, "?")
                + " を準備中… "
                + percent(downloaded, total)
                + "%";
    }

    static String ready(String targetVersion) {
        return "更新の準備完了 v" + blankTo(targetVersion, "?") + "（チャットで更新）";
    }

    static String downloadError() {
        return "更新のダウンロードに失敗（ページを開けます）";
    }

    static String countdown(int secondsRemaining) {
        int seconds = Math.max(0, secondsRemaining);
        return "更新まで あと " + seconds + " 秒（中止はチャットの[キャンセル]）";
    }

    static String legacyNotice(String localVersion, String remoteVersion) {
        return "更新あり v" + localVersion + " → v" + remoteVersion + "  knt5.com";
    }

    static String discoveredChat(String currentVersion, String targetVersion) {
        return "[fugu] 更新 v"
                + blankTo(currentVersion, "?")
                + " → v"
                + blankTo(targetVersion, "?")
                + " が見つかりました。バックグラウンドで更新をダウンロードします。";
    }

    static String readyChatPrefix(String targetVersion) {
        return "[fugu] 更新の準備ができました: ";
    }

    static String readyHover(String targetVersion) {
        return "クリックで更新して再接続します（5秒後に再起動してサーバーへ戻ります）";
    }

    static String countdownChatPrefix() {
        return "[fugu] 5秒後に更新して再接続します。 ";
    }

    static String countdownHover() {
        return "クリックでカウントダウンを中止します";
    }

    static String cancelledChat() {
        return "[fugu] 更新をキャンセルしました（ダウンロード済みの更新は次回起動時に適用されます）";
    }

    static String downloadFailedChat() {
        return "[fugu] 更新のダウンロードに失敗しました。ページから入れ直してください: ";
    }

    static String helperFailedChat() {
        return "[fugu] 更新のダウンロードを開始できませんでした。ページから入れ直してください: ";
    }

    static String notReadyChat() {
        return "[fugu] まだ更新の準備ができていません。ダウンロード完了後にクリックしてください。";
    }

    static String cannotStartChat() {
        return "[fugu] 更新を開始できませんでした（接続・準備状態を確認してください）。";
    }

    static String relaunchUnavailableChat() {
        return "[fugu] 自動再起動できませんでした。ページから更新してください: ";
    }

    static String startingChat() {
        return "[fugu] 更新して再接続します。";
    }

    static int percent(long downloaded, long total) {
        if (total <= 0) {
            return 0;
        }
        long value = (downloaded * 100L) / total;
        if (value < 0) {
            return 0;
        }
        return (int) Math.min(100L, value);
    }

    static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    // ---- REJOIN stdin protocol (design memo §2.3) ----

    static String buildRejoinBlock(
            String server,
            String serverName,
            String javaExe,
            String workingDir,
            String mainClass,
            String classpath,
            List<String> jvmArgs,
            List<String> gameArgs) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("REJOIN\n");
        appendEntry(sb, "server", server);
        appendEntry(sb, "serverName", serverName);
        appendEntry(sb, "javaExe", javaExe);
        appendEntry(sb, "workingDir", workingDir);
        appendEntry(sb, "mainClass", mainClass);
        appendEntry(sb, "classpath", classpath);
        if (jvmArgs != null) {
            for (String arg : jvmArgs) {
                appendEntry(sb, "jvmArg", arg);
            }
        }
        if (gameArgs != null) {
            for (String arg : gameArgs) {
                appendEntry(sb, "gameArg", arg);
            }
        }
        sb.append("END\n");
        return sb.toString();
    }

    private static void appendEntry(StringBuilder sb, String key, String value) {
        String encoded =
                Base64.getEncoder().encodeToString((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
        sb.append(key).append('=').append(encoded).append('\n');
    }

    /** Drops {@code -cp}/{@code -classpath}/{@code -jar} (and their values) from JVM args. */
    static List<String> filterJvmArgs(List<String> inputArguments) {
        List<String> out = new ArrayList<>();
        if (inputArguments == null) {
            return out;
        }
        boolean skipNext = false;
        for (String arg : inputArguments) {
            if (arg == null) {
                continue;
            }
            if (skipNext) {
                skipNext = false;
                continue;
            }
            String lower = arg.toLowerCase(Locale.ROOT);
            if (lower.equals("-cp") || lower.equals("-classpath") || lower.equals("-jar")) {
                skipNext = true;
                continue;
            }
            if (lower.startsWith("-cp=")
                    || lower.startsWith("-classpath=")
                    || lower.startsWith("-jar=")) {
                continue;
            }
            out.add(arg);
        }
        return List.copyOf(out);
    }

    /**
     * Drops classpath entries that are direct children of {@code modsDir} (defense:
     * production Fabric classpaths normally never contain them, but a stale mod jar
     * entry must not survive into the relaunched game). Other entries are kept verbatim.
     */
    static String filterClasspathFromModsDir(String classpath, Path modsDir) {
        if (classpath == null || classpath.isBlank() || modsDir == null) {
            return classpath == null ? "" : classpath;
        }
        Path modsAbs;
        try {
            modsAbs = modsDir.toAbsolutePath().normalize();
        } catch (Throwable t) {
            return classpath;
        }
        String separator = java.io.File.pathSeparator;
        List<String> kept = new ArrayList<>();
        for (String entry : classpath.split(java.util.regex.Pattern.quote(separator), -1)) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            if (isDirectModsEntry(entry, modsAbs)) {
                continue;
            }
            kept.add(entry);
        }
        return String.join(separator, kept);
    }

    private static boolean isDirectModsEntry(String entry, Path modsAbs) {
        try {
            Path candidate = Path.of(entry).toAbsolutePath().normalize();
            Path parent = candidate.getParent();
            return parent != null && parent.equals(modsAbs);
        } catch (Throwable t) {
            return false;
        }
    }

    static String resolveMainClass(String sunJavaCommand) {
        if (sunJavaCommand == null || sunJavaCommand.isBlank()) {
            return DEFAULT_MAIN_CLASS;
        }
        String first = sunJavaCommand.trim().split("\\s+")[0].trim();
        if (first.isEmpty() || !first.matches("[A-Za-z0-9_.$]+")) {
            return DEFAULT_MAIN_CLASS;
        }
        return first;
    }

    /**
     * Derives the Minecraft version from a launcher version id such as
     * {@code fabric-loader-0.19.3-26.2}; plain ids are returned unchanged.
     */
    static String resolveMinecraftVersion(String launchedVersion) {
        if (launchedVersion == null || launchedVersion.isBlank()) {
            return "";
        }
        String value = launchedVersion.trim();
        if (!value.toLowerCase(Locale.ROOT).startsWith("fabric-loader-")) {
            return value;
        }
        int lastDash = value.lastIndexOf('-');
        if (lastDash < 0 || lastDash == value.length() - 1) {
            return value;
        }
        return value.substring(lastDash + 1);
    }

    /** Extracts {@code assetIndex.id} from a version JSON document, or "" when absent. */
    static String extractAssetIndexId(String versionJson) {
        if (versionJson == null || versionJson.isBlank()) {
            return "";
        }
        int marker = versionJson.indexOf("\"assetIndex\"");
        if (marker < 0) {
            return "";
        }
        int idMarker = versionJson.indexOf("\"id\"", marker);
        if (idMarker < 0) {
            return "";
        }
        int colon = versionJson.indexOf(':', idMarker);
        if (colon < 0) {
            return "";
        }
        int start = colon + 1;
        while (start < versionJson.length() && Character.isWhitespace(versionJson.charAt(start))) {
            start++;
        }
        if (start >= versionJson.length() || versionJson.charAt(start) != '"') {
            return "";
        }
        int end = versionJson.indexOf('"', start + 1);
        if (end < 0) {
            return "";
        }
        return versionJson.substring(start + 1, end).trim();
    }
}

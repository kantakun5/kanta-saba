package dev.fugu.companion.fabric.update;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * stdin 制御プロトコル（REJOIN ... END、値は標準 Base64）の解析と検証。
 * 値はメモリ保持のみ。ログ・state・job・例外メッセージへ出さないため、本クラスは値を例外に含めない。
 */
public final class RejoinProtocol {
    public static final int MAX_SERVER_LENGTH = 255;
    public static final int MAX_SERVER_NAME_LENGTH = 256;
    public static final int MAX_ARGS = 200;
    public static final int MAX_ARG_LENGTH = 1_048_576;
    public static final int MAX_CLASSPATH_LENGTH = 1_048_576;
    private static final int MAX_MAIN_CLASS_LENGTH = 4096;
    private static final int MAX_ENCODED_LENGTH = 2_100_000;
    // 正当なブロックは REJOIN/END + 単独キー6 + 引数最大400 で 408 行。超過は読み取り段階で早期に拒否する
    private static final int MAX_BLOCK_LINES = 1024;
    private static final Pattern SERVER_PATTERN = Pattern.compile("^[A-Za-z0-9.\\-_:\\[\\]]+$");
    private static final Pattern MAIN_CLASS_PATTERN = Pattern.compile("^[A-Za-z0-9_.$]+$");

    public record RejoinRequest(
            String server,
            String serverName,
            String javaExe,
            String workingDir,
            String mainClass,
            String classpath,
            List<String> jvmArgs,
            List<String> gameArgs) {
        public RejoinRequest {
            jvmArgs = jvmArgs == null ? List.of() : List.copyOf(jvmArgs);
            gameArgs = gameArgs == null ? List.of() : List.copyOf(gameArgs);
        }

        /** server/mainClass 以外（gameArgs 内のトークンを含む）は伏せて出力し、誤ログを防ぐ。 */
        @Override
        public String toString() {
            return "RejoinRequest[server=" + server
                    + ", mainClass=" + mainClass
                    + ", serverName=<redacted>, javaExe=<redacted>, workingDir=<redacted>"
                    + ", classpath=<redacted>, jvmArgs=<redacted>, gameArgs=<redacted>]";
        }
    }

    public enum ReadStatus {
        ABSENT,
        VALID,
        INVALID
    }

    /**
     * stdin 読み取り結果。「REJOIN 無し（absent）」と「REJOIN は来たが不正/不完全（invalid）」を
     * 区別できるようにし、不正時もフォールバック（autojoin/公式ランチャー）へ進めるようにする。
     * invalid 時は検証に通った server/serverName のみを fallback ヒントとして保持する。
     */
    public record ReadResult(
            ReadStatus status,
            Optional<RejoinRequest> request,
            Optional<String> fallbackServer,
            Optional<String> fallbackServerName) {
        public ReadResult {
            Objects.requireNonNull(status, "status");
            request = request == null ? Optional.empty() : request;
            fallbackServer = fallbackServer == null ? Optional.empty() : fallbackServer;
            fallbackServerName = fallbackServerName == null ? Optional.empty() : fallbackServerName;
            if (status == ReadStatus.VALID && request.isEmpty()) {
                throw new IllegalArgumentException("valid result requires request");
            }
            if (status != ReadStatus.VALID) {
                request = Optional.empty();
            }
        }

        public static ReadResult absent() {
            return new ReadResult(ReadStatus.ABSENT, Optional.empty(), Optional.empty(), Optional.empty());
        }

        public static ReadResult valid(RejoinRequest request) {
            Objects.requireNonNull(request, "request");
            return new ReadResult(ReadStatus.VALID, Optional.of(request),
                    Optional.of(request.server()), Optional.of(request.serverName()));
        }

        public static ReadResult invalid(Optional<String> fallbackServer, Optional<String> fallbackServerName) {
            return new ReadResult(ReadStatus.INVALID, Optional.empty(), fallbackServer, fallbackServerName);
        }

        public boolean isAbsent() {
            return status == ReadStatus.ABSENT;
        }

        public boolean isValid() {
            return status == ReadStatus.VALID;
        }

        public boolean isInvalid() {
            return status == ReadStatus.INVALID;
        }
    }

    private RejoinProtocol() {
    }

    /**
     * BufferedReader から REJOIN ブロックを 1 つ読む。
     * REJOIN が来なければ ABSENT、来たが END 欠落・検証不正・パース不能なら INVALID。
     */
    public static ReadResult readBlock(BufferedReader reader) throws IOException {
        List<String> collected = new ArrayList<>();
        boolean found = false;
        String line;
        while ((line = reader.readLine()) != null) {
            if (!found) {
                if (line.trim().equals("REJOIN")) {
                    found = true;
                    collected.add("REJOIN");
                }
                continue;
            }
            if (line.length() > MAX_ENCODED_LENGTH + 64) {
                return invalidResult(collected);
            }
            if (line.trim().equals("END")) {
                collected.add("END");
                Optional<RejoinRequest> parsed = parse(collected);
                return parsed.isPresent() ? ReadResult.valid(parsed.get()) : invalidResult(collected);
            }
            collected.add(line);
            if (collected.size() > MAX_BLOCK_LINES) {
                return invalidResult(collected);
            }
        }
        return found ? invalidResult(collected) : ReadResult.absent();
    }

    /** 不正ブロックから autojoin 用に使える server/serverName ヒントだけを抽出する（検証通過分のみ）。 */
    private static ReadResult invalidResult(List<String> blockLines) {
        String server = null;
        String serverName = null;
        boolean serverSeen = false;
        boolean serverNameSeen = false;
        for (String rawLine : blockLines) {
            if (rawLine == null) {
                continue;
            }
            String line = rawLine.trim();
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            try {
                if (key.equals("server") && !serverSeen) {
                    serverSeen = true;
                    server = decode(value);
                } else if (key.equals("serverName") && !serverNameSeen) {
                    serverNameSeen = true;
                    serverName = decode(value);
                }
            } catch (RuntimeException ignored) {
                // ヒント抽出は best effort。デコードできない値は使わない
            }
        }
        Optional<String> serverHint = server != null && isValidServer(server)
                ? Optional.of(server) : Optional.empty();
        Optional<String> serverNameHint = serverHint.isPresent() && serverName != null && !serverName.isBlank()
                && serverName.length() <= MAX_SERVER_NAME_LENGTH && !containsIsoControl(serverName)
                ? Optional.of(serverName) : Optional.empty();
        return ReadResult.invalid(serverHint, serverNameHint);
    }

    /** REJOIN ... END を含む行リストを検証付きでパースする。不正なら empty（例外を投げない）。 */
    public static Optional<RejoinRequest> parse(List<String> lines) {
        if (lines == null || lines.size() > MAX_BLOCK_LINES) {
            return Optional.empty();
        }
        try {
            boolean inBlock = false;
            boolean ended = false;
            String server = null;
            String serverName = null;
            String javaExe = null;
            String workingDir = null;
            String mainClass = null;
            String classpath = null;
            Set<String> seen = new HashSet<>();
            List<String> jvmArgs = new ArrayList<>();
            List<String> gameArgs = new ArrayList<>();

            for (String rawLine : lines) {
                if (rawLine == null || rawLine.length() > MAX_ENCODED_LENGTH + 64) {
                    return Optional.empty();
                }
                String line = rawLine.trim();
                if (!inBlock) {
                    if (line.isEmpty()) {
                        continue;
                    }
                    if (!line.equals("REJOIN")) {
                        return Optional.empty();
                    }
                    inBlock = true;
                    continue;
                }
                if (line.equals("END")) {
                    ended = true;
                    break;
                }
                if (line.isEmpty()) {
                    return Optional.empty();
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    return Optional.empty();
                }
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                switch (key) {
                    case "server" -> {
                        if (!seen.add(key)) return Optional.empty();
                        server = decode(value);
                    }
                    case "serverName" -> {
                        if (!seen.add(key)) return Optional.empty();
                        serverName = decode(value);
                    }
                    case "javaExe" -> {
                        if (!seen.add(key)) return Optional.empty();
                        javaExe = decode(value);
                    }
                    case "workingDir" -> {
                        if (!seen.add(key)) return Optional.empty();
                        workingDir = decode(value);
                    }
                    case "mainClass" -> {
                        if (!seen.add(key)) return Optional.empty();
                        mainClass = decode(value);
                    }
                    case "classpath" -> {
                        if (!seen.add(key)) return Optional.empty();
                        classpath = decode(value);
                    }
                    case "jvmArg" -> {
                        jvmArgs.add(decode(value));
                        if (jvmArgs.size() > MAX_ARGS) return Optional.empty();
                    }
                    case "gameArg" -> {
                        gameArgs.add(decode(value));
                        if (gameArgs.size() > MAX_ARGS) return Optional.empty();
                    }
                    default -> {
                        // unknown keys are ignored for forward compatibility
                    }
                }
            }
            if (!inBlock || !ended) {
                return Optional.empty();
            }
            if (!isValidServer(server)) {
                return Optional.empty();
            }
            String resolvedServerName = serverName == null || serverName.isBlank() ? server : serverName;
            if (resolvedServerName.length() > MAX_SERVER_NAME_LENGTH || containsIsoControl(resolvedServerName)) {
                return Optional.empty();
            }
            if (!isAbsolutePath(javaExe) || !isAbsolutePath(workingDir)) {
                return Optional.empty();
            }
            if (mainClass == null || mainClass.isEmpty() || mainClass.length() > MAX_MAIN_CLASS_LENGTH
                    || !MAIN_CLASS_PATTERN.matcher(mainClass).matches()) {
                return Optional.empty();
            }
            if (classpath == null || classpath.isEmpty() || classpath.length() > MAX_CLASSPATH_LENGTH
                    || containsIsoControl(classpath)) {
                return Optional.empty();
            }
            if (!isValidArgs(jvmArgs) || !isValidArgs(gameArgs)) {
                return Optional.empty();
            }
            return Optional.of(new RejoinRequest(
                    server, resolvedServerName, javaExe, workingDir, mainClass, classpath, jvmArgs, gameArgs));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static boolean isValidServer(String server) {
        return server != null && !server.isEmpty() && server.length() <= MAX_SERVER_LENGTH
                && SERVER_PATTERN.matcher(server).matches();
    }

    private static boolean isAbsolutePath(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_ARG_LENGTH || containsIsoControl(value)) {
            return false;
        }
        try {
            return Path.of(value).isAbsolute();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isValidArgs(List<String> args) {
        if (args.size() > MAX_ARGS) {
            return false;
        }
        for (String arg : args) {
            if (arg == null || arg.length() > MAX_ARG_LENGTH || containsIsoControl(arg)) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsIsoControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static String decode(String value) {
        if (value == null || value.length() > MAX_ENCODED_LENGTH) {
            throw new IllegalArgumentException("invalid base64");
        }
        byte[] bytes = Base64.getDecoder().decode(value);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("invalid utf-8");
        }
    }
}

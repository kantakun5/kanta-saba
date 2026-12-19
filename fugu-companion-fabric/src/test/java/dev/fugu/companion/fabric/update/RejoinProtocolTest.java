package dev.fugu.companion.fabric.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class RejoinProtocolTest {
    private static final String TOKEN = "DUMMY_TOKEN_SECRET_12345";

    private List<String> block(String[][] entries) {
        List<String> lines = new ArrayList<>();
        lines.add("REJOIN");
        for (String[] entry : entries) {
            lines.add(entry[0] + "=" + UpdateTestSupport.b64(entry[1]));
        }
        lines.add("END");
        return lines;
    }

    private String[][] validEntries() {
        return new String[][]{
                {"server", "play.example.com:25565"},
                {"serverName", "My Server"},
                {"javaExe", Path.of("C:\\Java\\bin\\javaw.exe").toString()},
                {"workingDir", Path.of("C:\\Minecraft").toString()},
                {"mainClass", "net.fabricmc.loader.impl.launch.knot.KnotClient"},
                {"classpath", "C:\\Minecraft\\game.jar;C:\\Minecraft\\mods\\x.jar"},
                {"jvmArg", "-Xmx2G"},
                {"jvmArg", "-Dfoo=bar"},
                {"gameArg", "--username"},
                {"gameArg", "Steve"},
                {"gameArg", "--accessToken"},
                {"gameArg", TOKEN},
        };
    }

    @Test
    void parsesValidBlockWithMultipleArgs() {
        Optional<RejoinProtocol.RejoinRequest> parsed = RejoinProtocol.parse(block(validEntries()));
        assertTrue(parsed.isPresent());
        RejoinProtocol.RejoinRequest req = parsed.get();
        assertEquals("play.example.com:25565", req.server());
        assertEquals("My Server", req.serverName());
        assertEquals(List.of("-Xmx2G", "-Dfoo=bar"), req.jvmArgs());
        assertEquals(List.of("--username", "Steve", "--accessToken", TOKEN), req.gameArgs());
    }

    @Test
    void serverNameFallsBackToServerWhenOmitted() {
        List<String> lines = new ArrayList<>(block(validEntries()));
        lines.removeIf(l -> l.startsWith("serverName="));
        Optional<RejoinProtocol.RejoinRequest> parsed = RejoinProtocol.parse(lines);
        assertTrue(parsed.isPresent());
        assertEquals("play.example.com:25565", parsed.get().serverName());
    }

    @Test
    void readsBlockFromStreamUntilEnd() throws Exception {
        String text = String.join("\n", block(validEntries())) + "\nTRAILING=ignored\n";
        RejoinProtocol.ReadResult result =
                RejoinProtocol.readBlock(new BufferedReader(new StringReader(text)));
        assertEquals(RejoinProtocol.ReadStatus.VALID, result.status());
        assertTrue(result.isValid());
        assertTrue(result.request().isPresent());
        assertEquals("play.example.com:25565", result.request().get().server());
        assertEquals(Optional.of("play.example.com:25565"), result.fallbackServer());
    }

    @Test
    void distinguishesAbsentValidAndInvalid() throws Exception {
        // REJOIN が来ない場合は absent
        RejoinProtocol.ReadResult absent =
                RejoinProtocol.readBlock(new BufferedReader(new StringReader("")));
        assertEquals(RejoinProtocol.ReadStatus.ABSENT, absent.status());
        assertTrue(absent.isAbsent());
        assertTrue(absent.request().isEmpty());

        RejoinProtocol.ReadResult junkOnly =
                RejoinProtocol.readBlock(new BufferedReader(new StringReader("hello\nworld\n")));
        assertTrue(junkOnly.isAbsent());

        // REJOIN は来たが END 欠落（不完全）は invalid
        String incomplete = "REJOIN\nserver=" + UpdateTestSupport.b64("play.example.com:25565") + "\n";
        RejoinProtocol.ReadResult incompleteResult =
                RejoinProtocol.readBlock(new BufferedReader(new StringReader(incomplete)));
        assertEquals(RejoinProtocol.ReadStatus.INVALID, incompleteResult.status());
        assertTrue(incompleteResult.isInvalid());
        assertTrue(incompleteResult.request().isEmpty());
        assertEquals(Optional.of("play.example.com:25565"), incompleteResult.fallbackServer());
    }

    @Test
    void invalidBlockKeepsOnlyValidServerHint() throws Exception {
        // server 以外が不正（mainClass）の場合は server/serverName ヒントが残る
        String badMainClass = String.join("\n", block(replace(validEntries(), "mainClass", "bad class!")));
        RejoinProtocol.ReadResult result =
                RejoinProtocol.readBlock(new BufferedReader(new StringReader(badMainClass)));
        assertTrue(result.isInvalid());
        assertEquals(Optional.of("play.example.com:25565"), result.fallbackServer());
        assertEquals(Optional.of("My Server"), result.fallbackServerName());

        // server 自体が不正な場合はヒントなし（autojoin は省略される）
        String badServer = String.join("\n", block(replace(validEntries(), "server", "bad host/x")));
        RejoinProtocol.ReadResult badServerResult =
                RejoinProtocol.readBlock(new BufferedReader(new StringReader(badServer)));
        assertTrue(badServerResult.isInvalid());
        assertTrue(badServerResult.fallbackServer().isEmpty());
        assertTrue(badServerResult.fallbackServerName().isEmpty());

        // server の Base64 が不正な場合もヒントなしで invalid
        List<String> badBase64 = new ArrayList<>(block(validEntries()));
        badBase64.set(1, "server=!!!not-base64!!!");
        RejoinProtocol.ReadResult badBase64Result = RejoinProtocol.readBlock(
                new BufferedReader(new StringReader(String.join("\n", badBase64))));
        assertTrue(badBase64Result.isInvalid());
        assertTrue(badBase64Result.fallbackServer().isEmpty());
    }

    @Test
    void rejectsInvalidServerValues() {
        assertTrue(RejoinProtocol.parse(block(replace(validEntries(), "server", "bad host/x"))).isEmpty());
        assertTrue(RejoinProtocol.parse(block(replace(validEntries(), "server", "bad\nhost"))).isEmpty());
        assertTrue(RejoinProtocol.parse(block(replace(validEntries(), "server", "a".repeat(256)))).isEmpty());
        assertTrue(RejoinProtocol.parse(block(replace(validEntries(), "server", ""))).isEmpty());
    }

    @Test
    void rejectsRelativePathsAndBadMainClass() {
        assertTrue(RejoinProtocol.parse(block(replace(validEntries(), "javaExe", "java.exe"))).isEmpty());
        assertTrue(RejoinProtocol.parse(block(replace(validEntries(), "workingDir", "relative/dir"))).isEmpty());
        assertTrue(RejoinProtocol.parse(block(replace(validEntries(), "mainClass", "bad class!"))).isEmpty());
    }

    @Test
    void rejectsNulInGameArg() {
        String[][] entries = validEntries();
        entries[entries.length - 1] = new String[]{"gameArg", "tok\u0000en"};
        assertTrue(RejoinProtocol.parse(block(entries)).isEmpty());
    }

    @Test
    void rejectsBadBase64WithoutThrowing() {
        List<String> lines = new ArrayList<>(block(validEntries()));
        lines.set(1, "server=!!!not-base64!!!");
        assertTrue(RejoinProtocol.parse(lines).isEmpty());
    }

    @Test
    void rejectsMissingEnd() {
        List<String> lines = new ArrayList<>(block(validEntries()));
        lines.remove("END");
        assertTrue(RejoinProtocol.parse(lines).isEmpty());
    }

    @Test
    void rejectsTooManyJvmArgs() {
        List<String> lines = new ArrayList<>();
        lines.add("REJOIN");
        for (String[] e : validEntries()) {
            if (!e[0].equals("jvmArg")) {
                lines.add(e[0] + "=" + UpdateTestSupport.b64(e[1]));
            }
        }
        for (int i = 0; i <= RejoinProtocol.MAX_ARGS; i++) {
            lines.add("jvmArg=" + UpdateTestSupport.b64("-Dk" + i + "=v"));
        }
        lines.add("END");
        assertTrue(RejoinProtocol.parse(lines).isEmpty());
    }

    @Test
    void rejectsIsoControlsInClasspathAndArgs() {
        assertTrue(RejoinProtocol.parse(block(replace(validEntries(), "classpath", "cp.jar\u0001evil"))).isEmpty());
        assertTrue(RejoinProtocol.parse(block(replace(validEntries(), "classpath", "cp.jar\tevil"))).isEmpty());
        String[][] entries = validEntries();
        entries[6] = new String[]{"jvmArg", "-Dfoo=ba\u007fr"};
        assertTrue(RejoinProtocol.parse(block(entries)).isEmpty());
        String[][] entries2 = validEntries();
        entries2[entries2.length - 1] = new String[]{"gameArg", "tok\ten"};
        assertTrue(RejoinProtocol.parse(block(entries2)).isEmpty());
    }

    @Test
    void toStringRedactsSecrets() {
        RejoinProtocol.RejoinRequest req = RejoinProtocol.parse(block(validEntries())).orElseThrow();
        String text = req.toString();
        assertTrue(text.contains(req.server()));
        assertTrue(text.contains(req.mainClass()));
        org.junit.jupiter.api.Assertions.assertFalse(text.contains(TOKEN));
        org.junit.jupiter.api.Assertions.assertFalse(text.contains(req.classpath()));
        org.junit.jupiter.api.Assertions.assertFalse(text.contains(req.javaExe()));
        org.junit.jupiter.api.Assertions.assertFalse(text.contains(req.workingDir()));
        org.junit.jupiter.api.Assertions.assertFalse(text.contains("Steve"));
    }

    @Test
    void rejectsOversizedLineAndExcessiveLineCountEarly() throws Exception {
        List<String> hugeLine = new ArrayList<>(block(validEntries()));
        hugeLine.set(6, "jvmArg=" + "A".repeat(RejoinProtocol.MAX_ARG_LENGTH * 3));
        assertTrue(RejoinProtocol.parse(hugeLine).isEmpty());

        StringBuilder many = new StringBuilder("REJOIN\n");
        for (int i = 0; i < 2000; i++) {
            many.append("unknown=QQ==\n");
        }
        many.append("END\n");
        assertTrue(RejoinProtocol.readBlock(new BufferedReader(new StringReader(many.toString()))).isInvalid());
    }

    @Test
    void rejectsMissingRequiredFields() {
        List<String> lines = new ArrayList<>(block(validEntries()));
        lines.removeIf(l -> l.startsWith("classpath="));
        assertTrue(RejoinProtocol.parse(lines).isEmpty());
    }

    private static String[][] replace(String[][] entries, String key, String value) {
        String[][] copy = new String[entries.length][];
        for (int i = 0; i < entries.length; i++) {
            copy[i] = entries[i][0].equals(key) ? new String[]{key, value} : entries[i];
        }
        return copy;
    }
}

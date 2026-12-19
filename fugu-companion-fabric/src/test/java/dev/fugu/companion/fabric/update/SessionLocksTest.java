package dev.fugu.companion.fabric.update;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionLocksTest {
    @TempDir
    Path temp;

    private Path updateDir() {
        return temp.resolve("updates/v2");
    }

    private Path gameDir() {
        return temp.resolve("minecraft");
    }

    private void writeLock(long pid, String gameDirValue) throws IOException {
        Path sessions = temp.resolve("updates/sessions");
        Files.createDirectories(sessions);
        UpdateTestSupport.writeProperties(sessions.resolve(pid + ".lock"),
                UpdateTestSupport.properties("pid", Long.toString(pid), "gameDir", gameDirValue));
    }

    @Test
    void defersWhenOtherLiveSessionUsesSameGameDir() throws IOException {
        writeLock(4242L, gameDir().toString().toUpperCase());
        boolean result = SessionLocks.hasOtherLiveSession(
                updateDir(), 1111L, gameDir(), pid -> pid == 4242L);
        assertTrue(result);
    }

    @Test
    void ignoresLiveSessionForDifferentGameDir() throws IOException {
        writeLock(4242L, temp.resolve("other-minecraft").toString());
        boolean result = SessionLocks.hasOtherLiveSession(
                updateDir(), 1111L, gameDir(), pid -> true);
        assertFalse(result);
    }

    @Test
    void ignoresDeadPidLock() throws IOException {
        writeLock(4242L, gameDir().toString());
        boolean result = SessionLocks.hasOtherLiveSession(
                updateDir(), 1111L, gameDir(), pid -> false);
        assertFalse(result);
        assertFalse(Files.exists(temp.resolve("updates/sessions/4242.lock")));
    }

    @Test
    void ignoresOwnParentPid() throws IOException {
        writeLock(1111L, gameDir().toString());
        boolean result = SessionLocks.hasOtherLiveSession(
                updateDir(), 1111L, gameDir(), pid -> true);
        assertFalse(result);
    }

    @Test
    void returnsFalseWhenSessionsDirMissing() {
        assertFalse(SessionLocks.hasOtherLiveSession(updateDir(), 1L, gameDir(), pid -> true));
    }

    @Test
    void failsClosedWhenSessionsPathIsNotDirectory() throws IOException {
        Files.createDirectories(temp.resolve("updates"));
        Files.writeString(temp.resolve("updates/sessions"), "not a directory");
        assertTrue(SessionLocks.hasOtherLiveSession(updateDir(), 1L, gameDir(), pid -> false));
    }

    @Test
    void failsClosedOnCorruptLockPid() throws IOException {
        Path sessions = temp.resolve("updates/sessions");
        Files.createDirectories(sessions);
        UpdateTestSupport.writeProperties(sessions.resolve("broken.lock"),
                UpdateTestSupport.properties("pid", "not-a-number", "gameDir", gameDir().toString()));
        assertTrue(SessionLocks.hasOtherLiveSession(updateDir(), 1L, gameDir(), pid -> false));
        assertTrue(Files.exists(sessions.resolve("broken.lock")), "corrupt lock must not be deleted");
    }

    @Test
    void failsClosedOnLockWithoutPidOrGameDir() throws IOException {
        Path sessions = temp.resolve("updates/sessions");
        Files.createDirectories(sessions);
        UpdateTestSupport.writeProperties(sessions.resolve("4242.lock"),
                UpdateTestSupport.properties("gameDir", gameDir().toString()));
        assertTrue(SessionLocks.hasOtherLiveSession(updateDir(), 1L, gameDir(), pid -> false));

        Files.delete(sessions.resolve("4242.lock"));
        UpdateTestSupport.writeProperties(sessions.resolve("4242.lock"),
                UpdateTestSupport.properties("pid", "4242"));
        assertTrue(SessionLocks.hasOtherLiveSession(updateDir(), 1L, gameDir(), pid -> false));
    }

    @Test
    void failsClosedWhenAliveCheckerThrows() throws IOException {
        writeLock(4242L, gameDir().toString());
        assertTrue(SessionLocks.hasOtherLiveSession(updateDir(), 1L, gameDir(), pid -> {
            throw new IllegalStateException("probe failed");
        }));
        assertTrue(Files.exists(temp.resolve("updates/sessions/4242.lock")),
                "lock with unknown aliveness must not be deleted");
    }

    @Test
    void failsClosedOnNonRegularLockEntry() throws IOException {
        Path sessions = temp.resolve("updates/sessions");
        Files.createDirectories(sessions.resolve("dir.lock"));
        assertTrue(SessionLocks.hasOtherLiveSession(updateDir(), 1L, gameDir(), pid -> false));
    }
}

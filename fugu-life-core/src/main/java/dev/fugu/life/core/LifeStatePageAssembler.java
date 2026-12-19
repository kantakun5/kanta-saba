package dev.fugu.life.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * FLF1 STATE_PAGE receiver (spec 3.6.3 item 2): sentinel -1L lower bounds,
 * unknown-world closure, session-switch forced unknown world, single latest
 * assembly buffer, 5,000 ms TTL and 262,144 raw-byte assembly cap.
 */
public final class LifeStatePageAssembler {
    public static final long ASSEMBLY_TTL_MS = 5_000L;
    public static final int MAX_ASSEMBLING_RAW_BYTES = 262_144;

    public enum SyncState {
        AWAITING_FULL_STATE,
        SYNCED,
        RESYNC_REQUIRED
    }

    private long currentSessionGen = 0L;
    private long currentWorldTransitionGen = 0L;
    private UUID activeWorldId = null;
    private long appliedStateVersion = -1L;
    private long assemblingStateVersion = -1L;
    private long observedLatestStateVersion = -1L;
    private long resyncMinStateVersion = -1L;
    private SyncState syncState = SyncState.AWAITING_FULL_STATE;
    private int assemblingRawBytes = 0;
    private long assemblingStartMonoMs = -1L;
    private int assemblingPageCount = 0;

    private final Map<Integer, byte[]> assemblingPagesRaw = new LinkedHashMap<>();
    private final Map<Integer, LifeWireCodec.StatePage> assemblingPages = new LinkedHashMap<>();
    private List<LifeWireCodec.SectionEntry> appliedSections = List.of();

    public void onWorldChanged(long targetSessionGen, UUID newWorldId, long newWorldTransitionGen) {
        if (targetSessionGen < currentSessionGen) {
            return;
        }
        if (targetSessionGen > currentSessionGen) {
            currentSessionGen = targetSessionGen;
            currentWorldTransitionGen = newWorldTransitionGen;
            activeWorldId = newWorldId;
            appliedStateVersion = -1L;
            assemblingStateVersion = -1L;
            observedLatestStateVersion = -1L;
            resyncMinStateVersion = -1L;
            assemblingRawBytes = 0;
            assemblingStartMonoMs = -1L;
            assemblingPageCount = 0;
            syncState = SyncState.AWAITING_FULL_STATE;
            clearAssemblingBuffer();
            appliedSections = List.of();
            return;
        }
        boolean accepted = newWorldTransitionGen > currentWorldTransitionGen
                || (newWorldTransitionGen == currentWorldTransitionGen && activeWorldId == null);
        if (!accepted) {
            return;
        }
        currentWorldTransitionGen = newWorldTransitionGen;
        activeWorldId = newWorldId;
        appliedStateVersion = -1L;
        assemblingStateVersion = -1L;
        assemblingRawBytes = 0;
        assemblingStartMonoMs = -1L;
        assemblingPageCount = 0;
        clearAssemblingBuffer();
        appliedSections = List.of();
        if (observedLatestStateVersion >= 0L || resyncMinStateVersion >= 0L) {
            resyncMinStateVersion = Math.max(resyncMinStateVersion, observedLatestStateVersion);
            syncState = SyncState.RESYNC_REQUIRED;
        } else {
            syncState = SyncState.AWAITING_FULL_STATE;
        }
    }

    /** Feeds one decoded page; returns true only when the full set is adopted. */
    public boolean onStatePage(LifeWireCodec.StatePage message, long nowMonoMs) {
        byte[] raw = LifeWireCodec.encode(message);
        return processStatePage(message, raw, nowMonoMs);
    }

    /** Feeds one raw frame; decoding failures leave this state unchanged. */
    public boolean onStatePage(byte[] rawFrame, long nowMonoMs) {
        LifeWireCodec.WireMessage decoded = LifeWireCodec.decode(rawFrame);
        if (!(decoded instanceof LifeWireCodec.StatePage message)) {
            return false;
        }
        return processStatePage(message, Arrays.copyOf(rawFrame, rawFrame.length), nowMonoMs);
    }

    private boolean processStatePage(LifeWireCodec.StatePage message, byte[] raw, long nowMonoMs) {
        Objects.requireNonNull(message, "message");
        if (message.sessionGen() < currentSessionGen) {
            return false;
        }
        if (message.sessionGen() > currentSessionGen) {
            // SESSION switch: old world UUID is forcibly made unknown; the leading
            // frame only raises lower bounds and is never assembled.
            currentSessionGen = message.sessionGen();
            currentWorldTransitionGen = message.worldTransitionGen();
            activeWorldId = null;
            appliedStateVersion = -1L;
            assemblingStateVersion = -1L;
            observedLatestStateVersion = message.stateVersion();
            resyncMinStateVersion = message.stateVersion();
            assemblingRawBytes = 0;
            assemblingStartMonoMs = -1L;
            assemblingPageCount = 0;
            syncState = SyncState.RESYNC_REQUIRED;
            clearAssemblingBuffer();
            appliedSections = List.of();
            return false;
        }
        if (message.worldTransitionGen() < currentWorldTransitionGen) {
            return false;
        }
        if (message.worldTransitionGen() > currentWorldTransitionGen) {
            currentWorldTransitionGen = message.worldTransitionGen();
            activeWorldId = null;
            appliedStateVersion = -1L;
            assemblingStateVersion = -1L;
            assemblingRawBytes = 0;
            assemblingStartMonoMs = -1L;
            assemblingPageCount = 0;
            clearAssemblingBuffer();
            appliedSections = List.of();
            observedLatestStateVersion = Math.max(observedLatestStateVersion, message.stateVersion());
            resyncMinStateVersion = Math.max(resyncMinStateVersion, observedLatestStateVersion);
            syncState = SyncState.RESYNC_REQUIRED;
            return false;
        }
        if (activeWorldId == null) {
            observedLatestStateVersion = Math.max(observedLatestStateVersion, message.stateVersion());
            resyncMinStateVersion = Math.max(resyncMinStateVersion, observedLatestStateVersion);
            syncState = SyncState.RESYNC_REQUIRED;
            return false;
        }

        long effectiveMin = Math.max(appliedStateVersion,
                Math.max(resyncMinStateVersion, observedLatestStateVersion));
        boolean continuation = assemblingStateVersion >= 0L
                && message.stateVersion() == assemblingStateVersion;
        if (!continuation) {
            if (syncState == SyncState.SYNCED) {
                if (message.stateVersion() <= appliedStateVersion
                        || message.stateVersion() < effectiveMin
                        || message.stateVersion() < assemblingStateVersion) {
                    return false;
                }
                observedLatestStateVersion = Math.max(observedLatestStateVersion, message.stateVersion());
                startAssembly(message, nowMonoMs);
            } else {
                if (message.stateVersion() < effectiveMin
                        || message.stateVersion() < assemblingStateVersion) {
                    return false;
                }
                observedLatestStateVersion = Math.max(observedLatestStateVersion, message.stateVersion());
                startAssembly(message, nowMonoMs);
            }
        }
        return addPage(message, raw, nowMonoMs);
    }

    private void startAssembly(LifeWireCodec.StatePage message, long nowMonoMs) {
        clearAssemblingBuffer();
        assemblingStateVersion = message.stateVersion();
        assemblingPageCount = message.pageCount();
        assemblingRawBytes = 0;
        assemblingStartMonoMs = nowMonoMs;
    }

    private boolean addPage(LifeWireCodec.StatePage message, byte[] raw, long nowMonoMs) {
        if (assemblingStartMonoMs >= 0L && nowMonoMs - assemblingStartMonoMs > ASSEMBLY_TTL_MS) {
            failAssembly();
            return false;
        }
        if (message.pageCount() != assemblingPageCount) {
            failAssembly();
            return false;
        }
        byte[] existing = assemblingPagesRaw.get(message.pageIndex());
        if (existing != null) {
            if (Arrays.equals(existing, raw)) {
                return false;
            }
            failAssembly();
            return false;
        }
        if ((long) assemblingRawBytes + (long) raw.length > (long) MAX_ASSEMBLING_RAW_BYTES) {
            failAssembly();
            return false;
        }
        assemblingPagesRaw.put(message.pageIndex(), Arrays.copyOf(raw, raw.length));
        assemblingPages.put(message.pageIndex(), message);
        assemblingRawBytes += raw.length;
        if (assemblingPages.size() < assemblingPageCount) {
            return false;
        }
        List<LifeWireCodec.SectionEntry> allEntries = new ArrayList<>();
        for (int index = 0; index < assemblingPageCount; index++) {
            LifeWireCodec.StatePage page = assemblingPages.get(index);
            if (page == null) {
                failAssembly();
                return false;
            }
            allEntries.addAll(page.entries());
        }
        long guardMin = Math.max(appliedStateVersion,
                Math.max(resyncMinStateVersion, observedLatestStateVersion));
        if (!validateAggregate(allEntries) || message.stateVersion() < guardMin) {
            failAssembly();
            return false;
        }
        appliedStateVersion = message.stateVersion();
        observedLatestStateVersion = Math.max(observedLatestStateVersion, message.stateVersion());
        appliedSections = List.copyOf(allEntries);
        assemblingStateVersion = -1L;
        resyncMinStateVersion = -1L;
        assemblingRawBytes = 0;
        assemblingStartMonoMs = -1L;
        assemblingPageCount = 0;
        syncState = SyncState.SYNCED;
        clearAssemblingBuffer();
        return true;
    }

    private void failAssembly() {
        observedLatestStateVersion = Math.max(observedLatestStateVersion,
                Math.max(appliedStateVersion, assemblingStateVersion));
        resyncMinStateVersion = Math.max(resyncMinStateVersion, observedLatestStateVersion);
        assemblingStateVersion = -1L;
        assemblingRawBytes = 0;
        assemblingStartMonoMs = -1L;
        assemblingPageCount = 0;
        syncState = SyncState.RESYNC_REQUIRED;
        clearAssemblingBuffer();
    }

    /** Tick-driven TTL check with the same failure transition as page assembly. */
    public boolean checkTimeout(long nowMonoMs) {
        if (assemblingStateVersion >= 0L && assemblingStartMonoMs >= 0L
                && nowMonoMs - assemblingStartMonoMs > ASSEMBLY_TTL_MS) {
            failAssembly();
            return true;
        }
        return false;
    }

    static boolean validateAggregate(List<LifeWireCodec.SectionEntry> entries) {
        int profileCount = 0;
        int settingsCount = 0;
        int bonusCount = 0;
        int masteryCount = 0;
        int trialCount = 0;
        int codexCount = 0;
        LifeWireCodec.ProfileHeader profile = null;
        Set<Integer> jobIds = new HashSet<>();
        Set<Integer> mainJobIds = new HashSet<>();
        Set<Integer> questSlots = new HashSet<>();
        Set<Long> milestoneKeys = new HashSet<>();
        int milestoneTotal = 0;
        Boolean headerDailyRerollUsed = null;
        Integer headerRerolledSlot = null;
        String questDayKey = null;
        Integer questDefVersion = null;
        for (LifeWireCodec.SectionEntry entry : entries) {
            switch (entry.sectionKind()) {
                case 1 -> {
                    profileCount++;
                    profile = (LifeWireCodec.ProfileHeader) entry.payload();
                    mainJobIds.addAll(profile.mainJobIds());
                }
                case 2 -> {
                    for (LifeWireCodec.JobProgressRow row : ((LifeWireCodec.JobProgressList) entry.payload()).rows()) {
                        if (!jobIds.add(row.jobId())) {
                            return false;
                        }
                    }
                }
                case 3 -> {
                    LifeWireCodec.QuestList list = (LifeWireCodec.QuestList) entry.payload();
                    if (headerDailyRerollUsed == null) {
                        headerDailyRerollUsed = list.dailyRerollUsed();
                        headerRerolledSlot = list.rerolledSlot();
                    } else if (headerDailyRerollUsed != list.dailyRerollUsed()
                            || !headerRerolledSlot.equals(list.rerolledSlot())) {
                        return false;
                    }
                    for (LifeWireCodec.QuestRow row : list.rows()) {
                        if (!questSlots.add(row.slot())) {
                            return false;
                        }
                        if (questDayKey == null) {
                            questDayKey = row.dayKey();
                            questDefVersion = row.questDefVersion();
                        } else if (!questDayKey.equals(row.dayKey())
                                || !questDefVersion.equals(row.questDefVersion())) {
                            return false;
                        }
                    }
                }
                case 4 -> bonusCount++;
                case 5 -> {
                    for (LifeWireCodec.MilestoneRow row : ((LifeWireCodec.MilestoneList) entry.payload()).rows()) {
                        milestoneTotal++;
                        long key = ((long) row.jobId() << 32) | (row.milestoneLevel() & 0xFFFF_FFFFL);
                        if (!milestoneKeys.add(key)) {
                            return false;
                        }
                    }
                }
                case 6 -> settingsCount++;
                case 7 -> masteryCount++;
                case 8 -> trialCount++;
                case 9 -> codexCount++;
                default -> {
                    return false;
                }
            }
        }
        if (profileCount != 1 || settingsCount != 1 || bonusCount > 1) {
            return false;
        }
        // B-283 sections 7/8/9: at most one each, omission falls back to legacy display.
        if (masteryCount > 1 || trialCount > 1 || codexCount > 1) {
            return false;
        }
        if (jobIds.size() != 7) {
            return false;
        }
        for (int job = 0; job <= 6; job++) {
            if (!jobIds.contains(job)) {
                return false;
            }
        }
        if (questSlots.size() != 3 || questDayKey == null || profile == null) {
            return false;
        }
        for (int slot = 0; slot <= 2; slot++) {
            if (!questSlots.contains(slot)) {
                return false;
            }
        }
        if (!questDayKey.equals(profile.dayKey())) {
            return false;
        }
        if (milestoneTotal > 42) {
            return false;
        }
        Set<Integer> isMainJobs = new HashSet<>();
        for (LifeWireCodec.SectionEntry entry : entries) {
            if (entry.sectionKind() == 2) {
                for (LifeWireCodec.JobProgressRow row : ((LifeWireCodec.JobProgressList) entry.payload()).rows()) {
                    if (row.isMain()) {
                        isMainJobs.add(row.jobId());
                    }
                }
            }
        }
        return isMainJobs.equals(mainJobIds);
    }

    /**
     * ACTION_RESULT generation handling. Returns true when the result is handed
     * to the upper layer under the current (session, world) generation.
     */
    public boolean onActionResult(LifeWireCodec.ActionResult message) {
        Objects.requireNonNull(message, "message");
        if (message.sessionGen() < currentSessionGen) {
            return false;
        }
        if (message.sessionGen() > currentSessionGen) {
            currentSessionGen = message.sessionGen();
            currentWorldTransitionGen = message.worldTransitionGen();
            activeWorldId = null;
            appliedStateVersion = -1L;
            assemblingStateVersion = -1L;
            observedLatestStateVersion = message.latestVersion();
            resyncMinStateVersion = message.latestVersion();
            assemblingRawBytes = 0;
            assemblingStartMonoMs = -1L;
            assemblingPageCount = 0;
            syncState = SyncState.RESYNC_REQUIRED;
            clearAssemblingBuffer();
            appliedSections = List.of();
            return true;
        }
        if (message.worldTransitionGen() < currentWorldTransitionGen) {
            return false;
        }
        if (message.worldTransitionGen() > currentWorldTransitionGen) {
            currentWorldTransitionGen = message.worldTransitionGen();
            activeWorldId = null;
            appliedStateVersion = -1L;
            assemblingStateVersion = -1L;
            assemblingRawBytes = 0;
            assemblingStartMonoMs = -1L;
            assemblingPageCount = 0;
            clearAssemblingBuffer();
            appliedSections = List.of();
            observedLatestStateVersion = Math.max(observedLatestStateVersion, message.latestVersion());
            resyncMinStateVersion = Math.max(resyncMinStateVersion, observedLatestStateVersion);
            syncState = SyncState.RESYNC_REQUIRED;
            return false;
        }
        if (activeWorldId == null) {
            observedLatestStateVersion = Math.max(observedLatestStateVersion, message.latestVersion());
            resyncMinStateVersion = Math.max(resyncMinStateVersion, observedLatestStateVersion);
            syncState = SyncState.RESYNC_REQUIRED;
            return false;
        }
        observedLatestStateVersion = Math.max(observedLatestStateVersion, message.latestVersion());
        if (message.latestVersion() > appliedStateVersion) {
            resyncMinStateVersion = Math.max(resyncMinStateVersion, message.latestVersion());
            syncState = SyncState.RESYNC_REQUIRED;
            if (assemblingStateVersion < message.latestVersion()) {
                assemblingStateVersion = -1L;
                assemblingRawBytes = 0;
                assemblingStartMonoMs = -1L;
                assemblingPageCount = 0;
                clearAssemblingBuffer();
            }
        }
        return true;
    }

    /** Consent frames never change page assembly; session/world gates still apply. */
    public boolean onConsentPrompt(LifeWireCodec.ConsentPrompt message) {
        Objects.requireNonNull(message, "message");
        return consentGate(message.sessionGen(), message.worldTransitionGen());
    }

    public boolean onConsentStatus(LifeWireCodec.ConsentStatus message) {
        Objects.requireNonNull(message, "message");
        return consentGate(message.sessionGen(), message.worldTransitionGen());
    }

    private boolean consentGate(long sessionGen, long worldTransitionGen) {
        if (sessionGen < currentSessionGen) {
            return false;
        }
        if (sessionGen > currentSessionGen) {
            currentSessionGen = sessionGen;
            currentWorldTransitionGen = worldTransitionGen;
            activeWorldId = null;
            appliedStateVersion = -1L;
            assemblingStateVersion = -1L;
            observedLatestStateVersion = -1L;
            resyncMinStateVersion = -1L;
            assemblingRawBytes = 0;
            assemblingStartMonoMs = -1L;
            assemblingPageCount = 0;
            syncState = SyncState.RESYNC_REQUIRED;
            clearAssemblingBuffer();
            appliedSections = List.of();
            return true;
        }
        if (worldTransitionGen < currentWorldTransitionGen) {
            return false;
        }
        if (worldTransitionGen > currentWorldTransitionGen) {
            currentWorldTransitionGen = worldTransitionGen;
            activeWorldId = null;
            appliedStateVersion = -1L;
            assemblingStateVersion = -1L;
            assemblingRawBytes = 0;
            assemblingStartMonoMs = -1L;
            assemblingPageCount = 0;
            clearAssemblingBuffer();
            appliedSections = List.of();
            resyncMinStateVersion = Math.max(resyncMinStateVersion, observedLatestStateVersion);
            syncState = SyncState.RESYNC_REQUIRED;
            return true;
        }
        return true;
    }

    private void clearAssemblingBuffer() {
        assemblingPagesRaw.clear();
        assemblingPages.clear();
    }

    public boolean isDisplayOpen() {
        return currentSessionGen > 0L && activeWorldId != null && syncState == SyncState.SYNCED;
    }

    public boolean isInputOpen() {
        return isDisplayOpen();
    }

    public long currentSessionGen() { return currentSessionGen; }
    public long currentWorldTransitionGen() { return currentWorldTransitionGen; }
    public UUID activeWorldId() { return activeWorldId; }
    public long appliedStateVersion() { return appliedStateVersion; }
    public long assemblingStateVersion() { return assemblingStateVersion; }
    public long observedLatestStateVersion() { return observedLatestStateVersion; }
    public long resyncMinStateVersion() { return resyncMinStateVersion; }
    public SyncState syncState() { return syncState; }
    public int assemblingRawBytes() { return assemblingRawBytes; }
    public long assemblingStartMonoMs() { return assemblingStartMonoMs; }
    public List<LifeWireCodec.SectionEntry> appliedSections() { return appliedSections; }
}

package dev.fugu.blocks.harness;

import dev.fugu.contracts.blocks.BlockArchetypeCatalog;
import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockFace6;
import dev.fugu.contracts.blocks.BlockHardnessTier;
import dev.fugu.contracts.blocks.BlockOrderKind;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockStudioActionsV2;
import dev.fugu.contracts.blocks.BlockToolKind;
import dev.fugu.contracts.blocks.BlockWireMessagesV2;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * B-233b BASELINE-INIT-EMPTY Lane V wire probe: minimal real Minecraft 26.2
 * (protocol 776) protocol client over loopback TCP.
 *
 * <p>Performs offline Handshake -&gt; Login -&gt; CONFIGURATION (client
 * information, channel registration, FuguCore configuration hello
 * challenge/response, known-packs echo, keep-alive/ping/cookie handling)
 * -&gt; PLAY (channel registration, FBA1 {@code client_hello}, decode the
 * FBS1 {@code server_hello}). With {@code --seed-b2-draft-root} +
 * {@code --seed-b2-draft-id} it additionally drives the B2 stored-draft seed
 * sequence (create/generate/edit/quote) on the same connection and adds the
 * {@code seed*} report fields; the default report schema is unchanged.
 * Compression is assumed disabled
 * ({@code network-compression-threshold=-1}); a compression packet is an
 * error. Always writes the {@code b233b-baseline-wire-probe/v1} JSON report
 * (UTF-8, no BOM, temp + atomic rename), even on failure, and exits 0 only
 * when every required step succeeded. No secrets are handled or emitted.
 */
public final class BaselineWireProbe {

    private static final int PROTOCOL_VERSION = 776;
    private static final int MAX_PACKET_BYTES = 32 * 1024 * 1024;
    private static final int SOCKET_TIMEOUT_MS = 15_000;
    private static final long GLOBAL_DEADLINE_MS = 60_000L;
    /** Seed (B2) mode spans two gateway PNG polls plus bounded retries, so its global deadline is wider. */
    private static final long SEED_GLOBAL_DEADLINE_MS = 180_000L;
    private static final long SEED_POLL_TIMEOUT_MS = 30_000L;
    private static final long SEED_POLL_INTERVAL_MS = 250L;
    private static final long SEED_APPLY_SETTLE_MS = 1_500L;
    private static final long SEED_RETRY_DELAY_MS = 500L;
    private static final int SEED_MAX_ATTEMPTS = 20;
    private static final String SEED_DRAFT_ID_PATTERN = "[a-z0-9_-]{3,64}";
    private static final String SEED_MODE = "b2-stored-draft";
    /**
     * B2 seed draft physics: exact match of the catalog concrete/terracotta
     * archetypes ({@code SOLID, 0, conductive, PICKAXE, NORMAL, NORMAL, MOVABLE}).
     * The previous ANY/IMMOVABLE tuple exists in no archetype and made the
     * production generation apply reject as UNSUPPORTED.
     */
    private static final BlockPhysicsSpec SEED_PHYSICS = new BlockPhysicsSpec(
            BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
            BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
    /** Mock AI fixed top colour (11250678); only used for the catalog-match preflight below. */
    private static final int SEED_PREFLIGHT_RGB = 11250678;
    /** Strict draft asset basename: exactly 64 lowercase hex chars + {@code .png}. */
    private static final Pattern SEED_ASSET_SHA_PATTERN = Pattern.compile("[0-9a-f]{64}");
    private static final int HELLO_MAGIC = 0x46554755;
    private static final String FALLBACK_CONTRACT_ID = "cc-s0-s3-v1";

    private final String host;
    private final int port;
    private final String username;
    private final Path outPath;
    private final Path seedDraftRoot;
    private final String seedDraftId;

    private final List<Object> errors = new ArrayList<>();
    private boolean connected;
    private boolean loginFinished;
    private boolean configurationEntered;
    private final List<String> channelsRegistered = new ArrayList<>();
    private boolean helloChallengeReceived;
    private boolean helloSent;
    private String helloMode;
    private boolean configurationCompleted;
    private boolean playEntered;
    private boolean blocksClientHelloSent;
    private boolean blocksServerHelloReceived;
    private String blocksServerHelloAction;
    private final List<String> blocksNegotiatedCaps = new ArrayList<>();
    private Set<BlockCapability> blocksNegotiatedCapsSet = Set.of();
    private boolean disconnectReceived;
    private String disconnectReason;

    // ----- B2 seed state (only populated in seed mode) -----
    private boolean seedDraftCreated;
    private boolean seedGenerateAccepted;
    private boolean seedEditAccepted;
    private final TreeSet<String> seedAssetShaSet = new TreeSet<>();
    private boolean seedOrderQuoteReceived;
    private String seedQuoteId;
    private Long seedQuoteAmountMinor;
    private BlockWireMessagesV2.DraftStateMessage latestDraftState;

    private long challengeNonce;
    private int challengeProtocolMin = 1;
    private int challengeProtocolMax = 1;
    private String challengeContractId;

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private long deadlineNanos;

    private BaselineWireProbe(String host, int port, String username, Path outPath) {
        this(host, port, username, outPath, null, null);
    }

    private BaselineWireProbe(String host, int port, String username, Path outPath,
            Path seedDraftRoot, String seedDraftId) {
        this.host = host;
        this.port = port;
        this.username = username;
        this.outPath = outPath;
        this.seedDraftRoot = seedDraftRoot;
        this.seedDraftId = seedDraftId;
    }

    private boolean seedEnabled() {
        return seedDraftRoot != null && seedDraftId != null;
    }

    public static void main(String[] args) {
        Path outPath = extractOutPath(args);
        BaselineWireProbe probe = null;
        boolean completed = false;
        try {
            ParsedArgs parsed = parseArgs(args);
            probe = new BaselineWireProbe(parsed.host, parsed.port, parsed.username, parsed.out,
                    parsed.seedDraftRoot, parsed.seedDraftId);
            probe.run();
            completed = probe.isCompleted();
        } catch (Throwable ex) {
            if (probe == null && outPath != null) {
                String seedRoot = extractValue(args, "--seed-b2-draft-root");
                String seedId = extractValue(args, "--seed-b2-draft-id");
                boolean seedOk = seedRoot != null && !seedRoot.isBlank()
                        && seedId != null && seedId.matches(SEED_DRAFT_ID_PATTERN);
                probe = new BaselineWireProbe(
                        extractValue(args, "--host"), parsePortLenient(extractValue(args, "--port")),
                        firstNonBlank(extractValue(args, "--username"), "fugubot1"), outPath,
                        seedOk ? Path.of(seedRoot).toAbsolutePath().normalize() : null,
                        seedOk ? seedId : null);
            }
            if (probe != null) {
                probe.addError(ex.getClass().getSimpleName() + ": " + ex.getMessage());
                completed = probe.isCompleted();
            }
        } finally {
            if (probe != null) {
                probe.closeQuietly();
                try {
                    probe.writeReport(completed);
                } catch (Throwable writeEx) {
                    System.err.println("BaselineWireProbe: failed to write report: " + writeEx);
                    completed = false;
                }
            }
        }
        System.exit(completed ? 0 : 1);
    }

    private boolean isCompleted() {
        boolean base = loginFinished
                && configurationCompleted
                && playEntered
                && channelsRegistered.contains("fugu:hello_s2c")
                && helloChallengeReceived
                && helloSent
                && blocksClientHelloSent
                && blocksServerHelloReceived
                && !disconnectReceived
                && errors.isEmpty();
        if (!base) {
            return false;
        }
        if (!seedEnabled()) {
            return true;
        }
        // Distinct asset SHAs (sorted set) must cover the two seeded generations.
        return seedDraftCreated
                && seedGenerateAccepted
                && seedEditAccepted
                && seedAssetShaSet.size() >= 2
                && seedOrderQuoteReceived
                && !disconnectReceived
                && errors.isEmpty();
    }

    private void addError(String message) {
        errors.add(message);
    }

    private void run() throws Exception {
        long budgetMs = seedEnabled() ? SEED_GLOBAL_DEADLINE_MS : GLOBAL_DEADLINE_MS;
        deadlineNanos = System.nanoTime() + budgetMs * 1_000_000L;
        socket = new Socket();
        socket.setTcpNoDelay(true);
        socket.connect(new InetSocketAddress(host, port), SOCKET_TIMEOUT_MS);
        socket.setSoTimeout(SOCKET_TIMEOUT_MS);
        in = socket.getInputStream();
        out = socket.getOutputStream();
        connected = true;

        sendHandshakeAndLoginHello();
        if (!runLoginPhase()) {
            return;
        }
        if (!runConfigurationPhase()) {
            return;
        }
        runPlayPhase();
        if (seedEnabled() && blocksServerHelloReceived && !disconnectReceived) {
            runSeedSequence();
        }
    }

    private void sendHandshakeAndLoginHello() throws IOException {
        PacketBuilder handshake = new PacketBuilder();
        handshake.writeVarInt(PROTOCOL_VERSION);
        handshake.writeUtf(host);
        handshake.writeUnsignedShort(port);
        handshake.writeVarInt(2);
        sendPacket(0, handshake.toBytes());

        UUID offlineUuid = UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
        PacketBuilder hello = new PacketBuilder();
        hello.writeUtf(username);
        hello.writeUuid(offlineUuid);
        sendPacket(0, hello.toBytes());
    }

    /** @return true when login_finished was received and CONFIG was entered. */
    private boolean runLoginPhase() throws IOException {
        while (true) {
            Packet packet = readPacketOrError("login");
            if (packet == null) {
                return false;
            }
            Reader reader = new Reader(packet.body);
            switch (packet.id) {
                case 0 -> {
                    String reason = truncate(reader.readUtfOrEmpty());
                    disconnectReceived = true;
                    disconnectReason = reason;
                    addError("login disconnect: " + reason);
                    return false;
                }
                case 1 -> {
                    addError("unexpected login hello (online-mode) packet in offline login");
                    return false;
                }
                case 2 -> {
                    // login_finished: body consumed/ignored.
                    loginFinished = true;
                    sendPacket(3, new byte[0]);
                    configurationEntered = true;
                    sendClientInformation();
                    sendConfigRegister();
                    return true;
                }
                case 3 -> {
                    addError("unexpected compression packet (threshold must be -1)");
                    return false;
                }
                case 4 -> {
                    // custom_query: ignore body.
                }
                case 5 -> {
                    String key = reader.readUtfOrEmpty();
                    PacketBuilder response = new PacketBuilder();
                    response.writeUtf(key);
                    response.writeBoolean(false);
                    sendPacket(4, response.toBytes());
                }
                default -> {
                    // Unknown login packets are skipped by framing.
                }
            }
        }
    }

    private void sendClientInformation() throws IOException {
        PacketBuilder info = new PacketBuilder();
        info.writeUtf("en_us");
        info.writeByte(2);
        info.writeVarInt(0);
        info.writeBoolean(true);
        info.writeByte(0);
        info.writeVarInt(1);
        info.writeBoolean(false);
        info.writeBoolean(false);
        info.writeVarInt(0);
        sendPacket(0, info.toBytes());
    }

    private void sendConfigRegister() throws IOException {
        String[] channels = {
                "fugu:hello_s2c",
                "fugu:block_studio_s2c",
                "fugu:block_meta_s2c",
                "fugu:block_chunk_s2c",
                "fugu:block_delta_s2c"
        };
        StringBuilder joined = new StringBuilder();
        for (String channel : channels) {
            joined.append(channel).append('\0');
        }
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("minecraft:register");
        payload.writeRaw(joined.toString().getBytes(StandardCharsets.UTF_8));
        sendPacket(2, payload.toBytes());
        for (String channel : channels) {
            if (!channelsRegistered.contains(channel)) {
                channelsRegistered.add(channel);
            }
        }
    }

    /** @return true when finish_configuration was received and finish ack sent. */
    private boolean runConfigurationPhase() throws IOException {
        while (true) {
            Packet packet = readPacketOrError("configuration");
            if (packet == null) {
                return false;
            }
            Reader reader = new Reader(packet.body);
            switch (packet.id) {
                case 0 -> {
                    String key = reader.readUtfOrEmpty();
                    PacketBuilder response = new PacketBuilder();
                    response.writeUtf(key);
                    response.writeBoolean(false);
                    sendPacket(1, response.toBytes());
                }
                case 1 -> handleConfigCustomPayload(reader);
                case 2 -> {
                    String reason = truncate(reader.readUtfOrEmpty());
                    disconnectReceived = true;
                    disconnectReason = reason;
                    addError("configuration disconnect: " + reason);
                    return false;
                }
                case 3 -> {
                    configurationCompleted = true;
                    sendPacket(3, new byte[0]);
                    sendPlayRegister();
                    return true;
                }
                case 4 -> {
                    long value = reader.readLong();
                    PacketBuilder reply = new PacketBuilder();
                    reply.writeLong(value);
                    sendPacket(4, reply.toBytes());
                }
                case 5 -> {
                    int value = reader.readInt();
                    PacketBuilder reply = new PacketBuilder();
                    reply.writeInt(value);
                    sendPacket(5, reply.toBytes());
                }
                case 11 -> addError("unexpected transfer packet in configuration phase");
                case 14 -> sendPacket(7, packet.body);
                case 19 -> {
                    try {
                        sendPacket(9, new byte[0]);
                    } catch (IOException ignored) {
                        // Best effort only; code-of-conduct is absent in practice.
                    }
                }
                default -> {
                    // reset_chat, registry_data, resource-pack pop/push,
                    // store_cookie, enabled-features, tags, 15-18: ignore body.
                }
            }
        }
    }

    private void handleConfigCustomPayload(Reader reader) throws IOException {
        String channel = reader.readUtfOrEmpty();
        byte[] raw = reader.remainingBytes();
        if (!"fugu:hello_s2c".equals(channel)) {
            return;
        }
        try {
            decodeHelloS2c(raw);
            helloChallengeReceived = true;
            sendHelloC2s(raw);
        } catch (Exception ex) {
            addError("failed to process fugu:hello_s2c challenge: "
                    + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    private void decodeHelloS2c(byte[] raw) {
        ByteBuffer buffer = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
        int magic = buffer.getInt();
        if (magic != HELLO_MAGIC) {
            throw new IllegalArgumentException("bad hello magic: " + Integer.toHexString(magic));
        }
        short wireId = buffer.getShort();
        if (wireId != 2) {
            throw new IllegalArgumentException("expected hello_s2c wireId 2, got " + wireId);
        }
        short version = buffer.getShort();
        if (version != 1) {
            throw new IllegalArgumentException("unsupported hello protocol version: " + version);
        }
        challengeProtocolMin = Short.toUnsignedInt(buffer.getShort());
        challengeProtocolMax = Short.toUnsignedInt(buffer.getShort());
        readStringList(buffer);
        challengeContractId = readBeString(buffer);
        challengeNonce = buffer.getLong();
        buffer.getInt();
        readBeString(buffer);
    }

    private void sendHelloC2s(byte[] ignoredRaw) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ByteBuffer buffer = ByteBuffer.allocate(1024).order(ByteOrder.BIG_ENDIAN);
        buffer.putInt(HELLO_MAGIC);
        buffer.putShort((short) 1);
        buffer.putShort((short) 1);
        buffer.putShort((short) challengeProtocolMin);
        buffer.putShort((short) challengeProtocolMax);
        writeBeString(buffer, "0.1.0");
        writeBeStringList(buffer, List.of("hud"));
        writeBeString(buffer, challengeContractId != null
                && !challengeContractId.isBlank() ? challengeContractId : FALLBACK_CONTRACT_ID);
        buffer.putLong(challengeNonce);
        buffer.flip();
        byte[] data = new byte[buffer.remaining()];
        buffer.get(data);
        bytes.write(data);
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("fugu:hello_c2s");
        payload.writeRaw(bytes.toByteArray());
        sendPacket(2, payload.toBytes());
        helloSent = true;
        helloMode = "configuration-challenge-response";
    }

    private void sendPlayRegister() throws IOException {
        String[] channels = {
                "fugu:block_studio_s2c",
                "fugu:block_meta_s2c",
                "fugu:block_chunk_s2c",
                "fugu:block_delta_s2c"
        };
        StringBuilder joined = new StringBuilder();
        for (String channel : channels) {
            joined.append(channel).append('\0');
        }
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("minecraft:register");
        payload.writeRaw(joined.toString().getBytes(StandardCharsets.UTF_8));
        sendPacket(22, payload.toBytes());
        for (String channel : channels) {
            if (!channelsRegistered.contains(channel)) {
                channelsRegistered.add(channel);
            }
        }
    }

    private void runPlayPhase() throws IOException {
        while (!blocksServerHelloReceived) {
            Packet packet = readPacketOrError("play");
            if (packet == null) {
                return;
            }
            Reader reader = new Reader(packet.body);
            switch (packet.id) {
                case 21 -> {
                    String key = reader.readUtfOrEmpty();
                    PacketBuilder response = new PacketBuilder();
                    response.writeUtf(key);
                    response.writeBoolean(false);
                    sendPacket(21, response.toBytes());
                }
                case 24 -> handlePlayCustomPayload(reader);
                case 32 -> {
                    String reason = truncate(reader.readUtfOrEmpty());
                    disconnectReceived = true;
                    disconnectReason = reason;
                    addError("play disconnect: " + reason);
                    return;
                }
                case 44 -> {
                    long value = reader.readLong();
                    PacketBuilder reply = new PacketBuilder();
                    reply.writeLong(value);
                    sendPacket(28, reply.toBytes());
                }
                case 61 -> {
                    // PLAY clientbound ping (common CLIENTBOUND_PING);
                    // reply with serverbound pong id45 carrying the same int.
                    int value = reader.readInt();
                    PacketBuilder reply = new PacketBuilder();
                    reply.writeInt(value);
                    sendPacket(45, reply.toBytes());
                }
                case 49 -> {
                    if (!playEntered) {
                        playEntered = true;
                        try {
                            Thread.sleep(150L);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                        sendBlocksClientHello();
                    }
                }
                default -> {
                    // Chunks, login-adjacent, ping-request and all other
                    // PLAY clientbound packets: body already framed/skipped.
                }
            }
        }
    }

    private void handlePlayCustomPayload(Reader reader) throws IOException {
        String channel = reader.readUtfOrEmpty();
        byte[] raw = reader.remainingBytes();
        if (!"fugu:block_studio_s2c".equals(channel)) {
            return;
        }
        try {
            BlockWireMessagesV2.ServerHelloMessage message =
                    BlockWireMessagesV2.decodeServerHello(raw);
            List<String> caps = new ArrayList<>();
            for (BlockCapability cap : message.negotiatedCaps()) {
                caps.add(cap.wireName());
            }
            caps.sort(String::compareTo);
            blocksNegotiatedCaps.clear();
            blocksNegotiatedCaps.addAll(caps);
            blocksNegotiatedCapsSet = message.negotiatedCaps();
            blocksServerHelloAction = BlockWireMessagesV2.KIND_SERVER_HELLO;
            blocksServerHelloReceived = true;
        } catch (Exception ex) {
            addError("failed to decode blocks server_hello: "
                    + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    private void sendBlocksClientHello() throws IOException {
        byte[] frame = BlockStudioActionsV2.encode(new BlockStudioActionsV2.ClientHelloAction(
                "baseline-wire-hello-1",
                EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2)));
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("fugu:block_studio_c2s");
        payload.writeRaw(frame);
        sendPacket(22, payload.toBytes());
        blocksClientHelloSent = true;
    }

    // ----- B2 seed sequence (only when --seed-b2-draft-root/--seed-b2-draft-id given) -----

    private void runSeedSequence() throws Exception {
        // Preflight (before any wire action): the seed physics must have an exact
        // archetype in the production catalog, otherwise WorkerGenerationDispatchPort
        // .applyResult would reject every generated asset as UNSUPPORTED. Failing
        // here keeps the failure local (no draft is created) and still writes a
        // completed=false report via the caller.
        BlockArchetypeCatalog.MatchResult archetypeMatch =
                BlockArchetypeCatalog.select(SEED_PHYSICS, SEED_PREFLIGHT_RGB);
        if (archetypeMatch == null || !archetypeMatch.isMatched()) {
            addError("seed physics unsupported by BlockArchetypeCatalog: " + SEED_PHYSICS);
            return;
        }
        // 1) create_draft. The server derives draftId "draft-<requestId>" (lowercased,
        // truncated to 64); the runner passes that derived id as --seed-b2-draft-id.
        String createRequestId = "b2-seed-create-1";
        sendStudioAction(new BlockStudioActionsV2.CreateDraftAction(
                createRequestId, 16, SEED_PHYSICS, "B2 Stored Draft"));
        Object createResponse = awaitStudioResponse(createRequestId);
        if (createResponse == null) {
            return;
        }
        if (createResponse instanceof BlockWireMessagesV2.DraftStateMessage state) {
            if (!seedDraftId.equals(state.draftId())) {
                addError("seed create_draft draftId mismatch: " + state.draftId());
                return;
            }
            seedDraftCreated = true;
            latestDraftState = state;
        } else if (createResponse instanceof BlockWireMessagesV2.StudioErrorMessage error) {
            addError("seed create_draft studio_error: " + error.error().name());
            return;
        } else {
            addError("seed create_draft unexpected response: "
                    + createResponse.getClass().getSimpleName());
            return;
        }

        // 2) generate (processingGen is bumped server-side on submit; the draft_state
        // reply carries the submitted displayRev/processingGen).
        String generateRequestId = "b2-seed-gen-1";
        sendStudioAction(new BlockStudioActionsV2.GenerateV2Action(
                generateRequestId, seedDraftId, 0L, 0L,
                "B2 baseline stored draft generation one"));
        Object generateResponse = awaitStudioResponse(generateRequestId);
        if (generateResponse == null) {
            return;
        }
        if (generateResponse instanceof BlockWireMessagesV2.DraftStateMessage genState) {
            seedGenerateAccepted = true;
            latestDraftState = genState;
        } else if (generateResponse instanceof BlockWireMessagesV2.StudioErrorMessage error) {
            addError("seed generate studio_error: " + error.error().name());
            return;
        } else {
            addError("seed generate unexpected response: "
                    + generateResponse.getClass().getSimpleName());
            return;
        }

        List<String> firstShas = pollForAssetShas(1);
        seedAssetShaSet.addAll(firstShas);
        if (firstShas.isEmpty()) {
            addError("seed generate: no draft PNG appeared within "
                    + (SEED_POLL_TIMEOUT_MS / 1000L) + "s");
            return;
        }
        // Let the Paper lane finish applying the first asset (DB/gateway probe).
        sleepQuietly(SEED_APPLY_SETTLE_MS);

        // 3) edit_region (UP face), retrying transient in-flight/cooldown states with
        // fresh request ids and the latest observed draft state. A failed attempt
        // mutates nothing server-side (submit refuses before any write).
        if (latestDraftState == null) {
            addError("seed edit_region: no draft_state observed after generate");
            return;
        }
        BlockWireMessagesV2.DraftStateMessage editState = null;
        for (int attempt = 1; attempt <= SEED_MAX_ATTEMPTS; attempt++) {
            String editRequestId = attempt == 1
                    ? "b2-seed-edit-1" : "b2-seed-edit-1-r" + attempt;
            BlockWireMessagesV2.DraftStateMessage base = latestDraftState;
            sendStudioAction(new BlockStudioActionsV2.EditRegionV2Action(
                    editRequestId, seedDraftId, base.displayRev(), base.processingGen(),
                    BlockFace6.UP, 0, 0, 15, 15));
            Object editResponse = awaitStudioResponse(editRequestId);
            if (editResponse == null) {
                return;
            }
            if (editResponse instanceof BlockWireMessagesV2.DraftStateMessage editRespState) {
                editState = editRespState;
                latestDraftState = editRespState;
                seedEditAccepted = true;
                break;
            }
            if (editResponse instanceof BlockWireMessagesV2.StudioErrorMessage error) {
                if (isRetryableEditError(error.error()) && attempt < SEED_MAX_ATTEMPTS) {
                    sleepQuietly(SEED_RETRY_DELAY_MS);
                    continue;
                }
                addError("seed edit_region studio_error: " + error.error().name());
                return;
            }
            addError("seed edit_region unexpected response: "
                    + editResponse.getClass().getSimpleName());
            return;
        }
        if (!seedEditAccepted || editState == null) {
            addError("seed edit_region: not accepted within " + SEED_MAX_ATTEMPTS + " attempts");
            return;
        }

        List<String> allShas = pollForAssetShas(2);
        seedAssetShaSet.addAll(allShas);
        if (seedAssetShaSet.size() < 2) {
            addError("seed edit_region: fewer than 2 distinct draft PNGs appeared within "
                    + (SEED_POLL_TIMEOUT_MS / 1000L) + "s");
            return;
        }
        // Let the Paper lane finish applying the second asset (DB/gateway probe).
        sleepQuietly(SEED_APPLY_SETTLE_MS);

        // 4) request_quote (REGISTER_PAID). The first attempt pins the edit submit
        // state; retries use the latest observed state, falling back to the
        // post-apply display revision (history pointer = distinctAssetCount - 1)
        // because the worker apply advances display_rev without a wire frame.
        BlockWireMessagesV2.DraftStateMessage quoteBase = latestDraftState;
        if (quoteBase == null) {
            addError("seed request_quote: no draft_state observed after edit");
            return;
        }
        for (int attempt = 1; attempt <= SEED_MAX_ATTEMPTS; attempt++) {
            String quoteRequestId = attempt == 1
                    ? "b2-seed-quote-1" : "b2-seed-quote-1-r" + attempt;
            long baseRev = quoteBaseRevision(quoteBase, attempt);
            sendStudioAction(new BlockStudioActionsV2.RequestQuoteAction(
                    quoteRequestId, BlockOrderKind.REGISTER_PAID, baseRev,
                    seedDraftId, quoteBase.processingGen(), null));
            Object quoteResponse = awaitStudioResponse(quoteRequestId);
            if (quoteResponse == null) {
                return;
            }
            if (quoteResponse instanceof BlockWireMessagesV2.OrderQuoteMessage quote) {
                seedOrderQuoteReceived = true;
                seedQuoteId = quote.quoteId();
                seedQuoteAmountMinor = Long.valueOf(quote.amountMinor());
                return;
            }
            if (quoteResponse instanceof BlockWireMessagesV2.StudioErrorMessage error) {
                if (isRetryableQuoteError(error.error()) && attempt < SEED_MAX_ATTEMPTS) {
                    sleepQuietly(SEED_RETRY_DELAY_MS);
                    continue;
                }
                addError("seed request_quote studio_error: " + error.error().name());
                return;
            }
            addError("seed request_quote unexpected response: "
                    + quoteResponse.getClass().getSimpleName());
            return;
        }
        addError("seed request_quote: no order_quote within " + SEED_MAX_ATTEMPTS + " attempts");
    }

    private long quoteBaseRevision(BlockWireMessagesV2.DraftStateMessage quoteBase, int attempt) {
        if (attempt <= 1) {
            return quoteBase.displayRev();
        }
        BlockWireMessagesV2.DraftStateMessage latest = latestDraftState;
        if (latest != null && latest != quoteBase) {
            return latest.displayRev();
        }
        if (!seedAssetShaSet.isEmpty()) {
            return (long) (seedAssetShaSet.size() - 1);
        }
        return quoteBase.displayRev();
    }

    private static boolean isRetryableEditError(CustomBlockErrorCode error) {
        // PLAYER_IN_FLIGHT / stale state while the generate apply lands, the 6s
        // owner cooldown (TRIGGER_BUDGET_EXCEEDED), and not-yet-applied current
        // texture (BLOCK_UNKNOWN_STATE) are all transient for a fresh seed draft.
        return error == CustomBlockErrorCode.PLAYER_IN_FLIGHT
                || error == CustomBlockErrorCode.WORKER_BUSY
                || error == CustomBlockErrorCode.TRIGGER_BUDGET_EXCEEDED
                || error == CustomBlockErrorCode.DRAFT_REVISION_CONFLICT
                || error == CustomBlockErrorCode.BLOCK_UNKNOWN_STATE;
    }

    private static boolean isRetryableQuoteError(CustomBlockErrorCode error) {
        // Draft revision/processing not yet applied (in-flight, queued status, or a
        // stale displayRev) settles as the worker apply completes; a failed quote
        // attempt writes no quote row, so retrying with a fresh requestId is safe.
        return error == CustomBlockErrorCode.PLAYER_IN_FLIGHT
                || error == CustomBlockErrorCode.WORKER_BUSY
                || error == CustomBlockErrorCode.TRIGGER_BUDGET_EXCEEDED
                || error == CustomBlockErrorCode.DRAFT_REVISION_CONFLICT
                || error == CustomBlockErrorCode.BLOCK_UNKNOWN_STATE;
    }

    private void sendStudioAction(BlockStudioActionsV2.Action action) throws IOException {
        byte[] frame = BlockStudioActionsV2.encode(action);
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("fugu:block_studio_c2s");
        payload.writeRaw(frame);
        sendPacket(22, payload.toBytes());
    }

    /**
     * Reads PLAY packets until the studio frame matching {@code expectedRequestId}
     * arrives (or the global deadline / disconnect ends the wait). Keepalive (44 ->
     * 28) and ping (61 -> 45) are answered inline; studio frames for other request
     * ids are handled (draft_state captured as latest state) and skipped.
     *
     * @return the matching decoded message, or {@code null} when the wait failed
     *         (an error entry has already been recorded)
     */
    private Object awaitStudioResponse(String expectedRequestId) throws IOException {
        while (true) {
            if (System.nanoTime() > deadlineNanos) {
                addError("global deadline exceeded during play-seed phase");
                return null;
            }
            Packet packet;
            try {
                packet = readPacket();
            } catch (SocketTimeoutException ex) {
                addError("read timed out during play-seed phase awaiting " + expectedRequestId);
                return null;
            } catch (EOFException ex) {
                addError("connection closed during play-seed phase");
                return null;
            }
            Reader reader = new Reader(packet.body);
            if (packet.id == 21) {
                String key = reader.readUtfOrEmpty();
                PacketBuilder response = new PacketBuilder();
                response.writeUtf(key);
                response.writeBoolean(false);
                sendPacket(21, response.toBytes());
            } else if (packet.id == 24) {
                String channel = reader.readUtfOrEmpty();
                byte[] raw = reader.remainingBytes();
                if (!"fugu:block_studio_s2c".equals(channel)) {
                    continue;
                }
                Object decoded;
                try {
                    decoded = BlockWireMessagesV2.decodeStudioFrameV2(raw, blocksNegotiatedCapsSet);
                } catch (Exception ex) {
                    addError("failed to decode seed studio frame: "
                            + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                    return null;
                }
                if (decoded instanceof BlockWireMessagesV2.DraftStateMessage state) {
                    if (seedDraftId != null && seedDraftId.equals(state.draftId())) {
                        latestDraftState = state;
                    }
                    if (expectedRequestId.equals(state.requestId())) {
                        return state;
                    }
                } else if (decoded instanceof BlockWireMessagesV2.StudioErrorMessage error) {
                    if (expectedRequestId.equals(error.requestId())) {
                        return error;
                    }
                } else if (decoded instanceof BlockWireMessagesV2.OrderQuoteMessage quote) {
                    if (expectedRequestId.equals(quote.requestId())) {
                        return quote;
                    }
                }
                // Frames for other request ids / kinds are consumed and skipped.
            } else if (packet.id == 32) {
                String reason = truncate(reader.readUtfOrEmpty());
                disconnectReceived = true;
                disconnectReason = reason;
                addError("play-seed disconnect: " + reason);
                return null;
            } else if (packet.id == 44) {
                long value = reader.readLong();
                PacketBuilder reply = new PacketBuilder();
                reply.writeLong(value);
                sendPacket(28, reply.toBytes());
            } else if (packet.id == 61) {
                int value = reader.readInt();
                PacketBuilder reply = new PacketBuilder();
                reply.writeInt(value);
                sendPacket(45, reply.toBytes());
            }
            // All other PLAY packets are framed/skipped.
        }
    }

    private List<String> pollForAssetShas(int requiredDistinct) {
        long endNanos = System.nanoTime() + SEED_POLL_TIMEOUT_MS * 1_000_000L;
        List<String> found = listSeedAssetShas();
        while (found.size() < requiredDistinct
                && System.nanoTime() < endNanos
                && System.nanoTime() < deadlineNanos
                && !Thread.currentThread().isInterrupted()) {
            sleepQuietly(SEED_POLL_INTERVAL_MS);
            found = listSeedAssetShas();
        }
        return found;
    }

    /**
     * Distinct draft asset SHAs (sorted) of strict {@code <sha256>.png} files only:
     * the basename without {@code .png} must be exactly 64 lowercase hex chars and
     * the entry a regular non-symlink file. Stray files (e.g. {@code meta.properties})
     * never count as assets.
     */
    private List<String> listSeedAssetShas() {
        Path dir = seedDraftRoot.resolve("draft").resolve(seedDraftId);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        TreeSet<String> shas = new TreeSet<>();
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path entry : (Iterable<Path>) stream::iterator) {
                String name = entry.getFileName().toString();
                if (!name.endsWith(".png")) {
                    continue;
                }
                String sha = name.substring(0, name.length() - 4);
                if (!SEED_ASSET_SHA_PATTERN.matcher(sha).matches()) {
                    continue;
                }
                if (Files.isSymbolicLink(entry)
                        || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                shas.add(sha);
            }
        } catch (IOException ex) {
            // Transient listing failure: the poll loop retries until its deadline.
            return List.of();
        }
        return new ArrayList<>(shas);
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private Packet readPacketOrError(String phase) throws IOException {
        if (System.nanoTime() > deadlineNanos) {
            addError("global deadline exceeded during " + phase + " phase");
            return null;
        }
        try {
            return readPacket();
        } catch (SocketTimeoutException ex) {
            addError("read timed out during " + phase + " phase");
            return null;
        } catch (EOFException ex) {
            addError("connection closed during " + phase + " phase");
            return null;
        }
    }

    private Packet readPacket() throws IOException {
        int length = readVarInt(in);
        if (length < 0 || length > MAX_PACKET_BYTES || length == 0) {
            throw new IOException("invalid packet length: " + length);
        }
        byte[] payload = in.readNBytes(length);
        if (payload.length != length) {
            throw new EOFException("short packet payload");
        }
        Reader reader = new Reader(payload);
        int id = reader.readVarInt();
        byte[] body = reader.remainingBytes();
        return new Packet(id, body);
    }

    private void sendPacket(int id, byte[] body) throws IOException {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        writeVarInt(payload, id);
        payload.write(body);
        ByteArrayOutputStream framed = new ByteArrayOutputStream();
        writeVarInt(framed, payload.size());
        framed.write(payload.toByteArray());
        out.write(framed.toByteArray());
        out.flush();
    }

    private static int readVarInt(InputStream input) throws IOException {
        int value = 0;
        int position = 0;
        while (true) {
            int next = input.read();
            if (next == -1) {
                throw new EOFException("eof while reading VarInt");
            }
            value |= (next & 0x7F) << (7 * position);
            if ((next & 0x80) == 0) {
                return value;
            }
            position++;
            if (position > 4) {
                throw new IOException("VarInt too large");
            }
        }
    }

    private static void writeVarInt(ByteArrayOutputStream target, int value) {
        int remaining = value;
        do {
            int chunk = remaining & 0x7F;
            remaining >>>= 7;
            if (remaining != 0) {
                chunk |= 0x80;
            }
            target.write(chunk);
        } while (remaining != 0);
    }

    private static String readBeString(ByteBuffer buffer) {
        int length = Short.toUnsignedInt(buffer.getShort());
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static List<String> readStringList(ByteBuffer buffer) {
        int count = Short.toUnsignedInt(buffer.getShort());
        List<String> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(readBeString(buffer));
        }
        return values;
    }

    private static void writeBeString(ByteBuffer buffer, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        buffer.putShort((short) bytes.length);
        buffer.put(bytes);
    }

    private static void writeBeStringList(ByteBuffer buffer, List<String> values) {
        buffer.putShort((short) values.size());
        for (String value : values) {
            writeBeString(buffer, value);
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 2048 ? value : value.substring(0, 2048);
    }

    private void closeQuietly() {
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (Throwable ignored) {
            // Best effort.
        }
    }

    private void writeReport(boolean completed) throws Exception {
        Map<String, Object> report = new TreeMap<>();
        report.put("schema", "b233b-baseline-wire-probe/v1");
        report.put("completed", Boolean.valueOf(completed));
        report.put("errors", new ArrayList<>(errors));
        report.put("host", host);
        report.put("port", Integer.valueOf(port));
        report.put("username", username);
        report.put("protocolVersion", Integer.valueOf(PROTOCOL_VERSION));
        report.put("connected", Boolean.valueOf(connected));
        report.put("loginFinished", Boolean.valueOf(loginFinished));
        report.put("configurationEntered", Boolean.valueOf(configurationEntered));
        report.put("channelsRegistered", new ArrayList<>(channelsRegistered));
        report.put("fuguCoreHelloChallengeReceived", Boolean.valueOf(helloChallengeReceived));
        report.put("fuguCoreHelloSent", Boolean.valueOf(helloSent));
        report.put("fuguCoreHelloMode", helloMode);
        report.put("configurationCompleted", Boolean.valueOf(configurationCompleted));
        report.put("playEntered", Boolean.valueOf(playEntered));
        report.put("blocksClientHelloSent", Boolean.valueOf(blocksClientHelloSent));
        report.put("blocksServerHelloReceived", Boolean.valueOf(blocksServerHelloReceived));
        report.put("blocksServerHelloAction", blocksServerHelloAction);
        report.put("blocksNegotiatedCaps", new ArrayList<>(blocksNegotiatedCaps));
        report.put("disconnectReceived", Boolean.valueOf(disconnectReceived));
        report.put("disconnectReason", disconnectReason);
        if (seedEnabled()) {
            report.put("seedMode", SEED_MODE);
            report.put("seedDraftId", seedDraftId);
            report.put("seedDraftCreated", Boolean.valueOf(seedDraftCreated));
            report.put("seedGenerateAccepted", Boolean.valueOf(seedGenerateAccepted));
            report.put("seedEditAccepted", Boolean.valueOf(seedEditAccepted));
            report.put("seedGeneratedAssetShas", new ArrayList<>(seedAssetShaSet));
            report.put("seedOrderQuoteReceived", Boolean.valueOf(seedOrderQuoteReceived));
            report.put("seedQuoteId", seedQuoteId);
            report.put("seedQuoteAmountMinor", seedQuoteAmountMinor);
        }

        Path parent = outPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] bytes = Json.encode(report).getBytes(StandardCharsets.UTF_8);
        Path dir = parent != null ? parent : Path.of(".").toAbsolutePath();
        Path tmp = Files.createTempFile(dir, "wire-probe-", ".tmp");
        boolean moved = false;
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, outPath, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, outPath, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    // ----- Args -----

    private record ParsedArgs(String host, int port, String username, Path out,
            Path seedDraftRoot, String seedDraftId) {}

    private static ParsedArgs parseArgs(String[] args) {
        String host = extractValue(args, "--host");
        String portValue = extractValue(args, "--port");
        String username = extractValue(args, "--username");
        String outValue = extractValue(args, "--out");
        String seedRootValue = extractValue(args, "--seed-b2-draft-root");
        String seedDraftIdValue = extractValue(args, "--seed-b2-draft-id");
        if (outValue == null || outValue.isBlank()) {
            throw new IllegalArgumentException("--out is required");
        }
        Path out = Path.of(outValue).toAbsolutePath().normalize();
        if (host == null || !(host.equals("127.0.0.1") || host.equals("::1"))) {
            throw new IllegalArgumentException(
                    "--host must be 127.0.0.1 or ::1 (loopback only)");
        }
        int port;
        try {
            port = Integer.parseInt(portValue);
        } catch (Exception ex) {
            throw new IllegalArgumentException("--port must be an integer 1..65535");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("--port must be 1..65535");
        }
        if (username == null || username.isBlank()) {
            username = "fugubot1";
        }
        if (username.length() > 16) {
            throw new IllegalArgumentException("--username must be <= 16 chars");
        }
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.startsWith("--") && !arg.equals("--host") && !arg.equals("--port")
                    && !arg.equals("--username") && !arg.equals("--out")
                    && !arg.equals("--seed-b2-draft-root") && !arg.equals("--seed-b2-draft-id")) {
                throw new IllegalArgumentException("unknown argument: " + arg);
            }
            if ((arg.equals("--host") || arg.equals("--port")
                    || arg.equals("--username") || arg.equals("--out")
                    || arg.equals("--seed-b2-draft-root") || arg.equals("--seed-b2-draft-id"))
                    && i + 1 >= args.length) {
                throw new IllegalArgumentException("missing value for " + arg);
            }
        }
        boolean seedRootGiven = seedRootValue != null;
        boolean seedIdGiven = seedDraftIdValue != null;
        if (seedRootGiven != seedIdGiven) {
            throw new IllegalArgumentException(
                    "--seed-b2-draft-root and --seed-b2-draft-id must be given together");
        }
        Path seedDraftRoot = null;
        String seedDraftId = null;
        if (seedRootGiven) {
            if (seedRootValue.isBlank()) {
                throw new IllegalArgumentException("--seed-b2-draft-root must not be blank");
            }
            if (!seedDraftIdValue.matches(SEED_DRAFT_ID_PATTERN)) {
                throw new IllegalArgumentException(
                        "--seed-b2-draft-id must match " + SEED_DRAFT_ID_PATTERN);
            }
            seedDraftRoot = Path.of(seedRootValue).toAbsolutePath().normalize();
            seedDraftId = seedDraftIdValue;
        }
        return new ParsedArgs(host, port, username, out, seedDraftRoot, seedDraftId);
    }

    private static String extractValue(String[] args, String name) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
        }
        return null;
    }

    private static Path extractOutPath(String[] args) {
        String value = extractValue(args, "--out");
        if (value == null || value.isBlank()) {
            return null;
        }
        return Path.of(value).toAbsolutePath().normalize();
    }

    private static int parsePortLenient(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception ex) {
            return 0;
        }
    }

    private static String firstNonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private record Packet(int id, byte[] body) {}

    private static final class Reader {
        private final byte[] data;
        private int pos;

        Reader(byte[] data) {
            this.data = data;
        }

        int readVarInt() {
            int value = 0;
            int position = 0;
            while (true) {
                if (pos >= data.length) {
                    throw new IllegalArgumentException("VarInt beyond packet end");
                }
                int next = data[pos++] & 0xFF;
                value |= (next & 0x7F) << (7 * position);
                if ((next & 0x80) == 0) {
                    return value;
                }
                position++;
                if (position > 4) {
                    throw new IllegalArgumentException("VarInt too large in packet");
                }
            }
        }

        String readUtfOrEmpty() {
            try {
                int length = readVarInt();
                if (length < 0 || length > remaining()) {
                    return "";
                }
                byte[] bytes = new byte[length];
                System.arraycopy(data, pos, bytes, 0, length);
                pos += length;
                return new String(bytes, StandardCharsets.UTF_8);
            } catch (RuntimeException ex) {
                return "";
            }
        }

        long readLong() {
            if (remaining() < 8) {
                return 0L;
            }
            long value = ByteBuffer.wrap(data, pos, 8).order(ByteOrder.BIG_ENDIAN).getLong();
            pos += 8;
            return value;
        }

        int readInt() {
            if (remaining() < 4) {
                return 0;
            }
            int value = ByteBuffer.wrap(data, pos, 4).order(ByteOrder.BIG_ENDIAN).getInt();
            pos += 4;
            return value;
        }

        byte[] remainingBytes() {
            int length = data.length - pos;
            byte[] result = new byte[length];
            System.arraycopy(data, pos, result, 0, length);
            pos = data.length;
            return result;
        }

        private int remaining() {
            return data.length - pos;
        }
    }

    private static final class PacketBuilder {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        void writeVarInt(int value) {
            BaselineWireProbe.writeVarInt(buffer, value);
        }

        void writeUtf(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            writeVarInt(bytes.length);
            buffer.write(bytes, 0, bytes.length);
        }

        void writeByte(int value) {
            buffer.write(value & 0xFF);
        }

        void writeBoolean(boolean value) {
            buffer.write(value ? 1 : 0);
        }

        void writeUnsignedShort(int value) {
            buffer.write((value >>> 8) & 0xFF);
            buffer.write(value & 0xFF);
        }

        void writeLong(long value) {
            for (int shift = 56; shift >= 0; shift -= 8) {
                buffer.write((int) ((value >>> shift) & 0xFF));
            }
        }

        void writeInt(int value) {
            for (int shift = 24; shift >= 0; shift -= 8) {
                buffer.write((value >>> shift) & 0xFF);
            }
        }

        void writeUuid(UUID uuid) {
            writeLong(uuid.getMostSignificantBits());
            writeLong(uuid.getLeastSignificantBits());
        }

        void writeRaw(byte[] bytes) {
            buffer.write(bytes, 0, bytes.length);
        }

        byte[] toBytes() {
            return buffer.toByteArray();
        }
    }

    /** Minimal canonical JSON encoder mirroring the probe Json (sorted keys, compact). */
    private static final class Json {
        private Json() {}

        static String encode(Object value) {
            StringBuilder sb = new StringBuilder();
            write(sb, value);
            return sb.toString();
        }

        private static void write(StringBuilder sb, Object value) {
            if (value == null) {
                sb.append("null");
                return;
            }
            if (value instanceof String s) {
                writeString(sb, s);
                return;
            }
            if (value instanceof Boolean b) {
                sb.append(b.booleanValue());
                return;
            }
            if (value instanceof Integer || value instanceof Long
                    || value instanceof Short || value instanceof Byte) {
                sb.append(((Number) value).longValue());
                return;
            }
            if (value instanceof Map<?, ?> map) {
                TreeMap<String, Object> sorted = new TreeMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    sorted.put(String.valueOf(entry.getKey()), entry.getValue());
                }
                sb.append('{');
                boolean first = true;
                for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    writeString(sb, entry.getKey());
                    sb.append(':');
                    write(sb, entry.getValue());
                }
                sb.append('}');
                return;
            }
            if (value instanceof Collection<?> collection) {
                sb.append('[');
                boolean first = true;
                for (Object item : collection) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    write(sb, item);
                }
                sb.append(']');
                return;
            }
            throw new IllegalArgumentException(
                    "unsupported probe JSON type: " + value.getClass().getName());
        }

        private static void writeString(StringBuilder sb, String value) {
            sb.append('"');
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\b' -> sb.append("\\b");
                    case '\f' -> sb.append("\\f");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                    }
                }
            }
            sb.append('"');
        }
    }
}

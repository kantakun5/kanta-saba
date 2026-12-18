package dev.fugu.blocks.harness.p3client;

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
import dev.fugu.contracts.blocks.BlockTextureTokenFormat;
import dev.fugu.contracts.blocks.BlockToolKind;
import dev.fugu.contracts.blocks.BlockVisibility;
import dev.fugu.contracts.blocks.BlockWireMessages;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * B-233b P3 E2E Lane V independent wire client (Minecraft 26.2 / protocol 776).
 *
 * <p>Handshake -&gt; Login -&gt; CONFIGURATION (client information, channel
 * registration, FuguCore {@code fugu:hello_s2c} challenge/response, known-packs
 * echo, keepalive/ping/cookie handling) -&gt; PLAY (channel registration,
 * {@code FBA1 client_hello} with caps {@code [v1_base, v1_studio_v2,
 * v1_token_grant, v1_chunk_split]}, {@code FBS1 server_hello}), then one of six
 * modes: {@code creator-setup}, {@code buyer-free},
 * {@code creator-material-order}, {@code creator-unpublish-claim},
 * {@code hold-sync}, {@code creator-delete-general}, plus
 * {@code hold-online} (keep fugubot1 online for probe actions).
 *
 * <p>Loopback only; shared/reserved ports refused; compression packets are an
 * error (threshold -1 assumed). Split chunk snapshots are assembled, locally
 * applied (palette/coordinate validated, applied content hashed) and ACKed
 * exactly once per completed verified attempt. Reports/state/ready JSON are UTF-8 without BOM via temp
 * file + atomic rename; a report is always attempted, even on failure. No
 * secrets or token values are ever written to reports or stdout (a received
 * token is held in memory only for signature verification in {@code hold-sync}).
 *
 * <p>Shared state ({@code probe/p3-state.json}) is loaded at start-up, merged
 * (never dropping foreign keys such as the probe-merged authoritative
 * {@code sha1}/{@code sha2}) and atomically rewritten at each stage.
 */
public final class P3E2EWireClient {

    private static final int PROTOCOL_VERSION = 776;
    private static final int MAX_PACKET_BYTES = 32 * 1024 * 1024;
    private static final int HELLO_MAGIC = 0x46554755;
    private static final String FALLBACK_CONTRACT_ID = "cc-s0-s3-v1";
    private static final String SCHEMA = "b233b-p3-wire/v1";
    private static final String READY_SCHEMA = "b233b-p3-wire-ready/v1";
    private static final String MODE_CREATOR_SETUP = "creator-setup";
    private static final String MODE_BUYER_FREE = "buyer-free";
    private static final String MODE_MATERIAL_ORDER = "creator-material-order";
    private static final String MODE_UNPUBLISH_CLAIM = "creator-unpublish-claim";
    private static final String MODE_HOLD_SYNC = "hold-sync";
    private static final String MODE_DELETE_GENERAL = "creator-delete-general";
    private static final String MODE_HOLD_ONLINE = "hold-online";
    private static final long PHASE_TIMEOUT_MS = 30_000L;
    private static final long RESPONSE_TIMEOUT_MS = 30_000L;
    private static final long ERROR_WAIT_TIMEOUT_MS = 30_000L;
    private static final long SNAPSHOT_STAGE_TIMEOUT_MS = 45_000L;
    private static final long PNG_POLL_TIMEOUT_MS = 30_000L;
    private static final long APPLY_SETTLE_MS = 1_500L;
    private static final long RETRY_DELAY_MS = 500L;
    private static final long NO_ERROR_WAIT_MS = 2_000L;
    private static final long INITIAL_ACK_NO_ERROR_WAIT_MS = 500L;
    private static final long HOLD_ONLINE_SNAPSHOT_WAIT_MS = 3_000L;
    private static final int MAX_ATTEMPTS = 20;
    private static final int SEED_PREFLIGHT_RGB = 11250678;
    private static final Pattern SHA_PATTERN = Pattern.compile("[0-9a-f]{64}");

    private static final BlockPhysicsSpec PHYSICS_DEF1 = new BlockPhysicsSpec(
            BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
            BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
    private static final BlockPhysicsSpec PHYSICS_DEF2 = new BlockPhysicsSpec(
            BlockRenderLayer.SOLID, 0, true, BlockToolKind.HOE,
            BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.BREAK_ON_PUSH);

    private final String mode;
    private final String host;
    private final int port;
    private final String username;
    private String runId;
    private String runExecutionId;
    private final Path stateFile;
    private final Path reportFile;
    private final Path blocksRoot;
    private final Path fuguBlocksConfig;
    private final Path readyFile;
    private final Path goFile;
    private final Path resyncDoneFile;
    private final Path tokenDoneFile;
    private final Path releaseFile;
    private final Path claimReadyFile;
    private final Path giveDoneFile;
    private final long deadlineMs;
    private final long deadlineNanos;

    private final List<String> errors = new ArrayList<>();
    private final List<Map<String, Object>> checks = new ArrayList<>();
    private final Map<String, Object> observed = new LinkedHashMap<>();

    // ----- connection state -----
    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private final PendingBuffer buffer = new PendingBuffer();
    private boolean connected;
    private boolean loginFinished;
    private boolean configurationEntered;
    private boolean helloChallengeReceived;
    private boolean helloSent;
    private String helloMode;
    private boolean configurationCompleted;
    private boolean playEntered;
    private boolean blocksClientHelloSent;
    private boolean blocksServerHelloReceived;
    private String blocksServerHelloAction;
    private final List<String> negotiatedCapsList = new ArrayList<>();
    private Set<BlockCapability> negotiatedCapsSet = Set.of();
    private Long connectionEpoch;
    private boolean disconnectReceived;
    private String disconnectReason;
    private boolean dead;
    private final List<String> channelsRegistered = new ArrayList<>();
    private long challengeNonce;
    private int challengeProtocolMin = 1;
    private int challengeProtocolMax = 1;
    private String challengeContractId;

    // ----- frame stores -----
    private final Map<String, List<Object>> responsesByRequestId = new LinkedHashMap<>();
    private final List<Map<String, Object>> sentActions = new ArrayList<>();
    private final List<Map<String, Object>> studioErrors = new ArrayList<>();
    private final Map<String, Long> frameCounts = new LinkedHashMap<>();
    private final List<String> decodeErrors = new ArrayList<>();
    private final Map<String, BlockWireMessagesV2.DraftStateMessage> latestDraftById = new LinkedHashMap<>();
    private final List<SnapshotTuple> completedSnapshots = new ArrayList<>();
    private final Map<String, Assembly> assemblies = new LinkedHashMap<>();
    private final List<Map<String, Object>> deltaSummaries = new ArrayList<>();
    /** Raw token grants held in memory only (never reported). */
    /** Split chunk frames received before server_hello (caps unknown yet); replayed after hello. */
    private final List<byte[]> pendingPreHelloChunkFrames = new ArrayList<>();
    private final List<TokenGrantRecord> tokenGrantsRaw = new ArrayList<>();
    private final List<Map<String, Object>> tokenGrantFrames = new ArrayList<>();
    private int ackCounter;
    private boolean readyWritten;
    private boolean releaseSeen;

    // ----- shared state -----
    private final Map<String, Object> stateData = new LinkedHashMap<>();
    private boolean stateLoaded;

    private P3E2EWireClient(ParsedArgs a) {
        this.mode = a.mode();
        this.host = a.host();
        this.port = a.port();
        this.username = a.username();
        this.runId = a.runId();
        this.runExecutionId = a.runExecutionId();
        this.stateFile = a.stateFile();
        this.reportFile = a.reportFile();
        this.blocksRoot = a.blocksRoot();
        this.fuguBlocksConfig = a.fuguBlocksConfig();
        this.readyFile = a.readyFile();
        this.goFile = a.goFile();
        this.resyncDoneFile = a.resyncDoneFile();
        this.tokenDoneFile = a.tokenDoneFile();
        this.releaseFile = a.releaseFile();
        this.claimReadyFile = a.claimReadyFile();
        this.giveDoneFile = a.giveDoneFile();
        this.deadlineMs = a.deadlineMs();
        this.deadlineNanos = deadlineMs > 0
                ? System.nanoTime() + deadlineMs * 1_000_000L
                : System.nanoTime();
    }

    public static void main(String[] args) {
        P3E2EWireClient client = null;
        int exit = 1;
        boolean invalid = false;
        try {
            ParsedArgs parsed = parseArgs(args);
            client = new P3E2EWireClient(parsed);
            client.run();
            exit = client.computeCompleted() ? 0 : 1;
        } catch (InvalidInputException | IllegalArgumentException ex) {
            invalid = true;
            if (client == null) {
                client = lenientClient(args);
            }
            client.addError("invalid input: " + ex.getMessage());
            exit = 2;
        } catch (Throwable ex) {
            if (client == null) {
                client = lenientClient(args);
            }
            client.addError(describe(ex));
            exit = 1;
        } finally {
            if (client != null) {
                client.closeQuietly();
                // Ready file is written only at valid ready points in
                // runHoldSync/runHoldOnline; never as a finally fallback.
                if (client.reportFile != null) {
                    try {
                        client.writeReport(client.computeCompleted() && exit == 0);
                    } catch (Throwable writeEx) {
                        System.err.println("P3E2EWireClient: failed to write report: "
                                + writeEx.getClass().getSimpleName());
                        if (!invalid) {
                            exit = 1;
                        }
                    }
                } else if (!invalid) {
                    exit = 1;
                }
            }
        }
        System.exit(exit);
    }

    // ------------------------------------------------------------------ modes

    private void run() {
        validateAndLoadState();
        boolean helloOk = connectAndHello();
        addHelloChecks();
        if (!helloOk || dead || disconnectReceived) {
            return;
        }
        switch (mode) {
            case MODE_CREATOR_SETUP -> runCreatorSetup();
            case MODE_BUYER_FREE -> runBuyerFree();
            case MODE_MATERIAL_ORDER -> runMaterialOrder();
            case MODE_UNPUBLISH_CLAIM -> runUnpublishClaim();
            case MODE_HOLD_SYNC -> runHoldSync();
            case MODE_DELETE_GENERAL -> runDeleteGeneral();
            case MODE_HOLD_ONLINE -> runHoldOnline();
            default -> addError("unknown mode: " + mode);
        }
    }

    private void runCreatorSetup() {
        Map<String, Object> obs = entry();
        observed.put("creatorSetup", obs);
        // Preflight: both physics tuples must have an exact catalog archetype.
        BlockArchetypeCatalog.MatchResult m1 =
                BlockArchetypeCatalog.select(PHYSICS_DEF1, SEED_PREFLIGHT_RGB);
        BlockArchetypeCatalog.MatchResult m2 =
                BlockArchetypeCatalog.select(PHYSICS_DEF2, SEED_PREFLIGHT_RGB);
        boolean catalogOk = m1 != null && m1.isMatched() && m2 != null && m2.isMatched();
        obs.put("def1ArchetypeMaterialKey", m1 != null && m1.archetype() != null
                ? m1.archetype().materialKey() : null);
        obs.put("def2ArchetypeMaterialKey", m2 != null && m2.archetype() != null
                ? m2.archetype().materialKey() : null);
        addCheck("creatorSetup.catalogPhysicsSupported", catalogOk, catalogOk
                ? m1.archetype().materialKey() + "," + m2.archetype().materialKey()
                : "unsupported physics tuple");
        if (!catalogOk) {
            addError("creator-setup physics unsupported by BlockArchetypeCatalog");
            return;
        }
        DraftOutcome d1 = registerDraft("draft1", PHYSICS_DEF1, "P3 Movable",
                "P3 movable draft generation",
                "p3-create1", "p3-gen1", "p3-edit1", "p3-quote1", "p3-confirm1", "p3-claim1");
        if (d1 == null) {
            return;
        }
        DraftOutcome d2 = registerDraft("draft2", PHYSICS_DEF2, "P3 BreakOnPush",
                "P3 break on push draft generation",
                "p3-create2", "p3-gen2", "p3-edit2", "p3-quote2", "p3-confirm2", "p3-claim2");
        if (d2 == null) {
            return;
        }
        // def1 public trio separation: rev 0 -> 5.
        Map<String, Object> trio = entry();
        obs.put("def1PublicTrio", trio);
        String def1 = d1.defId;
        long rev = 0L;
        // 1) set_public_price PRIVATE baseRev0 price12345 -> success (rev1)
        if (!sendNoErrorAction(new BlockStudioActionsV2.SetPublicPriceAction(
                "p3-price1-priv", def1, 0L, 12345L, BlockVisibility.PRIVATE),
                NO_ERROR_WAIT_MS, "def1.setPublicPricePrivate")) {
            trio.put("setPublicPricePrivate", "failed");
            return;
        }
        rev = 1L;
        setState("def1Revision", Long.valueOf(rev));
        trio.put("setPublicPricePrivate", "ok rev=1");
        // 2) wrong expectedVisibility PUBLIC at baseRev1 -> TRANSFER_REVISION_CONFLICT/REQUOTE_REQUIRED
        BlockWireMessagesV2.StudioErrorMessage wrong = sendAwaitError(
                new BlockStudioActionsV2.SetPublicPriceAction(
                        "p3-price1-wrong", def1, 1L, 12345L, BlockVisibility.PUBLIC),
                "def1.setPublicPriceWrongVisibility");
        boolean wrongOk = wrong != null
                && wrong.error() == CustomBlockErrorCode.TRANSFER_REVISION_CONFLICT
                && "REQUOTE_REQUIRED".equals(wrong.detail());
        trio.put("setPublicPriceWrongVisibility", wrong == null ? "no-error"
                : wrong.error().name() + "/" + wrong.detail());
        addCheck("def1.setPublicPriceWrongVisibilityRejected", wrongOk,
                wrong == null ? "no studio_error" : wrong.error().name() + "/" + wrong.detail());
        if (!wrongOk) {
            addError("def1 wrong-visibility set_public_price was not rejected as expected");
            return;
        }
        // 3) publish_block baseRev1 price0 -> rev2
        if (!sendNoErrorAction(new BlockStudioActionsV2.PublishBlockAction(
                "p3-publish1", def1, 1L, 0L), NO_ERROR_WAIT_MS, "def1.publish1")) {
            trio.put("publish1", "failed");
            return;
        }
        rev = 2L;
        setState("def1Revision", Long.valueOf(rev));
        trio.put("publish1", "ok rev=2");
        // 4) set_public_price PUBLIC baseRev2 price0 -> rev3
        if (!sendNoErrorAction(new BlockStudioActionsV2.SetPublicPriceAction(
                "p3-price2-pub", def1, 2L, 0L, BlockVisibility.PUBLIC),
                NO_ERROR_WAIT_MS, "def1.setPublicPricePublic")) {
            trio.put("setPublicPricePublic", "failed");
            return;
        }
        rev = 3L;
        setState("def1Revision", Long.valueOf(rev));
        trio.put("setPublicPricePublic", "ok rev=3");
        // 5) unpublish_block baseRev3 -> rev4
        if (!sendNoErrorAction(new BlockStudioActionsV2.UnpublishBlockAction(
                "p3-unpublish1", def1, 3L), NO_ERROR_WAIT_MS, "def1.unpublish")) {
            trio.put("unpublish", "failed");
            return;
        }
        rev = 4L;
        setState("def1Revision", Long.valueOf(rev));
        trio.put("unpublish", "ok rev=4");
        // 6) publish_block baseRev4 price0 -> rev5
        if (!sendNoErrorAction(new BlockStudioActionsV2.PublishBlockAction(
                "p3-publish2", def1, 4L, 0L), NO_ERROR_WAIT_MS, "def1.publish2")) {
            trio.put("publish2", "failed");
            return;
        }
        rev = 5L;
        setState("def1Revision", Long.valueOf(rev));
        trio.put("publish2", "ok rev=5");
        trio.put("def1FinalRevision", Long.valueOf(rev));
    }

    /** One REGISTER_PAID draft lifecycle; returns null on abort (error/check already recorded). */
    private DraftOutcome registerDraft(String label, BlockPhysicsSpec physics, String displayName,
            String prompt, String createReq, String genReq, String editReq, String quoteReq,
            String confirmReq, String claimReq) {
        boolean first = "draft1".equals(label);
        String defKey = first ? "def1Id" : "def2Id";
        String draftKey = first ? "draft1Id" : "draft2Id";
        String quoteKey = first ? "quote1Id" : "quote2Id";
        String orderKey = first ? "order1Id" : "order2Id";
        String shaKey = first ? "sha1" : "sha2";
        String revKey = first ? "def1Revision" : "def2Revision";
        int num = first ? 1 : 2;

        Map<String, Object> dObs = entry();
        observed.put(label, dObs);
        DraftOutcome out = new DraftOutcome();

        // create
        Object createResp;
        try {
            sendStudioAction(new BlockStudioActionsV2.CreateDraftAction(
                    createReq, 16, physics, displayName));
        } catch (IOException ex) {
            markDead(stageError(label + " create send", ex));
            addCheck(label + ".created", false, describe(ex));
            return null;
        }
        createResp = awaitResponse(createReq, label + " create_draft");
        if (!(createResp instanceof BlockWireMessagesV2.DraftStateMessage created)) {
            addCheck(label + ".created", false, describeResponse(createResp));
            if (createResp == null) {
                addError(label + " create_draft: no response");
            }
            return null;
        }
        out.draftId = created.draftId();
        dObs.put("draftId", out.draftId);
        addCheck(label + ".created", true, out.draftId);
        setState(draftKey, out.draftId);

        // generate (retryable errors only, fresh requestIds after the first)
        boolean genAccepted = false;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS && !genAccepted; attempt++) {
            String req = attempt == 1 ? genReq : genReq + "-r" + attempt;
            try {
                sendStudioAction(new BlockStudioActionsV2.GenerateV2Action(
                        req, out.draftId, 0L, 0L, prompt));
            } catch (IOException ex) {
                markDead(stageError(label + " generate send", ex));
                break;
            }
            Object resp = awaitResponse(req, label + " generate");
            if (resp instanceof BlockWireMessagesV2.DraftStateMessage) {
                genAccepted = true;
            } else if (resp instanceof BlockWireMessagesV2.StudioErrorMessage err) {
                if (isRetryable(err.error()) && attempt < MAX_ATTEMPTS) {
                    settlePump(RETRY_DELAY_MS, label + " generate retry");
                    continue;
                }
                addError(label + " generate studio_error: " + err.error().name()
                        + "/" + err.detail());
                break;
            } else {
                if (resp == null) {
                    addError(label + " generate: no response");
                } else {
                    addError(label + " generate unexpected response: "
                            + resp.getClass().getSimpleName());
                }
                break;
            }
        }
        addCheck(label + ".generateAccepted", genAccepted, Boolean.valueOf(genAccepted));
        if (!genAccepted) {
            return null;
        }

        List<AssetInfo> afterGen = pollAssetInfos(out.draftId, 1, label + " generate png");
        out.firstAssetShas = shaNames(afterGen);
        dObs.put("firstAssetShas", new ArrayList<>(out.firstAssetShas));
        boolean genAssets = !afterGen.isEmpty();
        addCheck(label + ".generateAssets", genAssets, new ArrayList<>(out.firstAssetShas));
        if (!genAssets) {
            addError(label + " generate: no draft PNG appeared");
            return null;
        }
        settlePump(APPLY_SETTLE_MS, label + " generate settle");

        // edit_region UP (retryable, latest observed state)
        boolean editAccepted = false;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS && !editAccepted; attempt++) {
            BlockWireMessagesV2.DraftStateMessage base = latestDraftById.get(out.draftId);
            if (base == null) {
                addError(label + " edit_region: no draft_state observed");
                break;
            }
            String req = attempt == 1 ? editReq : editReq + "-r" + attempt;
            try {
                sendStudioAction(new BlockStudioActionsV2.EditRegionV2Action(
                        req, out.draftId, base.displayRev(), base.processingGen(),
                        BlockFace6.UP, 0, 0, 15, 15));
            } catch (IOException ex) {
                markDead(stageError(label + " edit send", ex));
                break;
            }
            Object resp = awaitResponse(req, label + " edit_region");
            if (resp instanceof BlockWireMessagesV2.DraftStateMessage) {
                editAccepted = true;
            } else if (resp instanceof BlockWireMessagesV2.StudioErrorMessage err) {
                if (isRetryable(err.error()) && attempt < MAX_ATTEMPTS) {
                    settlePump(RETRY_DELAY_MS, label + " edit retry");
                    continue;
                }
                addError(label + " edit_region studio_error: " + err.error().name()
                        + "/" + err.detail());
                break;
            } else {
                if (resp == null) {
                    addError(label + " edit_region: no response");
                } else {
                    addError(label + " edit_region unexpected response: "
                            + resp.getClass().getSimpleName());
                }
                break;
            }
        }
        addCheck(label + ".editAccepted", editAccepted, Boolean.valueOf(editAccepted));
        if (!editAccepted) {
            return null;
        }

        List<AssetInfo> afterEdit = pollAssetInfos(out.draftId, 2, label + " edit png");
        out.assetShas = shaNames(afterEdit);
        dObs.put("assetShas", new ArrayList<>(out.assetShas));
        boolean editAssets = out.assetShas.size() >= 2;
        addCheck(label + ".editAssetsDistinct2", editAssets, new ArrayList<>(out.assetShas));
        if (!editAssets) {
            addError(label + " edit_region: fewer than 2 distinct draft PNGs appeared");
            return null;
        }
        settlePump(APPLY_SETTLE_MS, label + " edit settle");

        // Determine the current sha if confidently possible; null is acceptable
        // (the probe OBSERVE merges the authoritative DB texture_sha256 later).
        ShaDetermination shaDet = determineCurrentSha(out.draftId, afterGen, afterEdit);
        out.sha = shaDet.sha;
        out.shaSource = shaDet.source;
        dObs.put("sha", shaDet.sha);
        dObs.put("shaSource", shaDet.source);
        dObs.put("shaCandidates", new ArrayList<>(shaDet.candidates));
        addCheck(label + ".shaAttempted", true,
                shaDet.sha != null ? shaDet.sha + " via " + shaDet.source
                        : "unknown (candidates=" + shaDet.candidates + ")");

        // request_quote REGISTER_PAID (retryable, Baseline baseRev logic)
        BlockWireMessagesV2.DraftStateMessage quoteBase = latestDraftById.get(out.draftId);
        if (quoteBase == null) {
            addError(label + " request_quote: no draft_state observed after edit");
            addCheck(label + ".quoteReceived", false, "no draft_state");
            return null;
        }
        BlockWireMessagesV2.OrderQuoteMessage quote = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS && quote == null; attempt++) {
            String req = attempt == 1 ? quoteReq : quoteReq + "-r" + attempt;
            long baseRev;
            if (attempt <= 1) {
                baseRev = quoteBase.displayRev();
            } else {
                BlockWireMessagesV2.DraftStateMessage latest = latestDraftById.get(out.draftId);
                if (latest != null && latest != quoteBase) {
                    baseRev = latest.displayRev();
                } else if (!out.assetShas.isEmpty()) {
                    baseRev = (long) (out.assetShas.size() - 1);
                } else {
                    baseRev = quoteBase.displayRev();
                }
            }
            try {
                sendStudioAction(new BlockStudioActionsV2.RequestQuoteAction(
                        req, BlockOrderKind.REGISTER_PAID, baseRev,
                        out.draftId, Long.valueOf(quoteBase.processingGen()), null));
            } catch (IOException ex) {
                markDead(stageError(label + " quote send", ex));
                break;
            }
            Object resp = awaitResponse(req, label + " request_quote");
            if (resp instanceof BlockWireMessagesV2.OrderQuoteMessage q) {
                quote = q;
            } else if (resp instanceof BlockWireMessagesV2.StudioErrorMessage err) {
                if (isRetryable(err.error()) && attempt < MAX_ATTEMPTS) {
                    settlePump(RETRY_DELAY_MS, label + " quote retry");
                    continue;
                }
                addError(label + " request_quote studio_error: " + err.error().name()
                        + "/" + err.detail());
                break;
            } else {
                if (resp == null) {
                    addError(label + " request_quote: no response");
                } else {
                    addError(label + " request_quote unexpected: "
                            + resp.getClass().getSimpleName());
                }
                break;
            }
        }
        addCheck(label + ".quoteReceived", quote != null,
                quote == null ? "no order_quote" : quoteEntry(quote));
        if (quote == null) {
            return null;
        }
        out.defId = quote.targetBlockDefId();
        out.quoteId = quote.quoteId();
        dObs.put("quote", quoteEntry(quote));
        setState(defKey, out.defId);
        setState(quoteKey, out.quoteId);

        // confirm_order -> order_result (PAID_PENDING_DELIVERY expected for REGISTER_PAID)
        Object confirmResp;
        try {
            sendStudioAction(new BlockStudioActionsV2.ConfirmOrderAction(
                    confirmReq, quote.quoteId(), quote.termsFingerprint()));
        } catch (IOException ex) {
            markDead(stageError(label + " confirm send", ex));
            addCheck(label + ".confirmResult", false, describe(ex));
            return null;
        }
        confirmResp = awaitResponse(confirmReq, label + " confirm_order");
        if (!(confirmResp instanceof BlockWireMessagesV2.OrderResultMessage result)) {
            addCheck(label + ".confirmResult", false, describeResponse(confirmResp));
            if (confirmResp == null) {
                addError(label + " confirm_order: no response");
            }
            return null;
        }
        out.orderId = result.orderId();
        out.orderStatus = result.orderStatus().name();
        dObs.put("orderId", out.orderId);
        dObs.put("orderStatus", out.orderStatus);
        addCheck(label + ".confirmResult", true, out.orderId + "/" + out.orderStatus);
        boolean statusOk = "PAID_PENDING_DELIVERY".equals(out.orderStatus);
        addCheck(label + ".confirmStatusPaidPendingDelivery", statusOk, out.orderStatus);
        setState(orderKey, out.orderId);
        if (!statusOk) {
            addError(label + " confirm_order unexpected status: " + out.orderStatus);
            return null;
        }

        // claim_order (success = no studio_error within the window)
        boolean claimOk = sendNoErrorAction(new BlockStudioActionsV2.ClaimOrderAction(
                claimReq, out.orderId), APPLY_SETTLE_MS, label + ".claim");
        if (!claimOk) {
            return null;
        }

        setState(revKey, Long.valueOf(0L));
        if (out.sha != null) {
            setState(shaKey, out.sha);
        }
        // Unknown sha: leave any existing state key untouched (the probe
        // OBSERVE may merge the authoritative DB value afterwards).
        dObs.put("defId", out.defId);
        dObs.put("revision", Long.valueOf(0L));
        return out;
    }

    private void runBuyerFree() {
        Map<String, Object> obs = entry();
        observed.put("buyerFree", obs);
        String def1 = stateStringNonBlank("def1Id");
        long rev = stateRevisionOrDefault(5L, obs);
        obs.put("def1Id", def1);
        obs.put("def1Revision", Long.valueOf(rev));

        // CATALOG_BUY_PAID must be refused closed.
        BlockWireMessagesV2.StudioErrorMessage paidErr = sendAwaitError(
                new BlockStudioActionsV2.RequestQuoteAction(
                        "p3-buyer-paid1", BlockOrderKind.CATALOG_BUY_PAID, rev, null, null, def1),
                "buyer.catalogBuyPaid");
        boolean paidOk = paidErr != null
                && paidErr.error() == CustomBlockErrorCode.FORBIDDEN
                && "PAID_CATALOG_HOLD_DISABLED_UNPROVED".equals(paidErr.detail());
        obs.put("catalogBuyPaidError", paidErr == null ? null
                : paidErr.error().name() + "/" + paidErr.detail());
        addCheck("buyer.catalogBuyPaidRejected", paidOk,
                paidErr == null ? "no studio_error" : paidErr.error().name() + "/" + paidErr.detail());
        if (!paidOk) {
            addError("buyer CATALOG_BUY_PAID was not refused as expected");
            return;
        }

        // CATALOG_BUY_FREE quote.
        Object resp;
        try {
            sendStudioAction(new BlockStudioActionsV2.RequestQuoteAction(
                    "p3-buyer-free1", BlockOrderKind.CATALOG_BUY_FREE, rev, null, null, def1));
        } catch (IOException ex) {
            markDead(stageError("buyer free quote send", ex));
            addCheck("buyer.catalogBuyFreeQuote", false, describe(ex));
            return;
        }
        resp = awaitResponse("p3-buyer-free1", "buyer CATALOG_BUY_FREE quote");
        if (!(resp instanceof BlockWireMessagesV2.OrderQuoteMessage quote)) {
            addCheck("buyer.catalogBuyFreeQuote", false, describeResponse(resp));
            if (resp == null) {
                addError("buyer CATALOG_BUY_FREE quote: no response");
            }
            return;
        }
        obs.put("freeQuote", quoteEntry(quote));
        boolean quoteOk = quote.orderKind() == BlockOrderKind.CATALOG_BUY_FREE
                && def1.equals(quote.targetBlockDefId())
                && quote.expectedRevision() == rev
                && quote.amountMinor() == 0L
                && quote.baseMaterialKey() == null
                && quote.baseMaterialCount() == 0
                && "EXPLICIT_CLAIM_ONLY".equals(quote.deliveryMode());
        addCheck("buyer.catalogBuyFreeQuote", quoteOk, quoteEntry(quote));
        if (!quoteOk) {
            addError("buyer CATALOG_BUY_FREE quote fields mismatch");
            return;
        }
        setState("freeQuoteId", quote.quoteId());

        // confirm -> CREATED
        BlockWireMessagesV2.OrderResultMessage result = sendConfirm(
                "p3-buyer-confirm1", quote, "buyer.confirm");
        if (result == null) {
            return;
        }
        obs.put("freeOrderId", result.orderId());
        obs.put("freeOrderStatus", result.orderStatus().name());
        boolean created = "CREATED".equals(result.orderStatus().name());
        addCheck("buyer.confirmCreated", created, result.orderStatus().name());
        setState("freeOrderId", result.orderId());
        setState("def1Revision", Long.valueOf(rev));
        if (!created) {
            addError("buyer confirm_order unexpected status: " + result.orderStatus().name());
            return;
        }

        // claim (error absence + 1500ms)
        sendNoErrorAction(new BlockStudioActionsV2.ClaimOrderAction(
                "p3-buyer-claim1", result.orderId()), APPLY_SETTLE_MS, "buyer.claim");
    }

    private void runMaterialOrder() {
        Map<String, Object> obs = entry();
        observed.put("materialOrder", obs);
        String def1 = stateStringNonBlank("def1Id");
        long rev = stateRevisionOrDefault(5L, obs);
        String materialOrderId = stateStringOrNull("materialOrderId");
        obs.put("def1Id", def1);
        obs.put("def1Revision", Long.valueOf(rev));
        obs.put("priorMaterialOrderId", materialOrderId);

        Object resp;
        try {
            sendStudioAction(new BlockStudioActionsV2.RequestQuoteAction(
                    "p3-material-quote1", BlockOrderKind.MASS_PRODUCE_MATERIAL, rev,
                    null, null, def1));
        } catch (IOException ex) {
            markDead(stageError("material quote send", ex));
            addCheck("material.quoteReceived", false, describe(ex));
            return;
        }
        resp = awaitResponse("p3-material-quote1", "material quote");
        if (!(resp instanceof BlockWireMessagesV2.OrderQuoteMessage quote)) {
            addCheck("material.quoteReceived", false, describeResponse(resp));
            if (resp == null) {
                addError("material quote: no response");
            }
            return;
        }
        obs.put("materialQuote", quoteEntry(quote));
        boolean fieldsOk = quote.baseMaterialKey() != null && !quote.baseMaterialKey().isBlank()
                && quote.baseMaterialCount() == 64
                && quote.amountMinor() == 0L
                && quote.quantity() == 64
                && "EXPLICIT_CLAIM_ONLY".equals(quote.deliveryMode())
                && quote.expectedRevision() == rev
                && quote.orderKind() == BlockOrderKind.MASS_PRODUCE_MATERIAL
                && def1.equals(quote.targetBlockDefId());
        addCheck("material.quoteReceived", fieldsOk, quoteEntry(quote));
        if (!fieldsOk) {
            addError("material quote fields mismatch");
            return;
        }
        setState("materialQuoteId", quote.quoteId());
        setState("baseMaterialKey", quote.baseMaterialKey());

        BlockWireMessagesV2.OrderResultMessage result = sendConfirm(
                "p3-material-confirm1", quote, "material.confirm");
        if (result == null) {
            return;
        }
        obs.put("materialOrderId", result.orderId());
        obs.put("materialOrderStatus", result.orderStatus().name());
        boolean created = "CREATED".equals(result.orderStatus().name());
        addCheck("material.confirmCreated", created, result.orderStatus().name());
        setState("materialOrderId", result.orderId());
        if (!created) {
            addError("material confirm_order unexpected status: " + result.orderStatus().name());
            return;
        }

        // delete_block must be refused while a non-terminal order exists.
        BlockWireMessagesV2.StudioErrorMessage deny = sendAwaitError(
                new BlockStudioActionsV2.DeleteBlockAction("p3-material-delete-deny1", def1, rev),
                "material.deleteDenied");
        boolean denyOk = deny != null;
        obs.put("deleteDenyError", deny == null ? null : deny.error().name());
        obs.put("deleteDenyDetail", deny == null ? null : deny.detail());
        addCheck("material.deleteRejected", denyOk,
                deny == null ? "no studio_error" : deny.error().name() + "/" + deny.detail());
        if (!denyOk) {
            addError("material delete_block was not rejected (no studio_error)");
        }
    }

    private void runUnpublishClaim() {
        Map<String, Object> obs = entry();
        observed.put("unpublishClaim", obs);
        String def1 = stateStringNonBlank("def1Id");
        long rev = stateRevisionOrDefault(5L, obs);
        String materialOrderId = stateStringNonBlank("materialOrderId");
        obs.put("def1Id", def1);
        obs.put("materialOrderId", materialOrderId);

        if (!sendNoErrorAction(new BlockStudioActionsV2.UnpublishBlockAction(
                "p3-unpublish-claim1", def1, rev), NO_ERROR_WAIT_MS, "unpublishClaim.unpublish")) {
            return;
        }
        long newRev = rev + 1L;
        setState("def1Revision", Long.valueOf(newRev));
        obs.put("def1RevisionAfterUnpublish", Long.valueOf(newRev));

        // Optional runner synchronization (P3-GIVE-MATERIALS needs us online):
        // write the claim-ready JSON, then hold the connection until give-done.
        if (claimReadyFile != null) {
            try {
                Map<String, Object> ready = entry(
                        "schema", READY_SCHEMA,
                        "mode", MODE_UNPUBLISH_CLAIM,
                        "completed", Boolean.FALSE,
                        "username", username,
                        "runId", runId,
                        "runExecutionId", runExecutionId,
                        "def1Id", def1,
                        "def1Revision", Long.valueOf(newRev),
                        "revision", Long.valueOf(newRev),
                        "materialOrderId", materialOrderId,
                        "configurationCompleted", Boolean.valueOf(configurationCompleted),
                        "playEntered", Boolean.valueOf(playEntered),
                        "blocksServerHelloReceived", Boolean.valueOf(blocksServerHelloReceived),
                        "blocksNegotiatedCaps", new ArrayList<>(negotiatedCapsList),
                        "errors", new ArrayList<>(errors));
                writeJsonAtomic(claimReadyFile, ready);
                addCheck("unpublishClaim.claimReadyWritten", true, claimReadyFile.getFileName().toString());
            } catch (IOException ex) {
                addCheck("unpublishClaim.claimReadyWritten", false, describe(ex));
                addError("failed to write claim-ready file: " + describe(ex));
                return;
            }
        }
        if (giveDoneFile != null) {
            boolean appeared = waitForFile(giveDoneFile, "unpublishClaim give-done wait");
            obs.put("giveDoneSeen", Boolean.valueOf(appeared));
            addCheck("unpublishClaim.giveMaterialsWaited", appeared,
                    appeared ? "give-done file appeared" : "give-done file did not appear");
            if (!appeared) {
                return;
            }
        }

        boolean claimOk = sendNoErrorAction(new BlockStudioActionsV2.ClaimOrderAction(
                "p3-claim-material1", materialOrderId),
                2_500L, "unpublishClaim.claim");
        long claimedMs = System.currentTimeMillis();
        obs.put("claimedAtEpochSec", Long.valueOf(claimedMs / 1000L));
        obs.put("claimedAtEpochMillis", Long.valueOf(claimedMs));
        obs.put("claimedAt", Long.valueOf(claimedMs / 1000L));
        if (claimOk) {
            obs.put("claimOrderId", materialOrderId);
        }
    }

    private void runHoldSync() {
        Map<String, Object> obs = entry();
        observed.put("holdSync", obs);
        // Re-read state at start-up (probe may have merged authoritative sha1).
        String sha1 = stateStringOrNull("sha1");
        obs.put("sha1", sha1);
        if (sha1 == null || !SHA_PATTERN.matcher(sha1).matches()) {
            String msg = "hold-sync requires a valid state sha1 (64 lowercase hex), got: "
                    + (sha1 == null ? "null" : "invalid");
            addCheck("holdSync.sha1Present", false, msg);
            addError(msg);
            return;
        }
        addCheck("holdSync.sha1Present", true, sha1);

        // Initial subscription snapshot: wait for the placed chunk (0,0),
        // assemble/apply it, and ACK (auto-ACK on completion). Resync must be
        // requested against this session's (0,0) subscriptionEpoch afterwards.
        boolean anySnapshot = waitUntil(() -> findCompletedChunk00() != null,
                SNAPSHOT_STAGE_TIMEOUT_MS, "holdSync initial chunk00 snapshot");
        SnapshotTuple initial = pickInitialSnapshot();
        boolean initialOk = anySnapshot && initial != null
                && initial.chunkX == 0 && initial.chunkZ == 0;
        obs.put("initialSnapshot", initial == null ? null : initial.toEntry());
        if (initial != null) {
            obs.put("initialSubscriptionEpoch", Long.valueOf(initial.subscriptionEpoch));
            obs.put("initialChunkGen", Long.valueOf(initial.chunkGen));
            obs.put("initialSeq", Long.valueOf(initial.seq));
            obs.put("initialContentVersion", Long.valueOf(initial.contentVersion));
            obs.put("initialTotalParts", Long.valueOf(initial.totalParts));
        }
        addCheck("holdSync.initialSnapshotReceived", initialOk,
                initial == null ? "none" : initial.toEntry());
        if (!initialOk) {
            addError("hold-sync: no completed initial chunk_snapshot_part within timeout");
            return;
        }
        if (!initial.ackSent) {
            try {
                ensureAck(initial);
            } catch (IOException ex) {
                markDead(stageError("holdSync initial ack send", ex));
            }
        }
        obs.put("initialAckRequestId", initial.ackRequestId);
        obs.put("initialAckSent", Boolean.valueOf(initial.ackSent));
        addCheck("holdSync.initialAckSent", initial.ackSent, initial.ackRequestId);
        if (!initial.ackSent) {
            return;
        }
        boolean initialContentApplied = initial.contentApplied
                && initial.appliedBlockCount == initial.blockCount
                && initial.appliedContentHash != null && !initial.appliedContentHash.isBlank();
        obs.put("initialAppliedBlockCount", Long.valueOf(initial.appliedBlockCount));
        obs.put("initialAppliedContentHash", initial.appliedContentHash);
        addCheck("holdSync.initialSnapshotContentApplied", initialContentApplied, initial.toEntry());
        if (!initialContentApplied) {
            addError("hold-sync: initial chunk snapshot content was not applied/verified");
            return;
        }
        BlockWireMessagesV2.StudioErrorMessage initialAckError = observeAckNoError(
                initial.ackRequestId, INITIAL_ACK_NO_ERROR_WAIT_MS, "holdSync initial ack error window");
        boolean initialAckNoError = initialAckError == null && !dead && !disconnectReceived;
        obs.put("initialAckError", initialAckError == null ? null
                : initialAckError.error().name() + "/" + initialAckError.detail());
        addCheck("holdSync.initialAckNoError", initialAckNoError, initialAckError == null
                ? "absent within " + INITIAL_ACK_NO_ERROR_WAIT_MS + "ms"
                : initialAckError.error().name() + "/" + initialAckError.detail());
        if (!initialAckNoError) {
            addError("hold-sync: initial snapshot ACK was rejected with a studio_error");
            return;
        }

        // Ready file for the runner.
        try {
            writeReadyFile();
            addCheck("holdSync.readyWritten", readyWritten, Boolean.valueOf(readyWritten));
        } catch (IOException ex) {
            addCheck("holdSync.readyWritten", false, describe(ex));
            addError("hold-sync failed to write ready file: " + describe(ex));
            return;
        }
        if (!readyWritten) {
            return;
        }

        // Wait for the runner's go signal (physical changes happen meanwhile).
        boolean go = waitForFile(goFile, "holdSync go-file wait");
        obs.put("goSeen", Boolean.valueOf(go));
        addCheck("holdSync.goSeen", go, Boolean.valueOf(go));
        if (!go) {
            return;
        }

        // Extended resync against the initial tuple.
        String resyncReq = "p3-resync-1";
        long resyncSentNanos = System.nanoTime();
        try {
            sendStudioAction(new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                    resyncReq, initial.worldKey, initial.chunkX, initial.chunkZ,
                    initial.chunkGen, initial.subscriptionEpoch, false,
                    null, Long.valueOf(initial.contentVersion), Long.valueOf(initial.seq)));
        } catch (IOException ex) {
            markDead(stageError("holdSync resync send", ex));
            addCheck("holdSync.resyncSent", false, describe(ex));
            return;
        }
        addCheck("holdSync.resyncSent", true, resyncReq);
        obs.put("resyncRequestId", resyncReq);

        // Recovered snapshot: completed after the resync, new seq, increased version.
        SnapshotTuple recovered = null;
        long waitEnd = Math.min(System.nanoTime() + SNAPSHOT_STAGE_TIMEOUT_MS * 1_000_000L, deadlineNanos);
        while (System.nanoTime() < waitEnd && recovered == null) {
            recovered = findRecoveredSnapshot(initial, resyncSentNanos);
            if (recovered != null) {
                break;
            }
            if (dead || disconnectReceived) {
                break;
            }
            pumpOnce(100L, "holdSync recovered snapshot");
        }
        if (recovered == null) {
            addCheck("holdSync.resyncSnapshotReceived", false, "none");
            addError("hold-sync: no recovered chunk_snapshot_part after resync");
            return;
        }
        if (!recovered.ackSent) {
            try {
                ensureAck(recovered);
            } catch (IOException ex) {
                markDead(stageError("holdSync recovered ack send", ex));
            }
        }
        boolean versionIncreased = recovered.contentVersion > initial.contentVersion;
        obs.put("recoveredSnapshot", recovered.toEntry());
        obs.put("totalParts", Long.valueOf(recovered.totalParts));
        obs.put("initialTuple", initial.toEntry());
        obs.put("recoveredTuple", recovered.toEntry());
        obs.put("contentVersionIncreased", Boolean.valueOf(versionIncreased));
        obs.put("recoveredAckRequestId", recovered.ackRequestId);
        obs.put("ackSent", Boolean.valueOf(recovered.ackSent));
        addCheck("holdSync.resyncSnapshotReceived", recovered.totalParts >= 1
                && !sameTuple(recovered, initial), recovered.toEntry());
        addCheck("holdSync.contentVersionIncreased", versionIncreased,
                initial.contentVersion + "->" + recovered.contentVersion);
        boolean recoveredContentApplied = recovered.contentApplied
                && recovered.appliedBlockCount == recovered.blockCount
                && recovered.appliedBlockCount > 0
                && recovered.contentVersion > 0
                && recovered.appliedContentHash != null && !recovered.appliedContentHash.isBlank();
        obs.put("recoveredAppliedBlockCount", Long.valueOf(recovered.appliedBlockCount));
        obs.put("recoveredAppliedContentHash", recovered.appliedContentHash);
        addCheck("holdSync.recoveredSnapshotContentApplied", recoveredContentApplied, recovered.toEntry());
        addCheck("holdSync.recoveredAckSent", recovered.ackSent, recovered.ackRequestId);
        if (!recovered.ackSent) {
            return;
        }
        if (!recoveredContentApplied) {
            addError("hold-sync: recovered chunk snapshot content was not applied/verified or is empty");
            return;
        }

        // ACK rejection (WIRE_RESYNC_REQUIRED) must be absent; observe a window.
        boolean ackRejected = false;
        long ackWindowEnd = System.nanoTime() + NO_ERROR_WAIT_MS * 1_000_000L;
        while (System.nanoTime() < ackWindowEnd && !dead && !disconnectReceived) {
            if (findError(recovered.ackRequestId) != null) {
                ackRejected = true;
                break;
            }
            pumpOnce(100L, "holdSync ack error window");
        }
        BlockWireMessagesV2.StudioErrorMessage resyncErr = findError(resyncReq);
        boolean noAckError = !ackRejected && resyncErr == null && findError(recovered.ackRequestId) == null;
        obs.put("ackRejected", Boolean.valueOf(ackRejected));
        obs.put("resyncRequestError", resyncErr == null ? null
                : resyncErr.error().name() + "/" + resyncErr.detail());
        addCheck("holdSync.ackNoWireResyncError", noAckError,
                ackRejected ? "ack rejected" : (resyncErr == null ? "absent" : resyncErr.error().name()));
        if (!noAckError) {
            addError("hold-sync: resync/ack was rejected with a studio_error");
            return;
        }

        // Resync-done file for the runner.
        if (resyncDoneFile != null) {
            try {
                Map<String, Object> done = entry(
                        "schema", "b233b-p3-wire-resync/v1",
                        "mode", MODE_HOLD_SYNC,
                        "completed", Boolean.FALSE,
                        "stage", "resync-done",
                        "username", username,
                        "runId", runId,
                        "runExecutionId", runExecutionId,
                        "totalParts", Long.valueOf(recovered.totalParts),
                        "initial", initial.toEntry(),
                        "recovered", recovered.toEntry(),
                        "initialTuple", initial.toEntry(),
                        "recoveredTuple", recovered.toEntry(),
                        "contentVersionIncreased", Boolean.valueOf(versionIncreased),
                        "ackSent", Boolean.valueOf(recovered.ackSent),
                        "ackRequestId", recovered.ackRequestId,
                        "resyncRequestId", resyncReq);
                writeJsonAtomic(resyncDoneFile, done);
                obs.put("resyncDoneWritten", Boolean.TRUE);
            } catch (IOException ex) {
                addError("hold-sync failed to write resync-done file: " + describe(ex));
                return;
            }
        }

        // Token refresh + verification (token value never reported).
        ConfigSecrets secrets = loadConfigSecrets();
        boolean configOk = secrets != null && secrets.masterSecret != null
                && !secrets.masterSecret.isBlank()
                && secrets.deploymentId != null && !secrets.deploymentId.isBlank();
        obs.put("configLoaded", Boolean.valueOf(configOk));
        addCheck("holdSync.tokenConfigLoaded", configOk, Boolean.valueOf(configOk));
        if (!configOk) {
            addError("hold-sync: FuguBlocks config missing texture-token-master-secret/deployment-id");
            return;
        }
        String tokenReq = "p3-token-refresh1";
        long tokenSentNanos = System.nanoTime();
        try {
            sendStudioAction(new BlockStudioActionsV2.RequestTokenRefreshAction(
                    tokenReq, BlockTextureTokenFormat.SCOPE_WORLD, sha1, "p3-world-ref-1", null));
        } catch (IOException ex) {
            markDead(stageError("holdSync token refresh send", ex));
            addCheck("holdSync.tokenGrantReceived", false, describe(ex));
            return;
        }
        TokenGrantRecord grantRecord = null;
        BlockWireMessagesV2.TokenGrantEntry grantEntry = null;
        long tokenWaitEnd = Math.min(System.nanoTime() + RESPONSE_TIMEOUT_MS * 1_000_000L, deadlineNanos);
        while (System.nanoTime() < tokenWaitEnd && grantEntry == null) {
            grantRecord = findTokenGrant(tokenSentNanos, BlockTextureTokenFormat.SCOPE_WORLD, sha1);
            if (grantRecord != null) {
                grantEntry = grantRecord.entry;
                break;
            }
            if (dead || disconnectReceived || findError(tokenReq) != null) {
                break;
            }
            pumpOnce(100L, "holdSync token grant");
        }
        if (grantEntry == null) {
            BlockWireMessagesV2.StudioErrorMessage tokenErr = findError(tokenReq);
            obs.put("tokenRefreshError", tokenErr == null ? null
                    : tokenErr.error().name() + "/" + tokenErr.detail());
            addCheck("holdSync.tokenGrantReceived", false,
                    tokenErr == null ? "no token_grant" : tokenErr.error().name());
            addError("hold-sync: no world token_grant for sha1 after token refresh");
            return;
        }
        int tokenBytes = grantEntry.token().getBytes(StandardCharsets.UTF_8).length;
        obs.put("tokenGrantCount", Long.valueOf(countGrantsAt(grantRecord.receivedNanos)));
        obs.put("tokenScope", grantEntry.scope());
        obs.put("tokenSha256", grantEntry.sha256());
        obs.put("tokenExpiresEpochSec", Long.valueOf(grantEntry.expiresEpochSec()));
        obs.put("tokenUtf8Bytes", Long.valueOf(tokenBytes));
        obs.put("tokenGrantReceived", Boolean.TRUE);
        addCheck("holdSync.tokenGrantReceived", true,
                "scope=" + grantEntry.scope() + " sha=" + grantEntry.sha256()
                        + " exp=" + grantEntry.expiresEpochSec());
        boolean grantFieldsOk = BlockTextureTokenFormat.SCOPE_WORLD.equals(grantEntry.scope())
                && sha1.equals(grantEntry.sha256())
                && tokenBytes <= BlockTextureTokenFormat.MAX_TOKEN_GRANT_TOKEN_BYTES
                && tokenBytes > 0;
        addCheck("holdSync.tokenGrantFields", grantFieldsOk,
                "bytes=" + tokenBytes + " scope=" + grantEntry.scope());

        long nowSec = System.currentTimeMillis() / 1000L;
        BlockTextureTokenFormat.Result verify = BlockTextureTokenFormat.verify(
                secrets.masterSecret, grantEntry.token(), secrets.deploymentId,
                BlockTextureTokenFormat.SCOPE_WORLD, "", sha1, nowSec);
        boolean valid = verify != null && verify.ok();
        String verifyError = verify == null ? "null-result"
                : verify.error().map(String::valueOf).orElse(null);
        String claimsScope = null;
        String claimsSha = null;
        Long claimsExp = null;
        if (valid && verify.claims().isPresent()) {
            BlockTextureTokenFormat.Claims c = verify.claims().get();
            claimsScope = c.scope();
            claimsSha = c.sha256();
            claimsExp = Long.valueOf(c.exp());
        }
        obs.put("tokenValid", Boolean.valueOf(valid));
        obs.put("tokenVerified", Boolean.valueOf(valid));
        obs.put("tokenVerifyError", verifyError);
        obs.put("tokenVerifiedScope", claimsScope);
        obs.put("tokenVerifiedSha256", claimsSha);
        obs.put("tokenVerifiedExp", claimsExp);
        addCheck("holdSync.tokenVerified", valid && grantFieldsOk,
                "valid=" + valid + " error=" + verifyError);

        if (tokenDoneFile != null) {
            try {
                Map<String, Object> done = entry(
                        "schema", "b233b-p3-wire-token/v1",
                        "mode", MODE_HOLD_SYNC,
                        "completed", Boolean.valueOf(valid),
                        "valid", Boolean.valueOf(valid),
                        "scope", grantEntry.scope(),
                        "sha", grantEntry.sha256(),
                        "sha256", grantEntry.sha256(),
                        "exp", Long.valueOf(grantEntry.expiresEpochSec()),
                        "expiresEpochSec", Long.valueOf(grantEntry.expiresEpochSec()),
                        "tokenUtf8Bytes", Long.valueOf(tokenBytes),
                        "grantCount", Long.valueOf(countGrantsAt(grantRecord.receivedNanos)),
                        "tokenRef", "p3-world-ref-1",
                        "verifyError", verifyError,
                        "claimsScope", claimsScope,
                        "claimsSha256", claimsSha,
                        "claimsExp", claimsExp);
                writeJsonAtomic(tokenDoneFile, done);
                obs.put("tokenDoneWritten", Boolean.TRUE);
            } catch (IOException ex) {
                addError("hold-sync failed to write token-done file: " + describe(ex));
                return;
            }
        }
        if (!valid || !grantFieldsOk) {
            addError("hold-sync: token verification failed (error=" + verifyError + ")");
            return;
        }

        // Hold the connection until the runner releases us.
        boolean released = waitForFile(releaseFile, "holdSync release wait");
        releaseSeen = released;
        obs.put("releaseSeen", Boolean.valueOf(released));
        addCheck("holdSync.releaseSeen", released, Boolean.valueOf(released));
    }

    private void runDeleteGeneral() {
        Map<String, Object> obs = entry();
        observed.put("deleteGeneral", obs);
        String def1 = stateStringNonBlank("def1Id");
        long rev = stateRevisionOrDefault(6L, obs);
        obs.put("def1Id", def1);
        obs.put("def1Revision", Long.valueOf(rev));
        boolean ok = sendNoErrorAction(new BlockStudioActionsV2.DeleteBlockAction(
                "p3-delete-general1", def1, rev), NO_ERROR_WAIT_MS, "deleteGeneral.delete");
        if (ok) {
            long newRev = rev + 1L;
            setState("def1Revision", Long.valueOf(newRev));
            obs.put("def1RevisionAfterDelete", Long.valueOf(newRev));
            setState("deletedGeneral", Boolean.TRUE);
        }
    }

    private void runHoldOnline() {
        Map<String, Object> obs = entry();
        observed.put("holdOnline", obs);
        // Brief bounded wait so ready can reflect the selected snapshot
        // (chunk 0,0 preferred, else first existing) and gate on its ACK
        // when present. Absence within the window does not fail hold-online
        // and must not hang waiting for a snapshot.
        boolean waitedForChunk00 = waitUntil(() -> findCompletedChunk00() != null,
                HOLD_ONLINE_SNAPSHOT_WAIT_MS, "holdOnline initial snapshot");
        SnapshotTuple initialSelected = pickInitialSnapshot();
        obs.put("initialSnapshotWaitObserved", Boolean.valueOf(waitedForChunk00 && initialSelected != null));
        obs.put("initialSnapshot", initialSelected == null ? null : initialSelected.toEntry());
        if (initialSelected != null) {
            if (!initialSelected.ackSent) {
                try {
                    ensureAck(initialSelected);
                } catch (IOException ex) {
                    markDead(stageError("holdOnline initial ack send", ex));
                    addCheck("holdOnline.initialAckSent", false, describe(ex));
                    return;
                }
            }
            obs.put("initialAckRequestId", initialSelected.ackRequestId);
            obs.put("initialAckSent", Boolean.valueOf(initialSelected.ackSent));
            addCheck("holdOnline.initialAckSent", initialSelected.ackSent, initialSelected.ackRequestId);
            if (!initialSelected.ackSent) {
                return;
            }
            boolean initialContentApplied = initialSelected.contentApplied
                    && initialSelected.appliedBlockCount == initialSelected.blockCount
                    && initialSelected.appliedContentHash != null
                    && !initialSelected.appliedContentHash.isBlank();
            obs.put("initialAppliedBlockCount", Long.valueOf(initialSelected.appliedBlockCount));
            obs.put("initialAppliedContentHash", initialSelected.appliedContentHash);
            addCheck("holdOnline.initialSnapshotContentApplied", initialContentApplied,
                    initialSelected.toEntry());
            if (!initialContentApplied) {
                addError("hold-online: initial snapshot content was not applied/verified");
                return;
            }
            BlockWireMessagesV2.StudioErrorMessage initialAckError = observeAckNoError(
                    initialSelected.ackRequestId, INITIAL_ACK_NO_ERROR_WAIT_MS,
                    "holdOnline initial ack error window");
            boolean initialAckNoError = initialAckError == null && !dead && !disconnectReceived;
            obs.put("initialAckError", initialAckError == null ? null
                    : initialAckError.error().name() + "/" + initialAckError.detail());
            addCheck("holdOnline.initialAckNoError", initialAckNoError, initialAckError == null
                    ? "absent within " + INITIAL_ACK_NO_ERROR_WAIT_MS + "ms"
                    : initialAckError.error().name() + "/" + initialAckError.detail());
            if (!initialAckNoError) {
                addError("hold-online: initial snapshot ACK was rejected with a studio_error");
                return;
            }
        } else {
            obs.put("initialSnapshotPending", Boolean.TRUE);
        }
        try {
            writeReadyFile();
        } catch (IOException ex) {
            addCheck("holdOnline.readyWritten", false, describe(ex));
            addError("hold-online failed to write ready file: " + describe(ex));
            return;
        }
        addCheck("holdOnline.readyWritten", readyWritten, Boolean.valueOf(readyWritten));
        obs.put("readyWritten", Boolean.valueOf(readyWritten));
        if (!readyWritten) {
            return;
        }
        boolean released = waitForFile(releaseFile, "holdOnline release wait");
        releaseSeen = released;
        obs.put("releaseSeen", Boolean.valueOf(released));
        obs.put("completedSnapshotCount", Long.valueOf(completedSnapshots.size()));
        addCheck("holdOnline.releaseSeen", released, Boolean.valueOf(released));
        addCheck("holdOnline.connectionMaintained", released && !disconnectReceived && !dead,
                "disconnect=" + disconnectReceived + " dead=" + dead);
    }

    // ------------------------------------------------------------- hello checks

    private void addHelloChecks() {
        Map<String, Object> hello = entry();
        observed.put("hello", hello);
        hello.put("connected", Boolean.valueOf(connected));
        hello.put("loginFinished", Boolean.valueOf(loginFinished));
        hello.put("configurationEntered", Boolean.valueOf(configurationEntered));
        hello.put("channelsRegistered", new ArrayList<>(channelsRegistered));
        hello.put("fuguCoreHelloChallengeReceived", Boolean.valueOf(helloChallengeReceived));
        hello.put("fuguCoreHelloSent", Boolean.valueOf(helloSent));
        hello.put("fuguCoreHelloMode", helloMode);
        hello.put("configurationCompleted", Boolean.valueOf(configurationCompleted));
        hello.put("playEntered", Boolean.valueOf(playEntered));
        hello.put("blocksClientHelloSent", Boolean.valueOf(blocksClientHelloSent));
        hello.put("blocksServerHelloReceived", Boolean.valueOf(blocksServerHelloReceived));
        hello.put("blocksServerHelloAction", blocksServerHelloAction);
        hello.put("blocksNegotiatedCaps", new ArrayList<>(negotiatedCapsList));
        hello.put("connectionEpoch", connectionEpoch);
        hello.put("disconnectReceived", Boolean.valueOf(disconnectReceived));
        hello.put("disconnectReason", disconnectReason);
        addCheck("hello.loginFinished", loginFinished, Boolean.valueOf(loginFinished));
        addCheck("hello.configurationCompleted", configurationCompleted,
                Boolean.valueOf(configurationCompleted));
        boolean coreOk = helloChallengeReceived && helloSent
                && "configuration-challenge-response".equals(helloMode);
        addCheck("hello.coreChallengeResponse", coreOk,
                "challenge=" + helloChallengeReceived + " sent=" + helloSent + " mode=" + helloMode);
        addCheck("hello.playEntered", playEntered, Boolean.valueOf(playEntered));
        addCheck("hello.blocksClientHelloSent", blocksClientHelloSent,
                Boolean.valueOf(blocksClientHelloSent));
        addCheck("hello.blocksServerHelloReceived", blocksServerHelloReceived,
                Boolean.valueOf(blocksServerHelloReceived));
        boolean capsOk = negotiatedCapsSet.containsAll(EnumSet.allOf(BlockCapability.class));
        addCheck("hello.negotiatedCaps4", capsOk, new ArrayList<>(negotiatedCapsList));
        addCheck("hello.noDisconnect", !disconnectReceived,
                disconnectReason == null ? "none" : disconnectReason);
    }

    // ------------------------------------------------------------ connect/hello

    private boolean connectAndHello() {
        String phase = "connect";
        try {
            long remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L;
            if (remainingMs <= 0) {
                addError("timeout: deadline exceeded before connect");
                return false;
            }
            socket = new Socket();
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(host, port),
                    (int) Math.min(10_000L, Math.max(1L, remainingMs)));
            socket.setSoTimeout(200);
            in = socket.getInputStream();
            out = socket.getOutputStream();
            connected = true;
            sendHandshakeAndLoginHello();
            phase = "login";
            if (!runLoginPhase()) {
                return false;
            }
            phase = "configuration";
            if (!runConfigurationPhase()) {
                return false;
            }
            phase = "play-hello";
            if (!runPlayHelloPhase()) {
                return false;
            }
            return blocksServerHelloReceived;
        } catch (EOFException ex) {
            dead = true;
            addError("connection closed during " + phase + " phase");
            return false;
        } catch (IOException ex) {
            dead = true;
            addError("io error during " + phase + ": " + describe(ex));
            return false;
        } catch (RuntimeException ex) {
            dead = true;
            addError("protocol error during " + phase + ": " + describe(ex));
            return false;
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

    private boolean runLoginPhase() throws IOException {
        long phaseEnd = System.nanoTime() + PHASE_TIMEOUT_MS * 1_000_000L;
        while (!loginFinished) {
            Packet packet = pollPacket(200L);
            if (packet == null) {
                if (checkPhaseTimeout("login", phaseEnd)) {
                    return false;
                }
                continue;
            }
            Reader reader = new Reader(packet.body);
            switch (packet.id) {
                case 0 -> {
                    String reason = truncate(reader.readUtfOrEmpty());
                    markDisconnect(reason);
                    addError("login disconnect: " + reason);
                    return false;
                }
                case 1 -> {
                    addError("unexpected login hello (online-mode) packet in offline login");
                    return false;
                }
                case 2 -> {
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
        return true;
    }

    private boolean runConfigurationPhase() throws IOException {
        long phaseEnd = System.nanoTime() + PHASE_TIMEOUT_MS * 1_000_000L;
        while (!configurationCompleted) {
            Packet packet = pollPacket(200L);
            if (packet == null) {
                if (checkPhaseTimeout("configuration", phaseEnd)) {
                    return false;
                }
                continue;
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
                    markDisconnect(reason);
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
                        // Best effort only.
                    }
                }
                default -> {
                    // registry_data, resource-pack, cookies, tags, etc.: ignore body.
                }
            }
        }
        return true;
    }

    private boolean runPlayHelloPhase() throws IOException {
        long phaseEnd = System.nanoTime() + PHASE_TIMEOUT_MS * 1_000_000L;
        while (!blocksServerHelloReceived) {
            if (disconnectReceived) {
                return false;
            }
            Packet packet = pollPacket(200L);
            if (packet == null) {
                if (checkPhaseTimeout("play", phaseEnd)) {
                    return false;
                }
                continue;
            }
            handlePlayPacket(packet);
        }
        return true;
    }

    private boolean checkPhaseTimeout(String phase, long phaseEndNanos) {
        long now = System.nanoTime();
        if (now > deadlineNanos) {
            addError("timeout: deadline exceeded during " + phase + " phase");
            return true;
        }
        if (now > phaseEndNanos) {
            addError("timeout: " + phase + " phase exceeded " + (PHASE_TIMEOUT_MS / 1000L) + "s");
            return true;
        }
        return false;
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

    private void sendRegister(int packetId, String[] channels) throws IOException {
        StringBuilder joined = new StringBuilder();
        for (String channel : channels) {
            joined.append(channel).append('\0');
        }
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("minecraft:register");
        payload.writeRaw(joined.toString().getBytes(StandardCharsets.UTF_8));
        sendPacket(packetId, payload.toBytes());
        for (String channel : channels) {
            if (!channelsRegistered.contains(channel)) {
                channelsRegistered.add(channel);
            }
        }
    }

    private void sendConfigRegister() throws IOException {
        sendRegister(2, new String[]{
                "fugu:hello_s2c", "fugu:block_studio_s2c", "fugu:block_meta_s2c",
                "fugu:block_chunk_s2c", "fugu:block_delta_s2c"});
    }

    private void sendPlayRegister() throws IOException {
        sendRegister(22, new String[]{
                "fugu:block_studio_s2c", "fugu:block_meta_s2c",
                "fugu:block_chunk_s2c", "fugu:block_delta_s2c"});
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
            sendHelloC2s();
        } catch (Exception ex) {
            addError("failed to process fugu:hello_s2c challenge: " + describe(ex));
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

    private void sendHelloC2s() throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(1024).order(ByteOrder.BIG_ENDIAN);
        buffer.putInt(HELLO_MAGIC);
        buffer.putShort((short) 1);
        buffer.putShort((short) 1);
        buffer.putShort((short) challengeProtocolMin);
        buffer.putShort((short) challengeProtocolMax);
        writeBeString(buffer, "0.1.0");
        writeBeStringList(buffer, List.of("hud"));
        writeBeString(buffer, challengeContractId != null && !challengeContractId.isBlank()
                ? challengeContractId : FALLBACK_CONTRACT_ID);
        buffer.putLong(challengeNonce);
        buffer.flip();
        byte[] data = new byte[buffer.remaining()];
        buffer.get(data);
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("fugu:hello_c2s");
        payload.writeRaw(data);
        sendPacket(2, payload.toBytes());
        helloSent = true;
        helloMode = "configuration-challenge-response";
    }

    // --------------------------------------------------------------- PLAY frames

    private boolean pumpOnce(long waitMs, String stageDesc) {
        if (dead || disconnectReceived) {
            return false;
        }
        try {
            Packet packet = pollPacket(waitMs);
            if (packet != null) {
                handlePlayPacket(packet);
            }
            return !dead;
        } catch (EOFException ex) {
            markDead(stageError("connection closed during " + stageDesc, ex));
            return false;
        } catch (IOException ex) {
            markDead(stageError("io error during " + stageDesc, ex));
            return false;
        } catch (RuntimeException ex) {
            markDead(stageError("protocol error during " + stageDesc, ex));
            return false;
        }
    }

    private void handlePlayPacket(Packet packet) throws IOException {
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
                boolean first = !disconnectReceived;
                markDisconnect(reason);
                if (first) {
                    addError("play disconnect: " + reason);
                }
            }
            case 44 -> {
                long value = reader.readLong();
                PacketBuilder reply = new PacketBuilder();
                reply.writeLong(value);
                sendPacket(28, reply.toBytes());
            }
            case 61 -> {
                int value = reader.readInt();
                PacketBuilder reply = new PacketBuilder();
                reply.writeInt(value);
                sendPacket(45, reply.toBytes());
            }
            case 49 -> {
                if (!playEntered) {
                    playEntered = true;
                    sendBlocksClientHello();
                }
            }
            default -> {
                // All other PLAY clientbound packets are framed/skipped.
            }
        }
    }

    private void handlePlayCustomPayload(Reader reader) throws IOException {
        String channel = reader.readUtfOrEmpty();
        byte[] raw = reader.remainingBytes();
        switch (channel) {
            case "fugu:block_studio_s2c" -> handleStudioFrame(raw);
            case "fugu:block_chunk_s2c" -> handleChunkFrame(raw);
            case "fugu:block_delta_s2c" -> handleDeltaFrame(raw);
            case "fugu:block_meta_s2c" -> handleMetaFrame(raw);
            default -> bumpFrameCount(channel);
        }
    }

    private void handleStudioFrame(byte[] raw) {
        if (!blocksServerHelloReceived) {
            try {
                BlockWireMessagesV2.ServerHelloMessage message =
                        BlockWireMessagesV2.decodeServerHello(raw);
                applyServerHello(message);
                bumpFrameCount("server_hello");
                replayPreHelloChunkFrames();
                return;
            } catch (Exception ex) {
                String kind = peekKind(raw);
                if (BlockWireMessagesV2.KIND_SERVER_HELLO.equals(kind)) {
                    addError("failed to decode blocks server_hello: " + describe(ex));
                } else {
                    decodeErrors.add("pre-hello studio frame kind=" + kind + ": " + describe(ex));
                }
                bumpFrameCount(kind);
                return;
            }
        }
        String peek = peekKind(raw);
        try {
            Object decoded = BlockWireMessagesV2.decodeStudioFrameV2(raw, negotiatedCapsSet);
            bumpFrameCount(peek);
            storeDecoded(decoded);
        } catch (Exception ex) {
            bumpFrameCount(peek);
            decodeErrors.add("studio frame kind=" + peek + ": " + describe(ex));
            if ("studio_error".equals(peek)) {
                addError("failed to decode studio_error frame: " + describe(ex));
            }
        }
    }

    private void replayPreHelloChunkFrames() {
        if (pendingPreHelloChunkFrames.isEmpty()) {
            return;
        }
        List<byte[]> pending = new ArrayList<>(pendingPreHelloChunkFrames);
        pendingPreHelloChunkFrames.clear();
        for (byte[] raw : pending) {
            try {
                handleChunkFrame(raw);
            } catch (IOException ex) {
                markDead(stageError("replayed pre-hello chunk frame", ex));
                return;
            }
        }
    }

    private void applyServerHello(BlockWireMessagesV2.ServerHelloMessage message) {
        List<String> caps = sortedWireNames(message.negotiatedCaps());
        negotiatedCapsList.clear();
        negotiatedCapsList.addAll(caps);
        negotiatedCapsSet = message.negotiatedCaps();
        connectionEpoch = Long.valueOf(message.connectionEpoch());
        blocksServerHelloAction = BlockWireMessagesV2.KIND_SERVER_HELLO;
        blocksServerHelloReceived = true;
    }

    private void storeDecoded(Object decoded) {
        if (decoded instanceof BlockWireMessagesV2.ServerHelloMessage hello) {
            applyServerHello(hello);
            return;
        }
        String reqId;
        if (decoded instanceof BlockWireMessagesV2.DraftStateMessage m) {
            reqId = m.requestId();
            latestDraftById.put(m.draftId(), m);
        } else if (decoded instanceof BlockWireMessagesV2.OrderQuoteMessage m) {
            reqId = m.requestId();
        } else if (decoded instanceof BlockWireMessagesV2.OrderResultMessage m) {
            reqId = m.requestId();
        } else if (decoded instanceof BlockWireMessagesV2.StudioErrorMessage m) {
            reqId = m.requestId();
            studioErrors.add(entry(
                    "requestId", m.requestId(),
                    "error", m.error().name(),
                    "detail", m.detail()));
        } else if (decoded instanceof BlockWireMessagesV2.ScriptValidationMessage m) {
            reqId = m.requestId();
            latestDraftById.computeIfAbsent(m.draftId(), k -> null);
        } else {
            return;
        }
        responsesByRequestId.computeIfAbsent(reqId, k -> new ArrayList<>()).add(decoded);
    }

    private void handleChunkFrame(byte[] raw) throws IOException {
        if (!blocksServerHelloReceived) {
            pendingPreHelloChunkFrames.add(raw);
            return;
        }
        if (negotiatedCapsSet.contains(BlockCapability.V1_CHUNK_SPLIT)) {
            handleSplitPartFrame(raw);
            return;
        }
        bumpFrameCount("chunk_snapshot_legacy");
        try {
            BlockWireMessages.ChunkSnapshotMessage msg = BlockWireMessages.decodeChunkSnapshot(raw);
            observed.put("legacyChunkSnapshotCount",
                    Long.valueOf(longObserved("legacyChunkSnapshotCount") + 1L));
            observed.put("legacyChunkSnapshotBlocks", Long.valueOf(msg.blocks().size()));
        } catch (Exception ex) {
            decodeErrors.add("legacy chunk_snapshot: " + describe(ex));
        }
    }

    private void handleSplitPartFrame(byte[] raw) throws IOException {
        BlockWireMessagesV2.ChunkSnapshotPartMessage part;
        try {
            part = BlockWireMessagesV2.decodeChunkSnapshotPart(raw, negotiatedCapsSet);
        } catch (Exception ex) {
            bumpFrameCount("chunk_snapshot_part_decode_error");
            addError("failed to decode chunk_snapshot_part: " + describe(ex));
            return;
        }
        bumpFrameCount("chunk_snapshot_part");
        String key = assemblyKey(part.worldKey(), part.chunkX(), part.chunkZ(),
                part.subscriptionEpoch(), part.chunkGen(), part.seq(), part.contentVersion());
        Assembly assembly = assemblies.computeIfAbsent(key, k -> new Assembly(part));
        if (assembly.totalParts != part.totalParts()) {
            addError("chunk_snapshot_part totalParts changed mid-attempt");
            return;
        }
        if (assembly.parts.containsKey(Integer.valueOf(part.partIndex()))) {
            return;
        }
        if (assembly.applyFailed) {
            return;
        }
        // Local apply verification before staging: palette indices in range,
        // coordinates within chunk bounds, uniqueness within/across parts.
        // A failed part is never staged or ACKed (snapshot never completes).
        String validationError = validateSnapshotPart(assembly, part);
        if (validationError != null) {
            assembly.applyFailed = true;
            addError("chunk_snapshot_part apply validation failed: " + validationError
                    + " part=" + part.partIndex() + "/" + part.totalParts()
                    + " chunk=(" + part.chunkX() + "," + part.chunkZ() + ")");
            return;
        }
        assembly.partPalettes.put(Integer.valueOf(part.partIndex()), List.copyOf(part.palette()));
        assembly.partBlocks.put(Integer.valueOf(part.partIndex()), List.copyOf(part.blocks()));
        for (BlockWireMessages.ChunkBlockEntry b : part.blocks()) {
            BlockCoord coord = new BlockCoord(b.x(), b.y(), b.z());
            assembly.coords.add(coord);
            assembly.appliedBlocks.put(coord, new AppliedBlockEntry(coord,
                    part.palette().get(b.paletteIndex()), b.revision(), b.stateIndex()));
        }
        assembly.parts.put(Integer.valueOf(part.partIndex()), Integer.valueOf(part.blocks().size()));
        if (assembly.completedRecorded || assembly.parts.size() != assembly.totalParts) {
            return;
        }
        boolean all = true;
        for (int i = 0; i < assembly.totalParts; i++) {
            if (!assembly.parts.containsKey(Integer.valueOf(i))) {
                all = false;
                break;
            }
        }
        if (!all) {
            return;
        }
        String completionError = verifyCompletedAssembly(assembly, part.chunkX(), part.chunkZ());
        if (completionError != null) {
            assembly.applyFailed = true;
            addError("chunk_snapshot_part completion verification failed: " + completionError
                    + " chunk=(" + part.chunkX() + "," + part.chunkZ() + ")");
            return;
        }
        assembly.completedRecorded = true;
        long blocks = 0L;
        for (int c : assembly.parts.values()) {
            blocks += c;
        }
        long appliedCount = assembly.appliedBlocks.size();
        String appliedHash = computeAppliedContentHash(assembly.appliedBlocks);
        assembly.appliedBlockCount = appliedCount;
        assembly.appliedContentHash = appliedHash;
        boolean contentApplied = !assembly.applyFailed && appliedCount == blocks
                && appliedHash != null && !appliedHash.isBlank();
        if (!contentApplied) {
            assembly.applyFailed = true;
            addError("chunk_snapshot_part applied content verification failed: blocks=" + blocks
                    + " applied=" + appliedCount + " chunk=(" + part.chunkX() + "," + part.chunkZ() + ")");
            return;
        }
        SnapshotTuple tuple = new SnapshotTuple(part.worldKey(), part.chunkX(), part.chunkZ(),
                part.chunkGen(), part.seq(), part.contentVersion(), part.subscriptionEpoch(),
                assembly.totalParts, blocks, appliedCount, appliedHash, contentApplied,
                System.nanoTime());
        completedSnapshots.add(tuple);
        bumpFrameCount("chunk_snapshot_completed");
        // Confirmation point 1: ACK exactly once per completed attempt.
        ensureAck(tuple);
    }

    private void handleDeltaFrame(byte[] raw) {
        if (negotiatedCapsSet.contains(BlockCapability.V1_CHUNK_SPLIT)) {
            bumpFrameCount("chunk_delta_extended");
            try {
                BlockWireMessagesV2.ExtendedChunkDeltaMessage delta =
                        BlockWireMessagesV2.decodeExtendedChunkDelta(raw, negotiatedCapsSet);
                if (deltaSummaries.size() < 500) {
                    deltaSummaries.add(entry(
                            "worldKey", delta.worldKey(),
                            "chunkX", Long.valueOf(delta.chunkX()),
                            "chunkZ", Long.valueOf(delta.chunkZ()),
                            "chunkGen", Long.valueOf(delta.chunkGen()),
                            "seq", Long.valueOf(delta.seq()),
                            "subscriptionEpoch", Long.valueOf(delta.subscriptionEpoch()),
                            "baseContentVersion", Long.valueOf(delta.baseContentVersion()),
                            "contentVersion", Long.valueOf(delta.contentVersion()),
                            "changeCount", Long.valueOf(delta.changes().size())));
                }
                observed.put("deltas", new ArrayList<>(deltaSummaries));
            } catch (Exception ex) {
                decodeErrors.add("extended chunk_delta: " + describe(ex));
            }
            return;
        }
        bumpFrameCount("chunk_delta_legacy");
        try {
            BlockWireMessages.ChunkDeltaMessage delta = BlockWireMessages.decodeChunkDelta(raw);
            observed.put("legacyChunkDeltaChanges", Long.valueOf(delta.changes().size()));
        } catch (Exception ex) {
            decodeErrors.add("legacy chunk_delta: " + describe(ex));
        }
    }

    private void handleMetaFrame(byte[] raw) {
        String kind = peekKind(raw);
        bumpFrameCount(kind);
        if (!"token_grant".equals(kind)) {
            return;
        }
        try {
            BlockWireMessagesV2.TokenGrantMessage grant =
                    BlockWireMessagesV2.decodeTokenGrant(raw, negotiatedCapsSet);
            long receivedNanos = System.nanoTime();
            List<String> scopes = new ArrayList<>();
            List<String> shas = new ArrayList<>();
            List<Object> exps = new ArrayList<>();
            List<Object> byteLens = new ArrayList<>();
            for (BlockWireMessagesV2.TokenGrantEntry g : grant.grants()) {
                tokenGrantsRaw.add(new TokenGrantRecord(g, receivedNanos));
                scopes.add(g.scope());
                shas.add(g.sha256());
                exps.add(Long.valueOf(g.expiresEpochSec()));
                byteLens.add(Long.valueOf(g.token().getBytes(StandardCharsets.UTF_8).length));
            }
            tokenGrantFrames.add(entry(
                    "grantCount", Long.valueOf(grant.grants().size()),
                    "scopes", scopes,
                    "sha256s", shas,
                    "expiresEpochSec", exps,
                    "tokenUtf8Bytes", byteLens));
            observed.put("tokenGrantFrames", new ArrayList<>(tokenGrantFrames));
        } catch (Exception ex) {
            decodeErrors.add("token_grant: " + describe(ex));
        }
    }

    // --------------------------------------------------------------- send paths

    private void sendBlocksClientHello() throws IOException {
        sendStudioAction(new BlockStudioActionsV2.ClientHelloAction(
                "p3-client-hello-1", EnumSet.allOf(BlockCapability.class)));
        blocksClientHelloSent = true;
    }

    private void ensureAck(SnapshotTuple tuple) throws IOException {
        if (tuple.ackSent) {
            return;
        }
        String ackReq = "p3-ack-" + (++ackCounter);
        tuple.ackRequestId = ackReq;
        sendStudioAction(new BlockStudioActionsV2.ChunkSyncAckAction(
                ackReq, tuple.worldKey, tuple.chunkX, tuple.chunkZ,
                tuple.subscriptionEpoch, tuple.chunkGen, tuple.seq, tuple.contentVersion));
        tuple.ackSent = true;
    }

    private void sendStudioAction(BlockStudioActionsV2.Action action) throws IOException {
        byte[] frame = BlockStudioActionsV2.encode(action);
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("fugu:block_studio_c2s");
        payload.writeRaw(frame);
        sendPacket(22, payload.toBytes());
        sentActions.add(sentActionEntry(action));
    }

    private static Map<String, Object> sentActionEntry(BlockStudioActionsV2.Action action) {
        Map<String, Object> e = entry(
                "action", action.action(),
                "requestId", action.requestId());
        if (action instanceof BlockStudioActionsV2.ClientHelloAction hello) {
            e.put("caps", wireNamesInOrder(hello.caps()));
        } else if (action instanceof BlockStudioActionsV2.ChunkSyncAckAction ack) {
            e.put("worldKey", ack.worldKey());
            e.put("chunkX", Long.valueOf(ack.chunkX()));
            e.put("chunkZ", Long.valueOf(ack.chunkZ()));
            e.put("subscriptionEpoch", Long.valueOf(ack.subscriptionEpoch()));
            e.put("chunkGen", Long.valueOf(ack.chunkGen()));
            e.put("appliedSeq", Long.valueOf(ack.appliedSeq()));
            e.put("appliedContentVersion", Long.valueOf(ack.appliedContentVersion()));
        } else if (action instanceof BlockStudioActionsV2.ExtendedRequestChunkResyncAction r) {
            e.put("worldKey", r.worldKey());
            e.put("chunkX", Long.valueOf(r.chunkX()));
            e.put("chunkZ", Long.valueOf(r.chunkZ()));
            e.put("chunkGen", Long.valueOf(r.chunkGen()));
            e.put("subscriptionEpoch", Long.valueOf(r.subscriptionEpoch()));
            e.put("baseMissing", Boolean.valueOf(r.baseMissing()));
            e.put("appliedContentVersion", r.appliedContentVersion());
            e.put("appliedSeq", r.appliedSeq());
        } else if (action instanceof BlockStudioActionsV2.RequestQuoteAction q) {
            e.put("orderKind", q.orderKind().name());
            e.put("baseRev", Long.valueOf(q.baseRev()));
        } else if (action instanceof BlockStudioActionsV2.ClaimOrderAction c) {
            e.put("orderId", c.orderId());
        }
        return e;
    }

    // ------------------------------------------------------------- wait helpers

    private boolean waitUntil(BooleanSupplier cond, long timeoutMs, String stage) {
        long end = Math.min(System.nanoTime() + timeoutMs * 1_000_000L, deadlineNanos);
        while (true) {
            if (cond.getAsBoolean()) {
                return true;
            }
            if (System.nanoTime() >= end) {
                return cond.getAsBoolean();
            }
            if (dead || disconnectReceived) {
                return cond.getAsBoolean();
            }
            pumpOnce(100L, stage);
        }
    }

    private Object awaitResponse(String requestId, String stageDesc) {
        boolean ok = waitUntil(() -> responsesByRequestId.containsKey(requestId),
                RESPONSE_TIMEOUT_MS, stageDesc);
        if (!ok) {
            if (System.nanoTime() >= deadlineNanos && !disconnectReceived) {
                addError("timeout: deadline exceeded awaiting " + requestId + " during " + stageDesc);
            } else if (!disconnectReceived && !dead) {
                addError("timeout: no response for " + requestId + " during " + stageDesc);
            }
            // If a response raced in at the deadline, prefer it.
            List<Object> list = responsesByRequestId.get(requestId);
            return list == null || list.isEmpty() ? null : list.get(0);
        }
        List<Object> list = responsesByRequestId.get(requestId);
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    private BlockWireMessagesV2.StudioErrorMessage findError(String requestId) {
        if (requestId == null) {
            return null;
        }
        List<Object> list = responsesByRequestId.get(requestId);
        if (list == null) {
            return null;
        }
        for (Object o : list) {
            if (o instanceof BlockWireMessagesV2.StudioErrorMessage e) {
                return e;
            }
        }
        return null;
    }

    /** Observes a short no-error window for a snapshot ACK, bounded by the deadline. */
    private BlockWireMessagesV2.StudioErrorMessage observeAckNoError(String ackRequestId,
            long windowMs, String stageDesc) {
        if (ackRequestId == null) {
            return null;
        }
        long end = Math.min(System.nanoTime() + windowMs * 1_000_000L, deadlineNanos);
        while (System.nanoTime() < end && !dead && !disconnectReceived) {
            if (findError(ackRequestId) != null) {
                break;
            }
            pumpOnce(100L, stageDesc);
        }
        return findError(ackRequestId);
    }

    private static String validateSnapshotPart(Assembly assembly,
            BlockWireMessagesV2.ChunkSnapshotPartMessage part) {
        if (part.palette() == null) {
            return "palette is null";
        }
        if (part.blocks() == null) {
            return "blocks is null";
        }
        if (part.partIndex() < 0 || part.partIndex() >= part.totalParts()) {
            return "partIndex out of range: " + part.partIndex() + "/" + part.totalParts();
        }
        Set<String> paletteSeen = new HashSet<>();
        for (String defId : part.palette()) {
            if (defId == null || defId.isBlank()) {
                return "palette entry is blank";
            }
            if (!paletteSeen.add(defId)) {
                return "duplicate palette entry";
            }
        }
        Set<BlockCoord> partCoords = new HashSet<>();
        for (BlockWireMessages.ChunkBlockEntry b : part.blocks()) {
            if (b.paletteIndex() < 0 || b.paletteIndex() >= part.palette().size()) {
                return "paletteIndex out of range: " + b.paletteIndex()
                        + " paletteSize=" + part.palette().size();
            }
            if (b.revision() < 0) {
                return "block revision is negative";
            }
            if (b.stateIndex() < 0 || b.stateIndex() > 255) {
                return "block stateIndex out of range: " + b.stateIndex();
            }
            if (Math.floorDiv(b.x(), 16) != part.chunkX()
                    || Math.floorDiv(b.z(), 16) != part.chunkZ()) {
                return "block coordinate outside chunk: (" + b.x() + "," + b.y() + "," + b.z() + ")";
            }
            BlockCoord coord = new BlockCoord(b.x(), b.y(), b.z());
            if (!partCoords.add(coord)) {
                return "duplicate block coordinate within part: ("
                        + b.x() + "," + b.y() + "," + b.z() + ")";
            }
            if (assembly.coords.contains(coord)) {
                return "duplicate block coordinate across parts: ("
                        + b.x() + "," + b.y() + "," + b.z() + ")";
            }
        }
        return null;
    }

    private static String verifyCompletedAssembly(Assembly assembly, int chunkX, int chunkZ) {
        if (assembly.parts.size() != assembly.totalParts) {
            return "missing parts: have " + assembly.parts.size() + "/" + assembly.totalParts;
        }
        long stagedBlocks = 0L;
        for (int c : assembly.parts.values()) {
            stagedBlocks += c;
        }
        if (assembly.appliedBlocks.size() != stagedBlocks) {
            return "applied block count mismatch: applied=" + assembly.appliedBlocks.size()
                    + " staged=" + stagedBlocks;
        }
        if (assembly.coords.size() != stagedBlocks) {
            return "coordinate count mismatch: coords=" + assembly.coords.size()
                    + " staged=" + stagedBlocks;
        }
        for (Map.Entry<Integer, List<BlockWireMessages.ChunkBlockEntry>> e
                : assembly.partBlocks.entrySet()) {
            List<String> palette = assembly.partPalettes.get(e.getKey());
            if (palette == null) {
                return "missing palette for part " + e.getKey();
            }
            for (BlockWireMessages.ChunkBlockEntry b : e.getValue()) {
                if (b.paletteIndex() < 0 || b.paletteIndex() >= palette.size()) {
                    return "paletteIndex out of range on completion: part=" + e.getKey()
                            + " pal=" + b.paletteIndex() + " paletteSize=" + palette.size();
                }
                if (Math.floorDiv(b.x(), 16) != chunkX || Math.floorDiv(b.z(), 16) != chunkZ) {
                    return "block coordinate outside chunk on completion: ("
                            + b.x() + "," + b.y() + "," + b.z() + ")";
                }
                BlockCoord coord = new BlockCoord(b.x(), b.y(), b.z());
                AppliedBlockEntry applied = assembly.appliedBlocks.get(coord);
                if (applied == null
                        || !palette.get(b.paletteIndex()).equals(applied.blockDefId())
                        || applied.revision() != b.revision()
                        || applied.stateIndex() != b.stateIndex()) {
                    return "applied block mismatch at (" + b.x() + "," + b.y() + "," + b.z() + ")";
                }
            }
        }
        return null;
    }

    private static String computeAppliedContentHash(
            TreeMap<BlockCoord, AppliedBlockEntry> appliedBlocks) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (AppliedBlockEntry applied : appliedBlocks.values()) {
                BlockCoord c = applied.coord();
                String line = c.x() + "," + c.y() + "," + c.z() + "="
                        + applied.blockDefId() + ";" + applied.revision() + ";"
                        + applied.stateIndex() + "\n";
                digest.update(line.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            return null;
        }
    }

    /** Sends an action expected to succeed silently; waits the full no-error window. */
    private boolean sendNoErrorAction(BlockStudioActionsV2.Action action, long waitMs, String checkId) {
        String req = action.requestId();
        if (deadlineNanos <= System.nanoTime()) {
            String reason = "deadline exceeded before send (required wait " + waitMs + "ms)";
            addCheck(checkId + "NoError", false, reason);
            addError(checkId + " " + reason);
            return false;
        }
        try {
            sendStudioAction(action);
        } catch (IOException ex) {
            markDead(stageError("send during " + checkId, ex));
            addCheck(checkId + "NoError", false, describe(ex));
            return false;
        }
        long sentNanos = System.nanoTime();
        long desiredEnd = sentNanos + waitMs * 1_000_000L;
        boolean truncatedByDeadline = desiredEnd > deadlineNanos;
        long remainingMs = Math.max(0L, (deadlineNanos - sentNanos) / 1_000_000L);
        long end = Math.min(desiredEnd, deadlineNanos);
        boolean errSeen = false;
        while (System.nanoTime() < end) {
            if (findError(req) != null) {
                errSeen = true;
                break;
            }
            if (dead || disconnectReceived) {
                break;
            }
            pumpOnce(100L, checkId);
        }
        if (!errSeen) {
            errSeen = findError(req) != null;
        }
        boolean ok = !errSeen && !disconnectReceived && !dead && !truncatedByDeadline;
        BlockWireMessagesV2.StudioErrorMessage err = findError(req);
        String detail;
        if (err != null) {
            detail = err.error().name() + "/" + err.detail();
        } else if (truncatedByDeadline) {
            detail = "no-error window truncated by deadline: required " + waitMs
                    + "ms, remaining " + remainingMs + "ms";
        } else {
            detail = "no studio_error within " + waitMs + "ms";
        }
        addCheck(checkId + "NoError", ok, detail);
        if (!ok && err != null) {
            addError(checkId + " studio_error: " + err.error().name() + "/" + err.detail());
        } else if (!ok && truncatedByDeadline) {
            addError(checkId + " no-error window truncated by deadline (required "
                    + waitMs + "ms, remaining " + remainingMs + "ms)");
        }
        return ok;
    }

    /** Sends an action expected to be rejected; waits for its studio_error. */
    private BlockWireMessagesV2.StudioErrorMessage sendAwaitError(
            BlockStudioActionsV2.Action action, String stageDesc) {
        String req = action.requestId();
        try {
            sendStudioAction(action);
        } catch (IOException ex) {
            markDead(stageError("send during " + stageDesc, ex));
            return null;
        }
        waitUntil(() -> findError(req) != null, ERROR_WAIT_TIMEOUT_MS, stageDesc);
        return findError(req);
    }

    private BlockWireMessagesV2.OrderResultMessage sendConfirm(
            String req, BlockWireMessagesV2.OrderQuoteMessage quote, String stageDesc) {
        Object resp;
        try {
            sendStudioAction(new BlockStudioActionsV2.ConfirmOrderAction(
                    req, quote.quoteId(), quote.termsFingerprint()));
        } catch (IOException ex) {
            markDead(stageError("confirm send during " + stageDesc, ex));
            addCheck(stageDesc + "Result", false, describe(ex));
            return null;
        }
        resp = awaitResponse(req, stageDesc);
        if (!(resp instanceof BlockWireMessagesV2.OrderResultMessage result)) {
            addCheck(stageDesc + "Result", false, describeResponse(resp));
            if (resp == null) {
                addError(stageDesc + ": no order_result");
            }
            return null;
        }
        addCheck(stageDesc + "Result", true, result.orderId() + "/" + result.orderStatus().name());
        return result;
    }

    private boolean waitForFile(Path file, String stageDesc) {
        if (file == null) {
            return false;
        }
        long end = deadlineNanos;
        while (System.nanoTime() < end) {
            if (Files.exists(file)) {
                return true;
            }
            if (dead || disconnectReceived) {
                return Files.exists(file);
            }
            pumpOnce(100L, stageDesc);
        }
        return Files.exists(file);
    }

    private void settlePump(long millis, String stageDesc) {
        long end = Math.min(System.nanoTime() + millis * 1_000_000L, deadlineNanos);
        while (System.nanoTime() < end && !dead && !disconnectReceived) {
            pumpOnce(100L, stageDesc);
        }
    }

    private static boolean isRetryable(CustomBlockErrorCode error) {
        return error == CustomBlockErrorCode.PLAYER_IN_FLIGHT
                || error == CustomBlockErrorCode.WORKER_BUSY
                || error == CustomBlockErrorCode.TRIGGER_BUDGET_EXCEEDED
                || error == CustomBlockErrorCode.DRAFT_REVISION_CONFLICT
                || error == CustomBlockErrorCode.BLOCK_UNKNOWN_STATE;
    }

    // --------------------------------------------------------------- PNG polling

    private List<AssetInfo> pollAssetInfos(String draftId, int requiredDistinct, String stageDesc) {
        long end = Math.min(System.nanoTime() + PNG_POLL_TIMEOUT_MS * 1_000_000L, deadlineNanos);
        List<AssetInfo> found = listAssetInfos(draftId);
        while (found.size() < requiredDistinct
                && System.nanoTime() < end
                && !dead && !disconnectReceived
                && !Thread.currentThread().isInterrupted()) {
            pumpOnce(50L, stageDesc);
            sleepQuietly(100L);
            found = listAssetInfos(draftId);
        }
        return found;
    }

    private List<AssetInfo> listAssetInfos(String draftId) {
        if (blocksRoot == null || draftId == null) {
            return List.of();
        }
        Path dir = blocksRoot.resolve("draft").resolve(draftId);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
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
                if (!SHA_PATTERN.matcher(sha).matches()) {
                    continue;
                }
                if (Files.isSymbolicLink(entry)
                        || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                shas.add(sha);
            }
        } catch (IOException ex) {
            return List.of();
        }
        List<AssetInfo> out = new ArrayList<>();
        for (String sha : shas) {
            long mtime = 0L;
            try {
                mtime = Files.getLastModifiedTime(dir.resolve(sha + ".png"),
                        LinkOption.NOFOLLOW_LINKS).toMillis();
            } catch (IOException ignored) {
                // Keep 0.
            }
            out.add(new AssetInfo(sha, mtime));
        }
        return out;
    }

    private static List<String> shaNames(List<AssetInfo> infos) {
        List<String> out = new ArrayList<>();
        for (AssetInfo i : infos) {
            out.add(i.sha);
        }
        return out;
    }

    /**
     * Current-sha determination: (1) a 64-hex value in gateway
     * {@code meta.properties} naming an existing draft PNG, else (2) the single
     * new PNG that appeared after edit_region. Otherwise unknown (null) — the
     * probe OBSERVE merges the authoritative DB value into state afterwards.
     */
    private ShaDetermination determineCurrentSha(String draftId,
            List<AssetInfo> afterGen, List<AssetInfo> afterEdit) {
        List<String> candidates = shaNames(afterEdit);
        String metaSha = readMetaSha(draftId, candidates);
        if (metaSha != null) {
            return new ShaDetermination(metaSha, "meta.properties", candidates);
        }
        Set<String> before = new HashSet<>(shaNames(afterGen));
        List<String> fresh = new ArrayList<>();
        for (String s : candidates) {
            if (!before.contains(s)) {
                fresh.add(s);
            }
        }
        if (fresh.size() == 1) {
            return new ShaDetermination(fresh.get(0), "single-new-png-after-edit", candidates);
        }
        return new ShaDetermination(null, "unknown-new=" + fresh, candidates);
    }

    private String readMetaSha(String draftId, List<String> candidates) {
        if (blocksRoot == null) {
            return null;
        }
        Path meta = blocksRoot.resolve("draft").resolve(draftId).resolve("meta.properties");
        if (!Files.isRegularFile(meta, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(meta)) {
            return null;
        }
        try {
            Properties props = new Properties();
            try (var reader = Files.newBufferedReader(meta, StandardCharsets.UTF_8)) {
                props.load(reader);
            }
            for (Object rawValue : props.values()) {
                String value = rawValue instanceof String s ? s : null;
                if (value != null && SHA_PATTERN.matcher(value).matches()
                        && candidates.contains(value)) {
                    return value;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Meta is advisory only.
        }
        return null;
    }

    // --------------------------------------------------------------- snapshots

    private SnapshotTuple findCompletedChunk00() {
        for (SnapshotTuple t : completedSnapshots) {
            if (t.chunkX == 0 && t.chunkZ == 0) {
                return t;
            }
        }
        return null;
    }

    private SnapshotTuple pickInitialSnapshot() {
        SnapshotTuple chunk00 = findCompletedChunk00();
        if (chunk00 != null) {
            return chunk00;
        }
        return completedSnapshots.isEmpty() ? null : completedSnapshots.get(0);
    }

    private SnapshotTuple findRecoveredSnapshot(SnapshotTuple initial, long sentNanos) {
        for (SnapshotTuple t : completedSnapshots) {
            if (t.completedNanos < sentNanos) {
                continue;
            }
            if (!t.worldKey.equals(initial.worldKey) || t.chunkX != initial.chunkX
                    || t.chunkZ != initial.chunkZ) {
                continue;
            }
            if (t.contentVersion > initial.contentVersion && t.seq != initial.seq
                    && !sameTuple(t, initial)) {
                return t;
            }
        }
        return null;
    }

    private static boolean sameTuple(SnapshotTuple a, SnapshotTuple b) {
        return a.worldKey.equals(b.worldKey) && a.chunkX == b.chunkX && a.chunkZ == b.chunkZ
                && a.chunkGen == b.chunkGen && a.seq == b.seq
                && a.contentVersion == b.contentVersion
                && a.subscriptionEpoch == b.subscriptionEpoch;
    }

    private TokenGrantRecord findTokenGrant(long sinceNanos, String scope, String sha) {
        for (TokenGrantRecord r : tokenGrantsRaw) {
            if (r.receivedNanos < sinceNanos) {
                continue;
            }
            if (scope.equals(r.entry.scope()) && sha.equals(r.entry.sha256())) {
                return r;
            }
        }
        return null;
    }

    private long countGrantsAt(long receivedNanos) {
        long n = 0;
        for (TokenGrantRecord r : tokenGrantsRaw) {
            if (r.receivedNanos == receivedNanos) {
                n++;
            }
        }
        return n;
    }

    // --------------------------------------------------------------- config

    private ConfigSecrets loadConfigSecrets() {
        if (fuguBlocksConfig == null) {
            return null;
        }
        Map<String, String> kv = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(fuguBlocksConfig, StandardCharsets.UTF_8)) {
                String trimmed = line.strip();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int colon = trimmed.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String key = trimmed.substring(0, colon).strip();
                if (!key.equals("texture-token-master-secret") && !key.equals("deployment-id")) {
                    continue;
                }
                String value = trimmed.substring(colon + 1).strip();
                if (value.startsWith("'") && value.length() >= 2) {
                    int end = value.indexOf('\'', 1);
                    value = end > 0 ? value.substring(1, end) : value.substring(1);
                } else if (value.startsWith("\"") && value.length() >= 2) {
                    int end = value.indexOf('"', 1);
                    value = end > 0 ? value.substring(1, end) : value.substring(1);
                } else {
                    int hash = value.indexOf(" #");
                    if (hash >= 0) {
                        value = value.substring(0, hash).strip();
                    }
                }
                kv.put(key, value);
            }
        } catch (IOException ex) {
            decodeErrors.add("fugu-blocks config read failed: " + ex.getClass().getSimpleName());
            return null;
        }
        return new ConfigSecrets(kv.get("texture-token-master-secret"), kv.get("deployment-id"));
    }

    // --------------------------------------------------------------- state

    private void validateAndLoadState() {
        if (blocksRoot == null && MODE_CREATOR_SETUP.equals(mode)) {
            throw new InvalidInputException("--blocks-root is required for creator-setup");
        }
        if (MODE_HOLD_SYNC.equals(mode)) {
            List<String> missing = new ArrayList<>();
            if (readyFile == null) {
                missing.add("--ready-file");
            }
            if (goFile == null) {
                missing.add("--go-file");
            }
            if (resyncDoneFile == null) {
                missing.add("--resync-done-file");
            }
            if (tokenDoneFile == null) {
                missing.add("--token-done-file");
            }
            if (releaseFile == null) {
                missing.add("--release-file");
            }
            if (fuguBlocksConfig == null) {
                missing.add("--fugu-blocks-config");
            }
            if (!missing.isEmpty()) {
                throw new InvalidInputException(
                        "hold-sync missing required arguments: " + String.join(" ", missing));
            }
        }
        if (MODE_HOLD_ONLINE.equals(mode)) {
            List<String> missing = new ArrayList<>();
            if (readyFile == null) {
                missing.add("--ready-file");
            }
            if (releaseFile == null) {
                missing.add("--release-file");
            }
            if (!missing.isEmpty()) {
                throw new InvalidInputException(
                        "hold-online missing required arguments: " + String.join(" ", missing));
            }
        }
        loadStateFile();
        if (runId == null) {
            runId = stateStringOrNull("runId");
        }
        if (runExecutionId == null) {
            runExecutionId = stateStringOrNull("runExecutionId");
        }
        if (runId != null) {
            stateData.putIfAbsent("runId", runId);
        }
        if (runExecutionId != null) {
            stateData.putIfAbsent("runExecutionId", runExecutionId);
        }
        observed.put("stateLoaded", Boolean.valueOf(stateLoaded));
        // Mode-specific required state (revisions default when absent; see helpers).
        switch (mode) {
            case MODE_BUYER_FREE, MODE_MATERIAL_ORDER, MODE_DELETE_GENERAL -> {
                if (stateStringOrNull("def1Id") == null) {
                    throw new InvalidInputException("state def1Id is required for " + mode);
                }
                if (stateLongOrNull("def1Revision") == null) {
                    long assumed = MODE_DELETE_GENERAL.equals(mode) ? 6L : 5L;
                    observed.put("def1RevisionAssumedDefault", Long.valueOf(assumed));
                    setState("def1Revision", Long.valueOf(assumed));
                }
            }
            case MODE_UNPUBLISH_CLAIM -> {
                if (stateStringOrNull("def1Id") == null) {
                    throw new InvalidInputException("state def1Id is required for creator-unpublish-claim");
                }
                if (stateLongOrNull("def1Revision") == null) {
                    observed.put("def1RevisionAssumedDefault", Long.valueOf(5L));
                    setState("def1Revision", Long.valueOf(5L));
                }
                if (stateStringOrNull("materialOrderId") == null) {
                    throw new InvalidInputException(
                            "state materialOrderId is required for creator-unpublish-claim");
                }
            }
            case MODE_HOLD_SYNC -> {
                String sha = stateStringOrNull("sha1");
                if (sha == null || !SHA_PATTERN.matcher(sha).matches()) {
                    throw new InvalidInputException(
                            "state sha1 must be a valid 64-hex sha256 for hold-sync");
                }
            }
            default -> {
                // creator-setup starts fresh; hold-online needs no state.
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void loadStateFile() {
        stateData.clear();
        stateLoaded = false;
        if (stateFile == null || !Files.isRegularFile(stateFile, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        String text;
        try {
            text = new String(Files.readAllBytes(stateFile), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new InvalidInputException("failed to read state file: " + ex.getClass().getSimpleName());
        }
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        if (text.isBlank()) {
            return;
        }
        Object parsed;
        try {
            parsed = new JsonParser(text).parse();
        } catch (RuntimeException ex) {
            throw new InvalidInputException("state file is not valid JSON");
        }
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new InvalidInputException("state file must contain a JSON object");
        }
        for (Map.Entry<?, ?> e : ((Map<String, Object>) map).entrySet()) {
            stateData.put(String.valueOf(e.getKey()), sanitizeStateValue(e.getValue()));
        }
        stateLoaded = true;
    }

    private static Object sanitizeStateValue(Object v) {
        if (v == null || v instanceof String || v instanceof Boolean) {
            return v;
        }
        if (v instanceof Number n) {
            return Long.valueOf(n.longValue());
        }
        if (v instanceof Map<?, ?> || v instanceof Collection<?>) {
            return v;
        }
        return String.valueOf(v);
    }

    private void saveState() {
        if (stateFile == null) {
            return;
        }
        Map<String, Object> copy = new TreeMap<>();
        for (Map.Entry<String, Object> e : stateData.entrySet()) {
            Object v = sanitizeStateValue(e.getValue());
            if (v != null || e.getValue() == null) {
                copy.put(e.getKey(), v);
            }
        }
        try {
            writeJsonAtomic(stateFile, copy);
        } catch (IOException ex) {
            addError("failed to save state file: " + describe(ex));
        }
    }

    private void setState(String key, Object value) {
        stateData.put(key, value);
        saveState();
    }

    private String stateStringOrNull(String key) {
        Object v = stateData.get(key);
        return v instanceof String s && !s.isBlank() ? s : null;
    }

    private String stateStringNonBlank(String key) {
        String v = stateStringOrNull(key);
        if (v == null) {
            throw new InvalidInputException("state " + key + " is required");
        }
        return v;
    }

    private Long stateLongOrNull(String key) {
        Object v = stateData.get(key);
        if (v instanceof Number n) {
            return Long.valueOf(n.longValue());
        }
        if (v instanceof String s) {
            try {
                return Long.valueOf(s.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    /** Revision from state; when absent, assume the plan value (5 / 6) and persist it. */
    private long stateRevisionOrDefault(long assumed, Map<String, Object> obs) {
        Long v = stateLongOrNull("def1Revision");
        if (v == null) {
            obs.put("def1RevisionAssumedDefault", Long.valueOf(assumed));
            setState("def1Revision", Long.valueOf(assumed));
            return assumed;
        }
        return v.longValue();
    }

    // --------------------------------------------------------------- reports

    private boolean computeCompleted() {
        if (!errors.isEmpty() || disconnectReceived || checks.isEmpty()) {
            return false;
        }
        if (!loginFinished || !configurationCompleted || !playEntered
                || !helloChallengeReceived || !helloSent
                || !blocksClientHelloSent || !blocksServerHelloReceived
                || !negotiatedCapsSet.containsAll(EnumSet.allOf(BlockCapability.class))) {
            return false;
        }
        for (Map<String, Object> c : checks) {
            if (!Boolean.TRUE.equals(c.get("passed"))) {
                return false;
            }
        }
        return true;
    }

    private void writeReadyFile() throws IOException {
        if (readyFile == null) {
            return;
        }
        Map<String, Object> ready = entry(
                "schema", READY_SCHEMA,
                "mode", mode,
                "completed", Boolean.FALSE,
                "username", username,
                "runId", runId,
                "runExecutionId", runExecutionId,
                "connected", Boolean.valueOf(connected),
                "loginFinished", Boolean.valueOf(loginFinished),
                "configurationEntered", Boolean.valueOf(configurationEntered),
                "fuguCoreHelloChallengeReceived", Boolean.valueOf(helloChallengeReceived),
                "fuguCoreHelloSent", Boolean.valueOf(helloSent),
                "fuguCoreHelloMode", helloMode,
                "configurationCompleted", Boolean.valueOf(configurationCompleted),
                "playEntered", Boolean.valueOf(playEntered),
                "blocksClientHelloSent", Boolean.valueOf(blocksClientHelloSent),
                "blocksServerHelloReceived", Boolean.valueOf(blocksServerHelloReceived),
                "blocksServerHelloAction", blocksServerHelloAction,
                "blocksNegotiatedCaps", new ArrayList<>(negotiatedCapsList),
                "completedSnapshotCount", Long.valueOf(completedSnapshots.size()),
                "errors", new ArrayList<>(errors));
        SnapshotTuple first = pickInitialSnapshot();
        if (first != null) {
            ready.put("initialSnapshot", first.toEntry());
            ready.put("initialSubscriptionEpoch", Long.valueOf(first.subscriptionEpoch));
            ready.put("initialChunkGen", Long.valueOf(first.chunkGen));
            ready.put("initialSeq", Long.valueOf(first.seq));
            ready.put("initialContentVersion", Long.valueOf(first.contentVersion));
            ready.put("initialTotalParts", Long.valueOf(first.totalParts));
            ready.put("initialAckSent", Boolean.valueOf(first.ackSent));
            ready.put("initialAckRequestId", first.ackRequestId);
        }
        writeJsonAtomic(readyFile, ready);
        readyWritten = true;
    }

    private void writeReport(boolean completed) throws IOException {
        Map<String, Object> report = new TreeMap<>();
        report.put("schema", SCHEMA);
        report.put("mode", mode);
        report.put("username", username);
        report.put("runId", runId);
        report.put("runExecutionId", runExecutionId);
        report.put("completed", Boolean.valueOf(completed));
        report.put("checks", new ArrayList<>(checks));
        report.put("errors", new ArrayList<>(errors));
        report.put("host", host);
        report.put("port", Long.valueOf(port));
        report.put("protocolVersion", Long.valueOf(PROTOCOL_VERSION));
        report.put("deadlineMs", Long.valueOf(deadlineMs));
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
        report.put("blocksNegotiatedCaps", new ArrayList<>(negotiatedCapsList));
        report.put("connectionEpoch", connectionEpoch);
        report.put("disconnectReceived", Boolean.valueOf(disconnectReceived));
        report.put("disconnectReason", disconnectReason);
        report.put("frameCounts", new LinkedHashMap<>(frameCounts));
        report.put("sentActions", new ArrayList<>(sentActions));
        report.put("studioErrors", new ArrayList<>(studioErrors));
        report.put("decodeErrors", new ArrayList<>(decodeErrors));
        report.put("completedSnapshots", snapshotEntries());
        report.put("readyWritten", Boolean.valueOf(readyWritten));
        report.put("releaseSeen", Boolean.valueOf(releaseSeen));
        // State mirrors (ids/revisions only; never secrets).
        for (String key : List.of("def1Id", "def2Id", "draft1Id", "draft2Id",
                "quote1Id", "quote2Id", "order1Id", "order2Id", "sha1", "sha2",
                "def1Revision", "def2Revision", "freeQuoteId", "freeOrderId",
                "materialQuoteId", "materialOrderId", "baseMaterialKey")) {
            if (stateData.containsKey(key)) {
                report.put(key, stateData.get(key));
            }
        }
        // Flatten hold-sync / unpublish-claim convenience fields to the top level as well.
        for (String section : List.of("holdSync", "unpublishClaim")) {
            Object sectionValue = observed.get(section);
            if (sectionValue instanceof Map<?, ?> sectionMap) {
                @SuppressWarnings("unchecked")
                Map<String, Object> sm = (Map<String, Object>) sectionMap;
                for (Map.Entry<String, Object> e : sm.entrySet()) {
                    if (!report.containsKey(e.getKey())) {
                        report.put(e.getKey(), e.getValue());
                    }
                }
            }
        }
        observed.put("stateFileLoaded", Boolean.valueOf(stateLoaded));
        if (reportFile != null) {
            // Keep the observed map free of the report-only mirrors above.
            report.put("observed", observed);
            writeJsonAtomic(reportFile, report);
        }
    }

    private List<Map<String, Object>> snapshotEntries() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (SnapshotTuple t : completedSnapshots) {
            out.add(t.toEntry());
        }
        return out;
    }

    // --------------------------------------------------------------- helpers

    private void addCheck(String id, boolean passed, Object observedValue) {
        Map<String, Object> c = entry(
                "id", id,
                "passed", Boolean.valueOf(passed),
                "observed", observedValue);
        checks.add(c);
        if (!passed) {
            addError("check failed: " + id);
        }
    }

    private void addError(String message) {
        errors.add(message);
    }

    private void bumpFrameCount(String kind) {
        frameCounts.merge(kind, Long.valueOf(1L), Long::sum);
    }

    private long longObserved(String key) {
        Object v = observed.get(key);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private void markDead(String message) {
        if (!dead) {
            dead = true;
            addError(message);
        }
    }

    private static String stageError(String prefix, Throwable ex) {
        return prefix + ": " + describe(ex);
    }

    private void markDisconnect(String reason) {
        disconnectReceived = true;
        disconnectReason = reason;
    }

    private static Map<String, Object> quoteEntry(BlockWireMessagesV2.OrderQuoteMessage q) {
        return entry(
                "requestId", q.requestId(),
                "quoteId", q.quoteId(),
                "orderKind", q.orderKind().name(),
                "targetBlockDefId", q.targetBlockDefId(),
                "expectedRevision", Long.valueOf(q.expectedRevision()),
                "quantity", Long.valueOf(q.quantity()),
                "amountMinor", Long.valueOf(q.amountMinor()),
                "currencyId", q.currencyId(),
                "baseMaterialKey", q.baseMaterialKey(),
                "baseMaterialCount", Long.valueOf(q.baseMaterialCount()),
                "deliveryMode", q.deliveryMode(),
                "expiresEpochSec", Long.valueOf(q.expiresEpochSec()),
                "termsFingerprint", q.termsFingerprint());
    }

    private static String describeResponse(Object resp) {
        if (resp == null) {
            return "no-response";
        }
        if (resp instanceof BlockWireMessagesV2.StudioErrorMessage e) {
            return "studio_error " + e.error().name() + "/" + e.detail();
        }
        return resp.getClass().getSimpleName();
    }

    private static Map<String, Object> entry(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }

    private static String describe(Throwable ex) {
        String msg = ex.getMessage();
        return ex.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg);
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 2048 ? value : value.substring(0, 2048);
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static List<String> sortedWireNames(Set<BlockCapability> caps) {
        List<String> names = new ArrayList<>();
        for (BlockCapability cap : caps) {
            names.add(cap.wireName());
        }
        names.sort(String::compareTo);
        return names;
    }

    private static List<String> wireNamesInOrder(Set<BlockCapability> caps) {
        List<String> names = new ArrayList<>();
        for (BlockCapability cap : BlockCapability.ORDER) {
            if (caps.contains(cap)) {
                names.add(cap.wireName());
            }
        }
        return names;
    }

    private static String assemblyKey(String worldKey, int chunkX, int chunkZ,
            long subscriptionEpoch, long chunkGen, long seq, long contentVersion) {
        return worldKey + "|" + chunkX + "|" + chunkZ + "|" + subscriptionEpoch + "|"
                + chunkGen + "|" + seq + "|" + contentVersion;
    }

    private static String peekKind(byte[] raw) {
        String text = new String(raw, StandardCharsets.UTF_8);
        int i = text.indexOf("\"kind\"");
        if (i < 0) {
            return "unknown";
        }
        int colon = text.indexOf(':', i);
        int q1 = text.indexOf('"', colon);
        int q2 = q1 < 0 ? -1 : text.indexOf('"', q1 + 1);
        return (q1 >= 0 && q2 > q1) ? text.substring(q1 + 1, q2) : "unknown";
    }

    private void closeQuietly() {
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (Throwable ignored) {
            // Best effort.
        }
        socket = null;
        in = null;
        out = null;
    }

    private Packet pollPacket(long waitMs) throws IOException {
        long endNanos = System.nanoTime() + Math.max(1L, waitMs) * 1_000_000L;
        while (true) {
            Packet packet = buffer.tryPacket();
            if (packet != null) {
                return packet;
            }
            long remainingMs = (endNanos - System.nanoTime()) / 1_000_000L;
            if (remainingMs <= 0) {
                return null;
            }
            socket.setSoTimeout((int) Math.min(200L, Math.max(1L, remainingMs)));
            try {
                int n = buffer.fill(in);
                if (n < 0) {
                    throw new EOFException("eof while reading packet");
                }
            } catch (SocketTimeoutException timeout) {
                // Clean idle timeout between packets; loop re-checks the deadline.
            }
        }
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

    private static void writeJsonAtomic(Path target, Map<String, Object> value) throws IOException {
        Path absolute = target.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent == null) {
            parent = Path.of(".").toAbsolutePath();
        }
        Files.createDirectories(parent);
        byte[] bytes = Json.encode(value).getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.createTempFile(parent, "p3-wire-", ".tmp");
        boolean moved = false;
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, absolute, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    // -------------------------------------------------------------------- args

    private record ParsedArgs(String mode, String host, int port, String username,
            String runId, String runExecutionId, Path stateFile, Path reportFile,
            Path blocksRoot, Path fuguBlocksConfig, Path readyFile, Path goFile,
            Path resyncDoneFile, Path tokenDoneFile, Path releaseFile,
            Path claimReadyFile, Path giveDoneFile, long deadlineMs) {}

    private static final class InvalidInputException extends RuntimeException {
        private InvalidInputException(String message) {
            super(message);
        }
    }

    private static ParsedArgs parseArgs(String[] args) {
        Set<String> known = Set.of("--mode", "--host", "--port", "--username",
                "--state-file", "--report", "--out", "--run-id", "--runId", "--run-execution-id",
                "--runExecutionId", "--blocks-root", "--fugu-blocks-config",
                "--ready-file", "--go-file", "--resync-done-file", "--token-done-file",
                "--release-file", "--claim-ready-file", "--give-done-file", "--deadline-ms");
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!known.contains(arg)) {
                throw new IllegalArgumentException("unknown argument: " + arg);
            }
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("missing value for " + arg);
            }
            i++;
        }
        String mode = requiredValue(args, "--mode");
        Set<String> modes = Set.of(MODE_CREATOR_SETUP, MODE_BUYER_FREE, MODE_MATERIAL_ORDER,
                MODE_UNPUBLISH_CLAIM, MODE_HOLD_SYNC, MODE_DELETE_GENERAL, MODE_HOLD_ONLINE);
        if (!modes.contains(mode)) {
            throw new IllegalArgumentException("--mode is not supported: " + mode);
        }
        String host = requiredValue(args, "--host");
        if (!host.equals("127.0.0.1") && !host.equals("::1")) {
            throw new IllegalArgumentException("--host must be loopback (127.0.0.1 or ::1)");
        }
        int port;
        try {
            port = Integer.parseInt(requiredValue(args, "--port"));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("--port must be an integer 1..65535");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("--port must be 1..65535");
        }
        if (isForbiddenPort(port)) {
            throw new IllegalArgumentException("--port " + port + " is a shared/reserved port, refused");
        }
        String username = requiredValue(args, "--username");
        if (username.isBlank() || username.length() > 16) {
            throw new IllegalArgumentException("--username must be 1..16 chars");
        }
        String expectedUser = MODE_BUYER_FREE.equals(mode) ? "fugubot2" : "fugubot1";
        if (!expectedUser.equals(username)) {
            throw new IllegalArgumentException(
                    "--username must be " + expectedUser + " for mode " + mode);
        }
        String reportValue = firstValue(args, "--report", "--out");
        if (reportValue == null || reportValue.isBlank()) {
            throw new IllegalArgumentException("--report is required");
        }
        Path stateFile = null;
        if (!MODE_HOLD_ONLINE.equals(mode)) {
            stateFile = pathOrNull(requiredValue(args, "--state-file"));
        } else {
            stateFile = pathOrNull(extractValue(args, "--state-file"));
        }
        long deadlineMs;
        String deadlineValue = extractValue(args, "--deadline-ms");
        if (deadlineValue != null) {
            try {
                deadlineMs = Long.parseLong(deadlineValue);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("--deadline-ms must be a positive integer");
            }
            if (deadlineMs <= 0) {
                throw new IllegalArgumentException("--deadline-ms must be > 0");
            }
        } else {
            deadlineMs = switch (mode) {
                case MODE_CREATOR_SETUP -> 300_000L;
                case MODE_HOLD_SYNC, MODE_HOLD_ONLINE -> 180_000L;
                default -> 180_000L;
            };
        }
        return new ParsedArgs(mode, host, port, username,
                blankToNull(firstValue(args, "--run-id", "--runId")),
                blankToNull(firstValue(args, "--run-execution-id", "--runExecutionId")),
                stateFile,
                Path.of(reportValue).toAbsolutePath().normalize(),
                pathOrNull(extractValue(args, "--blocks-root")),
                pathOrNull(extractValue(args, "--fugu-blocks-config")),
                pathOrNull(extractValue(args, "--ready-file")),
                pathOrNull(extractValue(args, "--go-file")),
                pathOrNull(extractValue(args, "--resync-done-file")),
                pathOrNull(extractValue(args, "--token-done-file")),
                pathOrNull(extractValue(args, "--release-file")),
                pathOrNull(extractValue(args, "--claim-ready-file")),
                pathOrNull(extractValue(args, "--give-done-file")),
                deadlineMs);
    }

    private static boolean isForbiddenPort(int port) {
        return port == 8787 || port == 28895 || port == 25565
                || (port >= 1123 && port <= 1125) || (port >= 25575 && port <= 25577);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String requiredValue(String[] args, String name) {
        String value = extractValue(args, name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private static String firstValue(String[] args, String... names) {
        for (String name : names) {
            String v = extractValue(args, name);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private static Path pathOrNull(String value) {
        return value == null || value.isBlank()
                ? null : Path.of(value).toAbsolutePath().normalize();
    }

    private static P3E2EWireClient lenientClient(String[] args) {
        String mode = firstNonBlank(extractValue(args, "--mode"), "unknown");
        String host = firstNonBlank(extractValue(args, "--host"), "");
        String username = firstNonBlank(extractValue(args, "--username"), "unknown");
        long deadlineMs = parseLongLenient(extractValue(args, "--deadline-ms"), 0L);
        return new P3E2EWireClient(new ParsedArgs(mode, host,
                parsePortLenient(extractValue(args, "--port")), username,
                blankToNull(extractValue(args, "--run-id")),
                blankToNull(firstValue(args, "--run-execution-id", "--runExecutionId")),
                pathOrNull(extractValue(args, "--state-file")),
                pathOrNull(firstValue(args, "--report", "--out")),
                pathOrNull(extractValue(args, "--blocks-root")),
                pathOrNull(extractValue(args, "--fugu-blocks-config")),
                pathOrNull(extractValue(args, "--ready-file")),
                pathOrNull(extractValue(args, "--go-file")),
                pathOrNull(extractValue(args, "--resync-done-file")),
                pathOrNull(extractValue(args, "--token-done-file")),
                pathOrNull(extractValue(args, "--release-file")),
                pathOrNull(extractValue(args, "--claim-ready-file")),
                pathOrNull(extractValue(args, "--give-done-file")),
                deadlineMs));
    }

    private static String extractValue(String[] args, String name) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
        }
        return null;
    }

    private static int parsePortLenient(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception ex) {
            return 0;
        }
    }

    private static long parseLongLenient(String value, long fallback) {
        try {
            return Long.parseLong(value);
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static String firstNonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    // ------------------------------------------------------------- nested types

    private record AssetInfo(String sha, long mtimeMillis) {}

    private record ShaDetermination(String sha, String source, List<String> candidates) {}

    private record TokenGrantRecord(BlockWireMessagesV2.TokenGrantEntry entry, long receivedNanos) {}

    private record ConfigSecrets(String masterSecret, String deploymentId) {}

    private static final class DraftOutcome {
        private String draftId;
        private String defId;
        private String quoteId;
        private String orderId;
        private String orderStatus;
        private String sha;
        private String shaSource;
        private List<String> firstAssetShas = List.of();
        private List<String> assetShas = List.of();
    }

    private record BlockCoord(int x, int y, int z) implements Comparable<BlockCoord> {
        @Override
        public int compareTo(BlockCoord other) {
            int c = Integer.compare(x, other.x);
            if (c != 0) {
                return c;
            }
            c = Integer.compare(y, other.y);
            if (c != 0) {
                return c;
            }
            return Integer.compare(z, other.z);
        }
    }

    private record AppliedBlockEntry(BlockCoord coord, String blockDefId, long revision,
            int stateIndex) {}

    private static final class SnapshotTuple {
        private final String worldKey;
        private final int chunkX;
        private final int chunkZ;
        private final long chunkGen;
        private final long seq;
        private final long contentVersion;
        private final long subscriptionEpoch;
        private final int totalParts;
        private final long blockCount;
        private final long appliedBlockCount;
        private final String appliedContentHash;
        private final boolean contentApplied;
        private final long completedNanos;
        private String ackRequestId;
        private boolean ackSent;

        private SnapshotTuple(String worldKey, int chunkX, int chunkZ, long chunkGen, long seq,
                long contentVersion, long subscriptionEpoch, int totalParts, long blockCount,
                long appliedBlockCount, String appliedContentHash, boolean contentApplied,
                long completedNanos) {
            this.worldKey = worldKey;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.chunkGen = chunkGen;
            this.seq = seq;
            this.contentVersion = contentVersion;
            this.subscriptionEpoch = subscriptionEpoch;
            this.totalParts = totalParts;
            this.blockCount = blockCount;
            this.appliedBlockCount = appliedBlockCount;
            this.appliedContentHash = appliedContentHash;
            this.contentApplied = contentApplied;
            this.completedNanos = completedNanos;
        }

        private Map<String, Object> toEntry() {
            return entry(
                    "worldKey", worldKey,
                    "chunkX", Long.valueOf(chunkX),
                    "chunkZ", Long.valueOf(chunkZ),
                    "chunkGen", Long.valueOf(chunkGen),
                    "seq", Long.valueOf(seq),
                    "contentVersion", Long.valueOf(contentVersion),
                    "subscriptionEpoch", Long.valueOf(subscriptionEpoch),
                    "totalParts", Long.valueOf(totalParts),
                    "blockCount", Long.valueOf(blockCount),
                    "appliedBlockCount", Long.valueOf(appliedBlockCount),
                    "appliedContentHash", appliedContentHash,
                    "contentApplied", Boolean.valueOf(contentApplied),
                    "ackRequestId", ackRequestId,
                    "ackSent", Boolean.valueOf(ackSent));
        }
    }

    private static final class Assembly {
        private final int totalParts;
        private final Map<Integer, Integer> parts = new LinkedHashMap<>();
        private final Map<Integer, List<String>> partPalettes = new LinkedHashMap<>();
        private final Map<Integer, List<BlockWireMessages.ChunkBlockEntry>> partBlocks =
                new LinkedHashMap<>();
        private final Set<BlockCoord> coords = new HashSet<>();
        private final TreeMap<BlockCoord, AppliedBlockEntry> appliedBlocks = new TreeMap<>();
        private boolean completedRecorded;
        private boolean applyFailed;
        private long appliedBlockCount;
        private String appliedContentHash;

        private Assembly(BlockWireMessagesV2.ChunkSnapshotPartMessage firstPart) {
            this.totalParts = firstPart.totalParts();
        }
    }

    private record Packet(int id, byte[] body) {}

    /** Packet buffer preserved across idle socket timeouts (partial packets survive). */
    private static final class PendingBuffer {
        private byte[] buf = new byte[16_384];
        private int start;
        private int end;

        private int fill(InputStream in) throws IOException {
            ensureWritable(8192);
            int n = in.read(buf, end, buf.length - end);
            if (n > 0) {
                end += n;
            }
            return n;
        }

        private void ensureWritable(int needed) {
            if (end + needed <= buf.length) {
                return;
            }
            int live = end - start;
            if (live + needed <= buf.length) {
                compact();
                return;
            }
            int newCapacity = Math.max(buf.length * 2, live + needed);
            byte[] next = new byte[newCapacity];
            System.arraycopy(buf, start, next, 0, live);
            buf = next;
            start = 0;
            end = live;
        }

        private void compact() {
            int live = end - start;
            if (start != 0) {
                System.arraycopy(buf, start, buf, 0, live);
            }
            start = 0;
            end = live;
        }

        private Packet tryPacket() throws IOException {
            int avail = end - start;
            if (avail == 0) {
                return null;
            }
            int value = 0;
            int shift = 0;
            int i = start;
            boolean complete = false;
            int varBytes = 0;
            while (i < end) {
                int b = buf[i++] & 0xFF;
                varBytes++;
                value |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    complete = true;
                    break;
                }
                shift += 7;
                if (shift >= 35) {
                    throw new IOException("VarInt too large");
                }
            }
            if (!complete) {
                return null;
            }
            if (value <= 0 || value > MAX_PACKET_BYTES) {
                throw new IOException("invalid packet length: " + value);
            }
            if (avail < varBytes + value) {
                return null;
            }
            byte[] payload = new byte[value];
            System.arraycopy(buf, start + varBytes, payload, 0, value);
            start += varBytes + value;
            if (start == end) {
                start = 0;
                end = 0;
            }
            Reader reader = new Reader(payload);
            int id = reader.readVarInt();
            return new Packet(id, reader.remainingBytes());
        }
    }

    private static final class Reader {
        private final byte[] data;
        private int pos;

        private Reader(byte[] data) {
            this.data = data;
        }

        private int readVarInt() {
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

        private String readUtfOrEmpty() {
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

        private long readLong() {
            if (remaining() < 8) {
                return 0L;
            }
            long value = ByteBuffer.wrap(data, pos, 8).order(ByteOrder.BIG_ENDIAN).getLong();
            pos += 8;
            return value;
        }

        private int readInt() {
            if (remaining() < 4) {
                return 0;
            }
            int value = ByteBuffer.wrap(data, pos, 4).order(ByteOrder.BIG_ENDIAN).getInt();
            pos += 4;
            return value;
        }

        private byte[] remainingBytes() {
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

        private void writeVarInt(int value) {
            P3E2EWireClient.writeVarInt(buffer, value);
        }

        private void writeUtf(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            writeVarInt(bytes.length);
            buffer.write(bytes, 0, bytes.length);
        }

        private void writeByte(int value) {
            buffer.write(value & 0xFF);
        }

        private void writeBoolean(boolean value) {
            buffer.write(value ? 1 : 0);
        }

        private void writeUnsignedShort(int value) {
            buffer.write((value >>> 8) & 0xFF);
            buffer.write(value & 0xFF);
        }

        private void writeLong(long value) {
            for (int shift = 56; shift >= 0; shift -= 8) {
                buffer.write((int) ((value >>> shift) & 0xFF));
            }
        }

        private void writeInt(int value) {
            for (int shift = 24; shift >= 0; shift -= 8) {
                buffer.write((value >>> shift) & 0xFF);
            }
        }

        private void writeUuid(UUID uuid) {
            writeLong(uuid.getMostSignificantBits());
            writeLong(uuid.getLeastSignificantBits());
        }

        private void writeRaw(byte[] bytes) {
            buffer.write(bytes, 0, bytes.length);
        }

        private byte[] toBytes() {
            return buffer.toByteArray();
        }
    }

    /** Minimal JSON parser for the flat shared state object (plus nested tolerance). */
    private static final class JsonParser {
        private final String text;
        private int pos;

        private JsonParser(String text) {
            this.text = text;
        }

        private Object parse() {
            Object v = parseValue();
            skipWs();
            if (pos != text.length()) {
                throw new IllegalArgumentException("trailing characters");
            }
            return v;
        }

        private void skipWs() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
        }

        private Object parseValue() {
            skipWs();
            if (pos >= text.length()) {
                throw new IllegalArgumentException("unexpected end");
            }
            char c = text.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> {
                    expect("true");
                    yield Boolean.TRUE;
                }
                case 'f' -> {
                    expect("false");
                    yield Boolean.FALSE;
                }
                case 'n' -> {
                    expect("null");
                    yield null;
                }
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++;
            skipWs();
            if (pos < text.length() && text.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                if (pos >= text.length() || text.charAt(pos) != ':') {
                    throw new IllegalArgumentException("expected ':'");
                }
                pos++;
                map.put(key, parseValue());
                skipWs();
                if (pos < text.length() && text.charAt(pos) == ',') {
                    pos++;
                    continue;
                }
                if (pos < text.length() && text.charAt(pos) == '}') {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("expected ',' or '}'");
            }
        }

        private List<Object> parseArray() {
            List<Object> list = new ArrayList<>();
            pos++;
            skipWs();
            if (pos < text.length() && text.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (pos < text.length() && text.charAt(pos) == ',') {
                    pos++;
                    continue;
                }
                if (pos < text.length() && text.charAt(pos) == ']') {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("expected ',' or ']'");
            }
        }

        private String parseString() {
            if (pos >= text.length() || text.charAt(pos) != '"') {
                throw new IllegalArgumentException("expected string");
            }
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < text.length()) {
                char c = text.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= text.length()) {
                        throw new IllegalArgumentException("bad escape");
                    }
                    char e = text.charAt(pos++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > text.length()) {
                                throw new IllegalArgumentException("bad unicode escape");
                            }
                            sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("bad escape");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Object parseNumber() {
            int start = pos;
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            if (start == pos) {
                throw new IllegalArgumentException("invalid value");
            }
            String num = text.substring(start, pos);
            try {
                if (num.contains(".") || num.contains("e") || num.contains("E")) {
                    return Double.valueOf(num);
                }
                return Long.valueOf(num);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("invalid number");
            }
        }

        private void expect(String literal) {
            if (!text.startsWith(literal, pos)) {
                throw new IllegalArgumentException("expected " + literal);
            }
            pos += literal.length();
        }
    }

    /** Minimal canonical JSON encoder (sorted keys, compact). */
    private static final class Json {
        private Json() {}

        private static String encode(Object value) {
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
            if (value instanceof Double || value instanceof Float) {
                double d = ((Number) value).doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d)) {
                    sb.append("null");
                } else {
                    sb.append(value.toString());
                }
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
                    "unsupported JSON type: " + value.getClass().getName());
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

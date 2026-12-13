package dev.fugu.tv.core.protocol;

import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Codec for the five Fugu TV frames. Payloads are strict JSON (see {@link TvStrictJson})
 * behind the fixed 8-byte header from {@link TvProtocolConstants}. Wrong magic, wrong
 * direction, non-zero flags/reserved, unknown version, an over-limit frame, forbidden
 * payload keys or signed-URL parameters are all rejected explicitly.
 */
public final class TvProtocolCodec {
    private TvProtocolCodec() {
    }

    // ---- encode ----

    public static byte[] encodeStateAnchor(TvStateAnchorFrame frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("connectionId", frame.connectionId());
        map.put("tvId", frame.tvId());
        map.put("subscriptionGeneration", frame.subscriptionGeneration());
        map.put("stateRevision", frame.stateRevision());
        map.put("timelineGeneration", frame.timelineGeneration());
        map.put("queueRevision", frame.queueRevision());
        map.put("explicitSeekSeq", frame.explicitSeekSeq());
        map.put("world", frame.world());
        map.put("x", frame.x());
        map.put("y", frame.y());
        map.put("z", frame.z());
        map.put("facing", frame.facing().name());
        map.put("sizeType", frame.sizeType().name());
        map.put("mountType", frame.mountType().name());
        map.put("ownerUuid", frame.ownerUuid());
        map.put("ownerName", frame.ownerName());
        map.put("permissionMode", frame.permissionMode().name());
        map.put("playState", frame.playState().name());
        map.put("currentMedia", frame.currentMedia() == null ? null : frame.currentMedia().toJsonMap());
        map.put("anchorVideoPosMs", frame.anchorVideoPosMs());
        map.put("anchorServerEpochMs", frame.anchorServerEpochMs());
        map.put("playbackRate", frame.playbackRate());
        map.put("queueLength", frame.queueLength());
        map.put("viewerCount", frame.viewerCount());
        return frame(TvProtocolConstants.stateMagic(), TvProtocolConstants.DIRECTION_S2C, map,
                TvProtocolConstants.MAX_STATE_BYTES);
    }

    public static byte[] encodeStateAnchorFrame(TvStateAnchorFrame frame) throws IOException {
        return encodeStateAnchor(frame);
    }

    public static byte[] encodeQueuePage(TvQueuePageFrame frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("connectionId", frame.connectionId());
        map.put("tvId", frame.tvId());
        map.put("subscriptionGeneration", frame.subscriptionGeneration());
        map.put("queueRevision", frame.queueRevision());
        map.put("pageIndex", frame.pageIndex());
        map.put("totalCount", frame.totalCount());
        map.put("hasMore", frame.hasMore());
        map.put("items", mediaList(frame.items()));
        return frame(TvProtocolConstants.queueMagic(), TvProtocolConstants.DIRECTION_S2C, map,
                TvProtocolConstants.MAX_QUEUE_BYTES);
    }

    public static byte[] encodeQueuePageFrame(TvQueuePageFrame frame) throws IOException {
        return encodeQueuePage(frame);
    }

    public static byte[] encodeHomePage(TvHomePageFrame frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("connectionId", frame.connectionId());
        map.put("tvId", frame.tvId());
        map.put("subscriptionGeneration", frame.subscriptionGeneration());
        map.put("pageIndex", frame.pageIndex());
        map.put("totalCount", frame.totalCount());
        map.put("hasMore", frame.hasMore());
        map.put("shelfId", frame.shelfId());
        map.put("shelfTitle", frame.shelfTitle());
        map.put("queryOrEmpty", frame.queryOrEmpty());
        map.put("items", mediaList(frame.items()));
        return frame(TvProtocolConstants.homeMagic(), TvProtocolConstants.DIRECTION_S2C, map,
                TvProtocolConstants.MAX_HOME_BYTES);
    }

    public static byte[] encodeHomePageFrame(TvHomePageFrame frame) throws IOException {
        return encodeHomePage(frame);
    }

    public static byte[] encodeClockPing(TvClockPingFrame frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        return frame(TvProtocolConstants.clockMagic(), TvProtocolConstants.DIRECTION_C2S,
                clockMap(frame.pingId(), frame.subscriptionGeneration(), frame.clientSendMonoMs(),
                        frame.serverEpochMs(), frame.expiresAtEpochMs()),
                TvProtocolConstants.MAX_CLOCK_BYTES);
    }

    public static byte[] encodeClockPingFrame(TvClockPingFrame frame) throws IOException {
        return encodeClockPing(frame);
    }

    public static byte[] encodeClockPong(TvClockPongFrame frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        return frame(TvProtocolConstants.clockMagic(), TvProtocolConstants.DIRECTION_S2C,
                clockMap(frame.pingId(), frame.subscriptionGeneration(), frame.clientSendMonoMs(),
                        frame.serverEpochMs(), frame.expiresAtEpochMs()),
                TvProtocolConstants.MAX_CLOCK_BYTES);
    }

    public static byte[] encodeClockPongFrame(TvClockPongFrame frame) throws IOException {
        return encodeClockPong(frame);
    }

    public static byte[] encodeClientAction(TvClientAction action) throws IOException {
        Objects.requireNonNull(action, "action");
        Map<String, Object> map = new LinkedHashMap<>();
        if (action instanceof TvPlaybackAction playback) {
            map.put("kind", "playback");
            map.put("tvId", playback.tvId());
            map.put("requestId", playback.requestId());
            map.put("command", playback.command().name());
            map.put("explicitSeekSeq", playback.explicitSeekSeq());
            map.put("targetVideoPosMs", playback.targetVideoPosMs());
            map.put("playbackRate", playback.playbackRate());
        } else if (action instanceof TvSyncQueryAction sync) {
            map.put("kind", "sync_query");
            map.put("tvId", sync.tvId());
            map.put("requestId", sync.requestId());
            map.put("lastAppliedStateRevision", sync.lastAppliedStateRevision());
        } else if (action instanceof TvPurchaseAction.RequestQuote quote) {
            map.put("kind", "purchase_quote");
            map.put("requestId", quote.requestId());
            map.put("buyerUuid", quote.buyerUuid());
            map.put("skuId", quote.skuId());
            map.put("quantity", quote.quantity());
            map.put("expectedCurrencyId", quote.expectedCurrencyId());
            map.put("expectedCurrencyScale", quote.expectedCurrencyScale());
            map.put("expectedUnitPriceMinor", quote.expectedUnitPriceMinor());
        } else if (action instanceof TvPurchaseAction.SubmitOrder submit) {
            map.put("kind", "purchase_submit");
            map.put("requestId", submit.requestId());
            map.put("buyerUuid", submit.buyerUuid());
            map.put("stableOrderId", submit.stableOrderId());
            map.put("quoteId", submit.quoteId());
            map.put("skuId", submit.skuId());
            map.put("quantity", submit.quantity());
            map.put("currencyId", submit.currencyId());
            map.put("currencyScale", submit.currencyScale());
            map.put("unitPriceMinor", submit.unitPriceMinor());
            map.put("catalogGeneration", submit.catalogGeneration());
            map.put("termsFingerprint", submit.termsFingerprint());
            map.put("quoteExpiresAtEpochMs", submit.quoteExpiresAtEpochMs());
        } else if (action instanceof TvPurchaseAction.QueryOrderStatus query) {
            map.put("kind", "purchase_query");
            map.put("requestId", query.requestId());
            map.put("buyerUuid", query.buyerUuid());
            map.put("stableOrderId", query.stableOrderId());
        } else {
            throw new IllegalArgumentException("Unsupported TvClientAction: " + action.getClass().getName());
        }
        return frame(TvProtocolConstants.actionMagic(), TvProtocolConstants.DIRECTION_C2S, map,
                TvProtocolConstants.MAX_ACTION_BYTES);
    }

    public static byte[] encodeAction(TvClientAction action) throws IOException {
        return encodeClientAction(action);
    }

    public static byte[] encodeActionC2S(TvClientAction action) throws IOException {
        return encodeClientAction(action);
    }

    // ---- decode ----

    public static TvStateAnchorFrame decodeStateAnchor(byte[] raw) throws IOException {
        Map<String, Object> map = payload(raw, TvProtocolConstants.stateMagic(),
                TvProtocolConstants.DIRECTION_S2C, TvProtocolConstants.MAX_STATE_BYTES, "FTV1");
        try {
            TvStrictJson.requireExactKeys(map, "connectionId", "tvId", "subscriptionGeneration",
                    "stateRevision", "timelineGeneration", "queueRevision", "explicitSeekSeq", "world",
                    "x", "y", "z", "facing", "sizeType", "mountType", "ownerUuid", "ownerName",
                    "permissionMode", "playState", "currentMedia", "anchorVideoPosMs",
                    "anchorServerEpochMs", "playbackRate", "queueLength", "viewerCount");
            Object mediaRaw = map.get("currentMedia");
            TvSharedMediaView media = mediaRaw == null ? null
                    : TvSharedMediaView.fromJsonMap(TvStrictJson.requireObject(map, "currentMedia"));
            return new TvStateAnchorFrame(
                    TvStrictJson.requireString(map, "connectionId"),
                    TvStrictJson.requireString(map, "tvId"),
                    TvStrictJson.requireLong(map, "subscriptionGeneration"),
                    TvStrictJson.requireLong(map, "stateRevision"),
                    TvStrictJson.requireLong(map, "timelineGeneration"),
                    TvStrictJson.requireLong(map, "queueRevision"),
                    TvStrictJson.requireLong(map, "explicitSeekSeq"),
                    TvStrictJson.requireString(map, "world"),
                    TvStrictJson.requireDouble(map, "x"),
                    TvStrictJson.requireDouble(map, "y"),
                    TvStrictJson.requireDouble(map, "z"),
                    parseEnum(TvFacing.class, TvStrictJson.requireString(map, "facing")),
                    parseEnum(TvSizeType.class, TvStrictJson.requireString(map, "sizeType")),
                    parseEnum(TvMountType.class, TvStrictJson.requireString(map, "mountType")),
                    TvStrictJson.requireString(map, "ownerUuid"),
                    TvStrictJson.requireString(map, "ownerName"),
                    parseEnum(TvStateAnchorFrame.PermissionMode.class,
                            TvStrictJson.requireString(map, "permissionMode")),
                    parseEnum(TvStateAnchorFrame.PlayState.class,
                            TvStrictJson.requireString(map, "playState")),
                    media,
                    TvStrictJson.requireLong(map, "anchorVideoPosMs"),
                    TvStrictJson.requireLong(map, "anchorServerEpochMs"),
                    TvStrictJson.requireDouble(map, "playbackRate"),
                    TvStrictJson.requireInt(map, "queueLength"),
                    TvStrictJson.requireInt(map, "viewerCount"));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid FTV1 payload", e);
        }
    }

    public static TvStateAnchorFrame decodeStateAnchorFrame(byte[] raw) throws IOException {
        return decodeStateAnchor(raw);
    }

    public static TvQueuePageFrame decodeQueuePage(byte[] raw) throws IOException {
        Map<String, Object> map = payload(raw, TvProtocolConstants.queueMagic(),
                TvProtocolConstants.DIRECTION_S2C, TvProtocolConstants.MAX_QUEUE_BYTES, "FTQ1");
        try {
            TvStrictJson.requireExactKeys(map, "connectionId", "tvId", "subscriptionGeneration",
                    "queueRevision", "pageIndex", "totalCount", "hasMore", "items");
            return new TvQueuePageFrame(
                    TvStrictJson.requireString(map, "connectionId"),
                    TvStrictJson.requireString(map, "tvId"),
                    TvStrictJson.requireLong(map, "subscriptionGeneration"),
                    TvStrictJson.requireLong(map, "queueRevision"),
                    TvStrictJson.requireInt(map, "pageIndex"),
                    TvStrictJson.requireInt(map, "totalCount"),
                    TvStrictJson.requireBoolean(map, "hasMore"),
                    mediaFromList(TvStrictJson.requireArray(map, "items")));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid FTQ1 payload", e);
        }
    }

    public static TvQueuePageFrame decodeQueuePageFrame(byte[] raw) throws IOException {
        return decodeQueuePage(raw);
    }

    public static TvHomePageFrame decodeHomePage(byte[] raw) throws IOException {
        Map<String, Object> map = payload(raw, TvProtocolConstants.homeMagic(),
                TvProtocolConstants.DIRECTION_S2C, TvProtocolConstants.MAX_HOME_BYTES, "FTH1");
        try {
            TvStrictJson.requireExactKeys(map, "connectionId", "tvId", "subscriptionGeneration",
                    "pageIndex", "totalCount", "hasMore", "shelfId", "shelfTitle", "queryOrEmpty", "items");
            return new TvHomePageFrame(
                    TvStrictJson.requireString(map, "connectionId"),
                    TvStrictJson.requireString(map, "tvId"),
                    TvStrictJson.requireLong(map, "subscriptionGeneration"),
                    TvStrictJson.requireInt(map, "pageIndex"),
                    TvStrictJson.requireInt(map, "totalCount"),
                    TvStrictJson.requireBoolean(map, "hasMore"),
                    TvStrictJson.requireString(map, "shelfId"),
                    TvStrictJson.requireString(map, "shelfTitle"),
                    TvStrictJson.requireString(map, "queryOrEmpty"),
                    mediaFromList(TvStrictJson.requireArray(map, "items")));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid FTH1 payload", e);
        }
    }

    public static TvHomePageFrame decodeHomePageFrame(byte[] raw) throws IOException {
        return decodeHomePage(raw);
    }

    public static TvClockPingFrame decodeClockPing(byte[] raw) throws IOException {
        Map<String, Object> map = payload(raw, TvProtocolConstants.clockMagic(),
                TvProtocolConstants.DIRECTION_C2S, TvProtocolConstants.MAX_CLOCK_BYTES, "FTK1 ping");
        try {
            TvStrictJson.requireExactKeys(map, "pingId", "subscriptionGeneration", "clientSendMonoMs",
                    "serverEpochMs", "expiresAtEpochMs");
            return new TvClockPingFrame(clockPingId(map), TvStrictJson.requireLong(map, "subscriptionGeneration"),
                    TvStrictJson.requireLong(map, "clientSendMonoMs"),
                    TvStrictJson.requireLong(map, "serverEpochMs"),
                    TvStrictJson.requireLong(map, "expiresAtEpochMs"));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid FTK1 ping payload", e);
        }
    }

    public static TvClockPingFrame decodeClockPingFrame(byte[] raw) throws IOException {
        return decodeClockPing(raw);
    }

    public static TvClockPongFrame decodeClockPong(byte[] raw) throws IOException {
        Map<String, Object> map = payload(raw, TvProtocolConstants.clockMagic(),
                TvProtocolConstants.DIRECTION_S2C, TvProtocolConstants.MAX_CLOCK_BYTES, "FTK1 pong");
        try {
            TvStrictJson.requireExactKeys(map, "pingId", "subscriptionGeneration", "clientSendMonoMs",
                    "serverEpochMs", "expiresAtEpochMs");
            return new TvClockPongFrame(clockPingId(map), TvStrictJson.requireLong(map, "subscriptionGeneration"),
                    TvStrictJson.requireLong(map, "clientSendMonoMs"),
                    TvStrictJson.requireLong(map, "serverEpochMs"),
                    TvStrictJson.requireLong(map, "expiresAtEpochMs"));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid FTK1 pong payload", e);
        }
    }

    public static TvClockPongFrame decodeClockPongFrame(byte[] raw) throws IOException {
        return decodeClockPong(raw);
    }

    public static TvClientAction decodeClientAction(byte[] raw) throws IOException {
        Map<String, Object> map = payload(raw, TvProtocolConstants.actionMagic(),
                TvProtocolConstants.DIRECTION_C2S, TvProtocolConstants.MAX_ACTION_BYTES, "FTC1");
        try {
            String kind = TvStrictJson.requireString(map, "kind");
            return switch (kind) {
                case "playback" -> decodePlayback(map);
                case "sync_query" -> decodeSyncQuery(map);
                case "purchase_quote" -> decodePurchaseQuote(map);
                case "purchase_submit" -> decodePurchaseSubmit(map);
                case "purchase_query" -> decodePurchaseQuery(map);
                default -> throw new IllegalArgumentException("Unknown FTC1 action kind: " + kind);
            };
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid FTC1 payload", e);
        }
    }

    public static TvClientAction decodeAction(byte[] raw) throws IOException {
        return decodeClientAction(raw);
    }

    public static TvClientAction decodeActionC2S(byte[] raw) throws IOException {
        return decodeClientAction(raw);
    }

    // ---- helpers ----

    private static TvPlaybackAction decodePlayback(Map<String, Object> map) {
        TvStrictJson.requireExactKeys(map, "kind", "tvId", "requestId", "command", "explicitSeekSeq",
                "targetVideoPosMs", "playbackRate");
        return new TvPlaybackAction(
                TvStrictJson.requireString(map, "tvId"),
                TvStrictJson.requireString(map, "requestId"),
                parseEnum(TvPlaybackAction.PlaybackCommand.class, TvStrictJson.requireString(map, "command")),
                TvStrictJson.requireLong(map, "explicitSeekSeq"),
                TvStrictJson.requireLong(map, "targetVideoPosMs"),
                TvStrictJson.requireDouble(map, "playbackRate"));
    }

    private static TvSyncQueryAction decodeSyncQuery(Map<String, Object> map) {
        TvStrictJson.requireExactKeys(map, "kind", "tvId", "requestId", "lastAppliedStateRevision");
        return new TvSyncQueryAction(
                TvStrictJson.requireString(map, "tvId"),
                TvStrictJson.requireString(map, "requestId"),
                TvStrictJson.requireLong(map, "lastAppliedStateRevision"));
    }

    private static TvPurchaseAction decodePurchaseQuote(Map<String, Object> map) {
        TvStrictJson.requireExactKeys(map, "kind", "requestId", "buyerUuid", "skuId", "quantity",
                "expectedCurrencyId", "expectedCurrencyScale", "expectedUnitPriceMinor");
        return new TvPurchaseAction.RequestQuote(
                TvStrictJson.requireString(map, "requestId"),
                TvStrictJson.requireString(map, "buyerUuid"),
                TvStrictJson.requireString(map, "skuId"),
                TvStrictJson.requireInt(map, "quantity"),
                TvStrictJson.requireString(map, "expectedCurrencyId"),
                TvStrictJson.requireInt(map, "expectedCurrencyScale"),
                TvStrictJson.requireLong(map, "expectedUnitPriceMinor"));
    }

    private static TvPurchaseAction decodePurchaseSubmit(Map<String, Object> map) {
        TvStrictJson.requireExactKeys(map, "kind", "requestId", "buyerUuid", "stableOrderId", "quoteId",
                "skuId", "quantity", "currencyId", "currencyScale", "unitPriceMinor", "catalogGeneration",
                "termsFingerprint", "quoteExpiresAtEpochMs");
        return new TvPurchaseAction.SubmitOrder(
                TvStrictJson.requireString(map, "requestId"),
                TvStrictJson.requireString(map, "buyerUuid"),
                TvStrictJson.requireString(map, "stableOrderId"),
                TvStrictJson.requireString(map, "quoteId"),
                TvStrictJson.requireString(map, "skuId"),
                TvStrictJson.requireInt(map, "quantity"),
                TvStrictJson.requireString(map, "currencyId"),
                TvStrictJson.requireInt(map, "currencyScale"),
                TvStrictJson.requireLong(map, "unitPriceMinor"),
                TvStrictJson.requireString(map, "catalogGeneration"),
                TvStrictJson.requireString(map, "termsFingerprint"),
                TvStrictJson.requireLong(map, "quoteExpiresAtEpochMs"));
    }

    private static TvPurchaseAction decodePurchaseQuery(Map<String, Object> map) {
        TvStrictJson.requireExactKeys(map, "kind", "requestId", "buyerUuid", "stableOrderId");
        return new TvPurchaseAction.QueryOrderStatus(
                TvStrictJson.requireString(map, "requestId"),
                TvStrictJson.requireString(map, "buyerUuid"),
                TvStrictJson.requireString(map, "stableOrderId"));
    }

    private static byte[] frame(byte[] magic, byte direction, Map<String, Object> payload, int maxBytes)
            throws IOException {
        TvPayloadSafetyGuard.validateForEncode(payload);
        byte[] body;
        try {
            body = TvStrictJson.stringifyUtf8(payload);
        } catch (IllegalArgumentException e) {
            throw new IOException("Payload is not strictly serializable", e);
        }
        byte[] out = new byte[TvProtocolConstants.HEADER_BYTES + body.length];
        System.arraycopy(magic, 0, out, 0, 4);
        out[4] = (byte) TvProtocolConstants.VERSION;
        out[5] = direction;
        out[6] = TvProtocolConstants.FLAGS;
        out[7] = TvProtocolConstants.RESERVED;
        System.arraycopy(body, 0, out, TvProtocolConstants.HEADER_BYTES, body.length);
        if (out.length > maxBytes) {
            throw new IOException("TV frame exceeds limit " + maxBytes + ": " + out.length);
        }
        return out;
    }

    private static Map<String, Object> payload(byte[] raw, byte[] magic, byte direction, int maxBytes,
            String label) throws IOException {
        if (raw == null || raw.length < TvProtocolConstants.HEADER_BYTES) {
            throw new IOException(label + " frame is null/truncated");
        }
        if (raw.length > maxBytes) {
            throw new IOException(label + " frame exceeds limit " + maxBytes + ": " + raw.length);
        }
        for (int i = 0; i < 4; i++) {
            if (raw[i] != magic[i]) {
                throw new IOException(label + " frame has wrong magic (expected "
                        + new String(magic, StandardCharsets.US_ASCII) + ")");
            }
        }
        if (raw[4] != (byte) TvProtocolConstants.VERSION) {
            throw new IOException(label + " frame has unsupported version: " + (raw[4] & 0xFF));
        }
        if (raw[5] != direction) {
            throw new IOException(label + " frame has wrong direction: " + (raw[5] & 0xFF));
        }
        if (raw[6] != 0) {
            throw new IOException(label + " frame has unknown flags: " + (raw[6] & 0xFF));
        }
        if (raw[7] != 0) {
            throw new IOException(label + " frame has non-zero reserved byte");
        }
        byte[] body = new byte[raw.length - TvProtocolConstants.HEADER_BYTES];
        System.arraycopy(raw, TvProtocolConstants.HEADER_BYTES, body, 0, body.length);
        Map<String, Object> map;
        try {
            map = TvStrictJson.parseObjectUtf8(body);
            TvPayloadSafetyGuard.validateForDecode(map);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid " + label + " JSON payload", e);
        }
        return map;
    }

    private static Map<String, Object> clockMap(String pingId, long subscriptionGeneration, long clientSendMonoMs,
            long serverEpochMs, long expiresAtEpochMs) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("pingId", pingId);
        map.put("subscriptionGeneration", subscriptionGeneration);
        map.put("clientSendMonoMs", clientSendMonoMs);
        map.put("serverEpochMs", serverEpochMs);
        map.put("expiresAtEpochMs", expiresAtEpochMs);
        return map;
    }

    private static String clockPingId(Map<String, Object> map) {
        return TvStrictJson.requireString(map, "pingId");
    }

    private static List<Object> mediaList(List<TvSharedMediaView> items) {
        List<Object> list = new ArrayList<>(items.size());
        for (TvSharedMediaView item : items) {
            list.add(item.toJsonMap());
        }
        return list;
    }

    @SuppressWarnings("unchecked")
    private static List<TvSharedMediaView> mediaFromList(List<Object> rawItems) {
        List<TvSharedMediaView> items = new ArrayList<>(rawItems.size());
        for (Object raw : rawItems) {
            if (!(raw instanceof Map<?, ?> itemMap)) {
                throw new IllegalArgumentException("media item must be an object");
            }
            items.add(TvSharedMediaView.fromJsonMap((Map<String, Object>) itemMap));
        }
        return items;
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String raw) {
        return TvSharedMediaView.parseEnum(type, raw, type.getSimpleName());
    }
}

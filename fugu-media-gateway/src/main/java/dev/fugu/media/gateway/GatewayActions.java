package dev.fugu.media.gateway;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;

/** Import / read-token / preview. HTTP layer in {@link MediaGatewayMain} delegates here. */
public final class GatewayActions {
    public static final String READ_AUDIENCE = "media-read";
    private static final Semaphore PREVIEW_GATE = new Semaphore(2);

    static Semaphore previewGate() {
        return PREVIEW_GATE;
    }

    public record Reply(int status, String contentType, byte[] body) {
        public static Reply json(int status, String json) {
            return new Reply(status, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
        }

        public static Reply png(byte[] png) {
            return new Reply(200, "image/png", png);
        }

        public static Reply ogg(byte[] ogg) {
            return new Reply(200, InspectService.VOICE_MIME, ogg);
        }
    }

    private GatewayActions() {}

    public static Reply importUrl(
            TokenService tokens,
            AssetStore assets,
            InspectService inspect,
            String url,
            String subject,
            DiscordCdnFetcher.Transport transport,
            int maxBytes) {
        if (!validSubject(subject)) {
            return Reply.json(400, "{\"ok\":false,\"code\":\"BAD_SUBJECT\"}");
        }
        Optional<String> rejected = DiscordCdnUrls.reject(url);
        if (rejected.isPresent()) {
            return Reply.json(400, "{\"ok\":false,\"code\":\"" + rejected.get() + "\"}");
        }
        java.net.URI uri = DiscordCdnUrls.parse(url).orElseThrow();
        DiscordCdnFetcher.Download downloaded;
        try {
            downloaded = DiscordCdnFetcher.follow(uri, transport, maxBytes, DiscordCdnFetcher.MAX_REDIRECTS);
        } catch (DiscordCdnFetcher.CdnRejected ex) {
            return Reply.json(400, "{\"ok\":false,\"code\":\"" + ex.code() + "\"}");
        } catch (IOException ex) {
            return Reply.json(502, "{\"ok\":false,\"code\":\"CDN_IO\"}");
        }
        InspectService.Result inspected = inspect.inspect(downloaded.body(), downloaded.contentType());
        if (!inspected.ok()) {
            int status =
                    ("OVERSIZED".equals(inspected.code()) || "VOICE_OVERSIZED".equals(inspected.code()))
                            ? 413
                            : 400;
            return Reply.json(
                    status,
                    "{\"ok\":false,\"code\":\""
                            + inspected.code()
                            + "\",\"detail\":\""
                            + escape(inspected.detail())
                            + "\"}");
        }
        String mime = inspected.effectiveMime();
        try {
            AssetStore.AssetMeta meta =
                    InspectService.VOICE_MIME.equals(mime)
                            ? assets.putVoice(
                                    downloaded.body(), subject, inspected.durationMs(), inspected.waveformBase64())
                            : assets.put(downloaded.body(), mime, subject);
            String token = tokens.issue(boundSubject(subject, meta.assetId()), READ_AUDIENCE);
            StringBuilder json =
                    new StringBuilder(
                            "{\"ok\":true,\"assetId\":\""
                                    + meta.assetId()
                                    + "\",\"mime\":\""
                                    + meta.mime()
                                    + "\",\"bytes\":"
                                    + meta.bytes());
            if (meta.isVoice()) {
                json.append(",\"durationMs\":").append(meta.durationMs());
            }
            json.append(",\"readToken\":\"").append(token).append("\"}");
            return Reply.json(200, json.toString());
        } catch (IOException ex) {
            return Reply.json(500, "{\"ok\":false,\"code\":\"STORE_FAIL\"}");
        }
    }

    public static Reply readToken(TokenService tokens, AssetStore assets, String assetId, String subject) {
        if (!validSubject(subject)) {
            return Reply.json(400, "{\"ok\":false,\"code\":\"BAD_SUBJECT\"}");
        }
        String id = canonicalUuid(assetId);
        if (id == null) {
            return Reply.json(400, "{\"ok\":false,\"code\":\"BAD_ASSET\"}");
        }
        Optional<AssetStore.GoneReason> gone = assets.goneReason(id);
        if (gone.isPresent()) {
            return Reply.json(410, "{\"ok\":false,\"code\":\"ASSET_" + gone.get().name() + "\"}");
        }
        Optional<AssetStore.AssetMeta> meta = assets.get(id);
        if (meta.isEmpty()) {
            return Reply.json(404, "{\"ok\":false,\"code\":\"UNKNOWN_ASSET\"}");
        }
        String token = tokens.issue(boundSubject(subject, id), READ_AUDIENCE);
        AssetStore.AssetMeta m = meta.get();
        StringBuilder json =
                new StringBuilder(
                        "{\"ok\":true,\"assetId\":\""
                                + m.assetId()
                                + "\",\"mime\":\""
                                + m.mime()
                                + "\",\"bytes\":"
                                + m.bytes());
        if (m.isVoice()) {
            json.append(",\"durationMs\":").append(m.durationMs());
        }
        json.append(",\"readToken\":\"").append(token).append("\"}");
        return Reply.json(200, json.toString());
    }

    /**
     * Bearer-header-only byte endpoint ({@code /v1/assets/<id>/bytes}): same HMAC/deployment/
     * expiry/subject binding and one-time JTI consumption as {@link #previewBytes}, but never
     * accepts a query-string token (that is {@link #viewBytes}). Voice assets ({@code audio/ogg})
     * are returned as the original Ogg bytes without transcoding; image assets are returned as
     * the preview PNG from {@code previewWithToken}, not the originally uploaded bytes.
     */
    public static Reply rawBytes(
            TokenService tokens, AssetStore assets, String deploymentId, String assetId, String bearer) {
        if (bearer == null || !bearer.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Reply.json(401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
        }
        return previewWithToken(
                tokens, assets, deploymentId, assetId, bearer.substring(7).trim(), null, 0, false);
    }

    /**
     * Serves a still PNG, or an animation when {@code accept} asks for {@link AnimPng#CONTENT_TYPE}.
     * The read token is consumed before encode so a decompression bomb cannot be replayed.
     * Voice assets bypass PNG encoding and are served as raw Ogg (see {@link #rawBytes}).
     */
    public static Reply previewBytes(
            TokenService tokens, AssetStore assets, String deploymentId, String assetId, String bearer) {
        return previewBytes(tokens, assets, deploymentId, assetId, bearer, null);
    }

    public static Reply previewBytes(
            TokenService tokens,
            AssetStore assets,
            String deploymentId,
            String assetId,
            String bearer,
            String accept) {
        return previewBytes(tokens, assets, deploymentId, assetId, bearer, accept, 0);
    }

    public static Reply previewBytes(
            TokenService tokens,
            AssetStore assets,
            String deploymentId,
            String assetId,
            String bearer,
            String accept,
            int maxEdge) {
        if (bearer == null || !bearer.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Reply.json(401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
        }
        return previewWithToken(
                tokens, assets, deploymentId, assetId, bearer.substring(7).trim(), accept, maxEdge, true);
    }

    /**
     * Browser-safe view endpoint ({@code GET /v1/view/<assetId>?t=<readToken>}).
     * Enforces the exact same HMAC, deploymentId, expiry, subject assetId match, and one-time jti consumption
     * as {@link #previewBytes}, while keeping {@code /v1/assets/<id>/bytes} strictly Bearer-header only.
     */
    public static Reply viewBytes(
            TokenService tokens,
            AssetStore assets,
            String deploymentId,
            String assetId,
            String queryToken) {
        if (queryToken == null || queryToken.isBlank()) {
            return Reply.json(401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
        }
        return previewWithToken(
                tokens, assets, deploymentId, assetId, queryToken.trim(), null, 0, false);
    }

    private static Reply previewWithToken(
            TokenService tokens,
            AssetStore assets,
            String deploymentId,
            String assetId,
            String token,
            String accept,
            int maxEdge,
            boolean allowAnimationHeader) {
        if (token == null || token.isBlank()) {
            return Reply.json(401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
        }
        TokenService.ParsedToken parsed = tokens.parse(token, READ_AUDIENCE, deploymentId);
        if (parsed.error().isPresent()) {
            return Reply.json(401, "{\"ok\":false,\"code\":\"" + parsed.error().get() + "\"}");
        }
        TokenService.Claims claims = parsed.claims().orElseThrow();
        String id = canonicalUuid(assetId);
        if (id == null) {
            return Reply.json(400, "{\"ok\":false,\"code\":\"BAD_ASSET\"}");
        }
        if (claims.subject() == null || !claims.subject().endsWith("|" + id)) {
            return Reply.json(403, "{\"ok\":false,\"code\":\"ASSET_MISMATCH\"}");
        }
        if (!PREVIEW_GATE.tryAcquire()) {
            return Reply.json(429, "{\"ok\":false,\"code\":\"BUSY\"}");
        }
        try {
            if (!assets.consumeJti(claims.jti(), claims.exp())) {
                return Reply.json(401, "{\"ok\":false,\"code\":\"TOKEN_REPLAY\"}");
            }
            Optional<AssetStore.GoneReason> gone = assets.goneReason(id);
            if (gone.isPresent()) {
                return Reply.json(410, "{\"ok\":false,\"code\":\"ASSET_" + gone.get().name() + "\"}");
            }
            Optional<byte[]> raw;
            try {
                raw = assets.readBytes(id);
            } catch (IOException ex) {
                return Reply.json(500, "{\"ok\":false,\"code\":\"READ_FAIL\"}");
            }
            if (raw.isEmpty()) {
                return Reply.json(404, "{\"ok\":false,\"code\":\"UNKNOWN_ASSET\"}");
            }
            // B-261: voice assets are served as the original Ogg bytes; no preview transcode.
            Optional<AssetStore.AssetMeta> voiceMeta = assets.get(id);
            if (voiceMeta.isPresent() && voiceMeta.get().isVoice()) {
                return Reply.ogg(raw.get());
            }
            boolean allowAnim = allowAnimationHeader && maxEdge <= 0 && PreviewEncoder.wantsAnimation(accept);
            PreviewPng.Result preview = PreviewEncoder.encode(raw.get(), allowAnim);
            if (!preview.ok()) {
                return Reply.json(415, "{\"ok\":false,\"code\":\"" + preview.code() + "\"}");
            }
            if (maxEdge > 0) {
                PreviewPng.Result thumb = PreviewPng.resize(preview.png(), maxEdge);
                if (!thumb.ok()) {
                    return Reply.json(415, "{\"ok\":false,\"code\":\"" + thumb.code() + "\"}");
                }
                return Reply.png(thumb.png());
            }
            if (preview.animation()) {
                return new Reply(200, AnimPng.CONTENT_TYPE, preview.png());
            }
            return Reply.png(preview.png());
        } finally {
            PREVIEW_GATE.release();
        }
    }

    private static boolean validSubject(String subject) {
        return subject != null
                && !subject.isBlank()
                && subject.length() <= 80
                && subject.indexOf('"') < 0
                && subject.indexOf('|') < 0;
    }

    private static String boundSubject(String subject, String assetId) {
        return subject + "|" + assetId;
    }

    public static String canonicalUuid(String assetId) {
        if (assetId == null) {
            return null;
        }
        try {
            return UUID.fromString(assetId).toString();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}

package dev.fugu.map.gateway.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fugu.map.core.mesh.BlockRenderCategory;
import dev.fugu.map.core.mesh.ChunkSectionInput;
import dev.fugu.map.core.mesh.CustomBlockOverlayInput;
import dev.fugu.map.core.mesh.CustomBlockRenderLayer;
import dev.fugu.map.core.mesh.GreedySectionMesher;
import dev.fugu.map.core.mesh.MapMesh3DCodec;
import dev.fugu.map.core.mesh.MeshBlockFacing;
import dev.fugu.map.core.mesh.PrimitiveShape;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.protocol.MapActorDeltaCodec.ActorDelta;
import dev.fugu.map.core.protocol.MapActorDeltaCodec.Frame;
import dev.fugu.map.gateway.proxy.VanillaTextureArrayPacker;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WebBundleIntegrityTest {

    private static final String EXPECTED_THREE_SHA256 =
            "8ACD07F8038B419C68744D1A94D24B26E3A203479B59640B08E557864CE928D6";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final List<String> REQUIRED_RESOURCES = List.of(
            "/web/vendor/three.module.min.js",
            "/web/vendor/THREE-LICENSE.txt",
            "/web/vendor/OrbitControls.js",
            "/web/login.html",
            "/web/assets/login.css",
            "/web/assets/login.js",
            "/web/index.html",
            "/web/assets/map.css",
            "/web/assets/codecs.js",
            "/web/assets/renderer3d.js",
            "/web/assets/renderer2d.js",
            "/web/assets/jukebox.js",
            "/web/assets/app.js"
    );

    private static final List<String> FIRST_PARTY_WEB_RESOURCES = List.of(
            "/web/login.html",
            "/web/assets/login.css",
            "/web/assets/login.js",
            "/web/index.html",
            "/web/assets/map.css",
            "/web/assets/codecs.js",
            "/web/assets/renderer3d.js",
            "/web/assets/renderer2d.js",
            "/web/assets/jukebox.js",
            "/web/assets/app.js",
            "/web/vendor/OrbitControls.js"
    );

    private static final List<String> FIRST_PARTY_JS_MODULES = List.of(
            "/web/assets/app.js",
            "/web/assets/codecs.js",
            "/web/assets/renderer3d.js",
            "/web/assets/renderer2d.js",
            "/web/assets/jukebox.js",
            "/web/assets/login.js"
    );

    private static final List<Pattern> FORBIDDEN_CDN_PATTERNS = List.of(
            Pattern.compile("https?://cdn\\.", Pattern.CASE_INSENSITIVE),
            Pattern.compile("unpkg\\.com", Pattern.CASE_INSENSITIVE),
            Pattern.compile("jsdelivr", Pattern.CASE_INSENSITIVE),
            Pattern.compile("cdnjs", Pattern.CASE_INSENSITIVE),
            Pattern.compile("fonts\\.googleapis\\.com", Pattern.CASE_INSENSITIVE),
            Pattern.compile("fonts\\.gstatic\\.com", Pattern.CASE_INSENSITIVE)
    );

    private static final List<Pattern> FORBIDDEN_XSS_CSP_PATTERNS = List.of(
            Pattern.compile("\\binnerHTML\\b"),
            Pattern.compile("\\bouterHTML\\b"),
            Pattern.compile("\\binsertAdjacentHTML\\b"),
            Pattern.compile("document\\.write"),
            Pattern.compile("\\beval\\s*\\("),
            Pattern.compile("\\bnew\\s+Function\\b"),
            Pattern.compile("<script(?![^>]*\\bsrc\\s*=)[^>]*>", Pattern.CASE_INSENSITIVE),
            Pattern.compile("<style\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bon[a-z]+\\s*=\\s*[\"']", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bstyle\\s*=\\s*[\"']", Pattern.CASE_INSENSITIVE),
            Pattern.compile("javascript\\s*:", Pattern.CASE_INSENSITIVE),
            Pattern.compile("https?://", Pattern.CASE_INSENSITIVE)
    );

    @Test
    void vendorThreeSha256MatchesPinnedBundleAndResourcesExist() throws IOException, NoSuchAlgorithmException {
        for (String path : REQUIRED_RESOURCES) {
            try (InputStream in = WebBundleIntegrityTest.class.getResourceAsStream(path)) {
                assertNotNull(in, "missing web resource: " + path);
                byte[] bytes = in.readAllBytes();
                assertTrue(bytes.length > 0, "empty web resource: " + path);
            }
        }

        byte[] threeBytes = readResourceBytes("/web/vendor/three.module.min.js");
        String sha256 = HexFormat.of().withUpperCase().formatHex(
                MessageDigest.getInstance("SHA-256").digest(threeBytes));
        assertEquals(EXPECTED_THREE_SHA256, sha256, "three.module.min.js SHA-256 mismatch");

        String orbitControls = readResourceText("/web/vendor/OrbitControls.js");
        assertTrue(orbitControls.contains("from './three.module.min.js';"),
                "OrbitControls must use relative import ./three.module.min.js");
        assertFalse(orbitControls.contains("from 'three'"),
                "OrbitControls must not use bare 'three' specifier");
    }

    @Test
    void strictCspAndNoExternalCdnOrDangerousDomSinks() throws IOException {
        for (String path : REQUIRED_RESOURCES) {
            if (path.endsWith(".txt")) {
                continue;
            }
            String content = readResourceText(path);
            for (Pattern cdn : FORBIDDEN_CDN_PATTERNS) {
                assertFalse(cdn.matcher(content).find(),
                        "Forbidden external CDN pattern " + cdn.pattern() + " in " + path);
            }
        }

        for (String path : FIRST_PARTY_WEB_RESOURCES) {
            String content = readResourceText(path);
            for (Pattern bad : FORBIDDEN_XSS_CSP_PATTERNS) {
                assertFalse(bad.matcher(content).find(),
                        "Forbidden CSP/XSS pattern " + bad.pattern() + " in " + path);
            }
        }
    }

    @Test
    void emojiPickerWhisperTargetsAndChatEnhancementsPresentWithoutDangerousSinks() throws IOException {
        String indexHtml = readResourceText("/web/index.html");
        for (String id : List.of(
                "btn-emoji-picker",
                "emoji-picker-popover",
                "emoji-search",
                "emoji-grid",
                "whisper-target-list",
                "whisper-target",
                "chat-input",
                "chat-log")) {
            assertTrue(indexHtml.contains("id=\"" + id + "\""), "index.html must contain #" + id);
        }
        assertTrue(indexHtml.contains("list=\"whisper-target-list\""),
                "whisper-target input must reference the datalist");

        String appJs = readResourceText("/web/assets/app.js");
        for (String token : List.of(
                "/map/api/emojis",
                "emoji_catalog",
                "recentChats",
                "webOnlyNotice",
                "/map/api/whisper/targets",
                "whisper-target-list",
                "btn-emoji-picker",
                "emoji-picker-popover",
                "emoji-search",
                "emoji-grid",
                "[Web閲覧中へ送信]",
                "返信",
                "囁き")) {
            assertTrue(appJs.contains(token), "app.js must contain token: " + token);
        }
        // CSP sink checks are also enforced for the whole bundle by strictCspAndNoExternalCdnOrDangerousDomSinks.
        for (Pattern bad : FORBIDDEN_XSS_CSP_PATTERNS) {
            assertFalse(bad.matcher(appJs).find(), "Forbidden pattern in app.js: " + bad.pattern());
            assertFalse(bad.matcher(indexHtml).find(), "Forbidden pattern in index.html: " + bad.pattern());
        }

        String mapCss = readResourceText("/web/assets/map.css");
        for (String token : List.of(
                ".emoji-picker-popover", ".emoji-grid", ".chat-source-badge", ".chat-webonly-badge")) {
            assertTrue(mapCss.contains(token), "map.css must contain: " + token);
        }
    }

    @Test
    void visualQaRound2SubscribeThrottleRetryAndEmojiFallbackFixesArePresent() throws IOException {
        String appJs = readResourceText("/web/assets/app.js");
        String mapCss = readResourceText("/web/assets/map.css");

        // P1-2: throttle raised above the server's 4/sec boundary and rate_limited auto-retry.
        assertTrue(appJs.contains("SUBSCRIBE_THROTTLE_MS = 320"), "subscribe throttle must be 320ms");
        assertFalse(appJs.contains("SUBSCRIBE_THROTTLE_MS = 250"), "old 250ms throttle must be gone");
        assertTrue(appJs.contains("msg.code === 'rate_limited' || msg.error === 'rate_limited'"),
                "rate_limited must be detected via code or error");
        int errorCaseIdx = appJs.indexOf("case 'error':");
        assertTrue(errorCaseIdx >= 0, "WS error case missing");
        String errorCase = appJs.substring(errorCaseIdx, appJs.indexOf("default:", errorCaseIdx));
        assertTrue(errorCase.contains("state.lastSubscribeKey = '';"),
                "rate_limited must reset lastSubscribeKey so the retry is not deduped away");
        assertTrue(errorCase.contains("subscribeRateLimitRetries < 3"),
                "rate_limited retry must be capped at 3 attempts");
        assertTrue(errorCase.contains("subscribeRateLimitRetries += 1"), "retry counter must increment");
        assertTrue(errorCase.contains("}, 600);"), "retry must fire after 600ms");
        assertTrue(errorCase.contains("scheduleChunkSubscription(Math.floor(center.x / 16), Math.floor(center.z / 16), { isRetry: true })"),
                "retry must resubscribe around the current center as isRetry so the 3-retry cap is not reset on send");
        assertTrue(appJs.contains("state.subscribeRateLimitRetries = 0;"),
                "retry counter must reset on FM3D receipt / world switch / WS open (not inside emit())");

        // P1-3/P2-1 + B-242h W3: picker image failures render a muted
        // "未対応" tile (the alias label below keeps the name readable)
        // instead of a bare '?' or duplicated text.
        int pickerIdx = appJs.indexOf("function renderEmojiGrid");
        int chatImgIdx = appJs.indexOf("chat-emoji-fallback");
        assertTrue(pickerIdx >= 0 && chatImgIdx > pickerIdx, "renderEmojiGrid / chat fallback not found");
        String pickerSection = appJs.substring(pickerIdx, appJs.indexOf("async function loadEmojis()", pickerIdx));
        assertTrue(pickerSection.contains("emoji-picker-fallback"), "picker fallback element missing");
        assertTrue(pickerSection.contains("fallback.setAttribute('aria-hidden', 'true')"),
                "picker fallback must be aria-hidden");
        assertTrue(pickerSection.contains("fallback.textContent = '未対応';"),
                "picker fallback must render the muted 未対応 placeholder");
        assertFalse(pickerSection.contains("fallback.textContent = '?';"),
                "picker fallback must not render a bare '?' (B-242h W3)");
        assertFalse(pickerSection.contains("createTextNode(`:${entry.name}:`)"),
                "picker fallback must not duplicate the :alias: label text");
        // Chat-body emoji failures render a styled span that keeps the
        // :name: text visible (outside the picker function).
        assertTrue(appJs.contains("fallback.className = 'chat-emoji-fallback';"),
                "chat body emoji fallback span must be preserved");
        assertTrue(appJs.contains("fallback.textContent = `:${emojiName}:`;"),
                "chat body emoji fallback must keep the :name: text");

        assertTrue(mapCss.contains(".emoji-picker-fallback {"), "fallback tile CSS missing");
        int fallbackIdx = mapCss.indexOf(".emoji-picker-fallback {");
        String fallbackRule = mapCss.substring(fallbackIdx, mapCss.indexOf("}", fallbackIdx));
        assertTrue(fallbackRule.contains("height: 24px;"), "fallback tile must stay 24px tall");
        assertTrue(fallbackRule.contains("font-size: 9px;"), "fallback tile must fit 未対応 at 9px");
        assertTrue(fallbackRule.contains("white-space: nowrap;"), "fallback text must not wrap");
        int labelIdx = mapCss.indexOf(".emoji-picker-label {");
        assertTrue(labelIdx >= 0, "emoji-picker-label rule missing");
        String labelRule = mapCss.substring(labelIdx, mapCss.indexOf("}", labelIdx));
        assertTrue(labelRule.contains("max-width: 100%;"), "label must cap its width");
        assertTrue(labelRule.contains("overflow: hidden;"), "label must hide overflow");
        // B-242h W3: two-line clamp replaces the one-line ellipsis so long
        // aliases (e.g. :valorant...:) stay readable; the full name remains
        // available via the title attribute (asserted in the B-242h test).
        assertTrue(labelRule.contains("display: -webkit-box;"), "label must use -webkit-box clamp");
        assertTrue(labelRule.contains("-webkit-box-orient: vertical;"), "label clamp must be vertical");
        assertTrue(labelRule.contains("-webkit-line-clamp: 2;"), "label must clamp to two lines");
        assertTrue(labelRule.contains("line-clamp: 2;"), "label must declare standard line-clamp: 2");
        assertTrue(labelRule.contains("min-height: 25px;"), "label must reserve two lines so card height is stable");
        assertFalse(labelRule.contains("white-space: nowrap;"), "label must not force one-line truncation (B-242h W3)");
        assertFalse(labelRule.contains("text-overflow: ellipsis;"), "label must not ellipsize to one line (B-242h W3)");
    }

    @Test
    void patrolRateLimitRetryCapAndWsLifecycleFixesArePresent() throws IOException {
        String appJs = readResourceText("/web/assets/app.js");

        // P1-1: emit() must not reset the retry counter (that made the 3-retry cap unreachable).
        int scheduleIdx = appJs.indexOf("function scheduleChunkSubscription(cx, cz, { isRetry = false } = {})");
        assertTrue(scheduleIdx >= 0, "scheduleChunkSubscription must accept an isRetry option");
        int updateWorldIdx = appJs.indexOf("function updateWorldControls()", scheduleIdx);
        assertTrue(updateWorldIdx > scheduleIdx, "updateWorldControls must follow scheduleChunkSubscription");
        String scheduleSection = appJs.substring(scheduleIdx, updateWorldIdx);
        int emitIdx = scheduleSection.indexOf("const emit = () => {");
        assertTrue(emitIdx >= 0, "emit() missing in scheduleChunkSubscription");
        String emitSection = scheduleSection.substring(emitIdx, scheduleSection.indexOf("const elapsed =", emitIdx));
        assertFalse(emitSection.contains("subscribeRateLimitRetries = 0"),
                "emit() must not reset subscribeRateLimitRetries on send (3-retry cap would never apply)");
        int notRetryIdx = scheduleSection.indexOf("if (!isRetry)");
        assertTrue(notRetryIdx >= 0, "non-retry subscribe calls must be distinguished via isRetry");
        int retryClearIdx = scheduleSection.indexOf("window.clearTimeout(state.subscribeRetryTimer);");
        int retryZeroIdx = scheduleSection.indexOf("state.subscribeRetryTimer = 0;");
        assertTrue(retryClearIdx >= 0 && retryZeroIdx > retryClearIdx,
                "non-retry subscribe must clearTimeout(state.subscribeRetryTimer) before zeroing it");
        int keyCheckIdx = scheduleSection.indexOf("if (key !== state.lastSubscribeKey)");
        assertTrue(keyCheckIdx >= 0, "new-target check via lastSubscribeKey missing");
        int resetIdx = scheduleSection.indexOf("state.subscribeRateLimitRetries = 0;", keyCheckIdx);
        assertTrue(resetIdx > keyCheckIdx && resetIdx < emitIdx,
                "retry counter must reset for a new target before emit(), not inside emit()");
        assertTrue(notRetryIdx < keyCheckIdx && keyCheckIdx < resetIdx && resetIdx < emitIdx,
                "if (!isRetry) < key !== state.lastSubscribeKey < subscribeRateLimitRetries = 0 < const emit = must hold");
        int notRetryBraceIdx = scheduleSection.indexOf('{', notRetryIdx);
        assertTrue(notRetryBraceIdx > notRetryIdx, "if (!isRetry) opening brace missing");
        int notRetryDepth = 0;
        int notRetryCloseIdx = -1;
        for (int i = notRetryBraceIdx; i < scheduleSection.length(); i++) {
            char c = scheduleSection.charAt(i);
            if (c == '{') {
                notRetryDepth++;
            } else if (c == '}') {
                notRetryDepth--;
                if (notRetryDepth == 0) {
                    notRetryCloseIdx = i;
                    break;
                }
            }
        }
        assertTrue(notRetryCloseIdx > resetIdx,
                "if (!isRetry) block must close after the retry-counter reset");
        assertTrue(keyCheckIdx > notRetryIdx && keyCheckIdx < notRetryCloseIdx,
                "key !== state.lastSubscribeKey must be inside the if (!isRetry) block");
        assertTrue(resetIdx > notRetryIdx && resetIdx < notRetryCloseIdx,
                "subscribeRateLimitRetries = 0 must be inside the if (!isRetry) block");
        assertTrue(retryClearIdx > notRetryIdx && retryClearIdx < notRetryCloseIdx,
                "window.clearTimeout(state.subscribeRetryTimer) must be inside the if (!isRetry) block");
        assertTrue(retryZeroIdx > notRetryIdx && retryZeroIdx < notRetryCloseIdx,
                "state.subscribeRetryTimer = 0 must be inside the if (!isRetry) block");
        assertTrue(notRetryIdx < retryClearIdx && retryClearIdx < retryZeroIdx && retryZeroIdx < notRetryCloseIdx,
                "if (!isRetry) < clearTimeout(state.subscribeRetryTimer) < state.subscribeRetryTimer = 0 < block close must hold");

        // P1-1: rate_limited retry re-enters as isRetry so it does not reset the counter.
        int errorCaseIdx = appJs.indexOf("case 'error':");
        assertTrue(errorCaseIdx >= 0, "WS error case missing");
        String errorCase = appJs.substring(errorCaseIdx, appJs.indexOf("default:", errorCaseIdx));
        assertTrue(errorCase.contains(
                        "scheduleChunkSubscription(Math.floor(center.x / 16), Math.floor(center.z / 16), { isRetry: true })"),
                "rate_limited retry must call scheduleChunkSubscription with { isRetry: true }");

        // P1-1: receiving an FM3D frame proves the server accepted the subscription.
        int binaryIdx = appJs.indexOf("function handleBinaryFrame");
        assertTrue(binaryIdx >= 0, "handleBinaryFrame missing");
        int fm3dIdx = appJs.indexOf("if (magic === MAGIC_FM3D) {", binaryIdx);
        assertTrue(fm3dIdx >= 0, "MAGIC_FM3D branch missing");
        String fm3dSection = appJs.substring(fm3dIdx, appJs.indexOf("} else if (magic === MAGIC_FMA2) {", fm3dIdx));
        assertTrue(fm3dSection.contains("state.subscribeRateLimitRetries = 0;"),
                "MAGIC_FM3D receipt must reset subscribeRateLimitRetries");

        // P2-1: WS open resets retry state, clears stale retry timer, and resyncs POV.
        int connectIdx = appJs.indexOf("function connectWebSocket()");
        assertTrue(connectIdx >= 0, "connectWebSocket missing");
        int openIdx = appJs.indexOf("ws.addEventListener('open', () => {", connectIdx);
        assertTrue(openIdx >= 0, "WS open handler missing");
        String openSection = appJs.substring(openIdx, appJs.indexOf("ws.addEventListener('message'", openIdx));
        assertTrue(openSection.contains("state.subscribeRateLimitRetries = 0;"),
                "WS open must reset subscribeRateLimitRetries");
        assertTrue(openSection.contains("window.clearTimeout(state.subscribeRetryTimer);"),
                "WS open must clear a leftover subscribeRetryTimer");
        assertTrue(openSection.contains("state.subscribeRetryTimer = 0;"),
                "WS open must zero subscribeRetryTimer after clearing");
        assertTrue(openSection.contains("if (state.pov && state.pov.targetUuid)"),
                "WS open must guard POV resync on an active pov target");
        assertTrue(openSection.contains(
                        "sendWsJson({ type: 'pov_start', targetUuid: state.pov.targetUuid, mode: state.pov.mode })"),
                "WS open must resend pov_start to resync server-side POV state");
        int openRetryClearIdx = openSection.indexOf("clearTimeout(state.subscribeRetryTimer)");
        int openRetryZeroIdx = openSection.indexOf("state.subscribeRetryTimer = 0;");
        assertTrue(openRetryClearIdx >= 0 && openRetryZeroIdx > openRetryClearIdx,
                "WS open must clearTimeout(state.subscribeRetryTimer) before zeroing it");
        int povGuardIdx = openSection.indexOf("if (state.pov && state.pov.targetUuid)");
        int povStartIdx = openSection.indexOf(
                "sendWsJson({ type: 'pov_start', targetUuid: state.pov.targetUuid, mode: state.pov.mode })");
        assertTrue(povGuardIdx >= 0 && povStartIdx > povGuardIdx,
                "WS open pov_start must follow the state.pov guard");
        int povGuardBraceIdx = openSection.indexOf('{', povGuardIdx);
        assertTrue(povGuardBraceIdx > povGuardIdx, "state.pov guard opening brace missing");
        int povDepth = 0;
        int povCloseIdx = -1;
        for (int i = povGuardBraceIdx; i < openSection.length(); i++) {
            char c = openSection.charAt(i);
            if (c == '{') {
                povDepth++;
            } else if (c == '}') {
                povDepth--;
                if (povDepth == 0) {
                    povCloseIdx = i;
                    break;
                }
            }
        }
        assertTrue(povCloseIdx > povStartIdx,
                "pov_start must be before the state.pov guard closing brace");
        assertTrue(povGuardIdx < povStartIdx && povStartIdx < povCloseIdx,
                "state.pov guard < pov_start < guard close must hold");

        // P2-1: WS close clears pending subscribe/retry timers and the pending target.
        int closeIdx = appJs.indexOf("ws.addEventListener('close',", connectIdx);
        assertTrue(closeIdx >= 0, "WS close handler missing");
        String closeSection = appJs.substring(closeIdx, appJs.indexOf("function bindUiEvents()", closeIdx));
        assertTrue(closeSection.contains("window.clearTimeout(state.subscribeRetryTimer);"),
                "WS close must clear subscribeRetryTimer");
        assertTrue(closeSection.contains("state.subscribeRetryTimer = 0;"),
                "WS close must zero subscribeRetryTimer");
        assertTrue(closeSection.contains("window.clearTimeout(state.pendingSubscribeTimer);"),
                "WS close must clear pendingSubscribeTimer");
        assertTrue(closeSection.contains("state.pendingSubscribeTimer = 0;"),
                "WS close must zero pendingSubscribeTimer");
        assertTrue(closeSection.contains("state.pendingSubscribeTarget = null;"),
                "WS close must drop pendingSubscribeTarget");
        int closeRetryClearIdx = closeSection.indexOf("clearTimeout(state.subscribeRetryTimer)");
        int closeRetryZeroIdx = closeSection.indexOf("state.subscribeRetryTimer = 0;");
        assertTrue(closeRetryClearIdx >= 0 && closeRetryZeroIdx > closeRetryClearIdx,
                "WS close must clearTimeout(state.subscribeRetryTimer) before zeroing it");
        int closePendingClearIdx = closeSection.indexOf("clearTimeout(state.pendingSubscribeTimer)");
        int closePendingZeroIdx = closeSection.indexOf("state.pendingSubscribeTimer = 0;");
        assertTrue(closePendingClearIdx >= 0 && closePendingZeroIdx > closePendingClearIdx,
                "WS close must clearTimeout(state.pendingSubscribeTimer) before zeroing it");
    }

    @Test
    void visualQaHiddenModeSwitchPovReasonAndWhisperLabelFixesArePresent() throws IOException {
        String mapCss = readResourceText("/web/assets/map.css");
        String appJs = readResourceText("/web/assets/app.js");
        String indexHtml = readResourceText("/web/index.html");

        // P0-2/P1-1/P2-2: the global [hidden] guard sits at the top of the stylesheet,
        // before display-setting classes that used to override the hidden attribute.
        int hiddenRuleIdx = mapCss.indexOf("[hidden] {");
        assertTrue(hiddenRuleIdx >= 0, "global [hidden] rule missing");
        assertTrue(mapCss.contains("display: none !important;"), "[hidden] must win with !important");
        assertTrue(hiddenRuleIdx < mapCss.indexOf(".viewport-layer"), "[hidden] must precede .viewport-layer");
        assertTrue(hiddenRuleIdx < mapCss.indexOf(".pov-hud"), "[hidden] must precede .pov-hud");
        assertTrue(hiddenRuleIdx < mapCss.indexOf(".control-group"), "[hidden] must precede .control-group");
        assertFalse(mapCss.contains(".emoji-picker-popover[hidden]"),
                "per-component [hidden] override must be removed (covered by the global rule)");

        // P1-2: instant, unambiguous 3D/2D toggle state (no transition, gold active, aria-pressed synced).
        assertTrue(mapCss.contains(".mode-switch .stone-btn {"), "mode-switch button rule missing");
        assertTrue(mapCss.contains("transition: none;"), "mode-switch buttons must switch instantly");
        assertTrue(mapCss.contains(".mode-switch .stone-btn.is-active"), "mode-switch active rule missing");
        assertTrue(appJs.contains("setAttribute('aria-pressed', String(is3d))"), "3D aria-pressed sync missing");
        assertTrue(appJs.contains("setAttribute('aria-pressed', String(!is3d))"), "2D aria-pressed sync missing");
        assertTrue(indexHtml.contains("aria-pressed=\"true\""), "initial pressed state missing in HTML");
        assertTrue(indexHtml.contains("aria-pressed=\"false\""), "initial unpressed state missing in HTML");

        // P2-1: pov_revoked reason codes render in Japanese, unknown codes fall back verbatim.
        assertTrue(appJs.contains("function povRevokedReasonLabel(reason)"), "reason label helper missing");
        for (String pair : List.of(
                "visibility_changed: '公開設定の変更'",
                "target_offline: '対象の退出'",
                "restricted_world: '制限ワールドへ移動'",
                "unauthorized: '権限不足'",
                "party_left: 'パーティ脱退'",
                "session_revoked: '認証失効'")) {
            assertTrue(appJs.contains(pair), "pov reason label missing: " + pair);
        }
        int povLabelIdx = appJs.indexOf("function povRevokedReasonLabel(reason)");
        assertTrue(povLabelIdx >= 0, "reason label helper missing");
        String povLabelSection = appJs.substring(povLabelIdx, appJs.indexOf("function handlePovRevoked", povLabelIdx));
        assertTrue(povLabelSection.contains("Object.hasOwn(labels, reason) ? labels[reason] : reason"),
                "unknown reason codes must fall back verbatim via Object.hasOwn guard");
        assertTrue(povLabelSection.contains("Object.hasOwn(labels, reason)"),
                "povRevokedReasonLabel must use Object.hasOwn(labels, reason) to avoid prototype-inherited labels");
        assertFalse(povLabelSection.contains("labels[reason] || reason"),
                "povRevokedReasonLabel must not use labels[reason] || reason (prototype-inherited keys leak)");
        assertTrue(appJs.contains("povRevokedReasonLabel(String(msg.reason))"),
                "handlePovRevoked must localize the reason code");

        // P2-3: whisper target input has a visible label wrapper synced with the input's hidden state.
        assertTrue(indexHtml.contains("id=\"whisper-target-wrap\""), "whisper-target-wrap missing in HTML");
        assertTrue(indexHtml.contains("class=\"whisper-target-wrap\""), "whisper-target-wrap class missing in HTML");
        assertTrue(indexHtml.contains("<label class=\"control-label\" for=\"whisper-target\">宛先</label>"),
                "whisper target label missing in HTML");
        int wrapIdx = indexHtml.indexOf("id=\"whisper-target-wrap\"");
        int inputIdx = indexHtml.indexOf("id=\"whisper-target\"");
        assertTrue(wrapIdx >= 0 && inputIdx > wrapIdx, "input must be nested inside the wrap");
        assertTrue(mapCss.contains(".whisper-target-wrap {"), "whisper-target-wrap CSS missing");
        assertTrue(mapCss.contains(".whisper-target-wrap .stone-input"), "whisper-target-wrap input CSS missing");
        assertTrue(appJs.contains("getElementById('whisper-target-wrap')"), "wrap element lookup missing");
        assertTrue(appJs.contains("els.whisperTargetWrap.hidden = !visible"), "wrap hidden sync missing");
        assertTrue(appJs.contains("els.whisperTarget.hidden = !visible"), "input hidden sync missing");
        int syncCalls = 0;
        int cursor = 0;
        while (true) {
            int idx = appJs.indexOf("syncWhisperTargetVisibility(", cursor);
            if (idx < 0) {
                break;
            }
            syncCalls++;
            cursor = idx + 1;
        }
        assertTrue(syncCalls >= 4,
                "visibility helper must be declared and called for chat/whisper toggle and target shortcuts, calls=" + syncCalls);
    }

    @Test
    void b242hMapDesignPolishW1W2W3ContractsArePresent() throws IOException {
        String renderer2d = readResourceText("/web/assets/renderer2d.js");
        String renderer3d = readResourceText("/web/assets/renderer3d.js");
        String appJs = readResourceText("/web/assets/app.js");
        String indexHtml = readResourceText("/web/index.html");
        String mapCss = readResourceText("/web/assets/map.css");

        // W1 (P1): exported pure label-layout helper with vertical/horizontal
        // collision candidates, canvas clamping, and a ほかN名 cluster label.
        assertTrue(renderer2d.contains("export function resolveActorLabelLayout("),
                "renderer2d must export resolveActorLabelLayout");
        assertTrue(renderer2d.contains("ほか${memberKeys.length - 1}名"), "cluster label ほかN名 missing");
        assertTrue(renderer2d.contains("memberKeys"), "layout must report cluster memberKeys");
        // Patrol-3 P1-1: the cluster must evict conflicting labels into its
        // memberKeys instead of unconditionally accepting an overlapping
        // fallback rect, so returned rects never overlap in any case.
        assertTrue(renderer2d.contains("chosenConflicts"), "cluster eviction search missing");
        assertTrue(renderer2d.contains("evictedKeys"), "cluster must merge evicted labels into memberKeys");
        assertFalse(renderer2d.contains("clampedRect(clusterWidth, first.sx, first.sy + 18 * scale)"),
                "cluster must not fall back to an unconditional overlapping rect");
        // Patrol-3 P2: off-canvas culling + wider-than-canvas width cap.
        assertTrue(renderer2d.contains("offCanvasMargin"), "off-canvas actor culling missing");
        assertTrue(renderer2d.contains("maxRectWidth"), "label width must be capped to the canvas");
        int drawActorsIdx = renderer2d.indexOf("function drawActors(width, height, dpr)");
        assertTrue(drawActorsIdx >= 0, "drawActors missing");
        String drawActorsSection = renderer2d.substring(
                drawActorsIdx, renderer2d.indexOf("function renderFrame()", drawActorsIdx));
        assertTrue(drawActorsSection.contains("resolveActorLabelLayout("),
                "drawActors must use the collision-avoiding layout");
        assertTrue(drawActorsSection.contains("hitActors.push("), "actor hit areas must be preserved");
        assertTrue(drawActorsSection.contains("reservedRects"), "approximate labels must reserve their rects");

        // W2-1: calm dark-stone (#1F1E1C) empty background + distance fog, no pure-black clear.
        assertTrue(renderer3d.contains("const MAP_EMPTY_BACKGROUND = 0x1f1e1c;"),
                "3D empty background must be the dark-stone 0x1f1e1c");
        assertTrue(renderer3d.contains("renderer.setClearColor(MAP_EMPTY_BACKGROUND, 1);"),
                "3D clear color must use MAP_EMPTY_BACKGROUND");
        assertFalse(renderer3d.contains("0x161412"), "old near-black clear color must be gone");
        assertTrue(renderer3d.contains("scene.background = new THREE.Color(MAP_EMPTY_BACKGROUND);"),
                "3D scene background must be set");
        assertTrue(renderer3d.contains("scene.fog = new THREE.Fog(MAP_EMPTY_BACKGROUND, 200, 700);"),
                "3D fog must fade into the dark-stone background");
        assertTrue(renderer2d.contains("'#1F1E1C'"), "2D empty ground must use #1F1E1C");
        assertFalse(renderer2d.contains("'#141715'"), "old near-black 2D empty ground must be gone");

        // W2-2: 1P/3P buttons are disabled with a reason tooltip in 2D, and
        // their click handlers also guard on the mode. setViewMode re-renders
        // the player list via updateWorldControls, re-enabling them in 3D.
        assertTrue(appJs.contains("const povDisabled = state.mode !== '3D';"), "POV disabled flag missing");
        assertTrue(appJs.contains("b1p.disabled = povDisabled;"), "1P button must be disabled in 2D");
        assertTrue(appJs.contains("b3p.disabled = povDisabled;"), "3P button must be disabled in 2D");
        assertTrue(appJs.contains("'3D 表示で利用可能'"), "disabled POV reason tooltip missing");
        int renderPlayersIdx = appJs.indexOf("function renderPlayers()");
        String renderPlayersSection = appJs.substring(
                renderPlayersIdx, appJs.indexOf("function renderParties()", renderPlayersIdx));
        assertEquals(2, countOccurrences(renderPlayersSection, "if (state.mode !== '3D') return;"),
                "both POV click handlers must no-op outside 3D");
        assertTrue(renderPlayersSection.contains("startPov(actor.uuid, '1P')"), "1P start must be preserved");
        assertTrue(renderPlayersSection.contains("startPov(actor.uuid, '3P')"), "3P start must be preserved");
        int setViewIdx = appJs.indexOf("function setViewMode(nextMode)");
        String setViewSection = appJs.substring(setViewIdx, appJs.indexOf("function startPov", setViewIdx));
        assertTrue(setViewSection.contains("updateWorldControls();"),
                "mode switch must re-render players via updateWorldControls");
        assertTrue(mapCss.contains(".stone-btn:disabled"), "disabled stone-button style must exist");

        // W2-3: static info card under the player list; tabs/paneIds unchanged.
        assertTrue(indexHtml.contains("class=\"panel-info-card\""), "info card missing in pane-players");
        assertTrue(indexHtml.contains("マップの見方"), "info card title missing");
        assertTrue(indexHtml.contains("class=\"panel-info-list\""), "info card list missing");
        assertTrue(indexHtml.contains("1P / 3P 視点は 3D 表示で利用できます"), "info card must explain POV availability");
        int playerListIdx = indexHtml.indexOf("id=\"player-list\"");
        int infoCardIdx = indexHtml.indexOf("class=\"panel-info-card\"");
        assertTrue(playerListIdx >= 0 && infoCardIdx > playerListIdx,
                "info card must sit below the player list inside pane-players");
        String infoCardRule = cssRule(mapCss, ".panel-info-card {");
        assertTrue(infoCardRule.contains("flex-shrink: 0;"), "info card must not be squeezed by the list");
        assertTrue(infoCardRule.contains("#ece4d0"), "info card must use the parchment tone");
        assertTrue(indexHtml.contains("id=\"pane-players\"") && indexHtml.contains("role=\"tabpanel\""),
                "existing tabpanel contract must be preserved");

        // W3-1: emoji picker keeps the full alias in title (button + label)
        // and the label uses the two-line clamp (asserted in detail above).
        int pickerIdx = appJs.indexOf("function renderEmojiGrid");
        String pickerSection = appJs.substring(pickerIdx, appJs.indexOf("async function loadEmojis()", pickerIdx));
        assertTrue(pickerSection.contains("btn.title = `:${entry.alias}:`;"),
                "emoji button title must carry the full alias");
        assertTrue(pickerSection.contains("label.title = `:${entry.alias}:`;"),
                "emoji label title must carry the full alias");
        assertTrue(pickerSection.contains("btn.setAttribute('aria-label', `絵文字 :${entry.alias}: を挿入`);"),
                "emoji button must expose the full alias via aria-label for keyboard focus");
        assertTrue(pickerSection.contains("img.loading = 'lazy';"), "lazy loading contract must be preserved");

        // W3-2: 未対応 placeholder in the picker and a named styled fallback in chat.
        assertTrue(pickerSection.contains("fallback.textContent = '未対応';"), "picker 未対応 placeholder missing");
        assertTrue(pickerSection.contains("未対応の絵文字"), "picker fallback must explain 未対応");
        assertTrue(appJs.contains("fallback.className = 'chat-emoji-fallback';"),
                "chat emoji fallback span missing");
        assertTrue(appJs.contains("fallback.title = '未対応の絵文字';"), "chat emoji fallback title missing");
        assertTrue(mapCss.contains(".chat-emoji-fallback {"), "chat emoji fallback CSS missing");

        // W3-3: whisper body + [囁き]/[Discord]/[MC]/[Web] badge text (and
        // badge borders) must meet WCAG AA 4.5:1 against their *actual*
        // dark backgrounds: the .chat-log background for the whisper body
        // and the .chat-source-badge background for badge text/borders.
        // cssValue matches at a property boundary, so "color" reads the
        // text color and never the "border-color" value (Patrol-3 P1-2).
        String chatLogBackground = cssValue(cssRule(mapCss, ".chat-log {"), "background-color");
        assertEquals("#1a1a1c", chatLogBackground, ".chat-log background must stay #1a1a1c");
        String badgeBackground = cssValue(cssRule(mapCss, ".chat-source-badge {"), "background-color");
        assertEquals("#26262a", badgeBackground, "badge background must stay #26262a");
        assertContrastAtLeast(mapCss, ".chat-line.is-whisper {", "color", chatLogBackground);
        assertContrastAtLeast(mapCss, ".chat-line.is-whisper {", "color", "#222222");
        for (String selector : List.of(
                ".chat-source-badge.is-source-whisper {",
                ".chat-source-badge.is-source-discord {",
                ".chat-source-badge.is-source-mc {",
                ".chat-source-badge.is-source-web {")) {
            assertContrastAtLeast(mapCss, selector, "color", badgeBackground);
            assertContrastAtLeast(mapCss, selector, "border-color", badgeBackground);
        }
        // Old colors must be gone regardless of LF/CRLF line endings
        // (a literal "{\n  color:" check is always false on CRLF files).
        assertFalse(Pattern.compile("\\.chat-line\\.is-whisper\\s*\\{\\s*color:\\s*#e9c9ff\\b")
                        .matcher(mapCss).find(),
                "old low-contrast whisper purple #e9c9ff must be raised");
        assertFalse(mapCss.contains("#e9c9ff"), "old whisper purple must not appear anywhere");
        assertFalse(mapCss.contains("border-color: #6d7fc4;"), "old Discord badge border must be raised");
        assertFalse(mapCss.contains("border-color: #8c6bb0;"), "old whisper badge border must be raised");

        // W3-4: send button label follows the chat mode; API tokens unchanged.
        assertTrue(appJs.contains("function syncChatSendLabel()"), "send-label sync helper missing");
        assertTrue(appJs.contains("state.chatMode === 'whisper' ? '囁き送信' : '送信'"),
                "whisper mode must relabel the send button to 囁き送信");
        assertTrue(countOccurrences(appJs, "syncChatSendLabel();") >= 3,
                "send label must sync on init, whisper entry, and both mode toggles");
        assertTrue(indexHtml.contains("id=\"btn-chat-send\""), "send button id must be preserved");
        assertTrue(appJs.contains("/map/api/whisper") && appJs.contains("/map/api/chat"),
                "chat/whisper endpoints must be unchanged");

        // CSP/CDN invariants still hold for every touched bundle file, and
        // the global [hidden] guard still precedes component rules.
        for (String path : List.of(
                "/web/index.html", "/web/assets/map.css", "/web/assets/app.js",
                "/web/assets/renderer2d.js", "/web/assets/renderer3d.js")) {
            String content = readResourceText(path);
            for (Pattern bad : FORBIDDEN_XSS_CSP_PATTERNS) {
                assertFalse(bad.matcher(content).find(), "Forbidden CSP/XSS pattern " + bad.pattern() + " in " + path);
            }
            for (Pattern cdn : FORBIDDEN_CDN_PATTERNS) {
                assertFalse(cdn.matcher(content).find(), "Forbidden CDN pattern in " + path);
            }
        }
        int hiddenIdx = mapCss.indexOf("[hidden] {");
        assertTrue(hiddenIdx >= 0 && hiddenIdx < mapCss.indexOf(".panel-info-card"),
                "global [hidden] rule must precede the info card rule");
        assertTrue(mapCss.contains("display: none !important;"), "[hidden] !important guard must be preserved");
    }

    @Test
    void b242hRenderer2dLabelLayoutAvoidsOverlapAndClippingViaNode(@TempDir Path tempDir) throws Exception {
        Path rendererPath = tempDir.resolve("renderer2d.mjs");
        Files.writeString(rendererPath, readResourceText("/web/assets/renderer2d.js"), StandardCharsets.UTF_8);
        Path runnerPath = tempDir.resolve("verify-labels.mjs");
        String script = """
                const rendererUri = process.argv[2];
                const { resolveActorLabelLayout } = await import(rendererUri);
                const measure = (t) => t.length * 7;
                const sameSpot = resolveActorLabelLayout([
                  { key: 'u1', label: 'fugubot1', sx: 200, sy: 150 },
                  { key: 'u2', label: 'fugubot2', sx: 200, sy: 150 },
                ], 400, 300, 1, measure);
                const edge = resolveActorLabelLayout([
                  { key: 'e1', label: 'edgeplayer', sx: 4, sy: 4 },
                  { key: 'e2', label: 'cornerbot', sx: 396, sy: 296 },
                ], 400, 300, 1, measure);
                const crowdedEntries = [];
                for (let i = 1; i <= 8; i++) {
                  crowdedEntries.push({ key: 'c' + i, label: 'bot' + i, sx: 200, sy: 150 });
                }
                const crowded = resolveActorLabelLayout(crowdedEntries, 400, 300, 1, measure);
                const reservedRect = { x: 150, y: 160, width: 100, height: 13 };
                const reserved = resolveActorLabelLayout([
                  { key: 'r1', label: 'fugubot1', sx: 200, sy: 150 },
                ], 400, 300, 1, measure, [reservedRect]);
                const tinyEntries = [];
                for (let i = 1; i <= 20; i++) {
                  tinyEntries.push({ key: 't' + i, label: 'bot' + i, sx: 60, sy: 30 });
                }
                const tiny = resolveActorLabelLayout(tinyEntries, 120, 60, 1, measure);
                const crowded40Entries = [];
                for (let i = 1; i <= 40; i++) {
                  crowded40Entries.push({ key: 'k' + i, label: 'bot' + i, sx: 200, sy: 150 });
                }
                const crowded40 = resolveActorLabelLayout(crowded40Entries, 400, 300, 1, measure);
                const invalid = resolveActorLabelLayout([
                  null,
                  'not-an-object',
                  { key: 'bad-offcanvas', label: 'ghost', sx: -999, sy: -999 },
                  { key: 'bad-nan', label: 'nanbot', sx: NaN, sy: 100 },
                  { key: 'bad-label', label: null, sx: 100, sy: 100 },
                  { key: 'ok1', label: 'fugubot1', sx: 200, sy: 150 },
                ], 400, 300, 1, measure, [null, { x: NaN, y: 0, width: 10, height: 10 }]);
                const wide = resolveActorLabelLayout([
                  { key: 'w1', label: 'w'.repeat(100), sx: 200, sy: 150 },
                ], 400, 300, 1, measure);
                const slim = (labels) => labels.map((l) => ({
                  key: l.key, label: l.label, x: l.x, y: l.y, width: l.width, height: l.height,
                  cluster: l.cluster, memberKeys: l.memberKeys,
                }));
                console.log(JSON.stringify({
                  sameSpot: slim(sameSpot),
                  edge: slim(edge),
                  crowded: slim(crowded),
                  reserved: slim(reserved),
                  reservedRect,
                  tiny: slim(tiny),
                  crowded40: slim(crowded40),
                  invalid: slim(invalid),
                  wide: slim(wide),
                }));
                """;
        Files.writeString(runnerPath, script, StandardCharsets.UTF_8);

        Process proc = new ProcessBuilder("node", runnerPath.toString(), rendererPath.toUri().toString())
                .redirectErrorStream(false)
                .start();
        String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(proc.waitFor(15, TimeUnit.SECONDS), "node label-layout test timed out");
        assertEquals(0, proc.exitValue(), "node label-layout test failed: " + stderr);

        JsonNode root = MAPPER.readTree(stdout);
        // Identical positions: both names survive, stacked without overlap.
        JsonNode sameSpot = root.get("sameSpot");
        assertEquals(2, sameSpot.size(), "same-spot labels must both be placed");
        assertEquals("fugubot1", sameSpot.get(0).get("label").asText());
        assertEquals("fugubot2", sameSpot.get(1).get("label").asText());
        assertNoLabelOverlap(sameSpot, 400, 300);
        // Canvas edges: labels clamp inside the canvas.
        assertNoLabelOverlap(root.get("edge"), 400, 300);
        // Eight players on one spot: still no overlap, every key accounted for.
        JsonNode crowded = root.get("crowded");
        assertNoLabelOverlap(crowded, 400, 300);
        assertEquals(8, coveredKeys(crowded).size(), "crowded layout must cover every actor key");
        // Reserved (approximate) rects are respected.
        JsonNode reservedLabel = root.get("reserved").get(0);
        JsonNode reservedRect = root.get("reservedRect");
        assertFalse(rectsOverlap(reservedLabel, reservedRect, 2.0),
                "precise label must not paint over a reserved approximate label");
        // Tiny overcrowded canvas: cluster evicts conflicts, so even the
        // returned rects (cluster included) have zero overlap (Patrol-3 P1-1).
        JsonNode tiny = root.get("tiny");
        assertNoLabelOverlap(tiny, 120, 60);
        assertEquals(20, coveredKeys(tiny).size(), "tiny cluster layout must cover every actor key");
        // Forty actors on one spot: zero overlap, every key covered.
        JsonNode crowded40 = root.get("crowded40");
        assertNoLabelOverlap(crowded40, 400, 300);
        assertEquals(40, coveredKeys(crowded40).size(), "40-actor layout must cover every actor key");
        // Null / non-finite / off-canvas entries are culled, not clamped to
        // an edge pile-up (Patrol-3 P2).
        JsonNode invalid = root.get("invalid");
        assertEquals(1, invalid.size(), "only the valid on-canvas entry must get a label");
        assertEquals("fugubot1", invalid.get(0).get("label").asText());
        assertNoLabelOverlap(invalid, 400, 300);
        // A label wider than the canvas keeps its rect inside the canvas.
        JsonNode wide = root.get("wide");
        assertEquals(1, wide.size(), "wide label must still be placed once");
        assertNoLabelOverlap(wide, 400, 300);
        boolean sawCluster = false;
        for (JsonNode label : tiny) {
            assertTrue(label.get("x").asDouble() >= 0 && label.get("y").asDouble() >= 0
                            && label.get("x").asDouble() + label.get("width").asDouble() <= 120
                            && label.get("y").asDouble() + label.get("height").asDouble() <= 60,
                    "tiny-canvas labels must stay inside the canvas: " + label);
            if (label.get("cluster").asBoolean()) {
                sawCluster = true;
                assertTrue(label.get("label").asText().contains("ほか"), "cluster label must use ほかN名表記");
            }
        }
        assertTrue(sawCluster, "20 actors on a 120x60 canvas must collapse into a cluster label");
    }

    @Test
    void round1PatrolChatWhisperAndPickerRegressionsAreFixedInAppJs() throws IOException {
        String appJs = readResourceText("/web/assets/app.js");

        // E-P1-09: emoji name/id are captured permatch into locals before the async error handler runs.
        assertTrue(appJs.contains("const emojiName = m[1];"), "emojiName local capture missing");
        assertTrue(appJs.contains("const emojiId = m[2];"), "emojiId local capture missing");
        assertFalse(appJs.contains("img.replaceWith(document.createTextNode(`:${m[1]}:`))"),
                "error handler must not dereference the shared regex match after exec() advances");

        // E-P1-12: chatKeyOf normalizes defaults and the live WS chat case dedups before rendering.
        assertTrue(appJs.contains("const source = entry.source || 'MC';"), "chatKeyOf source default missing");
        assertTrue(appJs.contains("const senderName = entry.senderName || 'Player';"),
                "chatKeyOf senderName default missing");
        int chatCaseIdx = appJs.indexOf("case 'chat':");
        assertTrue(chatCaseIdx >= 0, "WS chat case missing");
        String chatCase = appJs.substring(chatCaseIdx, appJs.indexOf("case 'emoji_catalog':", chatCaseIdx));
        assertTrue(chatCase.contains("state.renderedChatKeys.has(key)"),
                "live WS chat must dedup via renderedChatKeys");
        assertTrue(chatCase.contains("chatKeyOf(chatEntry)"), "live WS chat must share chatKeyOf normalization");

        // E-P1-13: resolved whisper target (server targetName wins) updates lastWhisperFrom.
        assertTrue(appJs.contains("data.targetName.trim()"), "resolvedTarget must prefer data.targetName");
        assertTrue(appJs.contains("state.lastWhisperFrom = resolvedTarget"),
                "lastWhisperFrom must update to the resolved target");
        assertTrue(appJs.contains("`あなた -> ${resolvedTarget}`"), "whisper echo must use resolvedTarget");

        // E-P1-14: Escape closes the emoji picker and returns focus to its button.
        assertTrue(appJs.contains("ev.key === 'Escape'"), "Escape handler missing");
        assertTrue(appJs.contains("els.btnEmojiPicker?.focus()"), "Escape focus return missing");

        // E-P2-11: loadWhisperTargets is inflight-guarded + debounced, and init() has no duplicate call.
        assertTrue(appJs.contains("WHISPER_TARGETS_DEBOUNCE_MS = 2000"), "2s debounce constant missing");
        assertTrue(appJs.contains("whisperTargetsInFlight"), "inflight guard missing");
        assertTrue(appJs.contains("scheduleWhisperTargetsRefresh"), "debounce scheduler missing");
        int initIdx = appJs.indexOf("async function init()");
        assertTrue(initIdx >= 0, "init() missing");
        String initBody = appJs.substring(initIdx);
        int explicitCalls = 0;
        int cursor = 0;
        while (true) {
            int idx = initBody.indexOf("loadWhisperTargets();", cursor);
            if (idx < 0) {
                break;
            }
            explicitCalls++;
            cursor = idx + 1;
        }
        assertEquals(1, explicitCalls,
                "init() must only fetch whisper targets via the periodic timer (applyStateSnapshot covers the first load)");
    }

    @Test
    void allFirstPartyJsModulesPassNodeSyntaxCheck(@TempDir Path tempDir) throws Exception {
        for (String resPath : FIRST_PARTY_JS_MODULES) {
            String base = resPath.substring(resPath.lastIndexOf('/') + 1).replace(".js", ".mjs");
            Path tmp = tempDir.resolve(base);
            Files.writeString(tmp, readResourceText(resPath), StandardCharsets.UTF_8);
            Process proc = new ProcessBuilder("node", "--check", tmp.toString())
                    .redirectErrorStream(true)
                    .start();
            String out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(proc.waitFor(15, TimeUnit.SECONDS), "node --check timed out for " + resPath);
            assertEquals(0, proc.exitValue(), "node --check failed for " + resPath + ": " + out);
        }
    }

    @Test
    void vanillaTextureArrayPackerMatchesWebRendererContract() throws Exception {
        VanillaTextureArrayPacker.PackedTextureArray packed = new VanillaTextureArrayPacker().build(null);
        assertEquals(16, packed.tileSize());
        assertTrue(packed.layerCount() > 0);
        assertEquals(packed.tileSize() * packed.tileSize() * 4 * packed.layerCount(), packed.rgbaBytes().length);

        JsonNode manifest = MAPPER.readTree(packed.manifestJson());
        assertEquals(16, manifest.get("tileSize").asInt());
        assertEquals(packed.layerCount(), manifest.get("layerCount").asInt());
        assertTrue(manifest.has("layers") && manifest.get("layers").isObject());
        assertEquals(0, manifest.get("layers").get("0").asInt());
        int stoneId = VanillaTextureArrayPacker.textureLayerIdForBlock("stone");
        assertTrue(manifest.get("layers").has(String.valueOf(stoneId)));
    }

    @Test
    void codecsJsMatchesJavaFm3dFma2AndStripRotationViaNode(@TempDir Path tempDir) throws Exception {
        Path codecsPath = tempDir.resolve("codecs.mjs");
        Files.writeString(codecsPath, readResourceText("/web/assets/codecs.js"), StandardCharsets.UTF_8);

        String shaHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        ChunkSectionInput section = ChunkSectionInput.builder()
                .set(1, 2, 3, BlockRenderCategory.FULL_OPAQUE, PrimitiveShape.NONE, 7, 0x3A7D44)
                .set(2, 2, 3, BlockRenderCategory.FULL_OPAQUE, PrimitiveShape.NONE, 7, 0x3A7D44)
                .set(5, 4, 6, BlockRenderCategory.TRANSLUCENT, PrimitiveShape.NONE, 12, 0x247870)
                .set(8, 1, 8, BlockRenderCategory.PRIMITIVE_SHAPE, PrimitiveShape.STAIR, 3, 0xFFFFFF)
                .set(10, 1, 10, BlockRenderCategory.CROSS_QUAD, PrimitiveShape.NONE, 19, 0x4E7A38)
                .addOverlay(new CustomBlockOverlayInput(4, 5, 6, MeshBlockFacing.EAST, (byte) 5,
                        shaHex, 32, CustomBlockRenderLayer.CUTOUT, 11))
                .build();
        GreedySectionMesher.Result meshed = new GreedySectionMesher().mesh(section);
        MapMesh3DCodec.Payload fm3dPayload = MapMesh3DCodec.payloadOf(-7, 2, 13, 99, meshed);
        byte[] fm3dBytes = MapMesh3DCodec.encode(fm3dPayload);

        byte[] fm3dZipBomb = buildRawFm3d(-7, 2, 13, 99, new byte[MapMesh3DCodec.MAX_DECOMPRESSED_BYTES + 1]);
        byte[] fm3dInnerTrailing = buildRawFm3d(-7, 2, 13, 99, new byte[21]);

        UUID u1 = UUID.fromString("11111111-2222-3333-4444-555555555555");
        UUID u2 = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        ActorDelta a1 = new ActorDelta(u1, -128.5f, 64.25f, 512.75f, 64, 128, 192,
                MapActorDeltaCodec.FLAG_SNEAKING | MapActorDeltaCodec.FLAG_SLIM_SKIN | 0x0600,
                42, 180, 777);
        ActorDelta a2 = ActorDelta.of(u2, 0f, 70f, -15f, -90f, 45f, 180f,
                MapActorDeltaCodec.FLAG_SWIMMING | 0x0100, 3, 0.5f, 12);
        Frame fma2Frame = new Frame(1_700_000_123_456L, 0x1122334455667788L, List.of(a1, a2));
        byte[] fma2Bytes = MapActorDeltaCodec.encode(fma2Frame);

        List<String> hashSamples = List.of("world", "world_nether", "world_the_end", "", "日本語_world_123");

        var inputJson = MAPPER.createObjectNode();
        inputJson.put("codecsUri", codecsPath.toUri().toString());
        inputJson.put("fm3dB64", Base64.getEncoder().encodeToString(fm3dBytes));
        inputJson.put("fm3dZipBombB64", Base64.getEncoder().encodeToString(fm3dZipBomb));
        inputJson.put("fm3dInnerTrailingB64", Base64.getEncoder().encodeToString(fm3dInnerTrailing));
        inputJson.put("fma2B64", Base64.getEncoder().encodeToString(fma2Bytes));
        inputJson.set("hashSamples", MAPPER.valueToTree(hashSamples));

        Path runnerPath = tempDir.resolve("verify.mjs");
        String script = """
                import { readFileSync } from 'node:fs';
                const input = JSON.parse(readFileSync(0, 'utf8'));
                const c = await import(input.codecsUri);
                const fm3dBuf = Buffer.from(input.fm3dB64, 'base64');
                const fma2Buf = Buffer.from(input.fma2B64, 'base64');
                const fm3d = await c.decodeFm3d(fm3dBuf);
                const fma2 = c.decodeFma2(fma2Buf);
                const stripMatrix = [];
                for (let f = 0; f < 6; f++) {
                  const row = [];
                  for (let w = 0; w < 6; w++) row.push(c.stripIndexForWorldDirection(f, w));
                  stripMatrix.push(row);
                }
                const normals = [];
                for (let d = 0; d < 6; d++) {
                  const v = c.quadToWorldVertices(
                    { direction: d, plane: 4, u: 2, v: 3, width: 3, height: 2, ao0: 0, ao1: 1, ao2: 2, ao3: 3 },
                    fm3d.chunkX, fm3d.sectionY, fm3d.chunkZ
                  );
                  const p = v.positions;
                  const e1 = [p[3] - p[0], p[4] - p[1], p[5] - p[2]];
                  const e2 = [p[6] - p[0], p[7] - p[1], p[8] - p[2]];
                  const nx = e1[1] * e2[2] - e1[2] * e2[1];
                  const ny = e1[2] * e2[0] - e1[0] * e2[2];
                  const nz = e1[0] * e2[1] - e1[1] * e2[0];
                  const len = Math.hypot(nx, ny, nz);
                  normals.push([Math.round(nx / len), Math.round(ny / len), Math.round(nz / len)]);
                }
                async function expectAsyncThrows(fn) {
                  try { await fn(); return false; } catch (_e) { return true; }
                }
                function expectThrows(fn) {
                  try { fn(); return false; } catch (_e) { return true; }
                }
                const zipBombRejected = await expectAsyncThrows(() => c.decodeFm3d(Buffer.from(input.fm3dZipBombB64, 'base64')));
                const outerTrailingRejected = await expectAsyncThrows(() => c.decodeFm3d(Buffer.concat([fm3dBuf, Buffer.from([1])])));
                const innerTrailingRejected = await expectAsyncThrows(() => c.decodeFm3d(Buffer.from(input.fm3dInnerTrailingB64, 'base64')));
                const fma2BadMagicRejected = expectThrows(() => {
                  const b = Buffer.from(fma2Buf);
                  b[0] = 0x00;
                  c.decodeFma2(b);
                });
                const fma2TruncatedRejected = expectThrows(() => c.decodeFma2(fma2Buf.subarray(0, 12)));
                const fma2TrailingRejected = expectThrows(() => c.decodeFma2(Buffer.concat([fma2Buf, Buffer.from([1])])));
                const fma2NanRejected = expectThrows(() => {
                  const b = Buffer.from(fma2Buf);
                  b.writeFloatBE(Number.NaN, 25 + 16);
                  c.decodeFma2(b);
                });
                const fma2OversizeRejected = expectThrows(() => {
                  const b = Buffer.alloc(131073, 0);
                  b.writeUInt32BE(0x464d4132, 0);
                  b[4] = 1;
                  c.decodeFma2(b);
                });
                const hashes = input.hashSamples.map((s) => c.javaStringHash32(s));
                const serializeTpl = (t) => t ? {
                  shape: t.shape,
                  category: t.category,
                  textureLayerId: t.textureLayerId,
                  biomeColorRgb: t.biomeColorRgb,
                  ao0: t.ao0,
                  ao1: t.ao1,
                  ao2: t.ao2,
                  ao3: t.ao3,
                  vertices: Array.from(t.vertices),
                } : null;
                console.log(JSON.stringify({
                  fm3d: {
                    chunkX: fm3d.chunkX,
                    sectionY: fm3d.sectionY,
                    chunkZ: fm3d.chunkZ,
                    sectionRev: fm3d.sectionRev,
                    opaqueCount: fm3d.opaqueQuads.length,
                    translucentCount: fm3d.translucentQuads.length,
                    overlayCount: fm3d.customBlockOverlays.length,
                    primitiveCount: fm3d.primitiveQuads.length,
                    crossCount: fm3d.crossQuads.length,
                    firstOpaque: fm3d.opaqueQuads[0],
                    firstTranslucent: fm3d.translucentQuads[0],
                    firstOverlay: fm3d.customBlockOverlays[0],
                    firstPrimitive: serializeTpl(fm3d.primitiveQuads[0]),
                    firstCross: serializeTpl(fm3d.crossQuads[0]),
                  },
                  fma2: {
                    frameTimeMs: fma2.frameTimeMs,
                    worldHashHex: BigInt.asUintN(64, fma2.worldHash).toString(16),
                    actors: fma2.actors,
                  },
                  stripMatrix,
                  normals,
                  hashes,
                  errors: {
                    zipBombRejected,
                    outerTrailingRejected,
                    innerTrailingRejected,
                    fma2BadMagicRejected,
                    fma2TruncatedRejected,
                    fma2TrailingRejected,
                    fma2NanRejected,
                    fma2OversizeRejected,
                  },
                }));
                """;
        Files.writeString(runnerPath, script, StandardCharsets.UTF_8);

        ProcessBuilder pb = new ProcessBuilder("node", runnerPath.toString());
        pb.redirectErrorStream(false);
        Process proc = pb.start();
        try (OutputStream os = proc.getOutputStream()) {
            os.write(MAPPER.writeValueAsBytes(inputJson));
        }
        String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(proc.waitFor(20, TimeUnit.SECONDS), "node process timed out");
        assertEquals(0, proc.exitValue(), "node exited with error: " + stderr);

        JsonNode root = MAPPER.readTree(stdout);
        JsonNode fm3dNode = root.get("fm3d");
        assertEquals(-7, fm3dNode.get("chunkX").asInt());
        assertEquals(2, fm3dNode.get("sectionY").asInt());
        assertEquals(13, fm3dNode.get("chunkZ").asInt());
        assertEquals(99, fm3dNode.get("sectionRev").asInt());
        assertEquals(fm3dPayload.opaqueQuads().size(), fm3dNode.get("opaqueCount").asInt());
        assertEquals(fm3dPayload.translucentQuads().size(), fm3dNode.get("translucentCount").asInt());
        assertEquals(fm3dPayload.customBlockOverlays().size(), fm3dNode.get("overlayCount").asInt());
        assertEquals(fm3dPayload.primitiveQuads().size(), fm3dNode.get("primitiveCount").asInt());
        assertEquals(fm3dPayload.crossQuads().size(), fm3dNode.get("crossCount").asInt());

        assertQuadEquals(fm3dPayload.opaqueQuads().get(0), fm3dNode.get("firstOpaque"));
        assertQuadEquals(fm3dPayload.translucentQuads().get(0), fm3dNode.get("firstTranslucent"));
        assertTemplateEquals(fm3dPayload.primitiveQuads().get(0), fm3dNode.get("firstPrimitive"));
        assertTemplateEquals(fm3dPayload.crossQuads().get(0), fm3dNode.get("firstCross"));

        JsonNode jsOverlay = fm3dNode.get("firstOverlay");
        assertEquals(4, jsOverlay.get("x").asInt());
        assertEquals(5, jsOverlay.get("y").asInt());
        assertEquals(6, jsOverlay.get("z").asInt());
        assertEquals(MeshBlockFacing.EAST.id(), jsOverlay.get("facing").asInt());
        assertEquals(5, jsOverlay.get("stateByte").asInt());
        assertEquals(shaHex, jsOverlay.get("textureSha256").asText());
        assertEquals(32, jsOverlay.get("resolution").asInt());
        assertEquals(CustomBlockRenderLayer.CUTOUT.ordinalValue(), jsOverlay.get("renderLayer").asInt());
        assertEquals(11, jsOverlay.get("lightLevel").asInt());

        JsonNode fma2Node = root.get("fma2");
        assertEquals(fma2Frame.frameTimeMs(), fma2Node.get("frameTimeMs").asLong());
        assertEquals(Long.toHexString(fma2Frame.worldHash()), fma2Node.get("worldHashHex").asText());
        assertEquals(2, fma2Node.get("actors").size());

        JsonNode jsA1 = fma2Node.get("actors").get(0);
        assertEquals(u1.toString(), jsA1.get("uuid").asText());
        assertEquals(-128.5, jsA1.get("x").asDouble(), 1e-5);
        assertEquals(64.25, jsA1.get("y").asDouble(), 1e-5);
        assertEquals(512.75, jsA1.get("z").asDouble(), 1e-5);
        assertEquals(64, jsA1.get("yawQuantized").asInt());
        assertEquals(128, jsA1.get("pitchQuantized").asInt());
        assertEquals(192, jsA1.get("headYawQuantized").asInt());
        assertEquals(a1.flags(), jsA1.get("flags").asInt());
        assertTrue(jsA1.get("flagBits").get("inParty").asBoolean());
        assertTrue(jsA1.get("flagBits").get("self").asBoolean());
        assertFalse(jsA1.get("flagBits").get("approximate").asBoolean());
        assertEquals(42, jsA1.get("motionShortId").asInt());
        assertEquals(180, jsA1.get("motionProgress").asInt());
        assertEquals(777, jsA1.get("heldItemShortId").asInt());

        JsonNode jsA2 = fma2Node.get("actors").get(1);
        assertEquals(u2.toString(), jsA2.get("uuid").asText());
        assertTrue(jsA2.get("flagBits").get("approximate").asBoolean());
        assertEquals(MapActorDeltaCodec.dequantizeAngle(a2.yawQuantized()),
                jsA2.get("yawDeg").asDouble(), 1e-6);

        JsonNode matrix = root.get("stripMatrix");
        for (MeshBlockFacing facing : MeshBlockFacing.values()) {
            for (MeshBlockFacing worldDir : MeshBlockFacing.values()) {
                int expected = GreedySectionMesher.stripIndexForWorldDirection(facing, worldDir);
                int actual = matrix.get(facing.id()).get(worldDir.id()).asInt();
                assertEquals(expected, actual, facing + " -> " + worldDir);
            }
        }

        JsonNode normals = root.get("normals");
        for (MeshBlockFacing facing : MeshBlockFacing.values()) {
            JsonNode n = normals.get(facing.id());
            assertEquals(facing.dx(), n.get(0).asInt(), facing + " nx");
            assertEquals(facing.dy(), n.get(1).asInt(), facing + " ny");
            assertEquals(facing.dz(), n.get(2).asInt(), facing + " nz");
        }

        JsonNode hashes = root.get("hashes");
        for (int i = 0; i < hashSamples.size(); i++) {
            assertEquals(hashSamples.get(i).hashCode(), hashes.get(i).asInt(),
                    "javaStringHash32 mismatch for " + hashSamples.get(i));
        }

        JsonNode errors = root.get("errors");
        assertTrue(errors.get("zipBombRejected").asBoolean(), "zipBombRejected");
        assertTrue(errors.get("outerTrailingRejected").asBoolean(), "outerTrailingRejected");
        assertTrue(errors.get("innerTrailingRejected").asBoolean(), "innerTrailingRejected");
        assertTrue(errors.get("fma2BadMagicRejected").asBoolean(), "fma2BadMagicRejected");
        assertTrue(errors.get("fma2TruncatedRejected").asBoolean(), "fma2TruncatedRejected");
        assertTrue(errors.get("fma2TrailingRejected").asBoolean(), "fma2TrailingRejected");
        assertTrue(errors.get("fma2NanRejected").asBoolean(), "fma2NanRejected");
        assertTrue(errors.get("fma2OversizeRejected").asBoolean(), "fma2OversizeRejected");
    }

    @Test
    void jukeboxControllerPausedInitManualStopAndSyncGuardsViaNode(@TempDir Path tempDir) throws Exception {
        Path jukeboxPath = tempDir.resolve("jukebox.mjs");
        Files.writeString(jukeboxPath, readResourceText("/web/assets/jukebox.js"), StandardCharsets.UTF_8);
        Path runnerPath = tempDir.resolve("verify-jukebox.mjs");
        String script = """
                const jukeboxUri = process.argv[2];
                const listeners = new Map();
                let playCount = 0;
                let pauseCount = 0;
                class FakeAudio {
                  constructor() {
                    this._src = null;
                    this._listeners = new Map();
                    this.preload = 'auto';
                    this.volume = 1;
                    this.paused = true;
                    this.duration = 120;
                    this.readyState = 4;
                    this.currentTime = 0;
                  }
                  canPlayType() { return 'probably'; }
                  set src(v) { this._src = v; }
                  get src() { return this._src; }
                  getAttribute(k) { return k === 'src' ? this._src : null; }
                  removeAttribute(k) { if (k === 'src') this._src = null; }
                  load() {}
                  addEventListener(ev, fn) {
                    if (!this._listeners.has(ev)) this._listeners.set(ev, []);
                    this._listeners.get(ev).push(fn);
                  }
                  emit(ev) {
                    for (const fn of (this._listeners.get(ev) || [])) fn();
                  }
                  async play() { playCount += 1; this.paused = false; }
                  pause() { pauseCount += 1; this.paused = true; }
                }
                function makeEl() {
                  const evs = new Map();
                  return {
                    textContent: '',
                    hidden: false,
                    disabled: false,
                    value: '65',
                    className: '',
                    children: [],
                    appendChild(c) { this.children.push(c); },
                    replaceChildren(frag) { this.children = frag.children || []; },
                    addEventListener(ev, fn) { evs.set(ev, fn); },
                    click() { evs.get('click')?.(); },
                    removeAttribute() {},
                  };
                }
                let fakeAudioInstance = null;
                globalThis.Audio = class extends FakeAudio {
                  constructor() { super(); fakeAudioInstance = this; }
                };
                globalThis.window = { setInterval: () => 1, clearInterval: () => {} };
                globalThis.document = {
                  createDocumentFragment: () => ({ children: [], appendChild(c) { this.children.push(c); } }),
                  createElement: () => makeEl(),
                };
                const { createJukeboxController } = await import(jukeboxUri);
                const statusEl = makeEl();
                const toggleBtn = makeEl();
                const listEl = makeEl();
                const listened = [];
                const ctrl = createJukeboxController(
                  { statusEl, coverEl: makeEl(), titleEl: makeEl(), subEl: makeEl(), compatEl: makeEl(), toggleBtn, volumeInput: makeEl(), listEl },
                  { onListenSession: (sid) => listened.push(sid) }
                );
                ctrl.updateSessions([
                  { sessionId: 'jb-paused', mode: 'PLACED', trackTitle: 'Calm', paused: true, positionMs: 15000 },
                  { sessionId: 'jb-other', mode: 'PLACED', trackTitle: 'Other', paused: false, positionMs: 1000 },
                ]);
                // 1) Start while initPaused=true -> must NOT call play(), must pause(), seek on loadedmetadata, and set status
                toggleBtn.click();
                await Promise.resolve();
                fakeAudioInstance.emit('loadedmetadata');
                const playCountAfterPausedStart = playCount;
                const statusWhilePaused = statusEl.textContent;
                const currentTimeWhilePaused = fakeAudioInstance.currentTime;
                // 2) Other session sync & VANILLA_DISC sync must be ignored
                ctrl.handleSync({ sessionId: 'jb-other', mode: 'PLACED', paused: false, positionMs: 5000 });
                ctrl.handleSync({ sessionId: 'jb-paused', mode: 'VANILLA_DISC', paused: false, positionMs: 5000 });
                const playCountAfterIgnoredSync = playCount;
                // 3) Resume active session via jukebox_sync -> now play() must be called
                ctrl.handleSync({ sessionId: 'jb-paused', mode: 'PLACED', paused: false, positionMs: 16000 });
                const playCountAfterResume = playCount;
                // 4) Manual stop via toggleBtn -> must call onListenSession('')
                toggleBtn.click();
                console.log(JSON.stringify({
                  playCountAfterPausedStart,
                  statusWhilePaused,
                  currentTimeWhilePaused,
                  playCountAfterIgnoredSync,
                  playCountAfterResume,
                  listened,
                  pauseCount,
                }));
                """;
        Files.writeString(runnerPath, script, StandardCharsets.UTF_8);

        Process proc = new ProcessBuilder("node", runnerPath.toString(), jukeboxPath.toUri().toString())
                .redirectErrorStream(false)
                .start();
        String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(proc.waitFor(15, TimeUnit.SECONDS), "node jukebox test timed out");
        assertEquals(0, proc.exitValue(), "node jukebox test failed: " + stderr);

        JsonNode out = MAPPER.readTree(stdout);
        assertEquals(0, out.get("playCountAfterPausedStart").asInt());
        assertEquals("一時停止中", out.get("statusWhilePaused").asText());
        assertEquals(15.0, out.get("currentTimeWhilePaused").asDouble(), 1e-6);
        assertEquals(0, out.get("playCountAfterIgnoredSync").asInt());
        assertEquals(1, out.get("playCountAfterResume").asInt());
        assertEquals(2, out.get("listened").size());
        assertEquals("jb-paused", out.get("listened").get(0).asText());
        assertEquals("", out.get("listened").get(1).asText());
    }

    @Test
    void minecraftUiV2TokensCreativeTabsAndTexturesArePresent() throws IOException {
        String loginHtml = readResourceText("/web/login.html");
        String loginCss = readResourceText("/web/assets/login.css");
        String indexHtml = readResourceText("/web/index.html");
        String mapCss = readResourceText("/web/assets/map.css");
        String appJs = readResourceText("/web/assets/app.js");

        for (String token : List.of("#c6c6c6", "#ece4d0", "#8b8b8b", "#e0a838")) {
            assertTrue(mapCss.contains(token), "map.css must contain MC UI v2 token: " + token);
            assertTrue(loginCss.contains(token), "login.css must contain MC UI v2 token: " + token);
        }
        for (String texture : List.of(
                "/map/assets/ui/stone-panel.png",
                "/map/assets/ui/spruce-header.png",
                "/map/assets/ui/stone-tab-inactive.png",
                "/map/assets/ui/stone-well.png",
                "/map/assets/ui/dark-oak-wall.png",
                "/map/assets/ui/slot.png",
                "/map/assets/ui/oak-counter.png")) {
            assertTrue(mapCss.contains(texture) || loginCss.contains(texture),
                    "web CSS must reference UI texture: " + texture);
        }
        assertTrue(mapCss.contains("/map/assets/ui/stone-panel.png"), "map.css must use stone-panel texture");
        assertTrue(mapCss.contains("/map/assets/ui/spruce-header.png"), "map.css must use spruce-header texture");
        assertTrue(loginCss.contains("/map/assets/ui/stone-panel.png"), "login.css must use stone-panel texture");
        assertTrue(loginCss.contains("/map/assets/ui/spruce-header.png"), "login.css must use spruce-header texture");
        assertTrue(mapCss.contains("image-rendering: pixelated;"), "map.css must keep pixelated rendering");
        assertTrue(loginCss.contains("image-rendering: pixelated;"), "login.css must keep pixelated rendering");
        assertTrue(loginCss.contains("linear-gradient(180deg, rgba(16,16,16,0.56), rgba(16,16,16,0.66))"),
                "login shell must use the dim vertical gradient over dark oak");
        assertTrue(loginHtml.contains("<img src=\"/map/assets/ui/compass.png\" alt=\"\" class=\"brand-icon\" aria-hidden=\"true\">"),
                "login emblem must use the compass pixel icon");
        assertTrue(indexHtml.contains("<img src=\"/map/assets/ui/compass.png\" alt=\"\" class=\"brand-icon\" aria-hidden=\"true\">"),
                "brand pill must use the compass pixel icon");

        int loginHiddenIdx = loginCss.indexOf("[hidden] {");
        assertTrue(loginHiddenIdx >= 0, "login.css must contain the global hidden rule");
        assertTrue(loginHiddenIdx < loginCss.indexOf(".gate-shell"), "login hidden rule must precede .gate-shell");
        int hiddenIdx = mapCss.indexOf("[hidden] {");
        assertTrue(hiddenIdx >= 0, "map.css must contain the global hidden rule");
        assertTrue(hiddenIdx < mapCss.indexOf(".viewport-layer"), "hidden rule must precede .viewport-layer");
        assertTrue(hiddenIdx < mapCss.indexOf(".pov-hud"), "hidden rule must precede .pov-hud");
        assertTrue(hiddenIdx < mapCss.indexOf(".control-group"), "hidden rule must precede .control-group");
        assertTrue(hiddenIdx < mapCss.indexOf(".dock-pane"), "hidden rule must precede .dock-pane");
        assertTrue(hiddenIdx < mapCss.indexOf(".emoji-picker-popover"), "hidden rule must precede .emoji-picker-popover");
        assertTrue(hiddenIdx < mapCss.indexOf(".tab-unread-badge"), "hidden rule must precede .tab-unread-badge");
        assertFalse(mapCss.contains(".emoji-picker-popover[hidden]"),
                "per-component hidden override must stay removed");

        for (String id : List.of("gate-title", "login-error", "discord-login-btn")) {
            assertTrue(loginHtml.contains("id=\"" + id + "\""), "login.html must contain #" + id);
        }

        assertTrue(indexHtml.contains("role=\"tablist\""), "dock tab strip must be a tablist");
        assertTrue(indexHtml.contains("aria-label=\"マップ操作タブ\""), "dock tablist must be labelled");
        for (String[] tab : List.of(
                new String[] {"tab-players", "players", "pane-players"},
                new String[] {"tab-party", "party", "pane-party"},
                new String[] {"tab-events", "events", "pane-events"},
                new String[] {"tab-jukebox", "jukebox", "pane-jukebox"},
                new String[] {"tab-chat", "chat", "pane-chat"})) {
            assertTrue(indexHtml.contains("id=\"" + tab[0] + "\""), "index.html must contain #" + tab[0]);
            assertTrue(indexHtml.contains("data-dock-tab=\"" + tab[1] + "\""),
                    "tab must declare data-dock-tab=" + tab[1]);
            assertTrue(indexHtml.contains("aria-controls=\"" + tab[2] + "\""),
                    "tab must control " + tab[2]);
            assertTrue(indexHtml.contains("id=\"" + tab[2] + "\""), "index.html must contain #" + tab[2]);
            assertTrue(indexHtml.contains("aria-labelledby=\"" + tab[0] + "\""),
                    "pane must be labelled by " + tab[0]);
        }
        assertTrue(indexHtml.contains("role=\"tab\""), "dock tabs must use role=tab");
        assertTrue(indexHtml.contains("role=\"tabpanel\""), "dock panes must use role=tabpanel");
        assertTrue(indexHtml.contains("class=\"dock-tab is-active\""), "players tab must start active");
        assertTrue(indexHtml.contains("aria-selected=\"true\""), "active tab aria-selected=true missing");
        assertTrue(indexHtml.contains("aria-selected=\"false\""), "inactive tab aria-selected=false missing");
        assertTrue(indexHtml.contains("id=\"chat-unread-badge\""), "chat unread badge missing in HTML");
        assertTrue(indexHtml.contains("class=\"tab-unread-badge\""), "chat unread badge class missing in HTML");
        assertFalse(indexHtml.contains("mobile-only"), "panel toggle must not be mobile-only in HTML");
        assertFalse(mapCss.contains(".mobile-only"), "panel toggle must stay visible on desktop");

        for (String id : List.of(
                "world-select", "btn-mode-3d", "btn-mode-2d", "nether-slice-wrap", "nether-y-slider",
                "nether-y-value", "coords-readout", "ws-status", "viewer-name", "btn-panel-toggle",
                "btn-logout", "viewport-3d", "viewport-2d", "hud-banner", "pov-hud", "pov-label",
                "btn-pov-exit", "render-stats", "side-panel", "player-count", "player-list",
                "party-summary", "party-list", "event-filter", "event-list", "jukebox-status",
                "jukebox-player", "jukebox-cover", "jukebox-title", "jukebox-sub", "jukebox-compat-note",
                "btn-jukebox-toggle", "jukebox-volume", "jukebox-list", "btn-chat-mode", "btn-whisper-mode",
                "chat-log", "chat-form", "whisper-target-wrap", "whisper-target", "whisper-target-list",
                "btn-emoji-picker", "chat-input", "btn-chat-send", "emoji-picker-popover", "emoji-search",
                "emoji-grid")) {
            assertTrue(indexHtml.contains("id=\"" + id + "\""), "index.html must preserve #" + id);
        }
        assertTrue(indexHtml.contains("<label class=\"control-label\" for=\"whisper-target\">宛先</label>"),
                "whisper target label must be preserved");
        assertTrue(indexHtml.contains("list=\"whisper-target-list\""),
                "whisper-target must keep the datalist reference");

        for (String[] ribbon : List.of(
                new String[] {".ribbon-players", "#3a7d44"},
                new String[] {".ribbon-party", "#3e618c"},
                new String[] {".ribbon-events", "#a66321"},
                new String[] {".ribbon-jukebox", "#6e4494"},
                new String[] {".ribbon-chat", "#247870"})) {
            int ribbonIdx = mapCss.indexOf(ribbon[0] + " {");
            assertTrue(ribbonIdx >= 0, "panel-head ribbon rule missing: " + ribbon[0]);
            String ribbonRule = mapCss.substring(ribbonIdx, mapCss.indexOf("}", ribbonIdx));
            assertTrue(ribbonRule.contains("border-left: 3px solid " + ribbon[1] + ";"),
                    "ribbon must use a 3px dye bar: " + ribbon[0]);
        }
        assertTrue(mapCss.contains(".dock-tab.is-active"), "active creative tab rule missing");
        assertTrue(mapCss.contains("margin-bottom: -4px;"), "active tab must fuse into the dock body");

        // Visual QA R1 polish: parchment inputs must not regress to a tiled slot grid.
        int stoneInputIdx = mapCss.indexOf(".stone-select,");
        assertTrue(stoneInputIdx >= 0, ".stone-select/.stone-input rule missing");
        String stoneInputRule = mapCss.substring(stoneInputIdx, mapCss.indexOf("}", stoneInputIdx));
        assertFalse(stoneInputRule.contains("slot.png"),
                ".stone-select/.stone-input must not use tiled slot.png");
        int dockActiveIdx = mapCss.indexOf(".dock-tab.is-active {");
        assertTrue(dockActiveIdx >= 0, ".dock-tab.is-active rule missing");
        String dockActiveRule = mapCss.substring(dockActiveIdx, mapCss.indexOf("}", dockActiveIdx));
        assertTrue(dockActiveRule.contains("border-bottom: 0;"),
                "active tab must have no bottom border seam");
        assertTrue(dockActiveRule.contains("margin-bottom: -4px;"),
                "active tab must overlap the dock body by 4px");
        int goldIdx = mapCss.indexOf(".stone-btn.btn-gold {");
        assertTrue(goldIdx >= 0, ".stone-btn.btn-gold rule missing");
        int goldDisabledIdx = mapCss.indexOf(".stone-btn.btn-gold:disabled");
        assertTrue(goldDisabledIdx > goldIdx,
                ".stone-btn.btn-gold:disabled must appear after .stone-btn.btn-gold");
        int stoneRangeIdx = mapCss.indexOf(".stone-range {");
        assertTrue(stoneRangeIdx >= 0, ".stone-range rule missing");
        String stoneRangeRule = mapCss.substring(stoneRangeIdx, mapCss.indexOf("}", stoneRangeIdx));
        assertTrue(stoneRangeRule.contains("appearance: none;"),
                ".stone-range must reset the native appearance");
        assertTrue(mapCss.contains(".stone-range::-webkit-slider-thumb"),
                ".stone-range must style the webkit slider thumb");
        int loginBrandIconIdx = loginCss.indexOf(".brand-icon {");
        assertTrue(loginBrandIconIdx >= 0, "login.css .brand-icon rule missing");
        String loginBrandIconRule = loginCss.substring(
                loginBrandIconIdx, loginCss.indexOf("}", loginBrandIconIdx));
        assertTrue(loginBrandIconRule.contains("width: 32px;"), "login .brand-icon must be 32px wide");
        assertTrue(loginBrandIconRule.contains("height: 32px;"), "login .brand-icon must be 32px tall");
        int collapseIdx = appJs.indexOf("function setSidePanelCollapsed(collapsed)");
        assertTrue(collapseIdx >= 0, "setSidePanelCollapsed missing");
        String collapseSection = appJs.substring(
                collapseIdx, appJs.indexOf("function switchDockTab", collapseIdx));
        assertTrue(collapseSection.contains(".inert ="),
                "setSidePanelCollapsed must set inert so collapsed controls cannot take focus");
        assertTrue(mapCss.contains(".side-panel.is-collapsed"), "collapsed dock rule missing");
        assertTrue(mapCss.contains("translateX(calc(100% + 24px))"), "collapsed dock must slide fully out");

        assertTrue(appJs.contains("activeTab: 'players'"), "initial dock tab state missing");
        assertTrue(appJs.contains("unreadChatCount: 0"), "unread chat counter state missing");
        assertTrue(appJs.contains("chatHistoryLoaded: false"), "chat history gate state missing");
        assertTrue(appJs.contains("state.chatHistoryLoaded = true;"), "chat history must be marked loaded after replay");
        assertTrue(appJs.contains("function switchDockTab(tabName, { expandDock = false } = {})"),
                "switchDockTab helper missing");
        assertTrue(appJs.contains("getElementById('chat-unread-badge')"), "unread badge lookup missing");
        assertTrue(appJs.contains("state.unreadChatCount > 99 ? '99+' : String(state.unreadChatCount)"),
                "unread badge must cap the label at 99+");
        assertTrue(appJs.contains("state.chatHistoryLoaded && state.activeTab !== 'chat' && !isHistory"),
                "unread increments must require loaded history, a non-chat tab, and a live message");
        assertTrue(appJs.contains("ArrowLeft") && appJs.contains("ArrowRight"),
                "dock tabs must support ArrowLeft/ArrowRight navigation");
        assertTrue(appJs.contains("window.innerWidth <= 900"), "dock must auto-collapse on narrow screens");
        assertTrue(appJs.contains("setSidePanelCollapsed(true)"), "narrow-screen collapse call missing");
        assertTrue(appJs.contains("'パネル格納'"), "expanded panel toggle label missing");
        assertTrue(appJs.contains("'パネル開く'"), "collapsed panel toggle label missing");
        assertTrue(appJs.contains("aria-expanded"), "panel toggle must sync aria-expanded");

        int switchIdx = appJs.indexOf("function switchDockTab(tabName, { expandDock = false } = {})");
        assertTrue(switchIdx >= 0, "switchDockTab missing for section check");
        String switchSection = appJs.substring(switchIdx, appJs.indexOf("function setWhisperModeTarget", switchIdx));
        assertTrue(switchSection.contains("setAttribute('aria-selected', String(isActive))"),
                "switchDockTab must sync aria-selected");
        assertTrue(switchSection.contains("paneEl.hidden = !isActive"),
                "switchDockTab must toggle pane visibility via hidden");
        assertTrue(switchSection.contains("state.unreadChatCount = 0;"),
                "switching to chat must clear the unread counter");

        int whisperIdx = appJs.indexOf("function setWhisperModeTarget(name)");
        assertTrue(whisperIdx >= 0, "setWhisperModeTarget missing for section check");
        String whisperSection = appJs.substring(whisperIdx, appJs.indexOf("function renderWhisperTargetList", whisperIdx));
        assertTrue(whisperSection.contains("switchDockTab('chat', { expandDock: true })"),
                "whisper shortcuts must expand the dock and switch to the chat tab");

        int emojiGridIdx = appJs.indexOf("function renderEmojiGrid");
        assertTrue(emojiGridIdx >= 0, "renderEmojiGrid missing for lazy-loading check");
        String emojiGridSection = appJs.substring(emojiGridIdx, appJs.indexOf("async function loadEmojis()", emojiGridIdx));
        assertTrue(emojiGridSection.contains("img.loading = 'lazy';"),
                "renderEmojiGrid must set img.loading = 'lazy'; so the picker only fetches visible emoji tiles");
        assertTrue(emojiGridSection.contains("img.decoding = 'async';"),
                "renderEmojiGrid must set img.decoding = 'async'; for picker emoji tiles");
        assertTrue(emojiGridSection.indexOf("img.loading = 'lazy';") < emojiGridSection.indexOf("img.src ="),
                "renderEmojiGrid must set img.loading = 'lazy'; before img.src");

        for (String content : List.of(loginHtml, loginCss, indexHtml, mapCss, appJs)) {
            for (Pattern bad : FORBIDDEN_XSS_CSP_PATTERNS) {
                assertFalse(bad.matcher(content).find(), "Forbidden XSS/CSP pattern in MC UI v2 bundle: " + bad.pattern());
            }
            for (Pattern cdn : FORBIDDEN_CDN_PATTERNS) {
                assertFalse(cdn.matcher(content).find(), "Forbidden CDN pattern in MC UI v2 bundle: " + cdn.pattern());
            }
        }
    }

    @Test
    void selfHostedIbmPlexFontsAreBundledAndWiredWithoutCdn() throws IOException {
        String fontsCss = readResourceText("/web/assets/fonts.css");
        assertFalse(fontsCss.contains("http://"), "fonts.css must not reference http://");
        assertFalse(fontsCss.contains("https://"), "fonts.css must not reference https://");
        assertFalse(fontsCss.contains("@import"), "fonts.css must not use @import");

        // Each family/weight pair must be declared by an @font-face block.
        String[][] expectedFaces = {
                {"IBM Plex Sans JP", "400"},
                {"IBM Plex Sans JP", "600"},
                {"IBM Plex Sans JP", "700"},
                {"IBM Plex Mono", "400"},
                {"IBM Plex Mono", "500"}
        };
        String[] fontFaceBlocks = fontsCss.split("@font-face");
        for (String[] familyWeight : expectedFaces) {
            boolean found = false;
            for (String block : fontFaceBlocks) {
                if (block.contains(familyWeight[0])
                        && block.contains("font-weight: " + familyWeight[1])) {
                    found = true;
                    break;
                }
            }
            assertTrue(found, "fonts.css must declare @font-face for "
                    + familyWeight[0] + " weight " + familyWeight[1]);
        }

        List<String> fontFiles = List.of(
                "ibm-plex-sans-jp-japanese-400-normal.woff2",
                "ibm-plex-sans-jp-japanese-600-normal.woff2",
                "ibm-plex-sans-jp-japanese-700-normal.woff2",
                "ibm-plex-sans-jp-latin-400-normal.woff2",
                "ibm-plex-sans-jp-latin-600-normal.woff2",
                "ibm-plex-sans-jp-latin-700-normal.woff2",
                "ibm-plex-mono-latin-400-normal.woff2",
                "ibm-plex-mono-latin-500-normal.woff2");
        for (String file : fontFiles) {
            assertTrue(fontsCss.contains("/map/assets/fonts/" + file),
                    "fonts.css must reference /map/assets/fonts/" + file);
            byte[] bytes = readResourceBytes("/web/assets/fonts/" + file);
            assertTrue(bytes.length > 0, "empty font file: " + file);
            assertTrue(bytes.length >= 4
                            && bytes[0] == 0x77 && bytes[1] == 0x4F && bytes[2] == 0x46 && bytes[3] == 0x32,
                    "font file must start with WOFF2 magic wOF2: " + file);
        }

        String loginHtml = readResourceText("/web/login.html");
        int loginFontsIdx = loginHtml.indexOf("/map/assets/fonts.css");
        assertTrue(loginFontsIdx >= 0, "login.html must link fonts.css");
        assertTrue(loginFontsIdx < loginHtml.indexOf("/map/assets/login.css"),
                "login.html must link fonts.css before login.css");

        String indexHtml = readResourceText("/web/index.html");
        int indexFontsIdx = indexHtml.indexOf("/map/assets/fonts.css");
        assertTrue(indexFontsIdx >= 0, "index.html must link fonts.css");
        assertTrue(indexFontsIdx < indexHtml.indexOf("/map/assets/map.css"),
                "index.html must link fonts.css before map.css");

        String loginCss = readResourceText("/web/assets/login.css");
        assertTrue(loginCss.contains("--font-sans:"), "login.css must define --font-sans");
        assertTrue(loginCss.contains("\"IBM Plex Sans JP\""),
                "login.css --font-sans must lead with IBM Plex Sans JP");

        String mapCss = readResourceText("/web/assets/map.css");
        assertTrue(mapCss.contains("--font-sans:"), "map.css must define --font-sans");
        assertTrue(mapCss.contains("\"IBM Plex Sans JP\""),
                "map.css --font-sans must lead with IBM Plex Sans JP");
        assertTrue(mapCss.contains("--font-mono:"), "map.css must define --font-mono");
        assertTrue(mapCss.contains("\"IBM Plex Mono\""),
                "map.css --font-mono must lead with IBM Plex Mono");
        assertTrue(mapCss.contains("font-family: var(--font-mono);"),
                "map.css must apply var(--font-mono) to HUD/badge/coordinate elements");
    }

    @Test
    void b242iCoordsReadoutLabelsAndRenderStatsHintsContractsArePresent() throws IOException {
        String indexHtml = readResourceText("/web/index.html");
        String appJs = readResourceText("/web/assets/app.js");

        // W1: initial 3D readout carries the 視点 label; id/class unchanged.
        assertTrue(
                indexHtml.contains(
                        "<span id=\"coords-readout\" class=\"mono-pill\">視点 X: 0 Y: 64 Z: 0</span>"),
                "coords-readout must start as 視点 X: 0 Y: 64 Z: 0 (B-242i W1)");

        // W2: initial render-stats shows the 3D player hint with diagnostics in data attributes.
        assertTrue(
                indexHtml.contains(
                        "<span id=\"render-stats\" class=\"mono-caption\" data-mode=\"3D\" data-sections=\"0\">ドラッグ: 回転 / ホイール: 拡大縮小</span>"),
                "render-stats must start with the 3D hint plus data-mode/data-sections (B-242i W2)");
        int statsIdx = indexHtml.indexOf("id=\"render-stats\"");
        assertTrue(statsIdx >= 0, "render-stats element missing");
        String statsElement = indexHtml.substring(statsIdx, indexHtml.indexOf("</span>", statsIdx));
        assertFalse(statsElement.contains("セクション"), "visible render-stats text must drop セクション");
        assertFalse(statsElement.contains("モード:"), "visible render-stats text must drop モード:");
        assertFalse(statsElement.contains("チャンク:"), "visible render-stats text must drop チャンク:");

        // W1: 3D readout uses the 視点 label; 2D cursor readout uses カーソル with no Y.
        assertTrue(
                appJs.contains("els.coordsReadout.textContent = `視点 X: ${x} Y: ${y} Z: ${z}`;"),
                "r3d onReadout must render 視点 X/Y/Z (B-242i W1)");
        int cursorIdx = appJs.indexOf("onCursorMove:");
        assertTrue(cursorIdx >= 0, "onCursorMove callback missing");
        String cursorSection = appJs.substring(cursorIdx, appJs.indexOf("onSelectActor:", cursorIdx));
        assertTrue(
                cursorSection.contains("els.coordsReadout.textContent = `カーソル X: ${x} Z: ${z}`;"),
                "r2d onCursorMove must render カーソル X/Z only (B-242i W1)");
        assertFalse(cursorSection.contains("Y:"), "2D cursor readout must not show a dummy Y");

        // W1: switching to 2D refreshes the readout immediately from the 2D center.
        int setViewIdx = appJs.indexOf("function setViewMode(nextMode)");
        assertTrue(setViewIdx >= 0, "setViewMode missing");
        String setViewSection = appJs.substring(setViewIdx, appJs.indexOf("function startPov", setViewIdx));
        assertTrue(
                setViewSection.contains("const cursorCenter = r2d?.getCenter();"),
                "2D switch must read the 2D center for the immediate readout (B-242i W1)");
        assertTrue(
                setViewSection.contains(
                        "els.coordsReadout.textContent = `カーソル X: ${Math.round(cursorCenter.x)} Z: ${Math.round(cursorCenter.z)}`;"),
                "2D switch must show カーソル X/Z immediately (B-242i W1)");

        // W2: setViewMode syncs data-mode + the mode-specific hint; onReadout only
        // updates data-sections and never overwrites the visible hint.
        assertTrue(
                setViewSection.contains("els.renderStats.setAttribute('data-mode', state.mode);"),
                "setViewMode must sync data-mode (B-242i W2)");
        assertTrue(
                setViewSection.contains("'ドラッグ: 回転 / ホイール: 拡大縮小'"),
                "3D hint text missing (B-242i W2)");
        assertTrue(
                setViewSection.contains("'ドラッグ: 移動 / ホイール: 拡大縮小'"),
                "2D hint text missing (B-242i W2)");
        int readoutIdx = appJs.indexOf("onReadout:");
        assertTrue(readoutIdx >= 0, "onReadout callback missing");
        String readoutSection = appJs.substring(readoutIdx, appJs.indexOf("onAutoSwitch2D:", readoutIdx));
        assertTrue(
                readoutSection.contains("els.renderStats.setAttribute('data-sections', String(chunkCount));"),
                "onReadout must store the section count in data-sections (B-242i W2)");
        assertFalse(
                readoutSection.contains("renderStats.textContent"),
                "onReadout must not overwrite the visible hint text (B-242i W2)");

        // Developer-facing wording must be gone from every visible template.
        assertFalse(appJs.contains("`セクション:"), "old セクション template must be gone (B-242i W2)");
        assertFalse(appJs.contains("`モード: ${state.mode}`"), "old モード template must be gone (B-242i W2)");
        assertFalse(indexHtml.contains("セクション:"), "index.html must not show セクション:");
        assertFalse(indexHtml.contains("モード: 3D"), "index.html must not show モード: 3D");
    }

    @Test
    void b242jInfoCardWhisperWordingAndSectionsResetContractsArePresent() throws IOException {
        String indexHtml = readResourceText("/web/index.html");
        String appJs = readResourceText("/web/assets/app.js");

        // W1: initial HTML carries the 3D wording on #map-guide-drag; the other
        // info-card bullets are unchanged.
        assertTrue(
                indexHtml.contains(
                        "<li id=\"map-guide-drag\">ドラッグで回転、ホイールで拡大・縮小します。</li>"),
                "info card first line must start as the 3D wording with id=map-guide-drag (B-242j W1)");
        assertFalse(
                indexHtml.contains("<li>ドラッグで移動、ホイールで拡大・縮小します。</li>"),
                "initial HTML must not carry the plain 2D first line (B-242j W1)");
        assertTrue(
                indexHtml.contains("金色は自分、緑色はパーティメンバー、白は他のプレイヤーです。"),
                "info card remaining bullets must be unchanged (B-242j W1)");
        assertTrue(
                appJs.contains("mapGuideDrag: document.getElementById('map-guide-drag')"),
                "app.js must cache #map-guide-drag as els.mapGuideDrag (B-242j W1)");
        int setViewIdx = appJs.indexOf("function setViewMode(nextMode)");
        assertTrue(setViewIdx >= 0, "setViewMode missing");
        String setViewSection = appJs.substring(setViewIdx, appJs.indexOf("function startPov", setViewIdx));
        String setViewNormalized = setViewSection.replaceAll("\\s+", " ");
        assertTrue(
                setViewNormalized.contains(
                        "els.mapGuideDrag.textContent = is3d ? 'ドラッグで回転、ホイールで拡大・縮小します。'"
                                + " : 'ドラッグで移動、ホイールで拡大・縮小します。';"),
                "setViewMode must bind 回転 to 3D and 移動 to 2D in a single ternary (B-242j W1)");

        // W2: whisper wording unified on 囁き; ids and the /w command stay.
        assertTrue(
                indexHtml.contains("<h2>チャット / 囁き</h2>"),
                "chat heading must read チャット / 囁き (B-242j W2)");
        assertTrue(
                indexHtml.contains(
                        "<button id=\"btn-whisper-mode\" type=\"button\" class=\"stone-btn btn-compact\">囁き /w</button>"),
                "whisper mode button element must bind id=btn-whisper-mode to the 囁き /w label (B-242j W2)");
        assertTrue(
                appJs.contains("showBanner('囁きの宛先 MC 名を入力してください。');"),
                "whisper banner must use 囁きの宛先 (B-242j W2)");
        assertFalse(indexHtml.contains("ウィスパー"), "index.html must not contain ウィスパー (B-242j W2)");
        assertFalse(appJs.contains("ウィスパー"), "app.js must not contain ウィスパー (B-242j W2)");
        assertFalse(indexHtml.contains("個別"), "index.html must not contain 個別 (B-242j W2)");
        assertFalse(appJs.contains("個別"), "app.js must not contain 個別 (B-242j W2)");
        assertTrue(
                appJs.contains("state.chatMode === 'whisper' ? '囁き送信' : '送信'"),
                "existing 囁き送信 label must be preserved (B-242j W2)");

        // W3: updateWorldControls resets data-sections first; r3d onReadout then
        // refills the real count, so 2D keeps 0 and 3D restore proves fresh meshes.
        int updateIdx = appJs.indexOf("function updateWorldControls()");
        assertTrue(updateIdx >= 0, "updateWorldControls missing");
        String updateSection =
                appJs.substring(updateIdx, appJs.indexOf("function setViewMode", updateIdx));
        assertTrue(
                updateSection.contains("els.renderStats.setAttribute('data-sections', '0');"),
                "updateWorldControls must reset data-sections to 0 (B-242j W3)");
        assertTrue(
                updateSection.indexOf("setAttribute('data-sections', '0')")
                        < updateSection.indexOf("const isNether"),
                "data-sections reset must be the first statement of updateWorldControls (B-242j W3)");
        assertTrue(
                appJs.contains("els.renderStats.setAttribute('data-sections', String(chunkCount));"),
                "onReadout must still refill the real section count after the reset (B-242j W3)");

        // W3 guard: an onReadout fired in the same frame as the auto-2D switch must
        // not overwrite the 2D カーソル readout or the reset data-sections="0".
        int readoutIdxJ = appJs.indexOf("onReadout: (x, y, z, chunkCount) => {");
        assertTrue(readoutIdxJ >= 0, "onReadout callback missing (B-242j W3)");
        String readoutSectionJ =
                appJs.substring(readoutIdxJ, appJs.indexOf("onAutoSwitch2D:", readoutIdxJ));
        assertTrue(
                readoutSectionJ.contains("if (state.mode !== '3D') return;"),
                "onReadout must return early outside 3D mode (B-242j W3)");
        int guardIdx = readoutSectionJ.indexOf("if (state.mode !== '3D') return;");
        assertTrue(
                guardIdx < readoutSectionJ.indexOf("els.coordsReadout.textContent"),
                "3D-mode guard must precede the coords-readout write in onReadout (B-242j W3)");
        assertTrue(
                guardIdx
                        < readoutSectionJ.indexOf(
                                "setAttribute('data-sections', String(chunkCount))"),
                "3D-mode guard must precede the data-sections write in onReadout (B-242j W3)");
    }

    private static String cssRule(String css, String selectorWithBrace) {
        int idx = css.indexOf(selectorWithBrace);
        assertTrue(idx >= 0, "CSS rule missing: " + selectorWithBrace);
        return css.substring(idx, css.indexOf("}", idx));
    }

    private static String cssValue(String rule, String property) {
        // Property-boundary match: "color:" must not match inside
        // "border-color:" / "background-color:" (Patrol-3 P1-2). The
        // preceding char must be start-of-rule, ';', '{', or whitespace.
        Pattern pattern = Pattern.compile("(?:^|[;{\\s])" + Pattern.quote(property) + "\\s*:\\s*([^;]+)");
        Matcher matcher = pattern.matcher(rule);
        assertTrue(matcher.find(), "CSS property missing: " + property + " in rule: " + rule);
        return matcher.group(1).trim();
    }

    private static void assertContrastAtLeast(String css, String selectorWithBrace, String property, String backgroundHex) {
        String rule = cssRule(css, selectorWithBrace);
        String value = cssValue(rule, property);
        double ratio = contrastRatio(value, backgroundHex);
        assertTrue(ratio >= 4.5,
                selectorWithBrace + " " + property + " " + value + " vs " + backgroundHex
                        + " must meet WCAG AA 4.5:1, actual=" + ratio);
    }

    private static double contrastRatio(String hexA, String hexB) {
        double lumA = relativeLuminance(hexA);
        double lumB = relativeLuminance(hexB);
        double lighter = Math.max(lumA, lumB);
        double darker = Math.min(lumA, lumB);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static double relativeLuminance(String hex) {
        String digits = hex.startsWith("#") ? hex.substring(1) : hex;
        double[] linear = new double[3];
        for (int i = 0; i < 3; i++) {
            double channel = Integer.parseInt(digits.substring(i * 2, i * 2 + 2), 16) / 255.0;
            linear[i] = channel <= 0.03928 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2];
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int cursor = 0;
        while (true) {
            int idx = haystack.indexOf(needle, cursor);
            if (idx < 0) {
                return count;
            }
            count++;
            cursor = idx + needle.length();
        }
    }

    private static boolean rectsOverlap(JsonNode a, JsonNode b, double pad) {
        double ax = a.get("x").asDouble();
        double ay = a.get("y").asDouble();
        double aw = a.get("width").asDouble();
        double ah = a.get("height").asDouble();
        double bx = b.get("x").asDouble();
        double by = b.get("y").asDouble();
        double bw = b.get("width").asDouble();
        double bh = b.get("height").asDouble();
        return ax < bx + bw + pad && ax + aw + pad > bx && ay < by + bh + pad && ay + ah + pad > by;
    }

    private static void assertNoLabelOverlap(JsonNode labels, double canvasWidth, double canvasHeight) {
        for (int i = 0; i < labels.size(); i++) {
            JsonNode a = labels.get(i);
            assertTrue(a.get("x").asDouble() >= 0 && a.get("y").asDouble() >= 0
                            && a.get("x").asDouble() + a.get("width").asDouble() <= canvasWidth
                            && a.get("y").asDouble() + a.get("height").asDouble() <= canvasHeight,
                    "label must stay inside the canvas: " + a);
            for (int j = i + 1; j < labels.size(); j++) {
                assertFalse(rectsOverlap(a, labels.get(j), 2.0),
                        "labels overlap: " + a + " vs " + labels.get(j));
            }
        }
    }

    private static java.util.Set<String> coveredKeys(JsonNode labels) {
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (JsonNode label : labels) {
            for (JsonNode member : label.get("memberKeys")) {
                keys.add(member.asText());
            }
        }
        return keys;
    }

    private static void assertQuadEquals(GreedySectionMesher.Quad expected, JsonNode actual) {
        assertNotNull(actual);
        assertEquals(expected.direction().id(), actual.get("direction").asInt());
        assertEquals(expected.plane(), actual.get("plane").asInt());
        assertEquals(expected.u(), actual.get("u").asInt());
        assertEquals(expected.v(), actual.get("v").asInt());
        assertEquals(expected.width(), actual.get("width").asInt());
        assertEquals(expected.height(), actual.get("height").asInt());
        assertEquals(expected.textureLayerId(), actual.get("textureLayerId").asInt());
        assertEquals(expected.biomeColorRgb(), actual.get("biomeColorRgb").asInt());
        assertEquals(expected.ao0(), actual.get("ao0").asInt());
        assertEquals(expected.ao1(), actual.get("ao1").asInt());
        assertEquals(expected.ao2(), actual.get("ao2").asInt());
        assertEquals(expected.ao3(), actual.get("ao3").asInt());
    }

    private static void assertTemplateEquals(GreedySectionMesher.TemplateQuad expected, JsonNode actual) {
        assertNotNull(actual);
        assertEquals(expected.shape().ordinal(), actual.get("shape").asInt());
        assertEquals(expected.category().ordinal(), actual.get("category").asInt());
        assertEquals(expected.textureLayerId(), actual.get("textureLayerId").asInt());
        assertEquals(expected.biomeColorRgb(), actual.get("biomeColorRgb").asInt());
        assertEquals(expected.ao0(), actual.get("ao0").asInt());
        assertEquals(expected.ao1(), actual.get("ao1").asInt());
        assertEquals(expected.ao2(), actual.get("ao2").asInt());
        assertEquals(expected.ao3(), actual.get("ao3").asInt());
        float[] verts = expected.vertices();
        JsonNode jsVerts = actual.get("vertices");
        assertEquals(verts.length, jsVerts.size());
        for (int i = 0; i < verts.length; i++) {
            assertEquals(verts[i], jsVerts.get(i).asDouble(), 1e-4, "vertex[" + i + "]");
        }
    }

    private static byte[] buildRawFm3d(int cx, int sy, int cz, int rev, byte[] rawPayload) throws IOException {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        byte[] compressed;
        try {
            deflater.setInput(rawPayload);
            deflater.finish();
            ByteArrayOutputStream compOut = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            while (!deflater.finished()) {
                int n = deflater.deflate(buf);
                compOut.write(buf, 0, n);
            }
            compressed = compOut.toByteArray();
        } finally {
            deflater.end();
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream(21 + compressed.length);
        DataOutputStream out = new DataOutputStream(bos);
        out.writeInt(MapMesh3DCodec.MAGIC_FM3D);
        out.writeByte(MapMesh3DCodec.VERSION_1);
        out.writeInt(cx);
        out.writeInt(sy);
        out.writeInt(cz);
        out.writeInt(rev);
        out.write(compressed);
        out.flush();
        return bos.toByteArray();
    }

    private static byte[] readResourceBytes(String path) throws IOException {
        try (InputStream in = WebBundleIntegrityTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "missing resource: " + path);
            return in.readAllBytes();
        }
    }

    private static String readResourceText(String path) throws IOException {
        return new String(readResourceBytes(path), StandardCharsets.UTF_8);
    }
}

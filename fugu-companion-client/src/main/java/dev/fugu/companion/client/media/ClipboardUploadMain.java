package dev.fugu.companion.client.media;

import java.nio.file.Path;

/**
 * Headless I-005 smoke: OS clipboard image → MediaGateway (stands in for Fabric when needed).
 *
 * <pre>
 * MediaUploadMain is file-based; this reads clipboard PNG.
 * Usage:
 *   ClipboardUploadMain --token &lt;tok&gt; [--url http://127.0.0.1:8787]
 *   ClipboardUploadMain --session-file &lt;last-session.txt&gt;
 * </pre>
 */
public final class ClipboardUploadMain {
    public static void main(String[] args) throws Exception {
        String url = "http://127.0.0.1:8787";
        String token = null;
        Path sessionFile = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--url" -> url = args[++i];
                case "--token" -> token = args[++i];
                case "--session-file" -> sessionFile = Path.of(args[++i]);
                default -> {
                    System.err.println("unknown arg: " + args[i]);
                    System.exit(2);
                }
            }
        }
        if (sessionFile != null) {
            var session = MediaSessionParse.parseFile(sessionFile);
            if (session.isEmpty()) {
                System.err.println("UPLOAD_FAIL bad session file");
                System.exit(1);
            }
            url = session.get().gatewayUrl();
            token = session.get().token();
        }
        if (token == null || token.isBlank()) {
            System.err.println("usage: ClipboardUploadMain --token <tok> | --session-file <path>");
            System.exit(2);
        }
        ClipboardImageReader.Result clip = ClipboardImageReader.readPng();
        if (!clip.ok()) {
            System.err.println("UPLOAD_FAIL " + clip.code() + " " + clip.detail());
            System.exit(1);
        }
        MediaUploadClient.UploadResult r =
                new MediaUploadClient(url).uploadBytes(token, clip.pngBytes(), "image/png");
        if (!r.ok()) {
            System.err.println("UPLOAD_FAIL " + r.code() + " " + r.detail());
            System.exit(1);
        }
        System.out.println("UPLOAD_OK assetId=" + r.assetId() + " bytes=" + clip.pngBytes().length);
    }
}

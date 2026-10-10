package dev.fugu.companion.client.media;

import java.nio.file.Path;

/** Headless Companion upload smoke (stands in until Fabric clipboard mod exists). */
public final class MediaUploadMain {
    public static void main(String[] args) throws Exception {
        String url = "http://127.0.0.1:8787";
        String token = null;
        Path file = null;
        String ctype = "image/png";
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--url" -> url = args[++i];
                case "--token" -> token = args[++i];
                case "--file" -> file = Path.of(args[++i]);
                case "--content-type" -> ctype = args[++i];
                default -> throw new IllegalArgumentException("unknown: " + args[i]);
            }
        }
        if (token == null || file == null) {
            System.err.println("usage: MediaUploadMain --token <tok> --file <path> [--url http://127.0.0.1:8787]");
            System.exit(2);
        }
        MediaUploadClient client = new MediaUploadClient(url);
        MediaUploadClient.UploadResult result = client.upload(token, file, ctype);
        if (!result.ok()) {
            System.err.println("UPLOAD_FAIL code=" + result.code() + " detail=" + result.detail());
            System.exit(1);
        }
        System.out.println("UPLOAD_OK assetId=" + result.assetId());
    }
}

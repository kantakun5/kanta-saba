package dev.fugu.companion.fabric.update;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;

/**
 * パッチ JAR のダウンロードと検証。
 * URL 検証は各ホップで行い、リダイレクトは手動追跡（最大 {@link #MAX_REDIRECTS} 回）する。
 * 取得は {@link Fetcher} 注入可能とし、テストでは fake fetch を使う（実ネットワーク不要）。
 */
public final class PatchDownloader {
    public static final int MAX_REDIRECTS = 5;
    public static final long PROGRESS_INTERVAL_BYTES = 256L * 1024L;

    @FunctionalInterface
    public interface Fetcher {
        Response open(String url) throws IOException;
    }

    /** body は呼び出し側が close する。null の場合は空として扱う（200 では失敗）。 */
    public record Response(int status, String location, long contentLength, InputStream body) {
    }

    @FunctionalInterface
    public interface Progress {
        void onProgress(long fileBytesDownloaded);
    }

    private final Fetcher fetcher;

    public PatchDownloader(Fetcher fetcher) {
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
    }

    public static Fetcher httpFetcher() {
        return new HttpFetcher();
    }

    /**
     * filesDir/&lt;filename&gt; を検証済み状態で用意して返す。
     * 既存の検証済みファイルは再利用し、ダウンロードは {@code *.part} 経由で検証後にリネームする。
     */
    public Path ensureDownloaded(UpdateJob.Patch patch, Path filesDir, Progress progress) throws IOException {
        Objects.requireNonNull(patch, "patch");
        Objects.requireNonNull(filesDir, "filesDir");
        try {
            SelfUpdatePolicy.validatePatch(patch.filename(), patch.url(), patch.sha256(), patch.sizeBytes());
        } catch (IllegalArgumentException e) {
            throw new IOException("invalid patch");
        }
        Files.createDirectories(filesDir);
        Path finalPath = filesDir.resolve(patch.filename());
        if (Files.isRegularFile(finalPath)) {
            boolean reusable = false;
            try {
                reusable = Files.size(finalPath) == patch.sizeBytes()
                        && Hashes.sha256Hex(finalPath).equalsIgnoreCase(patch.sha256());
            } catch (IOException ignored) {
                reusable = false;
            }
            if (reusable) {
                if (progress != null) {
                    progress.onProgress(patch.sizeBytes());
                }
                return finalPath;
            }
        }

        Path partPath = filesDir.resolve(patch.filename() + ".part");
        String currentUrl = patch.url();
        int redirects = 0;
        boolean completed = false;
        try {
            while (true) {
                try {
                    SelfUpdatePolicy.requireAllowedDownloadUrl(currentUrl);
                } catch (IllegalArgumentException e) {
                    throw new IOException("invalid download url");
                }
                Response response = fetcher.open(currentUrl);
                if (response == null) {
                    throw new IOException("no response");
                }
                try (InputStream body = response.body()) {
                    int status = response.status();
                    if (isRedirect(status)) {
                        String location = response.location();
                        if (location == null || location.isBlank()) {
                            throw new IOException("redirect without location");
                        }
                        if (redirects >= MAX_REDIRECTS) {
                            throw new IOException("too many redirects");
                        }
                        redirects++;
                        currentUrl = resolve(currentUrl, location);
                        continue;
                    }
                    if (status != 200) {
                        throw new IOException("unexpected status");
                    }
                    if (response.contentLength() >= 0 && response.contentLength() != patch.sizeBytes()) {
                        throw new IOException("size mismatch");
                    }
                    if (body == null) {
                        throw new IOException("empty body");
                    }
                    MessageDigest digest = Hashes.newDigest();
                    long downloaded = 0;
                    long lastReported = 0;
                    byte[] buffer = new byte[8192];
                    try (OutputStream out = Files.newOutputStream(partPath,
                            StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE)) {
                        int read;
                        while ((read = body.read(buffer)) != -1) {
                            if (read == 0) {
                                continue;
                            }
                            downloaded += read;
                            if (downloaded > patch.sizeBytes()) {
                                throw new IOException("size exceeded");
                            }
                            digest.update(buffer, 0, read);
                            out.write(buffer, 0, read);
                            if (progress != null && downloaded - lastReported >= PROGRESS_INTERVAL_BYTES) {
                                progress.onProgress(downloaded);
                                lastReported = downloaded;
                            }
                        }
                        out.flush();
                    }
                    if (downloaded != patch.sizeBytes()) {
                        throw new IOException("size mismatch");
                    }
                    String actualSha = HexFormat.of().formatHex(digest.digest());
                    if (!actualSha.equalsIgnoreCase(patch.sha256())) {
                        throw new IOException("sha mismatch");
                    }
                    completed = true;
                    break;
                }
            }
        } catch (IOException | RuntimeException e) {
            deleteQuietly(partPath);
            throw e;
        }
        if (!completed) {
            deleteQuietly(partPath);
            throw new IOException("download failed");
        }
        moveReplace(partPath, finalPath);
        if (progress != null) {
            progress.onProgress(patch.sizeBytes());
        }
        return finalPath;
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static String resolve(String currentUrl, String location) throws IOException {
        try {
            return new URI(currentUrl).resolve(location).toString();
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new IOException("invalid redirect");
        }
    }

    private static void moveReplace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return;
        } catch (AtomicMoveNotSupportedException unsupported) {
            // fallback below
        }
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException moveFailure) {
            try {
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                Files.delete(source);
            } catch (IOException copyFailure) {
                copyFailure.addSuppressed(moveFailure);
                throw copyFailure;
            }
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // best effort
        }
    }

    /** 実 HTTPS 取得。リダイレクトは追跡せず Downloader へ返し、接続/読取タイムアウトを設定する。 */
    public static final class HttpFetcher implements Fetcher {
        @Override
        public Response open(String url) throws IOException {
            HttpURLConnection connection;
            try {
                connection = (HttpURLConnection) new URI(url).toURL().openConnection();
            } catch (URISyntaxException | IllegalArgumentException e) {
                throw new IOException("invalid url");
            }
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(5000);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/java-archive,*/*");
            int status = connection.getResponseCode();
            String location = connection.getHeaderField("Location");
            long contentLength = connection.getContentLengthLong();
            InputStream raw;
            try {
                raw = connection.getInputStream();
            } catch (IOException e) {
                raw = connection.getErrorStream();
            }
            InputStream body = raw == null ? null : new FilterInputStream(raw) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        connection.disconnect();
                    }
                }
            };
            return new Response(status, location, contentLength, body);
        }
    }
}

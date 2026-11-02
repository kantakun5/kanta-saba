package dev.fugu.companion.fabric.media;

import java.util.Locale;

/** Local file check before upload. The gateway repeats the magic check. */
public final class ImageFileCheck {
    public static final int MAX_BYTES = 2 * 1024 * 1024;

    public record Result(boolean ok, String code, String mime) {
        static Result fail(String code) {
            return new Result(false, code, null);
        }

        static Result ok(String mime) {
            return new Result(true, "OK", mime);
        }
    }

    private ImageFileCheck() {}

    public static Result check(byte[] body, String filename) {
        if (body != null && body.length > MAX_BYTES) {
            return Result.fail("OVERSIZED");
        }
        Result format = checkFormat(body);
        if (!format.ok()) {
            return format;
        }
        String magic = format.mime();
        String ext = extension(filename);
        if (ext != null) {
            String expected = mimeForExtension(ext);
            if (expected == null) {
                return Result.fail("BAD_TYPE");
            }
            if (!expected.equals(magic)) {
                return Result.fail("MIME_MISMATCH");
            }
        }
        return Result.ok(magic);
    }

    /** Magic check without the 2 MiB limit. Used after client-side compression. */
    public static Result checkFormat(byte[] body) {
        if (body == null || body.length == 0) {
            return Result.fail("EMPTY");
        }
        String magic = detect(body);
        return magic == null ? Result.fail("BAD_MAGIC") : Result.ok(magic);
    }

    static String detect(byte[] body) {
        if (body.length >= 8
                && body[0] == (byte) 0x89
                && body[1] == 0x50
                && body[2] == 0x4E
                && body[3] == 0x47) {
            return "image/png";
        }
        if (body.length >= 3 && body[0] == (byte) 0xFF && body[1] == (byte) 0xD8 && body[2] == (byte) 0xFF) {
            return "image/jpeg";
        }
        if (body.length >= 6
                && body[0] == 'G'
                && body[1] == 'I'
                && body[2] == 'F'
                && body[3] == '8'
                && (body[4] == '7' || body[4] == '9')
                && body[5] == 'a') {
            return "image/gif";
        }
        if (body.length >= 12
                && body[0] == 'R'
                && body[1] == 'I'
                && body[2] == 'F'
                && body[3] == 'F'
                && body[8] == 'W'
                && body[9] == 'E'
                && body[10] == 'B'
                && body[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    private static String extension(String filename) {
        if (filename == null || filename.isBlank()) {
            return null;
        }
        String name = filename.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return null;
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String mimeForExtension(String ext) {
        return switch (ext) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            default -> null;
        };
    }
}

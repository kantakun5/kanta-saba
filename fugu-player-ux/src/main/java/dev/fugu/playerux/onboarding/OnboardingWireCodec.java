package dev.fugu.playerux.onboarding;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Wire codec for {@code fugu:onboarding_s2c} ({@code FOS1}) / {@code fugu:onboarding_c2s}
 * ({@code FOC1}), version 1. Frame: {@code [4B magic][1B version=1][4B bodyLen BE][body]};
 * strings are {@code [2B unsigned len][UTF-8]}. Strict validation: bad magic/version/length,
 * unknown type, out-of-range ids and trailing bytes all raise {@link IllegalArgumentException}
 * and the caller silently drops the packet. No free-form client text/command is ever accepted.
 *
 * <p>Golden-vector layout (must stay byte-identical with the companion client):
 * <pre>
 * SNAPSHOT      body = 0x01 | flags | stepsMask | rewardStateOrdinal | pendingToast(0xFF=none)
 *               flags bits: 0 welcomeOfferAuto, 1 hudVisible, 2 completed, 3 hidden,
 *                           4 tradersAvailable, 5 combatAvailable, 6 leftAltAvailable(false)
 * WELCOME_OFFER body = 0x02 | reason(0=auto, 1=replay)
 * TOAST_OFFER   body = 0x03 | toastId(0..5) | string(&lt;=512B)
 * CELEBRATE     body = 0x04 | rewardGranted(0/1)
 * HUB_SHOWN     body = 0x10
 * WELCOME_SHOWN body = 0x11
 * TOAST_SHOWN   body = 0x12 | toastId(0..5)
 * TOAST_SUPPRESSED body = 0x13 | toastId(0..5)
 * </pre>
 * Type 0x14 (HIDE_MINI_HUD) from the design memo is intentionally NOT part of the v1 contract
 * (the companion client rejects it as unknown); mini-HUD hiding is chat-command driven.
 */
public final class OnboardingWireCodec {

    public static final String S2C_CHANNEL = "fugu:onboarding_s2c";
    public static final String C2S_CHANNEL = "fugu:onboarding_c2s";

    public static final int MAGIC_S2C = 0x464F5331; // FOS1
    public static final int MAGIC_C2S = 0x464F4331; // FOC1
    public static final int VERSION = 1;
    public static final int HEADER_BYTES = 9;

    public static final int MAX_S2C_BYTES = 1024;
    public static final int MAX_C2S_BYTES = 256;
    public static final int MAX_TEXT_BYTES = 512;

    public static final int TYPE_SNAPSHOT = 0x01;
    public static final int TYPE_WELCOME_OFFER = 0x02;
    public static final int TYPE_TOAST_OFFER = 0x03;
    public static final int TYPE_CELEBRATE = 0x04;

    public static final int TYPE_HUB_SHOWN = 0x10;
    public static final int TYPE_WELCOME_SHOWN = 0x11;
    public static final int TYPE_TOAST_SHOWN = 0x12;
    public static final int TYPE_TOAST_SUPPRESSED = 0x13;

    public static final int WELCOME_REASON_AUTO = 0;
    public static final int WELCOME_REASON_REPLAY = 1;

    /** pendingToast のワイヤ表現（なし=0xFF）。 */
    public static final int PENDING_NONE_WIRE = 0xFF;

    private OnboardingWireCodec() {}

    public record Snapshot(
            boolean welcomeOfferAuto,
            boolean hudVisible,
            boolean completed,
            boolean hidden,
            boolean tradersAvailable,
            boolean combatAvailable,
            boolean leftAltAvailable,
            int stepsMask,
            OnboardingState.RewardState rewardState,
            int pendingToast) {
        public Snapshot {
            if (stepsMask < 0 || stepsMask > 0x07) {
                throw new IllegalArgumentException("stepsMask out of range: " + stepsMask);
            }
            if (rewardState == null) {
                throw new IllegalArgumentException("rewardState must not be null");
            }
            if (pendingToast < -1 || pendingToast > 5) {
                throw new IllegalArgumentException("pendingToast out of range: " + pendingToast);
            }
        }
    }

    /** Decoded C2S message; {@code toastId} is -1 for message kinds without one. */
    public record C2SMessage(int type, int toastId) {}

    // ------------------------------------------------------------------ encode (S2C)

    public static byte[] encodeSnapshot(Snapshot snapshot) {
        int flags =
                (snapshot.welcomeOfferAuto() ? 0x01 : 0)
                        | (snapshot.hudVisible() ? 0x02 : 0)
                        | (snapshot.completed() ? 0x04 : 0)
                        | (snapshot.hidden() ? 0x08 : 0)
                        | (snapshot.tradersAvailable() ? 0x10 : 0)
                        | (snapshot.combatAvailable() ? 0x20 : 0)
                        | (snapshot.leftAltAvailable() ? 0x40 : 0);
        int pending =
                snapshot.pendingToast() < 0 ? PENDING_NONE_WIRE : snapshot.pendingToast();
        byte[] body = {
            (byte) TYPE_SNAPSHOT,
            (byte) flags,
            (byte) snapshot.stepsMask(),
            (byte) snapshot.rewardState().ordinal(),
            (byte) pending
        };
        return frame(MAGIC_S2C, body, MAX_S2C_BYTES);
    }

    public static byte[] encodeWelcomeOffer(int reason) {
        if (reason != WELCOME_REASON_AUTO && reason != WELCOME_REASON_REPLAY) {
            throw new IllegalArgumentException("reason out of range: " + reason);
        }
        return frame(MAGIC_S2C, new byte[] {(byte) TYPE_WELCOME_OFFER, (byte) reason}, MAX_S2C_BYTES);
    }

    public static byte[] encodeToastOffer(int toastId, String text) {
        requireToastId(toastId);
        byte[] textBytes = encodeString(text, MAX_TEXT_BYTES);
        byte[] body = new byte[2 + textBytes.length];
        body[0] = (byte) TYPE_TOAST_OFFER;
        body[1] = (byte) toastId;
        System.arraycopy(textBytes, 0, body, 2, textBytes.length);
        return frame(MAGIC_S2C, body, MAX_S2C_BYTES);
    }

    public static byte[] encodeCelebrate(boolean rewardGranted) {
        return frame(
                MAGIC_S2C,
                new byte[] {(byte) TYPE_CELEBRATE, (byte) (rewardGranted ? 1 : 0)},
                MAX_S2C_BYTES);
    }

    // ------------------------------------------------------------------ encode (C2S)

    public static byte[] encodeHubShown() {
        return frame(MAGIC_C2S, new byte[] {(byte) TYPE_HUB_SHOWN}, MAX_C2S_BYTES);
    }

    public static byte[] encodeWelcomeShown() {
        return frame(MAGIC_C2S, new byte[] {(byte) TYPE_WELCOME_SHOWN}, MAX_C2S_BYTES);
    }

    public static byte[] encodeToastShown(int toastId) {
        requireToastId(toastId);
        return frame(
                MAGIC_C2S,
                new byte[] {(byte) TYPE_TOAST_SHOWN, (byte) toastId},
                MAX_C2S_BYTES);
    }

    public static byte[] encodeToastSuppressed(int toastId) {
        requireToastId(toastId);
        return frame(
                MAGIC_C2S,
                new byte[] {(byte) TYPE_TOAST_SUPPRESSED, (byte) toastId},
                MAX_C2S_BYTES);
    }

    // ------------------------------------------------------------------ decode

    public static SnapshotDecode decodeSnapshot(byte[] frameBytes) {
        Cursor cursor = new Cursor(body(frameBytes, MAGIC_S2C, MAX_S2C_BYTES));
        int actualType = cursor.u8();
        if (actualType != TYPE_SNAPSHOT) {
            throw new IllegalArgumentException("not a SNAPSHOT: " + actualType);
        }
        int flags = cursor.u8();
        if ((flags & 0x80) != 0) {
            throw new IllegalArgumentException("snapshot flags bit7 set");
        }
        int stepsMask = cursor.u8();
        if (stepsMask > 0x07) {
            throw new IllegalArgumentException("stepsMask out of range: " + stepsMask);
        }
        int rewardOrdinal = cursor.u8();
        OnboardingState.RewardState[] rewards = OnboardingState.RewardState.values();
        if (rewardOrdinal >= rewards.length) {
            throw new IllegalArgumentException("rewardState out of range: " + rewardOrdinal);
        }
        int pendingWire = cursor.u8();
        int pending = pendingWire == PENDING_NONE_WIRE ? -1 : pendingWire;
        if (pending > 5) {
            throw new IllegalArgumentException("pendingToast out of range: " + pendingWire);
        }
        cursor.requireEnd();
        Snapshot snapshot =
                new Snapshot(
                        (flags & 0x01) != 0,
                        (flags & 0x02) != 0,
                        (flags & 0x04) != 0,
                        (flags & 0x08) != 0,
                        (flags & 0x10) != 0,
                        (flags & 0x20) != 0,
                        (flags & 0x40) != 0,
                        stepsMask,
                        rewards[rewardOrdinal],
                        pending);
        return new SnapshotDecode(snapshot);
    }

    public record SnapshotDecode(Snapshot snapshot) {}

    public record ToastOfferDecode(int toastId, String text) {}

    public static ToastOfferDecode decodeToastOffer(byte[] frameBytes) {
        Cursor cursor = new Cursor(body(frameBytes, MAGIC_S2C, MAX_S2C_BYTES));
        if (cursor.u8() != TYPE_TOAST_OFFER) {
            throw new IllegalArgumentException("not a TOAST_OFFER");
        }
        int toastId = cursor.u8();
        requireToastId(toastId);
        String text = cursor.string(MAX_TEXT_BYTES);
        cursor.requireEnd();
        return new ToastOfferDecode(toastId, text);
    }

    public static C2SMessage decodeC2S(byte[] frameBytes) {
        Cursor cursor = new Cursor(body(frameBytes, MAGIC_C2S, MAX_C2S_BYTES));
        int type = cursor.u8();
        switch (type) {
            case TYPE_HUB_SHOWN -> {
                cursor.requireEnd();
                return new C2SMessage(type, -1);
            }
            case TYPE_WELCOME_SHOWN -> {
                cursor.requireEnd();
                return new C2SMessage(type, -1);
            }
            case TYPE_TOAST_SHOWN, TYPE_TOAST_SUPPRESSED -> {
                int toastId = cursor.u8();
                requireToastId(toastId);
                cursor.requireEnd();
                return new C2SMessage(type, toastId);
            }
            default -> throw new IllegalArgumentException("unknown onboarding c2s type: " + type);
        }
    }

    // ------------------------------------------------------------------ framing helpers

    static byte[] frame(int magic, byte[] body, int maxBytes) {
        int total = HEADER_BYTES + body.length;
        if (total > maxBytes) {
            throw new IllegalArgumentException("frame too large: " + total + " > " + maxBytes);
        }
        ByteBuffer buffer = ByteBuffer.allocate(total);
        buffer.putInt(magic);
        buffer.put((byte) VERSION);
        buffer.putInt(body.length);
        buffer.put(body);
        return buffer.array();
    }

    /** Validates the shared header and returns the body bytes as a fresh ByteBuffer. */
    static ByteBuffer body(byte[] frameBytes, int expectedMagic, int maxBytes) {
        if (frameBytes == null || frameBytes.length < HEADER_BYTES) {
            throw new IllegalArgumentException("frame too short");
        }
        if (frameBytes.length > maxBytes) {
            throw new IllegalArgumentException("frame too large: " + frameBytes.length);
        }
        ByteBuffer buffer = ByteBuffer.wrap(frameBytes);
        int magic = buffer.getInt();
        if (magic != expectedMagic) {
            throw new IllegalArgumentException("bad magic");
        }
        int version = buffer.get() & 0xFF;
        if (version != VERSION) {
            throw new IllegalArgumentException("bad version: " + version);
        }
        int bodyLen = buffer.getInt();
        if (bodyLen < 0 || bodyLen != frameBytes.length - HEADER_BYTES) {
            throw new IllegalArgumentException("bad bodyLen: " + bodyLen);
        }
        byte[] bodyBytes = new byte[bodyLen];
        buffer.get(bodyBytes);
        return ByteBuffer.wrap(bodyBytes);
    }

    static byte[] encodeString(String text, int maxBytes) {
        if (text == null) {
            throw new IllegalArgumentException("text must not be null");
        }
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > maxBytes) {
            throw new IllegalArgumentException("string too long: " + utf8.length + " > " + maxBytes);
        }
        byte[] out = new byte[2 + utf8.length];
        out[0] = (byte) (utf8.length >>> 8);
        out[1] = (byte) utf8.length;
        System.arraycopy(utf8, 0, out, 2, utf8.length);
        return out;
    }

    static void requireToastId(int toastId) {
        if (toastId < 0 || toastId > 5) {
            throw new IllegalArgumentException("toastId out of range: " + toastId);
        }
    }

    /** Strict cursor over a frame body; every over-read/under-read is an IllegalArgumentException. */
    static final class Cursor {
        private final ByteBuffer buffer;

        Cursor(ByteBuffer buffer) {
            this.buffer = buffer;
        }

        int u8() {
            if (!buffer.hasRemaining()) {
                throw new IllegalArgumentException("unexpected end of body");
            }
            return buffer.get() & 0xFF;
        }

        int u16() {
            return (u8() << 8) | u8();
        }

        long u64() {
            if (buffer.remaining() < 8) {
                throw new IllegalArgumentException("unexpected end of body (u64)");
            }
            return buffer.getLong();
        }

        int u32() {
            if (buffer.remaining() < 4) {
                throw new IllegalArgumentException("unexpected end of body (u32)");
            }
            return buffer.getInt();
        }

        byte[] bytes(int count) {
            if (count < 0 || buffer.remaining() < count) {
                throw new IllegalArgumentException("unexpected end of body (bytes)");
            }
            byte[] out = new byte[count];
            buffer.get(out);
            return out;
        }

        String string(int maxBytes) {
            int len = u16();
            if (len > maxBytes) {
                throw new IllegalArgumentException("string too long: " + len + " > " + maxBytes);
            }
            byte[] raw = bytes(len);
            try {
                return StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(raw))
                        .toString();
            } catch (CharacterCodingException ex) {
                throw new IllegalArgumentException("invalid UTF-8 string", ex);
            }
        }

        void requireEnd() {
            if (buffer.hasRemaining()) {
                throw new IllegalArgumentException("trailing bytes: " + buffer.remaining());
            }
        }
    }
}

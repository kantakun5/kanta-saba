package dev.fugu.companion.client.onboarding;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Binary codec for {@code fugu:onboarding_s2c} ({@code FOS1} v1) and
 * {@code fugu:onboarding_c2s} ({@code FOC1} v1) (B-239 design §3-2).
 *
 * <p>Frame: {@code [4B magic BE][1B version=1][4B bodyLen BE][body]}. The first body byte is the
 * message type. Strings are {@code [2B unsigned BE byte-length][UTF-8 bytes]}. Decoding is strict:
 * size limits, magic/version/length mismatches, unknown types, out-of-range fields, surplus or
 * truncated bytes and malformed UTF-8 all yield {@link Optional#empty()}; encoding an invalid
 * message throws {@link IllegalArgumentException}. No client-supplied command or free text other
 * than the fixed S2C toast text is ever carried by this channel.
 *
 * <p>S2C bodies: {@code 0x01} Snapshot {@code (flags, stepsMask, rewardState, pendingToast)},
 * {@code 0x02} WelcomeOffer {@code (reason)}, {@code 0x03} ToastOffer
 * {@code (toastId, string)}, {@code 0x04} Celebrate {@code (0/1)}. Snapshot flags use bit0
 * welcomeOfferAuto, bit1 hudVisible, bit2 completed, bit3 hidden, bit4 tradersAvailable,
 * bit5 combatAvailable, bit6 leftAltAvailable; bit7 is reserved and must be 0. The pending-toast
 * byte is {@code 0xFF} for none, otherwise 0..5.
 *
 * <p>C2S bodies: {@code 0x10} HubShown (empty), {@code 0x11} WelcomeShown (empty),
 * {@code 0x12} ToastShown {@code (toastId)}, {@code 0x13} ToastSuppressed {@code (toastId)}.
 * The future {@code 0x14} HIDE_MINI_HUD mentioned in the design memo is intentionally not part of
 * this v1 contract and decodes as an unknown type.
 */
public final class OnboardingProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:onboarding_s2c";
    public static final String C2S_CHANNEL = "fugu:onboarding_c2s";

    public static final int S2C_MAGIC = 0x464F5331; // FOS1
    public static final int C2S_MAGIC = 0x464F4331; // FOC1
    public static final int VERSION = 1;
    public static final int HEADER_BYTES = 9;

    public static final int MAX_S2C_BYTES = 1024;
    public static final int MAX_C2S_BYTES = 256;

    public static final int MAX_TOAST_TEXT_BYTES = 512;
    public static final int PENDING_TOAST_NONE = -1;

    private static final int TYPE_SNAPSHOT = 0x01;
    private static final int TYPE_WELCOME_OFFER = 0x02;
    private static final int TYPE_TOAST_OFFER = 0x03;
    private static final int TYPE_CELEBRATE = 0x04;

    private static final int TYPE_HUB_SHOWN = 0x10;
    private static final int TYPE_WELCOME_SHOWN = 0x11;
    private static final int TYPE_TOAST_SHOWN = 0x12;
    private static final int TYPE_TOAST_SUPPRESSED = 0x13;

    private OnboardingProtocolCodec() {}

    /** Immutable onboarding progress snapshot carried by the S2C {@code 0x01} message. */
    public record OnboardingSnapshot(
            boolean welcomeOfferAuto,
            boolean hudVisible,
            boolean completed,
            boolean hidden,
            boolean tradersAvailable,
            boolean combatAvailable,
            boolean leftAltAvailable,
            int stepsMask,
            int rewardState,
            int pendingToastId) {
        public static final OnboardingSnapshot EMPTY =
                new OnboardingSnapshot(false, false, false, false, false, false, false, 0, 0, -1);

        public OnboardingSnapshot {
            if (stepsMask < 0 || stepsMask > 7) {
                throw new IllegalArgumentException("stepsMask out of range 0..7: " + stepsMask);
            }
            if (rewardState < 0 || rewardState > 3) {
                throw new IllegalArgumentException("rewardState out of range 0..3: " + rewardState);
            }
            if (pendingToastId < -1 || pendingToastId > 5) {
                throw new IllegalArgumentException("pendingToastId out of range -1..5: " + pendingToastId);
            }
        }

        /** Step 0=menu, 1=trader, 2=combat (bit index into {@code stepsMask}). */
        public boolean stepDone(int step) {
            return step >= 0 && step <= 2 && (stepsMask & (1 << step)) != 0;
        }

        public boolean allStepsDone() {
            return stepsMask == 7;
        }

        /**
         * Both joined capabilities must be present before the rewarded course may progress
         * (mirrors fabric {@code OnboardingSnapshotView.capabilitiesNormal()}).
         */
        public boolean capabilitiesNormal() {
            return tradersAvailable && combatAvailable;
        }

        /**
         * Mini-HUD display gate (design §3-7, mirrors fabric
         * {@code OnboardingSnapshotView.isMiniHudVisible()}): visible flag on, not hidden, not
         * completed, and both capabilities normal.
         */
        public boolean miniHudVisible() {
            return hudVisible && !hidden && !completed && capabilitiesNormal();
        }
    }

    /** Server-to-client onboarding messages. */
    public sealed interface S2c permits Snapshot, WelcomeOffer, ToastOffer, Celebrate {}

    public record Snapshot(OnboardingSnapshot snapshot) implements S2c {
        public Snapshot {
            if (snapshot == null) {
                throw new IllegalArgumentException("snapshot must not be null");
            }
        }
    }

    /** Reason 0=auto (first join), 1=replay ({@code /onboarding guide}). */
    public record WelcomeOffer(int reason) implements S2c {
        public WelcomeOffer {
            if (reason < 0 || reason > 1) {
                throw new IllegalArgumentException("welcome offer reason out of range 0..1: " + reason);
            }
        }
    }

    /** Toast ids 0..5 (mining/craft/anvil/brewing/cooking/fishing), text at most 512 UTF-8 bytes. */
    public record ToastOffer(int toastId, String text) implements S2c {
        public ToastOffer {
            if (toastId < 0 || toastId > 5) {
                throw new IllegalArgumentException("toastId out of range 0..5: " + toastId);
            }
            if (text == null) {
                throw new IllegalArgumentException("toast text must not be null");
            }
            int bytes = text.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_TOAST_TEXT_BYTES) {
                throw new IllegalArgumentException(
                        "toast text exceeds " + MAX_TOAST_TEXT_BYTES + " UTF-8 bytes: " + bytes);
            }
        }
    }

    public record Celebrate(boolean rewardGranted) implements S2c {}

    /** Client-to-server onboarding acknowledgements. No free text or commands are accepted. */
    public sealed interface C2s permits HubShown, WelcomeShown, ToastShown, ToastSuppressed {}

    public record HubShown() implements C2s {}

    public record WelcomeShown() implements C2s {}

    public record ToastShown(int toastId) implements C2s {
        public ToastShown {
            if (toastId < 0 || toastId > 5) {
                throw new IllegalArgumentException("toastId out of range 0..5: " + toastId);
            }
        }
    }

    public record ToastSuppressed(int toastId) implements C2s {
        public ToastSuppressed {
            if (toastId < 0 || toastId > 5) {
                throw new IllegalArgumentException("toastId out of range 0..5: " + toastId);
            }
        }
    }

    public static byte[] encodeS2c(S2c msg) {
        if (msg == null) {
            throw new IllegalArgumentException("s2c message must not be null");
        }
        byte[] body;
        if (msg instanceof Snapshot s) {
            OnboardingSnapshot v = s.snapshot();
            int flags = (v.welcomeOfferAuto() ? 0x01 : 0)
                    | (v.hudVisible() ? 0x02 : 0)
                    | (v.completed() ? 0x04 : 0)
                    | (v.hidden() ? 0x08 : 0)
                    | (v.tradersAvailable() ? 0x10 : 0)
                    | (v.combatAvailable() ? 0x20 : 0)
                    | (v.leftAltAvailable() ? 0x40 : 0);
            body = new byte[] {
                (byte) TYPE_SNAPSHOT,
                (byte) flags,
                (byte) v.stepsMask(),
                (byte) v.rewardState(),
                (byte) (v.pendingToastId() == PENDING_TOAST_NONE ? 0xFF : v.pendingToastId())
            };
        } else if (msg instanceof WelcomeOffer w) {
            body = new byte[] {(byte) TYPE_WELCOME_OFFER, (byte) w.reason()};
        } else if (msg instanceof ToastOffer t) {
            byte[] utf8 = t.text().getBytes(StandardCharsets.UTF_8);
            if (utf8.length > MAX_TOAST_TEXT_BYTES) {
                throw new IllegalArgumentException(
                        "toast text exceeds " + MAX_TOAST_TEXT_BYTES + " UTF-8 bytes: " + utf8.length);
            }
            ByteBuffer buf = ByteBuffer.allocate(1 + 1 + 2 + utf8.length);
            buf.put((byte) TYPE_TOAST_OFFER);
            buf.put((byte) t.toastId());
            buf.putShort((short) utf8.length);
            buf.put(utf8);
            body = buf.array();
        } else if (msg instanceof Celebrate c) {
            body = new byte[] {(byte) TYPE_CELEBRATE, (byte) (c.rewardGranted() ? 1 : 0)};
        } else {
            throw new IllegalArgumentException("unsupported s2c message: " + msg);
        }
        return frame(S2C_MAGIC, body, MAX_S2C_BYTES, "onboarding_s2c");
    }

    public static Optional<S2c> decodeS2c(byte[] bytes) {
        byte[] body = unframe(bytes, S2C_MAGIC, MAX_S2C_BYTES);
        if (body == null) {
            return Optional.empty();
        }
        try {
            int type = Byte.toUnsignedInt(body[0]);
            return switch (type) {
                case TYPE_SNAPSHOT -> {
                    if (body.length != 5) {
                        yield Optional.empty();
                    }
                    int flags = Byte.toUnsignedInt(body[1]);
                    if ((flags & 0x80) != 0) {
                        yield Optional.empty();
                    }
                    int pendingRaw = Byte.toUnsignedInt(body[4]);
                    int pending = pendingRaw == 0xFF ? PENDING_TOAST_NONE : pendingRaw;
                    yield Optional.of(new Snapshot(new OnboardingSnapshot(
                            (flags & 0x01) != 0,
                            (flags & 0x02) != 0,
                            (flags & 0x04) != 0,
                            (flags & 0x08) != 0,
                            (flags & 0x10) != 0,
                            (flags & 0x20) != 0,
                            (flags & 0x40) != 0,
                            Byte.toUnsignedInt(body[2]),
                            Byte.toUnsignedInt(body[3]),
                            pending)));
                }
                case TYPE_WELCOME_OFFER -> {
                    if (body.length != 2) {
                        yield Optional.empty();
                    }
                    yield Optional.of(new WelcomeOffer(Byte.toUnsignedInt(body[1])));
                }
                case TYPE_TOAST_OFFER -> {
                    if (body.length < 4) {
                        yield Optional.empty();
                    }
                    int toastId = Byte.toUnsignedInt(body[1]);
                    int textLen = ((body[2] & 0xFF) << 8) | (body[3] & 0xFF);
                    if (textLen > MAX_TOAST_TEXT_BYTES || body.length != 4 + textLen) {
                        yield Optional.empty();
                    }
                    String text = decodeUtf8Strict(body, 4, textLen);
                    if (text == null) {
                        yield Optional.empty();
                    }
                    yield Optional.of(new ToastOffer(toastId, text));
                }
                case TYPE_CELEBRATE -> {
                    if (body.length != 2) {
                        yield Optional.empty();
                    }
                    int v = Byte.toUnsignedInt(body[1]);
                    if (v != 0 && v != 1) {
                        yield Optional.empty();
                    }
                    yield Optional.of(new Celebrate(v == 1));
                }
                default -> Optional.empty();
            };
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static byte[] encodeC2s(C2s msg) {
        if (msg == null) {
            throw new IllegalArgumentException("c2s message must not be null");
        }
        byte[] body;
        if (msg instanceof HubShown) {
            body = new byte[] {(byte) TYPE_HUB_SHOWN};
        } else if (msg instanceof WelcomeShown) {
            body = new byte[] {(byte) TYPE_WELCOME_SHOWN};
        } else if (msg instanceof ToastShown t) {
            body = new byte[] {(byte) TYPE_TOAST_SHOWN, (byte) t.toastId()};
        } else if (msg instanceof ToastSuppressed t) {
            body = new byte[] {(byte) TYPE_TOAST_SUPPRESSED, (byte) t.toastId()};
        } else {
            throw new IllegalArgumentException("unsupported c2s message: " + msg);
        }
        return frame(C2S_MAGIC, body, MAX_C2S_BYTES, "onboarding_c2s");
    }

    public static Optional<C2s> decodeC2s(byte[] bytes) {
        byte[] body = unframe(bytes, C2S_MAGIC, MAX_C2S_BYTES);
        if (body == null) {
            return Optional.empty();
        }
        try {
            int type = Byte.toUnsignedInt(body[0]);
            return switch (type) {
                case TYPE_HUB_SHOWN -> body.length == 1 ? Optional.of(new HubShown()) : Optional.empty();
                case TYPE_WELCOME_SHOWN -> body.length == 1 ? Optional.of(new WelcomeShown()) : Optional.empty();
                case TYPE_TOAST_SHOWN -> body.length == 2
                        ? Optional.of(new ToastShown(Byte.toUnsignedInt(body[1])))
                        : Optional.empty();
                case TYPE_TOAST_SUPPRESSED -> body.length == 2
                        ? Optional.of(new ToastSuppressed(Byte.toUnsignedInt(body[1])))
                        : Optional.empty();
                default -> Optional.empty();
            };
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static byte[] frame(int magic, byte[] body, int maxBytes, String label) {
        int total = HEADER_BYTES + body.length;
        if (total > maxBytes) {
            throw new IllegalArgumentException(label + " payload exceeds " + maxBytes + " bytes: " + total);
        }
        ByteBuffer buf = ByteBuffer.allocate(total);
        buf.putInt(magic);
        buf.put((byte) VERSION);
        buf.putInt(body.length);
        buf.put(body);
        return buf.array();
    }

    /** Returns the body, or {@code null} when the frame is invalid in any way. */
    private static byte[] unframe(byte[] bytes, int expectedMagic, int maxBytes) {
        if (bytes == null || bytes.length < HEADER_BYTES + 1 || bytes.length > maxBytes) {
            return null;
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        if (buf.getInt() != expectedMagic) {
            return null;
        }
        if (Byte.toUnsignedInt(buf.get()) != VERSION) {
            return null;
        }
        int bodyLen = buf.getInt();
        if (bodyLen <= 0 || bodyLen != bytes.length - HEADER_BYTES) {
            return null;
        }
        byte[] body = new byte[bodyLen];
        System.arraycopy(bytes, HEADER_BYTES, body, 0, bodyLen);
        return body;
    }

    private static String decodeUtf8Strict(byte[] bytes, int offset, int length) {
        try {
            CharBuffer decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, offset, length));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }
}

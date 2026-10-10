package dev.fugu.companion.protocol;

import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.OptionalLong;

public record NoticeS2C(
        String noticeType,
        String message,
        String currencyIdOrEmpty,
        OptionalLong deltaMinor) {

    public NoticeS2C {
        Objects.requireNonNull(noticeType, "noticeType");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(currencyIdOrEmpty, "currencyIdOrEmpty");
        Objects.requireNonNull(deltaMinor, "deltaMinor");
    }

    public static NoticeS2C plain(String noticeType, String message) {
        return new NoticeS2C(noticeType, message, "", OptionalLong.empty());
    }

    public static NoticeS2C balanceDelta(String message, String currencyId, long deltaMinor) {
        return new NoticeS2C("balance_delta", message, currencyId, OptionalLong.of(deltaMinor));
    }

    public byte[] encode() {
        ByteBuffer buffer = ProtocolCodecs.allocate(4096);
        ProtocolCodecs.writeHeader(buffer, CompanionChannel.NOTICE_S2C);
        ProtocolCodecs.writeString(buffer, noticeType);
        ProtocolCodecs.writeString(buffer, message);
        ProtocolCodecs.writeString(buffer, currencyIdOrEmpty);
        if (deltaMinor.isPresent()) {
            buffer.put((byte) 1);
            buffer.putLong(deltaMinor.getAsLong());
        } else {
            buffer.put((byte) 0);
            buffer.putLong(0L);
        }
        buffer.flip();
        byte[] out = new byte[buffer.remaining()];
        buffer.get(out);
        return out;
    }

    public static NoticeS2C decode(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        CompanionChannel channel = ProtocolCodecs.readHeader(buffer);
        if (channel != CompanionChannel.NOTICE_S2C) {
            throw new IllegalArgumentException("Expected NOTICE_S2C, got " + channel);
        }
        String noticeType = ProtocolCodecs.readString(buffer);
        String message = ProtocolCodecs.readString(buffer);
        String currencyId = ProtocolCodecs.readString(buffer);
        boolean hasDelta = buffer.get() != 0;
        long delta = buffer.getLong();
        return new NoticeS2C(
                noticeType, message, currencyId, hasDelta ? OptionalLong.of(delta) : OptionalLong.empty());
    }
}

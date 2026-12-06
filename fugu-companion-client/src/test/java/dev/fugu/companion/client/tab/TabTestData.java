package dev.fugu.companion.client.tab;

import java.util.UUID;

/** Hand-built FGT1 lines matching {@code dev.fugu.api.tab.TabWireFormat}'s output shape. */
final class TabTestData {
    static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    static final UUID VIEWER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    static final long NOW = 1_760_000_000_000L;

    private TabTestData() {}

    static String detail(
            String nonce, UUID id, String name, boolean online, long lastSeen, long at, String fields) {
        return "FGT1|detail|"
                + nonce
                + "|"
                + id
                + "|{\"name\":\""
                + name
                + "\",\"online\":"
                + (online ? 1 : 0)
                + ",\"lastSeen\":"
                + lastSeen
                + ",\"at\":"
                + at
                + ",\"fields\":["
                + fields
                + "]}";
    }

    static String detail(String nonce, UUID id, String name, boolean online, String fields) {
        return detail(nonce, id, name, online, 0L, NOW, fields);
    }

    static String text(String kind, String state, String value) {
        return "{\"k\":\"" + kind + "\",\"s\":\"" + state + "\",\"t\":\"" + value + "\"}";
    }

    static String number(String kind, String state, long value) {
        return "{\"k\":\"" + kind + "\",\"s\":\"" + state + "\",\"n\":" + value + "}";
    }

    static String state(String kind, String state) {
        return "{\"k\":\"" + kind + "\",\"s\":\"" + state + "\"}";
    }

    static String trade(String nonce, String result, String message) {
        return "FGT1|trade|" + nonce + "|" + result + "|" + message;
    }

    static String error(String nonce, String code, String message) {
        return "FGT1|error|" + nonce + "|" + code + "|" + message;
    }

    static TabDetail.Field visibleText(String kind, String value) {
        return new TabDetail.Field(kind, "VISIBLE", value, null);
    }

    static TabDetail.Field visibleNumber(String kind, long value) {
        return new TabDetail.Field(kind, "VISIBLE", null, value);
    }

    static TabDetail online(String name, TabDetail.Field... fields) {
        return new TabDetail(A, name, true, 0L, NOW, java.util.List.of(fields));
    }

    static TabDetail offline(String name, long lastSeen, TabDetail.Field... fields) {
        return new TabDetail(A, name, false, lastSeen, NOW, java.util.List.of(fields));
    }
}

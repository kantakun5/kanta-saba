package dev.fugu.map.chat;

/**
 * Local (fugu-map-owned) result of a web-origin chat send (B-242e Round 1). Intentionally
 * independent of the optional DiscordHub chat SPI type: this record is the return type of
 * {@link WebChatRelayService} and of the gateway RPC web-chat handler, so those classes can load
 * and run (fail-closed fallback) even when the SPI class is absent from the classpath. The
 * isolated bridge converts SPI results into this shape.
 */
public record WebChatSendOutcome(boolean accepted, String errorCode, String renderedMessage) {
    public WebChatSendOutcome {
        errorCode = errorCode == null ? "" : errorCode;
        renderedMessage = renderedMessage == null ? "" : renderedMessage;
    }

    public static WebChatSendOutcome ok(String renderedMessage) {
        return new WebChatSendOutcome(true, "", renderedMessage);
    }

    public static WebChatSendOutcome rejected(String errorCode) {
        return new WebChatSendOutcome(false,
                errorCode == null || errorCode.isBlank() ? "chat_rejected" : errorCode, "");
    }
}

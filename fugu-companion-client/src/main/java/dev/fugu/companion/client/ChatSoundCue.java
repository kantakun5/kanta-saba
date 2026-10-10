package dev.fugu.companion.client;

import dev.fugu.companion.protocol.NoticeS2C;

/** D-067 Companion cue: play when noticeType is chat_sound. */
public final class ChatSoundCue {
    public static final String NOTICE_TYPE = "chat_sound";

    private ChatSoundCue() {}

    public static boolean shouldPlay(NoticeS2C notice) {
        return notice != null && NOTICE_TYPE.equals(notice.noticeType());
    }

    public static NoticeS2C create() {
        return NoticeS2C.plain(NOTICE_TYPE, "chat");
    }
}

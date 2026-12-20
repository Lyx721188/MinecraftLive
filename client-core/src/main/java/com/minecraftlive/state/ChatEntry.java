package com.minecraftlive.state;

import com.minecraftlive.protocol.ChatSenderRole;

import java.util.UUID;

public final class ChatEntry {
    private final UUID senderId;
    private final String senderName;
    private final ChatSenderRole senderRole;
    private final String content;
    private final long timestampMs;

    public ChatEntry(
            UUID senderId,
            String senderName,
            ChatSenderRole senderRole,
            String content,
            long timestampMs
    ) {
        this.senderId = senderId;
        this.senderName = senderName;
        this.senderRole = senderRole;
        this.content = content;
        this.timestampMs = timestampMs;
    }

    public UUID senderId() { return senderId; }
    public String senderName() { return senderName; }
    public ChatSenderRole senderRole() { return senderRole; }
    public String content() { return content; }
    public long timestampMs() { return timestampMs; }
}

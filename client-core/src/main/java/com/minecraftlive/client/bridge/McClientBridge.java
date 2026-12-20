package com.minecraftlive.client.bridge;

import com.minecraftlive.state.ChatEntry;

import java.nio.file.Path;

public interface McClientBridge {
    String mcVersion();

    Path configDirectory();

    Path gameDirectory();

    String playerName();

    boolean isInWorld();

    boolean isOnThirdPartyServer();

    String currentDimensionKey();

    String translate(String key, Object... args);

    void showLocalChat(ChatEntry entry);
}

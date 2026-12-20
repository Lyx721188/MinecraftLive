package com.minecraftlive.client.bridge;

import com.minecraftlive.config.RoomConfig;
import com.minecraftlive.protocol.HostSnapshot;

public interface McHostWorldAdapter {
    void reset();

    void requestFullResync();

    int syncedChunkCount();

    HostSnapshot collect(RoomConfig config);
}

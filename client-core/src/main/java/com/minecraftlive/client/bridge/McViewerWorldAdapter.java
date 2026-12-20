package com.minecraftlive.client.bridge;

import com.minecraftlive.config.RoomConfig;
import com.minecraftlive.protocol.CameraState;
import com.minecraftlive.protocol.HostSnapshot;

public interface McViewerWorldAdapter {
    boolean isUsingTemporaryWorld();

    boolean isWorldReady();

    boolean ensureWorldLoaded();

    String consumeBootstrapError();

    void releaseTemporaryWorld();

    void tickCleanup();

    void queueSnapshot(HostSnapshot snapshot);

    void requestSeekReset();

    void tickMirror();

    void applyClientEffects(HostSnapshot snapshot, boolean hideHostPlayer, RoomConfig config);

    void setHideHostPlayer(boolean hideHostPlayer);

    void clearMirroredWorld();

    void forceSpectator();

    void applyCameraPose(CameraState camera, boolean syncServerPlayer, boolean forceSnap);

    void repositionViewer(String dimensionKey, double x, double y, double z);

    double[] currentPlayerPos();

    String currentClientDimension();
}

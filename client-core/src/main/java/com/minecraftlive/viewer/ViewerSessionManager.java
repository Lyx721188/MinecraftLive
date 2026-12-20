package com.minecraftlive.viewer;

import com.minecraftlive.client.bridge.McClientBridge;
import com.minecraftlive.client.bridge.McViewerWorldAdapter;
import com.minecraftlive.protocol.CameraMode;
import com.minecraftlive.protocol.CameraState;
import com.minecraftlive.protocol.ChatMessage;
import com.minecraftlive.protocol.ClosePayload;
import com.minecraftlive.protocol.ErrorPayload;
import com.minecraftlive.protocol.HostSnapshot;
import com.minecraftlive.protocol.ProtocolModelsKt;
import com.minecraftlive.protocol.RepositionPayload;
import com.minecraftlive.protocol.RoomState;
import com.minecraftlive.protocol.ViewerControl;
import com.minecraftlive.protocol.ViewerIntent;
import com.minecraftlive.state.MinecraftLiveClientState;
import com.minecraftlive.util.ClientI18n;

import java.util.List;

public final class ViewerSessionManager {
    private static final long SERVER_FOLLOW_SYNC_INTERVAL_MS = 250L;

    private final MinecraftLiveClientState state;

    private ViewerRelayClient relayClient;
    private HostSnapshot latestSnapshot;
    private CameraMode cameraMode = CameraMode.FREE_SPECTATOR;
    private long lastDimensionMismatchInfoMs = 0L;
    private long lastBootstrapInfoMs = 0L;
    private long lastServerFollowSyncMs = 0L;
    private boolean initialCameraAligned = false;
    private boolean joinRequestSent = false;
    private String lastHostDimension = "";

    public ViewerSessionManager(MinecraftLiveClientState state) {
        this.state = state;
    }

    public boolean connect(String host, int port, String roomCode, String passcode) {
        if (state.hostSessionManager().isHosting()) {
            return false;
        }
        if (state.replaySessionManager().isPlaying()) {
            state.replaySessionManager().stop();
        }
        disconnect();

        McClientBridge bridge = state.bridge();
        McViewerWorldAdapter viewerAdapter = state.viewerAdapter();
        if (bridge == null || viewerAdapter == null) {
            return false;
        }
        String viewerName = bridge.playerName();
        String mcVersion = bridge.mcVersion();
        if (mcVersion == null || mcVersion.trim().isEmpty()) {
            mcVersion = ProtocolModelsKt.SUPPORTED_MC_VERSION;
        }
        state.clearChatHistory();

        try {
            relayClient = new ViewerRelayClient(host, port, viewerName, mcVersion, roomCode, passcode);
            relayClient.connect();
            initialCameraAligned = false;
            joinRequestSent = false;
            lastHostDimension = "";
            viewerAdapter.setHideHostPlayer(cameraMode == CameraMode.FOLLOW_HOST);
            if (!bridge.isInWorld()) {
                viewerAdapter.ensureWorldLoaded();
                state.info(ClientI18n.tr("info.minecraftlive.viewer_preparing_world"));
            } else {
                state.info(ClientI18n.tr("info.minecraftlive.viewer_connected", host, port));
            }
            return true;
        } catch (Throwable t) {
            disconnect();
            String message = t.getMessage();
            if (message == null || message.trim().isEmpty()) {
                message = t.getClass().getSimpleName();
            }
            state.error(ClientI18n.tr("info.minecraftlive.join_failed", message));
            return false;
        }
    }

    public void disconnect() {
        McViewerWorldAdapter viewerAdapter = state.viewerAdapter();
        state.stopRecording();
        if (viewerAdapter != null) {
            viewerAdapter.clearMirroredWorld();
            viewerAdapter.releaseTemporaryWorld();
        }
        if (relayClient != null) {
            relayClient.close();
            relayClient = null;
        }
        state.resetRoomState();
        latestSnapshot = null;
        initialCameraAligned = false;
        joinRequestSent = false;
        lastHostDimension = "";
    }

    public boolean isConnected() {
        return relayClient != null && relayClient.isConnected();
    }

    public int loadedChunkCount() {
        return latestSnapshot == null ? 0 : latestSnapshot.getLoadedChunkSet().length;
    }

    public CameraMode cameraMode() {
        return cameraMode;
    }

    public void sendChat(String content) {
        if (isConnected() && relayClient != null) {
            relayClient.sendChat(content);
        }
    }

    public void setCameraMode(CameraMode mode) {
        if (mode == null) {
            return;
        }
        this.cameraMode = mode;
        McViewerWorldAdapter viewerAdapter = state.viewerAdapter();
        if (viewerAdapter != null) {
            viewerAdapter.setHideHostPlayer(mode == CameraMode.FOLLOW_HOST);
        }
        if (isConnected()) {
            if (mode == CameraMode.FOLLOW_HOST) {
                if (latestSnapshot != null && viewerAdapter != null) {
                    viewerAdapter.applyCameraPose(latestSnapshot.getPlayerCamera(), true, true);
                }
                state.info(ClientI18n.tr("info.minecraftlive.following_camera"));
            } else {
                state.info(ClientI18n.tr("info.minecraftlive.free_spectator_active"));
            }
        }
    }

    public CameraMode toggleCameraMode() {
        CameraMode next = cameraMode == CameraMode.FREE_SPECTATOR
                ? CameraMode.FOLLOW_HOST
                : CameraMode.FREE_SPECTATOR;
        setCameraMode(next);
        return next;
    }

    public boolean teleportToHost() {
        McViewerWorldAdapter viewerAdapter = state.viewerAdapter();
        if (!isConnected() || latestSnapshot == null || viewerAdapter == null || viewerAdapter.currentPlayerPos() == null) {
            return false;
        }
        viewerAdapter.applyCameraPose(latestSnapshot.getPlayerCamera(), true, true);
        state.info(ClientI18n.tr("info.minecraftlive.teleported_to_host"));
        return true;
    }

    public void tick() {
        McClientBridge bridge = state.bridge();
        McViewerWorldAdapter viewerAdapter = state.viewerAdapter();
        if (viewerAdapter == null) {
            return;
        }
        viewerAdapter.tickCleanup();

        if (relayClient == null) {
            return;
        }

        if (!relayClient.isConnected()) {
            ErrorPayload err = relayClient.consumeLastError();
            ClosePayload close = relayClient.closePayload();
            disconnect();
            if (err != null) {
                state.error(ClientI18n.trError(err.getErrorCode(), err.getDetail()));
            } else if (close != null) {
                state.info(ClientI18n.tr(
                        "info.minecraftlive.room_closed",
                        ClientI18n.trCloseReason(close.getReasonCode(), close.getDetail())
                ));
            } else {
                state.info(ClientI18n.tr("info.minecraftlive.disconnected"));
            }
            return;
        }

        ErrorPayload err = relayClient.consumeLastError();
        if (err != null) {
            state.error(ClientI18n.trError(err.getErrorCode(), err.getDetail()));
        }

        List<ChatMessage> chats = relayClient.consumeChatMessages();
        for (ChatMessage chat : chats) {
            state.addChatMessage(chat);
        }

        if (bridge != null && !bridge.isInWorld()) {
            viewerAdapter.ensureWorldLoaded();
            String bootstrapError = viewerAdapter.consumeBootstrapError();
            if (bootstrapError != null) {
                state.error(ClientI18n.tr("info.minecraftlive.viewer_world_failed", bootstrapError));
            } else {
                long now = System.currentTimeMillis();
                if (now - lastBootstrapInfoMs > 2000L) {
                    state.info(ClientI18n.tr("info.minecraftlive.viewer_preparing_world"));
                    lastBootstrapInfoMs = now;
                }
            }
        }

        relayClient.sendHeartbeat();

        HostSnapshot incomingSnapshot = relayClient.consumeSnapshot();
        if (incomingSnapshot != null) {
            viewerAdapter.queueSnapshot(incomingSnapshot);
            state.recordSnapshotIfActive(incomingSnapshot);
            latestSnapshot = incomingSnapshot;
        }

        double[] pos = viewerAdapter.currentPlayerPos();
        if (pos != null && viewerAdapter.isWorldReady()) {
            viewerAdapter.forceSpectator();

            ViewerIntent intent = ViewerIntent.HEARTBEAT;
            if (!joinRequestSent) {
                intent = ViewerIntent.REQUEST_JOIN;
                joinRequestSent = true;
            }

            ViewerControl control = new ViewerControl(intent, cameraMode, pos[0], pos[1], pos[2]);
            relayClient.sendControl(control);
        }

        RoomState roomState = relayClient.roomState();
        if (roomState != null) {
            state.updateRoomState(roomState);
        }

        viewerAdapter.tickMirror();

        if (latestSnapshot != null) {
            applyHostCamera(viewerAdapter, latestSnapshot);
            if (incomingSnapshot != null) {
                viewerAdapter.applyClientEffects(
                        incomingSnapshot,
                        cameraMode == CameraMode.FOLLOW_HOST,
                        state.roomConfig()
                );
            }
        }

        RepositionPayload reposition = relayClient.consumePendingReposition();
        if (reposition != null && pos != null) {
            double targetY = latestSnapshot != null ? latestSnapshot.getPlayerCamera().getY() : reposition.getY();
            String dim = latestSnapshot != null ? latestSnapshot.getDimensionKey() : "";
            viewerAdapter.repositionViewer(dim, reposition.getX(), targetY, reposition.getZ());
            state.info(ClientI18n.trError(reposition.getReasonCode(), ""));
        }
    }

    private void applyHostCamera(McViewerWorldAdapter viewerAdapter, HostSnapshot snapshot) {
        if (viewerAdapter.currentPlayerPos() == null) {
            return;
        }

        CameraState camera = snapshot.getPlayerCamera();
        String hostDim = snapshot.getDimensionKey();
        if (!lastHostDimension.isEmpty() && !lastHostDimension.equals(hostDim)) {
            initialCameraAligned = false;
        }
        lastHostDimension = hostDim;

        String localDimension = viewerAdapter.currentClientDimension();
        if (!viewerAdapter.isUsingTemporaryWorld() && !localDimension.equals(camera.getDimensionKey())) {
            long now = System.currentTimeMillis();
            if (now - lastDimensionMismatchInfoMs > 2000L) {
                state.info(ClientI18n.tr("info.minecraftlive.dimension_mismatch", camera.getDimensionKey()));
                lastDimensionMismatchInfoMs = now;
            }
            return;
        }

        if (!initialCameraAligned) {
            viewerAdapter.applyCameraPose(camera, true, true);
            initialCameraAligned = true;
            state.info(cameraMode == CameraMode.FOLLOW_HOST
                    ? ClientI18n.tr("info.minecraftlive.following_camera")
                    : ClientI18n.tr("info.minecraftlive.free_spectator_active"));
            return;
        }

        if (cameraMode == CameraMode.FOLLOW_HOST) {
            long now = System.currentTimeMillis();
            boolean syncServer = (now - lastServerFollowSyncMs) >= SERVER_FOLLOW_SYNC_INTERVAL_MS;
            if (syncServer) {
                lastServerFollowSyncMs = now;
            }
            viewerAdapter.applyCameraPose(camera, syncServer, false);
        }
    }
}

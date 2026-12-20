package com.minecraftlive.host;

import com.minecraftlive.client.bridge.McClientBridge;
import com.minecraftlive.client.bridge.McHostWorldAdapter;
import com.minecraftlive.config.RoomConfig;
import com.minecraftlive.protocol.AdminAction;
import com.minecraftlive.protocol.ChatMessage;
import com.minecraftlive.protocol.ClosePayload;
import com.minecraftlive.protocol.CloseReasonCode;
import com.minecraftlive.protocol.ErrorPayload;
import com.minecraftlive.protocol.HostAdminCommand;
import com.minecraftlive.protocol.HostSnapshot;
import com.minecraftlive.protocol.ProtocolModelsKt;
import com.minecraftlive.protocol.RoomState;
import com.minecraftlive.relay.RelayRoomServer;
import com.minecraftlive.state.MinecraftLiveClientState;
import com.minecraftlive.util.ClientI18n;

import java.util.List;
import java.util.UUID;

public final class HostSessionManager {
    private static final UUID ZERO_UUID = new UUID(0L, 0L);

    private final MinecraftLiveClientState state;

    private RelayRoomServer relayRoomServer;
    private HostRelayClient hostRelayClient;
    private RoomConfig config = RoomConfig.defaults();
    private int lastKnownViewerCount = 0;
    private long lastSnapshotSentAtMs = 0L;
    private volatile boolean hostingActive = false;

    public HostSessionManager(MinecraftLiveClientState state) {
        this.state = state;
    }

    public boolean startHosting(RoomConfig roomConfig) {
        if (isHosting() || state.viewerSessionManager().isConnected() || state.replaySessionManager().isPlaying()) {
            return false;
        }

        McClientBridge bridge = state.bridge();
        McHostWorldAdapter hostAdapter = state.hostAdapter();
        if (bridge == null || hostAdapter == null || !bridge.isInWorld()) {
            state.info(ClientI18n.tr("info.minecraftlive.viewer_need_world"));
            return false;
        }

        config = roomConfig.sanitized();
        hostAdapter.reset();
        state.clearChatHistory();

        String hostName = bridge.playerName();
        String mcVersion = bridge.mcVersion();
        if (mcVersion == null || mcVersion.trim().isEmpty()) {
            mcVersion = ProtocolModelsKt.SUPPORTED_MC_VERSION;
        }

        try {
            if (config.hostMode() == RoomConfig.HostMode.LOCAL_RELAY) {
                relayRoomServer = new RelayRoomServer(
                        config.bindAddress(),
                        config.port(),
                        config.maxViewers(),
                        config.tickRate(),
                        config.passcode(),
                        config.spectatorChatEnabled(),
                        config.roomCode()
                );
                relayRoomServer.start();
                hostRelayClient = new HostRelayClient(
                        "127.0.0.1",
                        relayRoomServer.boundPort(),
                        hostName,
                        mcVersion,
                        config.roomCode(),
                        config.passcode(),
                        config.hostToken(),
                        config.maxViewers(),
                        config.tickRate()
                );
                hostRelayClient.connect();
                hostingActive = true;
                lastKnownViewerCount = 0;
                lastSnapshotSentAtMs = 0L;
                RoomState initial = relayRoomServer.snapshotRoomState(config.roomCode());
                if (initial != null) {
                    state.updateRoomState(initial);
                }
                state.info(ClientI18n.tr(
                        "info.minecraftlive.hosting_started",
                        config.bindAddress(),
                        config.port(),
                        config.maxViewers()
                ));
            } else {
                hostRelayClient = new HostRelayClient(
                        config.remoteRelayHost(),
                        config.remoteRelayPort(),
                        hostName,
                        mcVersion,
                        config.roomCode(),
                        config.passcode(),
                        config.hostToken(),
                        config.maxViewers(),
                        config.tickRate()
                );
                hostRelayClient.connect();
                hostingActive = true;
                lastKnownViewerCount = 0;
                lastSnapshotSentAtMs = 0L;
                state.info(ClientI18n.tr(
                        "info.minecraftlive.hosting_cloud_started",
                        config.remoteRelayHost(),
                        config.remoteRelayPort(),
                        config.roomCode()
                ));
            }
            return true;
        } catch (Exception e) {
            stopHostingInternal(CloseReasonCode.HOST_CLOSED);
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            state.error(ClientI18n.tr("info.minecraftlive.host_failed", msg));
            return false;
        }
    }

    public void stopHosting() {
        stopHostingInternal(CloseReasonCode.HOST_CLOSED);
        state.info(ClientI18n.tr("info.minecraftlive.hosting_stopped"));
    }

    public void stopHosting(String reason) {
        stopHostingInternal(CloseReasonCode.HOST_CLOSED);
    }

    private void stopHostingInternal(CloseReasonCode reasonCode) {
        hostingActive = false;
        state.stopRecording();
        if (hostRelayClient != null) {
            hostRelayClient.close();
            hostRelayClient = null;
        }
        if (relayRoomServer != null) {
            relayRoomServer.stop(reasonCode, "");
            relayRoomServer = null;
        }
        McHostWorldAdapter hostAdapter = state.hostAdapter();
        if (hostAdapter != null) {
            hostAdapter.reset();
        }
        state.resetRoomState();
        lastKnownViewerCount = 0;
        lastSnapshotSentAtMs = 0L;
    }

    public void tick() {
        if (!hostingActive) {
            return;
        }

        McClientBridge bridge = state.bridge();
        McHostWorldAdapter hostAdapter = state.hostAdapter();
        if (bridge == null || hostAdapter == null || !bridge.isInWorld()) {
            stopHostingInternal(CloseReasonCode.HOST_CLOSED);
            state.info(ClientI18n.tr("info.minecraftlive.host_left_world"));
            return;
        }

        if (hostRelayClient == null || !hostRelayClient.isConnected()) {
            ErrorPayload err = hostRelayClient == null ? null : hostRelayClient.consumeLastError();
            ClosePayload close = hostRelayClient == null ? null : hostRelayClient.closePayload();
            stopHostingInternal(CloseReasonCode.HOST_DISCONNECTED);
            if (err != null) {
                state.error(ClientI18n.trError(err.getErrorCode(), err.getDetail()));
            } else if (close != null) {
                state.info(ClientI18n.tr(
                        "info.minecraftlive.room_closed",
                        ClientI18n.trCloseReason(close.getReasonCode(), close.getDetail())
                ));
            } else {
                state.error(ClientI18n.tr("info.minecraftlive.host_channel_disconnected"));
            }
            return;
        }

        ErrorPayload err = hostRelayClient.consumeLastError();
        if (err != null) {
            state.error(ClientI18n.trError(err.getErrorCode(), err.getDetail()));
        }

        List<ChatMessage> chats = hostRelayClient.consumeChatMessages();
        for (ChatMessage chat : chats) {
            state.addChatMessage(chat);
        }

        long now = System.currentTimeMillis();
        long intervalMs = Math.max(25L, 1000L / Math.max(1, config.tickRate()));
        if (now - lastSnapshotSentAtMs >= intervalMs - 10L) {
            HostSnapshot snapshot = hostAdapter.collect(config);
            if (snapshot != null) {
                hostRelayClient.sendSnapshot(snapshot);
                state.recordSnapshotIfActive(snapshot);
                lastSnapshotSentAtMs = now;
            }
        }
        hostRelayClient.sendHeartbeat();

        RoomState relayState = hostRelayClient.roomState();
        if (relayState != null) {
            state.updateRoomState(relayState);
        } else if (relayRoomServer != null) {
            RoomState localState = relayRoomServer.snapshotRoomState(config.roomCode());
            if (localState != null) {
                state.updateRoomState(localState);
            }
        }

        int currentViewerCount = relayState == null ? 0 : relayState.getViewerCount();
        if (currentViewerCount > lastKnownViewerCount && relayRoomServer != null
                && relayRoomServer.loadedChunkCount(config.roomCode()) == 0) {
            hostAdapter.requestFullResync();
        }
        lastKnownViewerCount = currentViewerCount;
    }

    public boolean isHosting() {
        if (!hostingActive) {
            return false;
        }
        if (config.hostMode() == RoomConfig.HostMode.LOCAL_RELAY) {
            return relayRoomServer != null && relayRoomServer.isRunning();
        }
        return hostRelayClient != null && hostRelayClient.isConnected();
    }

    public void sendChat(String content) {
        if (isHosting() && hostRelayClient != null) {
            hostRelayClient.sendChat(content);
        }
    }

    public void kickViewer(UUID viewerSessionId) {
        if (isHosting() && hostRelayClient != null && viewerSessionId != null) {
            hostRelayClient.sendAdminCommand(new HostAdminCommand(AdminAction.KICK_VIEWER, viewerSessionId, false, ""));
        }
    }

    public void banViewer(UUID viewerSessionId) {
        if (isHosting() && hostRelayClient != null && viewerSessionId != null) {
            hostRelayClient.sendAdminCommand(new HostAdminCommand(AdminAction.BAN_VIEWER, viewerSessionId, false, ""));
        }
    }

    public void unbanAll() {
        if (isHosting() && hostRelayClient != null) {
            hostRelayClient.sendAdminCommand(new HostAdminCommand(AdminAction.UNBAN_ALL, ZERO_UUID, false, ""));
            state.info(ClientI18n.tr("info.minecraftlive.unbanned_all"));
        }
    }

    public void setSpectatorChatEnabled(boolean enabled) {
        if (isHosting() && hostRelayClient != null) {
            hostRelayClient.sendAdminCommand(new HostAdminCommand(AdminAction.SET_CHAT_ENABLED, ZERO_UUID, enabled, ""));
        }
    }

    public int loadedChunkCount() {
        if (relayRoomServer != null) {
            return relayRoomServer.loadedChunkCount(config.roomCode());
        }
        McHostWorldAdapter hostAdapter = state.hostAdapter();
        return hostAdapter == null ? 0 : hostAdapter.syncedChunkCount();
    }

    public boolean needsThirdPartyWarning(RoomConfig roomConfig) {
        McClientBridge bridge = state.bridge();
        return roomConfig.warnOnThirdPartyServer() && bridge != null && bridge.isOnThirdPartyServer();
    }

    public RoomState roomState() {
        if (hostRelayClient != null && hostRelayClient.roomState() != null) {
            return hostRelayClient.roomState();
        }
        if (relayRoomServer != null) {
            return relayRoomServer.snapshotRoomState(config.roomCode());
        }
        return null;
    }
}

package com.minecraftlive.state;

import com.minecraftlive.client.bridge.McClientBridge;
import com.minecraftlive.client.bridge.McHostWorldAdapter;
import com.minecraftlive.client.bridge.McViewerWorldAdapter;
import com.minecraftlive.config.RoomConfig;
import com.minecraftlive.config.RoomConfigStore;
import com.minecraftlive.host.HostSessionManager;
import com.minecraftlive.protocol.CameraMode;
import com.minecraftlive.protocol.ChatMessage;
import com.minecraftlive.protocol.HostSnapshot;
import com.minecraftlive.protocol.ProtocolModelsKt;
import com.minecraftlive.protocol.RoomState;
import com.minecraftlive.protocol.RoomStatus;
import com.minecraftlive.replay.ReplayWriter;
import com.minecraftlive.util.ClientI18n;
import com.minecraftlive.viewer.ReplaySessionManager;
import com.minecraftlive.viewer.ViewerSessionManager;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

public final class MinecraftLiveClientState {
    private static final MinecraftLiveClientState INSTANCE = new MinecraftLiveClientState();
    private static final long IDLE_HUD_DISPLAY_MS = 8000L;
    private static final long RECENT_CHAT_HUD_MS = 10000L;
    private static final int MAX_CHAT_HISTORY = 50;
    private static final UUID ZERO_UUID = new UUID(0L, 0L);
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneId.systemDefault());

    private final RoomConfigStore configStore = new RoomConfigStore(Paths.get("config"));
    private RoomConfig roomConfig = RoomConfig.defaults();

    private final HostSessionManager hostSessionManager = new HostSessionManager(this);
    private final ViewerSessionManager viewerSessionManager = new ViewerSessionManager(this);
    private final ReplaySessionManager replaySessionManager = new ReplaySessionManager(this);

    private final Object chatLock = new Object();
    private final Deque<ChatEntry> chatHistory = new ArrayDeque<>(MAX_CHAT_HISTORY);

    private final Object recorderLock = new Object();
    private ReplayWriter activeRecorder;

    private volatile McClientBridge bridge;
    private volatile McHostWorldAdapter hostAdapter;
    private volatile McViewerWorldAdapter viewerAdapter;

    private volatile RoomState roomState = emptyRoomState();
    private volatile String statusLine = "Idle";
    private volatile String lastError = null;
    private volatile long lastMessageTimestampMs = 0L;
    private volatile boolean hudVisible = true;
    private volatile String lastJoinHost = "127.0.0.1";
    private volatile int lastJoinPort = 25580;
    private volatile String lastJoinRoomCode = ProtocolModelsKt.DEFAULT_ROOM_CODE;
    private volatile String lastJoinPasscode = "";

    private MinecraftLiveClientState() {
    }

    public static MinecraftLiveClientState getInstance() {
        return INSTANCE;
    }

    private static RoomState emptyRoomState() {
        return new RoomState(
                ZERO_UUID,
                ProtocolModelsKt.DEFAULT_ROOM_CODE,
                ZERO_UUID,
                "",
                "",
                0,
                0,
                0,
                0L,
                RoomStatus.CLOSED,
                true,
                Collections.emptyList(),
                ""
        );
    }

    public void initialize(
            McClientBridge bridge,
            McHostWorldAdapter hostAdapter,
            McViewerWorldAdapter viewerAdapter
    ) {
        this.bridge = bridge;
        this.hostAdapter = hostAdapter;
        this.viewerAdapter = viewerAdapter;
        if (bridge != null && bridge.configDirectory() != null) {
            configStore.setConfigDir(bridge.configDirectory());
        }
        roomConfig = configStore.load();
        lastJoinPort = roomConfig.port();
        lastJoinRoomCode = roomConfig.roomCode();
        statusLine = ClientI18n.tr("info.minecraftlive.idle");
        roomState = emptyRoomState();
    }

    public McClientBridge bridge() {
        return bridge;
    }

    public McHostWorldAdapter hostAdapter() {
        return hostAdapter;
    }

    public McViewerWorldAdapter viewerAdapter() {
        return viewerAdapter;
    }

    public RoomConfig roomConfig() {
        return roomConfig;
    }

    public void updateRoomConfig(RoomConfig config) {
        roomConfig = config.sanitized();
        configStore.save(roomConfig);
    }

    public String lastJoinHost() {
        return lastJoinHost;
    }

    public int lastJoinPort() {
        return lastJoinPort;
    }

    public String lastJoinRoomCode() {
        return lastJoinRoomCode;
    }

    public String lastJoinPasscode() {
        return lastJoinPasscode;
    }

    public void updateLastJoinTarget(String host, int port, String roomCode, String passcode) {
        if (host != null && !host.trim().isEmpty()) {
            this.lastJoinHost = host.trim();
        }
        if (port >= 1024 && port <= 65535) {
            this.lastJoinPort = port;
        }
        this.lastJoinRoomCode = (roomCode == null || roomCode.trim().isEmpty())
                ? ProtocolModelsKt.DEFAULT_ROOM_CODE
                : roomCode.trim();
        this.lastJoinPasscode = passcode == null ? "" : passcode.trim();
    }

    public boolean isHudVisible() {
        return hudVisible;
    }

    public void setHudVisible(boolean hudVisible) {
        this.hudVisible = hudVisible;
    }

    public boolean toggleHudVisible() {
        this.hudVisible = !this.hudVisible;
        return this.hudVisible;
    }

    public boolean shouldRenderHud() {
        if (!hudVisible) {
            return false;
        }
        if (hostSessionManager.isHosting() || viewerSessionManager.isConnected() || replaySessionManager.isPlaying() || isRecording()) {
            return true;
        }
        return (System.currentTimeMillis() - lastMessageTimestampMs) <= IDLE_HUD_DISPLAY_MS;
    }

    public HostSessionManager hostSessionManager() {
        return hostSessionManager;
    }

    public ViewerSessionManager viewerSessionManager() {
        return viewerSessionManager;
    }

    public ReplaySessionManager replaySessionManager() {
        return replaySessionManager;
    }

    public void tick() {
        hostSessionManager.tick();
        viewerSessionManager.tick();
        replaySessionManager.tick();
    }

    public void updateRoomState(RoomState state) {
        roomState = state == null ? emptyRoomState() : state;
    }

    public void resetRoomState() {
        roomState = emptyRoomState();
    }

    public RoomState roomState() {
        return roomState;
    }

    public void addChatMessage(ChatMessage msg) {
        if (msg == null || msg.getContent().trim().isEmpty()) {
            return;
        }
        ChatEntry entry = new ChatEntry(
                msg.getSenderId(),
                msg.getSenderName(),
                msg.getSenderRole(),
                msg.getContent(),
                msg.getTimestampMs()
        );
        synchronized (chatLock) {
            while (chatHistory.size() >= MAX_CHAT_HISTORY) {
                chatHistory.removeFirst();
            }
            chatHistory.addLast(entry);
        }
        recordChatIfActive(msg);

        McClientBridge currentBridge = bridge;
        if (currentBridge != null) {
            currentBridge.showLocalChat(entry);
        }
    }

    public List<ChatEntry> recentChat(int limit) {
        synchronized (chatLock) {
            int size = chatHistory.size();
            if (size == 0 || limit <= 0) {
                return Collections.emptyList();
            }
            List<ChatEntry> all = new ArrayList<>(chatHistory);
            if (all.size() <= limit) {
                return all;
            }
            return new ArrayList<>(all.subList(all.size() - limit, all.size()));
        }
    }

    public void clearChatHistory() {
        synchronized (chatLock) {
            chatHistory.clear();
        }
    }

    public Path replayDirectory() {
        McClientBridge currentBridge = bridge;
        Path base = (currentBridge != null && currentBridge.gameDirectory() != null)
                ? currentBridge.gameDirectory()
                : Paths.get(".");
        return base.resolve("minecraftlive").resolve("replays");
    }

    public boolean startRecording() {
        if (!hostSessionManager.isHosting() && !viewerSessionManager.isConnected()) {
            error(ClientI18n.tr("info.minecraftlive.record_requires_session"));
            return false;
        }
        synchronized (recorderLock) {
            if (activeRecorder != null && !activeRecorder.isClosed()) {
                return false;
            }
            McClientBridge currentBridge = bridge;
            String hostName = hostSessionManager.isHosting()
                    ? (currentBridge != null ? currentBridge.playerName() : "Host")
                    : (roomState.getHostDisplayName().trim().isEmpty() ? "Host" : roomState.getHostDisplayName());
            String dim = currentBridge != null ? currentBridge.currentDimensionKey() : "minecraft:overworld";
            if (dim == null || dim.trim().isEmpty()) {
                dim = "minecraft:overworld";
            }
            String mcVer = currentBridge != null ? currentBridge.mcVersion() : ProtocolModelsKt.SUPPORTED_MC_VERSION;
            if (mcVer == null || mcVer.trim().isEmpty()) {
                mcVer = ProtocolModelsKt.SUPPORTED_MC_VERSION;
            }
            String fileName = "live-" + FILE_TS.format(Instant.now()) + ".mclive";
            Path out = replayDirectory().resolve(fileName);
            try {
                activeRecorder = new ReplayWriter(
                        out,
                        hostName,
                        dim,
                        ReplayWriter.DEFAULT_KEYFRAME_INTERVAL_MS,
                        mcVer
                );
                info(ClientI18n.tr("info.minecraftlive.recording_started", fileName));
                return true;
            } catch (Exception e) {
                error(ClientI18n.tr("info.minecraftlive.recording_failed", e.getMessage()));
                return false;
            }
        }
    }

    public void stopRecording() {
        Path savedPath;
        int frames;
        synchronized (recorderLock) {
            if (activeRecorder == null) {
                return;
            }
            savedPath = activeRecorder.getOutputPath();
            frames = activeRecorder.getFrameCount();
            activeRecorder.close();
            activeRecorder = null;
        }
        if (savedPath != null) {
            info(ClientI18n.tr("info.minecraftlive.recording_stopped", savedPath.getFileName().toString(), frames));
        }
    }

    public boolean toggleRecording() {
        if (isRecording()) {
            stopRecording();
            return false;
        }
        return startRecording();
    }

    public boolean isRecording() {
        synchronized (recorderLock) {
            return activeRecorder != null && !activeRecorder.isClosed();
        }
    }

    public long recordingElapsedMs() {
        synchronized (recorderLock) {
            return activeRecorder == null ? 0L : activeRecorder.elapsedMs();
        }
    }

    public int recordingFrameCount() {
        synchronized (recorderLock) {
            return activeRecorder == null ? 0 : activeRecorder.getFrameCount();
        }
    }

    public void recordSnapshotIfActive(HostSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        synchronized (recorderLock) {
            if (activeRecorder != null && !activeRecorder.isClosed()) {
                activeRecorder.recordSnapshot(snapshot);
            }
        }
    }

    public void recordChatIfActive(ChatMessage chat) {
        if (chat == null) {
            return;
        }
        synchronized (recorderLock) {
            if (activeRecorder != null && !activeRecorder.isClosed()) {
                activeRecorder.recordChat(chat);
            }
        }
    }

    public void info(String message) {
        statusLine = message;
        lastError = null;
        lastMessageTimestampMs = System.currentTimeMillis();
    }

    public void error(String message) {
        statusLine = message;
        lastError = message;
        lastMessageTimestampMs = System.currentTimeMillis();
    }

    public String statusLine() {
        return statusLine;
    }

    public String lastError() {
        return lastError;
    }

    public int syncedChunkCount() {
        if (hostSessionManager.isHosting()) {
            return hostSessionManager.loadedChunkCount();
        }
        if (viewerSessionManager.isConnected()) {
            return viewerSessionManager.loadedChunkCount();
        }
        if (replaySessionManager.isPlaying()) {
            return replaySessionManager.loadedChunkCount();
        }
        return 0;
    }

    public List<HudLine> hudLines() {
        List<HudLine> lines = new ArrayList<>();
        if (replaySessionManager.isPlaying()) {
            String playState = replaySessionManager.isPaused()
                    ? ClientI18n.tr("hud.minecraftlive.replay.paused")
                    : ClientI18n.tr("hud.minecraftlive.replay.playing");
            lines.add(new HudLine(ClientI18n.tr("hud.minecraftlive.replay_title", playState), HudLineKind.TITLE));
            lines.add(new HudLine(
                    ClientI18n.tr(
                            "hud.minecraftlive.replay_time",
                            ClientI18n.formatDuration(replaySessionManager.positionMs()),
                            ClientI18n.formatDuration(replaySessionManager.durationMs()),
                            replaySessionManager.speedLabel()
                    ),
                    HudLineKind.ACCENT
            ));
            String modeLabel = replaySessionManager.cameraMode() == CameraMode.FOLLOW_HOST
                    ? ClientI18n.tr("text.minecraftlive.camera_follow")
                    : ClientI18n.tr("text.minecraftlive.camera_free");
            lines.add(new HudLine(ClientI18n.tr("hud.minecraftlive.camera_mode", modeLabel), HudLineKind.NORMAL));
        } else {
            RoomState current = roomState;
            lines.add(new HudLine(
                    ClientI18n.tr("hud.minecraftlive.title", localizeStatus(current.getStatus())),
                    HudLineKind.TITLE
            ));
            int maxCap = current.getMaxViewers() > 0 ? current.getMaxViewers() : roomConfig.maxViewers();
            lines.add(new HudLine(
                    ClientI18n.tr("hud.minecraftlive.viewers", current.getViewerCount(), maxCap, syncedChunkCount()),
                    HudLineKind.NORMAL
            ));
            lines.add(new HudLine(
                    ClientI18n.tr(
                            "hud.minecraftlive.net",
                            current.getBytesPerSec() / 1024,
                            current.getAvgLatencyMs(),
                            roomConfig.tickRate()
                    ),
                    HudLineKind.NORMAL
            ));
            if (viewerSessionManager.isConnected()) {
                String modeLabel = viewerSessionManager.cameraMode() == CameraMode.FOLLOW_HOST
                        ? ClientI18n.tr("text.minecraftlive.camera_follow")
                        : ClientI18n.tr("text.minecraftlive.camera_free");
                lines.add(new HudLine(ClientI18n.tr("hud.minecraftlive.camera_mode", modeLabel), HudLineKind.ACCENT));
            }
        }

        if (isRecording()) {
            lines.add(new HudLine(
                    ClientI18n.tr(
                            "hud.minecraftlive.recording",
                            ClientI18n.formatDuration(recordingElapsedMs()),
                            recordingFrameCount()
                    ),
                    HudLineKind.RECORDING
            ));
        }

        lines.add(new HudLine(ClientI18n.tr("hud.minecraftlive.status", statusLine), HudLineKind.NORMAL));

        List<ChatEntry> latestChat = recentChat(1);
        if (!latestChat.isEmpty()) {
            ChatEntry c = latestChat.get(0);
            if ((System.currentTimeMillis() - c.timestampMs()) <= RECENT_CHAT_HUD_MS) {
                lines.add(new HudLine(c.senderName() + ": " + c.content(), HudLineKind.CHAT));
            }
        }

        if (lastError != null) {
            lines.add(new HudLine(ClientI18n.tr("hud.minecraftlive.error", lastError), HudLineKind.ERROR));
        }
        return lines;
    }

    public enum HudLineKind {
        TITLE,
        NORMAL,
        ACCENT,
        RECORDING,
        CHAT,
        ERROR
    }

    public static final class HudLine {
        private final String text;
        private final HudLineKind kind;

        public HudLine(String text, HudLineKind kind) {
            this.text = text;
            this.kind = kind;
        }

        public String text() { return text; }
        public HudLineKind kind() { return kind; }
    }

    private String localizeStatus(RoomStatus status) {
        switch (status) {
            case OPEN:
                return ClientI18n.tr("hud.minecraftlive.status.open");
            case CLOSING:
                return ClientI18n.tr("hud.minecraftlive.status.closing");
            case CLOSED:
            default:
                return ClientI18n.tr("hud.minecraftlive.status.closed");
        }
    }
}

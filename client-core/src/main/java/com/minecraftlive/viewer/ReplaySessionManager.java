package com.minecraftlive.viewer;

import com.minecraftlive.client.bridge.McClientBridge;
import com.minecraftlive.client.bridge.McViewerWorldAdapter;
import com.minecraftlive.protocol.CameraMode;
import com.minecraftlive.protocol.CameraState;
import com.minecraftlive.protocol.ChatMessage;
import com.minecraftlive.protocol.HostSnapshot;
import com.minecraftlive.protocol.McVersionCompat;
import com.minecraftlive.protocol.ProtocolModelsKt;
import com.minecraftlive.replay.ReplayEntry;
import com.minecraftlive.replay.ReplayReader;
import com.minecraftlive.replay.ReplaySummary;
import com.minecraftlive.replay.ReplayTimeline;
import com.minecraftlive.state.MinecraftLiveClientState;
import com.minecraftlive.util.ClientI18n;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public final class ReplaySessionManager {
    private static final float[] SPEED_PRESETS = {0.25F, 0.5F, 1.0F, 2.0F, 4.0F};
    private static final long SERVER_FOLLOW_SYNC_INTERVAL_MS = 250L;

    private final MinecraftLiveClientState state;

    private ReplayTimeline timeline;
    private HostSnapshot latestSnapshot;
    private CameraMode cameraMode = CameraMode.FREE_SPECTATOR;

    private boolean playing = false;
    private boolean paused = false;
    private int speedIndex = 2; // 1.0x
    private long playbackPositionMs = 0L;
    private int cursorIndex = 0;
    private long lastTickWallMs = 0L;
    private boolean initialCameraAligned = false;
    private String lastHostDimension = "";
    private long lastServerFollowSyncMs = 0L;
    private long lastBootstrapInfoMs = 0L;

    public ReplaySessionManager(MinecraftLiveClientState state) {
        this.state = state;
    }

    public List<ReplaySummary> listReplays() {
        Path dir = state.replayDirectory();
        if (Files.notExists(dir)) {
            return Collections.emptyList();
        }
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".mclive"))
                    .forEach(files::add);
        } catch (IOException e) {
            return Collections.emptyList();
        }
        files.sort(Comparator.comparingLong((Path p) -> {
            try {
                return Files.getLastModifiedTime(p).toMillis();
            } catch (IOException e) {
                return 0L;
            }
        }).reversed());

        List<ReplaySummary> summaries = new ArrayList<>(files.size());
        for (Path p : files) {
            try {
                summaries.add(ReplayReader.inspectSummary(p));
            } catch (IOException ignored) {
            }
        }
        return summaries;
    }

    public boolean deleteReplay(Path file) {
        if (file == null) return false;
        if (timeline != null && timeline.getFile().equals(file)) {
            stop();
        }
        try {
            return Files.deleteIfExists(file);
        } catch (IOException e) {
            return false;
        }
    }

    public boolean startReplay(Path file) {
        if (file == null || Files.notExists(file)) {
            return false;
        }
        if (state.hostSessionManager().isHosting()) {
            state.hostSessionManager().stopHosting();
        }
        if (state.viewerSessionManager().isConnected()) {
            state.viewerSessionManager().disconnect();
        }
        stop();

        McClientBridge bridge = state.bridge();
        McViewerWorldAdapter viewerAdapter = state.viewerAdapter();
        if (bridge == null || viewerAdapter == null) {
            return false;
        }

        try {
            ReplayTimeline loaded = ReplayReader.loadTimeline(file);
            String currentMc = bridge.mcVersion();
            if (currentMc == null || currentMc.trim().isEmpty()) {
                currentMc = ProtocolModelsKt.SUPPORTED_MC_VERSION;
            }
            String replayMc = loaded.getHeader().getMcVersion();
            if (!McVersionCompat.areCompatible(replayMc, currentMc)) {
                state.error(ClientI18n.tr("info.minecraftlive.replay_version_mismatch", replayMc, currentMc));
                return false;
            }

            timeline = loaded;
            state.clearChatHistory();
            playing = true;
            paused = false;
            speedIndex = 2;
            playbackPositionMs = 0L;
            cursorIndex = 0;
            lastTickWallMs = System.currentTimeMillis();
            initialCameraAligned = false;
            lastHostDimension = "";
            latestSnapshot = null;

            if (!bridge.isInWorld()) {
                viewerAdapter.ensureWorldLoaded();
                state.info(ClientI18n.tr("info.minecraftlive.viewer_preparing_world"));
            } else {
                state.info(ClientI18n.tr("info.minecraftlive.replay_started", file.getFileName().toString()));
            }
            return true;
        } catch (Exception e) {
            stop();
            state.error(ClientI18n.tr("info.minecraftlive.replay_failed", e.getMessage()));
            return false;
        }
    }

    public void stop() {
        playing = false;
        paused = false;
        timeline = null;
        latestSnapshot = null;
        cursorIndex = 0;
        playbackPositionMs = 0L;
        initialCameraAligned = false;
        lastHostDimension = "";
        McViewerWorldAdapter viewerAdapter = state.viewerAdapter();
        if (viewerAdapter != null) {
            viewerAdapter.clearMirroredWorld();
            viewerAdapter.releaseTemporaryWorld();
        }
    }

    public boolean isPlaying() {
        return playing && timeline != null;
    }

    public boolean isPaused() {
        return paused;
    }

    public void togglePause() {
        if (!isPlaying()) return;
        paused = !paused;
        lastTickWallMs = System.currentTimeMillis();
        state.info(paused
                ? ClientI18n.tr("info.minecraftlive.replay_paused")
                : ClientI18n.tr("info.minecraftlive.replay_resumed"));
    }

    public float playbackSpeed() {
        return SPEED_PRESETS[speedIndex];
    }

    public String speedLabel() {
        return String.format(Locale.ROOT, "%.2fx", playbackSpeed()).replace(".00x", ".0x");
    }

    public float cycleSpeed() {
        speedIndex = (speedIndex + 1) % SPEED_PRESETS.length;
        return playbackSpeed();
    }

    public long positionMs() {
        return playbackPositionMs;
    }

    public long durationMs() {
        return timeline == null ? 0L : timeline.getDurationMs();
    }

    public int loadedChunkCount() {
        return latestSnapshot == null ? 0 : latestSnapshot.getLoadedChunkSet().length;
    }

    public CameraMode cameraMode() {
        return cameraMode;
    }

    public void setCameraMode(CameraMode mode) {
        if (mode == null) return;
        this.cameraMode = mode;
        McViewerWorldAdapter viewerAdapter = state.viewerAdapter();
        if (viewerAdapter != null) {
            viewerAdapter.setHideHostPlayer(mode == CameraMode.FOLLOW_HOST);
            if (isPlaying() && mode == CameraMode.FOLLOW_HOST && latestSnapshot != null) {
                viewerAdapter.applyCameraPose(latestSnapshot.getPlayerCamera(), true, true);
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
        if (!isPlaying() || latestSnapshot == null || viewerAdapter == null || viewerAdapter.currentPlayerPos() == null) {
            return false;
        }
        viewerAdapter.applyCameraPose(latestSnapshot.getPlayerCamera(), true, true);
        state.info(ClientI18n.tr("info.minecraftlive.teleported_to_host"));
        return true;
    }

    public void seekRelative(long deltaMs) {
        seekTo(playbackPositionMs + deltaMs);
    }

    public void seekTo(long targetMs) {
        if (!isPlaying()) return;
        McViewerWorldAdapter viewerAdapter = state.viewerAdapter();
        if (viewerAdapter == null) return;

        long clamped = Math.max(0L, Math.min(timeline.getDurationMs(), targetMs));
        ReplayTimeline.SeekResult seek = timeline.seekPlan(clamped);

        playbackPositionMs = clamped;
        cursorIndex = seek.getNextCursorIndex();
        lastTickWallMs = System.currentTimeMillis();
        initialCameraAligned = false;

        viewerAdapter.requestSeekReset();
        state.clearChatHistory();
        for (ChatMessage chat : seek.getRecentChats()) {
            state.addChatMessage(chat);
        }

        HostSnapshot reconstructed = seek.getReconstructedSnapshot();
        if (reconstructed != null) {
            latestSnapshot = reconstructed;
            viewerAdapter.queueSnapshot(reconstructed);
            if (viewerAdapter.isWorldReady()) {
                viewerAdapter.tickMirror();
                viewerAdapter.applyClientEffects(
                        reconstructed,
                        cameraMode == CameraMode.FOLLOW_HOST,
                        state.roomConfig()
                );
                applyHostCamera(viewerAdapter, reconstructed);
            }
        }
    }

    public void tick() {
        McClientBridge bridge = state.bridge();
        McViewerWorldAdapter viewerAdapter = state.viewerAdapter();
        if (viewerAdapter == null) {
            return;
        }
        viewerAdapter.tickCleanup();
        if (!isPlaying()) {
            return;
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
            lastTickWallMs = System.currentTimeMillis();
            return;
        }

        viewerAdapter.forceSpectator();

        long now = System.currentTimeMillis();
        long dt = Math.max(0L, Math.min(250L, now - lastTickWallMs));
        lastTickWallMs = now;

        if (!paused) {
            playbackPositionMs = Math.min(timeline.getDurationMs(), playbackPositionMs + Math.round(dt * playbackSpeed()));
            ReplayTimeline.AdvanceResult advance = timeline.advance(cursorIndex, playbackPositionMs);
            cursorIndex = advance.getNextCursorIndex();

            HostSnapshot lastInTick = null;
            for (ReplayEntry entry : advance.getEntries()) {
                if (entry.getSnapshot() != null) {
                    HostSnapshot snap = entry.getSnapshot();
                    viewerAdapter.queueSnapshot(snap);
                    latestSnapshot = snap;
                    lastInTick = snap;
                }
                if (entry.getChat() != null) {
                    state.addChatMessage(entry.getChat());
                }
            }

            if (lastInTick != null) {
                viewerAdapter.applyClientEffects(
                        lastInTick,
                        cameraMode == CameraMode.FOLLOW_HOST,
                        state.roomConfig()
                );
            }

            if (playbackPositionMs >= timeline.getDurationMs() && cursorIndex >= timeline.getEntries().size()) {
                paused = true;
                state.info(ClientI18n.tr("info.minecraftlive.replay_finished"));
            }
        }

        viewerAdapter.tickMirror();
        if (latestSnapshot != null) {
            applyHostCamera(viewerAdapter, latestSnapshot);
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

        if (!initialCameraAligned) {
            viewerAdapter.applyCameraPose(camera, true, true);
            initialCameraAligned = true;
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

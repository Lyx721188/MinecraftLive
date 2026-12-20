package com.minecraftlive.ui;

import com.minecraftlive.config.RoomConfig;
import com.minecraftlive.protocol.CameraMode;
import com.minecraftlive.protocol.ChatSenderRole;
import com.minecraftlive.protocol.RoomState;
import com.minecraftlive.protocol.ViewerInfo;
import com.minecraftlive.replay.ReplaySummary;
import com.minecraftlive.state.ChatEntry;
import com.minecraftlive.state.MinecraftLiveClientState;
import com.minecraftlive.util.ClientI18n;
import com.minecraftlive.viewer.ReplaySessionManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.List;

public final class MinecraftLiveControlScreen extends Screen {
    private static final int PANEL_WIDTH = 340;
    private static final int VIEWERS_PER_PAGE = 2;
    private static final int REPLAYS_PER_PAGE = 4;

    private enum Tab {
        HOST,
        SPECTATE,
        REPLAY
    }

    private final Screen parent;
    private final MinecraftLiveClientState state = MinecraftLiveClientState.getInstance();

    private Tab activeTab;
    private boolean hostSubChat = false;
    private int viewerPage = 0;
    private int replayPage = 0;
    private List<ReplaySummary> cachedReplays = List.of();
    private String lastViewerRosterSignature = "";

    // Host inputs & controls
    private EditBox hostAddressBox;
    private EditBox hostPortBox;
    private EditBox hostRoomCodeBox;
    private EditBox hostPasscodeBox;
    private EditBox hostTokenBox;
    private EditBox hostMaxViewersBox;
    private EditBox hostTickRateBox;
    private EditBox hostChatBox;
    private Button hostModeButton;
    private Button warnToggleButton;
    private Button chatToggleButton;
    private Button biomesToggleButton;
    private Button beToggleButton;
    private Button soundsToggleButton;
    private Button particlesToggleButton;
    private Button startHostButton;
    private Button stopHostButton;
    private Button hostRecordButton;
    private Button hostSubViewToggle;
    private Button hostSendChatButton;
    private Button unbanAllButton;

    // Spectate inputs & controls
    private EditBox joinIpBox;
    private EditBox joinPortBox;
    private EditBox joinRoomCodeBox;
    private EditBox joinPasscodeBox;
    private EditBox spectateChatBox;
    private Button joinButton;
    private Button leaveButton;
    private Button spectateRecordButton;
    private Button spectateCameraButton;
    private Button spectateTpButton;
    private Button spectateSendChatButton;

    // Replay controls
    private Button replayPlayPauseButton;
    private Button replaySpeedButton;
    private Button replayBackButton;
    private Button replayForwardButton;
    private Button replayRestartButton;
    private Button replayStopButton;
    private Button replayCameraButton;
    private Button replayTpButton;
    private int replayBarX;
    private int replayBarY;
    private int replayBarW;

    // Local editing state
    private RoomConfig.HostMode draftHostMode;
    private boolean draftWarnThirdParty;
    private boolean draftChatEnabled;
    private boolean draftSyncBiomes;
    private boolean draftSyncBlockEntities;
    private boolean draftSyncSounds;
    private boolean draftSyncParticles;

    private Button hudToggleButton;

    public MinecraftLiveControlScreen(Screen parent) {
        super(Component.translatable("text.minecraftlive.title"));
        this.parent = parent;
        if (state.replaySessionManager().isPlaying()) {
            this.activeTab = Tab.REPLAY;
        } else if (state.viewerSessionManager().isConnected()) {
            this.activeTab = Tab.SPECTATE;
        } else {
            this.activeTab = Tab.HOST;
        }
    }

    @Override
    protected void init() {
        clearWidgets();
        RoomConfig config = state.roomConfig();
        loadDraftFromConfig(config);

        int centerX = this.width / 2;
        int left = centerX - (PANEL_WIDTH / 2);
        int top = panelTop();

        hudToggleButton = Button.builder(hudToggleComponent(), button -> {
            state.toggleHudVisible();
            button.setMessage(hudToggleComponent());
        }).bounds(left + PANEL_WIDTH - 68, top - 16, 68, 15).build();
        addRenderableWidget(hudToggleButton);

        int tabW = 110;
        addTabButton(Tab.HOST, Component.translatable("text.minecraftlive.tab.host"), left, top + 2, tabW);
        addTabButton(Tab.SPECTATE, Component.translatable("text.minecraftlive.tab.spectate"), left + 115, top + 2, tabW);
        addTabButton(Tab.REPLAY, Component.translatable("text.minecraftlive.tab.replay"), left + 230, top + 2, tabW);

        switch (activeTab) {
            case HOST -> initHostTab(left, top, config);
            case SPECTATE -> initSpectateTab(left, top);
            case REPLAY -> initReplayTab(left, top);
        }

        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, button -> this.onClose())
                .bounds(left, top + 216, PANEL_WIDTH, 20)
                .build());

        refreshDynamicStates();
    }

    private void addTabButton(Tab tab, Component label, int x, int y, int width) {
        Button btn = Button.builder(label, b -> switchTab(tab)).bounds(x, y, width, 18).build();
        btn.active = activeTab != tab;
        addRenderableWidget(btn);
    }

    private void switchTab(Tab nextTab) {
        persistCurrentInputs();
        activeTab = nextTab;
        if (nextTab == Tab.REPLAY) {
            cachedReplays = state.replaySessionManager().listReplays();
        }
        init();
    }

    private void loadDraftFromConfig(RoomConfig config) {
        draftHostMode = config.hostMode();
        draftWarnThirdParty = config.warnOnThirdPartyServer();
        draftChatEnabled = config.spectatorChatEnabled();
        draftSyncBiomes = config.syncBiomes();
        draftSyncBlockEntities = config.syncBlockEntities();
        draftSyncSounds = config.syncSounds();
        draftSyncParticles = config.syncParticles();
    }

    private void initHostTab(int left, int top, RoomConfig config) {
        hostModeButton = Button.builder(hostModeComponent(), b -> {
            persistHostInputs();
            draftHostMode = draftHostMode == RoomConfig.HostMode.LOCAL_RELAY
                    ? RoomConfig.HostMode.CLOUD_RELAY
                    : RoomConfig.HostMode.LOCAL_RELAY;
            state.updateRoomConfig(parseHostConfig());
            init();
        }).bounds(left, top + 30, 110, 18).build();
        addRenderableWidget(hostModeButton);

        hostAddressBox = new EditBox(this.font, left + 114, top + 30, 166, 18, Component.translatable("text.minecraftlive.address"));
        hostAddressBox.setMaxLength(96);
        hostAddressBox.setValue(draftHostMode == RoomConfig.HostMode.LOCAL_RELAY ? config.bindAddress() : config.remoteRelayHost());
        addRenderableWidget(hostAddressBox);

        hostPortBox = new EditBox(this.font, left + 284, top + 30, 56, 18, Component.translatable("text.minecraftlive.port"));
        hostPortBox.setMaxLength(6);
        hostPortBox.setValue(Integer.toString(draftHostMode == RoomConfig.HostMode.LOCAL_RELAY ? config.port() : config.remoteRelayPort()));
        addRenderableWidget(hostPortBox);

        hostRoomCodeBox = new EditBox(this.font, left, top + 59, 108, 18, Component.translatable("text.minecraftlive.room_code"));
        hostRoomCodeBox.setMaxLength(32);
        hostRoomCodeBox.setValue(config.roomCode());
        addRenderableWidget(hostRoomCodeBox);

        hostPasscodeBox = new EditBox(this.font, left + 112, top + 59, 108, 18, Component.translatable("text.minecraftlive.passcode"));
        hostPasscodeBox.setMaxLength(32);
        hostPasscodeBox.setValue(config.passcode());
        addRenderableWidget(hostPasscodeBox);

        hostTokenBox = new EditBox(this.font, left + 224, top + 59, 116, 18, Component.translatable("text.minecraftlive.host_token"));
        hostTokenBox.setMaxLength(64);
        hostTokenBox.setValue(config.hostToken());
        hostTokenBox.active = draftHostMode == RoomConfig.HostMode.CLOUD_RELAY;
        addRenderableWidget(hostTokenBox);

        hostMaxViewersBox = new EditBox(this.font, left, top + 88, 60, 18, Component.translatable("text.minecraftlive.max_viewers"));
        hostMaxViewersBox.setMaxLength(3);
        hostMaxViewersBox.setValue(Integer.toString(config.maxViewers()));
        addRenderableWidget(hostMaxViewersBox);

        hostTickRateBox = new EditBox(this.font, left + 64, top + 88, 60, 18, Component.translatable("text.minecraftlive.tick_rate"));
        hostTickRateBox.setMaxLength(3);
        hostTickRateBox.setValue(Integer.toString(config.tickRate()));
        addRenderableWidget(hostTickRateBox);

        warnToggleButton = Button.builder(warnToggleComponent(), b -> {
            draftWarnThirdParty = !draftWarnThirdParty;
            b.setMessage(warnToggleComponent());
            state.updateRoomConfig(parseHostConfig());
        }).bounds(left + 128, top + 88, 212, 18).build();
        addRenderableWidget(warnToggleButton);

        chatToggleButton = Button.builder(boolToggleComponent("text.minecraftlive.toggle.chat", draftChatEnabled), b -> {
            draftChatEnabled = !draftChatEnabled;
            b.setMessage(boolToggleComponent("text.minecraftlive.toggle.chat", draftChatEnabled));
            state.updateRoomConfig(parseHostConfig());
            if (state.hostSessionManager().isHosting()) {
                state.hostSessionManager().setSpectatorChatEnabled(draftChatEnabled);
            }
        }).bounds(left, top + 110, 72, 18).build();
        addRenderableWidget(chatToggleButton);

        biomesToggleButton = Button.builder(boolToggleComponent("text.minecraftlive.toggle.biomes", draftSyncBiomes), b -> {
            draftSyncBiomes = !draftSyncBiomes;
            b.setMessage(boolToggleComponent("text.minecraftlive.toggle.biomes", draftSyncBiomes));
            state.updateRoomConfig(parseHostConfig());
        }).bounds(left + 75, top + 110, 66, 18).build();
        addRenderableWidget(biomesToggleButton);

        beToggleButton = Button.builder(boolToggleComponent("text.minecraftlive.toggle.be", draftSyncBlockEntities), b -> {
            draftSyncBlockEntities = !draftSyncBlockEntities;
            b.setMessage(boolToggleComponent("text.minecraftlive.toggle.be", draftSyncBlockEntities));
            state.updateRoomConfig(parseHostConfig());
        }).bounds(left + 144, top + 110, 62, 18).build();
        addRenderableWidget(beToggleButton);

        soundsToggleButton = Button.builder(boolToggleComponent("text.minecraftlive.toggle.sounds", draftSyncSounds), b -> {
            draftSyncSounds = !draftSyncSounds;
            b.setMessage(boolToggleComponent("text.minecraftlive.toggle.sounds", draftSyncSounds));
            state.updateRoomConfig(parseHostConfig());
        }).bounds(left + 209, top + 110, 64, 18).build();
        addRenderableWidget(soundsToggleButton);

        particlesToggleButton = Button.builder(boolToggleComponent("text.minecraftlive.toggle.particles", draftSyncParticles), b -> {
            draftSyncParticles = !draftSyncParticles;
            b.setMessage(boolToggleComponent("text.minecraftlive.toggle.particles", draftSyncParticles));
            state.updateRoomConfig(parseHostConfig());
        }).bounds(left + 276, top + 110, 64, 18).build();
        addRenderableWidget(particlesToggleButton);

        startHostButton = Button.builder(Component.translatable("text.minecraftlive.host"), b -> tryStartHosting())
                .bounds(left, top + 132, 110, 18)
                .build();
        addRenderableWidget(startHostButton);

        stopHostButton = Button.builder(Component.translatable("text.minecraftlive.stop_host"), b -> {
            state.hostSessionManager().stopHosting();
            init();
        }).bounds(left + 114, top + 132, 110, 18).build();
        addRenderableWidget(stopHostButton);

        hostRecordButton = Button.builder(recordButtonComponent(), b -> {
            state.toggleRecording();
            b.setMessage(recordButtonComponent());
        }).bounds(left + 228, top + 132, 112, 18).build();
        addRenderableWidget(hostRecordButton);

        hostSubViewToggle = Button.builder(hostSubViewComponent(), b -> {
            hostSubChat = !hostSubChat;
            init();
        }).bounds(left, top + 154, 120, 16).build();
        addRenderableWidget(hostSubViewToggle);

        if (hostSubChat) {
            hostChatBox = new EditBox(this.font, left, top + 174, 272, 18, Component.translatable("text.minecraftlive.chat_placeholder"));
            hostChatBox.setMaxLength(256);
            addRenderableWidget(hostChatBox);

            hostSendChatButton = Button.builder(Component.translatable("text.minecraftlive.send"), b -> sendHostChat())
                    .bounds(left + 276, top + 174, 64, 18)
                    .build();
            addRenderableWidget(hostSendChatButton);
        } else {
            unbanAllButton = Button.builder(Component.translatable("text.minecraftlive.unban_all"), b ->
                    state.hostSessionManager().unbanAll()
            ).bounds(left + 124, top + 154, 92, 16).build();
            addRenderableWidget(unbanAllButton);

            List<ViewerInfo> viewers = state.roomState().getViewers();
            lastViewerRosterSignature = computeRosterSignature(viewers);
            int maxPage = Math.max(0, (viewers.size() - 1) / VIEWERS_PER_PAGE);
            viewerPage = Math.max(0, Math.min(viewerPage, maxPage));

            Button prevBtn = Button.builder(Component.literal("<"), b -> {
                if (viewerPage > 0) {
                    viewerPage--;
                    init();
                }
            }).bounds(left + 286, top + 154, 24, 16).build();
            prevBtn.active = viewerPage > 0;
            addRenderableWidget(prevBtn);

            Button nextBtn = Button.builder(Component.literal(">"), b -> {
                if (viewerPage < maxPage) {
                    viewerPage++;
                    init();
                }
            }).bounds(left + 314, top + 154, 26, 16).build();
            nextBtn.active = viewerPage < maxPage;
            addRenderableWidget(nextBtn);

            int startIdx = viewerPage * VIEWERS_PER_PAGE;
            for (int row = 0; row < VIEWERS_PER_PAGE; row++) {
                int idx = startIdx + row;
                if (idx >= viewers.size()) {
                    break;
                }
                ViewerInfo v = viewers.get(idx);
                int rowY = top + 173 + row * 18;
                addRenderableWidget(Button.builder(Component.translatable("text.minecraftlive.kick"), b ->
                        state.hostSessionManager().kickViewer(v.getSessionId())
                ).bounds(left + 244, rowY, 46, 16).build());
                addRenderableWidget(Button.builder(Component.translatable("text.minecraftlive.ban"), b ->
                        state.hostSessionManager().banViewer(v.getSessionId())
                ).bounds(left + 294, rowY, 46, 16).build());
            }
        }
    }

    private void initSpectateTab(int left, int top) {
        joinIpBox = new EditBox(this.font, left, top + 34, 146, 18, Component.translatable("text.minecraftlive.ip"));
        joinIpBox.setMaxLength(128);
        joinIpBox.setValue(state.lastJoinHost());
        addRenderableWidget(joinIpBox);

        joinPortBox = new EditBox(this.font, left + 150, top + 34, 54, 18, Component.translatable("text.minecraftlive.port"));
        joinPortBox.setMaxLength(6);
        joinPortBox.setValue(Integer.toString(state.lastJoinPort()));
        addRenderableWidget(joinPortBox);

        joinRoomCodeBox = new EditBox(this.font, left + 208, top + 34, 66, 18, Component.translatable("text.minecraftlive.room_code"));
        joinRoomCodeBox.setMaxLength(32);
        joinRoomCodeBox.setValue(state.lastJoinRoomCode());
        addRenderableWidget(joinRoomCodeBox);

        joinPasscodeBox = new EditBox(this.font, left + 278, top + 34, 62, 18, Component.translatable("text.minecraftlive.passcode"));
        joinPasscodeBox.setMaxLength(32);
        joinPasscodeBox.setValue(state.lastJoinPasscode());
        addRenderableWidget(joinPasscodeBox);

        joinButton = Button.builder(Component.translatable("text.minecraftlive.join"), b -> joinRoom())
                .bounds(left, top + 58, 110, 18)
                .build();
        addRenderableWidget(joinButton);

        leaveButton = Button.builder(Component.translatable("text.minecraftlive.leave"), b -> {
            state.viewerSessionManager().disconnect();
            refreshDynamicStates();
        }).bounds(left + 114, top + 58, 110, 18).build();
        addRenderableWidget(leaveButton);

        spectateRecordButton = Button.builder(recordButtonComponent(), b -> {
            state.toggleRecording();
            b.setMessage(recordButtonComponent());
        }).bounds(left + 228, top + 58, 112, 18).build();
        addRenderableWidget(spectateRecordButton);

        spectateCameraButton = Button.builder(cameraModeComponent(), b -> {
            state.viewerSessionManager().toggleCameraMode();
            b.setMessage(cameraModeComponent());
        }).bounds(left, top + 80, 198, 18).build();
        addRenderableWidget(spectateCameraButton);

        spectateTpButton = Button.builder(Component.translatable("text.minecraftlive.teleport_host"), b ->
                state.viewerSessionManager().teleportToHost()
        ).bounds(left + 202, top + 80, 138, 18).build();
        addRenderableWidget(spectateTpButton);

        spectateChatBox = new EditBox(this.font, left, top + 172, 272, 18, Component.translatable("text.minecraftlive.chat_placeholder"));
        spectateChatBox.setMaxLength(256);
        addRenderableWidget(spectateChatBox);

        spectateSendChatButton = Button.builder(Component.translatable("text.minecraftlive.send"), b -> sendSpectatorChat())
                .bounds(left + 276, top + 172, 64, 18)
                .build();
        addRenderableWidget(spectateSendChatButton);
    }

    private void initReplayTab(int left, int top) {
        Minecraft mc = Minecraft.getInstance();
        ReplaySessionManager replay = state.replaySessionManager();
        cachedReplays = replay.listReplays();

        replayPlayPauseButton = Button.builder(replayPlayPauseComponent(), b -> {
            replay.togglePause();
            b.setMessage(replayPlayPauseComponent());
        }).bounds(left, top + 24, 72, 18).build();
        addRenderableWidget(replayPlayPauseButton);

        replaySpeedButton = Button.builder(Component.literal(replay.speedLabel()), b -> {
            replay.cycleSpeed();
            b.setMessage(Component.literal(replay.speedLabel()));
        }).bounds(left + 75, top + 24, 52, 18).build();
        addRenderableWidget(replaySpeedButton);

        replayBackButton = Button.builder(Component.literal("-10s"), b ->
                replay.seekRelative(-10_000L)
        ).bounds(left + 130, top + 24, 44, 18).build();
        addRenderableWidget(replayBackButton);

        replayForwardButton = Button.builder(Component.literal("+10s"), b ->
                replay.seekRelative(10_000L)
        ).bounds(left + 177, top + 24, 44, 18).build();
        addRenderableWidget(replayForwardButton);

        replayRestartButton = Button.builder(Component.translatable("text.minecraftlive.replay.restart"), b ->
                replay.seekTo(0L)
        ).bounds(left + 224, top + 24, 56, 18).build();
        addRenderableWidget(replayRestartButton);

        replayStopButton = Button.builder(Component.translatable("text.minecraftlive.replay.stop"), b -> {
            replay.stop();
            refreshDynamicStates();
        }).bounds(left + 283, top + 24, 57, 18).build();
        addRenderableWidget(replayStopButton);

        replayCameraButton = Button.builder(replayCameraModeComponent(), b -> {
            replay.toggleCameraMode();
            b.setMessage(replayCameraModeComponent());
        }).bounds(left, top + 46, 198, 18).build();
        addRenderableWidget(replayCameraButton);

        replayTpButton = Button.builder(Component.translatable("text.minecraftlive.teleport_host"), b ->
                replay.teleportToHost()
        ).bounds(left + 202, top + 46, 138, 18).build();
        addRenderableWidget(replayTpButton);

        replayBarX = left;
        replayBarY = top + 70;
        replayBarW = 240;

        int maxPage = Math.max(0, (cachedReplays.size() - 1) / REPLAYS_PER_PAGE);
        replayPage = Math.max(0, Math.min(replayPage, maxPage));
        int startIdx = replayPage * REPLAYS_PER_PAGE;

        for (int row = 0; row < REPLAYS_PER_PAGE; row++) {
            int idx = startIdx + row;
            if (idx >= cachedReplays.size()) {
                break;
            }
            ReplaySummary summary = cachedReplays.get(idx);
            int rowY = top + 90 + row * 20;
            addRenderableWidget(Button.builder(Component.translatable("text.minecraftlive.replay.play_file"), b -> {
                replay.startReplay(summary.getFile());
                refreshDynamicStates();
            }).bounds(left + 244, rowY, 48, 18).build());
            addRenderableWidget(Button.builder(Component.translatable("text.minecraftlive.replay.delete"), b -> {
                replay.deleteReplay(summary.getFile());
                init();
            }).bounds(left + 296, rowY, 44, 18).build());
        }

        Button prevBtn = Button.builder(Component.literal("<"), b -> {
            if (replayPage > 0) {
                replayPage--;
                init();
            }
        }).bounds(left, top + 174, 28, 18).build();
        prevBtn.active = replayPage > 0;
        addRenderableWidget(prevBtn);

        Button nextBtn = Button.builder(Component.literal(">"), b -> {
            if (replayPage < maxPage) {
                replayPage++;
                init();
            }
        }).bounds(left + 32, top + 174, 28, 18).build();
        nextBtn.active = replayPage < maxPage;
        addRenderableWidget(nextBtn);

        addRenderableWidget(Button.builder(Component.translatable("text.minecraftlive.replay.refresh"), b -> init())
                .bounds(left + 260, top + 174, 80, 18)
                .build());
    }

    @Override
    public void tick() {
        super.tick();
        if (activeTab == Tab.HOST && !hostSubChat) {
            String sig = computeRosterSignature(state.roomState().getViewers());
            if (!sig.equals(lastViewerRosterSignature)) {
                persistHostInputs();
                init();
                return;
            }
        }
        refreshDynamicStates();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int keyCode = event.key();
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            if (activeTab == Tab.HOST && hostChatBox != null && hostChatBox.isFocused()) {
                sendHostChat();
                return true;
            }
            if (activeTab == Tab.SPECTATE && spectateChatBox != null && spectateChatBox.isFocused()) {
                sendSpectatorChat();
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        if (event.button() == 0 && activeTab == Tab.REPLAY && state.replaySessionManager().isPlaying()) {
            ReplaySessionManager replay = state.replaySessionManager();
            if (replay.durationMs() > 0L
                    && mouseX >= replayBarX && mouseX <= replayBarX + replayBarW
                    && mouseY >= replayBarY - 3 && mouseY <= replayBarY + 11) {
                double ratio = (mouseX - replayBarX) / (double) replayBarW;
                long targetMs = Math.round(Math.max(0.0, Math.min(1.0, ratio)) * replay.durationMs());
                replay.seekTo(targetMs);
                return true;
            }
        }
        return super.mouseClicked(event, isDoubleClick);
    }

    private void refreshDynamicStates() {
        boolean hosting = state.hostSessionManager().isHosting();
        boolean viewing = state.viewerSessionManager().isConnected();
        boolean replaying = state.replaySessionManager().isPlaying();

        if (hudToggleButton != null) {
            hudToggleButton.setMessage(hudToggleComponent());
        }

        if (activeTab == Tab.HOST) {
            if (startHostButton != null) startHostButton.active = !hosting && !viewing && !replaying;
            if (stopHostButton != null) stopHostButton.active = hosting;
            if (hostRecordButton != null) {
                hostRecordButton.active = hosting;
                hostRecordButton.setMessage(recordButtonComponent());
            }
            if (hostSendChatButton != null) hostSendChatButton.active = hosting;
            if (unbanAllButton != null) unbanAllButton.active = hosting;
            if (hostModeButton != null) hostModeButton.active = !hosting;
        } else if (activeTab == Tab.SPECTATE) {
            if (joinButton != null) joinButton.active = !viewing && !hosting;
            if (leaveButton != null) leaveButton.active = viewing;
            if (spectateRecordButton != null) {
                spectateRecordButton.active = viewing;
                spectateRecordButton.setMessage(recordButtonComponent());
            }
            if (spectateCameraButton != null) {
                spectateCameraButton.active = viewing;
                spectateCameraButton.setMessage(cameraModeComponent());
            }
            if (spectateTpButton != null) spectateTpButton.active = viewing;
            if (spectateSendChatButton != null) {
                spectateSendChatButton.active = viewing && state.roomState().getChatEnabled();
            }
        } else if (activeTab == Tab.REPLAY) {
            if (replayPlayPauseButton != null) {
                replayPlayPauseButton.active = replaying;
                replayPlayPauseButton.setMessage(replayPlayPauseComponent());
            }
            if (replaySpeedButton != null) {
                replaySpeedButton.active = replaying;
                replaySpeedButton.setMessage(Component.literal(state.replaySessionManager().speedLabel()));
            }
            if (replayBackButton != null) replayBackButton.active = replaying;
            if (replayForwardButton != null) replayForwardButton.active = replaying;
            if (replayRestartButton != null) replayRestartButton.active = replaying;
            if (replayStopButton != null) replayStopButton.active = replaying;
            if (replayCameraButton != null) {
                replayCameraButton.active = replaying;
                replayCameraButton.setMessage(replayCameraModeComponent());
            }
            if (replayTpButton != null) replayTpButton.active = replaying;
        }
    }

    private void tryStartHosting() {
        RoomConfig config = parseHostConfig();
        state.updateRoomConfig(config);

        Minecraft minecraft = Minecraft.getInstance();
        if (state.hostSessionManager().needsThirdPartyWarning(config)) {
            ConfirmScreen warning = new ConfirmScreen(
                    accepted -> {
                        Minecraft.getInstance().setScreen(this);
                        if (accepted) {
                            state.hostSessionManager().startHosting(config);
                        }
                    },
                    Component.translatable("text.minecraftlive.warn.third_party.title"),
                    Component.translatable("text.minecraftlive.warn.third_party.body"),
                    Component.translatable("text.minecraftlive.warn.third_party.confirm"),
                    CommonComponents.GUI_CANCEL
            );
            minecraft.setScreen(warning);
            return;
        }

        state.hostSessionManager().startHosting(config);
        refreshDynamicStates();
    }

    private void joinRoom() {
        persistSpectateInputs();
        state.viewerSessionManager().connect(
                state.lastJoinHost(),
                state.lastJoinPort(),
                state.lastJoinRoomCode(),
                state.lastJoinPasscode()
        );
        refreshDynamicStates();
    }

    private void sendHostChat() {
        if (hostChatBox == null) return;
        String text = hostChatBox.getValue().trim();
        if (text.isEmpty()) return;
        state.hostSessionManager().sendChat(text);
        hostChatBox.setValue("");
    }

    private void sendSpectatorChat() {
        if (spectateChatBox == null) return;
        String text = spectateChatBox.getValue().trim();
        if (text.isEmpty()) return;
        state.viewerSessionManager().sendChat(text);
        spectateChatBox.setValue("");
    }

    private void persistCurrentInputs() {
        if (activeTab == Tab.HOST && hostAddressBox != null) {
            persistHostInputs();
        } else if (activeTab == Tab.SPECTATE && joinIpBox != null) {
            persistSpectateInputs();
        }
    }

    private void persistHostInputs() {
        if (hostAddressBox == null) return;
        state.updateRoomConfig(parseHostConfig());
    }

    private void persistSpectateInputs() {
        if (joinIpBox == null) return;
        int port = parseInt(joinPortBox.getValue(), state.lastJoinPort());
        String ip = joinIpBox.getValue() == null || joinIpBox.getValue().isBlank()
                ? "127.0.0.1"
                : joinIpBox.getValue().trim();
        String code = joinRoomCodeBox != null ? joinRoomCodeBox.getValue() : state.lastJoinRoomCode();
        String pass = joinPasscodeBox != null ? joinPasscodeBox.getValue() : state.lastJoinPasscode();
        state.updateLastJoinTarget(ip, port, code, pass);
    }

    private RoomConfig parseHostConfig() {
        RoomConfig current = state.roomConfig();
        String address = hostAddressBox != null ? hostAddressBox.getValue().trim() : "";
        int parsedPort = hostPortBox != null ? parseInt(hostPortBox.getValue(), current.port()) : current.port();

        String bindAddr = draftHostMode == RoomConfig.HostMode.LOCAL_RELAY
                ? (address.isEmpty() ? current.bindAddress() : address)
                : current.bindAddress();
        int localPort = draftHostMode == RoomConfig.HostMode.LOCAL_RELAY ? parsedPort : current.port();

        String remoteHost = draftHostMode == RoomConfig.HostMode.CLOUD_RELAY
                ? (address.isEmpty() ? current.remoteRelayHost() : address)
                : current.remoteRelayHost();
        int remotePort = draftHostMode == RoomConfig.HostMode.CLOUD_RELAY ? parsedPort : current.remoteRelayPort();

        String roomCode = hostRoomCodeBox != null ? hostRoomCodeBox.getValue() : current.roomCode();
        String passcode = hostPasscodeBox != null ? hostPasscodeBox.getValue() : current.passcode();
        String hostToken = hostTokenBox != null ? hostTokenBox.getValue() : current.hostToken();
        int maxViewers = hostMaxViewersBox != null ? parseInt(hostMaxViewersBox.getValue(), current.maxViewers()) : current.maxViewers();
        int tickRate = hostTickRateBox != null ? parseInt(hostTickRateBox.getValue(), current.tickRate()) : current.tickRate();

        return new RoomConfig(
                draftHostMode,
                bindAddr,
                remoteHost,
                remotePort,
                localPort,
                roomCode,
                passcode,
                hostToken,
                maxViewers,
                tickRate,
                draftWarnThirdParty,
                draftChatEnabled,
                draftSyncBiomes,
                draftSyncBlockEntities,
                draftSyncSounds,
                draftSyncParticles
        ).sanitized();
    }

    @Override
    public void onClose() {
        persistCurrentInputs();
        Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public void render(GuiGraphics context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);

        int centerX = this.width / 2;
        int left = centerX - (PANEL_WIDTH / 2);
        int top = panelTop();

        context.drawCenteredString(this.font, this.title, centerX - 30, top - 12, 0xFFFFFFFF);

        switch (activeTab) {
            case HOST -> renderHostTab(context, left, top);
            case SPECTATE -> renderSpectateTab(context, left, top);
            case REPLAY -> renderReplayTab(context, left, top);
        }

        renderFooter(context, left, top);
    }

    private void renderHostTab(GuiGraphics context, int left, int top) {
        String addrKey = draftHostMode == RoomConfig.HostMode.LOCAL_RELAY
                ? "text.minecraftlive.bind_address"
                : "text.minecraftlive.remote_relay";
        context.drawString(this.font, Component.translatable("text.minecraftlive.host_mode"), left, top + 21, 0xFFA0A0A0);
        context.drawString(this.font, Component.translatable(addrKey), left + 114, top + 21, 0xFFA0A0A0);
        context.drawString(this.font, Component.translatable("text.minecraftlive.port"), left + 284, top + 21, 0xFFA0A0A0);

        context.drawString(this.font, Component.translatable("text.minecraftlive.room_code"), left, top + 50, 0xFFA0A0A0);
        context.drawString(this.font, Component.translatable("text.minecraftlive.passcode"), left + 112, top + 50, 0xFFA0A0A0);
        context.drawString(this.font, Component.translatable("text.minecraftlive.host_token"), left + 224, top + 50, 0xFFA0A0A0);

        context.drawString(this.font, Component.translatable("text.minecraftlive.max_viewers"), left, top + 79, 0xFFA0A0A0);
        context.drawString(this.font, Component.translatable("text.minecraftlive.tick_rate"), left + 64, top + 79, 0xFFA0A0A0);

        if (!hostSubChat) {
            List<ViewerInfo> viewers = state.roomState().getViewers();
            if (viewers.isEmpty()) {
                context.drawString(
                        this.font,
                        Component.translatable("text.minecraftlive.no_viewers"),
                        left + 4,
                        top + 177,
                        0xFF8090A0
                );
            } else {
                int startIdx = viewerPage * VIEWERS_PER_PAGE;
                for (int row = 0; row < VIEWERS_PER_PAGE; row++) {
                    int idx = startIdx + row;
                    if (idx >= viewers.size()) break;
                    ViewerInfo v = viewers.get(idx);
                    int rowY = top + 177 + row * 18;
                    String cam = v.getCameraMode().name().startsWith("FOLLOW")
                            ? ClientI18n.tr("text.minecraftlive.camera_follow")
                            : ClientI18n.tr("text.minecraftlive.camera_free");
                    String summary = v.getDisplayName() + " | " + v.getLatencyMs() + "ms | " + cam;
                    context.drawString(this.font, trimToWidth(summary, 236), left + 2, rowY, 0xFFE6F2FF);
                }
            }
        }
    }

    private void renderSpectateTab(GuiGraphics context, int left, int top) {
        context.drawString(this.font, Component.translatable("text.minecraftlive.ip"), left, top + 25, 0xFFA0A0A0);
        context.drawString(this.font, Component.translatable("text.minecraftlive.port"), left + 150, top + 25, 0xFFA0A0A0);
        context.drawString(this.font, Component.translatable("text.minecraftlive.room_code"), left + 208, top + 25, 0xFFA0A0A0);
        context.drawString(this.font, Component.translatable("text.minecraftlive.passcode"), left + 278, top + 25, 0xFFA0A0A0);

        context.fill(left, top + 102, left + PANEL_WIDTH, top + 168, 0x60000000);
        List<ChatEntry> chats = state.recentChat(5);
        if (chats.isEmpty()) {
            context.drawString(
                    this.font,
                    Component.translatable("text.minecraftlive.chat_empty"),
                    left + 6,
                    top + 130,
                    0xFF8090A0
            );
        } else {
            int cy = top + 107;
            for (ChatEntry entry : chats) {
                String prefix = entry.senderRole() == ChatSenderRole.HOST ? "[H] " : "[V] ";
                int color = entry.senderRole() == ChatSenderRole.HOST ? 0xFFFCD34D : 0xFFBAE6FD;
                context.drawString(this.font, trimToWidth(prefix + entry.senderName() + ": " + entry.content(), PANEL_WIDTH - 10), left + 5, cy, color);
                cy += 11;
            }
        }
    }

    private void renderReplayTab(GuiGraphics context, int left, int top) {
        ReplaySessionManager replay = state.replaySessionManager();
        context.fill(replayBarX, replayBarY, replayBarX + replayBarW, replayBarY + 6, 0xFF334155);
        if (replay.isPlaying() && replay.durationMs() > 0L) {
            double ratio = Math.max(0.0, Math.min(1.0, (double) replay.positionMs() / (double) replay.durationMs()));
            int fillW = (int) Math.round(replayBarW * ratio);
            if (fillW > 0) {
                context.fill(replayBarX, replayBarY, replayBarX + fillW, replayBarY + 6, 0xFF38BDF8);
            }
        }
        String timeLabel = ClientI18n.formatDuration(replay.positionMs()) + " / " + ClientI18n.formatDuration(replay.durationMs());
        context.drawString(this.font, timeLabel, replayBarX + replayBarW + 8, replayBarY - 1, 0xFFDCE8FF);

        if (cachedReplays.isEmpty()) {
            context.drawString(
                    this.font,
                    Component.translatable("text.minecraftlive.replay.empty"),
                    left + 4,
                    top + 110,
                    0xFF8090A0
            );
        } else {
            int startIdx = replayPage * REPLAYS_PER_PAGE;
            for (int row = 0; row < REPLAYS_PER_PAGE; row++) {
                int idx = startIdx + row;
                if (idx >= cachedReplays.size()) break;
                ReplaySummary summary = cachedReplays.get(idx);
                int rowY = top + 95 + row * 20;
                String name = summary.getFile().getFileName().toString();
                String kb = Math.max(1L, summary.getFileSizeBytes() / 1024L) + "KB";
                String label = name + " (" + summary.getHeader().getHostName() + " · "
                        + ClientI18n.formatDuration(summary.getDurationMs()) + " · " + kb + ")";
                context.drawString(this.font, trimToWidth(label, 238), left + 2, rowY, 0xFFE6F2FF);
            }
        }
    }

    private void renderFooter(GuiGraphics context, int left, int top) {
        RoomState room = state.roomState();
        String netLine = ClientI18n.tr(
                "hud.minecraftlive.net",
                room.getBytesPerSec() / 1024,
                room.getAvgLatencyMs(),
                state.roomConfig().tickRate()
        );
        context.drawString(this.font, trimToWidth(netLine, PANEL_WIDTH), left, top + 195, 0xFFA9C6E8);

        String err = state.lastError();
        String footerMsg = err != null
                ? ClientI18n.tr("hud.minecraftlive.error", err)
                : ClientI18n.tr("hud.minecraftlive.status", state.statusLine());
        context.drawString(this.font, trimToWidth(footerMsg, PANEL_WIDTH), left, top + 205, err != null ? 0xFFFF6B6B : 0xFFDCE8FF);
    }

    private int panelTop() {
        return Math.max(20, (this.height - 238) / 2);
    }

    private String trimToWidth(String text, int maxWidth) {
        if (this.font.width(text) <= maxWidth) {
            return text;
        }
        return this.font.plainSubstrByWidth(text, Math.max(16, maxWidth - 8)) + "...";
    }

    private static String computeRosterSignature(List<ViewerInfo> viewers) {
        StringBuilder sb = new StringBuilder();
        for (ViewerInfo v : viewers) {
            sb.append(v.getSessionId()).append(';');
        }
        return sb.toString();
    }

    private int parseInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private Component hudToggleComponent() {
        String onOff = state.isHudVisible()
                ? ClientI18n.tr("text.minecraftlive.toggle_on")
                : ClientI18n.tr("text.minecraftlive.toggle_off");
        return Component.translatable("text.minecraftlive.hud_toggle", onOff);
    }

    private Component hostModeComponent() {
        String key = draftHostMode == RoomConfig.HostMode.LOCAL_RELAY
                ? "text.minecraftlive.mode.local"
                : "text.minecraftlive.mode.cloud";
        return Component.translatable(key);
    }

    private Component warnToggleComponent() {
        String onOff = draftWarnThirdParty
                ? ClientI18n.tr("text.minecraftlive.toggle_on")
                : ClientI18n.tr("text.minecraftlive.toggle_off");
        return Component.translatable("text.minecraftlive.warn_toggle", onOff);
    }

    private Component boolToggleComponent(String key, boolean enabled) {
        String onOff = enabled
                ? ClientI18n.tr("text.minecraftlive.toggle_on")
                : ClientI18n.tr("text.minecraftlive.toggle_off");
        return Component.translatable(key, onOff);
    }

    private Component recordButtonComponent() {
        return state.isRecording()
                ? Component.translatable("text.minecraftlive.stop_record")
                : Component.translatable("text.minecraftlive.start_record");
    }

    private Component hostSubViewComponent() {
        int count = state.roomState().getViewerCount();
        return hostSubChat
                ? Component.translatable("text.minecraftlive.subview.chat")
                : Component.translatable("text.minecraftlive.subview.roster", count);
    }

    private Component cameraModeComponent() {
        CameraMode mode = state.viewerSessionManager().cameraMode();
        String modeLabel = mode == CameraMode.FOLLOW_HOST
                ? ClientI18n.tr("text.minecraftlive.camera_follow")
                : ClientI18n.tr("text.minecraftlive.camera_free");
        return Component.translatable("text.minecraftlive.camera_mode_button", modeLabel);
    }

    private Component replayCameraModeComponent() {
        CameraMode mode = state.replaySessionManager().cameraMode();
        String modeLabel = mode == CameraMode.FOLLOW_HOST
                ? ClientI18n.tr("text.minecraftlive.camera_follow")
                : ClientI18n.tr("text.minecraftlive.camera_free");
        return Component.translatable("text.minecraftlive.camera_mode_button", modeLabel);
    }

    private Component replayPlayPauseComponent() {
        return state.replaySessionManager().isPaused()
                ? Component.translatable("text.minecraftlive.replay.resume")
                : Component.translatable("text.minecraftlive.replay.pause");
    }
}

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
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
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
        super(new TranslatableComponent("text.minecraftlive.title"));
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

        hudToggleButton = makeButton(left + PANEL_WIDTH - 68, top - 16, 68, 15, hudToggleComponent(), button -> {
            state.toggleHudVisible();
            button.setMessage(hudToggleComponent());
        });
        addRenderableWidget(hudToggleButton);

        int tabW = 110;
        addTabButton(Tab.HOST, new TranslatableComponent("text.minecraftlive.tab.host"), left, top + 2, tabW);
        addTabButton(Tab.SPECTATE, new TranslatableComponent("text.minecraftlive.tab.spectate"), left + 115, top + 2, tabW);
        addTabButton(Tab.REPLAY, new TranslatableComponent("text.minecraftlive.tab.replay"), left + 230, top + 2, tabW);

        switch (activeTab) {
            case HOST -> initHostTab(left, top, config);
            case SPECTATE -> initSpectateTab(left, top);
            case REPLAY -> initReplayTab(left, top);
        }

        addRenderableWidget(makeButton(left, top + 216, PANEL_WIDTH, 20, CommonComponents.GUI_BACK, button -> this.onClose()));

        refreshDynamicStates();
    }

    private static Button makeButton(int x, int y, int width, int height, Component message, Button.OnPress onPress) {
        return new Button(x, y, width, height, message, onPress);
    }

    private void addTabButton(Tab tab, Component label, int x, int y, int width) {
        Button btn = makeButton(x, y, width, 18, label, b -> switchTab(tab));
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
        hostModeButton = makeButton(left, top + 30, 110, 18, hostModeComponent(), b -> {
            persistHostInputs();
            draftHostMode = draftHostMode == RoomConfig.HostMode.LOCAL_RELAY
                    ? RoomConfig.HostMode.CLOUD_RELAY
                    : RoomConfig.HostMode.LOCAL_RELAY;
            state.updateRoomConfig(parseHostConfig());
            init();
        });
        addRenderableWidget(hostModeButton);

        hostAddressBox = new EditBox(this.font, left + 114, top + 30, 166, 18, new TranslatableComponent("text.minecraftlive.address"));
        hostAddressBox.setMaxLength(96);
        hostAddressBox.setValue(draftHostMode == RoomConfig.HostMode.LOCAL_RELAY ? config.bindAddress() : config.remoteRelayHost());
        addRenderableWidget(hostAddressBox);

        hostPortBox = new EditBox(this.font, left + 284, top + 30, 56, 18, new TranslatableComponent("text.minecraftlive.port"));
        hostPortBox.setMaxLength(6);
        hostPortBox.setValue(Integer.toString(draftHostMode == RoomConfig.HostMode.LOCAL_RELAY ? config.port() : config.remoteRelayPort()));
        addRenderableWidget(hostPortBox);

        hostRoomCodeBox = new EditBox(this.font, left, top + 59, 108, 18, new TranslatableComponent("text.minecraftlive.room_code"));
        hostRoomCodeBox.setMaxLength(32);
        hostRoomCodeBox.setValue(config.roomCode());
        addRenderableWidget(hostRoomCodeBox);

        hostPasscodeBox = new EditBox(this.font, left + 112, top + 59, 108, 18, new TranslatableComponent("text.minecraftlive.passcode"));
        hostPasscodeBox.setMaxLength(32);
        hostPasscodeBox.setValue(config.passcode());
        addRenderableWidget(hostPasscodeBox);

        hostTokenBox = new EditBox(this.font, left + 224, top + 59, 116, 18, new TranslatableComponent("text.minecraftlive.host_token"));
        hostTokenBox.setMaxLength(64);
        hostTokenBox.setValue(config.hostToken());
        hostTokenBox.active = draftHostMode == RoomConfig.HostMode.CLOUD_RELAY;
        addRenderableWidget(hostTokenBox);

        hostMaxViewersBox = new EditBox(this.font, left, top + 88, 60, 18, new TranslatableComponent("text.minecraftlive.max_viewers"));
        hostMaxViewersBox.setMaxLength(3);
        hostMaxViewersBox.setValue(Integer.toString(config.maxViewers()));
        addRenderableWidget(hostMaxViewersBox);

        hostTickRateBox = new EditBox(this.font, left + 64, top + 88, 60, 18, new TranslatableComponent("text.minecraftlive.tick_rate"));
        hostTickRateBox.setMaxLength(3);
        hostTickRateBox.setValue(Integer.toString(config.tickRate()));
        addRenderableWidget(hostTickRateBox);

        warnToggleButton = makeButton(left + 128, top + 88, 212, 18, warnToggleComponent(), b -> {
            draftWarnThirdParty = !draftWarnThirdParty;
            b.setMessage(warnToggleComponent());
            state.updateRoomConfig(parseHostConfig());
        });
        addRenderableWidget(warnToggleButton);

        chatToggleButton = makeButton(left, top + 110, 72, 18, boolToggleComponent("text.minecraftlive.toggle.chat", draftChatEnabled), b -> {
            draftChatEnabled = !draftChatEnabled;
            b.setMessage(boolToggleComponent("text.minecraftlive.toggle.chat", draftChatEnabled));
            state.updateRoomConfig(parseHostConfig());
            if (state.hostSessionManager().isHosting()) {
                state.hostSessionManager().setSpectatorChatEnabled(draftChatEnabled);
            }
        });
        addRenderableWidget(chatToggleButton);

        biomesToggleButton = makeButton(left + 75, top + 110, 66, 18, boolToggleComponent("text.minecraftlive.toggle.biomes", draftSyncBiomes), b -> {
            draftSyncBiomes = !draftSyncBiomes;
            b.setMessage(boolToggleComponent("text.minecraftlive.toggle.biomes", draftSyncBiomes));
            state.updateRoomConfig(parseHostConfig());
        });
        addRenderableWidget(biomesToggleButton);

        beToggleButton = makeButton(left + 144, top + 110, 62, 18, boolToggleComponent("text.minecraftlive.toggle.be", draftSyncBlockEntities), b -> {
            draftSyncBlockEntities = !draftSyncBlockEntities;
            b.setMessage(boolToggleComponent("text.minecraftlive.toggle.be", draftSyncBlockEntities));
            state.updateRoomConfig(parseHostConfig());
        });
        addRenderableWidget(beToggleButton);

        soundsToggleButton = makeButton(left + 209, top + 110, 64, 18, boolToggleComponent("text.minecraftlive.toggle.sounds", draftSyncSounds), b -> {
            draftSyncSounds = !draftSyncSounds;
            b.setMessage(boolToggleComponent("text.minecraftlive.toggle.sounds", draftSyncSounds));
            state.updateRoomConfig(parseHostConfig());
        });
        addRenderableWidget(soundsToggleButton);

        particlesToggleButton = makeButton(left + 276, top + 110, 64, 18, boolToggleComponent("text.minecraftlive.toggle.particles", draftSyncParticles), b -> {
            draftSyncParticles = !draftSyncParticles;
            b.setMessage(boolToggleComponent("text.minecraftlive.toggle.particles", draftSyncParticles));
            state.updateRoomConfig(parseHostConfig());
        });
        addRenderableWidget(particlesToggleButton);

        startHostButton = makeButton(left, top + 132, 110, 18, new TranslatableComponent("text.minecraftlive.host"), b -> tryStartHosting());
        addRenderableWidget(startHostButton);

        stopHostButton = makeButton(left + 114, top + 132, 110, 18, new TranslatableComponent("text.minecraftlive.stop_host"), b -> {
            state.hostSessionManager().stopHosting();
            init();
        });
        addRenderableWidget(stopHostButton);

        hostRecordButton = makeButton(left + 228, top + 132, 112, 18, recordButtonComponent(), b -> {
            state.toggleRecording();
            b.setMessage(recordButtonComponent());
        });
        addRenderableWidget(hostRecordButton);

        hostSubViewToggle = makeButton(left, top + 154, 120, 16, hostSubViewComponent(), b -> {
            hostSubChat = !hostSubChat;
            init();
        });
        addRenderableWidget(hostSubViewToggle);

        if (hostSubChat) {
            hostChatBox = new EditBox(this.font, left, top + 174, 272, 18, new TranslatableComponent("text.minecraftlive.chat_placeholder"));
            hostChatBox.setMaxLength(256);
            addRenderableWidget(hostChatBox);

            hostSendChatButton = makeButton(left + 276, top + 174, 64, 18, new TranslatableComponent("text.minecraftlive.send"), b -> sendHostChat());
            addRenderableWidget(hostSendChatButton);
        } else {
            unbanAllButton = makeButton(left + 124, top + 154, 92, 16, new TranslatableComponent("text.minecraftlive.unban_all"), b ->
                    state.hostSessionManager().unbanAll()
            );
            addRenderableWidget(unbanAllButton);

            List<ViewerInfo> viewers = state.roomState().getViewers();
            lastViewerRosterSignature = computeRosterSignature(viewers);
            int maxPage = Math.max(0, (viewers.size() - 1) / VIEWERS_PER_PAGE);
            viewerPage = Math.max(0, Math.min(viewerPage, maxPage));

            Button prevBtn = makeButton(left + 286, top + 154, 24, 16, new TextComponent("<"), b -> {
                if (viewerPage > 0) {
                    viewerPage--;
                    init();
                }
            });
            prevBtn.active = viewerPage > 0;
            addRenderableWidget(prevBtn);

            Button nextBtn = makeButton(left + 314, top + 154, 26, 16, new TextComponent(">"), b -> {
                if (viewerPage < maxPage) {
                    viewerPage++;
                    init();
                }
            });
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
                addRenderableWidget(makeButton(left + 244, rowY, 46, 16, new TranslatableComponent("text.minecraftlive.kick"), b ->
                        state.hostSessionManager().kickViewer(v.getSessionId())
                ));
                addRenderableWidget(makeButton(left + 294, rowY, 46, 16, new TranslatableComponent("text.minecraftlive.ban"), b ->
                        state.hostSessionManager().banViewer(v.getSessionId())
                ));
            }
        }
    }

    private void initSpectateTab(int left, int top) {
        joinIpBox = new EditBox(this.font, left, top + 34, 146, 18, new TranslatableComponent("text.minecraftlive.ip"));
        joinIpBox.setMaxLength(128);
        joinIpBox.setValue(state.lastJoinHost());
        addRenderableWidget(joinIpBox);

        joinPortBox = new EditBox(this.font, left + 150, top + 34, 54, 18, new TranslatableComponent("text.minecraftlive.port"));
        joinPortBox.setMaxLength(6);
        joinPortBox.setValue(Integer.toString(state.lastJoinPort()));
        addRenderableWidget(joinPortBox);

        joinRoomCodeBox = new EditBox(this.font, left + 208, top + 34, 66, 18, new TranslatableComponent("text.minecraftlive.room_code"));
        joinRoomCodeBox.setMaxLength(32);
        joinRoomCodeBox.setValue(state.lastJoinRoomCode());
        addRenderableWidget(joinRoomCodeBox);

        joinPasscodeBox = new EditBox(this.font, left + 278, top + 34, 62, 18, new TranslatableComponent("text.minecraftlive.passcode"));
        joinPasscodeBox.setMaxLength(32);
        joinPasscodeBox.setValue(state.lastJoinPasscode());
        addRenderableWidget(joinPasscodeBox);

        joinButton = makeButton(left, top + 58, 110, 18, new TranslatableComponent("text.minecraftlive.join"), b -> joinRoom());
        addRenderableWidget(joinButton);

        leaveButton = makeButton(left + 114, top + 58, 110, 18, new TranslatableComponent("text.minecraftlive.leave"), b -> {
            state.viewerSessionManager().disconnect();
            refreshDynamicStates();
        });
        addRenderableWidget(leaveButton);

        spectateRecordButton = makeButton(left + 228, top + 58, 112, 18, recordButtonComponent(), b -> {
            state.toggleRecording();
            b.setMessage(recordButtonComponent());
        });
        addRenderableWidget(spectateRecordButton);

        spectateCameraButton = makeButton(left, top + 80, 198, 18, cameraModeComponent(), b -> {
            state.viewerSessionManager().toggleCameraMode();
            b.setMessage(cameraModeComponent());
        });
        addRenderableWidget(spectateCameraButton);

        spectateTpButton = makeButton(left + 202, top + 80, 138, 18, new TranslatableComponent("text.minecraftlive.teleport_host"), b ->
                state.viewerSessionManager().teleportToHost()
        );
        addRenderableWidget(spectateTpButton);

        spectateChatBox = new EditBox(this.font, left, top + 172, 272, 18, new TranslatableComponent("text.minecraftlive.chat_placeholder"));
        spectateChatBox.setMaxLength(256);
        addRenderableWidget(spectateChatBox);

        spectateSendChatButton = makeButton(left + 276, top + 172, 64, 18, new TranslatableComponent("text.minecraftlive.send"), b -> sendSpectatorChat());
        addRenderableWidget(spectateSendChatButton);
    }

    private void initReplayTab(int left, int top) {
        Minecraft mc = Minecraft.getInstance();
        ReplaySessionManager replay = state.replaySessionManager();
        cachedReplays = replay.listReplays();

        replayPlayPauseButton = makeButton(left, top + 24, 72, 18, replayPlayPauseComponent(), b -> {
            replay.togglePause();
            b.setMessage(replayPlayPauseComponent());
        });
        addRenderableWidget(replayPlayPauseButton);

        replaySpeedButton = makeButton(left + 75, top + 24, 52, 18, new TextComponent(replay.speedLabel()), b -> {
            replay.cycleSpeed();
            b.setMessage(new TextComponent(replay.speedLabel()));
        });
        addRenderableWidget(replaySpeedButton);

        replayBackButton = makeButton(left + 130, top + 24, 44, 18, new TextComponent("-10s"), b ->
                replay.seekRelative(-10_000L)
        );
        addRenderableWidget(replayBackButton);

        replayForwardButton = makeButton(left + 177, top + 24, 44, 18, new TextComponent("+10s"), b ->
                replay.seekRelative(10_000L)
        );
        addRenderableWidget(replayForwardButton);

        replayRestartButton = makeButton(left + 224, top + 24, 56, 18, new TranslatableComponent("text.minecraftlive.replay.restart"), b ->
                replay.seekTo(0L)
        );
        addRenderableWidget(replayRestartButton);

        replayStopButton = makeButton(left + 283, top + 24, 57, 18, new TranslatableComponent("text.minecraftlive.replay.stop"), b -> {
            replay.stop();
            refreshDynamicStates();
        });
        addRenderableWidget(replayStopButton);

        replayCameraButton = makeButton(left, top + 46, 198, 18, replayCameraModeComponent(), b -> {
            replay.toggleCameraMode();
            b.setMessage(replayCameraModeComponent());
        });
        addRenderableWidget(replayCameraButton);

        replayTpButton = makeButton(left + 202, top + 46, 138, 18, new TranslatableComponent("text.minecraftlive.teleport_host"), b ->
                replay.teleportToHost()
        );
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
            addRenderableWidget(makeButton(left + 244, rowY, 48, 18, new TranslatableComponent("text.minecraftlive.replay.play_file"), b -> {
                replay.startReplay(summary.getFile());
                refreshDynamicStates();
            }));
            addRenderableWidget(makeButton(left + 296, rowY, 44, 18, new TranslatableComponent("text.minecraftlive.replay.delete"), b -> {
                replay.deleteReplay(summary.getFile());
                init();
            }));
        }

        Button prevBtn = makeButton(left, top + 174, 28, 18, new TextComponent("<"), b -> {
            if (replayPage > 0) {
                replayPage--;
                init();
            }
        });
        prevBtn.active = replayPage > 0;
        addRenderableWidget(prevBtn);

        Button nextBtn = makeButton(left + 32, top + 174, 28, 18, new TextComponent(">"), b -> {
            if (replayPage < maxPage) {
                replayPage++;
                init();
            }
        });
        nextBtn.active = replayPage < maxPage;
        addRenderableWidget(nextBtn);

        addRenderableWidget(makeButton(left + 260, top + 174, 80, 18, new TranslatableComponent("text.minecraftlive.replay.refresh"), b -> init()));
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
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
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
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && activeTab == Tab.REPLAY && state.replaySessionManager().isPlaying()) {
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
        return super.mouseClicked(mouseX, mouseY, button);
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
                replaySpeedButton.setMessage(new TextComponent(state.replaySessionManager().speedLabel()));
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
                    new TranslatableComponent("text.minecraftlive.warn.third_party.title"),
                    new TranslatableComponent("text.minecraftlive.warn.third_party.body"),
                    new TranslatableComponent("text.minecraftlive.warn.third_party.confirm"),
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
    public void render(PoseStack context, int mouseX, int mouseY, float delta) {
        this.renderBackground(context);
        super.render(context, mouseX, mouseY, delta);

        int centerX = this.width / 2;
        int left = centerX - (PANEL_WIDTH / 2);
        int top = panelTop();

        GuiComponent.drawCenteredString(context, this.font, this.title, centerX - 30, top - 12, 0xFFFFFF);

        switch (activeTab) {
            case HOST -> renderHostTab(context, left, top);
            case SPECTATE -> renderSpectateTab(context, left, top);
            case REPLAY -> renderReplayTab(context, left, top);
        }

        renderFooter(context, left, top);
    }

    private void renderHostTab(PoseStack context, int left, int top) {
        String addrKey = draftHostMode == RoomConfig.HostMode.LOCAL_RELAY
                ? "text.minecraftlive.bind_address"
                : "text.minecraftlive.remote_relay";
        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.host_mode"), left, top + 21, 0xA0A0A0);
        GuiComponent.drawString(context, this.font, new TranslatableComponent(addrKey), left + 114, top + 21, 0xA0A0A0);
        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.port"), left + 284, top + 21, 0xA0A0A0);

        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.room_code"), left, top + 50, 0xA0A0A0);
        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.passcode"), left + 112, top + 50, 0xA0A0A0);
        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.host_token"), left + 224, top + 50, 0xA0A0A0);

        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.max_viewers"), left, top + 79, 0xA0A0A0);
        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.tick_rate"), left + 64, top + 79, 0xA0A0A0);

        if (!hostSubChat) {
            List<ViewerInfo> viewers = state.roomState().getViewers();
            if (viewers.isEmpty()) {
                GuiComponent.drawString(
                        context,
                        this.font,
                        new TranslatableComponent("text.minecraftlive.no_viewers"),
                        left + 4,
                        top + 177,
                        0x8090A0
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
                    GuiComponent.drawString(context, this.font, trimToWidth(summary, 236), left + 2, rowY, 0xE6F2FF);
                }
            }
        }
    }

    private void renderSpectateTab(PoseStack context, int left, int top) {
        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.ip"), left, top + 25, 0xA0A0A0);
        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.port"), left + 150, top + 25, 0xA0A0A0);
        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.room_code"), left + 208, top + 25, 0xA0A0A0);
        GuiComponent.drawString(context, this.font, new TranslatableComponent("text.minecraftlive.passcode"), left + 278, top + 25, 0xA0A0A0);

        GuiComponent.fill(context, left, top + 102, left + PANEL_WIDTH, top + 168, 0x60000000);
        List<ChatEntry> chats = state.recentChat(5);
        if (chats.isEmpty()) {
            GuiComponent.drawString(
                    context,
                    this.font,
                    new TranslatableComponent("text.minecraftlive.chat_empty"),
                    left + 6,
                    top + 130,
                    0x8090A0
            );
        } else {
            int cy = top + 107;
            for (ChatEntry entry : chats) {
                String prefix = entry.senderRole() == ChatSenderRole.HOST ? "[H] " : "[V] ";
                int color = entry.senderRole() == ChatSenderRole.HOST ? 0xFCD34D : 0xBAE6FD;
                GuiComponent.drawString(context, this.font, trimToWidth(prefix + entry.senderName() + ": " + entry.content(), PANEL_WIDTH - 10), left + 5, cy, color);
                cy += 11;
            }
        }
    }

    private void renderReplayTab(PoseStack context, int left, int top) {
        ReplaySessionManager replay = state.replaySessionManager();
        GuiComponent.fill(context, replayBarX, replayBarY, replayBarX + replayBarW, replayBarY + 6, 0xFF334155);
        if (replay.isPlaying() && replay.durationMs() > 0L) {
            double ratio = Math.max(0.0, Math.min(1.0, (double) replay.positionMs() / (double) replay.durationMs()));
            int fillW = (int) Math.round(replayBarW * ratio);
            if (fillW > 0) {
                GuiComponent.fill(context, replayBarX, replayBarY, replayBarX + fillW, replayBarY + 6, 0xFF38BDF8);
            }
        }
        String timeLabel = ClientI18n.formatDuration(replay.positionMs()) + " / " + ClientI18n.formatDuration(replay.durationMs());
        GuiComponent.drawString(context, this.font, timeLabel, replayBarX + replayBarW + 8, replayBarY - 1, 0xDCE8FF);

        if (cachedReplays.isEmpty()) {
            GuiComponent.drawString(
                    context,
                    this.font,
                    new TranslatableComponent("text.minecraftlive.replay.empty"),
                    left + 4,
                    top + 110,
                    0x8090A0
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
                GuiComponent.drawString(context, this.font, trimToWidth(label, 238), left + 2, rowY, 0xE6F2FF);
            }
        }
    }

    private void renderFooter(PoseStack context, int left, int top) {
        RoomState room = state.roomState();
        String netLine = ClientI18n.tr(
                "hud.minecraftlive.net",
                room.getBytesPerSec() / 1024,
                room.getAvgLatencyMs(),
                state.roomConfig().tickRate()
        );
        GuiComponent.drawString(context, this.font, trimToWidth(netLine, PANEL_WIDTH), left, top + 195, 0xA9C6E8);

        String err = state.lastError();
        String footerMsg = err != null
                ? ClientI18n.tr("hud.minecraftlive.error", err)
                : ClientI18n.tr("hud.minecraftlive.status", state.statusLine());
        GuiComponent.drawString(context, this.font, trimToWidth(footerMsg, PANEL_WIDTH), left, top + 205, err != null ? 0xFF6B6B : 0xDCE8FF);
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
        return new TranslatableComponent("text.minecraftlive.hud_toggle", onOff);
    }

    private Component hostModeComponent() {
        String key = draftHostMode == RoomConfig.HostMode.LOCAL_RELAY
                ? "text.minecraftlive.mode.local"
                : "text.minecraftlive.mode.cloud";
        return new TranslatableComponent(key);
    }

    private Component warnToggleComponent() {
        String onOff = draftWarnThirdParty
                ? ClientI18n.tr("text.minecraftlive.toggle_on")
                : ClientI18n.tr("text.minecraftlive.toggle_off");
        return new TranslatableComponent("text.minecraftlive.warn_toggle", onOff);
    }

    private Component boolToggleComponent(String key, boolean enabled) {
        String onOff = enabled
                ? ClientI18n.tr("text.minecraftlive.toggle_on")
                : ClientI18n.tr("text.minecraftlive.toggle_off");
        return new TranslatableComponent(key, onOff);
    }

    private Component recordButtonComponent() {
        return state.isRecording()
                ? new TranslatableComponent("text.minecraftlive.stop_record")
                : new TranslatableComponent("text.minecraftlive.start_record");
    }

    private Component hostSubViewComponent() {
        int count = state.roomState().getViewerCount();
        return hostSubChat
                ? new TranslatableComponent("text.minecraftlive.subview.chat")
                : new TranslatableComponent("text.minecraftlive.subview.roster", count);
    }

    private Component cameraModeComponent() {
        CameraMode mode = state.viewerSessionManager().cameraMode();
        String modeLabel = mode == CameraMode.FOLLOW_HOST
                ? ClientI18n.tr("text.minecraftlive.camera_follow")
                : ClientI18n.tr("text.minecraftlive.camera_free");
        return new TranslatableComponent("text.minecraftlive.camera_mode_button", modeLabel);
    }

    private Component replayCameraModeComponent() {
        CameraMode mode = state.replaySessionManager().cameraMode();
        String modeLabel = mode == CameraMode.FOLLOW_HOST
                ? ClientI18n.tr("text.minecraftlive.camera_follow")
                : ClientI18n.tr("text.minecraftlive.camera_free");
        return new TranslatableComponent("text.minecraftlive.camera_mode_button", modeLabel);
    }

    private Component replayPlayPauseComponent() {
        return state.replaySessionManager().isPaused()
                ? new TranslatableComponent("text.minecraftlive.replay.resume")
                : new TranslatableComponent("text.minecraftlive.replay.pause");
    }
}

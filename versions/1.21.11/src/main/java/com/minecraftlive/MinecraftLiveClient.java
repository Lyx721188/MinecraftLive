package com.minecraftlive;

import com.minecraftlive.host.HostSnapshotCollector;
import com.minecraftlive.state.MinecraftLiveClientState;
import com.minecraftlive.ui.HudOverlayRenderer;
import com.minecraftlive.ui.MinecraftLiveControlScreen;
import com.minecraftlive.viewer.Mc12111ClientBridge;
import com.minecraftlive.viewer.Mc12111ViewerAdapter;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

public final class MinecraftLiveClient implements ClientModInitializer {
    private static final HostSnapshotCollector HOST_COLLECTOR = new HostSnapshotCollector();
    private static final KeyMapping.Category KEY_CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("minecraftlive", "general"));

    private KeyMapping openPanelKey;
    private KeyMapping toggleCameraKey;
    private KeyMapping teleportHostKey;
    private KeyMapping toggleRecordKey;
    private KeyMapping replayPauseKey;

    public static HostSnapshotCollector hostCollector() {
        return HOST_COLLECTOR;
    }

    @Override
    public void onInitializeClient() {
        MinecraftLiveClientState state = MinecraftLiveClientState.getInstance();
        state.initialize(new Mc12111ClientBridge(), HOST_COLLECTOR, new Mc12111ViewerAdapter());

        openPanelKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.minecraftlive.open_panel",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_O,
                KEY_CATEGORY
        ));
        toggleCameraKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.minecraftlive.toggle_camera",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_V,
                KEY_CATEGORY
        ));
        teleportHostKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.minecraftlive.teleport_host",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_H,
                KEY_CATEGORY
        ));
        toggleRecordKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.minecraftlive.toggle_record",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_R,
                KEY_CATEGORY
        ));
        replayPauseKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.minecraftlive.replay_play_pause",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_P,
                KEY_CATEGORY
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openPanelKey.consumeClick()) {
                if (!(client.screen instanceof MinecraftLiveControlScreen)) {
                    client.setScreen(new MinecraftLiveControlScreen(client.screen));
                }
            }
            while (toggleCameraKey.consumeClick()) {
                if (state.viewerSessionManager().isConnected()) {
                    state.viewerSessionManager().toggleCameraMode();
                } else if (state.replaySessionManager().isPlaying()) {
                    state.replaySessionManager().toggleCameraMode();
                }
            }
            while (teleportHostKey.consumeClick()) {
                if (state.viewerSessionManager().isConnected()) {
                    state.viewerSessionManager().teleportToHost();
                } else if (state.replaySessionManager().isPlaying()) {
                    state.replaySessionManager().teleportToHost();
                }
            }
            while (toggleRecordKey.consumeClick()) {
                state.toggleRecording();
            }
            while (replayPauseKey.consumeClick()) {
                if (state.replaySessionManager().isPlaying()) {
                    state.replaySessionManager().togglePause();
                }
            }
            state.tick();
        });

        HudRenderCallback.EVENT.register(new HudOverlayRenderer());

        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (screen instanceof TitleScreen || screen instanceof PauseScreen) {
                int x = scaledWidth - 110;
                int y = 8;
                Button openPanel = Button.builder(Component.translatable("text.minecraftlive.button"), button ->
                        Minecraft.getInstance().setScreen(new MinecraftLiveControlScreen(screen))
                ).bounds(x, y, 102, 20).build();
                Screens.getButtons(screen).add(openPanel);
            }
        });
    }
}

package com.minecraftlive.ui;

import com.minecraftlive.state.MinecraftLiveClientState;
import com.minecraftlive.viewer.ReplaySessionManager;
import com.mojang.blaze3d.vertex.PoseStack;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiComponent;

import java.util.List;

public final class HudOverlayRenderer implements HudRenderCallback {
    @Override
    public void onHudRender(PoseStack poseStack, float tickDelta) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.options.hideGui) {
            return;
        }

        MinecraftLiveClientState state = MinecraftLiveClientState.getInstance();
        if (!state.shouldRenderHud()) {
            return;
        }

        List<MinecraftLiveClientState.HudLine> lines = state.hudLines();
        if (lines.isEmpty()) {
            return;
        }

        ReplaySessionManager replay = state.replaySessionManager();
        boolean showReplayBar = replay.isPlaying() && replay.durationMs() > 0L;

        int x = 8;
        int y = 8;
        int maxWidth = showReplayBar ? 132 : 0;
        for (MinecraftLiveClientState.HudLine line : lines) {
            maxWidth = Math.max(maxWidth, minecraft.font.width(line.text()));
        }

        int padding = 4;
        int barExtraHeight = showReplayBar ? 7 : 0;
        int boxHeight = lines.size() * 10 + padding * 2 - 2 + barExtraHeight;
        GuiComponent.fill(poseStack, x - padding, y - padding, x + maxWidth + padding, y - padding + boxHeight, 0x7A000000);

        for (MinecraftLiveClientState.HudLine line : lines) {
            GuiComponent.drawString(poseStack, minecraft.font, line.text(), x, y, colorForKind(line.kind()));
            y += 10;
        }

        if (showReplayBar) {
            int barY = y + 1;
            int barWidth = maxWidth;
            double ratio = Math.max(0.0, Math.min(1.0, (double) replay.positionMs() / (double) replay.durationMs()));
            int fillWidth = (int) Math.round(barWidth * ratio);
            GuiComponent.fill(poseStack, x, barY, x + barWidth, barY + 3, 0xFF334155);
            if (fillWidth > 0) {
                GuiComponent.fill(poseStack, x, barY, x + fillWidth, barY + 3, 0xFF38BDF8);
            }
        }
    }

    private static int colorForKind(MinecraftLiveClientState.HudLineKind kind) {
        switch (kind) {
            case TITLE:
                return 0xFF7DD3FC;
            case NORMAL:
                return 0xFFE6F2FF;
            case ACCENT:
                return 0xFF6EE7B7;
            case RECORDING:
                return 0xFFFCA5A5;
            case CHAT:
                return 0xFFFDE68A;
            case ERROR:
                return 0xFFFF6B6B;
            default:
                return 0xFFE6F2FF;
        }
    }
}

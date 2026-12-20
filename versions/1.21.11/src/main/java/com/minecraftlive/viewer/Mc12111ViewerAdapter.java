package com.minecraftlive.viewer;

import com.minecraftlive.client.bridge.McViewerWorldAdapter;
import com.minecraftlive.config.RoomConfig;
import com.minecraftlive.protocol.CameraState;
import com.minecraftlive.protocol.HostSnapshot;
import net.minecraft.client.Minecraft;

public final class Mc12111ViewerAdapter implements McViewerWorldAdapter {
    private final ViewerWorldBootstrapper worldBootstrapper = new ViewerWorldBootstrapper();
    private final ViewerWorldMirrorApplier worldMirrorApplier = new ViewerWorldMirrorApplier();
    private final MirroredPlayerManager mirroredPlayerManager = new MirroredPlayerManager();

    @Override
    public boolean isUsingTemporaryWorld() {
        return worldBootstrapper.isUsingTemporaryWorld();
    }

    @Override
    public boolean isWorldReady() {
        return worldBootstrapper.isWorldReady(Minecraft.getInstance());
    }

    @Override
    public boolean ensureWorldLoaded() {
        return worldBootstrapper.ensureWorldLoaded(Minecraft.getInstance());
    }

    @Override
    public String consumeBootstrapError() {
        return worldBootstrapper.consumeLastError();
    }

    @Override
    public void releaseTemporaryWorld() {
        worldBootstrapper.releaseTemporaryWorld(Minecraft.getInstance());
    }

    @Override
    public void tickCleanup() {
        worldBootstrapper.tickCleanup(Minecraft.getInstance());
    }

    @Override
    public void queueSnapshot(HostSnapshot snapshot) {
        worldMirrorApplier.queueSnapshot(snapshot);
    }

    @Override
    public void requestSeekReset() {
        mirroredPlayerManager.clear(Minecraft.getInstance());
        worldMirrorApplier.requestSeekReset();
    }

    @Override
    public void tickMirror() {
        worldMirrorApplier.tick(Minecraft.getInstance());
    }

    @Override
    public void applyClientEffects(HostSnapshot snapshot, boolean hideHostPlayer, RoomConfig config) {
        mirroredPlayerManager.applyClientEffects(Minecraft.getInstance(), snapshot, hideHostPlayer, config);
    }

    @Override
    public void setHideHostPlayer(boolean hideHostPlayer) {
        mirroredPlayerManager.setHideHostPlayer(hideHostPlayer);
    }

    @Override
    public void clearMirroredWorld() {
        Minecraft mc = Minecraft.getInstance();
        mirroredPlayerManager.clear(mc);
        mirroredPlayerManager.resetSkins();
        worldMirrorApplier.clear(mc);
    }

    @Override
    public void forceSpectator() {
        ViewerCameraHelper.forceSpectator(Minecraft.getInstance());
    }

    @Override
    public void applyCameraPose(CameraState camera, boolean syncServerPlayer, boolean forceSnap) {
        ViewerCameraHelper.applyCameraPose(Minecraft.getInstance(), worldMirrorApplier, camera, syncServerPlayer, forceSnap);
    }

    @Override
    public void repositionViewer(String dimensionKey, double x, double y, double z) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null) {
            mc.player.setPos(x, y, z);
            mc.player.setDeltaMovement(0.0, 0.0, 0.0);
            worldMirrorApplier.syncViewerServerPlayerPosition(
                    mc,
                    dimensionKey,
                    x,
                    y,
                    z,
                    mc.player.getYRot(),
                    mc.player.getXRot()
            );
        }
    }

    @Override
    public double[] currentPlayerPos() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null) {
            return null;
        }
        return new double[]{mc.player.getX(), mc.player.getY(), mc.player.getZ()};
    }

    @Override
    public String currentClientDimension() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null) {
            return mc.level.dimension().identifier().toString();
        }
        return "";
    }
}

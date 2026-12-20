package com.minecraftlive.viewer;

import com.minecraftlive.protocol.CameraState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.GameType;

final class ViewerCameraHelper {
    private static final double CAMERA_SNAP_DISTANCE_SQR = 16.0D * 16.0D;

    private ViewerCameraHelper() {
    }

    static void forceSpectator(Minecraft minecraft) {
        if (minecraft == null || minecraft.gameMode == null || minecraft.player == null) {
            return;
        }
        if (minecraft.gameMode.getPlayerMode() != GameType.SPECTATOR) {
            minecraft.gameMode.setLocalMode(GameType.SPECTATOR);
        }
        minecraft.player.getAbilities().flying = true;
        minecraft.player.getAbilities().mayfly = true;
        minecraft.player.setNoGravity(true);
    }

    static void applyCameraPose(
            Minecraft minecraft,
            ViewerWorldMirrorApplier worldMirrorApplier,
            CameraState camera,
            boolean syncServerPlayer,
            boolean forceSnap
    ) {
        LocalPlayer player = minecraft == null ? null : minecraft.player;
        if (player == null || camera == null) {
            return;
        }

        boolean snap = forceSnap
                || player.distanceToSqr(camera.getX(), camera.getY(), camera.getZ()) > CAMERA_SNAP_DISTANCE_SQR;
        if (snap) {
            player.setPos(camera.getX(), camera.getY(), camera.getZ());
            player.setYRot(camera.getYaw());
            player.setXRot(camera.getPitch());
            player.setYHeadRot(camera.getYaw());
            player.setYBodyRot(camera.getYaw());
        } else {
            double nx = Mth.lerp(0.45D, player.getX(), camera.getX());
            double ny = Mth.lerp(0.45D, player.getY(), camera.getY());
            double nz = Mth.lerp(0.45D, player.getZ(), camera.getZ());
            float nyaw = Mth.rotLerp(0.45F, player.getYRot(), camera.getYaw());
            float npitch = Mth.lerp(0.45F, player.getXRot(), camera.getPitch());
            player.setPos(nx, ny, nz);
            player.setYRot(nyaw);
            player.setXRot(npitch);
            player.setYHeadRot(nyaw);
            player.setYBodyRot(nyaw);
        }
        player.setDeltaMovement(0.0, 0.0, 0.0);

        if (syncServerPlayer && worldMirrorApplier != null) {
            worldMirrorApplier.syncViewerServerPlayerPosition(
                    minecraft,
                    camera.getDimensionKey(),
                    camera.getX(),
                    camera.getY(),
                    camera.getZ(),
                    camera.getYaw(),
                    camera.getPitch()
            );
        }
    }
}

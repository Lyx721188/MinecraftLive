package com.minecraftlive.mixin;

import com.minecraftlive.MinecraftLiveClient;
import com.minecraftlive.state.MinecraftLiveClientState;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @Inject(method = "setServerVerifiedBlockState", at = @At("TAIL"))
    private void minecraftlive$onServerVerifiedBlockState(BlockPos pos, BlockState state, int flags, CallbackInfo ci) {
        if (pos != null && MinecraftLiveClientState.getInstance().hostSessionManager().isHosting()) {
            MinecraftLiveClient.hostCollector().enqueueChangedBlock(pos.asLong());
        }
    }

    @Inject(method = "syncBlockState", at = @At("TAIL"))
    private void minecraftlive$onSyncBlockState(BlockPos pos, BlockState state, Vec3 playerPos, CallbackInfo ci) {
        if (pos != null && MinecraftLiveClientState.getInstance().hostSessionManager().isHosting()) {
            MinecraftLiveClient.hostCollector().enqueueChangedBlock(pos.asLong());
        }
    }
}

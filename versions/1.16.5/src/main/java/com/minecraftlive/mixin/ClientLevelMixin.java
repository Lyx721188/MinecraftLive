package com.minecraftlive.mixin;

import com.minecraftlive.MinecraftLiveClient;
import com.minecraftlive.state.MinecraftLiveClientState;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @Inject(method = "setKnownState", at = @At("TAIL"))
    private void minecraftlive$onSetKnownState(BlockPos pos, BlockState state, CallbackInfo ci) {
        if (pos != null && MinecraftLiveClientState.getInstance().hostSessionManager().isHosting()) {
            MinecraftLiveClient.hostCollector().enqueueChangedBlock(pos.asLong());
        }
    }
}

package com.minecraftlive.mixin;

import com.minecraftlive.MinecraftLiveClient;
import com.minecraftlive.state.MinecraftLiveClientState;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.function.Consumer;

@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCacheMixin {
    @Inject(method = "replaceWithPacketData", at = @At("RETURN"))
    private void minecraftlive$onChunkLoaded(
            int x,
            int z,
            FriendlyByteBuf buffer,
            Map<Heightmap.Types, long[]> heightmaps,
            Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> consumer,
            CallbackInfoReturnable<LevelChunk> cir
    ) {
        if (cir.getReturnValue() != null && MinecraftLiveClientState.getInstance().hostSessionManager().isHosting()) {
            MinecraftLiveClient.hostCollector().enqueueChunkLoaded(x, z);
        }
    }

    @Inject(method = "drop", at = @At("TAIL"))
    private void minecraftlive$onChunkUnloaded(ChunkPos pos, CallbackInfo ci) {
        if (pos != null && MinecraftLiveClientState.getInstance().hostSessionManager().isHosting()) {
            MinecraftLiveClient.hostCollector().enqueueChunkUnloaded(pos.x, pos.z);
        }
    }
}

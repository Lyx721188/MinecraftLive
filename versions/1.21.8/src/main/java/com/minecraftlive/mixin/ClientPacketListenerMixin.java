package com.minecraftlive.mixin;

import com.minecraftlive.MinecraftLiveClient;
import com.minecraftlive.state.MinecraftLiveClientState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Inject(method = "handleBlockEntityData", at = @At("TAIL"))
    private void minecraftlive$onBlockEntityData(ClientboundBlockEntityDataPacket packet, CallbackInfo ci) {
        if (packet != null && packet.getPos() != null
                && MinecraftLiveClientState.getInstance().hostSessionManager().isHosting()) {
            MinecraftLiveClient.hostCollector().enqueueBlockEntity(packet.getPos().asLong());
        }
    }

    @Inject(method = "handleBlockEvent", at = @At("TAIL"))
    private void minecraftlive$onBlockEvent(ClientboundBlockEventPacket packet, CallbackInfo ci) {
        if (packet != null && MinecraftLiveClientState.getInstance().hostSessionManager().isHosting()) {
            MinecraftLiveClient.hostCollector().enqueueBlockEvent(
                    packet.getPos(), packet.getBlock(), packet.getB0(), packet.getB1()
            );
        }
    }

    @Inject(method = "handleSoundEvent", at = @At("TAIL"))
    private void minecraftlive$onSoundEvent(ClientboundSoundPacket packet, CallbackInfo ci) {
        if (packet != null && MinecraftLiveClientState.getInstance().hostSessionManager().isHosting()) {
            MinecraftLiveClient.hostCollector().enqueueSound(packet);
        }
    }

    @Inject(method = "handleSoundEntityEvent", at = @At("TAIL"))
    private void minecraftlive$onSoundEntityEvent(ClientboundSoundEntityPacket packet, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (packet != null && mc != null && mc.level != null
                && MinecraftLiveClientState.getInstance().hostSessionManager().isHosting()) {
            MinecraftLiveClient.hostCollector().enqueueSoundEntity(mc.level, packet);
        }
    }

    @Inject(method = "handleParticleEvent", at = @At("TAIL"))
    private void minecraftlive$onParticleEvent(ClientboundLevelParticlesPacket packet, CallbackInfo ci) {
        if (packet != null && MinecraftLiveClientState.getInstance().hostSessionManager().isHosting()) {
            MinecraftLiveClient.hostCollector().enqueueParticle(packet);
        }
    }
}

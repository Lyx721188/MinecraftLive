package com.minecraftlive.viewer;

import com.google.common.collect.ImmutableMultimap;
import com.minecraftlive.config.RoomConfig;
import com.minecraftlive.protocol.EntitySync;
import com.minecraftlive.protocol.HostSnapshot;
import com.minecraftlive.protocol.ParticleSync;
import com.minecraftlive.protocol.PlayerSkinData;
import com.minecraftlive.protocol.SoundSync;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class MirroredPlayerManager {
    private final Map<UUID, PlayerSkinData> skinCache = new HashMap<>();
    private final Map<UUID, MirroredPlayerEntity> mirroredPlayers = new HashMap<>();

    private ClientLevel activeClientLevel;
    private UUID lastHostPlayerUuid;
    private int nextFakeEntityId = -1_000_000;

    public void resetSkins() {
        skinCache.clear();
    }

    public void clear(Minecraft minecraft) {
        if (activeClientLevel != null) {
            for (MirroredPlayerEntity entity : mirroredPlayers.values()) {
                activeClientLevel.removeEntity(entity.getId(), Entity.RemovalReason.DISCARDED);
            }
        }
        mirroredPlayers.clear();
        activeClientLevel = null;
        lastHostPlayerUuid = null;
    }

    public void setHideHostPlayer(boolean hide) {
        if (lastHostPlayerUuid == null) {
            return;
        }
        MirroredPlayerEntity host = mirroredPlayers.get(lastHostPlayerUuid);
        if (host != null && !host.isRemoved()) {
            host.setHiddenAsFollowedHost(hide);
        }
    }

    public void applyClientEffects(
            Minecraft minecraft,
            HostSnapshot snapshot,
            boolean hideHostPlayer,
            RoomConfig config
    ) {
        if (minecraft == null || minecraft.level == null || snapshot == null) {
            return;
        }
        ClientLevel level = minecraft.level;
        if (activeClientLevel != level) {
            clear(minecraft);
            activeClientLevel = level;
        }

        for (PlayerSkinData skin : snapshot.getPlayerSkins()) {
            skinCache.put(skin.getUuid(), skin);
        }

        syncPlayers(level, minecraft, snapshot, hideHostPlayer, config);
        if (config == null || config.syncSounds()) {
            playSounds(level, snapshot);
        }
        if (config == null || config.syncParticles()) {
            spawnParticles(level, snapshot);
        }
    }

    private void syncPlayers(
            ClientLevel level,
            Minecraft minecraft,
            HostSnapshot snapshot,
            boolean hideHostPlayer,
            RoomConfig config
    ) {
        int interpSteps = config == null ? 3 : Math.max(2, Math.min(5, (20 / Math.max(5, config.tickRate())) + 2));
        UUID localPlayerUuid = minecraft.player != null ? minecraft.player.getUUID() : null;

        Set<UUID> incomingPlayers = new HashSet<>();
        for (EntitySync sync : snapshot.getEntityDiffs()) {
            if (!"minecraft:player".equals(sync.getTypeKey())) {
                continue;
            }
            if (localPlayerUuid != null && localPlayerUuid.equals(sync.getUuid())) {
                continue;
            }
            incomingPlayers.add(sync.getUuid());

            boolean isHost = (sync.getFlags() & EntitySync.FLAG_HOST_PLAYER) != 0;
            if (isHost) {
                lastHostPlayerUuid = sync.getUuid();
            }
            boolean hide = isHost && hideHostPlayer;

            PlayerSkinData skinData = skinCache.get(sync.getUuid());
            boolean hasSkinTexture = skinData != null && !skinData.getTextureValue().isBlank();

            MirroredPlayerEntity entity = mirroredPlayers.get(sync.getUuid());
            if (entity == null || entity.isRemoved()) {
                String name = resolveName(sync, skinData);
                GameProfile profile = buildProfile(sync.getUuid(), name, skinData);
                entity = new MirroredPlayerEntity(level, profile, hasSkinTexture);
                entity.setId(nextFakeEntityId--);
                entity.snapTo(sync.getX(), sync.getY(), sync.getZ(), sync.getYaw(), sync.getPitch());
                level.addEntity(entity);
                mirroredPlayers.put(sync.getUuid(), entity);
            } else if (hasSkinTexture && !entity.hasAppliedSkinTexture()) {
                String name = resolveName(sync, skinData);
                GameProfile profile = buildProfile(sync.getUuid(), name, skinData);
                entity.updateProfileSkin(profile, true);
            }

            entity.applySync(sync, hide, interpSteps);
        }

        var iterator = mirroredPlayers.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (!incomingPlayers.contains(entry.getKey())) {
                level.removeEntity(entry.getValue().getId(), Entity.RemovalReason.DISCARDED);
                iterator.remove();
            }
        }
    }

    private void playSounds(ClientLevel level, HostSnapshot snapshot) {
        if (snapshot.getSounds().isEmpty()) {
            return;
        }
        SoundSource[] sources = SoundSource.values();
        for (SoundSync sound : snapshot.getSounds()) {
            Identifier id = Identifier.tryParse(sound.getSoundKey());
            if (id == null) continue;
            Optional<SoundEvent> eventOpt = BuiltInRegistries.SOUND_EVENT.getOptional(id);
            if (eventOpt.isEmpty()) continue;
            int sourceOrd = sound.getSourceOrdinal();
            SoundSource source = (sourceOrd >= 0 && sourceOrd < sources.length)
                    ? sources[sourceOrd]
                    : SoundSource.AMBIENT;
            level.playLocalSound(
                    sound.getX(),
                    sound.getY(),
                    sound.getZ(),
                    eventOpt.get(),
                    source,
                    sound.getVolume(),
                    sound.getPitch(),
                    false
            );
        }
    }

    private void spawnParticles(ClientLevel level, HostSnapshot snapshot) {
        if (snapshot.getParticles().isEmpty()) {
            return;
        }
        RandomSource random = level.getRandom();
        for (ParticleSync particle : snapshot.getParticles()) {
            Identifier id = Identifier.tryParse(particle.getParticleKey());
            if (id == null) continue;
            Optional<ParticleType<?>> typeOpt = BuiltInRegistries.PARTICLE_TYPE.getOptional(id);
            if (typeOpt.isEmpty() || !(typeOpt.get() instanceof SimpleParticleType simpleType)) {
                continue;
            }
            int count = Math.max(1, Math.min(32, particle.getCount()));
            for (int i = 0; i < count; i++) {
                double px = particle.getX() + (count > 1 ? random.nextGaussian() * particle.getDx() : 0.0);
                double py = particle.getY() + (count > 1 ? random.nextGaussian() * particle.getDy() : 0.0);
                double pz = particle.getZ() + (count > 1 ? random.nextGaussian() * particle.getDz() : 0.0);
                double vx = count > 1 ? random.nextGaussian() * particle.getSpeed() : particle.getDx();
                double vy = count > 1 ? random.nextGaussian() * particle.getSpeed() : particle.getDy();
                double vz = count > 1 ? random.nextGaussian() * particle.getSpeed() : particle.getDz();
                level.addParticle(simpleType, px, py, pz, vx, vy, vz);
            }
        }
    }

    private static String resolveName(EntitySync sync, PlayerSkinData skinData) {
        if (!sync.getDisplayName().isBlank()) {
            return sync.getDisplayName();
        }
        if (skinData != null && !skinData.getPlayerName().isBlank()) {
            return skinData.getPlayerName();
        }
        return "Player";
    }

    private static GameProfile buildProfile(UUID uuid, String name, PlayerSkinData skinData) {
        if (skinData != null && !skinData.getTextureValue().isBlank()) {
            String sig = skinData.getTextureSignature().isBlank() ? null : skinData.getTextureSignature();
            PropertyMap props = new PropertyMap(ImmutableMultimap.of("textures", new Property("textures", skinData.getTextureValue(), sig)));
            return new GameProfile(uuid, name, props);
        }
        return new GameProfile(uuid, name);
    }
}

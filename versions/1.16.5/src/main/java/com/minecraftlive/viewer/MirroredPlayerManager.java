package com.minecraftlive.viewer;

import com.minecraftlive.config.RoomConfig;
import com.minecraftlive.protocol.EntitySync;
import com.minecraftlive.protocol.HostSnapshot;
import com.minecraftlive.protocol.ParticleSync;
import com.minecraftlive.protocol.PlayerSkinData;
import com.minecraftlive.protocol.SoundSync;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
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
                activeClientLevel.removeEntity(entity.getId());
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
        if (host != null && !host.removed) {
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
            boolean hasSkinTexture = skinData != null && !isBlank(skinData.getTextureValue());

            MirroredPlayerEntity entity = mirroredPlayers.get(sync.getUuid());
            if (entity == null || entity.removed) {
                String name = resolveName(sync, skinData);
                GameProfile profile = buildProfile(sync.getUuid(), name, skinData);
                entity = new MirroredPlayerEntity(level, profile, hasSkinTexture);
                entity.setId(nextFakeEntityId--);
                entity.moveTo(sync.getX(), sync.getY(), sync.getZ(), sync.getYaw(), sync.getPitch());
                level.addPlayer(entity.getId(), entity);
                mirroredPlayers.put(sync.getUuid(), entity);
            } else if (hasSkinTexture && !entity.hasAppliedSkinTexture()) {
                String name = resolveName(sync, skinData);
                GameProfile profile = buildProfile(sync.getUuid(), name, skinData);
                entity.updateProfileSkin(profile, true);
            }

            entity.applySync(sync, hide, interpSteps);
        }

        Iterator<Map.Entry<UUID, MirroredPlayerEntity>> iterator = mirroredPlayers.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, MirroredPlayerEntity> entry = iterator.next();
            if (!incomingPlayers.contains(entry.getKey())) {
                level.removeEntity(entry.getValue().getId());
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
            ResourceLocation id = ResourceLocation.tryParse(sound.getSoundKey());
            if (id == null) continue;
            Optional<SoundEvent> eventOpt = Registry.SOUND_EVENT.getOptional(id);
            if (!eventOpt.isPresent()) continue;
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
        Random random = level.random;
        for (ParticleSync particle : snapshot.getParticles()) {
            ResourceLocation id = ResourceLocation.tryParse(particle.getParticleKey());
            if (id == null) continue;
            Optional<ParticleType<?>> typeOpt = Registry.PARTICLE_TYPE.getOptional(id);
            if (!typeOpt.isPresent() || !(typeOpt.get() instanceof SimpleParticleType)) {
                continue;
            }
            SimpleParticleType simpleType = (SimpleParticleType) typeOpt.get();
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

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String resolveName(EntitySync sync, PlayerSkinData skinData) {
        if (!isBlank(sync.getDisplayName())) {
            return sync.getDisplayName();
        }
        if (skinData != null && !isBlank(skinData.getPlayerName())) {
            return skinData.getPlayerName();
        }
        return "Player";
    }

    private static GameProfile buildProfile(UUID uuid, String name, PlayerSkinData skinData) {
        GameProfile profile = new GameProfile(uuid, name);
        if (skinData != null && !isBlank(skinData.getTextureValue())) {
            String sig = isBlank(skinData.getTextureSignature()) ? null : skinData.getTextureSignature();
            profile.getProperties().put("textures", new Property("textures", skinData.getTextureValue(), sig));
        }
        return profile;
    }
}

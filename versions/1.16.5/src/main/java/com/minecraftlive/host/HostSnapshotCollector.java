package com.minecraftlive.host;

import com.minecraftlive.client.bridge.McHostWorldAdapter;
import com.minecraftlive.config.RoomConfig;
import com.minecraftlive.protocol.BlockDiff;
import com.minecraftlive.protocol.BlockEntitySync;
import com.minecraftlive.protocol.BlockEventSync;
import com.minecraftlive.protocol.CameraState;
import com.minecraftlive.protocol.ChunkColumnData;
import com.minecraftlive.protocol.ChunkSectionCodec;
import com.minecraftlive.protocol.ChunkSectionData;
import com.minecraftlive.protocol.EntitySync;
import com.minecraftlive.protocol.EquipmentEntry;
import com.minecraftlive.protocol.HostSnapshot;
import com.minecraftlive.protocol.ParticleSync;
import com.minecraftlive.protocol.PlayerSkinData;
import com.minecraftlive.protocol.SoundSync;
import com.minecraftlive.protocol.WorldEnvironment;
import com.minecraftlive.relay.ChunkMath;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkBiomeContainer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

public final class HostSnapshotCollector implements McHostWorldAdapter {
    private static final int FULL_SYNC_CHUNKS_PER_TICK = 4;
    private static final int MAX_BLOCK_DIFFS_PER_TICK = 16_384;
    private static final int MAX_PENDING_BLOCK_CHANGES = 65_536;
    private static final int MAX_PENDING_BLOCK_ENTITIES = 4_096;
    private static final int MAX_PENDING_BLOCK_EVENTS = 128;
    private static final int MAX_PENDING_SOUNDS = 32;
    private static final int MAX_PENDING_PARTICLES = 64;
    private static final int MAX_BLOCK_ENTITY_NBT_BYTES = 16_384;
    private static final int MAX_ENTITY_DIFFS = 160;
    private static final double ENTITY_SYNC_RADIUS_SQR = 160.0D * 160.0D;

    private final AtomicLong sequence = new AtomicLong(0);
    private final LongOpenHashSet syncedChunks = new LongOpenHashSet();
    private final LongOpenHashSet dirtyChunkSet = new LongOpenHashSet();
    private final Deque<Long> dirtyChunkQueue = new ArrayDeque<>();

    private final LongOpenHashSet pendingBlockChanges = new LongOpenHashSet();
    private final LongOpenHashSet pendingBlockEntities = new LongOpenHashSet();
    private final List<BlockEventSync> pendingBlockEvents = new ArrayList<>();
    private final List<SoundSync> pendingSounds = new ArrayList<>();
    private final List<ParticleSync> pendingParticles = new ArrayList<>();
    private final Set<UUID> sentPlayerSkins = new HashSet<>();

    private final int[] sectionBlockScratch = new int[ChunkSectionCodec.SECTION_BLOCK_COUNT];
    private volatile boolean fullResyncRequested = false;
    private String lastDimension = "";

    public void requestFullResync() {
        fullResyncRequested = true;
    }

    public int syncedChunkCount() {
        return syncedChunks.size();
    }

    public void reset() {
        syncedChunks.clear();
        dirtyChunkSet.clear();
        dirtyChunkQueue.clear();
        sentPlayerSkins.clear();
        fullResyncRequested = false;
        lastDimension = "";
        synchronized (pendingBlockChanges) {
            pendingBlockChanges.clear();
        }
        synchronized (pendingBlockEntities) {
            pendingBlockEntities.clear();
        }
        synchronized (pendingBlockEvents) {
            pendingBlockEvents.clear();
        }
        synchronized (pendingSounds) {
            pendingSounds.clear();
        }
        synchronized (pendingParticles) {
            pendingParticles.clear();
        }
    }

    public void enqueueChangedBlock(long packedPos) {
        synchronized (pendingBlockChanges) {
            if (pendingBlockChanges.size() < MAX_PENDING_BLOCK_CHANGES) {
                pendingBlockChanges.add(packedPos);
            }
        }
    }

    public void enqueueChunkLoaded(int chunkX, int chunkZ) {
        long packed = ChunkMath.pack(chunkX, chunkZ);
        synchronized (dirtyChunkSet) {
            if (dirtyChunkSet.add(packed)) {
                dirtyChunkQueue.addLast(packed);
            }
        }
    }

    public void enqueueChunkUnloaded(int chunkX, int chunkZ) {
        long packed = ChunkMath.pack(chunkX, chunkZ);
        syncedChunks.remove(packed);
        synchronized (dirtyChunkSet) {
            dirtyChunkSet.remove(packed);
        }
    }

    public void enqueueBlockEntity(long packedPos) {
        synchronized (pendingBlockEntities) {
            if (pendingBlockEntities.size() < MAX_PENDING_BLOCK_ENTITIES) {
                pendingBlockEntities.add(packedPos);
            }
        }
    }

    public void enqueueBlockEvent(BlockPos pos, Block block, int b0, int b1) {
        if (pos == null || block == null) return;
        String key = Registry.BLOCK.getKey(block).toString();
        synchronized (pendingBlockEvents) {
            if (pendingBlockEvents.size() < MAX_PENDING_BLOCK_EVENTS) {
                pendingBlockEvents.add(new BlockEventSync(pos.asLong(), key, b0, b1));
            }
        }
    }

    public void enqueueSound(ClientboundSoundPacket packet) {
        if (packet == null) return;
        String soundKey = resolveSoundKey(packet.getSound());
        if (soundKey == null) return;
        synchronized (pendingSounds) {
            if (pendingSounds.size() < MAX_PENDING_SOUNDS) {
                pendingSounds.add(new SoundSync(
                        soundKey,
                        packet.getSource().ordinal(),
                        packet.getX(),
                        packet.getY(),
                        packet.getZ(),
                        packet.getVolume(),
                        packet.getPitch()
                ));
            }
        }
    }

    public void enqueueSoundEntity(ClientLevel level, ClientboundSoundEntityPacket packet) {
        if (level == null || packet == null) return;
        Entity entity = level.getEntity(packet.getId());
        if (entity == null) return;
        String soundKey = resolveSoundKey(packet.getSound());
        if (soundKey == null) return;
        synchronized (pendingSounds) {
            if (pendingSounds.size() < MAX_PENDING_SOUNDS) {
                pendingSounds.add(new SoundSync(
                        soundKey,
                        packet.getSource().ordinal(),
                        entity.getX(),
                        entity.getY(),
                        entity.getZ(),
                        packet.getVolume(),
                        packet.getPitch()
                ));
            }
        }
    }

    public void enqueueParticle(ClientboundLevelParticlesPacket packet) {
        if (packet == null || !(packet.getParticle() instanceof SimpleParticleType)) {
            return;
        }
        ResourceLocation id = Registry.PARTICLE_TYPE.getKey(packet.getParticle().getType());
        if (id == null) return;
        synchronized (pendingParticles) {
            if (pendingParticles.size() < MAX_PENDING_PARTICLES) {
                pendingParticles.add(new ParticleSync(
                        id.toString(),
                        packet.getX(),
                        packet.getY(),
                        packet.getZ(),
                        packet.getXDist(),
                        packet.getYDist(),
                        packet.getZDist(),
                        packet.getMaxSpeed(),
                        Math.max(1, Math.min(64, packet.getCount()))
                ));
            }
        }
    }

    @Override
    public HostSnapshot collect(RoomConfig config) {
        return collect(Minecraft.getInstance(), config);
    }

    public HostSnapshot collect(Minecraft minecraft, RoomConfig config) {
        LocalPlayer player = minecraft.player;
        ClientLevel level = minecraft.level;
        if (player == null || level == null) {
            return null;
        }

        String dimension = level.dimension().location().toString();
        boolean switchedDimension = !lastDimension.isEmpty() && !dimension.equals(lastDimension);
        if (switchedDimension || lastDimension.isEmpty()) {
            if (switchedDimension) {
                reset();
            }
            lastDimension = dimension;
        }

        int renderDistance = resolveRenderDistance(minecraft);
        int baseChunkX = Mth.floor(player.getX()) >> 4;
        int baseChunkZ = Mth.floor(player.getZ()) >> 4;

        LongOpenHashSet currentSet = new LongOpenHashSet((renderDistance * 2 + 1) * (renderDistance * 2 + 1) * 2);
        List<Long> newlyDiscovered = new ArrayList<>();
        for (int dx = -renderDistance; dx <= renderDistance; dx++) {
            for (int dz = -renderDistance; dz <= renderDistance; dz++) {
                int cx = baseChunkX + dx;
                int cz = baseChunkZ + dz;
                if (!level.hasChunk(cx, cz)) {
                    continue;
                }
                long packed = ChunkMath.pack(cx, cz);
                currentSet.add(packed);
                if (!syncedChunks.contains(packed)) {
                    newlyDiscovered.add(packed);
                }
            }
        }

        if (fullResyncRequested) {
            fullResyncRequested = false;
            syncedChunks.clear();
            sentPlayerSkins.clear();
            synchronized (dirtyChunkSet) {
                dirtyChunkSet.clear();
                dirtyChunkQueue.clear();
            }
            newlyDiscovered.clear();
            LongIterator it = currentSet.iterator();
            while (it.hasNext()) {
                newlyDiscovered.add(it.nextLong());
            }
        }

        syncedChunks.removeIf(chunk -> !currentSet.contains(chunk));

        if (!newlyDiscovered.isEmpty()) {
            sortChunksByDistance(newlyDiscovered, baseChunkX, baseChunkZ);
            synchronized (dirtyChunkSet) {
                for (Long chunkPos : newlyDiscovered) {
                    if (dirtyChunkSet.add(chunkPos.longValue())) {
                        dirtyChunkQueue.addLast(chunkPos);
                    }
                }
            }
        }

        List<ChunkColumnData> chunkColumns = new ArrayList<>(FULL_SYNC_CHUNKS_PER_TICK);
        List<BlockEntitySync> blockEntities = new ArrayList<>();
        LongOpenHashSet emittedColumnChunks = new LongOpenHashSet();

        collectDirtyChunkColumns(level, currentSet, config, chunkColumns, blockEntities, emittedColumnChunks);
        List<BlockDiff> blockDiffs = collectPendingBlockDiffs(level, currentSet, emittedColumnChunks);
        if (config.syncBlockEntities()) {
            collectPendingBlockEntities(level, currentSet, emittedColumnChunks, blockEntities);
        } else {
            clearPendingBlockEntities();
        }
        List<BlockEventSync> blockEvents = drainBlockEvents();
        List<SoundSync> sounds = config.syncSounds() ? drainSounds() : drainAndDiscard(pendingSounds);
        List<ParticleSync> particles = config.syncParticles() ? drainParticles() : drainAndDiscard(pendingParticles);

        List<EntitySync> entityDiffs = new ArrayList<>();
        List<PlayerSkinData> playerSkins = new ArrayList<>();
        collectEntities(level, player, entityDiffs, playerSkins);

        WorldEnvironment environment = new WorldEnvironment(
                level.getGameTime(),
                level.getDayTime(),
                level.getRainLevel(1.0F),
                level.getThunderLevel(1.0F)
        );
        CameraState camera = new CameraState(
                dimension,
                player.getX(),
                player.getY(),
                player.getZ(),
                player.yRot,
                player.xRot
        );

        long[] loadedChunkArray = currentSet.toLongArray();
        return new HostSnapshot(
                dimension,
                loadedChunkArray,
                chunkColumns,
                blockDiffs,
                blockEntities,
                blockEvents,
                entityDiffs,
                playerSkins,
                sounds,
                particles,
                environment,
                camera,
                sequence.incrementAndGet(),
                switchedDimension
        );
    }

    private void collectDirtyChunkColumns(
            ClientLevel level,
            LongOpenHashSet currentSet,
            RoomConfig config,
            List<ChunkColumnData> outColumns,
            List<BlockEntitySync> outBlockEntities,
            LongOpenHashSet emittedChunks
    ) {
        int captured = 0;
        while (captured < FULL_SYNC_CHUNKS_PER_TICK) {
            Long nextPacked;
            synchronized (dirtyChunkSet) {
                nextPacked = dirtyChunkQueue.pollFirst();
                if (nextPacked != null) {
                    dirtyChunkSet.remove(nextPacked.longValue());
                }
            }
            if (nextPacked == null) {
                break;
            }
            long chunkPos = nextPacked;
            if (!currentSet.contains(chunkPos)) {
                continue;
            }
            int cx = ChunkMath.unpackX(chunkPos);
            int cz = ChunkMath.unpackZ(chunkPos);
            if (!level.hasChunk(cx, cz)) {
                continue;
            }

            LevelChunk chunk = level.getChunk(cx, cz);
            ChunkColumnData column = encodeChunkColumn(level, chunk, chunkPos, config.syncBiomes());
            outColumns.add(column);
            emittedChunks.add(chunkPos);
            syncedChunks.add(chunkPos);

            if (config.syncBlockEntities()) {
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    BlockEntitySync synced = serializeBlockEntity(be);
                    if (synced != null) {
                        outBlockEntities.add(synced);
                    }
                }
            }
            captured++;
        }
    }

    private ChunkColumnData encodeChunkColumn(
            ClientLevel level,
            LevelChunk chunk,
            long chunkPos,
            boolean includeBiomes
    ) {
        LevelChunkSection[] sections = chunk.getSections();
        List<ChunkSectionData> encodedSections = new ArrayList<>();
        Registry<Biome> biomeReg = level.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY);
        ChunkBiomeContainer biomes = chunk.getBiomes();

        for (int idx = 0; idx < sections.length; idx++) {
            LevelChunkSection section = sections[idx];
            if (section == null || LevelChunkSection.isEmpty(section)) {
                continue;
            }

            int sectionY = idx;
            for (int ly = 0; ly < 16; ly++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int linear = (ly << 8) | (lz << 4) | lx;
                        sectionBlockScratch[linear] = Block.getId(section.getBlockState(lx, ly, lz));
                    }
                }
            }

            List<String> biomePalette = Collections.emptyList();
            byte[] biomeIndices = new byte[0];
            if (includeBiomes && biomes != null) {
                List<String> paletteList = new ArrayList<>(4);
                Map<String, Integer> paletteMap = new HashMap<>(8);
                byte[] indices = new byte[ChunkSectionCodec.BIOME_QUART_COUNT];
                int baseQy = sectionY << 2;
                for (int qy = 0; qy < 4; qy++) {
                    for (int qz = 0; qz < 4; qz++) {
                        for (int qx = 0; qx < 4; qx++) {
                            Biome biome = biomes.getNoiseBiome(qx, baseQy + qy, qz);
                            ResourceLocation keyId = biome != null ? biomeReg.getKey(biome) : null;
                            String key = keyId != null ? keyId.toString() : "minecraft:the_void";
                            Integer pIdx = paletteMap.get(key);
                            if (pIdx == null) {
                                pIdx = paletteList.size();
                                paletteList.add(key);
                                paletteMap.put(key, pIdx);
                            }
                            int qIdx = (qy << 4) | (qz << 2) | qx;
                            indices[qIdx] = pIdx.byteValue();
                        }
                    }
                }
                biomePalette = paletteList;
                biomeIndices = paletteList.size() <= 1 ? new byte[0] : indices;
            }

            encodedSections.add(ChunkSectionCodec.encodeBlockStates(
                    sectionY,
                    sectionBlockScratch,
                    biomePalette,
                    biomeIndices
            ));
        }

        return new ChunkColumnData(chunkPos, 0, encodedSections);
    }

    private List<BlockDiff> collectPendingBlockDiffs(
            ClientLevel level,
            LongOpenHashSet currentSet,
            LongOpenHashSet emittedColumnChunks
    ) {
        long[] positions;
        synchronized (pendingBlockChanges) {
            if (pendingBlockChanges.isEmpty()) {
                return Collections.emptyList();
            }
            positions = pendingBlockChanges.toLongArray();
            pendingBlockChanges.clear();
        }

        List<BlockDiff> diffs = new ArrayList<>(Math.min(positions.length, MAX_BLOCK_DIFFS_PER_TICK));
        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        for (long packedPos : positions) {
            if (diffs.size() >= MAX_BLOCK_DIFFS_PER_TICK) {
                break;
            }
            BlockPos decoded = BlockPos.of(packedPos);
            int x = decoded.getX();
            int y = decoded.getY();
            int z = decoded.getZ();
            long chunkPos = ChunkMath.pack(x >> 4, z >> 4);
            if (!currentSet.contains(chunkPos) || emittedColumnChunks.contains(chunkPos)) {
                continue;
            }
            if (!syncedChunks.contains(chunkPos) || !level.hasChunk(x >> 4, z >> 4)) {
                continue;
            }
            mutable.set(x, y, z);
            int stateId = Block.getId(level.getBlockState(mutable));
            diffs.add(new BlockDiff(packedPos, stateId));
        }
        return diffs;
    }

    private void clearPendingBlockEntities() {
        synchronized (pendingBlockEntities) {
            pendingBlockEntities.clear();
        }
    }

    private void collectPendingBlockEntities(
            ClientLevel level,
            LongOpenHashSet currentSet,
            LongOpenHashSet emittedColumnChunks,
            List<BlockEntitySync> out
    ) {
        long[] positions;
        synchronized (pendingBlockEntities) {
            if (pendingBlockEntities.isEmpty()) {
                return;
            }
            positions = pendingBlockEntities.toLongArray();
            pendingBlockEntities.clear();
        }

        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        for (long packedPos : positions) {
            BlockPos decoded = BlockPos.of(packedPos);
            int x = decoded.getX();
            int y = decoded.getY();
            int z = decoded.getZ();
            long chunkPos = ChunkMath.pack(x >> 4, z >> 4);
            if (!currentSet.contains(chunkPos) || emittedColumnChunks.contains(chunkPos)) {
                continue;
            }
            mutable.set(x, y, z);
            BlockEntity be = level.getBlockEntity(mutable);
            if (be == null) {
                out.add(new BlockEntitySync(packedPos, "", new byte[0]));
            } else {
                BlockEntitySync synced = serializeBlockEntity(be);
                if (synced != null) {
                    out.add(synced);
                }
            }
        }
    }

    private BlockEntitySync serializeBlockEntity(BlockEntity be) {
        ResourceLocation typeId = Registry.BLOCK_ENTITY_TYPE.getKey(be.getType());
        if (typeId == null) {
            return null;
        }
        CompoundTag tag = be.getUpdateTag();
        if (tag == null || tag.isEmpty()) {
            return null;
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(256);
            try (DataOutputStream dos = new DataOutputStream(baos)) {
                NbtIo.write(tag, dos);
            }
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_BLOCK_ENTITY_NBT_BYTES) {
                return null;
            }
            return new BlockEntitySync(be.getBlockPos().asLong(), typeId.toString(), bytes);
        } catch (IOException e) {
            return null;
        }
    }

    private void collectEntities(
            ClientLevel level,
            LocalPlayer hostPlayer,
            List<EntitySync> outEntities,
            List<PlayerSkinData> outSkins
    ) {
        Set<UUID> seen = new HashSet<>();
        outEntities.add(buildEntitySync(hostPlayer, true));
        seen.add(hostPlayer.getUUID());
        collectPlayerSkin(hostPlayer, outSkins);

        for (Entity entity : level.entitiesForRendering()) {
            if (outEntities.size() >= MAX_ENTITY_DIFFS) {
                break;
            }
            if (entity == null || !seen.add(entity.getUUID())) {
                continue;
            }
            if (entity.distanceToSqr(hostPlayer) > ENTITY_SYNC_RADIUS_SQR) {
                continue;
            }
            if (entity instanceof Player) {
                collectPlayerSkin((Player) entity, outSkins);
            }
            outEntities.add(buildEntitySync(entity, false));
        }
    }

    private EntitySync buildEntitySync(Entity entity, boolean isHostPlayer) {
        String typeKey = isHostPlayer || entity instanceof Player
                ? "minecraft:player"
                : Registry.ENTITY_TYPE.getKey(entity.getType()).toString();

        Vec3 vel = entity.getDeltaMovement();
        int flags = 0;
        if (isHostPlayer) flags |= EntitySync.FLAG_HOST_PLAYER;
        if (entity.isShiftKeyDown()) flags |= EntitySync.FLAG_SNEAKING;
        if (entity.isSprinting()) flags |= EntitySync.FLAG_SPRINTING;
        if (entity.isSwimming()) flags |= EntitySync.FLAG_SWIMMING;
        if (entity.isGlowing()) flags |= EntitySync.FLAG_GLOWING;
        if (entity.isInvisible()) flags |= EntitySync.FLAG_INVISIBLE;
        if (entity.isOnFire()) flags |= EntitySync.FLAG_ON_FIRE;

        float headYaw = entity.getYHeadRot();
        List<EquipmentEntry> equipment = Collections.emptyList();
        if (entity instanceof LivingEntity) {
            LivingEntity living = (LivingEntity) entity;
            if (living.isFallFlying()) {
                flags |= EntitySync.FLAG_FALL_FLYING;
            }
            if (living.swinging && living.swingTime <= 1) {
                flags |= (living.swingingArm == InteractionHand.OFF_HAND)
                        ? EntitySync.FLAG_SWING_OFF_HAND
                        : EntitySync.FLAG_SWING_MAIN_HAND;
            }
            equipment = collectEquipment(living);
        }

        String displayName = "";
        if (entity instanceof Player) {
            Player p = (Player) entity;
            GameProfile profile = p.getGameProfile();
            displayName = profile != null ? profile.getName() : p.getName().getString();
        } else if (entity.hasCustomName() && entity.getCustomName() != null) {
            displayName = entity.getCustomName().getString();
        }

        String carriedItemKey = "";
        if (entity instanceof ItemEntity) {
            ItemEntity itemEntity = (ItemEntity) entity;
            if (!itemEntity.getItem().isEmpty()) {
                carriedItemKey = Registry.ITEM.getKey(itemEntity.getItem().getItem()).toString();
            }
        }

        return new EntitySync(
                entity.getUUID(),
                typeKey,
                entity.getX(),
                entity.getY(),
                entity.getZ(),
                (float) vel.x,
                (float) vel.y,
                (float) vel.z,
                entity.yRot,
                entity.xRot,
                headYaw,
                entity.getPose().ordinal(),
                flags,
                displayName,
                equipment,
                carriedItemKey
        );
    }

    private List<EquipmentEntry> collectEquipment(LivingEntity living) {
        List<EquipmentEntry> entries = new ArrayList<>(6);
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack stack = living.getItemBySlot(slot);
            if (!stack.isEmpty()) {
                ResourceLocation id = Registry.ITEM.getKey(stack.getItem());
                entries.add(new EquipmentEntry(slot.ordinal(), id.toString(), stack.hasFoil()));
            }
        }
        return entries.isEmpty() ? Collections.emptyList() : entries;
    }

    private void collectPlayerSkin(Player player, List<PlayerSkinData> out) {
        UUID uuid = player.getUUID();
        if (!sentPlayerSkins.add(uuid)) {
            return;
        }
        GameProfile profile = player.getGameProfile();
        String playerName = profile != null ? profile.getName() : player.getName().getString();
        String texVal = "";
        String texSig = "";
        if (profile != null && profile.getProperties() != null) {
            for (Property prop : profile.getProperties().get("textures")) {
                if (prop != null && prop.getValue() != null && !prop.getValue().trim().isEmpty()) {
                    texVal = prop.getValue();
                    texSig = prop.getSignature() == null ? "" : prop.getSignature();
                    break;
                }
            }
        }
        out.add(new PlayerSkinData(uuid, playerName, texVal, texSig));
    }

    private List<BlockEventSync> drainBlockEvents() {
        synchronized (pendingBlockEvents) {
            if (pendingBlockEvents.isEmpty()) return Collections.emptyList();
            List<BlockEventSync> copy = new ArrayList<>(pendingBlockEvents);
            pendingBlockEvents.clear();
            return copy;
        }
    }

    private List<SoundSync> drainSounds() {
        synchronized (pendingSounds) {
            if (pendingSounds.isEmpty()) return Collections.emptyList();
            List<SoundSync> copy = new ArrayList<>(pendingSounds);
            pendingSounds.clear();
            return copy;
        }
    }

    private List<ParticleSync> drainParticles() {
        synchronized (pendingParticles) {
            if (pendingParticles.isEmpty()) return Collections.emptyList();
            List<ParticleSync> copy = new ArrayList<>(pendingParticles);
            pendingParticles.clear();
            return copy;
        }
    }

    private static <T> List<T> drainAndDiscard(List<T> list) {
        synchronized (list) {
            list.clear();
        }
        return Collections.emptyList();
    }

    private static String resolveSoundKey(SoundEvent sound) {
        if (sound == null) return null;
        ResourceLocation direct = Registry.SOUND_EVENT.getKey(sound);
        return direct == null ? null : direct.toString();
    }

    private void sortChunksByDistance(List<Long> chunks, final int centerChunkX, final int centerChunkZ) {
        Collections.sort(chunks, new Comparator<Long>() {
            @Override
            public int compare(Long a, Long b) {
                int ax = ChunkMath.unpackX(a);
                int az = ChunkMath.unpackZ(a);
                int bx = ChunkMath.unpackX(b);
                int bz = ChunkMath.unpackZ(b);
                int da = Math.abs(ax - centerChunkX) + Math.abs(az - centerChunkZ);
                int db = Math.abs(bx - centerChunkX) + Math.abs(bz - centerChunkZ);
                if (da != db) return Integer.compare(da, db);
                if (ax != bx) return Integer.compare(ax, bx);
                return Integer.compare(az, bz);
            }
        });
    }

    private int resolveRenderDistance(Minecraft minecraft) {
        return Math.max(2, Math.min(16, minecraft.options.renderDistance));
    }
}

package com.minecraftlive.viewer;

import com.minecraftlive.protocol.BlockDiff;
import com.minecraftlive.protocol.BlockEntitySync;
import com.minecraftlive.protocol.BlockEventSync;
import com.minecraftlive.protocol.ChunkColumnData;
import com.minecraftlive.protocol.ChunkSectionCodec;
import com.minecraftlive.protocol.ChunkSectionData;
import com.minecraftlive.protocol.EntitySync;
import com.minecraftlive.protocol.EquipmentEntry;
import com.minecraftlive.protocol.HostSnapshot;
import com.minecraftlive.protocol.WorldEnvironment;
import com.minecraftlive.relay.ChunkMath;
import com.minecraftlive.relay.RoomMirrorCache;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.TagValueInput;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class ViewerWorldMirrorApplier {
    private static final int MAX_CHUNKS_APPLIED_PER_TICK = 6;
    private static final int MAX_BLOCKS_APPLIED_PER_TICK = 24_576;
    private static final int MAX_BLOCK_ENTITIES_PER_TICK = 256;
    private static final long MAX_NBT_ACCOUNTER_BYTES = 65_536L;
    private static final int MIRROR_SET_BLOCK_FLAGS =
            Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
    private static final EnumSet<Heightmap.Types> CHUNK_HEIGHTMAPS = EnumSet.of(
            Heightmap.Types.MOTION_BLOCKING,
            Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
            Heightmap.Types.OCEAN_FLOOR,
            Heightmap.Types.WORLD_SURFACE
    );

    private final Set<UUID> managedEntityUuids = new HashSet<>();
    private final LongOpenHashSet appliedChunks = new LongOpenHashSet();
    private final LinkedHashMap<Long, ChunkColumnData> pendingChunks = new LinkedHashMap<>();
    private final LinkedHashMap<Long, Integer> pendingBlockUpdates = new LinkedHashMap<>();
    private final LinkedHashMap<Long, BlockEntitySync> pendingBlockEntities = new LinkedHashMap<>();
    private final List<BlockEventSync> pendingBlockEvents = new ArrayList<>();

    private HostSnapshot bufferedClientSnapshot;
    private String activeHostDimension = "";
    private ResourceKey<Level> activeTargetDimension;
    private long lastAppliedSequence = -1L;
    private float lastSyncedRain = -1.0F;
    private float lastSyncedThunder = -1.0F;
    private long lastSyncedDayTime = Long.MIN_VALUE;
    private volatile boolean pendingSeekReset = false;

    public void queueSnapshot(HostSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        if (bufferedClientSnapshot == null) {
            bufferedClientSnapshot = snapshot;
        } else {
            bufferedClientSnapshot = RoomMirrorCache.Companion.mergeSnapshots(bufferedClientSnapshot, snapshot);
        }
    }

    public void requestSeekReset() {
        bufferedClientSnapshot = null;
        pendingSeekReset = true;
    }

    public void tick(Minecraft minecraft) {
        if (minecraft == null || minecraft.level == null || minecraft.player == null) {
            return;
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            return;
        }

        HostSnapshot snapshotToApply = bufferedClientSnapshot;
        bufferedClientSnapshot = null;
        boolean doSeekReset = pendingSeekReset;
        pendingSeekReset = false;

        if (!doSeekReset
                && snapshotToApply == null
                && pendingChunks.isEmpty()
                && pendingBlockUpdates.isEmpty()
                && pendingBlockEntities.isEmpty()
                && pendingBlockEvents.isEmpty()) {
            return;
        }

        server.execute(() -> {
            if (doSeekReset) {
                resetStateOnServer(server);
            }
            if (snapshotToApply != null) {
                ingestSnapshotOnServer(server, snapshotToApply);
            }
            flushPendingWork(server);
        });
    }

    public void syncViewerServerPlayerPosition(
            Minecraft minecraft,
            String hostDimensionKey,
            double x,
            double y,
            double z,
            float yaw,
            float pitch
    ) {
        if (minecraft == null || minecraft.player == null) {
            return;
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            return;
        }
        UUID playerUuid = minecraft.player.getUUID();
        ResourceKey<Level> dimensionKey = parseDimensionKey(hostDimensionKey);
        server.execute(() -> {
            ServerPlayer serverPlayer = server.getPlayerList().getPlayer(playerUuid);
            if (serverPlayer == null) {
                return;
            }
            ServerLevel targetLevel = resolveTargetLevel(server, dimensionKey);
            if (targetLevel == null) {
                return;
            }
            serverPlayer.teleportTo(targetLevel, x, y, z, Set.of(), yaw, pitch, true);
        });
    }

    public void clear(Minecraft minecraft) {
        bufferedClientSnapshot = null;
        pendingSeekReset = false;
        lastAppliedSequence = -1L;
        activeHostDimension = "";
        lastSyncedRain = -1.0F;
        lastSyncedThunder = -1.0F;
        lastSyncedDayTime = Long.MIN_VALUE;

        final ResourceKey<Level> dimToClear = activeTargetDimension;
        activeTargetDimension = null;

        if (minecraft == null || minecraft.getSingleplayerServer() == null) {
            managedEntityUuids.clear();
            appliedChunks.clear();
            pendingChunks.clear();
            pendingBlockUpdates.clear();
            pendingBlockEntities.clear();
            pendingBlockEvents.clear();
            return;
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        server.execute(() -> {
            ServerLevel targetLevel = resolveTargetLevel(server, dimToClear);
            if (targetLevel != null) {
                clearEntitiesOnLevel(targetLevel);
            }
            managedEntityUuids.clear();
            appliedChunks.clear();
            pendingChunks.clear();
            pendingBlockUpdates.clear();
            pendingBlockEntities.clear();
            pendingBlockEvents.clear();
        });
    }

    private void resetStateOnServer(IntegratedServer server) {
        ServerLevel previousLevel = resolveTargetLevel(server, activeTargetDimension);
        if (previousLevel != null) {
            clearLevelMirror(previousLevel);
        }
        lastAppliedSequence = -1L;
        activeHostDimension = "";
        lastSyncedRain = -1.0F;
        lastSyncedThunder = -1.0F;
        lastSyncedDayTime = Long.MIN_VALUE;
    }

    private void ingestSnapshotOnServer(IntegratedServer server, HostSnapshot snapshot) {
        if (!snapshot.isKeyframe() && snapshot.getSequence() <= lastAppliedSequence
                && snapshot.getChunkColumns().isEmpty()
                && snapshot.getBlockDiffs().isEmpty()) {
            return;
        }
        lastAppliedSequence = snapshot.isKeyframe()
                ? snapshot.getSequence()
                : Math.max(lastAppliedSequence, snapshot.getSequence());

        ResourceKey<Level> previousDimension = activeTargetDimension;
        ResourceKey<Level> requestedDimension = parseDimensionKey(snapshot.getDimensionKey());
        ServerLevel targetLevel = resolveTargetLevel(server, requestedDimension);
        if (targetLevel == null) {
            return;
        }
        activeTargetDimension = targetLevel.dimension();

        boolean switchedDim = !activeHostDimension.isEmpty() && !activeHostDimension.equals(snapshot.getDimensionKey());
        if (switchedDim) {
            ServerLevel previousLevel = resolveTargetLevel(server, previousDimension);
            if (previousLevel != null) {
                clearLevelMirror(previousLevel);
            }
            if (previousLevel != targetLevel) {
                clearEntitiesOnLevel(targetLevel);
            }
            lastSyncedRain = -1.0F;
            lastSyncedThunder = -1.0F;
            lastSyncedDayTime = Long.MIN_VALUE;
        }
        activeHostDimension = snapshot.getDimensionKey();

        evictUnloadedChunks(targetLevel, snapshot.getLoadedChunkSet());

        for (ChunkColumnData column : snapshot.getChunkColumns()) {
            pendingChunks.put(column.getChunkPos(), column);
        }
        for (BlockDiff diff : snapshot.getBlockDiffs()) {
            pendingBlockUpdates.remove(diff.getBlockPos());
            pendingBlockUpdates.put(diff.getBlockPos(), diff.getBlockStateId());
        }
        for (BlockEntitySync be : snapshot.getBlockEntities()) {
            pendingBlockEntities.remove(be.getBlockPos());
            pendingBlockEntities.put(be.getBlockPos(), be);
        }
        if (!snapshot.getBlockEvents().isEmpty()) {
            pendingBlockEvents.addAll(snapshot.getBlockEvents());
        }

        syncEnvironment(targetLevel, snapshot.getEnvironment());
        applyEntityDiffs(targetLevel, snapshot);
    }

    private void clearLevelMirror(ServerLevel level) {
        pendingChunks.clear();
        pendingBlockUpdates.clear();
        pendingBlockEntities.clear();
        pendingBlockEvents.clear();

        if (!appliedChunks.isEmpty()) {
            var it = appliedChunks.longIterator();
            while (it.hasNext()) {
                clearChunkToAir(level, it.nextLong());
            }
            appliedChunks.clear();
        }
        clearEntitiesOnLevel(level);
    }

    private void clearEntitiesOnLevel(ServerLevel level) {
        for (UUID uuid : managedEntityUuids) {
            Entity existing = level.getEntity(uuid);
            if (existing != null) {
                existing.discard();
            }
        }
        managedEntityUuids.clear();
    }

    private void evictUnloadedChunks(ServerLevel level, long[] loadedChunks) {
        if (loadedChunks.length == 0 || (appliedChunks.isEmpty() && pendingChunks.isEmpty())) {
            return;
        }
        LongOpenHashSet loadedSet = new LongOpenHashSet(loadedChunks.length * 2);
        for (long chunkKey : loadedChunks) {
            loadedSet.add(chunkKey);
        }

        pendingChunks.keySet().removeIf(chunk -> !loadedSet.contains(chunk));
        pendingBlockUpdates.keySet().removeIf(pos -> !loadedSet.contains(ChunkMath.INSTANCE.blockPosToChunk(pos)));
        pendingBlockEntities.keySet().removeIf(pos -> !loadedSet.contains(ChunkMath.INSTANCE.blockPosToChunk(pos)));

        if (!appliedChunks.isEmpty()) {
            List<Long> toEvict = new ArrayList<>();
            var it = appliedChunks.longIterator();
            while (it.hasNext()) {
                long chunkPos = it.nextLong();
                if (!loadedSet.contains(chunkPos)) {
                    toEvict.add(chunkPos);
                }
            }
            for (Long chunkPos : toEvict) {
                appliedChunks.remove(chunkPos.longValue());
                clearChunkToAir(level, chunkPos);
            }
        }
    }

    private void flushPendingWork(IntegratedServer server) {
        ServerLevel targetLevel = resolveTargetLevel(server, activeTargetDimension);
        if (targetLevel == null) {
            pendingChunks.clear();
            pendingBlockUpdates.clear();
            pendingBlockEntities.clear();
            pendingBlockEvents.clear();
            return;
        }

        flushPendingChunks(server, targetLevel);
        flushPendingBlocks(targetLevel);
        flushPendingBlockEntities(targetLevel);
        flushPendingBlockEvents(targetLevel);
    }

    private void flushPendingChunks(IntegratedServer server, ServerLevel level) {
        if (pendingChunks.isEmpty()) {
            return;
        }
        int count = 0;
        Iterator<Map.Entry<Long, ChunkColumnData>> it = pendingChunks.entrySet().iterator();
        while (it.hasNext() && count < MAX_CHUNKS_APPLIED_PER_TICK) {
            Map.Entry<Long, ChunkColumnData> entry = it.next();
            it.remove();
            applyChunkColumn(server, level, entry.getValue());
            appliedChunks.add(entry.getKey().longValue());
            count++;
        }
    }

    private void applyChunkColumn(IntegratedServer server, ServerLevel level, ChunkColumnData column) {
        int chunkX = ChunkMath.INSTANCE.unpackX(column.getChunkPos());
        int chunkZ = ChunkMath.INSTANCE.unpackZ(column.getChunkPos());
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        LevelChunkSection[] sections = chunk.getSections();
        ThreadedLevelLightEngine lightEngine = level.getChunkSource().getLightEngine();

        Map<Integer, ChunkSectionData> incomingByY = new HashMap<>(column.getSections().size() * 2);
        for (ChunkSectionData sec : column.getSections()) {
            incomingByY.put(sec.getSectionY(), sec);
        }

        var biomeLookup = level.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> fallbackBiome = biomeLookup.getOrThrow(Biomes.THE_VOID);
        BlockState airState = Blocks.AIR.defaultBlockState();
        int lastStateId = 0;
        BlockState lastBlockState = airState;

        for (int idx = 0; idx < sections.length; idx++) {
            LevelChunkSection section = sections[idx];
            if (section == null) {
                continue;
            }
            int sectionY = level.getSectionYFromSectionIndex(idx);
            ChunkSectionData incoming = incomingByY.get(sectionY);
            if (incoming == null) {
                if (!section.hasOnlyAir()) {
                    for (int ly = 0; ly < 16; ly++) {
                        for (int lz = 0; lz < 16; lz++) {
                            for (int lx = 0; lx < 16; lx++) {
                                section.setBlockState(lx, ly, lz, airState, false);
                            }
                        }
                    }
                    section.recalcBlockCounts();
                }
                lightEngine.updateSectionStatus(SectionPos.of(chunkX, sectionY, chunkZ), true);
                continue;
            }

            int[] states;
            try {
                states = ChunkSectionCodec.decodeBlockStates(incoming);
            } catch (IOException e) {
                continue;
            }

            for (int ly = 0; ly < 16; ly++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int linear = (ly << 8) | (lz << 4) | lx;
                        int stateId = states[linear];
                        if (stateId != lastStateId) {
                            lastStateId = stateId;
                            BlockState resolved = stateId <= 0 ? airState : Block.stateById(stateId);
                            lastBlockState = (resolved.isAir() && stateId > 0) ? airState : resolved;
                        }
                        section.setBlockState(lx, ly, lz, lastBlockState, false);
                    }
                }
            }

            if (!incoming.getBiomePalette().isEmpty()) {
                applySectionBiomes(section, incoming, biomeLookup, fallbackBiome, chunkX, sectionY, chunkZ);
            }

            section.recalcBlockCounts();
            lightEngine.updateSectionStatus(SectionPos.of(chunkX, sectionY, chunkZ), section.hasOnlyAir());
        }

        Heightmap.primeHeightmaps(chunk, CHUNK_HEIGHTMAPS);
        chunk.markUnsaved();
        chunk.initializeLightSources();

        // Drain any queued BlockEntities for this chunk now so they travel inside ClientboundLevelChunkWithLightPacket
        List<Long> chunkBePositions = new ArrayList<>();
        for (Long packedPos : pendingBlockEntities.keySet()) {
            if (ChunkMath.INSTANCE.blockPosToChunk(packedPos) == column.getChunkPos()) {
                chunkBePositions.add(packedPos);
            }
        }
        for (Long packedPos : chunkBePositions) {
            BlockEntitySync beSync = pendingBlockEntities.remove(packedPos);
            if (beSync != null) {
                applyBlockEntity(level, beSync, false);
            }
        }

        lightEngine.setLightEnabled(chunk.getPos(), true);
        lightEngine.initializeLight(chunk, false)
                .thenCompose(c -> lightEngine.lightChunk(c, false))
                .whenCompleteAsync((litChunk, err) -> {
                    if (server.isRunning() && level.getChunkSource().hasChunk(chunkX, chunkZ)) {
                        sendChunkWithLightPacket(level, chunk);
                    }
                }, server);
    }

    private void applySectionBiomes(
            LevelChunkSection section,
            ChunkSectionData data,
            net.minecraft.core.HolderLookup.RegistryLookup<Biome> biomeLookup,
            Holder<Biome> fallbackBiome,
            int chunkX,
            int sectionY,
            int chunkZ
    ) {
        List<String> paletteKeys = data.getBiomePalette();
        List<Holder<Biome>> resolvedPalette = new ArrayList<>(paletteKeys.size());
        for (String key : paletteKeys) {
            ResourceLocation rl = ResourceLocation.tryParse(key);
            Holder<Biome> holder = fallbackBiome;
            if (rl != null) {
                Optional<Holder.Reference<Biome>> found = biomeLookup.get(ResourceKey.create(Registries.BIOME, rl));
                if (found.isPresent()) {
                    holder = found.get();
                }
            }
            resolvedPalette.add(holder);
        }
        if (resolvedPalette.isEmpty()) {
            return;
        }
        byte[] indices = data.getBiomeIndices();
        int baseQx = chunkX << 2;
        int baseQy = sectionY << 2;
        int baseQz = chunkZ << 2;
        section.fillBiomesFromNoise((qx, qy, qz, sampler) -> {
            if (resolvedPalette.size() == 1 || indices.length != ChunkSectionCodec.BIOME_QUART_COUNT) {
                return resolvedPalette.get(0);
            }
            int lx = (qx - baseQx) & 3;
            int ly = (qy - baseQy) & 3;
            int lz = (qz - baseQz) & 3;
            int linear = (ly << 4) | (lz << 2) | lx;
            int idx = indices[linear] & 0xFF;
            if (idx >= resolvedPalette.size()) {
                return resolvedPalette.get(0);
            }
            return resolvedPalette.get(idx);
        }, null, baseQx, baseQy, baseQz);
    }

    private void clearChunkToAir(ServerLevel level, long chunkPos) {
        int chunkX = ChunkMath.INSTANCE.unpackX(chunkPos);
        int chunkZ = ChunkMath.INSTANCE.unpackZ(chunkPos);
        if (!level.getChunkSource().hasChunk(chunkX, chunkZ)) {
            return;
        }
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        ThreadedLevelLightEngine lightEngine = level.getChunkSource().getLightEngine();
        BlockState airState = Blocks.AIR.defaultBlockState();
        LevelChunkSection[] sections = chunk.getSections();

        boolean modified = false;
        for (int idx = 0; idx < sections.length; idx++) {
            LevelChunkSection section = sections[idx];
            if (section == null || section.hasOnlyAir()) {
                continue;
            }
            for (int ly = 0; ly < 16; ly++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        section.setBlockState(lx, ly, lz, airState, false);
                    }
                }
            }
            section.recalcBlockCounts();
            int sectionY = level.getSectionYFromSectionIndex(idx);
            lightEngine.updateSectionStatus(SectionPos.of(chunkX, sectionY, chunkZ), true);
            modified = true;
        }
        if (modified) {
            for (BlockPos bePos : new ArrayList<>(chunk.getBlockEntitiesPos())) {
                chunk.removeBlockEntity(bePos);
            }
            Heightmap.primeHeightmaps(chunk, CHUNK_HEIGHTMAPS);
            chunk.markUnsaved();
            sendChunkWithLightPacket(level, chunk);
        }
    }

    private void sendChunkWithLightPacket(ServerLevel level, LevelChunk chunk) {
        List<ServerPlayer> players = level.players();
        if (players.isEmpty()) {
            return;
        }
        ClientboundLevelChunkWithLightPacket packet = new ClientboundLevelChunkWithLightPacket(
                chunk,
                level.getChunkSource().getLightEngine(),
                null,
                null
        );
        for (ServerPlayer player : players) {
            if (player.connection != null) {
                player.connection.send(packet);
            }
        }
    }

    private void flushPendingBlocks(ServerLevel level) {
        if (pendingBlockUpdates.isEmpty()) {
            return;
        }
        int applied = 0;

        Iterator<Map.Entry<Long, Integer>> iterator = pendingBlockUpdates.entrySet().iterator();
        while (iterator.hasNext() && applied < MAX_BLOCKS_APPLIED_PER_TICK) {
            Map.Entry<Long, Integer> entry = iterator.next();
            iterator.remove();

            long packedPos = entry.getKey();
            int stateId = entry.getValue();
            int y = ChunkMath.INSTANCE.unpackBlockY(packedPos);
            if (level.isOutsideBuildHeight(y)) {
                continue;
            }

            BlockPos pos = BlockPos.of(packedPos);
            BlockState targetState = stateId <= 0 ? Blocks.AIR.defaultBlockState() : Block.stateById(stateId);
            if (targetState.isAir() && stateId > 0) {
                targetState = Blocks.AIR.defaultBlockState();
            }

            BlockState current = level.getBlockState(pos);
            if (current != targetState) {
                level.setBlock(pos, targetState, MIRROR_SET_BLOCK_FLAGS);
                level.getChunkSource().blockChanged(pos);
            }
            applied++;
        }
    }

    private void flushPendingBlockEntities(ServerLevel level) {
        if (pendingBlockEntities.isEmpty()) {
            return;
        }
        int count = 0;
        Iterator<Map.Entry<Long, BlockEntitySync>> it = pendingBlockEntities.entrySet().iterator();
        while (it.hasNext() && count < MAX_BLOCK_ENTITIES_PER_TICK) {
            BlockEntitySync sync = it.next().getValue();
            it.remove();
            applyBlockEntity(level, sync, true);
            count++;
        }
    }

    private void applyBlockEntity(ServerLevel level, BlockEntitySync sync, boolean notifyClients) {
        BlockPos pos = BlockPos.of(sync.getBlockPos());
        if (sync.getNbtBytes().length == 0) {
            level.removeBlockEntity(pos);
            return;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            return;
        }
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(sync.getNbtBytes()))) {
            CompoundTag tag = NbtIo.read(dis, NbtAccounter.create(MAX_NBT_ACCOUNTER_BYTES));
            be.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), tag));
            be.setChanged();
            if (notifyClients) {
                BlockState state = level.getBlockState(pos);
                level.sendBlockUpdated(pos, state, state, 3);
            }
        } catch (Exception ignored) {
        }
    }

    private void flushPendingBlockEvents(ServerLevel level) {
        if (pendingBlockEvents.isEmpty()) {
            return;
        }
        for (BlockEventSync event : pendingBlockEvents) {
            ResourceLocation id = ResourceLocation.tryParse(event.getBlockKey());
            if (id == null) continue;
            Optional<Block> blockOpt = BuiltInRegistries.BLOCK.getOptional(id);
            if (blockOpt.isEmpty()) continue;
            level.blockEvent(BlockPos.of(event.getBlockPos()), blockOpt.get(), event.getB0(), event.getB1());
        }
        pendingBlockEvents.clear();
    }

    private void syncEnvironment(ServerLevel level, WorldEnvironment env) {
        long dayTime = env.getDayTime();
        if (lastSyncedDayTime == Long.MIN_VALUE || Math.abs(dayTime - lastSyncedDayTime) >= 20L) {
            lastSyncedDayTime = dayTime;
            level.setDayTime(dayTime);
            ClientboundSetTimePacket timePacket = new ClientboundSetTimePacket(env.getGameTime(), dayTime, false);
            for (ServerPlayer player : level.players()) {
                if (player.connection != null) {
                    player.connection.send(timePacket);
                }
            }
        }

        float rain = env.getRainLevel();
        if (lastSyncedRain < 0.0F || Math.abs(rain - lastSyncedRain) > 0.02F) {
            boolean wasRaining = lastSyncedRain > 0.1F;
            boolean isRaining = rain > 0.1F;
            lastSyncedRain = rain;
            level.setRainLevel(rain);
            for (ServerPlayer player : level.players()) {
                if (player.connection != null) {
                    if (wasRaining != isRaining) {
                        player.connection.send(new ClientboundGameEventPacket(
                                isRaining ? ClientboundGameEventPacket.START_RAINING : ClientboundGameEventPacket.STOP_RAINING,
                                0.0F
                        ));
                    }
                    player.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.RAIN_LEVEL_CHANGE, rain));
                }
            }
        }

        float thunder = env.getThunderLevel();
        if (lastSyncedThunder < 0.0F || Math.abs(thunder - lastSyncedThunder) > 0.02F) {
            lastSyncedThunder = thunder;
            level.setThunderLevel(thunder);
            for (ServerPlayer player : level.players()) {
                if (player.connection != null) {
                    player.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE, thunder));
                }
            }
        }
    }

    private void applyEntityDiffs(ServerLevel level, HostSnapshot snapshot) {
        Set<UUID> incoming = new HashSet<>();
        for (EntitySync diff : snapshot.getEntityDiffs()) {
            if ("minecraft:player".equals(diff.getTypeKey())) {
                continue;
            }
            incoming.add(diff.getUuid());
            upsertMirroredEntity(level, diff);
        }

        Set<UUID> toRemove = new HashSet<>(managedEntityUuids);
        toRemove.removeAll(incoming);
        for (UUID uuid : toRemove) {
            Entity existing = level.getEntity(uuid);
            if (existing != null) {
                existing.discard();
            }
            managedEntityUuids.remove(uuid);
        }
    }

    private void upsertMirroredEntity(ServerLevel level, EntitySync diff) {
        if (level.getPlayerByUUID(diff.getUuid()) != null) {
            return;
        }

        Entity entity = level.getEntity(diff.getUuid());
        if (entity == null) {
            entity = createMirroredEntity(level, diff);
            if (entity == null) {
                return;
            }
            entity.setUUID(diff.getUuid());
            entity.snapTo(diff.getX(), diff.getY(), diff.getZ(), diff.getYaw(), diff.getPitch());
            level.addFreshEntity(entity);
        } else if (entity.distanceToSqr(diff.getX(), diff.getY(), diff.getZ()) > 64.0D) {
            entity.snapTo(diff.getX(), diff.getY(), diff.getZ(), diff.getYaw(), diff.getPitch());
        } else {
            entity.setPos(diff.getX(), diff.getY(), diff.getZ());
            entity.setYRot(diff.getYaw());
            entity.setXRot(diff.getPitch());
        }

        entity.setYHeadRot(diff.getHeadYaw());
        entity.setYBodyRot(diff.getYaw());
        entity.setDeltaMovement(0.0, 0.0, 0.0);
        entity.setNoGravity(true);
        entity.setInvulnerable(true);
        entity.setSilent(true);

        int flags = diff.getFlags();
        entity.setShiftKeyDown((flags & EntitySync.FLAG_SNEAKING) != 0);
        entity.setSprinting((flags & EntitySync.FLAG_SPRINTING) != 0);
        entity.setSwimming((flags & EntitySync.FLAG_SWIMMING) != 0);
        entity.setGlowingTag((flags & EntitySync.FLAG_GLOWING) != 0);
        entity.setInvisible((flags & EntitySync.FLAG_INVISIBLE) != 0);
        entity.setSharedFlagOnFire((flags & EntitySync.FLAG_ON_FIRE) != 0);

        Pose[] poses = Pose.values();
        int poseOrd = diff.getPoseOrdinal();
        if (poseOrd >= 0 && poseOrd < poses.length) {
            entity.setPose(poses[poseOrd]);
        }

        if (!diff.getDisplayName().isBlank()) {
            entity.setCustomName(Component.literal(diff.getDisplayName()));
            entity.setCustomNameVisible(true);
        }

        if (entity instanceof Mob mob) {
            mob.setNoAi(true);
        }

        if (entity instanceof LivingEntity living) {
            applyEquipment(living, diff.getEquipment());
            if ((flags & EntitySync.FLAG_SWING_MAIN_HAND) != 0) {
                living.swing(InteractionHand.MAIN_HAND, true);
            } else if ((flags & EntitySync.FLAG_SWING_OFF_HAND) != 0) {
                living.swing(InteractionHand.OFF_HAND, true);
            }
        }

        if (entity instanceof ItemEntity itemEntity && !diff.getCarriedItemKey().isBlank()) {
            itemEntity.setUnlimitedLifetime();
            ItemStack itemStack = createDisplayStack(diff.getCarriedItemKey(), false);
            if (!itemStack.isEmpty()) {
                itemEntity.setItem(itemStack);
            }
        }

        managedEntityUuids.add(diff.getUuid());
    }

    private static void applyEquipment(LivingEntity living, List<EquipmentEntry> entries) {
        EnumSet<EquipmentSlot> present = EnumSet.noneOf(EquipmentSlot.class);
        EquipmentSlot[] slots = EquipmentSlot.values();
        for (EquipmentEntry entry : entries) {
            int ord = entry.getSlotOrdinal();
            if (ord < 0 || ord >= slots.length) continue;
            EquipmentSlot slot = slots[ord];
            present.add(slot);
            living.setItemSlot(slot, createDisplayStack(entry.getItemKey(), entry.getEnchanted()));
        }
        for (EquipmentSlot slot : slots) {
            if (!present.contains(slot) && !living.getItemBySlot(slot).isEmpty()) {
                living.setItemSlot(slot, ItemStack.EMPTY);
            }
        }
    }

    private static ItemStack createDisplayStack(String itemKey, boolean enchanted) {
        if (itemKey == null || itemKey.isBlank()) {
            return ItemStack.EMPTY;
        }
        ResourceLocation id = ResourceLocation.tryParse(itemKey);
        if (id == null) {
            return ItemStack.EMPTY;
        }
        Optional<Item> itemOpt = BuiltInRegistries.ITEM.getOptional(id);
        if (itemOpt.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = itemOpt.get().getDefaultInstance();
        if (enchanted && !stack.isEmpty()) {
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
        }
        return stack;
    }

    private Entity createMirroredEntity(ServerLevel level, EntitySync diff) {
        Optional<EntityType<?>> type = EntityType.byString(diff.getTypeKey());
        if (type.isEmpty() || type.get() == EntityType.PLAYER) {
            return null;
        }
        return type.get().create(level, EntitySpawnReason.LOAD);
    }

    private ServerLevel resolveTargetLevel(IntegratedServer server, ResourceKey<Level> dimensionKey) {
        if (dimensionKey != null) {
            ServerLevel exact = server.getLevel(dimensionKey);
            if (exact != null) {
                return exact;
            }
        }
        return server.overworld();
    }

    private ResourceKey<Level> parseDimensionKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        ResourceLocation id = ResourceLocation.tryParse(raw);
        if (id == null) {
            return null;
        }
        return ResourceKey.create(Registries.DIMENSION, id);
    }
}

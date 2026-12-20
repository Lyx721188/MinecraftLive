package com.minecraftlive.relay

import com.minecraftlive.protocol.BlockDiff
import com.minecraftlive.protocol.BlockEntitySync
import com.minecraftlive.protocol.CameraState
import com.minecraftlive.protocol.ChunkColumnData
import com.minecraftlive.protocol.ChunkSectionCodec
import com.minecraftlive.protocol.EntitySync
import com.minecraftlive.protocol.HostSnapshot
import com.minecraftlive.protocol.PlayerSkinData
import com.minecraftlive.protocol.SoundSync
import com.minecraftlive.protocol.WorldEnvironment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class BoundaryEnforcerTest {
    @Test
    fun `detects in-range and finds nearest chunk`() {
        val cache = RoomMirrorCache()
        val chunks = longArrayOf(
            ChunkMath.pack(0, 0),
            ChunkMath.pack(2, 2),
        )
        cache.applySnapshot(
            HostSnapshot(
                dimensionKey = "minecraft:overworld",
                loadedChunkSet = chunks,
                chunkColumns = emptyList(),
                blockDiffs = emptyList(),
                blockEntities = emptyList(),
                blockEvents = emptyList(),
                entityDiffs = emptyList(),
                playerSkins = emptyList(),
                sounds = emptyList(),
                particles = emptyList(),
                environment = WorldEnvironment(),
                playerCamera = CameraState("minecraft:overworld", 0.0, 64.0, 0.0, 0f, 0f),
                sequence = 1L,
            ),
        )

        assertTrue(cache.isInLoadedRange(8.0, 8.0))
        assertFalse(cache.isInLoadedRange(80.0, 80.0))

        val nearest = cache.nearestLoadedChunk(35.0, 35.0)
        assertNotNull(nearest)
        assertEquals(Pair(2, 2), nearest)
    }

    @Test
    fun `unpacks positive and negative block positions and maps to chunk`() {
        val pos1 = ChunkMath.packBlockPos(17, 64, -33)
        assertEquals(17, ChunkMath.unpackBlockX(pos1))
        assertEquals(64, ChunkMath.unpackBlockY(pos1))
        assertEquals(-33, ChunkMath.unpackBlockZ(pos1))
        assertEquals(ChunkMath.pack(1, -3), ChunkMath.blockPosToChunk(pos1))
        assertEquals(4, ChunkMath.blockYToSectionY(64))

        val pos2 = ChunkMath.packBlockPos(-1, -64, -16)
        assertEquals(-1, ChunkMath.unpackBlockX(pos2))
        assertEquals(-64, ChunkMath.unpackBlockY(pos2))
        assertEquals(-16, ChunkMath.unpackBlockZ(pos2))
        assertEquals(ChunkMath.pack(-1, -1), ChunkMath.blockPosToChunk(pos2))
        assertEquals(-4, ChunkMath.blockYToSectionY(-64))
    }

    @Test
    fun `caches chunk columns overlays block entities skins and resets on dimension switch`() {
        val cache = RoomMirrorCache()
        val chunk0 = ChunkMath.pack(0, 0)
        val chunk1 = ChunkMath.pack(1, 0)
        val blockA = ChunkMath.packBlockPos(2, 64, 2)
        val blockB = ChunkMath.packBlockPos(20, 70, 4)
        val hostId = UUID.randomUUID()

        val secBlocks = IntArray(ChunkSectionCodec.SECTION_BLOCK_COUNT)
        secBlocks[ChunkSectionCodec.localIndex(2, 0, 2)] = 10
        val column0 = ChunkColumnData(chunk0, -4, listOf(ChunkSectionCodec.encodeBlockStates(4, secBlocks)))

        cache.applySnapshot(
            HostSnapshot(
                dimensionKey = "minecraft:overworld",
                loadedChunkSet = longArrayOf(chunk0, chunk1),
                chunkColumns = listOf(column0),
                blockDiffs = listOf(BlockDiff(blockB, 25)),
                blockEntities = listOf(
                    BlockEntitySync(blockA, "minecraft:sign", byteArrayOf(1, 2, 3)),
                    BlockEntitySync(blockB, "minecraft:chest", byteArrayOf(4, 5, 6)),
                ),
                blockEvents = emptyList(),
                entityDiffs = listOf(
                    EntitySync(hostId, "minecraft:player", 2.0, 65.0, 2.0, 0f, 0f, 0f, 0f, 0f, 0f, 0, 1, "Host", emptyList())
                ),
                playerSkins = listOf(PlayerSkinData(hostId, "Host", "texVal", "texSig")),
                sounds = emptyList(),
                particles = emptyList(),
                environment = WorldEnvironment(100L, 6000L, 0f, 0f),
                playerCamera = CameraState("minecraft:overworld", 2.0, 64.0, 2.0, 0f, 0f),
                sequence = 1L,
            ),
        )
        assertEquals(2, cache.totalCachedBlocks())
        assertEquals(10, cache.cachedBlockState(blockA))
        assertEquals(25, cache.cachedBlockState(blockB))
        assertEquals(2, cache.cachedBlockEntityCount())

        // Remove blockA via delta and unload chunk1
        cache.applySnapshot(
            HostSnapshot(
                dimensionKey = "minecraft:overworld",
                loadedChunkSet = longArrayOf(chunk0),
                chunkColumns = emptyList(),
                blockDiffs = listOf(BlockDiff(blockA, 0)),
                blockEntities = emptyList(),
                blockEvents = emptyList(),
                entityDiffs = emptyList(),
                playerSkins = emptyList(),
                sounds = emptyList(),
                particles = emptyList(),
                environment = WorldEnvironment(101L, 6001L, 0f, 0f),
                playerCamera = CameraState("minecraft:overworld", 2.0, 64.0, 2.0, 0f, 0f),
                sequence = 2L,
            ),
        )
        assertEquals(0, cache.totalCachedBlocks())
        assertNull(cache.cachedBlockState(blockA))
        assertNull(cache.cachedBlockState(blockB))
        assertEquals(1, cache.cachedBlockEntityCount())

        // Place new block in chunk0 and verify bootstrap compacts it cleanly
        cache.applySnapshot(
            HostSnapshot(
                dimensionKey = "minecraft:overworld",
                loadedChunkSet = longArrayOf(chunk0),
                chunkColumns = emptyList(),
                blockDiffs = listOf(BlockDiff(blockA, 42)),
                blockEntities = emptyList(),
                blockEvents = emptyList(),
                entityDiffs = emptyList(),
                playerSkins = emptyList(),
                sounds = emptyList(),
                particles = emptyList(),
                environment = WorldEnvironment(102L, 6002L, 0f, 0f),
                playerCamera = CameraState("minecraft:overworld", 2.0, 64.0, 2.0, 0f, 0f),
                sequence = 3L,
            ),
        )
        val overworldBootstrap = cache.buildBootstrapSnapshots()
        assertEquals(1, overworldBootstrap.size)
        assertTrue(overworldBootstrap[0].isKeyframe)
        assertEquals(1, overworldBootstrap[0].chunkColumns.size)
        assertEquals(1, overworldBootstrap[0].playerSkins.size)
        assertEquals(42, cache.cachedBlockState(blockA))

        // Dimension switch resets world blocks & block entities
        val netherPos = ChunkMath.packBlockPos(5, 80, 5)
        cache.applySnapshot(
            HostSnapshot(
                dimensionKey = "minecraft:the_nether",
                loadedChunkSet = longArrayOf(chunk0),
                chunkColumns = emptyList(),
                blockDiffs = listOf(BlockDiff(netherPos, 99)),
                blockEntities = emptyList(),
                blockEvents = emptyList(),
                entityDiffs = emptyList(),
                playerSkins = emptyList(),
                sounds = emptyList(),
                particles = emptyList(),
                environment = WorldEnvironment(200L, 6000L, 0f, 0f),
                playerCamera = CameraState("minecraft:the_nether", 5.0, 80.0, 5.0, 0f, 0f),
                sequence = 4L,
            ),
        )
        assertEquals(1, cache.totalCachedBlocks())
        assertNull(cache.cachedBlockState(blockA))
        assertEquals(99, cache.cachedBlockState(netherPos))
        assertEquals(0, cache.cachedBlockEntityCount())
    }

    @Test
    fun `merges snapshots without dropping intermediate diffs or transient sounds`() {
        val pos1 = ChunkMath.packBlockPos(1, 64, 1)
        val pos2 = ChunkMath.packBlockPos(2, 64, 2)
        val s1 = HostSnapshot(
            dimensionKey = "minecraft:overworld",
            loadedChunkSet = longArrayOf(ChunkMath.pack(0, 0)),
            chunkColumns = emptyList(),
            blockDiffs = listOf(BlockDiff(pos1, 10), BlockDiff(pos2, 20)),
            blockEntities = emptyList(),
            blockEvents = emptyList(),
            entityDiffs = emptyList(),
            playerSkins = emptyList(),
            sounds = listOf(SoundSync("minecraft:block.stone.break", 4, 1.0, 64.0, 1.0, 1f, 1f)),
            particles = emptyList(),
            environment = WorldEnvironment(1L, 1000L, 0f, 0f),
            playerCamera = CameraState("minecraft:overworld", 0.0, 64.0, 0.0, 0f, 0f),
            sequence = 1L,
        )
        val s2 = HostSnapshot(
            dimensionKey = "minecraft:overworld",
            loadedChunkSet = longArrayOf(ChunkMath.pack(0, 0)),
            chunkColumns = emptyList(),
            blockDiffs = listOf(BlockDiff(pos2, 99)),
            blockEntities = emptyList(),
            blockEvents = emptyList(),
            entityDiffs = emptyList(),
            playerSkins = emptyList(),
            sounds = listOf(SoundSync("minecraft:block.stone.place", 4, 2.0, 64.0, 2.0, 1f, 1f)),
            particles = emptyList(),
            environment = WorldEnvironment(2L, 1001L, 0.5f, 0f),
            playerCamera = CameraState("minecraft:overworld", 5.0, 65.0, 5.0, 45f, 0f),
            sequence = 2L,
        )

        val merged = RoomMirrorCache.mergeSnapshots(s1, s2)
        assertEquals(2L, merged.sequence)
        assertEquals(listOf(BlockDiff(pos1, 10), BlockDiff(pos2, 99)), merged.blockDiffs)
        assertEquals(2, merged.sounds.size)
        assertEquals(0.5f, merged.environment.rainLevel)
        assertEquals(5.0, merged.playerCamera.x)
    }
}

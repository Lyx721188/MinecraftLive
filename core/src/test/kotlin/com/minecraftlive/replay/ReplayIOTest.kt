package com.minecraftlive.replay

import com.minecraftlive.protocol.BlockDiff
import com.minecraftlive.protocol.CameraState
import com.minecraftlive.protocol.ChatMessage
import com.minecraftlive.protocol.ChatSenderRole
import com.minecraftlive.protocol.ChunkColumnData
import com.minecraftlive.protocol.ChunkSectionCodec
import com.minecraftlive.protocol.HostSnapshot
import com.minecraftlive.protocol.WorldEnvironment
import com.minecraftlive.relay.ChunkMath
import com.minecraftlive.relay.RoomMirrorCache
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class ReplayIOTest {
    @Test
    fun `writes inspects advances and seeks mclive recording across keyframes and dimensions`(@TempDir tempDir: Path) {
        val replayFile = tempDir.resolve("session.mclive")
        val chunk0 = ChunkMath.pack(0, 0)
        val posA = ChunkMath.packBlockPos(2, 64, 2)
        val posB = ChunkMath.packBlockPos(3, 64, 3)

        val secBlocks = IntArray(ChunkSectionCodec.SECTION_BLOCK_COUNT)
        secBlocks[ChunkSectionCodec.localIndex(2, 0, 2)] = 15
        val col0 = ChunkColumnData(chunk0, -4, listOf(ChunkSectionCodec.encodeBlockStates(4, secBlocks)))

        val writer = ReplayWriter(
            outputPath = replayFile,
            hostName = "HostPlayer",
            initialDimension = "minecraft:overworld",
            keyframeIntervalMs = 25L,
        )

        writer.recordSnapshot(
            HostSnapshot(
                dimensionKey = "minecraft:overworld",
                loadedChunkSet = longArrayOf(chunk0),
                chunkColumns = listOf(col0),
                blockDiffs = emptyList(),
                blockEntities = emptyList(),
                blockEvents = emptyList(),
                entityDiffs = emptyList(),
                playerSkins = emptyList(),
                sounds = emptyList(),
                particles = emptyList(),
                environment = WorldEnvironment(10L, 6000L, 0f, 0f),
                playerCamera = CameraState("minecraft:overworld", 2.0, 65.0, 2.0, 0f, 0f),
                sequence = 1L,
            )
        )
        writer.recordChat(ChatMessage(UUID.randomUUID(), "Viewer1", ChatSenderRole.VIEWER, "Nice build!", 1000L))
        Thread.sleep(10)

        writer.recordSnapshot(
            HostSnapshot(
                dimensionKey = "minecraft:overworld",
                loadedChunkSet = longArrayOf(chunk0),
                chunkColumns = emptyList(),
                blockDiffs = listOf(BlockDiff(posB, 88)),
                blockEntities = emptyList(),
                blockEvents = emptyList(),
                entityDiffs = emptyList(),
                playerSkins = emptyList(),
                sounds = emptyList(),
                particles = emptyList(),
                environment = WorldEnvironment(20L, 6100L, 0f, 0f),
                playerCamera = CameraState("minecraft:overworld", 3.0, 65.0, 3.0, 45f, 0f),
                sequence = 2L,
            )
        )
        Thread.sleep(35) // forces periodic keyframe on next snapshot

        val netherPos = ChunkMath.packBlockPos(4, 70, 4)
        writer.recordSnapshot(
            HostSnapshot(
                dimensionKey = "minecraft:the_nether",
                loadedChunkSet = longArrayOf(chunk0),
                chunkColumns = emptyList(),
                blockDiffs = listOf(BlockDiff(netherPos, 333)),
                blockEntities = emptyList(),
                blockEvents = emptyList(),
                entityDiffs = emptyList(),
                playerSkins = emptyList(),
                sounds = emptyList(),
                particles = emptyList(),
                environment = WorldEnvironment(40L, 6200L, 0f, 0f),
                playerCamera = CameraState("minecraft:the_nether", 4.0, 71.0, 4.0, 90f, 0f),
                sequence = 3L,
            )
        )
        writer.close()

        val summary = ReplayReader.inspectSummary(replayFile)
        assertEquals("HostPlayer", summary.header.hostName)
        assertEquals(4, summary.entryCount)
        assertEquals(2, summary.keyframeCount)
        assertTrue(summary.durationMs >= 25L)
        assertTrue(summary.fileSizeBytes > 0L)

        val timeline = ReplayReader.loadTimeline(replayFile)
        assertEquals(4, timeline.entries.size)
        assertEquals(2, timeline.keyframeIndices.size)

        // Advance from 0 up to first delta timestamp (before nether switch)
        val preNetherTime = timeline.entries[2].timestampOffsetMs
        val adv = timeline.advance(0, preNetherTime)
        assertEquals(3, adv.nextCursorIndex)
        assertEquals("minecraft:overworld", adv.entries.last().snapshot?.dimensionKey)

        // Seek back to preNetherTime and reconstruct mirror cache
        val seekMid = timeline.seekPlan(preNetherTime)
        assertNotNull(seekMid.reconstructedSnapshot)
        assertTrue(seekMid.reconstructedSnapshot!!.isKeyframe)
        assertEquals(1, seekMid.recentChats.size)

        val verifyCache = RoomMirrorCache()
        verifyCache.applySnapshot(seekMid.reconstructedSnapshot!!)
        assertEquals(15, verifyCache.cachedBlockState(posA))
        assertEquals(88, verifyCache.cachedBlockState(posB))

        // Seek to end (Nether)
        val seekEnd = timeline.seekPlan(timeline.durationMs)
        assertNotNull(seekEnd.reconstructedSnapshot)
        assertEquals("minecraft:the_nether", seekEnd.reconstructedSnapshot!!.dimensionKey)
    }

    @Test
    fun `rejects invalid replay magic header`(@TempDir tempDir: Path) {
        val badFile = tempDir.resolve("bad.mclive")
        Files.write(badFile, byteArrayOf(1, 2, 3, 4, 5))
        assertThrows(IOException::class.java) {
            ReplayReader.inspectSummary(badFile)
        }
    }
}

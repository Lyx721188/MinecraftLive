package com.minecraftlive.protocol

import com.minecraftlive.relay.ChunkMath
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class ChunkSectionCodecTest {
    @Test
    fun `encodes uniform section without rle bytes`() {
        val uniform = IntArray(ChunkSectionCodec.SECTION_BLOCK_COUNT) { 42 }
        val encoded = ChunkSectionCodec.encodeBlockStates(4, uniform, listOf("minecraft:plains"), ByteArray(0))
        assertEquals(4, encoded.sectionY)
        assertArrayEquals(intArrayOf(42), encoded.palette)
        assertEquals(0, encoded.rleData.size)
        assertFalse(ChunkSectionCodec.isAllAir(encoded))
        assertArrayEquals(uniform, ChunkSectionCodec.decodeBlockStates(encoded))

        val air = ChunkSectionCodec.encodeBlockStates(0, IntArray(ChunkSectionCodec.SECTION_BLOCK_COUNT))
        assertTrue(ChunkSectionCodec.isAllAir(air))
    }

    @Test
    fun `round trips varied and maximum palette size 4096 with biomes`() {
        val allDistinct = IntArray(ChunkSectionCodec.SECTION_BLOCK_COUNT) { it + 1 }
        val biomePalette = listOf("minecraft:plains", "minecraft:forest")
        val biomeIndices = ByteArray(ChunkSectionCodec.BIOME_QUART_COUNT) { (it % 2).toByte() }

        val encoded = ChunkSectionCodec.encodeBlockStates(-1, allDistinct, biomePalette, biomeIndices)
        assertEquals(4096, encoded.palette.size)
        assertEquals(biomePalette, encoded.biomePalette)
        assertArrayEquals(biomeIndices, encoded.biomeIndices)
        assertArrayEquals(allDistinct, ChunkSectionCodec.decodeBlockStates(encoded))
    }

    @Test
    fun `patches individual blocks and batch updates while preserving biomes`() {
        val initial = IntArray(ChunkSectionCodec.SECTION_BLOCK_COUNT) { 1 }
        val encoded = ChunkSectionCodec.encodeBlockStates(4, initial, listOf("minecraft:desert"), ByteArray(0))

        val patchedSingle = ChunkSectionCodec.patchBlock(encoded, 3, 5, 7, 99)
        val decodedSingle = ChunkSectionCodec.decodeBlockStates(patchedSingle)
        assertEquals(99, decodedSingle[ChunkSectionCodec.localIndex(3, 5, 7)])
        assertEquals(1, decodedSingle[ChunkSectionCodec.localIndex(0, 0, 0)])
        assertEquals(listOf("minecraft:desert"), patchedSingle.biomePalette)

        val batch = Long2IntOpenHashMap().apply {
            put(ChunkMath.packBlockPos(1, 64, 1), 77) // y=64 -> sectionY=4, local (1,0,1)
            put(ChunkMath.packBlockPos(2, 65, 2), 88) // y=65 -> sectionY=4, local (2,1,2)
            put(ChunkMath.packBlockPos(2, 80, 2), 55) // y=80 -> sectionY=5 (ignored)
        }
        val patchedBatch = ChunkSectionCodec.patchBlocks(patchedSingle, batch)
        val decodedBatch = ChunkSectionCodec.decodeBlockStates(patchedBatch)
        assertEquals(77, decodedBatch[ChunkSectionCodec.localIndex(1, 0, 1)])
        assertEquals(88, decodedBatch[ChunkSectionCodec.localIndex(2, 1, 2)])
        assertEquals(99, decodedBatch[ChunkSectionCodec.localIndex(3, 5, 7)])
    }

    @Test
    fun `rejects corrupt rle data`() {
        assertThrows(IOException::class.java) {
            ChunkSectionCodec.decodeBlockStates(
                ChunkSectionData(0, intArrayOf(1), byteArrayOf(1, 0))
            )
        }
        assertThrows(IOException::class.java) {
            // Incomplete run (< 4096 blocks)
            ChunkSectionCodec.decodeBlockStates(
                ChunkSectionData(0, intArrayOf(1, 2), byteArrayOf(10, 0, 10, 1))
            )
        }
        assertThrows(IOException::class.java) {
            // Palette index out of bounds
            ChunkSectionCodec.decodeBlockStates(
                ChunkSectionData(0, intArrayOf(1, 2), byteArrayOf(10, 5))
            )
        }
    }
}

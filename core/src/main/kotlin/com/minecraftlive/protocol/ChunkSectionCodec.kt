package com.minecraftlive.protocol

import com.minecraftlive.relay.ChunkMath
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import java.io.ByteArrayOutputStream
import java.io.IOException

object ChunkSectionCodec {
    const val SECTION_BLOCK_COUNT: Int = 4_096
    const val BIOME_QUART_COUNT: Int = 64

    @JvmStatic
    fun localIndex(lx: Int, ly: Int, lz: Int): Int {
        return ((ly and 15) shl 8) or ((lz and 15) shl 4) or (lx and 15)
    }

    @JvmStatic
    @JvmOverloads
    fun encodeBlockStates(
        sectionY: Int,
        blockStates4096: IntArray,
        biomePalette: List<String> = emptyList(),
        biomeIndices: ByteArray = ByteArray(0),
    ): ChunkSectionData {
        if (blockStates4096.size != SECTION_BLOCK_COUNT) {
            throw IllegalArgumentException("Expected $SECTION_BLOCK_COUNT block states, got ${blockStates4096.size}")
        }
        if (biomeIndices.isNotEmpty() && biomeIndices.size != BIOME_QUART_COUNT) {
            throw IllegalArgumentException("Expected 0 or $BIOME_QUART_COUNT biome indices, got ${biomeIndices.size}")
        }
        if (biomePalette.isNotEmpty() && biomeIndices.isNotEmpty()) {
            for (b in biomeIndices) {
                val idx = b.toInt() and 0xFF
                if (idx >= biomePalette.size) {
                    throw IllegalArgumentException("Biome index $idx out of bounds for palette size ${biomePalette.size}")
                }
            }
        }

        val paletteList = IntArrayList(16)
        val paletteIndexMap = Int2IntOpenHashMap(32).apply { defaultReturnValue(-1) }
        val indices = IntArray(SECTION_BLOCK_COUNT)

        for (i in 0 until SECTION_BLOCK_COUNT) {
            val stateId = blockStates4096[i]
            var paletteIdx = paletteIndexMap.get(stateId)
            if (paletteIdx < 0) {
                paletteIdx = paletteList.size
                paletteList.add(stateId)
                paletteIndexMap.put(stateId, paletteIdx)
            }
            indices[i] = paletteIdx
        }

        val palette = paletteList.toIntArray()
        if (palette.size == 1) {
            return ChunkSectionData(
                sectionY = sectionY,
                palette = palette,
                rleData = ByteArray(0),
                biomePalette = biomePalette,
                biomeIndices = biomeIndices,
            )
        }

        val out = ByteArrayOutputStream(512)
        var i = 0
        while (i < SECTION_BLOCK_COUNT) {
            val currentIdx = indices[i]
            var runEnd = i + 1
            while (runEnd < SECTION_BLOCK_COUNT && indices[runEnd] == currentIdx) {
                runEnd++
            }
            val runLen = runEnd - i
            writeVarInt(out, runLen - 1)
            writeVarInt(out, currentIdx)
            i = runEnd
        }

        return ChunkSectionData(
            sectionY = sectionY,
            palette = palette,
            rleData = out.toByteArray(),
            biomePalette = biomePalette,
            biomeIndices = biomeIndices,
        )
    }

    @JvmStatic
    @Throws(IOException::class)
    fun decodeBlockStates(section: ChunkSectionData): IntArray {
        val palette = section.palette
        if (palette.isEmpty() || palette.size > SECTION_BLOCK_COUNT) {
            throw IOException("Invalid section palette size: ${palette.size}")
        }

        if (palette.size == 1) {
            if (section.rleData.isNotEmpty()) {
                throw IOException("Uniform section must have empty RLE data")
            }
            return IntArray(SECTION_BLOCK_COUNT) { palette[0] }
        }

        val result = IntArray(SECTION_BLOCK_COUNT)
        val rle = section.rleData
        var cursor = 0
        var written = 0

        while (cursor < rle.size) {
            val runLenMinus1Pair = readVarInt(rle, cursor)
            val runLen = runLenMinus1Pair.value + 1
            cursor = runLenMinus1Pair.nextIndex

            val paletteIdxPair = readVarInt(rle, cursor)
            val paletteIdx = paletteIdxPair.value
            cursor = paletteIdxPair.nextIndex

            if (runLen <= 0 || written + runLen > SECTION_BLOCK_COUNT) {
                throw IOException("Invalid RLE run length: $runLen at offset $written")
            }
            if (paletteIdx < 0 || paletteIdx >= palette.size) {
                throw IOException("Invalid palette index: $paletteIdx (palette size=${palette.size})")
            }

            val stateId = palette[paletteIdx]
            result.fill(stateId, written, written + runLen)
            written += runLen
        }

        if (written != SECTION_BLOCK_COUNT) {
            throw IOException("Incomplete RLE section: expected $SECTION_BLOCK_COUNT blocks, decoded $written")
        }

        return result
    }

    @JvmStatic
    @Throws(IOException::class)
    fun patchBlock(section: ChunkSectionData, lx: Int, ly: Int, lz: Int, stateId: Int): ChunkSectionData {
        if (section.palette.size == 1 && section.palette[0] == stateId) {
            return section
        }
        val blocks = decodeBlockStates(section)
        val idx = localIndex(lx, ly, lz)
        if (blocks[idx] == stateId) {
            return section
        }
        blocks[idx] = stateId
        return encodeBlockStates(section.sectionY, blocks, section.biomePalette, section.biomeIndices)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun patchBlocks(section: ChunkSectionData, updates: Long2IntOpenHashMap): ChunkSectionData {
        if (updates.isEmpty()) {
            return section
        }
        var blocks: IntArray? = null
        var changed = false
        val isUniform = section.palette.size == 1
        val uniformState = if (isUniform) section.palette[0] else 0

        val iterator = updates.long2IntEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val packedPos = entry.longKey
            val y = ChunkMath.unpackBlockY(packedPos)
            if ((y shr 4) != section.sectionY) {
                continue
            }
            val nextState = entry.intValue
            if (isUniform && nextState == uniformState && blocks == null) {
                continue
            }
            if (blocks == null) {
                blocks = decodeBlockStates(section)
            }
            val x = ChunkMath.unpackBlockX(packedPos)
            val z = ChunkMath.unpackBlockZ(packedPos)
            val idx = localIndex(x and 15, y and 15, z and 15)
            if (blocks[idx] != nextState) {
                blocks[idx] = nextState
                changed = true
            }
        }

        if (!changed || blocks == null) {
            return section
        }
        return encodeBlockStates(section.sectionY, blocks, section.biomePalette, section.biomeIndices)
    }

    @JvmStatic
    @JvmOverloads
    fun isAllAir(section: ChunkSectionData, airStateId: Int = 0): Boolean {
        return section.palette.size == 1 && section.palette[0] == airStateId
    }

    private fun writeVarInt(out: ByteArrayOutputStream, rawValue: Int) {
        var value = rawValue
        while ((value and 0x7F.inv()) != 0) {
            out.write((value and 0x7F) or 0x80)
            value = value ushr 7
        }
        out.write(value and 0x7F)
    }

    @Throws(IOException::class)
    private fun readVarInt(bytes: ByteArray, start: Int): VarIntResult {
        var result = 0
        var shift = 0
        var index = start
        while (index < bytes.size) {
            val b = bytes[index++].toInt() and 0xFF
            result = result or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) {
                return VarIntResult(result, index)
            }
            shift += 7
            if (shift > 28) {
                throw IOException("Malformed VarInt in section RLE")
            }
        }
        throw IOException("Unexpected EOF while reading VarInt in section RLE")
    }

    private data class VarIntResult(val value: Int, val nextIndex: Int)
}

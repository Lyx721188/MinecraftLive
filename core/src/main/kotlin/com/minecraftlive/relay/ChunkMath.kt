package com.minecraftlive.relay

import kotlin.math.floor

object ChunkMath {
    @JvmStatic
    fun pack(chunkX: Int, chunkZ: Int): Long {
        val x = (chunkX.toLong() and 0xffffffffL) shl 32
        val z = chunkZ.toLong() and 0xffffffffL
        return x or z
    }

    @JvmStatic
    fun unpackX(packed: Long): Int {
        return (packed shr 32).toInt()
    }

    @JvmStatic
    fun unpackZ(packed: Long): Int {
        return packed.toInt()
    }

    @JvmStatic
    fun blockToChunk(block: Double): Int {
        return floor(block / 16.0).toInt()
    }

    @JvmStatic
    fun chunkCenter(chunk: Int): Double {
        return chunk * 16.0 + 8.0
    }

    @JvmStatic
    fun packBlockPos(x: Int, y: Int, z: Int): Long {
        return ((x.toLong() and 0x3FFFFFFL) shl 38) or
            ((z.toLong() and 0x3FFFFFFL) shl 12) or
            (y.toLong() and 0xFFFL)
    }

    @JvmStatic
    fun unpackBlockX(packedBlockPos: Long): Int {
        return (packedBlockPos shr 38).toInt()
    }

    @JvmStatic
    fun unpackBlockY(packedBlockPos: Long): Int {
        return ((packedBlockPos shl 52) shr 52).toInt()
    }

    @JvmStatic
    fun unpackBlockZ(packedBlockPos: Long): Int {
        return ((packedBlockPos shl 26) shr 38).toInt()
    }

    @JvmStatic
    fun blockPosToChunk(packedBlockPos: Long): Long {
        val blockX = unpackBlockX(packedBlockPos)
        val blockZ = unpackBlockZ(packedBlockPos)
        return pack(blockX shr 4, blockZ shr 4)
    }

    @JvmStatic
    fun blockYToSectionY(y: Int): Int {
        return y shr 4
    }
}

package com.minecraftlive.relay

import com.minecraftlive.protocol.BlockDiff
import com.minecraftlive.protocol.BlockEntitySync
import com.minecraftlive.protocol.BlockEventSync
import com.minecraftlive.protocol.ChunkColumnData
import com.minecraftlive.protocol.ChunkSectionCodec
import com.minecraftlive.protocol.ChunkSectionData
import com.minecraftlive.protocol.HostSnapshot
import com.minecraftlive.protocol.ParticleSync
import com.minecraftlive.protocol.PlayerSkinData
import com.minecraftlive.protocol.SoundSync
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import java.io.IOException
import java.util.UUID
import kotlin.math.abs

class RoomMirrorCache {
    private val lock = Any()
    private val loadedChunks = HashSet<Long>()
    private val chunkColumns = HashMap<Long, ChunkColumnData>()
    private val chunkBlockOverlays = HashMap<Long, Long2IntOpenHashMap>()
    private val blockEntities = HashMap<Long, BlockEntitySync>()
    private val playerSkins = HashMap<UUID, PlayerSkinData>()

    @Volatile
    var latestSnapshot: HostSnapshot? = null
        private set

    @Volatile
    private var currentDimension: String = ""

    fun applySnapshot(snapshot: HostSnapshot) {
        synchronized(lock) {
            if (snapshot.isKeyframe || (currentDimension.isNotEmpty() && currentDimension != snapshot.dimensionKey)) {
                chunkColumns.clear()
                chunkBlockOverlays.clear()
                blockEntities.clear()
                loadedChunks.clear()
            }
            currentDimension = snapshot.dimensionKey
            latestSnapshot = snapshot

            loadedChunks.clear()
            snapshot.loadedChunkSet.forEach { loadedChunks.add(it) }

            if (loadedChunks.isNotEmpty()) {
                val colIt = chunkColumns.keys.iterator()
                while (colIt.hasNext()) {
                    if (!loadedChunks.contains(colIt.next())) {
                        colIt.remove()
                    }
                }
                val overlayIt = chunkBlockOverlays.keys.iterator()
                while (overlayIt.hasNext()) {
                    if (!loadedChunks.contains(overlayIt.next())) {
                        overlayIt.remove()
                    }
                }
                val beIt = blockEntities.keys.iterator()
                while (beIt.hasNext()) {
                    if (!loadedChunks.contains(ChunkMath.blockPosToChunk(beIt.next()))) {
                        beIt.remove()
                    }
                }
            }

            snapshot.chunkColumns.forEach { column ->
                if (loadedChunks.isEmpty() || loadedChunks.contains(column.chunkPos)) {
                    chunkColumns[column.chunkPos] = column
                    chunkBlockOverlays.remove(column.chunkPos)
                }
            }

            snapshot.blockDiffs.forEach { diff ->
                val chunkPos = ChunkMath.blockPosToChunk(diff.blockPos)
                if (loadedChunks.isEmpty() || loadedChunks.contains(chunkPos)) {
                    val hasBaseColumn = chunkColumns.containsKey(chunkPos)
                    if (!hasBaseColumn && diff.blockStateId == 0) {
                        val overlay = chunkBlockOverlays[chunkPos]
                        if (overlay != null) {
                            overlay.remove(diff.blockPos)
                            if (overlay.isEmpty()) {
                                chunkBlockOverlays.remove(chunkPos)
                            }
                        }
                    } else {
                        val overlay = chunkBlockOverlays.computeIfAbsent(chunkPos) {
                            Long2IntOpenHashMap().apply { defaultReturnValue(-1) }
                        }
                        overlay.put(diff.blockPos, diff.blockStateId)
                        if (hasBaseColumn && overlay.size >= OVERLAY_COMPACT_THRESHOLD) {
                            compactChunkLocked(chunkPos)
                        }
                    }
                }
            }

            snapshot.blockEntities.forEach { be ->
                val chunkPos = ChunkMath.blockPosToChunk(be.blockPos)
                if (loadedChunks.isEmpty() || loadedChunks.contains(chunkPos)) {
                    if (be.nbtBytes.isEmpty()) {
                        blockEntities.remove(be.blockPos)
                    } else {
                        blockEntities[be.blockPos] = be
                    }
                }
            }

            snapshot.playerSkins.forEach { skin ->
                playerSkins[skin.uuid] = skin
            }
        }
    }

    fun loadedChunkCount(): Int {
        synchronized(lock) {
            return loadedChunks.size
        }
    }

    fun cachedColumnCount(): Int {
        synchronized(lock) {
            return chunkColumns.size
        }
    }

    fun cachedBlockEntityCount(): Int {
        synchronized(lock) {
            return blockEntities.size
        }
    }

    fun totalCachedBlocks(): Int {
        synchronized(lock) {
            compactAllOverlaysLocked()
            var total = 0
            chunkColumns.values.forEach { col ->
                col.sections.forEach { sec ->
                    val blocks = try {
                        ChunkSectionCodec.decodeBlockStates(sec)
                    } catch (_: IOException) {
                        IntArray(0)
                    }
                    for (stateId in blocks) {
                        if (stateId != 0) {
                            total++
                        }
                    }
                }
            }
            chunkBlockOverlays.values.forEach { overlay ->
                val it = overlay.long2IntEntrySet().fastIterator()
                while (it.hasNext()) {
                    if (it.next().intValue != 0) {
                        total++
                    }
                }
            }
            return total
        }
    }

    fun cachedBlockState(blockPos: Long): Int? {
        synchronized(lock) {
            val chunkPos = ChunkMath.blockPosToChunk(blockPos)
            val overlay = chunkBlockOverlays[chunkPos]
            if (overlay != null && overlay.containsKey(blockPos)) {
                val state = overlay.get(blockPos)
                return if (state == 0) null else state
            }
            val column = chunkColumns[chunkPos] ?: return null
            val x = ChunkMath.unpackBlockX(blockPos)
            val y = ChunkMath.unpackBlockY(blockPos)
            val z = ChunkMath.unpackBlockZ(blockPos)
            val sectionY = ChunkMath.blockYToSectionY(y)
            val section = column.sections.firstOrNull { it.sectionY == sectionY } ?: return null
            val blocks = try {
                ChunkSectionCodec.decodeBlockStates(section)
            } catch (_: IOException) {
                return null
            }
            val state = blocks[ChunkSectionCodec.localIndex(x and 15, y and 15, z and 15)]
            return if (state == 0) null else state
        }
    }

    @JvmOverloads
    fun buildBootstrapSnapshots(
        maxChunksPerSnapshot: Int = 12,
        maxOrphanBlocksPerSnapshot: Int = 32_768,
    ): List<HostSnapshot> {
        synchronized(lock) {
            val base = latestSnapshot ?: return emptyList()
            compactAllOverlaysLocked()

            val safeChunkLimit = maxChunksPerSnapshot.coerceAtLeast(1)
            val safeBlockLimit = maxOrphanBlocksPerSnapshot.coerceAtLeast(1)
            val centerChunkX = ChunkMath.blockToChunk(base.playerCamera.x)
            val centerChunkZ = ChunkMath.blockToChunk(base.playerCamera.z)

            val sortedColumnKeys = chunkColumns.keys.sortedBy { packed ->
                val cx = ChunkMath.unpackX(packed)
                val cz = ChunkMath.unpackZ(packed)
                abs(cx - centerChunkX) + abs(cz - centerChunkZ)
            }

            val blockEntitiesByChunk = HashMap<Long, MutableList<BlockEntitySync>>()
            blockEntities.values.forEach { be ->
                val chunkPos = ChunkMath.blockPosToChunk(be.blockPos)
                blockEntitiesByChunk.computeIfAbsent(chunkPos) { ArrayList() }.add(be)
            }

            val orphanBlocks = ArrayList<BlockDiff>()
            chunkBlockOverlays.entries
                .sortedBy { (packed, _) ->
                    abs(ChunkMath.unpackX(packed) - centerChunkX) + abs(ChunkMath.unpackZ(packed) - centerChunkZ)
                }
                .forEach { (chunkPos, overlay) ->
                    if (!chunkColumns.containsKey(chunkPos)) {
                        val it = overlay.long2IntEntrySet().fastIterator()
                        while (it.hasNext()) {
                            val entry = it.next()
                            if (entry.intValue != 0) {
                                orphanBlocks.add(BlockDiff(entry.longKey, entry.intValue))
                            }
                        }
                    }
                }

            val skinsList = playerSkins.values.toList()
            val frames = ArrayList<HostSnapshot>()

            if (sortedColumnKeys.isEmpty() && orphanBlocks.isEmpty()) {
                return listOf(
                    HostSnapshot(
                        dimensionKey = base.dimensionKey,
                        loadedChunkSet = base.loadedChunkSet,
                        chunkColumns = emptyList(),
                        blockDiffs = emptyList(),
                        blockEntities = blockEntities.values.toList(),
                        blockEvents = emptyList(),
                        entityDiffs = base.entityDiffs,
                        playerSkins = skinsList,
                        sounds = emptyList(),
                        particles = emptyList(),
                        environment = base.environment,
                        playerCamera = base.playerCamera,
                        sequence = base.sequence,
                        isKeyframe = true,
                    )
                )
            }

            var colIndex = 0
            while (colIndex < sortedColumnKeys.size) {
                val end = (colIndex + safeChunkLimit).coerceAtMost(sortedColumnKeys.size)
                val cols = ArrayList<ChunkColumnData>(end - colIndex)
                val chunkBes = ArrayList<BlockEntitySync>()
                for (i in colIndex until end) {
                    val key = sortedColumnKeys[i]
                    chunkColumns[key]?.let(cols::add)
                    blockEntitiesByChunk[key]?.let(chunkBes::addAll)
                }
                val isFirst = frames.isEmpty()
                val isLast = end >= sortedColumnKeys.size && orphanBlocks.isEmpty()
                frames.add(
                    HostSnapshot(
                        dimensionKey = base.dimensionKey,
                        loadedChunkSet = base.loadedChunkSet,
                        chunkColumns = cols,
                        blockDiffs = emptyList(),
                        blockEntities = chunkBes,
                        blockEvents = emptyList(),
                        entityDiffs = if (isLast) base.entityDiffs else emptyList(),
                        playerSkins = if (isFirst) skinsList else emptyList(),
                        sounds = emptyList(),
                        particles = emptyList(),
                        environment = base.environment,
                        playerCamera = base.playerCamera,
                        sequence = base.sequence,
                        isKeyframe = isFirst,
                    )
                )
                colIndex = end
            }

            var blockIdx = 0
            while (blockIdx < orphanBlocks.size) {
                val end = (blockIdx + safeBlockLimit).coerceAtMost(orphanBlocks.size)
                val slice = ArrayList(orphanBlocks.subList(blockIdx, end))
                val isFirst = frames.isEmpty()
                val isLast = end >= orphanBlocks.size
                frames.add(
                    HostSnapshot(
                        dimensionKey = base.dimensionKey,
                        loadedChunkSet = base.loadedChunkSet,
                        chunkColumns = emptyList(),
                        blockDiffs = slice,
                        blockEntities = if (isFirst && sortedColumnKeys.isEmpty()) blockEntities.values.toList() else emptyList(),
                        blockEvents = emptyList(),
                        entityDiffs = if (isLast) base.entityDiffs else emptyList(),
                        playerSkins = if (isFirst) skinsList else emptyList(),
                        sounds = emptyList(),
                        particles = emptyList(),
                        environment = base.environment,
                        playerCamera = base.playerCamera,
                        sequence = base.sequence,
                        isKeyframe = isFirst,
                    )
                )
                blockIdx = end
            }

            return frames
        }
    }

    fun isInLoadedRange(x: Double, z: Double): Boolean {
        synchronized(lock) {
            if (loadedChunks.isEmpty()) {
                return true
            }
            val chunkX = ChunkMath.blockToChunk(x)
            val chunkZ = ChunkMath.blockToChunk(z)
            return loadedChunks.contains(ChunkMath.pack(chunkX, chunkZ))
        }
    }

    fun nearestLoadedChunk(x: Double, z: Double): Pair<Int, Int>? {
        synchronized(lock) {
            if (loadedChunks.isEmpty()) {
                return null
            }

            val targetX = ChunkMath.blockToChunk(x)
            val targetZ = ChunkMath.blockToChunk(z)
            var best: Pair<Int, Int>? = null
            var bestDist = Int.MAX_VALUE

            loadedChunks.forEach { packed ->
                val cx = ChunkMath.unpackX(packed)
                val cz = ChunkMath.unpackZ(packed)
                val dist = abs(cx - targetX) + abs(cz - targetZ)
                if (dist < bestDist) {
                    bestDist = dist
                    best = Pair(cx, cz)
                }
            }
            return best
        }
    }

    fun loadedChunkSnapshot(): Set<Long> {
        synchronized(lock) {
            return HashSet(loadedChunks)
        }
    }

    fun reset() {
        synchronized(lock) {
            loadedChunks.clear()
            chunkColumns.clear()
            chunkBlockOverlays.clear()
            blockEntities.clear()
            playerSkins.clear()
            latestSnapshot = null
            currentDimension = ""
        }
    }

    private fun compactAllOverlaysLocked() {
        if (chunkBlockOverlays.isEmpty()) {
            return
        }
        val keys = chunkBlockOverlays.keys.toList()
        keys.forEach { compactChunkLocked(it) }
    }

    private fun compactChunkLocked(chunkPos: Long) {
        val column = chunkColumns[chunkPos] ?: return
        val overlay = chunkBlockOverlays.remove(chunkPos) ?: return
        if (overlay.isEmpty()) {
            return
        }

        val sectionsByY = LinkedHashMap<Int, ChunkSectionData>(column.sections.size + 2)
        column.sections.forEach { sectionsByY[it.sectionY] = it }

        val updatesBySectionY = HashMap<Int, Long2IntOpenHashMap>()
        val it = overlay.long2IntEntrySet().fastIterator()
        while (it.hasNext()) {
            val entry = it.next()
            val y = ChunkMath.unpackBlockY(entry.longKey)
            val sectionY = ChunkMath.blockYToSectionY(y)
            updatesBySectionY
                .computeIfAbsent(sectionY) { Long2IntOpenHashMap().apply { defaultReturnValue(-1) } }
                .put(entry.longKey, entry.intValue)
        }

        updatesBySectionY.forEach { (sectionY, secUpdates) ->
            val existing = sectionsByY[sectionY]
            if (existing != null) {
                try {
                    val patched = ChunkSectionCodec.patchBlocks(existing, secUpdates)
                    if (ChunkSectionCodec.isAllAir(patched) && patched.biomePalette.isEmpty()) {
                        sectionsByY.remove(sectionY)
                    } else {
                        sectionsByY[sectionY] = patched
                    }
                } catch (_: IOException) {
                }
            } else {
                val empty = ChunkSectionData(sectionY, intArrayOf(0), ByteArray(0))
                try {
                    val patched = ChunkSectionCodec.patchBlocks(empty, secUpdates)
                    if (!ChunkSectionCodec.isAllAir(patched)) {
                        sectionsByY[sectionY] = patched
                    }
                } catch (_: IOException) {
                }
            }
        }

        val sortedSections = sectionsByY.values.sortedBy { it.sectionY }
        chunkColumns[chunkPos] = column.copy(sections = sortedSections)
    }

    companion object {
        private const val OVERLAY_COMPACT_THRESHOLD = 128
        private const val MAX_MERGED_EVENTS = 256
        private const val MAX_MERGED_SOUNDS = 64
        private const val MAX_MERGED_PARTICLES = 128

        @JvmStatic
        fun mergeSnapshots(older: HostSnapshot, newer: HostSnapshot): HostSnapshot {
            if (older.dimensionKey != newer.dimensionKey || newer.isKeyframe) {
                return newer
            }

            val mergedColumns = if (older.chunkColumns.isEmpty()) {
                newer.chunkColumns
            } else if (newer.chunkColumns.isEmpty()) {
                older.chunkColumns
            } else {
                val map = LinkedHashMap<Long, ChunkColumnData>(older.chunkColumns.size + newer.chunkColumns.size)
                older.chunkColumns.forEach { map[it.chunkPos] = it }
                newer.chunkColumns.forEach { map[it.chunkPos] = it }
                ArrayList(map.values)
            }

            val newerColumnChunkSet = if (newer.chunkColumns.isEmpty()) {
                emptySet()
            } else {
                HashSet<Long>(newer.chunkColumns.size * 2).apply {
                    newer.chunkColumns.forEach { add(it.chunkPos) }
                }
            }

            val mergedBlockDiffs = if (older.blockDiffs.isEmpty()) {
                newer.blockDiffs
            } else if (newer.blockDiffs.isEmpty() && newerColumnChunkSet.isEmpty()) {
                older.blockDiffs
            } else {
                val map = LinkedHashMap<Long, Int>(older.blockDiffs.size + newer.blockDiffs.size)
                older.blockDiffs.forEach { diff ->
                    if (newerColumnChunkSet.isEmpty() || !newerColumnChunkSet.contains(ChunkMath.blockPosToChunk(diff.blockPos))) {
                        map[diff.blockPos] = diff.blockStateId
                    }
                }
                newer.blockDiffs.forEach { map[it.blockPos] = it.blockStateId }
                map.entries.map { BlockDiff(it.key, it.value) }
            }

            val mergedBlockEntities = if (older.blockEntities.isEmpty()) {
                newer.blockEntities
            } else if (newer.blockEntities.isEmpty()) {
                older.blockEntities
            } else {
                val map = LinkedHashMap<Long, BlockEntitySync>(older.blockEntities.size + newer.blockEntities.size)
                older.blockEntities.forEach { map[it.blockPos] = it }
                newer.blockEntities.forEach { map[it.blockPos] = it }
                ArrayList(map.values)
            }

            val mergedSkins = if (older.playerSkins.isEmpty()) {
                newer.playerSkins
            } else if (newer.playerSkins.isEmpty()) {
                older.playerSkins
            } else {
                val map = LinkedHashMap<UUID, PlayerSkinData>(older.playerSkins.size + newer.playerSkins.size)
                older.playerSkins.forEach { map[it.uuid] = it }
                newer.playerSkins.forEach { map[it.uuid] = it }
                ArrayList(map.values)
            }

            val mergedEvents = capAppend(older.blockEvents, newer.blockEvents, MAX_MERGED_EVENTS)
            val mergedSounds = capAppend(older.sounds, newer.sounds, MAX_MERGED_SOUNDS)
            val mergedParticles = capAppend(older.particles, newer.particles, MAX_MERGED_PARTICLES)

            return newer.copy(
                chunkColumns = mergedColumns,
                blockDiffs = mergedBlockDiffs,
                blockEntities = mergedBlockEntities,
                blockEvents = mergedEvents,
                playerSkins = mergedSkins,
                sounds = mergedSounds,
                particles = mergedParticles,
                isKeyframe = older.isKeyframe || newer.isKeyframe,
            )
        }

        private fun <T> capAppend(older: List<T>, newer: List<T>, cap: Int): List<T> {
            if (older.isEmpty()) {
                return if (newer.size <= cap) newer else newer.subList(newer.size - cap, newer.size)
            }
            if (newer.isEmpty()) {
                return if (older.size <= cap) older else older.subList(older.size - cap, older.size)
            }
            val combined = ArrayList<T>(older.size + newer.size)
            combined.addAll(older)
            combined.addAll(newer)
            return if (combined.size <= cap) combined else ArrayList(combined.subList(combined.size - cap, combined.size))
        }
    }
}

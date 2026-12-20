package com.minecraftlive.replay

import com.minecraftlive.protocol.ChatMessage
import com.minecraftlive.protocol.HostSnapshot
import com.minecraftlive.protocol.PROTOCOL_VERSION
import com.minecraftlive.protocol.ProtocolCodec
import com.minecraftlive.relay.RoomMirrorCache
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException

class ReplayTimeline(
    val file: Path,
    val header: ReplayHeader,
    val entries: List<ReplayEntry>,
) {
    val durationMs: Long = entries.lastOrNull()?.timestampOffsetMs ?: 0L
    val keyframeIndices: IntArray = entries.indices.filter { entries[it].type == ReplayEntryType.KEYFRAME }.toIntArray()

    data class SeekResult(
        val nextCursorIndex: Int,
        val reconstructedSnapshot: HostSnapshot?,
        val recentChats: List<ChatMessage>,
    )

    data class AdvanceResult(
        val nextCursorIndex: Int,
        val entries: List<ReplayEntry>,
    )

    fun seekPlan(rawTargetMs: Long): SeekResult {
        if (entries.isEmpty()) {
            return SeekResult(0, null, emptyList())
        }
        val targetMs = rawTargetMs.coerceIn(0L, durationMs)

        var lastAtOrBefore = -1
        for (i in entries.indices) {
            if (entries[i].timestampOffsetMs <= targetMs) {
                lastAtOrBefore = i
            } else {
                break
            }
        }
        if (lastAtOrBefore < 0) {
            lastAtOrBefore = 0
        }

        var keyframeIdx = -1
        for (idx in keyframeIndices) {
            if (idx <= lastAtOrBefore) {
                keyframeIdx = idx
            } else {
                break
            }
        }
        if (keyframeIdx < 0) {
            keyframeIdx = 0
        }

        var reconstructed: HostSnapshot? = null
        for (i in keyframeIdx..lastAtOrBefore) {
            val snap = entries[i].snapshot ?: continue
            reconstructed = if (reconstructed == null) {
                snap.copy(isKeyframe = true)
            } else {
                RoomMirrorCache.mergeSnapshots(reconstructed, snap).copy(isKeyframe = true)
            }
        }

        val recentChats = ArrayList<ChatMessage>()
        val startChatIdx = (lastAtOrBefore - 120).coerceAtLeast(0)
        for (i in startChatIdx..lastAtOrBefore) {
            entries[i].chat?.let { recentChats.add(it) }
        }
        val trimmedChats = if (recentChats.size > 30) {
            recentChats.subList(recentChats.size - 30, recentChats.size)
        } else {
            recentChats
        }

        return SeekResult(
            nextCursorIndex = (lastAtOrBefore + 1).coerceAtMost(entries.size),
            reconstructedSnapshot = reconstructed,
            recentChats = trimmedChats,
        )
    }

    fun advance(fromIndex: Int, upToMs: Long): AdvanceResult {
        if (fromIndex >= entries.size) {
            return AdvanceResult(entries.size, emptyList())
        }
        val safeStart = fromIndex.coerceAtLeast(0)
        val emitted = ArrayList<ReplayEntry>()
        var cursor = safeStart
        while (cursor < entries.size) {
            val entry = entries[cursor]
            if (entry.timestampOffsetMs > upToMs) {
                break
            }
            emitted.add(entry)
            cursor++
        }
        return AdvanceResult(cursor, emitted)
    }
}

object ReplayReader {
    private const val MAX_HEADER_STRING_BYTES = 1_024

    @JvmStatic
    @Throws(IOException::class)
    fun inspectSummary(path: Path): ReplaySummary {
        val fileSize = Files.size(path)
        var header: ReplayHeader? = null
        var entryCount = 0
        var keyframeCount = 0
        var lastTimestamp = 0L

        GZIPInputStream(BufferedInputStream(Files.newInputStream(path))).use { gzip ->
            DataInputStream(gzip).use { dis ->
                header = readHeader(dis)
                while (true) {
                    val raw = try {
                        readRawEntry(dis)
                    } catch (_: EOFException) {
                        break
                    } catch (_: ZipException) {
                        break
                    }
                    entryCount++
                    if (raw.type == ReplayEntryType.KEYFRAME) {
                        keyframeCount++
                    }
                    lastTimestamp = maxOf(lastTimestamp, raw.offsetMs)
                }
            }
        }

        return ReplaySummary(
            file = path,
            header = header ?: throw IOException("Missing replay header"),
            durationMs = lastTimestamp,
            entryCount = entryCount,
            keyframeCount = keyframeCount,
            fileSizeBytes = fileSize,
        )
    }

    @JvmStatic
    @Throws(IOException::class)
    fun loadTimeline(path: Path): ReplayTimeline {
        val entries = ArrayList<ReplayEntry>()
        val header: ReplayHeader

        GZIPInputStream(BufferedInputStream(Files.newInputStream(path))).use { gzip ->
            DataInputStream(gzip).use { dis ->
                header = readHeader(dis)
                while (true) {
                    val raw = try {
                        readRawEntry(dis)
                    } catch (_: EOFException) {
                        break
                    } catch (_: ZipException) {
                        break
                    }

                    when (raw.type) {
                        ReplayEntryType.KEYFRAME,
                        ReplayEntryType.SNAPSHOT -> {
                            val snapshot = ProtocolCodec.decodeHostSnapshotPayload(raw.payload)
                            entries.add(
                                ReplayEntry(
                                    type = raw.type,
                                    timestampOffsetMs = raw.offsetMs,
                                    snapshot = if (raw.type == ReplayEntryType.KEYFRAME) snapshot.copy(isKeyframe = true) else snapshot,
                                )
                            )
                        }
                        ReplayEntryType.CHAT -> {
                            val chat = ProtocolCodec.decodeChatPayload(raw.payload)
                            entries.add(
                                ReplayEntry(
                                    type = raw.type,
                                    timestampOffsetMs = raw.offsetMs,
                                    chat = chat,
                                )
                            )
                        }
                    }
                }
            }
        }

        return ReplayTimeline(path, header, entries)
    }

    @Throws(IOException::class)
    private fun readHeader(dis: DataInputStream): ReplayHeader {
        val magic = dis.readInt()
        if (magic != REPLAY_MAGIC) {
            throw IOException("Invalid replay magic: 0x${magic.toString(16)}")
        }
        val formatVersion = dis.readInt()
        if (formatVersion != REPLAY_FORMAT_VERSION) {
            throw IOException("Unsupported replay format version: $formatVersion")
        }
        val protocolVersion = dis.readInt()
        if (protocolVersion != PROTOCOL_VERSION) {
            throw IOException("Unsupported replay protocol version: $protocolVersion")
        }
        val mcVersion = readString(dis)
        val startedAtMs = dis.readLong()
        val hostName = readString(dis)
        val initialDimension = readString(dis)
        return ReplayHeader(
            formatVersion = formatVersion,
            protocolVersion = protocolVersion,
            mcVersion = mcVersion,
            startedAtMs = startedAtMs,
            hostName = hostName,
            initialDimension = initialDimension,
        )
    }

    @Throws(IOException::class)
    private fun readRawEntry(dis: DataInputStream): RawEntry {
        val typeByte = dis.read()
        if (typeByte < 0) {
            throw EOFException()
        }
        val type = ReplayEntryType.entries.getOrElse(typeByte) {
            throw IOException("Invalid replay entry type ordinal: $typeByte")
        }
        val offsetMs = dis.readLong()
        if (offsetMs < 0L) {
            throw IOException("Negative replay timestamp offset: $offsetMs")
        }
        val payloadSize = dis.readInt()
        if (payloadSize <= 0 || payloadSize > ProtocolCodec.MAX_PAYLOAD_BYTES) {
            throw IOException("Invalid replay payload size: $payloadSize")
        }
        val payload = ByteArray(payloadSize)
        dis.readFully(payload)
        return RawEntry(type, offsetMs, payload)
    }

    @Throws(IOException::class)
    private fun readString(dis: DataInputStream): String {
        val len = dis.readInt()
        if (len < 0 || len > MAX_HEADER_STRING_BYTES) {
            throw IOException("Invalid replay header string size: $len")
        }
        val bytes = ByteArray(len)
        dis.readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private data class RawEntry(
        val type: ReplayEntryType,
        val offsetMs: Long,
        val payload: ByteArray,
    )
}

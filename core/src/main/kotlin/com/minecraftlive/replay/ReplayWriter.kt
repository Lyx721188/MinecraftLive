package com.minecraftlive.replay

import com.minecraftlive.protocol.ChatMessage
import com.minecraftlive.protocol.HostSnapshot
import com.minecraftlive.protocol.PROTOCOL_VERSION
import com.minecraftlive.protocol.ProtocolCodec
import com.minecraftlive.protocol.SUPPORTED_MC_VERSION
import com.minecraftlive.relay.RoomMirrorCache
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPOutputStream

class ReplayWriter @JvmOverloads constructor(
    val outputPath: Path,
    private val hostName: String,
    initialDimension: String = "minecraft:overworld",
    private val keyframeIntervalMs: Long = DEFAULT_KEYFRAME_INTERVAL_MS,
    private val mcVersion: String = SUPPORTED_MC_VERSION,
) : Closeable {
    private val lock = Any()
    private val mirrorCache = RoomMirrorCache()
    private val startedAtMs: Long = System.currentTimeMillis()
    private val dos: DataOutputStream

    @Volatile
    private var closed: Boolean = false

    @Volatile
    var frameCount: Int = 0
        private set

    @Volatile
    var lastError: String? = null
        private set

    private var lastKeyframeOffsetMs: Long = Long.MIN_VALUE
    private var lastRecordedOffsetMs: Long = 0L
    private var lastDimension: String = ""

    init {
        outputPath.parent?.let { Files.createDirectories(it) }
        val gzip = GZIPOutputStream(BufferedOutputStream(Files.newOutputStream(outputPath)), true)
        dos = DataOutputStream(gzip)
        dos.writeInt(REPLAY_MAGIC)
        dos.writeInt(REPLAY_FORMAT_VERSION)
        dos.writeInt(PROTOCOL_VERSION)
        writeString(dos, mcVersion.ifBlank { SUPPORTED_MC_VERSION })
        dos.writeLong(startedAtMs)
        writeString(dos, hostName.ifBlank { "Host" })
        writeString(dos, initialDimension.ifBlank { "minecraft:overworld" })
        dos.flush()
    }

    fun isClosed(): Boolean = closed

    fun elapsedMs(): Long {
        return (System.currentTimeMillis() - startedAtMs).coerceAtLeast(lastRecordedOffsetMs)
    }

    fun recordSnapshot(snapshot: HostSnapshot) {
        synchronized(lock) {
            if (closed) return
            val offsetMs = nextOffsetMsLocked()
            try {
                mirrorCache.applySnapshot(snapshot)

                val needKeyframe = frameCount == 0 ||
                    snapshot.isKeyframe ||
                    lastDimension != snapshot.dimensionKey ||
                    (offsetMs - lastKeyframeOffsetMs) >= keyframeIntervalMs

                if (needKeyframe) {
                    val keyframeBase = mirrorCache.buildBootstrapSnapshots(Int.MAX_VALUE, Int.MAX_VALUE).firstOrNull()
                        ?: snapshot.copy(isKeyframe = true)
                    val fullKeyframe = keyframeBase.copy(
                        blockEvents = snapshot.blockEvents,
                        sounds = snapshot.sounds,
                        particles = snapshot.particles,
                        isKeyframe = true,
                    )
                    val payload = ProtocolCodec.encodeHostSnapshotPayload(fullKeyframe)
                    writeEntry(ReplayEntryType.KEYFRAME, offsetMs, payload)
                    lastKeyframeOffsetMs = offsetMs
                    lastDimension = snapshot.dimensionKey
                } else {
                    val delta = if (snapshot.isKeyframe) snapshot.copy(isKeyframe = false) else snapshot
                    val payload = ProtocolCodec.encodeHostSnapshotPayload(delta)
                    writeEntry(ReplayEntryType.SNAPSHOT, offsetMs, payload)
                }
                frameCount++
                dos.flush()
            } catch (e: IOException) {
                lastError = e.message ?: "IOException"
                closeSilently()
            }
        }
    }

    fun recordChat(chat: ChatMessage) {
        synchronized(lock) {
            if (closed) return
            val offsetMs = nextOffsetMsLocked()
            try {
                val payload = ProtocolCodec.encodeChatPayload(chat)
                writeEntry(ReplayEntryType.CHAT, offsetMs, payload)
                frameCount++
                dos.flush()
            } catch (e: IOException) {
                lastError = e.message ?: "IOException"
                closeSilently()
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try {
                dos.flush()
                dos.close()
            } catch (e: IOException) {
                lastError = e.message ?: "IOException"
            }
        }
    }

    private fun closeSilently() {
        closed = true
        try {
            dos.close()
        } catch (_: IOException) {
        }
    }

    private fun nextOffsetMsLocked(): Long {
        val raw = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
        val monotonic = maxOf(raw, lastRecordedOffsetMs)
        lastRecordedOffsetMs = monotonic
        return monotonic
    }

    @Throws(IOException::class)
    private fun writeEntry(type: ReplayEntryType, offsetMs: Long, payload: ByteArray) {
        dos.writeByte(type.ordinal)
        dos.writeLong(offsetMs)
        dos.writeInt(payload.size)
        dos.write(payload)
    }

    @Throws(IOException::class)
    private fun writeString(dos: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        dos.writeInt(bytes.size)
        dos.write(bytes)
    }

    companion object {
        const val DEFAULT_KEYFRAME_INTERVAL_MS: Long = 10_000L
    }
}

package com.minecraftlive.replay

import com.minecraftlive.protocol.ChatMessage
import com.minecraftlive.protocol.HostSnapshot
import java.nio.file.Path

const val REPLAY_MAGIC: Int = 0x4D434C56
const val REPLAY_FORMAT_VERSION: Int = 1

enum class ReplayEntryType {
    KEYFRAME,
    SNAPSHOT,
    CHAT,
}

data class ReplayHeader(
    val formatVersion: Int,
    val protocolVersion: Int,
    val mcVersion: String,
    val startedAtMs: Long,
    val hostName: String,
    val initialDimension: String,
)

data class ReplayEntry(
    val type: ReplayEntryType,
    val timestampOffsetMs: Long,
    val snapshot: HostSnapshot? = null,
    val chat: ChatMessage? = null,
)

data class ReplaySummary(
    val file: Path,
    val header: ReplayHeader,
    val durationMs: Long,
    val entryCount: Int,
    val keyframeCount: Int,
    val fileSizeBytes: Long,
)

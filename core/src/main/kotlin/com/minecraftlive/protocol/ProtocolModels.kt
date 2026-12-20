package com.minecraftlive.protocol

import java.util.UUID

const val PROTOCOL_VERSION: Int = 2
const val SUPPORTED_MC_VERSION: String = "1.21.1"
const val DEFAULT_ROOM_CODE: String = "default"

enum class MessageType {
    HOST_HELLO,
    VIEWER_HELLO,
    HOST_SNAPSHOT,
    VIEWER_CONTROL,
    ROOM_STATE,
    ERROR,
    REPOSITION,
    CLOSE,
    HEARTBEAT,
    ACK,
    CHAT_MESSAGE,
    HOST_ADMIN,
}

enum class RoomStatus {
    OPEN,
    CLOSING,
    CLOSED,
}

enum class ViewerIntent {
    REQUEST_JOIN,
    HEARTBEAT,
    LEAVE,
}

enum class CameraMode {
    FREE_SPECTATOR,
    FOLLOW_HOST,
}

enum class ChatSenderRole {
    HOST,
    VIEWER,
    SYSTEM,
}

enum class AdminAction {
    KICK_VIEWER,
    BAN_VIEWER,
    UNBAN_ALL,
    SET_CHAT_ENABLED,
}

enum class ErrorCode {
    VERSION_MISMATCH,
    ROOM_FULL,
    HOST_OFFLINE,
    OUT_OF_RANGE_REPOSITION,
    UNSUPPORTED_MC_VERSION,
    INVALID_PASSCODE,
    UNAUTHORIZED_HOST,
    BANNED,
    ROOM_NOT_FOUND,
    HOST_ALREADY_PRESENT,
    CHAT_DISABLED,
    RATE_LIMITED,
    INVALID_PACKET,
}

enum class CloseReasonCode {
    HOST_CLOSED,
    HOST_DISCONNECTED,
    HEARTBEAT_TIMEOUT,
    KICKED_BY_HOST,
    BANNED_BY_HOST,
    SERVER_SHUTDOWN,
    CLIENT_LEFT,
}

data class ChunkSectionData(
    val sectionY: Int,
    val palette: IntArray,
    val rleData: ByteArray,
    val biomePalette: List<String> = emptyList(),
    val biomeIndices: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChunkSectionData) return false
        return sectionY == other.sectionY &&
            palette.contentEquals(other.palette) &&
            rleData.contentEquals(other.rleData) &&
            biomePalette == other.biomePalette &&
            biomeIndices.contentEquals(other.biomeIndices)
    }

    override fun hashCode(): Int {
        var result = sectionY
        result = 31 * result + palette.contentHashCode()
        result = 31 * result + rleData.contentHashCode()
        result = 31 * result + biomePalette.hashCode()
        result = 31 * result + biomeIndices.contentHashCode()
        return result
    }
}

data class ChunkColumnData(
    val chunkPos: Long,
    val minSectionY: Int,
    val sections: List<ChunkSectionData>,
)

data class BlockDiff(
    val blockPos: Long,
    val blockStateId: Int,
)

data class BlockEntitySync(
    val blockPos: Long,
    val typeKey: String,
    val nbtBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BlockEntitySync) return false
        return blockPos == other.blockPos &&
            typeKey == other.typeKey &&
            nbtBytes.contentEquals(other.nbtBytes)
    }

    override fun hashCode(): Int {
        var result = blockPos.hashCode()
        result = 31 * result + typeKey.hashCode()
        result = 31 * result + nbtBytes.contentHashCode()
        return result
    }
}

data class BlockEventSync(
    val blockPos: Long,
    val blockKey: String,
    val b0: Int,
    val b1: Int,
)

data class EquipmentEntry(
    val slotOrdinal: Int,
    val itemKey: String,
    val enchanted: Boolean,
)

data class PlayerSkinData(
    val uuid: UUID,
    val playerName: String,
    val textureValue: String,
    val textureSignature: String,
)

data class EntitySync(
    val uuid: UUID,
    val typeKey: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val vx: Float,
    val vy: Float,
    val vz: Float,
    val yaw: Float,
    val pitch: Float,
    val headYaw: Float,
    val poseOrdinal: Int,
    val flags: Int,
    val displayName: String,
    val equipment: List<EquipmentEntry>,
    val carriedItemKey: String = "",
) {
    companion object {
        const val FLAG_HOST_PLAYER: Int = 1 shl 0
        const val FLAG_SNEAKING: Int = 1 shl 1
        const val FLAG_SPRINTING: Int = 1 shl 2
        const val FLAG_SWIMMING: Int = 1 shl 3
        const val FLAG_GLOWING: Int = 1 shl 4
        const val FLAG_INVISIBLE: Int = 1 shl 5
        const val FLAG_FALL_FLYING: Int = 1 shl 6
        const val FLAG_SWING_MAIN_HAND: Int = 1 shl 7
        const val FLAG_SWING_OFF_HAND: Int = 1 shl 8
        const val FLAG_ON_FIRE: Int = 1 shl 9
    }
}

data class SoundSync(
    val soundKey: String,
    val sourceOrdinal: Int,
    val x: Double,
    val y: Double,
    val z: Double,
    val volume: Float,
    val pitch: Float,
)

data class ParticleSync(
    val particleKey: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val dx: Float,
    val dy: Float,
    val dz: Float,
    val speed: Float,
    val count: Int,
)

data class WorldEnvironment(
    val gameTime: Long = 0L,
    val dayTime: Long = 6000L,
    val rainLevel: Float = 0f,
    val thunderLevel: Float = 0f,
)

data class CameraState(
    val dimensionKey: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    val pitch: Float,
)

data class HostSnapshot(
    val dimensionKey: String,
    val loadedChunkSet: LongArray,
    val chunkColumns: List<ChunkColumnData>,
    val blockDiffs: List<BlockDiff>,
    val blockEntities: List<BlockEntitySync>,
    val blockEvents: List<BlockEventSync>,
    val entityDiffs: List<EntitySync>,
    val playerSkins: List<PlayerSkinData>,
    val sounds: List<SoundSync>,
    val particles: List<ParticleSync>,
    val environment: WorldEnvironment,
    val playerCamera: CameraState,
    val sequence: Long,
    val isKeyframe: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HostSnapshot) return false
        return dimensionKey == other.dimensionKey &&
            loadedChunkSet.contentEquals(other.loadedChunkSet) &&
            chunkColumns == other.chunkColumns &&
            blockDiffs == other.blockDiffs &&
            blockEntities == other.blockEntities &&
            blockEvents == other.blockEvents &&
            entityDiffs == other.entityDiffs &&
            playerSkins == other.playerSkins &&
            sounds == other.sounds &&
            particles == other.particles &&
            environment == other.environment &&
            playerCamera == other.playerCamera &&
            sequence == other.sequence &&
            isKeyframe == other.isKeyframe
    }

    override fun hashCode(): Int {
        var result = dimensionKey.hashCode()
        result = 31 * result + loadedChunkSet.contentHashCode()
        result = 31 * result + chunkColumns.hashCode()
        result = 31 * result + blockDiffs.hashCode()
        result = 31 * result + blockEntities.hashCode()
        result = 31 * result + blockEvents.hashCode()
        result = 31 * result + entityDiffs.hashCode()
        result = 31 * result + playerSkins.hashCode()
        result = 31 * result + sounds.hashCode()
        result = 31 * result + particles.hashCode()
        result = 31 * result + environment.hashCode()
        result = 31 * result + playerCamera.hashCode()
        result = 31 * result + sequence.hashCode()
        result = 31 * result + isKeyframe.hashCode()
        return result
    }
}

data class ViewerControl(
    val viewerIntent: ViewerIntent,
    val cameraMode: CameraMode,
    val cameraX: Double,
    val cameraY: Double,
    val cameraZ: Double,
)

data class HelloPayload(
    val displayName: String,
    val mcVersion: String,
    val roomCode: String = DEFAULT_ROOM_CODE,
    val passcode: String = "",
    val hostToken: String = "",
    val requestedMaxViewers: Int = 5,
    val requestedTickRate: Int = 20,
)

data class ViewerInfo(
    val sessionId: UUID,
    val displayName: String,
    val latencyMs: Int,
    val cameraMode: CameraMode,
    val connectedAtMs: Long,
)

data class RoomState(
    val roomId: UUID,
    val roomCode: String,
    val hostSessionId: UUID,
    val hostDisplayName: String,
    val dimensionKey: String,
    val viewerCount: Int,
    val maxViewers: Int,
    val avgLatencyMs: Int,
    val bytesPerSec: Long,
    val status: RoomStatus,
    val chatEnabled: Boolean,
    val viewers: List<ViewerInfo>,
    val mcVersion: String = "",
)

object McVersionCompat {
    @JvmStatic
    fun familyKey(raw: String?): String {
        val v = raw?.trim() ?: ""
        return when (v) {
            "1.16.4", "1.16.5" -> "1.16.4-1.16.5"
            "1.20", "1.20.1" -> "1.20-1.20.1"
            "1.21", "1.21.1" -> "1.21-1.21.1"
            "1.21.6", "1.21.7", "1.21.8" -> "1.21.6-1.21.8"
            "1.21.9", "1.21.10" -> "1.21.9-1.21.10"
            else -> v
        }
    }

    @JvmStatic
    fun areCompatible(hostVersion: String?, viewerVersion: String?): Boolean {
        val h = hostVersion?.trim() ?: ""
        val v = viewerVersion?.trim() ?: ""
        if (h.isEmpty() || v.isEmpty()) {
            return true
        }
        return familyKey(h) == familyKey(v)
    }
}

data class ChatMessage(
    val senderId: UUID,
    val senderName: String,
    val senderRole: ChatSenderRole,
    val content: String,
    val timestampMs: Long,
)

data class HostAdminCommand(
    val action: AdminAction,
    val targetSessionId: UUID,
    val flag: Boolean = false,
    val reason: String = "",
)

data class ErrorPayload(
    val errorCode: ErrorCode,
    val detail: String = "",
)

data class RepositionPayload(
    val x: Double,
    val y: Double,
    val z: Double,
    val reasonCode: ErrorCode = ErrorCode.OUT_OF_RANGE_REPOSITION,
)

data class ClosePayload(
    val reasonCode: CloseReasonCode,
    val detail: String = "",
)

data class ProtocolEnvelope(
    val protocolVersion: Int,
    val messageType: MessageType,
    val sessionToken: UUID,
    val payloadLength: Int,
)

data class DecodedFrame(
    val envelope: ProtocolEnvelope,
    val payload: Any?,
)

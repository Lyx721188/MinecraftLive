package com.minecraftlive.protocol

import com.minecraftlive.relay.ChunkMath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

class ProtocolCodecTest {
    @Test
    fun `round trips rich host snapshot with chunks block entities skins sounds particles`() {
        val session = UUID.randomUUID()
        val blocks = IntArray(ChunkSectionCodec.SECTION_BLOCK_COUNT) { if (it < 512) 1 else 0 }
        val section = ChunkSectionCodec.encodeBlockStates(
            sectionY = 4,
            blockStates4096 = blocks,
            biomePalette = listOf("minecraft:plains", "minecraft:river"),
            biomeIndices = ByteArray(ChunkSectionCodec.BIOME_QUART_COUNT) { (it % 2).toByte() },
        )
        val chunkPos = ChunkMath.pack(1, -2)
        val blockPos = ChunkMath.packBlockPos(18, 66, -28)
        val hostUuid = UUID.randomUUID()

        val snapshot = HostSnapshot(
            dimensionKey = "minecraft:overworld",
            loadedChunkSet = longArrayOf(chunkPos, ChunkMath.pack(0, 0)),
            chunkColumns = listOf(ChunkColumnData(chunkPos, -4, listOf(section))),
            blockDiffs = listOf(BlockDiff(blockPos, 78)),
            blockEntities = listOf(BlockEntitySync(blockPos, "minecraft:sign", byteArrayOf(10, 0, 1, 2, 0))),
            blockEvents = listOf(BlockEventSync(blockPos, "minecraft:chest", 1, 1)),
            entityDiffs = listOf(
                EntitySync(
                    uuid = hostUuid,
                    typeKey = "minecraft:player",
                    x = 18.5,
                    y = 66.0,
                    z = -28.25,
                    vx = 0.1f,
                    vy = 0.0f,
                    vz = -0.2f,
                    yaw = 90f,
                    pitch = 12f,
                    headYaw = 95f,
                    poseOrdinal = 5,
                    flags = EntitySync.FLAG_HOST_PLAYER or EntitySync.FLAG_SNEAKING,
                    displayName = "Alex",
                    equipment = listOf(EquipmentEntry(0, "minecraft:diamond_sword", true)),
                    carriedItemKey = "",
                ),
            ),
            playerSkins = listOf(PlayerSkinData(hostUuid, "Alex", "base64tex", "sig")),
            sounds = listOf(SoundSync("minecraft:block.stone.place", 4, 18.5, 66.0, -28.5, 1.0f, 1.1f)),
            particles = listOf(ParticleSync("minecraft:flame", 18.5, 67.0, -28.5, 0.1f, 0.2f, 0.1f, 0.05f, 8)),
            environment = WorldEnvironment(12345L, 18000L, 0.8f, 0.4f),
            playerCamera = CameraState("minecraft:overworld", 18.5, 67.62, -28.25, 90f, 12f),
            sequence = 42L,
            isKeyframe = true,
        )

        val bytes = ProtocolCodec.encode(MessageType.HOST_SNAPSHOT, session, snapshot)
        val decoded = ProtocolCodec.decode(bytes)

        assertEquals(PROTOCOL_VERSION, decoded.envelope.protocolVersion)
        assertEquals(MessageType.HOST_SNAPSHOT, decoded.envelope.messageType)
        assertEquals(session, decoded.envelope.sessionToken)
        assertTrue(decoded.payload is HostSnapshot)
        assertEquals(snapshot, decoded.payload)
    }

    @Test
    fun `round trips all control chat admin hello and status payloads`() {
        val session = UUID.randomUUID()
        val hello = HelloPayload("Steve", SUPPORTED_MC_VERSION, "room-1", "pass123", "tok-abc", 10, 20)
        assertEquals(hello, ProtocolCodec.decode(ProtocolCodec.encode(MessageType.HOST_HELLO, session, hello)).payload)
        assertEquals(hello, ProtocolCodec.decode(ProtocolCodec.encode(MessageType.VIEWER_HELLO, session, hello)).payload)

        val control = ViewerControl(ViewerIntent.REQUEST_JOIN, CameraMode.FOLLOW_HOST, -12.5, 70.0, 64.25)
        assertEquals(control, ProtocolCodec.decode(ProtocolCodec.encode(MessageType.VIEWER_CONTROL, session, control)).payload)

        val state = RoomState(
            roomId = UUID.randomUUID(),
            roomCode = "room-1",
            hostSessionId = UUID.randomUUID(),
            hostDisplayName = "Steve",
            dimensionKey = "minecraft:the_nether",
            viewerCount = 1,
            maxViewers = 10,
            avgLatencyMs = 24,
            bytesPerSec = 65535L,
            status = RoomStatus.OPEN,
            chatEnabled = true,
            viewers = listOf(ViewerInfo(UUID.randomUUID(), "Bob", 24, CameraMode.FREE_SPECTATOR, 9999L)),
            mcVersion = "1.20.1",
        )
        assertEquals(state, ProtocolCodec.decode(ProtocolCodec.encode(MessageType.ROOM_STATE, session, state)).payload)

        assertTrue(McVersionCompat.areCompatible("1.16.4", "1.16.5"))
        assertTrue(McVersionCompat.areCompatible("1.20", "1.20.1"))
        assertTrue(McVersionCompat.areCompatible("1.21", "1.21.1"))
        assertTrue(McVersionCompat.areCompatible("1.21.6", "1.21.8"))
        assertTrue(McVersionCompat.areCompatible("1.21.9", "1.21.10"))
        assertTrue(!McVersionCompat.areCompatible("1.16.5", "1.21.1"))
        assertTrue(!McVersionCompat.areCompatible("1.20.1", "1.21.4"))

        val chat = ChatMessage(UUID.randomUUID(), "Bob", ChatSenderRole.VIEWER, "Hello world!", 123456L)
        assertEquals(chat, ProtocolCodec.decode(ProtocolCodec.encode(MessageType.CHAT_MESSAGE, session, chat)).payload)

        val admin = HostAdminCommand(AdminAction.BAN_VIEWER, UUID.randomUUID(), false, "spam")
        assertEquals(admin, ProtocolCodec.decode(ProtocolCodec.encode(MessageType.HOST_ADMIN, session, admin)).payload)

        val err = ErrorPayload(ErrorCode.INVALID_PASSCODE, "bad")
        assertEquals(err, ProtocolCodec.decode(ProtocolCodec.encode(MessageType.ERROR, session, err)).payload)

        val repo = RepositionPayload(8.0, 80.0, -8.0, ErrorCode.OUT_OF_RANGE_REPOSITION)
        assertEquals(repo, ProtocolCodec.decode(ProtocolCodec.encode(MessageType.REPOSITION, session, repo)).payload)

        val close = ClosePayload(CloseReasonCode.KICKED_BY_HOST, "bye")
        assertEquals(close, ProtocolCodec.decode(ProtocolCodec.encode(MessageType.CLOSE, session, close)).payload)

        assertEquals(77777L, ProtocolCodec.decode(ProtocolCodec.encode(MessageType.HEARTBEAT, session, 77777L)).payload)
        assertEquals("room-1", ProtocolCodec.decode(ProtocolCodec.encode(MessageType.ACK, session, "room-1")).payload)
    }

    @Test
    fun `rejects invalid message type and absurd allocations without oom`() {
        val invalidBytes = ByteArray(32)
        invalidBytes[3] = PROTOCOL_VERSION.toByte()
        invalidBytes[4] = 99
        assertThrows(IOException::class.java) {
            ProtocolCodec.decode(invalidBytes)
        }

        // Absurd loadedChunkSet count in HOST_SNAPSHOT
        val badChunksPayload = ByteArrayOutputStream()
        DataOutputStream(badChunksPayload).use { dos ->
            putString(dos, "minecraft:overworld")
            dos.writeLong(1L)
            dos.writeBoolean(false)
            dos.writeInt(Int.MAX_VALUE)
        }
        assertThrows(IOException::class.java) {
            ProtocolCodec.decode(craftFrame(MessageType.HOST_SNAPSHOT, badChunksPayload.toByteArray()))
        }

        // Negative column count in HOST_SNAPSHOT
        val badNegativePayload = ByteArrayOutputStream()
        DataOutputStream(badNegativePayload).use { dos ->
            putString(dos, "minecraft:overworld")
            dos.writeLong(1L)
            dos.writeBoolean(false)
            dos.writeInt(0)
            dos.writeInt(-1)
        }
        assertThrows(IOException::class.java) {
            ProtocolCodec.decode(craftFrame(MessageType.HOST_SNAPSHOT, badNegativePayload.toByteArray()))
        }

        // Absurd string size in ACK
        val badStringPayload = ByteArrayOutputStream()
        DataOutputStream(badStringPayload).use { dos ->
            dos.writeInt(Int.MAX_VALUE)
        }
        assertThrows(IOException::class.java) {
            ProtocolCodec.decode(craftFrame(MessageType.ACK, badStringPayload.toByteArray()))
        }

        // Declared payload length exceeds remaining bytes
        val badHeaderOut = ByteArrayOutputStream()
        DataOutputStream(badHeaderOut).use { dos ->
            dos.writeInt(PROTOCOL_VERSION)
            dos.writeByte(MessageType.ACK.ordinal)
            dos.writeLong(0L)
            dos.writeLong(0L)
            dos.writeInt(Int.MAX_VALUE)
        }
        assertThrows(IOException::class.java) {
            ProtocolCodec.decode(badHeaderOut.toByteArray())
        }
    }

    private fun craftFrame(messageType: MessageType, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { dos ->
            dos.writeInt(PROTOCOL_VERSION)
            dos.writeByte(messageType.ordinal)
            dos.writeLong(0L)
            dos.writeLong(0L)
            dos.writeInt(payload.size)
            dos.write(payload)
        }
        return out.toByteArray()
    }

    private fun putString(dos: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        dos.writeInt(bytes.size)
        dos.write(bytes)
    }
}

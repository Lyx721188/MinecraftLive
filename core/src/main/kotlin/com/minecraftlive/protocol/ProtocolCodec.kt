package com.minecraftlive.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

object ProtocolCodec {
    const val MAX_PAYLOAD_BYTES: Int = 16 * 1024 * 1024
    private const val MAX_CHUNK_COUNT: Int = 16_384
    private const val MAX_CHUNK_COLUMNS: Int = 512
    private const val MAX_SECTIONS_PER_COLUMN: Int = 64
    private const val MAX_PALETTE_SIZE: Int = ChunkSectionCodec.SECTION_BLOCK_COUNT
    private const val MAX_RLE_BYTES: Int = 32_768
    private const val MAX_BIOME_PALETTE: Int = ChunkSectionCodec.BIOME_QUART_COUNT
    private const val MAX_BIOME_INDICES: Int = ChunkSectionCodec.BIOME_QUART_COUNT
    private const val MAX_BLOCK_DIFFS: Int = 131_072
    private const val MAX_BLOCK_ENTITIES: Int = 16_384
    private const val MAX_NBT_BYTES: Int = 65_536
    private const val MAX_BLOCK_EVENTS: Int = 4_096
    private const val MAX_ENTITY_DIFFS: Int = 4_096
    private const val MAX_EQUIPMENT_PER_ENTITY: Int = 16
    private const val MAX_PLAYER_SKINS: Int = 512
    private const val MAX_SOUNDS: Int = 1_024
    private const val MAX_PARTICLES: Int = 1_024
    private const val MAX_VIEWER_INFOS: Int = 256
    private const val MAX_STRING_BYTES: Int = 32_768

    private const val MIN_SECTION_BYTES: Int = 5 * Int.SIZE_BYTES
    private const val MIN_COLUMN_BYTES: Int = Long.SIZE_BYTES + 2 * Int.SIZE_BYTES
    private const val MIN_BLOCK_DIFF_BYTES: Int = Long.SIZE_BYTES + Int.SIZE_BYTES
    private const val MIN_BLOCK_ENTITY_BYTES: Int = Long.SIZE_BYTES + 2 * Int.SIZE_BYTES
    private const val MIN_BLOCK_EVENT_BYTES: Int = Long.SIZE_BYTES + 3 * Int.SIZE_BYTES
    private const val MIN_EQUIPMENT_BYTES: Int = 1 + Int.SIZE_BYTES + 1
    private const val MIN_ENTITY_SYNC_BYTES: Int =
        2 * Long.SIZE_BYTES + 5 * Int.SIZE_BYTES + 3 * Double.SIZE_BYTES + 6 * Float.SIZE_BYTES
    private const val MIN_PLAYER_SKIN_BYTES: Int = 2 * Long.SIZE_BYTES + 3 * Int.SIZE_BYTES
    private const val MIN_SOUND_BYTES: Int = Int.SIZE_BYTES + 1 + 3 * Double.SIZE_BYTES + 2 * Float.SIZE_BYTES
    private const val MIN_PARTICLE_BYTES: Int = 2 * Int.SIZE_BYTES + 3 * Double.SIZE_BYTES + 4 * Float.SIZE_BYTES
    private const val MIN_VIEWER_INFO_BYTES: Int = 2 * Long.SIZE_BYTES + 2 * Int.SIZE_BYTES + 1 + Long.SIZE_BYTES

    @JvmStatic
    @Throws(IOException::class)
    fun encode(messageType: MessageType, sessionToken: UUID, payload: Any?): ByteArray {
        val payloadBytes = encodePayload(messageType, payload)
        if (payloadBytes.size > MAX_PAYLOAD_BYTES) {
            throw IOException("Payload exceeds max limit: ${payloadBytes.size}")
        }
        val envelope = ProtocolEnvelope(
            protocolVersion = PROTOCOL_VERSION,
            messageType = messageType,
            sessionToken = sessionToken,
            payloadLength = payloadBytes.size,
        )

        val out = ByteArrayOutputStream(25 + payloadBytes.size)
        DataOutputStream(out).use { dos ->
            dos.writeInt(envelope.protocolVersion)
            dos.writeByte(envelope.messageType.ordinal)
            dos.writeLong(envelope.sessionToken.mostSignificantBits)
            dos.writeLong(envelope.sessionToken.leastSignificantBits)
            dos.writeInt(envelope.payloadLength)
            dos.write(payloadBytes)
        }
        return out.toByteArray()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun decode(frameBytes: ByteArray): DecodedFrame {
        DataInputStream(ByteArrayInputStream(frameBytes)).use { dis ->
            val version = dis.readInt()
            val messageType = enumByOrdinal(MessageType.entries, dis.readUnsignedByte(), "MessageType")
            val sessionToken = UUID(dis.readLong(), dis.readLong())
            val payloadLength = dis.readInt()
            if (payloadLength < 0 || payloadLength > MAX_PAYLOAD_BYTES || payloadLength > dis.available()) {
                throw IOException("Invalid payload length: $payloadLength")
            }

            val payload = ByteArray(payloadLength)
            dis.readFully(payload)

            val envelope = ProtocolEnvelope(
                protocolVersion = version,
                messageType = messageType,
                sessionToken = sessionToken,
                payloadLength = payloadLength,
            )

            return DecodedFrame(envelope, decodePayload(messageType, payload))
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun encodeHostSnapshotPayload(snapshot: HostSnapshot): ByteArray {
        return encodePayload(MessageType.HOST_SNAPSHOT, snapshot)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun decodeHostSnapshotPayload(payloadBytes: ByteArray): HostSnapshot {
        if (payloadBytes.size > MAX_PAYLOAD_BYTES) {
            throw IOException("Snapshot payload exceeds max limit: ${payloadBytes.size}")
        }
        return decodePayload(MessageType.HOST_SNAPSHOT, payloadBytes) as HostSnapshot
    }

    @JvmStatic
    @Throws(IOException::class)
    fun encodeChatPayload(chat: ChatMessage): ByteArray {
        return encodePayload(MessageType.CHAT_MESSAGE, chat)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun decodeChatPayload(payloadBytes: ByteArray): ChatMessage {
        if (payloadBytes.size > MAX_PAYLOAD_BYTES) {
            throw IOException("Chat payload exceeds max limit: ${payloadBytes.size}")
        }
        return decodePayload(MessageType.CHAT_MESSAGE, payloadBytes) as ChatMessage
    }

    @Throws(IOException::class)
    private fun encodePayload(messageType: MessageType, payload: Any?): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { dos ->
            when (messageType) {
                MessageType.HOST_HELLO,
                MessageType.VIEWER_HELLO -> {
                    val data = payload as? HelloPayload ?: throw IOException("Expected HelloPayload")
                    writeString(dos, data.displayName)
                    writeString(dos, data.mcVersion)
                    writeString(dos, data.roomCode)
                    writeString(dos, data.passcode)
                    writeString(dos, data.hostToken)
                    dos.writeInt(data.requestedMaxViewers)
                    dos.writeInt(data.requestedTickRate)
                }

                MessageType.HOST_SNAPSHOT -> {
                    val data = payload as? HostSnapshot ?: throw IOException("Expected HostSnapshot")
                    writeHostSnapshot(dos, data)
                }

                MessageType.VIEWER_CONTROL -> {
                    val data = payload as? ViewerControl ?: throw IOException("Expected ViewerControl")
                    dos.writeByte(data.viewerIntent.ordinal)
                    dos.writeByte(data.cameraMode.ordinal)
                    dos.writeDouble(data.cameraX)
                    dos.writeDouble(data.cameraY)
                    dos.writeDouble(data.cameraZ)
                }

                MessageType.ROOM_STATE -> {
                    val data = payload as? RoomState ?: throw IOException("Expected RoomState")
                    writeUuid(dos, data.roomId)
                    writeString(dos, data.roomCode)
                    writeUuid(dos, data.hostSessionId)
                    writeString(dos, data.hostDisplayName)
                    writeString(dos, data.dimensionKey)
                    dos.writeInt(data.viewerCount)
                    dos.writeInt(data.maxViewers)
                    dos.writeInt(data.avgLatencyMs)
                    dos.writeLong(data.bytesPerSec)
                    dos.writeByte(data.status.ordinal)
                    dos.writeBoolean(data.chatEnabled)
                    writeString(dos, data.mcVersion)
                    dos.writeInt(data.viewers.size)
                    data.viewers.forEach { viewer ->
                        writeUuid(dos, viewer.sessionId)
                        writeString(dos, viewer.displayName)
                        dos.writeInt(viewer.latencyMs)
                        dos.writeByte(viewer.cameraMode.ordinal)
                        dos.writeLong(viewer.connectedAtMs)
                    }
                }

                MessageType.ERROR -> {
                    val data = payload as? ErrorPayload ?: throw IOException("Expected ErrorPayload")
                    dos.writeByte(data.errorCode.ordinal)
                    writeString(dos, data.detail)
                }

                MessageType.REPOSITION -> {
                    val data = payload as? RepositionPayload ?: throw IOException("Expected RepositionPayload")
                    dos.writeDouble(data.x)
                    dos.writeDouble(data.y)
                    dos.writeDouble(data.z)
                    dos.writeByte(data.reasonCode.ordinal)
                }

                MessageType.CLOSE -> {
                    val data = payload as? ClosePayload ?: throw IOException("Expected ClosePayload")
                    dos.writeByte(data.reasonCode.ordinal)
                    writeString(dos, data.detail)
                }

                MessageType.HEARTBEAT -> {
                    val timestamp = payload as? Long ?: 0L
                    dos.writeLong(timestamp)
                }

                MessageType.ACK -> {
                    val message = payload as? String ?: "ok"
                    writeString(dos, message)
                }

                MessageType.CHAT_MESSAGE -> {
                    val data = payload as? ChatMessage ?: throw IOException("Expected ChatMessage")
                    writeUuid(dos, data.senderId)
                    writeString(dos, data.senderName)
                    dos.writeByte(data.senderRole.ordinal)
                    writeString(dos, data.content)
                    dos.writeLong(data.timestampMs)
                }

                MessageType.HOST_ADMIN -> {
                    val data = payload as? HostAdminCommand ?: throw IOException("Expected HostAdminCommand")
                    dos.writeByte(data.action.ordinal)
                    writeUuid(dos, data.targetSessionId)
                    dos.writeBoolean(data.flag)
                    writeString(dos, data.reason)
                }
            }
        }
        return out.toByteArray()
    }

    @Throws(IOException::class)
    private fun decodePayload(messageType: MessageType, payload: ByteArray): Any? {
        DataInputStream(ByteArrayInputStream(payload)).use { dis ->
            val decoded = when (messageType) {
                MessageType.HOST_HELLO,
                MessageType.VIEWER_HELLO -> HelloPayload(
                    displayName = readString(dis),
                    mcVersion = readString(dis),
                    roomCode = readString(dis),
                    passcode = readString(dis),
                    hostToken = readString(dis),
                    requestedMaxViewers = dis.readInt(),
                    requestedTickRate = dis.readInt(),
                )

                MessageType.HOST_SNAPSHOT -> readHostSnapshot(dis)

                MessageType.VIEWER_CONTROL -> ViewerControl(
                    viewerIntent = enumByOrdinal(ViewerIntent.entries, dis.readUnsignedByte(), "ViewerIntent"),
                    cameraMode = enumByOrdinal(CameraMode.entries, dis.readUnsignedByte(), "CameraMode"),
                    cameraX = dis.readDouble(),
                    cameraY = dis.readDouble(),
                    cameraZ = dis.readDouble(),
                )

                MessageType.ROOM_STATE -> {
                    val roomId = readUuid(dis)
                    val roomCode = readString(dis)
                    val hostSessionId = readUuid(dis)
                    val hostDisplayName = readString(dis)
                    val dimensionKey = readString(dis)
                    val viewerCount = dis.readInt()
                    val maxViewers = dis.readInt()
                    val avgLatencyMs = dis.readInt()
                    val bytesPerSec = dis.readLong()
                    val status = enumByOrdinal(RoomStatus.entries, dis.readUnsignedByte(), "RoomStatus")
                    val chatEnabled = dis.readBoolean()
                    val mcVersion = readString(dis)
                    val viewerInfoCount = readElementCount(dis, MAX_VIEWER_INFOS, MIN_VIEWER_INFO_BYTES, "viewers")
                    val viewers = ArrayList<ViewerInfo>(viewerInfoCount)
                    repeat(viewerInfoCount) {
                        viewers += ViewerInfo(
                            sessionId = readUuid(dis),
                            displayName = readString(dis),
                            latencyMs = dis.readInt(),
                            cameraMode = enumByOrdinal(CameraMode.entries, dis.readUnsignedByte(), "CameraMode"),
                            connectedAtMs = dis.readLong(),
                        )
                    }
                    RoomState(
                        roomId = roomId,
                        roomCode = roomCode,
                        hostSessionId = hostSessionId,
                        hostDisplayName = hostDisplayName,
                        dimensionKey = dimensionKey,
                        viewerCount = viewerCount,
                        maxViewers = maxViewers,
                        avgLatencyMs = avgLatencyMs,
                        bytesPerSec = bytesPerSec,
                        status = status,
                        chatEnabled = chatEnabled,
                        viewers = viewers,
                        mcVersion = mcVersion,
                    )
                }

                MessageType.ERROR -> ErrorPayload(
                    errorCode = enumByOrdinal(ErrorCode.entries, dis.readUnsignedByte(), "ErrorCode"),
                    detail = readString(dis),
                )

                MessageType.REPOSITION -> RepositionPayload(
                    x = dis.readDouble(),
                    y = dis.readDouble(),
                    z = dis.readDouble(),
                    reasonCode = enumByOrdinal(ErrorCode.entries, dis.readUnsignedByte(), "ErrorCode"),
                )

                MessageType.CLOSE -> ClosePayload(
                    reasonCode = enumByOrdinal(CloseReasonCode.entries, dis.readUnsignedByte(), "CloseReasonCode"),
                    detail = readString(dis),
                )

                MessageType.HEARTBEAT -> dis.readLong()

                MessageType.ACK -> readString(dis)

                MessageType.CHAT_MESSAGE -> ChatMessage(
                    senderId = readUuid(dis),
                    senderName = readString(dis),
                    senderRole = enumByOrdinal(ChatSenderRole.entries, dis.readUnsignedByte(), "ChatSenderRole"),
                    content = readString(dis),
                    timestampMs = dis.readLong(),
                )

                MessageType.HOST_ADMIN -> HostAdminCommand(
                    action = enumByOrdinal(AdminAction.entries, dis.readUnsignedByte(), "AdminAction"),
                    targetSessionId = readUuid(dis),
                    flag = dis.readBoolean(),
                    reason = readString(dis),
                )
            }
            if (dis.available() != 0) {
                throw IOException("Unexpected trailing bytes in $messageType payload: ${dis.available()}")
            }
            return decoded
        }
    }

    @Throws(IOException::class)
    private fun writeHostSnapshot(dos: DataOutputStream, data: HostSnapshot) {
        writeString(dos, data.dimensionKey)
        dos.writeLong(data.sequence)
        dos.writeBoolean(data.isKeyframe)

        dos.writeInt(data.loadedChunkSet.size)
        data.loadedChunkSet.forEach(dos::writeLong)

        dos.writeInt(data.chunkColumns.size)
        data.chunkColumns.forEach { col ->
            dos.writeLong(col.chunkPos)
            dos.writeInt(col.minSectionY)
            dos.writeInt(col.sections.size)
            col.sections.forEach { sec ->
                dos.writeInt(sec.sectionY)
                dos.writeInt(sec.palette.size)
                sec.palette.forEach(dos::writeInt)
                writeByteArray(dos, sec.rleData, MAX_RLE_BYTES, "rleData")
                dos.writeInt(sec.biomePalette.size)
                sec.biomePalette.forEach { biomeKey -> writeString(dos, biomeKey) }
                writeByteArray(dos, sec.biomeIndices, MAX_BIOME_INDICES, "biomeIndices")
            }
        }

        dos.writeInt(data.blockDiffs.size)
        data.blockDiffs.forEach { diff ->
            dos.writeLong(diff.blockPos)
            dos.writeInt(diff.blockStateId)
        }

        dos.writeInt(data.blockEntities.size)
        data.blockEntities.forEach { be ->
            dos.writeLong(be.blockPos)
            writeString(dos, be.typeKey)
            writeByteArray(dos, be.nbtBytes, MAX_NBT_BYTES, "blockEntityNbt")
        }

        dos.writeInt(data.blockEvents.size)
        data.blockEvents.forEach { event ->
            dos.writeLong(event.blockPos)
            writeString(dos, event.blockKey)
            dos.writeInt(event.b0)
            dos.writeInt(event.b1)
        }

        dos.writeInt(data.entityDiffs.size)
        data.entityDiffs.forEach { entity ->
            writeUuid(dos, entity.uuid)
            writeString(dos, entity.typeKey)
            dos.writeDouble(entity.x)
            dos.writeDouble(entity.y)
            dos.writeDouble(entity.z)
            dos.writeFloat(entity.vx)
            dos.writeFloat(entity.vy)
            dos.writeFloat(entity.vz)
            dos.writeFloat(entity.yaw)
            dos.writeFloat(entity.pitch)
            dos.writeFloat(entity.headYaw)
            dos.writeInt(entity.poseOrdinal)
            dos.writeInt(entity.flags)
            writeString(dos, entity.displayName)
            dos.writeInt(entity.equipment.size)
            entity.equipment.forEach { eq ->
                dos.writeByte(eq.slotOrdinal)
                writeString(dos, eq.itemKey)
                dos.writeBoolean(eq.enchanted)
            }
            writeString(dos, entity.carriedItemKey)
        }

        dos.writeInt(data.playerSkins.size)
        data.playerSkins.forEach { skin ->
            writeUuid(dos, skin.uuid)
            writeString(dos, skin.playerName)
            writeString(dos, skin.textureValue)
            writeString(dos, skin.textureSignature)
        }

        dos.writeInt(data.sounds.size)
        data.sounds.forEach { sound ->
            writeString(dos, sound.soundKey)
            dos.writeByte(sound.sourceOrdinal)
            dos.writeDouble(sound.x)
            dos.writeDouble(sound.y)
            dos.writeDouble(sound.z)
            dos.writeFloat(sound.volume)
            dos.writeFloat(sound.pitch)
        }

        dos.writeInt(data.particles.size)
        data.particles.forEach { particle ->
            writeString(dos, particle.particleKey)
            dos.writeDouble(particle.x)
            dos.writeDouble(particle.y)
            dos.writeDouble(particle.z)
            dos.writeFloat(particle.dx)
            dos.writeFloat(particle.dy)
            dos.writeFloat(particle.dz)
            dos.writeFloat(particle.speed)
            dos.writeInt(particle.count)
        }

        dos.writeLong(data.environment.gameTime)
        dos.writeLong(data.environment.dayTime)
        dos.writeFloat(data.environment.rainLevel)
        dos.writeFloat(data.environment.thunderLevel)

        writeString(dos, data.playerCamera.dimensionKey)
        dos.writeDouble(data.playerCamera.x)
        dos.writeDouble(data.playerCamera.y)
        dos.writeDouble(data.playerCamera.z)
        dos.writeFloat(data.playerCamera.yaw)
        dos.writeFloat(data.playerCamera.pitch)
    }

    @Throws(IOException::class)
    private fun readHostSnapshot(dis: DataInputStream): HostSnapshot {
        val dimensionKey = readString(dis)
        val sequence = dis.readLong()
        val isKeyframe = dis.readBoolean()

        val loadedChunkCount = readElementCount(dis, MAX_CHUNK_COUNT, Long.SIZE_BYTES, "loadedChunkSet")
        val loadedChunks = LongArray(loadedChunkCount)
        for (i in loadedChunks.indices) {
            loadedChunks[i] = dis.readLong()
        }

        val columnCount = readElementCount(dis, MAX_CHUNK_COLUMNS, MIN_COLUMN_BYTES, "chunkColumns")
        val chunkColumns = ArrayList<ChunkColumnData>(columnCount)
        repeat(columnCount) {
            val chunkPos = dis.readLong()
            val minSectionY = dis.readInt()
            val sectionCount = readElementCount(dis, MAX_SECTIONS_PER_COLUMN, MIN_SECTION_BYTES, "sections")
            val sections = ArrayList<ChunkSectionData>(sectionCount)
            repeat(sectionCount) {
                val sectionY = dis.readInt()
                val paletteCount = readElementCount(dis, MAX_PALETTE_SIZE, Int.SIZE_BYTES, "sectionPalette")
                if (paletteCount == 0) {
                    throw IOException("Section palette must not be empty")
                }
                val palette = IntArray(paletteCount)
                for (p in palette.indices) {
                    palette[p] = dis.readInt()
                }
                val rleData = readByteArray(dis, MAX_RLE_BYTES, "rleData")
                val biomePaletteCount = readElementCount(dis, MAX_BIOME_PALETTE, Int.SIZE_BYTES, "biomePalette")
                val biomePalette = ArrayList<String>(biomePaletteCount)
                repeat(biomePaletteCount) {
                    biomePalette += readString(dis)
                }
                val biomeIndices = readByteArray(dis, MAX_BIOME_INDICES, "biomeIndices")
                if (biomeIndices.isNotEmpty() && biomeIndices.size != ChunkSectionCodec.BIOME_QUART_COUNT) {
                    throw IOException("Invalid biomeIndices size: ${biomeIndices.size}")
                }
                sections += ChunkSectionData(
                    sectionY = sectionY,
                    palette = palette,
                    rleData = rleData,
                    biomePalette = biomePalette,
                    biomeIndices = biomeIndices,
                )
            }
            chunkColumns += ChunkColumnData(chunkPos, minSectionY, sections)
        }

        val blockDiffCount = readElementCount(dis, MAX_BLOCK_DIFFS, MIN_BLOCK_DIFF_BYTES, "blockDiffs")
        val blockDiffs = ArrayList<BlockDiff>(blockDiffCount)
        repeat(blockDiffCount) {
            blockDiffs += BlockDiff(dis.readLong(), dis.readInt())
        }

        val blockEntityCount = readElementCount(dis, MAX_BLOCK_ENTITIES, MIN_BLOCK_ENTITY_BYTES, "blockEntities")
        val blockEntities = ArrayList<BlockEntitySync>(blockEntityCount)
        repeat(blockEntityCount) {
            blockEntities += BlockEntitySync(
                blockPos = dis.readLong(),
                typeKey = readString(dis),
                nbtBytes = readByteArray(dis, MAX_NBT_BYTES, "blockEntityNbt"),
            )
        }

        val blockEventCount = readElementCount(dis, MAX_BLOCK_EVENTS, MIN_BLOCK_EVENT_BYTES, "blockEvents")
        val blockEvents = ArrayList<BlockEventSync>(blockEventCount)
        repeat(blockEventCount) {
            blockEvents += BlockEventSync(
                blockPos = dis.readLong(),
                blockKey = readString(dis),
                b0 = dis.readInt(),
                b1 = dis.readInt(),
            )
        }

        val entityCount = readElementCount(dis, MAX_ENTITY_DIFFS, MIN_ENTITY_SYNC_BYTES, "entityDiffs")
        val entityDiffs = ArrayList<EntitySync>(entityCount)
        repeat(entityCount) {
            val uuid = readUuid(dis)
            val typeKey = readString(dis)
            val x = dis.readDouble()
            val y = dis.readDouble()
            val z = dis.readDouble()
            val vx = dis.readFloat()
            val vy = dis.readFloat()
            val vz = dis.readFloat()
            val yaw = dis.readFloat()
            val pitch = dis.readFloat()
            val headYaw = dis.readFloat()
            val poseOrdinal = dis.readInt()
            val flags = dis.readInt()
            val displayName = readString(dis)
            val equipCount = readElementCount(dis, MAX_EQUIPMENT_PER_ENTITY, MIN_EQUIPMENT_BYTES, "equipment")
            val equipment = ArrayList<EquipmentEntry>(equipCount)
            repeat(equipCount) {
                equipment += EquipmentEntry(
                    slotOrdinal = dis.readUnsignedByte(),
                    itemKey = readString(dis),
                    enchanted = dis.readBoolean(),
                )
            }
            val carriedItemKey = readString(dis)
            entityDiffs += EntitySync(
                uuid = uuid,
                typeKey = typeKey,
                x = x,
                y = y,
                z = z,
                vx = vx,
                vy = vy,
                vz = vz,
                yaw = yaw,
                pitch = pitch,
                headYaw = headYaw,
                poseOrdinal = poseOrdinal,
                flags = flags,
                displayName = displayName,
                equipment = equipment,
                carriedItemKey = carriedItemKey,
            )
        }

        val skinCount = readElementCount(dis, MAX_PLAYER_SKINS, MIN_PLAYER_SKIN_BYTES, "playerSkins")
        val playerSkins = ArrayList<PlayerSkinData>(skinCount)
        repeat(skinCount) {
            playerSkins += PlayerSkinData(
                uuid = readUuid(dis),
                playerName = readString(dis),
                textureValue = readString(dis),
                textureSignature = readString(dis),
            )
        }

        val soundCount = readElementCount(dis, MAX_SOUNDS, MIN_SOUND_BYTES, "sounds")
        val sounds = ArrayList<SoundSync>(soundCount)
        repeat(soundCount) {
            sounds += SoundSync(
                soundKey = readString(dis),
                sourceOrdinal = dis.readUnsignedByte(),
                x = dis.readDouble(),
                y = dis.readDouble(),
                z = dis.readDouble(),
                volume = dis.readFloat(),
                pitch = dis.readFloat(),
            )
        }

        val particleCount = readElementCount(dis, MAX_PARTICLES, MIN_PARTICLE_BYTES, "particles")
        val particles = ArrayList<ParticleSync>(particleCount)
        repeat(particleCount) {
            particles += ParticleSync(
                particleKey = readString(dis),
                x = dis.readDouble(),
                y = dis.readDouble(),
                z = dis.readDouble(),
                dx = dis.readFloat(),
                dy = dis.readFloat(),
                dz = dis.readFloat(),
                speed = dis.readFloat(),
                count = dis.readInt(),
            )
        }

        val environment = WorldEnvironment(
            gameTime = dis.readLong(),
            dayTime = dis.readLong(),
            rainLevel = dis.readFloat(),
            thunderLevel = dis.readFloat(),
        )

        val camera = CameraState(
            dimensionKey = readString(dis),
            x = dis.readDouble(),
            y = dis.readDouble(),
            z = dis.readDouble(),
            yaw = dis.readFloat(),
            pitch = dis.readFloat(),
        )

        return HostSnapshot(
            dimensionKey = dimensionKey,
            loadedChunkSet = loadedChunks,
            chunkColumns = chunkColumns,
            blockDiffs = blockDiffs,
            blockEntities = blockEntities,
            blockEvents = blockEvents,
            entityDiffs = entityDiffs,
            playerSkins = playerSkins,
            sounds = sounds,
            particles = particles,
            environment = environment,
            playerCamera = camera,
            sequence = sequence,
            isKeyframe = isKeyframe,
        )
    }

    @Throws(IOException::class)
    private fun writeUuid(dos: DataOutputStream, uuid: UUID) {
        dos.writeLong(uuid.mostSignificantBits)
        dos.writeLong(uuid.leastSignificantBits)
    }

    @Throws(IOException::class)
    private fun readUuid(dis: DataInputStream): UUID {
        return UUID(dis.readLong(), dis.readLong())
    }

    @Throws(IOException::class)
    private fun writeString(dos: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_STRING_BYTES) {
            throw IOException("String size exceeds max limit: ${bytes.size}")
        }
        dos.writeInt(bytes.size)
        dos.write(bytes)
    }

    @Throws(IOException::class)
    private fun writeByteArray(dos: DataOutputStream, bytes: ByteArray, maxSize: Int, what: String) {
        if (bytes.size > maxSize) {
            throw IOException("$what size exceeds max limit: ${bytes.size}")
        }
        dos.writeInt(bytes.size)
        dos.write(bytes)
    }

    @Throws(IOException::class)
    private fun readByteArray(dis: DataInputStream, maxSize: Int, what: String): ByteArray {
        val size = dis.readInt()
        if (size < 0 || size > maxSize || size > dis.available()) {
            throw IOException("Invalid $what size: $size")
        }
        val bytes = ByteArray(size)
        dis.readFully(bytes)
        return bytes
    }

    @Throws(IOException::class)
    private fun readElementCount(dis: DataInputStream, maxCount: Int, minBytesPerElement: Int, what: String): Int {
        val count = dis.readInt()
        if (count < 0 || count > maxCount || count > dis.available() / minBytesPerElement) {
            throw IOException("Invalid $what count: $count")
        }
        return count
    }

    @Throws(IOException::class)
    private fun readString(dis: DataInputStream): String {
        val size = dis.readInt()
        if (size < 0 || size > MAX_STRING_BYTES || size > dis.available()) {
            throw IOException("Invalid string size: $size")
        }
        val bytes = ByteArray(size)
        dis.readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    @Throws(IOException::class)
    private fun <E : Enum<E>> enumByOrdinal(entries: List<E>, ordinal: Int, typeName: String): E {
        return entries.getOrElse(ordinal) {
            throw IOException("Invalid $typeName ordinal: $ordinal")
        }
    }
}

package com.minecraftlive.relay

import com.minecraftlive.protocol.AdminAction
import com.minecraftlive.protocol.BlockDiff
import com.minecraftlive.protocol.BlockEntitySync
import com.minecraftlive.protocol.CameraMode
import com.minecraftlive.protocol.ChatMessage
import com.minecraftlive.protocol.ChatSenderRole
import com.minecraftlive.protocol.ChunkColumnData
import com.minecraftlive.protocol.ClosePayload
import com.minecraftlive.protocol.CloseReasonCode
import com.minecraftlive.protocol.DecodedFrame
import com.minecraftlive.protocol.ErrorCode
import com.minecraftlive.protocol.ErrorPayload
import com.minecraftlive.protocol.HelloPayload
import com.minecraftlive.protocol.HostAdminCommand
import com.minecraftlive.protocol.HostSnapshot
import com.minecraftlive.protocol.McVersionCompat
import com.minecraftlive.protocol.MessageType
import com.minecraftlive.protocol.ProtocolCodec
import com.minecraftlive.protocol.RepositionPayload
import com.minecraftlive.protocol.RoomState
import com.minecraftlive.protocol.RoomStatus
import com.minecraftlive.protocol.ViewerControl
import com.minecraftlive.protocol.ViewerInfo
import com.minecraftlive.protocol.ViewerIntent
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import java.io.IOException
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class RoomInstance(
    val roomCode: String,
    initialMaxViewers: Int,
    initialTickRate: Int,
    initialPasscode: String,
    initialChatEnabled: Boolean,
) {
    val roomId: UUID = UUID.randomUUID()
    private val mirrorCache = RoomMirrorCache()
    private val metrics = RoomMetrics()
    private val snapshotThrottle = LatestOnlyThrottle<HostSnapshot>()
    private val viewers = ConcurrentHashMap<UUID, ViewerConnection>()
    private val bannedIdentities = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    var maxViewers: Int = initialMaxViewers.coerceIn(1, 32)
        private set

    @Volatile
    var tickRate: Int = initialTickRate.coerceIn(5, 20)
        private set

    @Volatile
    var passcode: String = initialPasscode
        private set

    @Volatile
    var chatEnabled: Boolean = initialChatEnabled
        private set

    @Volatile
    private var hostChannel: Channel? = null

    @Volatile
    private var hostSessionId: UUID = ZERO_UUID

    @Volatile
    private var hostDisplayName: String = "Host"

    @Volatile
    private var hostMcVersion: String = ""

    @Volatile
    private var status: RoomStatus = RoomStatus.CLOSED

    @Volatile
    private var lastBroadcastRoomStateMs: Long = 0L

    @Volatile
    private var lastPingBroadcastMs: Long = 0L

    fun hasActiveHost(): Boolean {
        return hostChannel?.isActive == true && status != RoomStatus.CLOSED
    }

    fun viewerCount(): Int = viewers.size

    fun loadedChunkCount(): Int = mirrorCache.loadedChunkCount()

    fun registerIncomingBytes(bytesCount: Int) {
        metrics.registerReceived(bytesCount)
    }

    fun ownsChannel(channel: Channel): Boolean {
        if (channel == hostChannel) return true
        return viewers.values.any { it.channel == channel }
    }

    fun snapshotRoomState(): RoomState {
        val now = System.currentTimeMillis()
        val viewerInfos = viewers.values
            .sortedBy { it.connectedAtMs }
            .map { viewer ->
                val measured = if (viewer.latencyMs >= 0) {
                    viewer.latencyMs
                } else {
                    (now - viewer.lastHeartbeatMs).toInt().coerceAtLeast(0)
                }
                ViewerInfo(
                    sessionId = viewer.sessionId,
                    displayName = viewer.displayName,
                    latencyMs = measured,
                    cameraMode = viewer.cameraMode,
                    connectedAtMs = viewer.connectedAtMs,
                )
            }
        val avgLatency = if (viewerInfos.isEmpty()) 0 else viewerInfos.map { it.latencyMs }.average().toInt()
        val dimensionKey = mirrorCache.latestSnapshot?.dimensionKey ?: ""

        return RoomState(
            roomId = roomId,
            roomCode = roomCode,
            hostSessionId = hostSessionId,
            hostDisplayName = hostDisplayName,
            dimensionKey = dimensionKey,
            viewerCount = viewerInfos.size,
            maxViewers = maxViewers,
            avgLatencyMs = avgLatency,
            bytesPerSec = metrics.bytesPerSecond(),
            status = status,
            chatEnabled = chatEnabled,
            viewers = viewerInfos,
            mcVersion = hostMcVersion,
        )
    }

    fun handleHostHello(
        channel: Channel,
        decoded: DecodedFrame,
        hello: HelloPayload,
        serverMaxViewersCap: Int,
        serverDefaultPasscode: String,
    ): Boolean {
        if (hasActiveHost() && hostChannel != channel) {
            sendErrorAndClose(channel, decoded.envelope.sessionToken, ErrorCode.HOST_ALREADY_PRESENT, roomCode)
            return false
        }

        mirrorCache.reset()
        snapshotThrottle.drain()
        bannedIdentities.clear()

        val cap = serverMaxViewersCap.coerceIn(1, 32)
        maxViewers = if (hello.requestedMaxViewers > 0) hello.requestedMaxViewers.coerceIn(1, cap) else cap
        tickRate = hello.requestedTickRate.coerceIn(5, 20)
        passcode = hello.passcode.ifEmpty { serverDefaultPasscode }
        hostChannel = channel
        hostSessionId = decoded.envelope.sessionToken
        hostDisplayName = sanitizeName(hello.displayName, "Host")
        hostMcVersion = hello.mcVersion.trim()
        status = RoomStatus.OPEN

        send(channel, MessageType.ACK, hostSessionId, roomCode)
        broadcastRoomState()
        return true
    }

    fun handleViewerHello(channel: Channel, decoded: DecodedFrame, hello: HelloPayload): Boolean {
        val sessionId = decoded.envelope.sessionToken
        if (!hasActiveHost()) {
            sendErrorAndClose(channel, sessionId, ErrorCode.HOST_OFFLINE)
            return false
        }
        if (!checkMcVersion(channel, sessionId, hello.mcVersion)) {
            return false
        }

        val cleanName = sanitizeName(hello.displayName, "Viewer")
        if (isBanned(channel, sessionId, cleanName)) {
            sendErrorAndClose(channel, sessionId, ErrorCode.BANNED)
            return false
        }
        if (passcode.isNotEmpty() && passcode != hello.passcode) {
            sendErrorAndClose(channel, sessionId, ErrorCode.INVALID_PASSCODE)
            return false
        }
        if (viewers.size >= maxViewers && !viewers.containsKey(sessionId)) {
            sendErrorAndClose(channel, sessionId, ErrorCode.ROOM_FULL)
            return false
        }

        val now = System.currentTimeMillis()
        val initialCam = mirrorCache.latestSnapshot?.playerCamera
        val viewer = ViewerConnection(
            sessionId = sessionId,
            displayName = cleanName,
            channel = channel,
            connectedAtMs = now,
            lastHeartbeatMs = now,
            cameraX = initialCam?.x ?: 0.0,
            cameraY = initialCam?.y ?: 128.0,
            cameraZ = initialCam?.z ?: 0.0,
        )
        viewers[sessionId] = viewer
        send(channel, MessageType.ACK, sessionId, roomCode)
        sendBootstrapToViewer(viewer)
        broadcastRoomState(now)
        return true
    }

    fun handleFrame(channel: Channel, decoded: DecodedFrame) {
        when (decoded.envelope.messageType) {
            MessageType.HOST_SNAPSHOT -> handleHostSnapshot(channel, decoded)
            MessageType.VIEWER_CONTROL -> handleViewerControl(channel, decoded)
            MessageType.HEARTBEAT -> updateHeartbeat(channel, decoded)
            MessageType.CHAT_MESSAGE -> handleChatMessage(channel, decoded)
            MessageType.HOST_ADMIN -> handleHostAdmin(channel, decoded)
            MessageType.CLOSE -> onChannelClosed(channel, CloseReasonCode.CLIENT_LEFT)
            else -> Unit
        }
    }

    fun onChannelClosed(channel: Channel, reasonCode: CloseReasonCode = CloseReasonCode.HOST_DISCONNECTED): Boolean {
        if (channel == hostChannel) {
            closeRoom(reasonCode)
            return true
        }
        val toRemove = viewers.entries.firstOrNull { it.value.channel == channel }?.key ?: return false
        viewers.remove(toRemove)
        if (status == RoomStatus.OPEN) {
            broadcastRoomState()
        }
        return false
    }

    fun closeRoom(reasonCode: CloseReasonCode, detail: String = "") {
        if (status == RoomStatus.CLOSED) {
            return
        }
        status = RoomStatus.CLOSING
        val closePayload = ClosePayload(reasonCode, detail)

        val viewerSnapshot = viewers.values.toList()
        viewerSnapshot.forEach { viewer ->
            send(viewer.channel, MessageType.CLOSE, viewer.sessionId, closePayload)
            viewer.channel.close()
        }
        viewers.clear()

        hostChannel?.let { channel ->
            if (channel.isActive) {
                send(channel, MessageType.CLOSE, hostSessionId, closePayload)
                channel.close()
            }
        }
        hostChannel = null
        hostMcVersion = ""
        snapshotThrottle.drain()
        mirrorCache.reset()
        status = RoomStatus.CLOSED
    }

    fun onTick(now: Long = System.currentTimeMillis()) {
        if (status != RoomStatus.OPEN || hostChannel?.isActive != true) {
            return
        }

        val snapshot = snapshotThrottle.drain()
        if (snapshot != null) {
            val viewersSnapshot = viewers.values.toList()
            if (viewersSnapshot.isNotEmpty()) {
                sendSnapshotBatches(viewersSnapshot, snapshot)
            }
        }

        enforceViewerHeartbeatsAndBounds(now)

        if (now - lastPingBroadcastMs >= PING_INTERVAL_MS) {
            hostChannel?.let { send(it, MessageType.HEARTBEAT, hostSessionId, now) }
            viewers.values.forEach { send(it.channel, MessageType.HEARTBEAT, it.sessionId, now) }
            lastPingBroadcastMs = now
        }

        if (now - lastBroadcastRoomStateMs >= ROOM_STATE_INTERVAL_MS) {
            broadcastRoomState(now)
        }
    }

    private fun handleHostSnapshot(channel: Channel, decoded: DecodedFrame) {
        if (channel != hostChannel) return
        val snapshot = decoded.payload as? HostSnapshot ?: return
        mirrorCache.applySnapshot(snapshot)
        snapshotThrottle.offer(snapshot, RoomMirrorCache::mergeSnapshots)
    }

    private fun handleViewerControl(channel: Channel, decoded: DecodedFrame) {
        val payload = decoded.payload as? ViewerControl ?: return
        val viewer = viewers[decoded.envelope.sessionToken] ?: return
        if (viewer.channel != channel) return

        viewer.lastHeartbeatMs = System.currentTimeMillis()
        viewer.cameraMode = payload.cameraMode
        viewer.cameraX = payload.cameraX
        viewer.cameraY = payload.cameraY
        viewer.cameraZ = payload.cameraZ
        viewer.hasReportedControl = true

        when (payload.viewerIntent) {
            ViewerIntent.REQUEST_JOIN -> sendBootstrapToViewer(viewer)
            ViewerIntent.LEAVE -> {
                viewers.remove(viewer.sessionId)
                send(channel, MessageType.CLOSE, viewer.sessionId, ClosePayload(CloseReasonCode.CLIENT_LEFT))
                channel.close()
                broadcastRoomState()
            }
            ViewerIntent.HEARTBEAT -> Unit
        }
    }

    private fun updateHeartbeat(channel: Channel, decoded: DecodedFrame) {
        val now = System.currentTimeMillis()
        if (channel == hostChannel) {
            return
        }
        val viewer = viewers[decoded.envelope.sessionToken] ?: return
        if (viewer.channel != channel) return
        viewer.lastHeartbeatMs = now
        val echoedAtMs = decoded.payload as? Long
        if (echoedAtMs != null && echoedAtMs > 0L && echoedAtMs <= now) {
            viewer.latencyMs = (now - echoedAtMs).toInt().coerceIn(0, 10_000)
        }
    }

    private fun handleChatMessage(channel: Channel, decoded: DecodedFrame) {
        val incoming = decoded.payload as? ChatMessage ?: return
        val cleanContent = sanitizeChatContent(incoming.content)
        if (cleanContent.isEmpty()) return

        val now = System.currentTimeMillis()
        val canonicalChat: ChatMessage
        if (channel == hostChannel && decoded.envelope.sessionToken == hostSessionId) {
            canonicalChat = ChatMessage(
                senderId = hostSessionId,
                senderName = hostDisplayName,
                senderRole = ChatSenderRole.HOST,
                content = cleanContent,
                timestampMs = now,
            )
        } else {
            val viewer = viewers[decoded.envelope.sessionToken] ?: return
            if (viewer.channel != channel) return
            if (!chatEnabled) {
                send(channel, MessageType.ERROR, viewer.sessionId, ErrorPayload(ErrorCode.CHAT_DISABLED))
                return
            }
            if (now - viewer.lastChatMs < CHAT_COOLDOWN_MS) {
                send(channel, MessageType.ERROR, viewer.sessionId, ErrorPayload(ErrorCode.RATE_LIMITED))
                return
            }
            viewer.lastChatMs = now
            viewer.lastHeartbeatMs = now
            canonicalChat = ChatMessage(
                senderId = viewer.sessionId,
                senderName = viewer.displayName,
                senderRole = ChatSenderRole.VIEWER,
                content = cleanContent,
                timestampMs = now,
            )
        }

        hostChannel?.let { send(it, MessageType.CHAT_MESSAGE, hostSessionId, canonicalChat) }
        viewers.values.forEach { viewer ->
            send(viewer.channel, MessageType.CHAT_MESSAGE, viewer.sessionId, canonicalChat)
        }
    }

    private fun handleHostAdmin(channel: Channel, decoded: DecodedFrame) {
        if (channel != hostChannel || decoded.envelope.sessionToken != hostSessionId) {
            send(channel, MessageType.ERROR, decoded.envelope.sessionToken, ErrorPayload(ErrorCode.UNAUTHORIZED_HOST))
            return
        }
        val cmd = decoded.payload as? HostAdminCommand ?: return
        when (cmd.action) {
            AdminAction.KICK_VIEWER -> {
                val target = viewers.remove(cmd.targetSessionId) ?: return
                send(
                    target.channel,
                    MessageType.CLOSE,
                    target.sessionId,
                    ClosePayload(CloseReasonCode.KICKED_BY_HOST, cmd.reason),
                )
                target.channel.close()
                broadcastRoomState()
            }

            AdminAction.BAN_VIEWER -> {
                val target = viewers.remove(cmd.targetSessionId)
                if (target != null) {
                    banIdentity(target.channel, target.sessionId, target.displayName)
                    send(
                        target.channel,
                        MessageType.CLOSE,
                        target.sessionId,
                        ClosePayload(CloseReasonCode.BANNED_BY_HOST, cmd.reason),
                    )
                    target.channel.close()
                } else {
                    bannedIdentities.add("uuid:${cmd.targetSessionId}")
                }
                broadcastRoomState()
            }

            AdminAction.UNBAN_ALL -> {
                bannedIdentities.clear()
                send(channel, MessageType.ACK, hostSessionId, "unbanned")
            }

            AdminAction.SET_CHAT_ENABLED -> {
                chatEnabled = cmd.flag
                broadcastRoomState()
            }
        }
    }

    private fun enforceViewerHeartbeatsAndBounds(now: Long) {
        val loadedSnapshot = mirrorCache.loadedChunkSnapshot()
        val viewersSnapshot = viewers.values.toList()
        var stateChanged = false

        viewersSnapshot.forEach { viewer ->
            if (now - viewer.lastHeartbeatMs > HEARTBEAT_TIMEOUT_MS) {
                viewers.remove(viewer.sessionId)
                send(
                    viewer.channel,
                    MessageType.CLOSE,
                    viewer.sessionId,
                    ClosePayload(CloseReasonCode.HEARTBEAT_TIMEOUT),
                )
                viewer.channel.close()
                stateChanged = true
                return@forEach
            }

            if (loadedSnapshot.isEmpty() || !viewer.hasReportedControl) {
                return@forEach
            }
            if (viewer.cameraMode != CameraMode.FREE_SPECTATOR) {
                return@forEach
            }
            if (now - viewer.lastRepositionMs < REPOSITION_COOLDOWN_MS) {
                return@forEach
            }

            if (!mirrorCache.isInLoadedRange(viewer.cameraX, viewer.cameraZ)) {
                val targetChunk = mirrorCache.nearestLoadedChunk(viewer.cameraX, viewer.cameraZ) ?: return@forEach
                val targetX = ChunkMath.chunkCenter(targetChunk.first)
                val targetZ = ChunkMath.chunkCenter(targetChunk.second)
                viewer.lastRepositionMs = now
                viewer.cameraX = targetX
                viewer.cameraZ = targetZ

                val payload = RepositionPayload(
                    x = targetX,
                    y = viewer.cameraY,
                    z = targetZ,
                    reasonCode = ErrorCode.OUT_OF_RANGE_REPOSITION,
                )
                send(viewer.channel, MessageType.REPOSITION, viewer.sessionId, payload)
            }
        }

        if (stateChanged) {
            broadcastRoomState(now)
        }
    }

    private fun broadcastRoomState(now: Long = System.currentTimeMillis()) {
        val state = snapshotRoomState()
        hostChannel?.let { send(it, MessageType.ROOM_STATE, hostSessionId, state) }
        viewers.values.forEach { send(it.channel, MessageType.ROOM_STATE, it.sessionId, state) }
        lastBroadcastRoomStateMs = now
    }

    private fun sendBootstrapToViewer(viewer: ViewerConnection) {
        val bootstrapFrames = mirrorCache.buildBootstrapSnapshots(MAX_CHUNKS_PER_FRAME, MAX_BLOCKS_PER_FRAME)
        bootstrapFrames.forEach { frame ->
            send(viewer.channel, MessageType.HOST_SNAPSHOT, viewer.sessionId, frame)
        }
    }

    private fun sendSnapshotBatches(targets: List<ViewerConnection>, snapshot: HostSnapshot) {
        val columns = snapshot.chunkColumns
        val blocks = snapshot.blockDiffs
        if (columns.size <= MAX_CHUNKS_PER_FRAME && blocks.size <= MAX_BLOCKS_PER_FRAME) {
            targets.forEach { viewer ->
                send(viewer.channel, MessageType.HOST_SNAPSHOT, viewer.sessionId, snapshot)
            }
            return
        }

        val frames = ArrayList<HostSnapshot>()
        val beByChunk = HashMap<Long, MutableList<BlockEntitySync>>()
        val nonColumnBes = ArrayList<BlockEntitySync>()
        val columnChunks = columns.map { it.chunkPos }.toHashSet()
        snapshot.blockEntities.forEach { be ->
            val chunkPos = ChunkMath.blockPosToChunk(be.blockPos)
            if (columnChunks.contains(chunkPos)) {
                beByChunk.computeIfAbsent(chunkPos) { ArrayList() }.add(be)
            } else {
                nonColumnBes.add(be)
            }
        }

        var colIdx = 0
        while (colIdx < columns.size) {
            val end = (colIdx + MAX_CHUNKS_PER_FRAME).coerceAtMost(columns.size)
            val slice = ArrayList<ChunkColumnData>(columns.subList(colIdx, end))
            val bes = ArrayList<BlockEntitySync>()
            slice.forEach { beByChunk[it.chunkPos]?.let(bes::addAll) }
            val isFirst = frames.isEmpty()
            frames.add(
                HostSnapshot(
                    dimensionKey = snapshot.dimensionKey,
                    loadedChunkSet = snapshot.loadedChunkSet,
                    chunkColumns = slice,
                    blockDiffs = emptyList(),
                    blockEntities = bes,
                    blockEvents = if (isFirst) snapshot.blockEvents else emptyList(),
                    entityDiffs = emptyList(),
                    playerSkins = if (isFirst) snapshot.playerSkins else emptyList(),
                    sounds = if (isFirst) snapshot.sounds else emptyList(),
                    particles = if (isFirst) snapshot.particles else emptyList(),
                    environment = snapshot.environment,
                    playerCamera = snapshot.playerCamera,
                    sequence = snapshot.sequence,
                    isKeyframe = isFirst && snapshot.isKeyframe,
                )
            )
            colIdx = end
        }

        var blockIdx = 0
        while (blockIdx < blocks.size || frames.isEmpty()) {
            val end = (blockIdx + MAX_BLOCKS_PER_FRAME).coerceAtMost(blocks.size)
            val slice = if (blocks.isEmpty()) emptyList() else ArrayList<BlockDiff>(blocks.subList(blockIdx, end))
            val isFirst = frames.isEmpty()
            val isLast = end >= blocks.size
            frames.add(
                HostSnapshot(
                    dimensionKey = snapshot.dimensionKey,
                    loadedChunkSet = snapshot.loadedChunkSet,
                    chunkColumns = emptyList(),
                    blockDiffs = slice,
                    blockEntities = if (isLast) nonColumnBes else emptyList(),
                    blockEvents = if (isFirst) snapshot.blockEvents else emptyList(),
                    entityDiffs = if (isLast) snapshot.entityDiffs else emptyList(),
                    playerSkins = if (isFirst) snapshot.playerSkins else emptyList(),
                    sounds = if (isFirst) snapshot.sounds else emptyList(),
                    particles = if (isFirst) snapshot.particles else emptyList(),
                    environment = snapshot.environment,
                    playerCamera = snapshot.playerCamera,
                    sequence = snapshot.sequence,
                    isKeyframe = isFirst && snapshot.isKeyframe,
                )
            )
            blockIdx = end
            if (blocks.isEmpty()) break
        }

        if (frames.isNotEmpty() && frames.last().entityDiffs !== snapshot.entityDiffs) {
            val lastIdx = frames.lastIndex
            frames[lastIdx] = frames[lastIdx].copy(
                entityDiffs = snapshot.entityDiffs,
                blockEntities = frames[lastIdx].blockEntities + nonColumnBes,
            )
        }

        frames.forEach { part ->
            targets.forEach { viewer ->
                send(viewer.channel, MessageType.HOST_SNAPSHOT, viewer.sessionId, part)
            }
        }
    }

    private fun checkMcVersion(channel: Channel, sessionToken: UUID, remoteVersion: String): Boolean {
        val trimmed = remoteVersion.trim()
        if (!McVersionCompat.areCompatible(hostMcVersion, trimmed)) {
            sendErrorAndClose(
                channel,
                sessionToken,
                ErrorCode.UNSUPPORTED_MC_VERSION,
                "host=$hostMcVersion, viewer=$trimmed",
            )
            return false
        }
        return true
    }

    private fun isBanned(channel: Channel, sessionId: UUID, displayName: String): Boolean {
        if (bannedIdentities.isEmpty()) return false
        if (bannedIdentities.contains("uuid:$sessionId")) return true
        if (bannedIdentities.contains("name:${displayName.lowercase()}")) return true
        val ip = remoteIpKey(channel)
        return ip != null && bannedIdentities.contains("ip:$ip")
    }

    private fun banIdentity(channel: Channel, sessionId: UUID, displayName: String) {
        bannedIdentities.add("uuid:$sessionId")
        bannedIdentities.add("name:${displayName.lowercase()}")
        remoteIpKey(channel)?.let { bannedIdentities.add("ip:$it") }
    }

    private fun remoteIpKey(channel: Channel): String? {
        val addr = channel.remoteAddress() as? InetSocketAddress ?: return null
        return addr.address?.hostAddress
    }

    private fun sendErrorAndClose(channel: Channel, sessionToken: UUID, errorCode: ErrorCode, detail: String = "") {
        send(channel, MessageType.ERROR, sessionToken, ErrorPayload(errorCode, detail))
        channel.close()
    }

    private fun send(channel: Channel, type: MessageType, sessionToken: UUID, payload: Any?) {
        if (!channel.isActive) return
        val bytes = try {
            ProtocolCodec.encode(type, sessionToken, payload)
        } catch (_: IOException) {
            return
        }
        metrics.registerSent(bytes.size)
        channel.writeAndFlush(Unpooled.wrappedBuffer(bytes))
    }

    private data class ViewerConnection(
        val sessionId: UUID,
        val displayName: String,
        val channel: Channel,
        val connectedAtMs: Long,
        @Volatile var lastHeartbeatMs: Long,
        @Volatile var cameraX: Double,
        @Volatile var cameraY: Double,
        @Volatile var cameraZ: Double,
        @Volatile var cameraMode: CameraMode = CameraMode.FREE_SPECTATOR,
        @Volatile var hasReportedControl: Boolean = false,
        @Volatile var lastRepositionMs: Long = 0L,
        @Volatile var lastChatMs: Long = 0L,
        @Volatile var latencyMs: Int = -1,
    )

    companion object {
        private val ZERO_UUID = UUID(0L, 0L)
        private const val MAX_CHUNKS_PER_FRAME: Int = 12
        private const val MAX_BLOCKS_PER_FRAME: Int = 32_768
        private const val REPOSITION_COOLDOWN_MS: Long = 500L
        private const val PING_INTERVAL_MS: Long = 2_000L
        private const val ROOM_STATE_INTERVAL_MS: Long = 1_000L
        private const val HEARTBEAT_TIMEOUT_MS: Long = 15_000L
        private const val CHAT_COOLDOWN_MS: Long = 800L
        private const val MAX_CHAT_LENGTH: Int = 256
        private const val MAX_NAME_LENGTH: Int = 32

        private fun sanitizeName(raw: String, fallback: String): String {
            val cleaned = buildString {
                for (ch in raw.trim()) {
                    if (!Character.isISOControl(ch)) {
                        append(ch)
                    }
                    if (length >= MAX_NAME_LENGTH) break
                }
            }
            return cleaned.ifEmpty { fallback }
        }

        private fun sanitizeChatContent(raw: String): String {
            val cleaned = buildString {
                for (ch in raw.trim()) {
                    if (!Character.isISOControl(ch)) {
                        append(ch)
                    }
                    if (length >= MAX_CHAT_LENGTH) break
                }
            }
            return cleaned.trim()
        }
    }
}

package com.minecraftlive.relay

import com.minecraftlive.protocol.ClosePayload
import com.minecraftlive.protocol.CloseReasonCode
import com.minecraftlive.protocol.DEFAULT_ROOM_CODE
import com.minecraftlive.protocol.DecodedFrame
import com.minecraftlive.protocol.ErrorCode
import com.minecraftlive.protocol.ErrorPayload
import com.minecraftlive.protocol.HelloPayload
import com.minecraftlive.protocol.MessageType
import com.minecraftlive.protocol.PROTOCOL_VERSION
import com.minecraftlive.protocol.ProtocolCodec
import com.minecraftlive.protocol.ProtocolTransport
import com.minecraftlive.protocol.RoomState
import io.netty.bootstrap.ServerBootstrap
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelOption
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioServerSocketChannel
import java.io.IOException
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

data class RelayServerConfig(
    val bindAddress: String = "0.0.0.0",
    val port: Int = 25580,
    val defaultMaxViewers: Int = 8,
    val defaultTickRate: Int = 20,
    val defaultPasscode: String = "",
    val requiredHostToken: String = "",
    val allowMultiRoom: Boolean = false,
    val defaultChatEnabled: Boolean = true,
)

class RelayRoomServer(
    private val config: RelayServerConfig,
) {
    @JvmOverloads
    constructor(
        bindAddress: String,
        port: Int,
        maxViewers: Int,
        tickRate: Int,
        passcode: String = "",
        chatEnabled: Boolean = true,
        roomCode: String = DEFAULT_ROOM_CODE,
    ) : this(
        RelayServerConfig(
            bindAddress = bindAddress,
            port = port,
            defaultMaxViewers = maxViewers,
            defaultTickRate = tickRate,
            defaultPasscode = passcode,
            requiredHostToken = "",
            allowMultiRoom = false,
            defaultChatEnabled = chatEnabled,
        )
    ) {
        singleRoomCode = normalizeRoomCode(roomCode)
    }

    private val bossGroup = NioEventLoopGroup(1)
    private val workerGroup = NioEventLoopGroup()
    private val tickExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()

    private val rooms = ConcurrentHashMap<String, RoomInstance>()
    private val channelRooms = ConcurrentHashMap<Channel, RoomInstance>()

    @Volatile
    private var singleRoomCode: String = DEFAULT_ROOM_CODE

    @Volatile
    private var serverChannel: Channel? = null

    @Volatile
    private var running: Boolean = false

    fun start() {
        if (isRunning()) {
            return
        }

        if (!config.allowMultiRoom) {
            rooms[singleRoomCode] = RoomInstance(
                roomCode = singleRoomCode,
                initialMaxViewers = config.defaultMaxViewers,
                initialTickRate = config.defaultTickRate,
                initialPasscode = config.defaultPasscode,
                initialChatEnabled = config.defaultChatEnabled,
            )
        }

        val bootstrap = ServerBootstrap()
            .group(bossGroup, workerGroup)
            .channel(NioServerSocketChannel::class.java)
            .childOption(ChannelOption.TCP_NODELAY, true)
            .childHandler(object : ChannelInitializer<SocketChannel>() {
                override fun initChannel(ch: SocketChannel) {
                    ProtocolTransport.configurePipeline(ch.pipeline())
                    ch.pipeline().addLast(object : SimpleChannelInboundHandler<ByteBuf>() {
                        override fun channelRead0(ctx: ChannelHandlerContext, msg: ByteBuf) {
                            val bytes = ByteArray(msg.readableBytes())
                            msg.readBytes(bytes)
                            handleFrame(ctx.channel(), bytes)
                        }

                        override fun channelInactive(ctx: ChannelHandlerContext) {
                            onChannelClosed(ctx.channel())
                            super.channelInactive(ctx)
                        }

                        override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
                            ctx.close()
                        }
                    })
                }
            })

        val bound = bootstrap.bind(config.bindAddress, config.port).syncUninterruptibly()
        serverChannel = bound.channel()
        running = true

        val tickHz = config.defaultTickRate.coerceIn(5, 20)
        val periodMs = (1000L / tickHz).coerceAtLeast(25L)
        tickExecutor.scheduleAtFixedRate({
            try {
                onTick()
            } catch (_: Throwable) {
            }
        }, periodMs, periodMs, TimeUnit.MILLISECONDS)
    }

    @JvmOverloads
    fun stop(reasonCode: CloseReasonCode = CloseReasonCode.HOST_CLOSED, detail: String = "") {
        if (!running && serverChannel == null) {
            return
        }
        running = false

        rooms.values.toList().forEach { room ->
            room.closeRoom(reasonCode, detail)
        }
        rooms.clear()
        channelRooms.clear()

        serverChannel?.close()
        serverChannel = null
        tickExecutor.shutdownNow()
        bossGroup.shutdownGracefully()
        workerGroup.shutdownGracefully()
    }

    fun isRunning(): Boolean {
        return running && serverChannel?.isActive == true
    }

    fun boundPort(): Int {
        val local = serverChannel?.localAddress() as? InetSocketAddress
        return local?.port ?: config.port
    }

    fun activeRoomCount(): Int {
        return rooms.values.count { it.hasActiveHost() }
    }

    fun totalViewerCount(): Int {
        return rooms.values.sumOf { it.viewerCount() }
    }

    @JvmOverloads
    fun viewerCount(roomCode: String = singleRoomCode): Int {
        val key = if (config.allowMultiRoom) normalizeRoomCode(roomCode) else singleRoomCode
        return rooms[key]?.viewerCount() ?: 0
    }

    @JvmOverloads
    fun loadedChunkCount(roomCode: String = singleRoomCode): Int {
        val key = if (config.allowMultiRoom) normalizeRoomCode(roomCode) else singleRoomCode
        return rooms[key]?.loadedChunkCount() ?: 0
    }

    @JvmOverloads
    fun snapshotRoomState(roomCode: String = singleRoomCode): RoomState? {
        val key = if (config.allowMultiRoom) normalizeRoomCode(roomCode) else singleRoomCode
        return rooms[key]?.snapshotRoomState()
    }

    private fun onTick() {
        if (!isRunning()) return
        val now = System.currentTimeMillis()
        rooms.values.forEach { room ->
            room.onTick(now)
        }
    }

    private fun onChannelClosed(channel: Channel) {
        val room = channelRooms.remove(channel) ?: return
        val closedHost = room.onChannelClosed(channel, CloseReasonCode.HOST_DISCONNECTED)
        if (closedHost) {
            val iter = channelRooms.entries.iterator()
            while (iter.hasNext()) {
                if (iter.next().value === room) {
                    iter.remove()
                }
            }
            if (config.allowMultiRoom) {
                rooms.remove(room.roomCode, room)
            } else if (running) {
                stop(CloseReasonCode.HOST_DISCONNECTED)
            }
        }
    }

    private fun handleFrame(channel: Channel, frameBytes: ByteArray) {
        val decoded = try {
            ProtocolCodec.decode(frameBytes)
        } catch (_: IOException) {
            sendRawErrorAndClose(channel, UUID(0L, 0L), ErrorCode.INVALID_PACKET)
            return
        }

        if (decoded.envelope.protocolVersion != PROTOCOL_VERSION) {
            sendRawErrorAndClose(
                channel,
                decoded.envelope.sessionToken,
                ErrorCode.VERSION_MISMATCH,
                "${decoded.envelope.protocolVersion} != $PROTOCOL_VERSION",
            )
            return
        }

        when (decoded.envelope.messageType) {
            MessageType.HOST_HELLO -> handleHostHello(channel, decoded, frameBytes.size)
            MessageType.VIEWER_HELLO -> handleViewerHello(channel, decoded, frameBytes.size)
            else -> {
                val room = channelRooms[channel]
                if (room == null) {
                    if (decoded.envelope.messageType == MessageType.CLOSE) {
                        sendRawCloseAndClose(channel, decoded.envelope.sessionToken, CloseReasonCode.CLIENT_LEFT)
                    } else {
                        channel.close()
                    }
                    return
                }
                room.registerIncomingBytes(frameBytes.size)
                room.handleFrame(channel, decoded)
                if (decoded.envelope.messageType == MessageType.CLOSE) {
                    channelRooms.remove(channel)
                }
            }
        }
    }

    private fun handleHostHello(channel: Channel, decoded: DecodedFrame, byteSize: Int) {
        val hello = decoded.payload as? HelloPayload ?: run {
            sendRawErrorAndClose(channel, decoded.envelope.sessionToken, ErrorCode.INVALID_PACKET)
            return
        }

        if (config.requiredHostToken.isNotEmpty() && config.requiredHostToken != hello.hostToken) {
            sendRawErrorAndClose(channel, decoded.envelope.sessionToken, ErrorCode.UNAUTHORIZED_HOST)
            return
        }

        val targetCode = if (config.allowMultiRoom) normalizeRoomCode(hello.roomCode) else singleRoomCode
        val room = if (config.allowMultiRoom) {
            rooms.computeIfAbsent(targetCode) { code ->
                RoomInstance(
                    roomCode = code,
                    initialMaxViewers = config.defaultMaxViewers,
                    initialTickRate = config.defaultTickRate,
                    initialPasscode = config.defaultPasscode,
                    initialChatEnabled = config.defaultChatEnabled,
                )
            }
        } else {
            rooms.computeIfAbsent(singleRoomCode) { code ->
                RoomInstance(
                    roomCode = code,
                    initialMaxViewers = config.defaultMaxViewers,
                    initialTickRate = config.defaultTickRate,
                    initialPasscode = config.defaultPasscode,
                    initialChatEnabled = config.defaultChatEnabled,
                )
            }
        }

        room.registerIncomingBytes(byteSize)
        val accepted = room.handleHostHello(
            channel = channel,
            decoded = decoded,
            hello = hello,
            serverMaxViewersCap = config.defaultMaxViewers,
            serverDefaultPasscode = config.defaultPasscode,
        )
        if (accepted) {
            channelRooms[channel] = room
        }
    }

    private fun handleViewerHello(channel: Channel, decoded: DecodedFrame, byteSize: Int) {
        val hello = decoded.payload as? HelloPayload ?: run {
            sendRawErrorAndClose(channel, decoded.envelope.sessionToken, ErrorCode.INVALID_PACKET)
            return
        }

        val requestedCode = normalizeRoomCode(hello.roomCode)
        val room = if (config.allowMultiRoom) {
            rooms[requestedCode]
        } else {
            if (requestedCode != singleRoomCode && singleRoomCode != DEFAULT_ROOM_CODE) {
                null
            } else {
                rooms[singleRoomCode]
            }
        }

        if (room == null) {
            sendRawErrorAndClose(channel, decoded.envelope.sessionToken, ErrorCode.ROOM_NOT_FOUND, requestedCode)
            return
        }

        room.registerIncomingBytes(byteSize)
        val accepted = room.handleViewerHello(channel, decoded, hello)
        if (accepted) {
            channelRooms[channel] = room
        }
    }

    private fun sendRawErrorAndClose(channel: Channel, sessionToken: UUID, code: ErrorCode, detail: String = "") {
        if (channel.isActive) {
            try {
                val bytes = ProtocolCodec.encode(MessageType.ERROR, sessionToken, ErrorPayload(code, detail))
                channel.writeAndFlush(Unpooled.wrappedBuffer(bytes))
            } catch (_: IOException) {
            }
            channel.close()
        }
    }

    private fun sendRawCloseAndClose(channel: Channel, sessionToken: UUID, code: CloseReasonCode) {
        if (channel.isActive) {
            try {
                val bytes = ProtocolCodec.encode(MessageType.CLOSE, sessionToken, ClosePayload(code))
                channel.writeAndFlush(Unpooled.wrappedBuffer(bytes))
            } catch (_: IOException) {
            }
            channel.close()
        }
    }

    companion object {
        @JvmStatic
        fun normalizeRoomCode(raw: String?): String {
            val trimmed = raw?.trim() ?: ""
            if (trimmed.isEmpty()) return DEFAULT_ROOM_CODE
            return trimmed.take(32)
        }
    }
}

package com.minecraftlive.host;

import com.minecraftlive.protocol.ChatMessage;
import com.minecraftlive.protocol.ChatSenderRole;
import com.minecraftlive.protocol.ClosePayload;
import com.minecraftlive.protocol.CloseReasonCode;
import com.minecraftlive.protocol.DecodedFrame;
import com.minecraftlive.protocol.ErrorPayload;
import com.minecraftlive.protocol.HelloPayload;
import com.minecraftlive.protocol.HostAdminCommand;
import com.minecraftlive.protocol.HostSnapshot;
import com.minecraftlive.protocol.MessageType;
import com.minecraftlive.protocol.ProtocolCodec;
import com.minecraftlive.protocol.ProtocolModelsKt;
import com.minecraftlive.protocol.ProtocolTransport;
import com.minecraftlive.protocol.RoomState;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;

public final class HostRelayClient {
    private final String host;
    private final int port;
    private final String displayName;
    private final String mcVersion;
    private final String roomCode;
    private final String passcode;
    private final String hostToken;
    private final int requestedMaxViewers;
    private final int requestedTickRate;

    private final NioEventLoopGroup group = new NioEventLoopGroup(1);
    private final UUID sessionId = UUID.randomUUID();
    private final ConcurrentLinkedQueue<ChatMessage> incomingChat = new ConcurrentLinkedQueue<>();
    private final AtomicReference<ErrorPayload> lastError = new AtomicReference<>();
    private final AtomicReference<ClosePayload> closePayload = new AtomicReference<>();

    private volatile Channel channel;
    private volatile RoomState roomState;

    public HostRelayClient(String host, int port, int requestedMaxViewers, int requestedTickRate) {
        this(host, port, "Host", ProtocolModelsKt.SUPPORTED_MC_VERSION,
                ProtocolModelsKt.DEFAULT_ROOM_CODE, "", "", requestedMaxViewers, requestedTickRate);
    }

    public HostRelayClient(
            String host,
            int port,
            String displayName,
            String roomCode,
            String passcode,
            String hostToken,
            int requestedMaxViewers,
            int requestedTickRate
    ) {
        this(host, port, displayName, ProtocolModelsKt.SUPPORTED_MC_VERSION,
                roomCode, passcode, hostToken, requestedMaxViewers, requestedTickRate);
    }

    public HostRelayClient(
            String host,
            int port,
            String displayName,
            String mcVersion,
            String roomCode,
            String passcode,
            String hostToken,
            int requestedMaxViewers,
            int requestedTickRate
    ) {
        this.host = host;
        this.port = port;
        this.displayName = isBlank(displayName) ? "Host" : displayName.trim();
        this.mcVersion = isBlank(mcVersion) ? ProtocolModelsKt.SUPPORTED_MC_VERSION : mcVersion.trim();
        this.roomCode = isBlank(roomCode) ? ProtocolModelsKt.DEFAULT_ROOM_CODE : roomCode.trim();
        this.passcode = passcode == null ? "" : passcode;
        this.hostToken = hostToken == null ? "" : hostToken;
        this.requestedMaxViewers = requestedMaxViewers;
        this.requestedTickRate = requestedTickRate;
    }

    public void connect() {
        Bootstrap bootstrap = new Bootstrap()
                .group(group)
                .channel(NioSocketChannel.class)
                .option(ChannelOption.TCP_NODELAY, true)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ProtocolTransport.configurePipeline(ch.pipeline());
                        ch.pipeline().addLast(new SimpleChannelInboundHandler<ByteBuf>() {
                            @Override
                            protected void channelRead0(ChannelHandlerContext ctx, ByteBuf msg) {
                                byte[] bytes = new byte[msg.readableBytes()];
                                msg.readBytes(bytes);
                                handleFrame(bytes);
                            }
                        });
                    }
                });

        channel = bootstrap.connect(host, port).syncUninterruptibly().channel();
        send(
                MessageType.HOST_HELLO,
                new HelloPayload(
                        displayName,
                        mcVersion,
                        roomCode,
                        passcode,
                        hostToken,
                        requestedMaxViewers,
                        requestedTickRate
                )
        );
    }

    public UUID sessionId() {
        return sessionId;
    }

    public void sendSnapshot(HostSnapshot snapshot) {
        send(MessageType.HOST_SNAPSHOT, snapshot);
    }

    public void sendHeartbeat() {
        send(MessageType.HEARTBEAT, 0L);
    }

    public void sendChat(String content) {
        if (isBlank(content)) return;
        send(
                MessageType.CHAT_MESSAGE,
                new ChatMessage(sessionId, displayName, ChatSenderRole.HOST, content.trim(), System.currentTimeMillis())
        );
    }

    public void sendAdminCommand(HostAdminCommand command) {
        if (command == null) return;
        send(MessageType.HOST_ADMIN, command);
    }

    public RoomState roomState() {
        return roomState;
    }

    public ErrorPayload consumeLastError() {
        return lastError.getAndSet(null);
    }

    public ClosePayload closePayload() {
        return closePayload.get();
    }

    public List<ChatMessage> consumeChatMessages() {
        if (incomingChat.isEmpty()) {
            return Collections.emptyList();
        }
        List<ChatMessage> result = new ArrayList<>();
        ChatMessage msg;
        while ((msg = incomingChat.poll()) != null) {
            result.add(msg);
        }
        return result;
    }

    public boolean isConnected() {
        return channel != null && channel.isActive();
    }

    public void close() {
        Channel c = channel;
        if (c != null && c.isActive()) {
            send(MessageType.CLOSE, new ClosePayload(CloseReasonCode.HOST_CLOSED, ""));
            c.close();
        }
        group.shutdownGracefully();
    }

    private void send(MessageType type, Object payload) {
        Channel c = channel;
        if (c == null || !c.isActive()) {
            return;
        }
        try {
            byte[] encoded = ProtocolCodec.encode(type, sessionId, payload);
            c.writeAndFlush(Unpooled.wrappedBuffer(encoded));
        } catch (IOException ignored) {
        }
    }

    private void handleFrame(byte[] bytes) {
        try {
            DecodedFrame frame = ProtocolCodec.decode(bytes);
            MessageType type = frame.getEnvelope().getMessageType();
            switch (type) {
                case ROOM_STATE:
                    if (frame.getPayload() instanceof RoomState) {
                        roomState = (RoomState) frame.getPayload();
                    }
                    break;
                case ERROR:
                    if (frame.getPayload() instanceof ErrorPayload) {
                        lastError.set((ErrorPayload) frame.getPayload());
                    }
                    break;
                case CLOSE:
                    if (frame.getPayload() instanceof ClosePayload) {
                        closePayload.set((ClosePayload) frame.getPayload());
                    }
                    break;
                case CHAT_MESSAGE:
                    if (frame.getPayload() instanceof ChatMessage) {
                        incomingChat.add((ChatMessage) frame.getPayload());
                    }
                    break;
                case HEARTBEAT:
                    if (frame.getPayload() instanceof Long) {
                        long serverTimestamp = (Long) frame.getPayload();
                        if (serverTimestamp > 0L) {
                            send(MessageType.HEARTBEAT, serverTimestamp);
                        }
                    }
                    break;
                default:
                    break;
            }
        } catch (IOException ignored) {
        }
    }

    private static boolean isBlank(String raw) {
        return raw == null || raw.trim().isEmpty();
    }
}

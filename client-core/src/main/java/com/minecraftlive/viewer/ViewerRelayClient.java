package com.minecraftlive.viewer;

import com.minecraftlive.protocol.CameraMode;
import com.minecraftlive.protocol.ChatMessage;
import com.minecraftlive.protocol.ChatSenderRole;
import com.minecraftlive.protocol.ClosePayload;
import com.minecraftlive.protocol.DecodedFrame;
import com.minecraftlive.protocol.ErrorPayload;
import com.minecraftlive.protocol.HelloPayload;
import com.minecraftlive.protocol.HostSnapshot;
import com.minecraftlive.protocol.MessageType;
import com.minecraftlive.protocol.ProtocolCodec;
import com.minecraftlive.protocol.ProtocolModelsKt;
import com.minecraftlive.protocol.ProtocolTransport;
import com.minecraftlive.protocol.RepositionPayload;
import com.minecraftlive.protocol.RoomState;
import com.minecraftlive.protocol.ViewerControl;
import com.minecraftlive.protocol.ViewerIntent;
import com.minecraftlive.relay.LatestOnlyThrottle;
import com.minecraftlive.relay.RoomMirrorCache;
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

public final class ViewerRelayClient {
    private final String host;
    private final int port;
    private final String displayName;
    private final String mcVersion;
    private final String roomCode;
    private final String passcode;

    private final NioEventLoopGroup group = new NioEventLoopGroup(1);
    private final UUID sessionId = UUID.randomUUID();

    private volatile Channel channel;
    private volatile RoomState roomState;
    private final LatestOnlyThrottle<HostSnapshot> snapshotAccumulator = new LatestOnlyThrottle<>();
    private final ConcurrentLinkedQueue<ChatMessage> incomingChat = new ConcurrentLinkedQueue<>();
    private final AtomicReference<RepositionPayload> pendingReposition = new AtomicReference<>();
    private final AtomicReference<ErrorPayload> lastError = new AtomicReference<>();
    private final AtomicReference<ClosePayload> closePayload = new AtomicReference<>();

    public ViewerRelayClient(String host, int port) {
        this(host, port, "Viewer", ProtocolModelsKt.SUPPORTED_MC_VERSION, ProtocolModelsKt.DEFAULT_ROOM_CODE, "");
    }

    public ViewerRelayClient(String host, int port, String displayName, String roomCode, String passcode) {
        this(host, port, displayName, ProtocolModelsKt.SUPPORTED_MC_VERSION, roomCode, passcode);
    }

    public ViewerRelayClient(
            String host,
            int port,
            String displayName,
            String mcVersion,
            String roomCode,
            String passcode
    ) {
        this.host = host;
        this.port = port;
        this.displayName = isBlank(displayName) ? "Viewer" : displayName.trim();
        this.mcVersion = isBlank(mcVersion) ? ProtocolModelsKt.SUPPORTED_MC_VERSION : mcVersion.trim();
        this.roomCode = isBlank(roomCode) ? ProtocolModelsKt.DEFAULT_ROOM_CODE : roomCode.trim();
        this.passcode = passcode == null ? "" : passcode;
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
                MessageType.VIEWER_HELLO,
                new HelloPayload(
                        displayName,
                        mcVersion,
                        roomCode,
                        passcode,
                        "",
                        0,
                        0
                )
        );
    }

    public boolean isConnected() {
        return channel != null && channel.isActive();
    }

    public void sendControl(ViewerControl control) {
        send(MessageType.VIEWER_CONTROL, control);
    }

    public void sendHeartbeat() {
        send(MessageType.HEARTBEAT, 0L);
    }

    public void sendChat(String content) {
        if (isBlank(content)) return;
        send(
                MessageType.CHAT_MESSAGE,
                new ChatMessage(sessionId, displayName, ChatSenderRole.VIEWER, content.trim(), System.currentTimeMillis())
        );
    }

    public HostSnapshot consumeSnapshot() {
        return snapshotAccumulator.drain();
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

    public RepositionPayload consumePendingReposition() {
        return pendingReposition.getAndSet(null);
    }

    public RoomState roomState() {
        return roomState;
    }

    public ErrorPayload consumeLastError() {
        return lastError.getAndSet(null);
    }

    public ErrorPayload peekLastError() {
        return lastError.get();
    }

    public String lastError() {
        ErrorPayload err = lastError.get();
        if (err == null) return null;
        return err.getDetail().isEmpty()
                ? err.getErrorCode().name()
                : err.getErrorCode().name() + ": " + err.getDetail();
    }

    public ClosePayload closePayload() {
        return closePayload.get();
    }

    public void close() {
        Channel c = channel;
        if (c != null && c.isActive()) {
            send(MessageType.VIEWER_CONTROL, new ViewerControl(ViewerIntent.LEAVE, CameraMode.FREE_SPECTATOR, 0, 0, 0));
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
                case HOST_SNAPSHOT:
                    if (frame.getPayload() instanceof HostSnapshot) {
                        snapshotAccumulator.offer((HostSnapshot) frame.getPayload(), RoomMirrorCache.Companion::mergeSnapshots);
                    }
                    break;
                case ROOM_STATE:
                    if (frame.getPayload() instanceof RoomState) {
                        roomState = (RoomState) frame.getPayload();
                    }
                    break;
                case CHAT_MESSAGE:
                    if (frame.getPayload() instanceof ChatMessage) {
                        incomingChat.add((ChatMessage) frame.getPayload());
                    }
                    break;
                case ERROR:
                    if (frame.getPayload() instanceof ErrorPayload) {
                        lastError.set((ErrorPayload) frame.getPayload());
                    }
                    break;
                case REPOSITION:
                    if (frame.getPayload() instanceof RepositionPayload) {
                        pendingReposition.set((RepositionPayload) frame.getPayload());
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
                case CLOSE:
                    if (frame.getPayload() instanceof ClosePayload) {
                        closePayload.set((ClosePayload) frame.getPayload());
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

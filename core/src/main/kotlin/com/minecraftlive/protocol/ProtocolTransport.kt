package com.minecraftlive.protocol

import io.netty.channel.ChannelPipeline
import io.netty.handler.codec.LengthFieldBasedFrameDecoder
import io.netty.handler.codec.LengthFieldPrepender
import io.netty.handler.codec.compression.JdkZlibDecoder
import io.netty.handler.codec.compression.JdkZlibEncoder

object ProtocolTransport {
    const val MAX_FRAME_BYTES: Int = ProtocolCodec.MAX_PAYLOAD_BYTES + 64

    @JvmStatic
    @JvmOverloads
    fun configurePipeline(pipeline: ChannelPipeline, maxFrameBytes: Int = MAX_FRAME_BYTES) {
        pipeline.addLast("zlibDecoder", JdkZlibDecoder())
        pipeline.addLast("frameDecoder", LengthFieldBasedFrameDecoder(maxFrameBytes, 0, 4, 0, 4))
        pipeline.addLast("zlibEncoder", JdkZlibEncoder())
        pipeline.addLast("frameEncoder", LengthFieldPrepender(4))
    }
}

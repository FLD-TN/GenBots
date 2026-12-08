package com.dex.genbots.core;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import java.net.InetSocketAddress;
import java.util.function.Consumer;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;

/**
 * The network side of a bot: no socket. Packets the server sends to the bot are dropped before any encoding (no CPU
 * spent on them), except the motion packets of the bot itself, which carry the knockback it takes (the server leaves
 * a player's motion to its client).
 */
final class FakeConnection extends Connection {

    private final EmbeddedChannel embedded;
    private volatile Consumer<ClientboundSetEntityMotionPacket> motionSink = p -> { };
    private volatile boolean closed;
    private volatile Consumer<String> chatSink = s -> { };

    FakeConnection(InetSocketAddress address) {
        super(PacketFlow.SERVERBOUND);
        this.embedded = new EmbeddedChannel();
        this.channel = embedded;
        this.address = address;
        // the handler names of a real connection: plugins that hook into a player's pipeline (TAB, nametag
        // plugins, packet libraries) look for "decoder" / "encoder" / "packet_handler"
        Connection.configureSerialization(embedded.pipeline(), PacketFlow.SERVERBOUND, false, null);
        embedded.pipeline().addLast("packet_handler", new Inbound());
        // anything written to the channel anyway (protocol setup) is dropped here, before any encoding
        embedded.pipeline().addLast("genbots_discard", new Discard());
    }

    private static final class Inbound extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            ReferenceCountUtil.release(msg);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        }
    }

    private static final class Discard extends ChannelOutboundHandlerAdapter {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            ReferenceCountUtil.release(msg);
            if (promise != null && !promise.isVoid()) promise.trySuccess();
        }
    }

    /** Chat lines the server shows the bot (broadcasts, plugin messages), as plain text. */
    void chatSink(Consumer<String> sink) {
        this.chatSink = sink == null ? s -> { } : sink;
    }

    void motionSink(Consumer<ClientboundSetEntityMotionPacket> sink) {
        this.motionSink = sink;
    }

    @Override
    public void send(Packet<?> packet, ChannelFutureListener sendListener, boolean flush) {
        if (closed || packet == null) return;
        if (packet instanceof ClientboundSetEntityMotionPacket motion) {
            motionSink.accept(motion);
        } else if (packet instanceof net.minecraft.network.protocol.game.ClientboundSystemChatPacket chat && !chat.overlay()) {
            try {
                chatSink.accept(chat.content().getString());
            } catch (Throwable ignored) {
                // a listener error must not break the server's send
            }
        } else if (packet instanceof ClientboundBundlePacket bundle) {
            for (Packet<?> sub : bundle.subPackets()) {
                if (sub instanceof ClientboundSetEntityMotionPacket motion) motionSink.accept(motion);
            }
        }
    }

    @Override
    public void flushChannel() {
    }

    @Override
    public boolean isConnected() {
        return !closed && embedded.isOpen();
    }

    void close() {
        if (closed) return;
        closed = true;
        motionSink = p -> { };
        try {
            if (embedded.isOpen()) embedded.close();
            embedded.finishAndReleaseAll();
        } catch (Throwable ignored) {
            // a closed channel: nothing left to release
        }
    }
}

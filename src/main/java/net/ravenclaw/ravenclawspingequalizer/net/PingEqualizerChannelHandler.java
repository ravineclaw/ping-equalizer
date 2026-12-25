package net.ravenclaw.ravenclawspingequalizer.net;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.ping.ClientboundPongResponsePacket;
import net.minecraft.network.protocol.ping.ServerboundPingRequestPacket;
import net.ravenclaw.ravenclawspingequalizer.BasePingMeter;
import net.ravenclaw.ravenclawspingequalizer.PingEqualizerState;

/** Holds packets back in both directions. Netty only calls this from the event loop of the connection. */
public class PingEqualizerChannelHandler extends ChannelDuplexHandler {

    public static final String HANDLER_NAME = "ping_equalizer";

    /** Timers fire up to about 2 ms late, so the last part of the wait is spent spinning. */
    private static final long SPIN_NANOS = TimeUnit.MILLISECONDS.toNanos(2);

    private final PingEqualizerState state = PingEqualizerState.getInstance();
    private final DelayQueue outbound = new DelayQueue(true);
    private final DelayQueue inbound = new DelayQueue(false);

    private record DelayedPacket(Object msg, ChannelPromise promise, long deadline) {}

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        // Pipeline changes are sent through here as runnables
        if (!(msg instanceof Packet<?> packet)) {
            ctx.write(msg, promise);
            return;
        }
        outbound.accept(ctx, packet, promise, state.getOutboundDelayNanos());
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (!(msg instanceof Packet<?> packet)) {
            ctx.fireChannelRead(msg);
            return;
        }
        if (packet instanceof ClientboundPongResponsePacket pong && state.getBasePingMeter().onReceived(pong.time(), System.nanoTime())) {
            return;
        }
        inbound.accept(ctx, packet, null, state.getInboundDelayNanos());
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        measureBasePing(ctx);
    }

    /** The pings skip the delay queue, so they always show the real ping. */
    private void measureBasePing(ChannelHandlerContext ctx) {
        if (ctx.isRemoved() || !ctx.channel().isOpen()) {
            return;
        }
        BasePingMeter meter = state.getBasePingMeter();
        if (!state.isOffMode() && isPlayConnection()) {
            long nanos = System.nanoTime();
            long id = TimeUnit.NANOSECONDS.toMillis(nanos);
            meter.onSent(id, nanos);
            ctx.writeAndFlush(new ServerboundPingRequestPacket(id));
        }
        ctx.executor().schedule(() -> measureBasePing(ctx), meter.intervalNanos(), TimeUnit.NANOSECONDS);
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        outbound.release(ctx);
        inbound.release(ctx);
    }

    private static boolean isPlayConnection() {
        Minecraft client = Minecraft.getInstance();
        return client != null && client.getConnection() instanceof ClientGamePacketListener;
    }

    private final class DelayQueue {
        private final ArrayDeque<DelayedPacket> packets = new ArrayDeque<>();
        private final boolean isOutbound;
        private boolean scheduled = false;

        DelayQueue(boolean isOutbound) {
            this.isOutbound = isOutbound;
        }

        void accept(ChannelHandlerContext ctx, Packet<?> packet, ChannelPromise promise, long delayNanos) {
            // Packets that change the protocol phase must not overtake the ones that are still waiting
            if (packet.isTerminal() || !isPlayConnection()) {
                release(ctx);
                forward(ctx, packet, promise);
                return;
            }
            if (delayNanos <= 0 && packets.isEmpty()) {
                forward(ctx, packet, promise);
                return;
            }
            packets.add(new DelayedPacket(packet, promise, System.nanoTime() + delayNanos));
            schedule(ctx);
        }

        void release(ChannelHandlerContext ctx) {
            if (packets.isEmpty()) {
                return;
            }
            DelayedPacket next;
            while ((next = packets.poll()) != null) {
                forward(ctx, next.msg(), next.promise());
            }
            flush(ctx);
        }

        private void schedule(ChannelHandlerContext ctx) {
            if (scheduled || packets.isEmpty()) {
                return;
            }
            scheduled = true;
            long wait = packets.peek().deadline() - System.nanoTime() - SPIN_NANOS;
            ctx.executor().schedule(() -> drain(ctx), Math.max(0, wait), TimeUnit.NANOSECONDS);
        }

        private void drain(ChannelHandlerContext ctx) {
            scheduled = false;
            boolean needsFlush = false;
            DelayedPacket next;
            while ((next = packets.peek()) != null) {
                long wait = next.deadline() - System.nanoTime();
                if (wait > 0 && needsFlush) {
                    flush(ctx);
                    needsFlush = false;
                }
                if (wait > SPIN_NANOS) {
                    break;
                }
                while (System.nanoTime() - next.deadline() < 0) {
                    Thread.onSpinWait();
                }
                packets.poll();
                forward(ctx, next.msg(), next.promise());
                needsFlush = true;
            }
            if (needsFlush) {
                flush(ctx);
            }
            schedule(ctx);
        }

        private void forward(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (!isOutbound) {
                ctx.fireChannelRead(msg);
                return;
            }
            ctx.write(msg, promise);
        }

        private void flush(ChannelHandlerContext ctx) {
            if (isOutbound) {
                ctx.flush();
            }
        }
    }
}

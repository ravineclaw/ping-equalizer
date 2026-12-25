package petest;

import static petest.Reflect.call;
import static petest.Reflect.field;

import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.bukkit.entity.Player;

/** Simulates a slower connection on the server side and measures the real round trip to the client. */
final class Network {
    private static final long SPIKE_NANOS = 120_000_000L;
    private static final int RTT_SAMPLES = 40;

    /** Extra ping in milliseconds. */
    volatile int lag;
    /** Each direction of the extra ping varies by up to half of this, and a spike is added every 1.5 to 3.5 seconds. */
    volatile int jitter;
    /** Mod packets received since the player joined, including those on channels the plugin didn't register. */
    final List<String> modPackets = new CopyOnWriteArrayList<>();

    private final PeTest test;
    private final Random random = new Random(1);
    private final Map<Long, CompletableFuture<Long>> beats = new ConcurrentHashMap<>();
    private volatile Channel channel;
    private long nextBeat = -900_000;
    private long nextSpike;
    private Object loggedKeepAlivesFor;

    record Rtt(double median, double low, double high) {
        @Override
        public String toString() {
            return String.format("%.1f ms (10%%-90%%: %.1f-%.1f)", median, low, high);
        }
    }

    Network(PeTest test) {
        this.test = test;
    }

    void onJoin(Player player) {
        modPackets.clear();
        lag = 0;
        jitter = 0;
        try {
            Object connection = field(field(call(player, "getHandle"), "connection"), "connection");
            channel = (Channel) field(connection, "channel");
            if (channel.pipeline().get("petest") == null) {
                channel.pipeline().addBefore("packet_handler", "petest", new Handler());
            }
        } catch (ReflectiveOperationException e) {
            test.check("network handler installed", false, e.toString());
        }
    }

    /** Uses keepalives that never reach the server thread, so server lag doesn't count. */
    Rtt measure() throws Exception {
        var constructor = Class.forName("net.minecraft.network.protocol.common.ClientboundKeepAlivePacket").getConstructor(long.class);
        var samples = new ArrayList<Double>();
        for (int i = 0; i < RTT_SAMPLES; i++) {
            long id = nextBeat--;
            var reply = new CompletableFuture<Long>();
            beats.put(id, reply);
            Object packet = constructor.newInstance(id);
            long[] sent = new long[1];
            channel.eventLoop().execute(() -> {
                sent[0] = System.nanoTime();
                channel.writeAndFlush(packet);
            });
            samples.add((reply.get(10, TimeUnit.SECONDS) - sent[0]) / 1e6);
            Thread.sleep(15 + (i * 7) % 20);
        }
        Collections.sort(samples);
        return new Rtt(samples.get(RTT_SAMPLES / 2), samples.get(RTT_SAMPLES / 10), samples.get(RTT_SAMPLES * 9 / 10 - 1));
    }

    private long oneWayNanos() {
        if (jitter == 0) {
            return lag * 500_000L;
        }
        return lag * 500_000L + (long) ((random.nextDouble() - 0.5) * jitter * 1e6) + spikeNanos();
    }

    private long spikeNanos() {
        long now = System.nanoTime();
        if (now < nextSpike) {
            return 0;
        }
        nextSpike = now + 1_500_000_000L + (long) (random.nextDouble() * 2e9);
        return SPIKE_NANOS;
    }

    private final class Handler extends ChannelDuplexHandler {
        private long lastOut;
        private long lastIn;

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            long at = Math.max(lastOut, System.nanoTime() + oneWayNanos());
            if (lag == 0 && at <= System.nanoTime()) {
                ctx.write(msg, promise);
                return;
            }
            lastOut = at;
            runAt(ctx, at, () -> ctx.writeAndFlush(msg, promise));
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            long at = Math.max(lastIn, System.nanoTime() + oneWayNanos());
            if (lag == 0 && at <= System.nanoTime()) {
                receive(ctx, msg);
                return;
            }
            lastIn = at;
            runAt(ctx, at, () -> receive(ctx, msg));
        }

        /** Timers fire up to 2 ms late, so the end of the wait is spent spinning. */
        private void runAt(ChannelHandlerContext ctx, long at, Runnable task) {
            ctx.executor().schedule(() -> {
                while (System.nanoTime() - at < 0) {
                    Thread.onSpinWait();
                }
                task.run();
            }, Math.max(0, at - System.nanoTime() - 2_000_000), TimeUnit.NANOSECONDS);
        }

        private void receive(ChannelHandlerContext ctx, Object msg) {
            try {
                switch (msg.getClass().getSimpleName()) {
                    case "ServerboundKeepAlivePacket" -> {
                        long id = (Long) call(msg, "getId");
                        var reply = beats.remove(id);
                        if (reply != null) {
                            reply.complete(System.nanoTime());
                            return;
                        }
                        forgetIgnoredKeepAlives(ctx, id);
                    }
                    case "ServerboundCustomPayloadPacket" -> {
                        String id = String.valueOf(call(call(call(msg, "payload"), "type"), "id"));
                        if (id.startsWith(PeTest.NAMESPACE)) {
                            modPackets.add(id.substring(PeTest.NAMESPACE.length()));
                        }
                    }
                    default -> { }
                }
            } catch (ReflectiveOperationException e) {
                test.check("packet inspected", false, e.toString());
            }
            ctx.fireChannelRead(msg);
        }
    }

    /**
     * Paper before 26.1.2 ignores keepalive replies that arrive while the player goes back to the configuration
     * phase, but keeps waiting for them and kicks the player for the next reply. That happens on any connection with
     * a high ping, so the ignored ones are dropped here. The paper-bug suite leaves them alone to show the problem.
     */
    private void forgetIgnoredKeepAlives(ChannelHandlerContext ctx, long replyId) throws ReflectiveOperationException {
        if (test.suite.equals("paper-bug")) {
            return;
        }
        Object listener = call(ctx.pipeline().get("packet_handler"), "getPacketListener");
        if (!PeTest.isConfiguring(listener)) {
            return;
        }
        Collection<?> pending = pendingKeepAlives(listener);
        if (pending == null) {
            return;
        }
        var ids = new ArrayList<Long>();
        for (Object keepAlive : pending) {
            ids.add((Long) call(keepAlive, "challengeId"));
        }
        int ignored = ids.indexOf(replyId);
        if (ignored > 0) {
            var iterator = pending.iterator();
            for (int i = 0; i < ignored; i++) {
                iterator.next();
                iterator.remove();
            }
        }
        if (ignored > 0 || loggedKeepAlivesFor != listener) {
            test.log("keepalives waiting " + ids + ", reply " + replyId + (ignored > 0 ? ", Paper would kick" : ""));
        }
        loggedKeepAlivesFor = listener;
    }

    /** Null on 1.21.5 and older, which only wait for one at a time. */
    private static Collection<?> pendingKeepAlives(Object listener) throws ReflectiveOperationException {
        for (String owner : List.of("keepAlive", "player")) {
            try {
                return (Collection<?>) field(field(listener, owner), "pendingKeepAlives");
            } catch (NoSuchFieldException ignored) {
                // 1.21.6 keeps them on the player
            }
        }
        return null;
    }
}

package net.ravenclaw.ravenclawspingequalizer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Feeds the meter simulated pings and checks how far its result is from the real ping. */
class BasePingMeterTest {
    private static final int RUNS = 20;
    private static final long MILLI = 1_000_000L;

    @Test
    void steadyConnection() {
        assertWorstError(1, new Connection());
    }

    @Test
    void jitterAndSpikes() {
        assertWorstError(6, new Connection().jitter(16));
    }

    @Test
    void serverRepliesOnTicks() {
        assertWorstError(6, new Connection().repliesOnTicks());
    }

    @Test
    void serverRepliesOnTicksWithJitter() {
        assertWorstError(7, new Connection().repliesOnTicks().jitter(4));
    }

    @Test
    void lagSpikeMovesTheTicks() {
        assertWorstError(7, new Connection().repliesOnTicks().jitter(4).ticksMoveAt(7));
    }

    /** The server stops answering a few times within a second, which must not throw away the good measurements. */
    @Test
    void serverFreezes() {
        assertWorstError(8, new Connection().repliesOnTicks().jitter(4).serverFreezesAt(8));
        assertWorstError(8, new Connection().repliesOnTicks().jitter(4).serverFreezesAt(8).ticksMoveAt(9));
        assertWorstError(12, new Connection().repliesOnTicks().jitter(16).serverFreezesAt(8));
    }

    @Test
    void followsChangesWithinFourSeconds() {
        for (Connection connection : new Connection[] {new Connection(), new Connection().jitter(16), new Connection().repliesOnTicks()}) {
            for (int run = 0; run < RUNS; run++) {
                double error = connection.pingChangesAt(10).worstError(run, 14, 20);
                assertTrue(error <= 8, "off by " + error + " ms in run " + run);
            }
        }
    }

    @Test
    void ignoresRepliesToOtherPings() {
        BasePingMeter meter = new BasePingMeter();
        meter.onSent(1, 0);
        assertFalse(meter.onReceived(2, MILLI));
        assertTrue(meter.onReceived(1, MILLI));
        assertFalse(meter.onReceived(1, MILLI));
    }

    @Test
    void unknownUntilMeasured() {
        BasePingMeter meter = new BasePingMeter();
        assertEquals(-1, meter.get());
        meter.seed(80);
        assertEquals(80, meter.get());
        meter.reset();
        assertEquals(-1, meter.get());
    }

    private static void assertWorstError(double allowed, Connection connection) {
        for (int run = 0; run < RUNS; run++) {
            double error = connection.worstError(run, 4, 20);
            assertTrue(error <= allowed, "off by " + error + " ms in run " + run + ", allowed " + allowed);
        }
    }

    private static final class Connection {
        private double jitter = 0;
        private boolean onTicks = false;
        private double ticksMoveAt = Double.MAX_VALUE;
        private double pingChangesAt = Double.MAX_VALUE;
        private double serverFreezesAt = Double.MAX_VALUE;

        private record Reply(long id, long nanos) {}

        Connection jitter(double millis) {
            jitter = millis;
            return this;
        }

        Connection repliesOnTicks() {
            onTicks = true;
            return this;
        }

        Connection ticksMoveAt(double seconds) {
            ticksMoveAt = seconds;
            return this;
        }

        Connection serverFreezesAt(double seconds) {
            serverFreezesAt = seconds;
            return this;
        }

        Connection pingChangesAt(double seconds) {
            pingChangesAt = seconds;
            return this;
        }

        /** The largest error in milliseconds between two times in seconds. */
        double worstError(int seed, double from, double to) {
            Random random = new Random(seed);
            BasePingMeter meter = new BasePingMeter();
            var replies = new PriorityQueue<Reply>(Comparator.comparingLong(Reply::nanos));
            double tickOffset = random.nextDouble() * 50;
            boolean ticksMoved = false;
            double[] freezeEnds = new double[5];
            double freezeStart = serverFreezesAt * 1000;
            for (int i = 0; i < freezeEnds.length; i++) {
                freezeEnds[i] = (i == 0 ? freezeStart : freezeEnds[i - 1]) + 100 + random.nextDouble() * 150;
            }
            double worst = 0;
            long id = 0;
            long now = 0;
            while (now < to * 1e9) {
                double seconds = now / 1e9;
                double ping = seconds < pingChangesAt ? 40 : 90;
                if (!ticksMoved && seconds >= ticksMoveAt) {
                    ticksMoved = true;
                    tickOffset += 15 + random.nextDouble() * 20;
                }
                double spike = jitter > 0 && random.nextInt(50) == 0 ? 120 : 0;
                double arrival = now / 1e6 + ping / 2 + (random.nextDouble() - 0.5) * jitter + spike;
                if (onTicks) {
                    double tick = Math.ceil((arrival - tickOffset) / 50) * 50 + tickOffset;
                    if (tick >= freezeStart) {
                        for (double end : freezeEnds) {
                            if (tick < end) {
                                tick = end;
                                break;
                            }
                        }
                    }
                    arrival = Math.max(arrival, tick + Math.abs(random.nextGaussian()) * 3);
                }
                meter.onSent(id, now);
                replies.add(new Reply(id++, (long) ((arrival + ping / 2 + (random.nextDouble() - 0.5) * jitter) * 1e6)));

                now += meter.intervalNanos();
                while (!replies.isEmpty() && replies.peek().nanos() <= now) {
                    Reply reply = replies.poll();
                    meter.onReceived(reply.id(), reply.nanos());
                }
                if (seconds >= from) {
                    worst = Math.max(worst, Math.abs(meter.get() - ping));
                }
            }
            return worst;
        }
    }
}

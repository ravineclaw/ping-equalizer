package net.ravenclaw.ravenclawspingequalizer;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Measures the ping without the added delay. Both timestamps are taken at the network side of the delay
 * queues, so the delay never has to be subtracted.
 *
 * <p>Some servers, such as older Paper versions, only send the reply on their next tick, which adds up to
 * 50 ms. That wait depends on when the ping was sent, so it can be recognized and removed. The ping interval
 * spreads the pings evenly over a tick to make that possible.
 *
 * <p>All recent samples are used while the ping is steady. Once the newest ones agree on another ping, it has
 * changed and the older ones are dropped. The same happens when a lag spike moves the ticks of the server. While
 * the server freezes, the newest ones don't agree on anything, so the older ones are kept.
 */
public final class BasePingMeter {
    private static final int WINDOW = 96;
    private static final int RECENT = 32;
    private static final int KEPT_AFTER_CHANGE = 16;
    private static final double CHANGE_MS = 10;
    private static final double AGREEING_SPREAD_MS = 25;
    private static final int MIN_SAMPLES = 10;
    private static final double SMOOTHING = 0.3;
    private static final double TICK_MS = 50;
    private static final double MIN_TICK_WAIT_SPREAD_MS = 22;
    private static final long PENDING_MAX_AGE_NANOS = 10_000_000_000L;

    /** 50 ms times the golden ratio, which lands on a new part of the tick every time. */
    private static final long FAST_INTERVAL_NANOS = 30_902_000L;
    private static final long INTERVAL_NANOS = 50_000_000L + FAST_INTERVAL_NANOS;

    private final Map<Long, Long> pending = new HashMap<>();
    private final double[] samples = new double[WINDOW];
    private final long[] sentTimes = new long[WINDOW];
    private int count = 0;
    private int next = 0;
    private double average = -1;
    private int received = 0;
    private boolean repliesOnTicks = false;
    private int disagreements = 0;

    public synchronized long intervalNanos() {
        return count < RECENT ? FAST_INTERVAL_NANOS : INTERVAL_NANOS;
    }

    public synchronized void onSent(long id, long nanos) {
        pending.values().removeIf(sent -> nanos - sent > PENDING_MAX_AGE_NANOS);
        pending.put(id, nanos);
    }

    /** Returns whether the reply belongs to a ping sent by this meter. */
    public synchronized boolean onReceived(long id, long nanos) {
        Long sent = pending.remove(id);
        if (sent == null) {
            return false;
        }
        samples[next] = Math.max(0, (nanos - sent) / 1_000_000.0);
        sentTimes[next] = sent;
        next = (next + 1) % WINDOW;
        count = Math.min(count + 1, WINDOW);
        received++;
        if (count >= MIN_SAMPLES) {
            Fit fit = fit(count);
            Fit recent = fit;
            if (count > RECENT) {
                recent = fit(RECENT);
                Fit newest = fit(KEPT_AFTER_CHANGE);
                if (Math.abs(ping(recent) - ping(fit)) > CHANGE_MS && spread(newest) < AGREEING_SPREAD_MS) {
                    count = KEPT_AFTER_CHANGE;
                    fit = newest;
                } else if (repliesOnTicks && !fit.looksLikeTicks() && recent.looksLikeTicks()) {
                    count = RECENT;
                    fit = recent;
                }
            }
            detectTicks(fit, recent);
            average = average < 0 || count == MIN_SAMPLES ? ping(fit) : average + (ping(fit) - average) * SMOOTHING;
        }
        return true;
    }

    /** The ping and the spread of the samples, as they are and with the wait for the next tick removed. */
    private record Fit(double ping, double spread, double pingWithoutWait, double spreadWithoutWait) {
        boolean looksLikeTicks() {
            return spread >= MIN_TICK_WAIT_SPREAD_MS && spreadWithoutWait <= spread * 0.7;
        }
    }

    private double ping(Fit fit) {
        return repliesOnTicks ? fit.pingWithoutWait() : fit.ping();
    }

    private double spread(Fit fit) {
        return repliesOnTicks ? fit.spreadWithoutWait() : fit.spread();
    }

    private Fit fit(int size) {
        double[] pings = new double[size];
        double[] sent = new double[size];
        for (int i = 0; i < size; i++) {
            int index = Math.floorMod(next - 1 - i, WINDOW);
            pings[i] = samples[index];
            sent[i] = (sentTimes[index] - sentTimes[Math.floorMod(next - 1, WINDOW)]) / 1_000_000.0;
        }
        double[] sorted = pings.clone();
        Arrays.sort(sorted);

        // Assume in turn that each ping was sent right before a tick and remove the wait the others would have had
        double lowestError = Double.MAX_VALUE;
        double bestSpread = 0;
        double best = 0;
        double[] withoutWait = new double[size];
        for (int tick = 0; tick < size; tick++) {
            for (int i = 0; i < size; i++) {
                double sinceTick = (sent[i] - sent[tick]) % TICK_MS;
                double wait = sinceTick > 0 ? TICK_MS - sinceTick : -sinceTick;
                withoutWait[i] = pings[i] - wait;
            }
            Arrays.sort(withoutWait);
            double candidate = median(withoutWait);
            double error = 0;
            for (double ping : withoutWait) {
                error += Math.min(TICK_MS, Math.abs(ping - candidate));
            }
            if (error < lowestError) {
                lowestError = error;
                bestSpread = spread(withoutWait);
                best = candidate;
            }
        }
        // The tick came up to one gap between pings later than assumed
        return new Fit(median(sorted), spread(sorted), Math.max(0, best - TICK_MS / size / 2), bestSpread);
    }

    /** A server doesn't stop replying on ticks, so a bad fit isn't enough to leave. The replies must be close together. */
    private void detectTicks(Fit fit, Fit recent) {
        boolean disagrees = repliesOnTicks ? recent.spread() < MIN_TICK_WAIT_SPREAD_MS : fit.looksLikeTicks();
        if (!disagrees) {
            disagreements = 0;
        } else if (++disagreements >= RECENT || received < RECENT) {
            repliesOnTicks = !repliesOnTicks;
            disagreements = 0;
        }
    }

    private static double median(double[] sorted) {
        return sorted[(sorted.length - 1) / 2];
    }

    /** The range of the middle 60%, so that spikes don't count. */
    private static double spread(double[] sorted) {
        return sorted[sorted.length * 4 / 5] - sorted[sorted.length / 5];
    }

    /** Used until enough real samples replace it. */
    synchronized void seed(double pingMs) {
        if (count < MIN_SAMPLES) {
            average = pingMs;
        }
    }

    /** The base ping in milliseconds, or -1 if there is none yet. */
    synchronized double get() {
        return average;
    }

    synchronized void reset() {
        pending.clear();
        count = 0;
        next = 0;
        received = 0;
        average = -1;
        repliesOnTicks = false;
        disagreements = 0;
    }
}

package net.ravenclaw.ravenclawspingequalizer;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.util.Util;

public class PingEqualizerState {
    public enum Mode { OFF, ADD, TOTAL }

    public static final int MAX_ADDED_PING_MS = 400;

    private static final PingEqualizerState INSTANCE = new PingEqualizerState();

    private static final long PING_REPLY_TIMEOUT_MS = 3000;
    private static final double STEADY_RANGE_MS = 10;
    private static final double STEADY_DRIFT = 0.04;

    private final BasePingMeter basePing = new BasePingMeter();

    private volatile Mode currentMode = Mode.OFF;
    private volatile long delayNanos = 0;
    private int target = 0;
    private boolean serverEnabled = true;
    private long measuringSince = 0;

    private PingEqualizerState() {}
    public static PingEqualizerState getInstance() { return INSTANCE; }

    public void setOff() {
        currentMode = Mode.OFF;
        target = 0;
        delayNanos = 0;
        basePing.reset();
    }

    public void setServerEnabled(boolean enabled) {
        serverEnabled = enabled;
        if (!enabled) {
            setOff();
        }
    }

    /** Returns whether the equalizer was still on, which happens when a server moves the player to another one. */
    public boolean onServerJoined() {
        boolean wasOn = currentMode != Mode.OFF;
        serverEnabled = true;
        setOff();
        return wasOn;
    }

    public void setAddPing(int amount) {
        start(Mode.ADD, clampAddedPing(amount));
    }

    public void setTotalPing(int amount) {
        start(Mode.TOTAL, Math.max(0, amount));
    }

    private void start(Mode mode, int newTarget) {
        if (!serverEnabled) {
            setOff();
            return;
        }
        if (currentMode == Mode.OFF) {
            basePing.reset();
            measuringSince = Util.getMeasuringTimeMs();
        }
        target = newTarget;
        currentMode = mode;
        tick(MinecraftClient.getInstance());
    }

    public void tick(MinecraftClient client) {
        if (currentMode == Mode.OFF || client.player == null) {
            return;
        }
        ClientPlayNetworkHandler connection = client.getNetworkHandler();
        if (connection == null) {
            return;
        }

        if (currentMode == Mode.ADD) {
            setDelay(target);
            return;
        }

        double base = basePing.get();
        if (base < 0 && Util.getMeasuringTimeMs() - measuringSince >= PING_REPLY_TIMEOUT_MS) {
            // This server doesn't answer ping requests, so the player list is the only source left
            PlayerListEntry self = connection.getPlayerListEntry(client.player.getUuid());
            if (self != null) {
                basePing.seed(Math.max(0, self.getLatency() - getCurrentDelayMs()));
                base = basePing.get();
            }
        }
        if (base >= 0) {
            setDelay(steadyDelay(clampAddedPing(target - base)));
        }
    }

    /** Follows real ping changes right away, but only drifts through small ones so that jitter doesn't move the delay. */
    private double steadyDelay(double wanted) {
        double current = delayNanos / 1_000_000.0;
        double difference = wanted - current;
        return Math.abs(difference) > STEADY_RANGE_MS ? wanted : current + difference * STEADY_DRIFT;
    }

    private void setDelay(double delayMs) {
        delayNanos = Math.round(clampAddedPing(delayMs) * 1_000_000.0);
    }

    private static double clampAddedPing(double amount) {
        return Math.min(MAX_ADDED_PING_MS, Math.max(0, amount));
    }

    private static int clampAddedPing(int amount) {
        return Math.min(MAX_ADDED_PING_MS, Math.max(0, amount));
    }

    public long getOutboundDelayNanos() {
        return delayNanos / 2;
    }

    public long getInboundDelayNanos() {
        return delayNanos - delayNanos / 2;
    }

    public String getStatusMessage() {
        if (!serverEnabled) {
            return "Ping Equalizer: disabled by server";
        }
        String mode = switch (currentMode) {
            case OFF -> "OFF";
            case ADD -> "ADD +" + target + "ms";
            case TOTAL -> "TOTAL " + target + "ms";
        };
        if (currentMode == Mode.OFF) {
            return "Ping Equalizer: OFF";
        }
        if (getMeasuredBasePing() < 0) {
            return String.format("Ping Equalizer: %s | Added: %dms | Measuring base ping...", mode, getCurrentDelayMs());
        }
        return String.format("Ping Equalizer: %s | Base: %dms | Added: %dms | Total: %dms",
                mode, getBasePing(), getCurrentDelayMs(), getTotalPing());
    }

    public BasePingMeter getBasePingMeter() {
        return basePing;
    }

    public Mode getMode() {
        return currentMode;
    }

    public int getTargetMs() {
        return target;
    }

    public int getCurrentDelayMs() {
        return (int) Math.round(delayNanos / 1_000_000.0);
    }

    /** Last measured base ping, or -1 if it hasn't been measured. */
    public int getMeasuredBasePing() {
        return (int) Math.round(basePing.get());
    }

    public int getBasePing() {
        return Math.max(0, getMeasuredBasePing());
    }

    public int getTotalPing() {
        return (int) Math.round(Math.max(0, basePing.get()) + delayNanos / 1_000_000.0);
    }

    public boolean isOffMode() {
        return currentMode == Mode.OFF;
    }

    public boolean isServerEnabled() {
        return serverEnabled;
    }

    public boolean isAddingDelay(int amount) {
        return currentMode == Mode.ADD && target == clampAddedPing(amount);
    }

    public boolean isTotalPingTarget(int amount) {
        return currentMode == Mode.TOTAL && target == Math.max(0, amount);
    }
}

package net.ravenclaw.ravenclawspingequalizer.client;

import java.util.Locale;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Util;
import net.ravenclaw.ravenclawspingequalizer.PingEqualizerState;
import net.ravenclaw.ravenclawspingequalizer.net.PingEqualizerHelloPayload;
import net.ravenclaw.ravenclawspingequalizer.net.PingEqualizerStateUpdatePayload;

/**
 * Tells the server that the mod is present and keeps it up to date with the current state.
 * Every server gets the hello, since servers ignore channels they don't know. Updates only go to
 * servers that support the mod, which they show by registering the channel or sending one of its packets.
 */
final class ServerStateReporter {
    static final int PROTOCOL_VERSION = 2;

    private static final long DELAY_REPORT_INTERVAL_MS = 1000;

    private boolean helloSent = false;
    private boolean serverSupported = false;
    private boolean updateRequested = false;
    private PingEqualizerStateUpdatePayload lastUpdate = null;
    private long lastUpdateTimeMs = 0;

    void reset() {
        helloSent = false;
        serverSupported = false;
        updateRequested = false;
        lastUpdate = null;
        lastUpdateTimeMs = 0;
    }

    void onServerPacket() {
        serverSupported = true;
    }

    void requestUpdate() {
        updateRequested = true;
    }

    void tick(MinecraftClient client) {
        if (client.player == null) {
            return;
        }

        if (!helloSent) {
            ClientPlayNetworking.send(new PingEqualizerHelloPayload(
                    PROTOCOL_VERSION,
                    modVersion(),
                    PingEqualizerState.MAX_ADDED_PING_MS
            ));
            helloSent = true;
        }

        if (!serverSupported && !ClientPlayNetworking.canSend(PingEqualizerStateUpdatePayload.ID)) {
            return;
        }

        PingEqualizerStateUpdatePayload update = currentState();
        long now = Util.getMeasuringTimeMs();
        if (updateRequested || settingsChanged(update)
                || (!update.equals(lastUpdate) && now - lastUpdateTimeMs >= DELAY_REPORT_INTERVAL_MS)) {
            ClientPlayNetworking.send(update);
            updateRequested = false;
            lastUpdate = update;
            lastUpdateTimeMs = now;
        }
    }

    private boolean settingsChanged(PingEqualizerStateUpdatePayload update) {
        return lastUpdate == null
                || update.serverEnabled() != lastUpdate.serverEnabled()
                || !update.mode().equals(lastUpdate.mode())
                || update.targetMs() != lastUpdate.targetMs();
    }

    private static PingEqualizerStateUpdatePayload currentState() {
        PingEqualizerState state = PingEqualizerState.getInstance();
        int basePing = state.getMeasuredBasePing();
        int delay = state.getCurrentDelayMs();
        return new PingEqualizerStateUpdatePayload(
                state.isServerEnabled(),
                state.getMode().name().toLowerCase(Locale.ROOT),
                state.getTargetMs(),
                delay,
                basePing,
                basePing < 0 ? -1 : state.getTotalPing()
        );
    }

    private static String modVersion() {
        return FabricLoader.getInstance().getModContainer("ravenclawspingequalizer")
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
    }
}

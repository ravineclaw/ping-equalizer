package net.ravenclaw.ravenclawspingequalizer.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record PingEqualizerStateUpdatePayload(
        boolean serverEnabled,
        String mode,
        int targetMs,
        int currentDelayMs,
        int basePingMs,
        int totalPingMs
) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<PingEqualizerStateUpdatePayload> ID =
            new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("ravenclawspingequalizer", "state_update"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PingEqualizerStateUpdatePayload> CODEC =
            CustomPacketPayload.codec(
                    (payload, buf) -> {
                        buf.writeBoolean(payload.serverEnabled());
                        buf.writeUtf(payload.mode());
                        buf.writeVarInt(payload.targetMs());
                        buf.writeVarInt(payload.currentDelayMs());
                        buf.writeVarInt(payload.basePingMs());
                        buf.writeVarInt(payload.totalPingMs());
                    },
                    buf -> new PingEqualizerStateUpdatePayload(
                            buf.readBoolean(),
                            buf.readUtf(),
                            buf.readVarInt(),
                            buf.readVarInt(),
                            buf.readVarInt(),
                            buf.readVarInt()
                    )
            );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}

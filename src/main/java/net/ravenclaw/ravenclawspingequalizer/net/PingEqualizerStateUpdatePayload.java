package net.ravenclaw.ravenclawspingequalizer.net;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record PingEqualizerStateUpdatePayload(
        boolean serverEnabled,
        String mode,
        int targetMs,
        int currentDelayMs,
        int basePingMs,
        int totalPingMs
) implements CustomPayload {
    public static final CustomPayload.Id<PingEqualizerStateUpdatePayload> ID =
            new CustomPayload.Id<>(Identifier.of("ravenclawspingequalizer", "state_update"));

    public static final PacketCodec<RegistryByteBuf, PingEqualizerStateUpdatePayload> CODEC =
            PacketCodec.of(
                    (payload, buf) -> {
                        buf.writeBoolean(payload.serverEnabled());
                        buf.writeString(payload.mode());
                        buf.writeVarInt(payload.targetMs());
                        buf.writeVarInt(payload.currentDelayMs());
                        buf.writeVarInt(payload.basePingMs());
                        buf.writeVarInt(payload.totalPingMs());
                    },
                    buf -> new PingEqualizerStateUpdatePayload(
                            buf.readBoolean(),
                            buf.readString(),
                            buf.readVarInt(),
                            buf.readVarInt(),
                            buf.readVarInt(),
                            buf.readVarInt()
                    )
            );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}

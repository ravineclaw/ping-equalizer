package net.ravenclaw.ravenclawspingequalizer.net;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record PingEqualizerHelloPayload(
        int protocolVersion,
        String modVersion,
        int maxAddedDelayMs
) implements CustomPayload {
    public static final CustomPayload.Id<PingEqualizerHelloPayload> ID =
            new CustomPayload.Id<>(Identifier.of("ravenclawspingequalizer", "hello"));

    public static final PacketCodec<RegistryByteBuf, PingEqualizerHelloPayload> CODEC =
            PacketCodec.of(
                    (payload, buf) -> {
                        buf.writeVarInt(payload.protocolVersion());
                        buf.writeString(payload.modVersion());
                        buf.writeVarInt(payload.maxAddedDelayMs());
                    },
                    buf -> new PingEqualizerHelloPayload(
                            buf.readVarInt(),
                            buf.readString(),
                            buf.readVarInt()
                    )
            );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}

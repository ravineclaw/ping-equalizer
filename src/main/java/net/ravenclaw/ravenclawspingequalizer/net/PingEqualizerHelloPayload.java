package net.ravenclaw.ravenclawspingequalizer.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record PingEqualizerHelloPayload(
        int protocolVersion,
        String modVersion,
        int maxAddedDelayMs
) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<PingEqualizerHelloPayload> ID =
            new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("ravenclawspingequalizer", "hello"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PingEqualizerHelloPayload> CODEC =
            CustomPacketPayload.codec(
                    (payload, buf) -> {
                        buf.writeVarInt(payload.protocolVersion());
                        buf.writeUtf(payload.modVersion());
                        buf.writeVarInt(payload.maxAddedDelayMs());
                    },
                    buf -> new PingEqualizerHelloPayload(
                            buf.readVarInt(),
                            buf.readUtf(),
                            buf.readVarInt()
                    )
            );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}

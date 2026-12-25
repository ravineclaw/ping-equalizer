package net.ravenclaw.ravenclawspingequalizer.mixin;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.DisconnectionInfo;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;
import net.minecraft.network.NetworkSide;
import net.ravenclaw.ravenclawspingequalizer.PingEqualizerState;
import net.ravenclaw.ravenclawspingequalizer.net.PingEqualizerChannelHandler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientConnection.class)
public abstract class ClientConnectionMixin {

    @Shadow
    private Channel channel;

    @Shadow
    @Final
    private NetworkSide side;

    @Unique
    private boolean pingEqualizer$disconnected = false;

    @Inject(method = "channelActive", at = @At("TAIL"))
    private void pingEqualizer$onChannelActive(ChannelHandlerContext context, CallbackInfo ci) {
        pingEqualizer$installHandler(context.pipeline());
    }

    /** Other mods can rebuild the pipeline, so the handler is added back if it went missing. */
    @Inject(method = "tick", at = @At("TAIL"))
    private void pingEqualizer$onTick(CallbackInfo ci) {
        if (pingEqualizer$isClientConnection() && channel != null && channel.isOpen()
                && channel.pipeline().get(PingEqualizerChannelHandler.HANDLER_NAME) == null) {
            ChannelPipeline pipeline = channel.pipeline();
            channel.eventLoop().execute(() -> pingEqualizer$installHandler(pipeline));
        }
    }

    @Inject(method = "disconnect(Lnet/minecraft/network/DisconnectionInfo;)V", at = @At("HEAD"))
    private void pingEqualizer$onDisconnect(DisconnectionInfo details, CallbackInfo ci) {
        // Closing the channel disconnects again with another reason, so only the first one counts
        if (!pingEqualizer$isClientConnection() || pingEqualizer$disconnected) {
            return;
        }
        pingEqualizer$disconnected = true;
        if (!pingEqualizer$isTransfer(details.reason())) {
            PingEqualizerState.getInstance().setOff();
        }
    }

    /** A transfer moves the player to another server, so the reset is announced there. */
    @Unique
    private static boolean pingEqualizer$isTransfer(Text reason) {
        return reason.getContent() instanceof TranslatableTextContent contents && contents.getKey().equals("disconnect.transfer");
    }

    @Unique
    private boolean pingEqualizer$isClientConnection() {
        return this.side == NetworkSide.CLIENTBOUND;
    }

    @Unique
    private void pingEqualizer$installHandler(ChannelPipeline pipeline) {
        if (!pingEqualizer$isClientConnection() || pipeline.get(PingEqualizerChannelHandler.HANDLER_NAME) != null) {
            return;
        }
        ChannelHandlerContext self = pipeline.context((ChannelHandler) (Object) this);
        if (self != null) {
            pipeline.addBefore(self.name(), PingEqualizerChannelHandler.HANDLER_NAME, new PingEqualizerChannelHandler());
        }
    }
}

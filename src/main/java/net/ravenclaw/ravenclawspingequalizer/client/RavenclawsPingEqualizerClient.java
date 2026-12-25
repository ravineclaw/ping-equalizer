package net.ravenclaw.ravenclawspingequalizer.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.ravenclaw.ravenclawspingequalizer.PingEqualizerState;
import net.ravenclaw.ravenclawspingequalizer.net.PingEqualizerControlPayload;
import net.ravenclaw.ravenclawspingequalizer.net.PingEqualizerHelloPayload;
import net.ravenclaw.ravenclawspingequalizer.net.PingEqualizerStateQueryPayload;
import net.ravenclaw.ravenclawspingequalizer.net.PingEqualizerStateResponsePayload;
import net.ravenclaw.ravenclawspingequalizer.net.PingEqualizerStateUpdatePayload;

public class RavenclawsPingEqualizerClient implements ClientModInitializer {

    private final ServerStateReporter serverReporter = new ServerStateReporter();
    private String lastMessage = "";
    private boolean showReset = false;

    @Override
    public void onInitializeClient() {
        PayloadTypeRegistry.clientboundPlay().register(PingEqualizerControlPayload.ID, PingEqualizerControlPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(PingEqualizerStateQueryPayload.ID, PingEqualizerStateQueryPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(PingEqualizerStateResponsePayload.ID, PingEqualizerStateResponsePayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(PingEqualizerHelloPayload.ID, PingEqualizerHelloPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(PingEqualizerStateUpdatePayload.ID, PingEqualizerStateUpdatePayload.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(PingEqualizerControlPayload.ID, (payload, context) -> {
            context.client().execute(() -> {
                serverReporter.onServerPacket();
                PingEqualizerState state = PingEqualizerState.getInstance();
                boolean wasEnabled = state.isServerEnabled();
                state.setServerEnabled(payload.enabled());
                serverReporter.requestUpdate();
                if (wasEnabled != payload.enabled()) {
                    lastMessage = "";
                    sendLocalMessage(payload.enabled()
                            ? "Ping Equalizer enabled by server."
                            : "\u00A7cPing Equalizer disabled by server.");
                }
            });
        });
        ClientPlayNetworking.registerGlobalReceiver(PingEqualizerStateQueryPayload.ID, (payload, context) -> {
            context.client().execute(() -> {
                serverReporter.onServerPacket();
                PingEqualizerState state = PingEqualizerState.getInstance();
                ClientPlayNetworking.send(new PingEqualizerStateResponsePayload(
                        payload.requestId(),
                        state.isServerEnabled(),
                        state.getMode().name().toLowerCase(),
                        state.getCurrentDelayMs(),
                        state.getBasePing(),
                        state.getTotalPing()
                ));
            });
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            PingEqualizerState.getInstance().tick(client);
            serverReporter.tick(client);
            if (showReset && client.player != null) {
                showReset = false;
                sendLocalMessage("Ping Equalizer disabled after switching servers.");
            }
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            lastMessage = "";
            serverReporter.reset();
            showReset = PingEqualizerState.getInstance().onServerJoined();
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            LiteralCommandNode<FabricClientCommandSource> rootNode = dispatcher.register(
                    ClientCommands.literal("pingequalizer")
                            .then(ClientCommands.literal("add")
                                    .then(ClientCommands.argument("amount", IntegerArgumentType.integer(0))
                                            .executes(ctx -> {
                                                if (!ensureServerEnabled()) {
                                                    return 0;
                                                }
                                                if (isChatRestricted()) {
                                                    sendLocalMessage("\u00A7cSet your chat to Shown to use this. Changes are announced in public chat.");
                                                    return 0;
                                                }
                                                int amount = IntegerArgumentType.getInteger(ctx, "amount");
                                                PingEqualizerState state = PingEqualizerState.getInstance();
                                                if (amount == 0) {
                                                    if (state.isOffMode()) {
                                                        logNoChange("Ping Equalizer already disabled.");
                                                    } else {
                                                        state.setOff();
                                                        notifyStateChange("Disabled.");
                                                    }
                                                } else if (state.isAddingDelay(amount)) {
                                                    logNoChange("Ping Equalizer already adding " + state.getTargetMs() + "ms delay.");
                                                } else {
                                                    state.setAddPing(amount);
                                                    notifyStateChange("Added " + state.getTargetMs() + "ms delay.");
                                                }
                                                return 1;
                                            })
                                    )
                            )
                            .then(ClientCommands.literal("total")
                                    .then(ClientCommands.argument("amount", IntegerArgumentType.integer(0))
                                            .executes(ctx -> {
                                                if (!ensureServerEnabled()) {
                                                    return 0;
                                                }
                                                if (isChatRestricted()) {
                                                    sendLocalMessage("\u00A7cSet your chat to Shown to use this. Changes are announced in public chat.");
                                                    return 0;
                                                }
                                                int amount = IntegerArgumentType.getInteger(ctx, "amount");
                                                PingEqualizerState state = PingEqualizerState.getInstance();
                                                if (amount == 0) {
                                                    if (state.isOffMode()) {
                                                        logNoChange("Ping Equalizer already disabled.");
                                                    } else {
                                                        state.setOff();
                                                        notifyStateChange("Disabled.");
                                                    }
                                                } else if (state.isTotalPingTarget(amount)) {
                                                    logNoChange("Ping Equalizer already targeting " + amount + "ms total ping.");
                                                } else {
                                                    state.setTotalPing(amount);
                                                    notifyStateChange("Total ping set to " + amount + "ms.");
                                                }
                                                return 1;
                                            })
                                    )
                            )
                            .then(ClientCommands.literal("status")
                                    .executes(ctx -> {
                                        sendLocalMessage(PingEqualizerState.getInstance().getStatusMessage());
                                        return 1;
                                    })
                            )
                            .then(ClientCommands.literal("off")
                                    .executes(ctx -> {
                                        if (!ensureServerEnabled()) {
                                            return 0;
                                        }
                                        if (isChatRestricted()) {
                                            sendLocalMessage("\u00A7cSet your chat to Shown to use this. Changes are announced in public chat.");
                                            return 0;
                                        }
                                        PingEqualizerState state = PingEqualizerState.getInstance();
                                        if (state.isOffMode()) {
                                            logNoChange("Ping Equalizer already disabled.");
                                        } else {
                                            state.setOff();
                                            notifyStateChange("Disabled.");
                                        }
                                        return 1;
                                    })
                            )
            );

            dispatcher.register(ClientCommands.literal("pe").redirect(rootNode));
        });
    }

    private boolean ensureServerEnabled() {
        if (PingEqualizerState.getInstance().isServerEnabled()) {
            return true;
        }
        sendLocalMessage("\u00A7cPing Equalizer is disabled by this server.");
        return false;
    }

    private void notifyStateChange(String message) {
        if (message.equals(lastMessage)) {
            return;
        }
        lastMessage = message;
        sendPublicModeAnnouncement(message);
    }

    private static void sendLocalMessage(String message) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) {
            return;
        }
        // Hidden chat hides these messages too, so they go above the hotbar
        if (client.options.chatVisibility().get() == ChatVisiblity.HIDDEN) {
            client.player.sendOverlayMessage(Component.literal(message));
        } else {
            client.player.sendSystemMessage(Component.literal(message));
        }
    }

    private void sendPublicModeAnnouncement(String message) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.getConnection() == null || message == null || message.isEmpty()) {
            return;
        }
        String sanitized = stripFormattingCodes(message.replace("\n", " ").trim());
        if (sanitized.isEmpty()) {
            return;
        }
        client.getConnection().sendChat("[Ping Equalizer] " + sanitized);
    }

    private String stripFormattingCodes(String value) {
        return value.replaceAll("\u00A7.", "");
    }

    private void logNoChange(String message) {
        sendLocalMessage(message);
    }

    private boolean isChatRestricted() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.options == null) {
            return false;
        }
        return mc.options.chatVisibility().get() != ChatVisiblity.FULL;
    }
}

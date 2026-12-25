package petest;

import java.util.ArrayList;
import java.util.Collections;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Runs commands sent by the test plugin, reconnects after leaving, and holds the singleplayer checks. */
public class PeTestClient implements ClientModInitializer {
    private static final int RECONNECT_TICKS = 120;
    private static final String SERVER = System.getProperty("petest.server", "");

    private static volatile boolean stopping = false;
    private static int reconnectIn = -1;
    private static volatile long listReply;

    record Command(String command) implements CustomPacketPayload {
        static final Type<Command> ID = new Type<>(Identifier.fromNamespaceAndPath("petest", "cmd"));
        static final StreamCodec<RegistryFriendlyByteBuf, Command> CODEC =
                CustomPacketPayload.codec((payload, buf) -> buf.writeUtf(payload.command()), buf -> new Command(buf.readUtf()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return ID;
        }
    }

    @Override
    public void onInitializeClient() {
        if (System.getProperty("petest.suite", "").equals("singleplayer")) {
            ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
                if (message.getString().startsWith("There are")) {
                    listReply = System.nanoTime();
                }
            });
            ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> new Thread(() -> singleplayer(client), "petest").start());
            return;
        }

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> reconnectIn = -1);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reconnectIn = stopping ? -1 : RECONNECT_TICKS);
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (reconnectIn >= 0 && reconnectIn-- == 0) {
                ConnectScreen.startConnecting(new TitleScreen(), client, ServerAddress.parseString(SERVER),
                        new ServerData("petest", SERVER, ServerData.Type.OTHER), false, null);
            }
        });

        PayloadTypeRegistry.clientboundPlay().register(Command.ID, Command.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(Command.ID, (payload, context) -> context.client().execute(() -> run(context.client(), payload.command())));
    }

    private static void run(Minecraft client, String command) {
        System.out.println("[PETEST-CLIENT] " + command);
        switch (command) {
            case "__stop" -> {
                stopping = true;
                client.stop();
            }
            case "__quit" -> client.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            default -> client.getConnection().sendCommand(command);
        }
    }

    private static void singleplayer(Minecraft client) {
        try {
            Thread.sleep(8000);
            double base = measure(client);
            client.execute(() -> client.getConnection().sendCommand("pe add 200"));
            Thread.sleep(1500);
            near("singleplayer add 200", measure(client), base + 200);
            client.execute(() -> client.getConnection().sendCommand("pe total 100"));
            Thread.sleep(3000);
            near("singleplayer total 100", measure(client), base + 100);
            client.execute(() -> client.getConnection().sendCommand("pe off"));
            Thread.sleep(1500);
            near("singleplayer off", measure(client), base);
        } catch (Exception e) {
            System.out.println("[PETEST-CLIENT] FAIL singleplayer :: " + e);
        }
        System.out.println("[PETEST-CLIENT] DONE");
        client.execute(client::stop);
    }

    /** Median round trip of /list in milliseconds. */
    private static double measure(Minecraft client) throws Exception {
        var samples = new ArrayList<Double>();
        for (int i = 0; i < 15; i++) {
            listReply = 0;
            long sent = System.nanoTime();
            client.execute(() -> client.getConnection().sendCommand("list"));
            while (listReply == 0) {
                if (System.nanoTime() - sent > 5_000_000_000L) {
                    throw new IllegalStateException("no reply to /list");
                }
                Thread.sleep(1);
            }
            samples.add((listReply - sent) / 1e6);
            Thread.sleep(60 + i * 7);
        }
        Collections.sort(samples);
        return samples.get(7);
    }

    /** Commands wait for a game tick on both sides, so this can't be as strict as the server suites. */
    private static void near(String name, double got, double wanted) {
        System.out.printf("[PETEST-CLIENT] %s %s :: wanted %.0f, got %.0f ms%n", Math.abs(got - wanted) <= 35 ? "PASS" : "FAIL", name, wanted, got);
    }
}

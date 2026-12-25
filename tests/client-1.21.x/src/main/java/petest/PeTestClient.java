package petest;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.text.TranslatableTextContent;
import net.minecraft.util.Identifier;

/** Runs commands sent by the test plugin, reconnects after leaving, and holds the singleplayer checks. */
public class PeTestClient implements ClientModInitializer {
    private static final int RECONNECT_TICKS = 120;
    private static final String SERVER = System.getProperty("petest.server", "");

    private static volatile boolean stopping = false;
    private static int reconnectIn = -1;
    private static volatile long listReply;

    record Command(String command) implements CustomPayload {
        static final Id<Command> ID = new Id<>(Identifier.of("petest", "cmd"));
        static final PacketCodec<RegistryByteBuf, Command> CODEC =
                PacketCodec.of((payload, buf) -> buf.writeString(payload.command()), buf -> new Command(buf.readString()));

        @Override
        public Id<? extends CustomPayload> getId() {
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
                ConnectScreen.connect(new TitleScreen(), client, ServerAddress.parse(SERVER),
                        new ServerInfo("petest", SERVER, ServerInfo.ServerType.OTHER), false, null);
            }
        });

        PayloadTypeRegistry.playS2C().register(Command.ID, Command.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(Command.ID, (payload, context) -> context.client().execute(() -> run(context.client(), payload.command())));
    }

    private static void run(MinecraftClient client, String command) {
        System.out.println("[PETEST-CLIENT] " + command);
        switch (command) {
            case "__stop" -> {
                stopping = true;
                client.scheduleStop();
            }
            case "__quit" -> pressDisconnect(client);
            default -> client.getNetworkHandler().sendChatCommand(command);
        }
    }

    /** The method behind this button changed between 1.21.x versions, but the button is always there. */
    private static void pressDisconnect(MinecraftClient client) {
        var menu = new GameMenuScreen(true);
        client.setScreen(menu);
        for (var element : menu.children()) {
            if (!(element instanceof ButtonWidget button)
                    || !(button.getMessage().getContent() instanceof TranslatableTextContent text)
                    || !text.getKey().equals("menu.disconnect")) {
                continue;
            }
            for (Field field : ButtonWidget.class.getDeclaredFields()) {
                if (field.getType() == ButtonWidget.PressAction.class) {
                    try {
                        field.setAccessible(true);
                        ((ButtonWidget.PressAction) field.get(button)).onPress(button);
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                    return;
                }
            }
        }
        System.out.println("[PETEST-CLIENT] FAIL no disconnect button");
    }

    private static void singleplayer(MinecraftClient client) {
        try {
            Thread.sleep(8000);
            double base = measure(client);
            client.execute(() -> client.getNetworkHandler().sendChatCommand("pe add 200"));
            Thread.sleep(1500);
            near("singleplayer add 200", measure(client), base + 200);
            client.execute(() -> client.getNetworkHandler().sendChatCommand("pe total 100"));
            Thread.sleep(3000);
            near("singleplayer total 100", measure(client), base + 100);
            client.execute(() -> client.getNetworkHandler().sendChatCommand("pe off"));
            Thread.sleep(1500);
            near("singleplayer off", measure(client), base);
        } catch (Exception e) {
            System.out.println("[PETEST-CLIENT] FAIL singleplayer :: " + e);
        }
        System.out.println("[PETEST-CLIENT] DONE");
        client.execute(client::scheduleStop);
    }

    /** Median round trip of /list in milliseconds. */
    private static double measure(MinecraftClient client) throws Exception {
        var samples = new ArrayList<Double>();
        for (int i = 0; i < 15; i++) {
            listReply = 0;
            long sent = System.nanoTime();
            client.execute(() -> client.getNetworkHandler().sendChatCommand("list"));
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

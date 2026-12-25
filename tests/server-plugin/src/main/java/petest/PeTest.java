package petest;

import static petest.Reflect.call;
import static petest.Reflect.field;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Talks to the mod and the test client. The checks are in {@link Scenarios}. */
public final class PeTest extends JavaPlugin implements Listener {
    static final String NAMESPACE = "ravenclawspingequalizer:";
    private static final String CLIENT_COMMAND = "petest:cmd";

    final String suite = System.getProperty("petest.suite", "full");
    final Network network = new Network(this);
    final List<String> hellos = new CopyOnWriteArrayList<>();
    final List<Update> updates = new CopyOnWriteArrayList<>();
    final List<String> chat = new CopyOnWriteArrayList<>();
    volatile String lastResponse = "";
    volatile Player player;
    volatile int joins;
    volatile int quits;
    volatile String quitReason = "";

    private final Map<Integer, CompletableFuture<Void>> queries = new ConcurrentHashMap<>();
    private int nextQuery = 1000;
    private int failures;
    private long lastTick;
    private int ticks;
    private int slowTicks;
    private long worstTick;

    record Update(boolean enabled, String mode, int target, int delay, int base, int total) {
        boolean isOff() {
            return mode.equals("off") && delay == 0;
        }
    }

    interface Writer {
        void write(DataOutputStream out) throws IOException;
    }

    interface Condition {
        boolean isMet() throws Exception;
    }

    @Override
    public void onEnable() {
        var messenger = getServer().getMessenger();
        // Without mod support, the server doesn't register the channels it could receive updates on
        for (String channel : suite.equals("no-support") ? List.of("state_response") : List.of("hello", "state_update", "state_response")) {
            messenger.registerIncomingPluginChannel(this, NAMESPACE + channel, (name, from, data) -> receive(channel, data));
        }
        for (String channel : List.of(NAMESPACE + "control", NAMESPACE + "state_query", CLIENT_COMMAND)) {
            messenger.registerOutgoingPluginChannel(this, channel);
        }
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::countTick, 1, 1);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        player = event.getPlayer();
        player.setGameMode(GameMode.CREATIVE);
        joins++;
        network.onJoin(player);
        log("join #" + joins);
        if (joins == 1) {
            Thread thread = new Thread(new Scenarios(this)::run, "petest");
            thread.setDaemon(true);
            thread.start();
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        quits++;
        quitReason = String.valueOf(event.getReason());
        log("quit " + quitReason);
    }

    @EventHandler
    @SuppressWarnings("deprecation")
    public void onChat(AsyncPlayerChatEvent event) {
        chat.add(event.getMessage());
        log("chat " + event.getMessage());
    }

    private void receive(String channel, byte[] data) {
        try (var in = new DataInputStream(new ByteArrayInputStream(data))) {
            switch (channel) {
                case "hello" -> {
                    String hello = readVarInt(in) + "|" + readString(in) + "|" + readVarInt(in);
                    hellos.add(hello);
                    log("hello " + hello);
                }
                case "state_update" -> {
                    var update = new Update(in.readBoolean(), readString(in), readVarInt(in), readVarInt(in), readVarInt(in), readVarInt(in));
                    updates.add(update);
                    log("update " + update);
                }
                case "state_response" -> {
                    int id = readVarInt(in);
                    lastResponse = in.readBoolean() + "|" + readString(in) + "|" + readVarInt(in) + "|" + readVarInt(in) + "|" + readVarInt(in);
                    var query = queries.remove(id);
                    if (query != null) {
                        query.complete(null);
                    }
                }
                default -> throw new IOException("unexpected channel");
            }
            if (in.available() != 0) {
                check("no trailing bytes in " + channel, false, in.available() + " left");
            }
        } catch (IOException e) {
            check("decoded " + channel, false, e.toString());
        }
    }

    void send(String channel, Writer writer) throws Exception {
        var bytes = new ByteArrayOutputStream();
        writer.write(new DataOutputStream(bytes));
        onServerThread(() -> {
            player.sendPluginMessage(this, channel, bytes.toByteArray());
            return null;
        });
    }

    /** Makes the client run a command. "__quit" presses disconnect and "__stop" closes the game. */
    void command(String command) throws Exception {
        byte[] bytes = command.getBytes(StandardCharsets.UTF_8);
        send(CLIENT_COMMAND, out -> {
            writeVarInt(out, bytes.length);
            out.write(bytes);
        });
    }

    void control(boolean enabled) throws Exception {
        send(NAMESPACE + "control", out -> out.writeBoolean(enabled));
    }

    void query() throws Exception {
        int id = nextQuery++;
        var reply = new CompletableFuture<Void>();
        queries.put(id, reply);
        send(NAMESPACE + "state_query", out -> writeVarInt(out, id));
        reply.get(10, TimeUnit.SECONDS);
    }

    Update last() {
        return updates.isEmpty() ? null : updates.get(updates.size() - 1);
    }

    <T> T onServerThread(Callable<T> task) throws Exception {
        return Bukkit.getScheduler().callSyncMethod(this, task).get(10, TimeUnit.SECONDS);
    }

    static boolean await(long millis, Condition condition) throws Exception {
        long end = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < end) {
            if (condition.isMet()) {
                return true;
            }
            Thread.sleep(20);
        }
        return condition.isMet();
    }

    /** Sends the player back to the configuration phase and into the world again, like a proxy does on a server switch. */
    void switchServer() throws Exception {
        Object handle = call(player, "getHandle");
        Object game = field(handle, "connection");
        Object connection = field(game, "connection");
        onServerThread(() -> call(game, "switchToConfig"));
        boolean configuring = await(10_000, () -> isConfiguring(call(connection, "getPacketListener")));
        Object listener = call(connection, "getPacketListener");
        check("client entered configuration", configuring, String.valueOf(listener));
        if (!configuring) {
            return;
        }
        Thread.sleep(1000);
        if (Bukkit.getMinecraftVersion().startsWith("1.21")) {
            onServerThread(() -> {
                replacePlayer(listener, handle);
                return null;
            });
        }
        onServerThread(() -> call(listener, "returnToWorld"));
    }

    static boolean isConfiguring(Object listener) {
        return listener != null && listener.getClass().getSimpleName().equals("ServerConfigurationPacketListenerImpl");
    }

    /** Paper 1.21.x crashes when a removed player object joins again, so give it a new one like a real join would. */
    private void replacePlayer(Object listener, Object old) throws ReflectiveOperationException {
        Class<?> type = old.getClass();
        while (!type.getSimpleName().equals("ServerPlayer")) {
            type = type.getSuperclass();
        }
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            if (constructor.getParameterCount() != 4) {
                continue;
            }
            Object[] arguments = new Object[4];
            for (int i = 0; i < arguments.length; i++) {
                arguments[i] = switch (constructor.getParameterTypes()[i].getSimpleName()) {
                    case "MinecraftServer" -> call(Bukkit.getServer(), "getServer");
                    case "ServerLevel" -> call(player.getWorld(), "getHandle");
                    case "GameProfile" -> call(old, "getGameProfile");
                    default -> call(old, "clientInformation");
                };
            }
            constructor.setAccessible(true);
            Object replacement = constructor.newInstance(arguments);
            for (Class<?> owner = listener.getClass(); owner != null; owner = owner.getSuperclass()) {
                for (Field field : owner.getDeclaredFields()) {
                    if (field.getType() == type) {
                        field.setAccessible(true);
                        field.set(listener, replacement);
                    }
                }
            }
            return;
        }
        throw new NoSuchMethodException("ServerPlayer constructor");
    }

    private synchronized void countTick() {
        long now = System.nanoTime();
        if (lastTick != 0) {
            long millis = (now - lastTick) / 1_000_000;
            ticks++;
            if (millis > 75) {
                slowTicks++;
                worstTick = Math.max(worstTick, millis);
            }
        }
        lastTick = now;
    }

    /** Shows whether the test server itself lagged since the last call, which makes the ping checks unreliable. */
    synchronized void logTicks(String during) {
        log("ticks " + during + ": " + ticks + ", over 75 ms: " + slowTicks + ", worst " + worstTick + " ms");
        ticks = 0;
        slowTicks = 0;
        worstTick = 0;
    }

    void log(String message) {
        System.out.println("[PETEST] " + message);
    }

    synchronized void check(String name, boolean passed, String detail) {
        if (!passed) {
            failures++;
        }
        log((passed ? "PASS " : "FAIL ") + name + " :: " + detail);
    }

    void finish() {
        log("DONE failures=" + failures);
        try {
            command("__stop");
            Thread.sleep(1500);
        } catch (Exception ignored) {
            // The client is already gone
        }
        Bukkit.getScheduler().runTask(this, Bukkit::shutdown);
    }

    private static int readVarInt(DataInputStream in) throws IOException {
        int value = 0;
        int shift = 0;
        byte next;
        do {
            next = in.readByte();
            value |= (next & 127) << shift;
            shift += 7;
        } while ((next & 128) != 0);
        return value;
    }

    private static void writeVarInt(DataOutputStream out, int value) throws IOException {
        while ((value & ~127) != 0) {
            out.writeByte((value & 127) | 128);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    private static String readString(DataInputStream in) throws IOException {
        byte[] bytes = new byte[readVarInt(in)];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}

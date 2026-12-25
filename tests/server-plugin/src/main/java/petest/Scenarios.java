package petest;

import static petest.PeTest.await;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.util.Vector;

/** The checks for each suite. Runs on its own thread once the client has joined. */
final class Scenarios {
    /** Allowed error in milliseconds for an exact delay and for one that depends on the measured ping. */
    private static final double EXACT = 2.5;
    private static final double MEASURED = 4;

    private final PeTest test;
    private final Network network;

    Scenarios(PeTest test) {
        this.test = test;
        this.network = test.network;
    }

    void run() {
        try {
            switch (test.suite) {
                case "full" -> full();
                case "switch" -> {
                    awaitMod();
                    switches(12);
                }
                case "no-support" -> noSupport();
                case "commands-only", "hidden-chat" -> chatRestricted();
                case "paper-bug" -> paperBug();
                default -> throw new IllegalArgumentException("unknown suite " + test.suite);
            }
        } catch (Throwable e) {
            var trace = new StringWriter();
            e.printStackTrace(new PrintWriter(trace));
            test.check("scenario finished", false, trace.toString().replaceAll("\\s+", " "));
        } finally {
            test.finish();
        }
    }

    private void full() throws Exception {
        awaitMod();
        Thread.sleep(5000);
        test.check("hello sent once on join", test.hellos.size() == 1 && test.hellos.get(0).matches("2\\|[^|]+\\|400"), test.hellos.toString());
        test.check("off after joining", test.last().enabled() && test.last().isOff(), String.valueOf(test.last()));
        test.query();
        test.check("state_query answered", test.lastResponse.startsWith("true|off|0|"), test.lastResponse);

        double base = network.measure().median();
        addMode(base);
        totalMode(base);
        serverControl(base);
        if (!switches(3)) {
            return;
        }
        near("no delay after switches", base, EXACT);
        leaving(base);
    }

    private void addMode(double base) throws Exception {
        test.command("pe add 100");
        test.check("add reported", await(1500, () -> test.last().mode().equals("add") && test.last().target() == 100 && test.last().delay() == 100), String.valueOf(test.last()));
        test.check("add announced in public chat", announced("Added 100ms", 1500), test.chat.toString());
        Thread.sleep(500);
        near("add 100", base + 100, EXACT);
        for (int amount : new int[] {101, 7}) {
            test.command("pe add " + amount);
            Thread.sleep(1000);
            near("add " + amount, base + amount, EXACT);
        }
        test.command("pe add 500");
        test.check("add capped and announced as 400", announced("Added 400ms", 2000) && await(1500, () -> test.last().delay() == 400), test.chat.toString());
        test.command("pe add 200");
        Thread.sleep(2500);
        test.check("real ping reported in add mode", test.last().base() >= 0 && test.last().total() == test.last().base() + 200, String.valueOf(test.last()));
    }

    private void totalMode(double base) throws Exception {
        test.command("pe total 150");
        Thread.sleep(2000);
        near("total 150 two seconds after add 200", 150, MEASURED);
        test.check("total reported", test.last().mode().equals("total") && test.last().target() == 150 && Math.abs(test.last().total() - 150) <= 2, String.valueOf(test.last()));
        test.logTicks("before the ping changes");
        for (int lag : new int[] {40, 90, 25}) {
            network.lag = lag;
            Thread.sleep(3500);
            near("total 150 with " + lag + " ms real ping", 150, MEASURED);
            test.logTicks("with " + lag + " ms real ping");
            test.check("real ping reported at " + lag + " ms", await(1500, () -> Math.abs(test.last().base() - lag) <= MEASURED), String.valueOf(test.last()));
        }

        network.lag = 50;
        network.jitter = 16;
        Thread.sleep(4000);
        steadyDelay();
        near("total 150 with jitter and spikes", 150, repliesOnTicks() ? 10 : 5);
        network.lag = 25;
        network.jitter = 0;
        Thread.sleep(3500);
        near("total 150 after the jitter", 150, MEASURED);

        test.command("pe off");
        Thread.sleep(1500);
        near("off with 25 ms real ping", base + 25, EXACT);
        test.command("pe total 120");
        Thread.sleep(1500);
        near("total 120 from off", 120, MEASURED);
        test.command("pe add 50");
        Thread.sleep(1000);
        near("add 50 with 25 ms real ping", base + 75, EXACT);
        test.command("pe off");
        network.lag = 0;
        Thread.sleep(1000);
    }

    private void steadyDelay() throws Exception {
        test.logTicks("before the jitter");
        var delays = new ArrayList<Integer>();
        for (int i = 0; i < 60; i++) {
            test.query();
            delays.add(Integer.parseInt(test.lastResponse.split("[|]")[2]));
            Thread.sleep(150);
        }
        Collections.sort(delays);
        test.logTicks("during the jitter");
        int range = delays.get(59) - delays.get(0);
        int allowed = repliesOnTicks() ? 10 : 6;
        test.check("delay steady with jitter and spikes", range <= allowed,
                "delay " + delays.get(0) + "-" + delays.get(59) + " ms, middle 80%: " + delays.get(6) + "-" + delays.get(53) + ", allowed range " + allowed);
    }

    /** Older Paper versions only answer pings on a tick, so the real ping can't be measured as well when it jumps around. */
    private static boolean repliesOnTicks() {
        return List.of("1.21", "1.21.1", "1.21.2", "1.21.3").contains(Bukkit.getMinecraftVersion());
    }

    private void serverControl(double base) throws Exception {
        test.command("pe add 100");
        Thread.sleep(1000);
        int before = test.updates.size();
        test.control(false);
        test.check("control(false) turns it off", await(2000, () -> test.updates.size() > before && !test.last().enabled() && test.last().isOff()), String.valueOf(test.last()));
        test.command("pe add 100");
        Thread.sleep(1500);
        test.check("commands blocked by the server", test.last().isOff() && !test.last().enabled(), String.valueOf(test.last()));
        near("no delay while blocked", base, EXACT);
        test.control(true);
        test.check("control(true) unblocks it", await(2000, () -> test.last().enabled()), String.valueOf(test.last()));
        int updates = test.updates.size();
        test.control(true);
        test.check("repeated control answered", await(2000, () -> test.updates.size() > updates), "updates " + updates + " to " + test.updates.size());
        test.chat.clear();
        test.command("pe add 100");
        test.check("same delay announced again after control", announced("Added 100ms", 2000), test.chat.toString());
    }

    private void leaving(double base) throws Exception {
        test.chat.clear();
        rejoin("switch while off", test::switchServer);
        Thread.sleep(3000);
        test.check("silent when it was off", test.chat.isEmpty(), test.chat.toString());

        test.command("pe add 100");
        Thread.sleep(1500);
        test.chat.clear();
        rejoin("transfer", () -> test.onServerThread(() -> {
            test.player.transfer("127.0.0.1", Bukkit.getPort());
            return null;
        }));
        boolean off = await(5500, () -> test.last().isOff());
        Thread.sleep(3000);
        test.check("transfer resets, nothing in public chat", off && test.chat.isEmpty(), test.chat + " " + test.last());

        leave("kick", () -> test.onServerThread(() -> {
            test.player.kickPlayer("test kick");
            return null;
        }));
        leave("manual quit", () -> test.command("__quit"));
        near("no delay after rejoining", base, EXACT);
        test.check("hello on every join", test.hellos.size() == test.joins, test.hellos.size() + " hellos, " + test.joins + " joins");
        test.command("pe add 100");
        Thread.sleep(1500);
        near("add 100 after rejoining", base + 100, EXACT);
        test.command("pe off");
        test.check("off command", await(1500, () -> test.last().isOff()), String.valueOf(test.last()));
    }

    private void leave(String how, Action action) throws Exception {
        test.command("pe total 150");
        Thread.sleep(1500);
        test.chat.clear();
        rejoin(how, action);
        Thread.sleep(3000);
        test.check("off after " + how, test.last().isOff() && test.chat.isEmpty(), test.chat + " " + test.last());
    }

    /** Switches with the highest delay while mobs move around, so many packets are waiting when the phase changes. */
    private boolean switches(int count) throws Exception {
        for (int i = 1; i <= count; i++) {
            test.onServerThread(() -> {
                for (int k = 0; k < 25; k++) {
                    test.player.getWorld().spawnEntity(test.player.getLocation().add(k % 5 - 2, 1, k / 5 + 2), EntityType.CHICKEN);
                }
                return null;
            });
            var movement = Bukkit.getScheduler().runTaskTimer(test, () -> {
                for (var chicken : test.player.getWorld().getEntitiesByClass(Chicken.class)) {
                    chicken.setVelocity(new Vector(Math.random() - 0.5, 0.3, Math.random() - 0.5));
                }
            }, 1, 1);
            try {
                test.command("pe add 400");
                Thread.sleep(3000);
                test.chat.clear();
                int expected = i + 1;
                test.switchServer();
                boolean joined = await(15_000, () -> test.joins == expected);
                test.check("switch " + i + " with 400 ms delay", joined, "joins " + test.joins + ", quit reason " + test.quitReason);
                if (!joined) {
                    return false;
                }
                boolean off = await(5500, () -> test.last().isOff() && test.hellos.size() == expected);
                Thread.sleep(5000);
                test.check("switch " + i + " resets, nothing in public chat", off && test.chat.isEmpty(), test.chat + " " + test.last());
            } finally {
                movement.cancel();
                test.onServerThread(() -> {
                    Bukkit.getWorlds().get(0).getEntitiesByClass(Chicken.class).forEach(Entity::remove);
                    return null;
                });
            }
        }
        Thread.sleep(4000);
        test.check("still connected after the last switch", test.player.isOnline() && test.joins == count + 1 && test.quits == count, "joins " + test.joins + ", quits " + test.quits);
        return true;
    }

    /** The server never registers the mod's channels. */
    private void noSupport() throws Exception {
        Thread.sleep(6000);
        test.check("hello sent, updates not", network.modPackets.equals(List.of("hello")), network.modPackets.toString());
        double base = network.measure().median();
        test.command("pe add 100");
        Thread.sleep(1500);
        near("add 100", base + 100, EXACT);
        test.check("still no updates", !network.modPackets.contains("state_update"), network.modPackets.toString());
        test.query();
        test.check("state_query answered", test.lastResponse.startsWith("true|add|100|"), test.lastResponse);
        test.check("updates start once the server used a packet", await(2000, () -> network.modPackets.contains("state_update")), network.modPackets.toString());
        test.control(false);
        Thread.sleep(1000);
        test.query();
        test.check("control works", test.lastResponse.startsWith("false|off|0|"), test.lastResponse);
    }

    /** Changes couldn't be announced, so they must be refused. */
    private void chatRestricted() throws Exception {
        awaitMod();
        Thread.sleep(3000);
        for (String command : List.of("pe add 100", "pe total 150")) {
            test.command(command);
            Thread.sleep(2000);
            test.check("/" + command + " refused", test.last().isOff() && test.chat.isEmpty(), test.last() + ", public chat " + test.chat);
        }
    }

    /** Shows that Paper kicks players with a high ping on a switch while the mod adds nothing. Run it through the lag proxy. */
    private void paperBug() throws Exception {
        Thread.sleep(6000);
        for (int i = 1; i <= 8; i++) {
            Thread.sleep(2500 + i * 130);
            int expected = test.joins + 1;
            test.switchServer();
            boolean joined = await(8000, () -> test.joins == expected);
            Thread.sleep(2500);
            boolean passed = joined && test.player.isOnline() && test.last().isOff();
            test.check("switch " + i + " with the mod off and 400 ms real ping", passed, "joins " + test.joins + ", quit reason " + test.quitReason);
            if (!passed) {
                return;
            }
        }
    }

    interface Action {
        void run() throws Exception;
    }

    private void awaitMod() throws Exception {
        await(8000, () -> !test.hellos.isEmpty() && !test.updates.isEmpty());
    }

    private void rejoin(String how, Action action) throws Exception {
        int joins = test.joins + 1;
        int hellos = test.hellos.size() + 1;
        action.run();
        boolean joined = await(40_000, () -> test.joins == joins && test.hellos.size() == hellos);
        test.check("rejoined after " + how, joined, "joins " + test.joins + ", quit reason " + test.quitReason);
        if (!joined) {
            throw new IllegalStateException("no rejoin after " + how);
        }
    }

    private boolean announced(String text, long millis) throws Exception {
        return await(millis, () -> test.chat.stream().anyMatch(message -> message.contains(text)));
    }

    private void near(String name, double wanted, double tolerance) throws Exception {
        var rtt = network.measure();
        test.check(name, Math.abs(rtt.median() - wanted) <= tolerance, String.format("wanted %.1f, got ", wanted) + rtt);
    }
}

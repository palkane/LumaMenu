package dev.lumamenu;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static dev.lumamenu.LumaMenuApi.Reason;

/**
 * {@code /lumamenu bench}: opens every page for the player who ran it, one page (or a burst of pages in the same tick)
 * every few ticks for a number of rounds, as on a real client. Records the main-thread time of each open, the server tick times meanwhile and the
 * bytes sent to that player; closing the menu (Esc, ×), damage or leaving stops it. The report goes to chat and to
 * {@code bench/} in the data folder.
 */
final class MenuBench implements Listener {
    static final int DEFAULT_INTERVAL = 2, DEFAULT_ROUNDS = 3, DEFAULT_BURST = 1, MAX_BURST = 20;

    private final Plugin plugin;
    private final MenuEngine engine;
    private final Path folder;
    /** Layout files left out ({@code bench-exclude}), read at each start so a reload applies. */
    private final java.util.function.Supplier<Set<String>> excluded;
    private final Map<UUID, Run> runs = new HashMap<>();
    /** Written on Netty threads: bytes and packets sent to players being benchmarked. */
    private final Map<UUID, Traffic> traffic = new ConcurrentHashMap<>();
    private PacketListenerAbstract listener;

    private static final class Traffic {
        final AtomicLong packets = new AtomicLong(), bytes = new AtomicLong(), largest = new AtomicLong();
    }
    private final class Run {
        final Player player;
        final List<String> order = new ArrayList<>();
        final int interval, rounds, burst;
        /** Main-thread time of each burst: every open made in the same tick added up. */
        final List<Long> bursts = new ArrayList<>();
        final Map<String, List<Long>> opens = new LinkedHashMap<>();
        final Map<String, String> errors = new LinkedHashMap<>();
        final List<Double> ticks = new ArrayList<>();
        final double baseline;
        final boolean warmed;
        final long started = System.nanoTime();
        final Traffic sent = new Traffic();
        int next;
        String skipped = "";
        boolean opening, finished;
        BukkitTask task;
        Run(Player player, List<String> pages, int interval, int rounds, int burst) {
            this.player = player;
            this.interval = interval;
            this.rounds = rounds;
            this.burst = burst;
            for (int round = 0; round < rounds; round++) order.addAll(pages);
            pages.forEach(page -> opens.put(page, new ArrayList<>()));
            long[] recent = Bukkit.getServer().getTickTimes();
            baseline = recent.length == 0 ? 0 : Arrays.stream(recent).average().orElse(0) / 1e6;
            warmed = engine.warmed(player.getUniqueId());
        }
    }

    MenuBench(Plugin plugin, MenuEngine engine, Path folder, java.util.function.Supplier<Set<String>> excluded) {
        this.plugin = plugin;
        this.engine = engine;
        this.folder = folder;
        this.excluded = excluded;
    }

    void register() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        listener = new PacketListenerAbstract(PacketListenerPriority.MONITOR) {
            @Override public void onPacketSend(PacketSendEvent event) {
                if (traffic.isEmpty() || event.isCancelled() || !(event.getPlayer() instanceof Player player)) return;
                Traffic counter = traffic.get(player.getUniqueId());
                if (counter == null) return;
                long size = ByteBufHelper.readableBytes(event.getByteBuf());
                counter.packets.incrementAndGet();
                counter.bytes.addAndGet(size);
                counter.largest.accumulateAndGet(size, Math::max);
            }
        };
        PacketEvents.getAPI().getEventManager().registerListener(listener);
    }

    void unregister() {
        for (Run run : List.copyOf(runs.values())) stop(run, Messages.tr("menu-bench.033"));
        if (listener != null) PacketEvents.getAPI().getEventManager().unregisterListener(listener);
    }

    boolean running(Player player) { return runs.containsKey(player.getUniqueId()); }

    /**
     * {@code burst} pages are opened one after another in the same tick, each taking the previous one over, so the
     * server does the work of that many players opening a menu at once (all of it is sent to this one client).
     */
    void start(Player player, int interval, int rounds, int burst) {
        if (interval < 1 || interval > 20) throw new IllegalArgumentException(Messages.tr("menu-bench.032"));
        if (rounds < 1 || rounds > 20) throw new IllegalArgumentException(Messages.tr("menu-bench.031"));
        if (burst < 1 || burst > MAX_BURST) throw new IllegalArgumentException(Messages.tr("menu-bench.030", MAX_BURST));
        if (runs.containsKey(player.getUniqueId())) throw new IllegalStateException(Messages.tr("menu-bench.029"));
        if (!engine.calibrated(player)) throw new IllegalStateException(Messages.tr("menu-bench.028"));
        Set<String> skip = excluded.get();
        var compiled = engine.compiledPages();
        List<String> pages = new ArrayList<>(), skipped = new ArrayList<>();
        for (String id : engine.pages()) (skip.contains(compiled.get(id).file()) ? skipped : pages).add(id);
        if (pages.isEmpty()) throw new IllegalStateException(Messages.tr("menu-bench.027"));
        Run run = new Run(player, pages, interval, rounds, burst);
        run.skipped = skip.isEmpty() ? "" : Messages.tr("menu-bench.026", String.join("/", skip), skipped.size());
        runs.put(player.getUniqueId(), run);
        traffic.put(player.getUniqueId(), run.sent);
        player.sendMessage(Messages.tr("menu-bench.025", pages.size(), rounds, run.skipped, interval, (burst == 1 ? Messages.tr("menu-bench.038") : Messages.tr("menu-bench.037", burst, burst)), Math.round(Math.ceil(pages.size() * rounds / (double) burst) * interval / 20.0), (run.warmed ? "" : Messages.tr("menu-bench.036"))));
        run.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> step(run), 1, interval);
    }

    /** Stops someone's run (console or another admin); false when none is running. */
    boolean stop(Player player, String reason) {
        Run run = runs.get(player.getUniqueId());
        if (run == null) return false;
        stop(run, reason);
        return true;
    }

    private void step(Run run) {
        if (run.finished) return;
        if (!run.player.isOnline()) { stop(run, Messages.tr("menu-bench.019")); return; }
        if (run.next >= run.order.size()) { finish(run, null); return; }
        long total = 0;
        for (int i = 0; i < run.burst && run.next < run.order.size() && !run.finished; i++) {
            String page = run.order.get(run.next++);
            run.opening = true;
            long start = System.nanoTime();
            try {
                engine.open(plugin, run.player, page, Map.of(), action -> {}, closed -> closed(run, closed));
                run.opens.get(page).add(System.nanoTime() - start);
            } catch (RuntimeException error) {
                run.errors.putIfAbsent(page, error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
            } finally {
                run.opening = false;
                total += System.nanoTime() - start;
            }
        }
        run.bursts.add(total);
    }

    /** The next page takes the menu over (REPLACED); any other close while running means the tester stopped it. */
    private void closed(Run run, LumaMenuApi.Closed closed) {
        if (run.finished || run.opening || closed.reason() == Reason.REPLACED) return;
        String why = switch (closed.reason()) {
            case CLOSED -> Messages.tr("menu-bench.024");
            case DAMAGED -> Messages.tr("menu-bench.023");
            case PLAYER_QUIT -> Messages.tr("menu-bench.019");
            case WORLD_CHANGED -> Messages.tr("menu-bench.022");
            case RELOAD -> Messages.tr("menu-bench.021");
            default -> Messages.tr("menu-bench.020", closed.reason());
        };
        Bukkit.getScheduler().runTask(plugin, () -> { if (!run.finished) stop(run, why); });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void tick(ServerTickEndEvent event) {
        if (runs.isEmpty()) return;
        for (Run run : runs.values()) if (!run.finished) run.ticks.add(event.getTickDuration());
    }

    @EventHandler public void quit(PlayerQuitEvent event) { stop(event.getPlayer(), Messages.tr("menu-bench.019")); }

    private void stop(Run run, String reason) { finish(run, reason); }

    private void finish(Run run, String stopped) {
        if (run.finished) return;
        run.finished = true;
        if (run.task != null) run.task.cancel();
        runs.remove(run.player.getUniqueId());
        traffic.remove(run.player.getUniqueId());
        if (run.player.isOnline() && engine.page(run.player) != null) engine.close(run.player, Reason.CLOSED, true);
        List<String> lines = report(run, stopped);
        String file = "";
        try { file = save(run, lines); }
        catch (IOException error) { plugin.getLogger().warning(Messages.tr("menu-bench.018", error.getMessage())); }
        if (run.player.isOnline()) {
            for (String line : lines.subList(0, Math.min(lines.size(), 12))) run.player.sendMessage(line);
            if (!file.isEmpty()) run.player.sendMessage(Messages.tr("menu-bench.017", file));
        }
        plugin.getLogger().info("LumaMenu bench by " + run.player.getName() + (stopped == null ? " finished" : " stopped: " + stopped)
            + (file.isEmpty() ? "" : ", report bench/" + file));
    }

    private List<String> report(Run run, String stopped) {
        List<String> lines = new ArrayList<>();
        List<Long> all = new ArrayList<>();
        run.opens.values().forEach(all::addAll);
        double seconds = (System.nanoTime() - run.started) / 1e9;
        lines.add(Messages.tr("menu-bench.016", (stopped == null ? Messages.tr("menu-bench.035") : Messages.tr("menu-bench.034", stopped))));
        lines.add(String.format(Locale.ROOT, Messages.tr("menu-bench.015"),
            all.size(), run.order.size(), run.opens.size(), run.rounds, run.skipped, run.interval,
            run.burst == 1 ? Messages.tr("menu-bench.014") : Messages.tr("menu-bench.013", run.burst), seconds, run.errors.size()));
        lines.add(Messages.tr("menu-bench.012", stats(all.stream().map(n -> n / 1e6).toList())));
        if (run.burst > 1) lines.add(Messages.tr("menu-bench.011", run.burst, stats(run.bursts.stream().map(n -> n / 1e6).toList())));
        lines.add(String.format(Locale.ROOT, Messages.tr("menu-bench.010"),
            stats(run.ticks), run.ticks.stream().filter(t -> t > 50).count(), run.baseline));
        long packets = run.sent.packets.get(), bytes = run.sent.bytes.get();
        lines.add(String.format(Locale.ROOT, Messages.tr("menu-bench.009"),
            packets, bytes / 1048576.0, seconds > 0 ? bytes / 1024.0 / seconds : 0, run.sent.largest.get() / 1024.0));
        lines.add(Messages.tr("menu-bench.008"));
        run.opens.entrySet().stream().filter(e -> !e.getValue().isEmpty())
            .sorted(Comparator.comparingDouble((Map.Entry<String, List<Long>> e) -> -average(e.getValue())))
            .limit(5).forEach(e -> lines.add(String.format(Locale.ROOT, Messages.tr("menu-bench.007"),
                e.getKey(), average(e.getValue()), e.getValue().stream().mapToLong(Long::longValue).max().orElse(0) / 1e6)));
        if (!run.errors.isEmpty()) {
            lines.add(Messages.tr("menu-bench.006"));
            run.errors.forEach((page, error) -> lines.add(Messages.tr("menu-bench.005", page, error)));
        }
        lines.add(String.format(Locale.ROOT, Messages.tr("menu-bench.004"), run.warmed ? Messages.tr("menu-bench.003") : Messages.tr("menu-bench.002")));
        lines.add("");
        lines.add(String.format(Locale.ROOT, "%-40s %5s %8s %8s %8s", "page", "n", "avg ms", "first ms", "max ms"));
        run.opens.forEach((page, times) -> {
            if (times.isEmpty()) return;
            lines.add(String.format(Locale.ROOT, "%-40s %5d %8.2f %8.2f %8.2f", page, times.size(), average(times),
                times.getFirst() / 1e6, times.stream().mapToLong(Long::longValue).max().orElse(0) / 1e6));
        });
        return lines;
    }

    private String save(Run run, List<String> lines) throws IOException {
        Path dir = folder.resolve("bench");
        Files.createDirectories(dir);
        String name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-" + run.player.getName() + ".txt";
        List<String> header = List.of("server=" + Bukkit.getServer().getName() + " " + Bukkit.getVersion(),
            "plugin=" + plugin.getPluginMeta().getVersion() + " player=" + run.player.getName() + " online=" + Bukkit.getOnlinePlayers().size(),
            "");
        List<String> text = new ArrayList<>(header);
        text.addAll(lines);
        Files.write(dir.resolve(name), text);
        return name;
    }

    private static double average(List<Long> nanos) {
        return nanos.stream().mapToLong(Long::longValue).average().orElse(0) / 1e6;
    }
    private static String stats(List<Double> values) {
        if (values.isEmpty()) return "-";
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return String.format(Locale.ROOT, Messages.tr("menu-bench.001"),
            sorted.stream().mapToDouble(Double::doubleValue).average().orElse(0), sorted.get(sorted.size() / 2),
            sorted.get(Math.min(sorted.size() - 1, (int) (sorted.size() * .95))), sorted.getLast());
    }
}

package dev.lumamenu;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Displays and hit outlines per calibration mapping, in memory only. An entry depends on nothing but the mapping, the
 * page, the render mode and look-down, so every online player with the same mapping (all client-mod players, players
 * sharing a preset) uses one set. A player only warms what they can be shown: their own render mode and the pages of
 * their theme ({@link #warm}); the builder is one low-priority background thread that rests as long as it worked, so
 * it never takes more than half a core, and a page needed before it got there is built on the spot (a fraction of a millisecond, about one for the largest pages).
 * Entries nobody wants any more go when a player's selection changes or they leave; all of them on reload (new pages)
 * or shutdown. Nothing here is written to disk.
 */
final class PlayerProfiles {
    record Entry(List<DisplayRenderer.Prepared> prepared, HitGeometry.Surface hit) {}
    record Key(String page, RenderMode mode, boolean down) {}

    /** One mapping's entries and the players using it. */
    private static final class Shared {
        final Map<Key, Entry> entries = new ConcurrentHashMap<>();
        final Set<UUID> users = new HashSet<>();
    }
    /** One player's mapping and the entries they can be shown. */
    private static final class Viewer {
        final Calibration.Mapping mapping;
        final String mappingKey;
        Set<Key> wanted = Set.of();
        volatile Future<?> warming;
        Viewer(Calibration.Mapping mapping) { this.mapping = mapping; this.mappingKey = mapping.key(); }
    }

    private final Map<String, Shared> shared = new ConcurrentHashMap<>();
    private final Map<UUID, Viewer> viewers = new ConcurrentHashMap<>();
    private final ExecutorService builder = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "LumaMenu-profile-builder");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    /** The builder rests once it has worked this long, then for as long as it worked; 0 never rests (checks). */
    private final long restMillis;
    private final Consumer<String> warning;
    private volatile Map<String, Layouts.Page> pages;
    private volatile int step;

    PlayerProfiles(Map<String, Layouts.Page> pages, int step, long restMillis, Consumer<String> warning) {
        this.pages = Objects.requireNonNull(pages);
        this.step = step;
        this.restMillis = restMillis;
        this.warning = Objects.requireNonNull(warning);
    }

    /** Look-down applies to compatible pages that ask for it; elsewhere the request falls back to the plain variant. */
    static Key key(Layouts.Page page, RenderMode mode, boolean down) {
        return new Key(page.id(), mode, down && mode == RenderMode.COMPATIBLE && page.lookDown());
    }

    /** New compiled pages (reload): every entry is stale and dropped; the online players are warmed again. */
    synchronized void pages(Map<String, Layouts.Page> next, int nextStep) {
        pages = Objects.requireNonNull(next);
        step = nextStep;
        viewers.values().forEach(PlayerProfiles::cancel);
        viewers.clear();
        shared.clear();
    }

    /** The cached entry, built now when the background builder has not reached it yet. */
    Entry get(UUID player, Calibration.Mapping mapping, Layouts.Page page, RenderMode mode, boolean down) {
        Shared entries = attach(player, mapping);
        Key key = key(page, mode, down);
        Entry entry = entries.entries.get(key);
        if (entry != null) return entry;
        entry = build(page, mapping, key);
        Entry raced = entries.entries.putIfAbsent(key, entry);
        return raced == null ? entry : raced;
    }

    /**
     * {@code wanted}: what the player can be shown now (see {@link #key}). Entries no player of the mapping wants any
     * more are dropped; the missing ones are built in the background. Unchanged selections are not warmed again.
     */
    synchronized void warm(UUID player, Calibration.Mapping mapping, Collection<Key> wanted) {
        Shared entries = attach(player, mapping);
        Viewer viewer = viewers.get(player);
        Set<Key> next = Set.copyOf(wanted);
        if (viewer.warming != null && next.equals(viewer.wanted)) return;
        cancel(viewer);
        viewer.wanted = next;
        prune(entries);
        Map<String, Layouts.Page> snapshot = pages;
        List<Key> order = new ArrayList<>(next);
        Map<String, Integer> rank = new HashMap<>();
        for (String id : snapshot.keySet()) rank.put(id, rank.size());
        order.sort(Comparator.comparingInt((Key key) -> rank.getOrDefault(key.page(), Integer.MAX_VALUE))
            .thenComparing(key -> key.mode().ordinal()).thenComparing(Key::down));
        try {
            viewer.warming = builder.submit(() -> {
                long worked = 0;
                for (Key key : order) {
                    if (viewers.get(player) != viewer || Thread.currentThread().isInterrupted()) return;
                    Layouts.Page page = snapshot.get(key.page());
                    if (page == null || entries.entries.containsKey(key)) continue;
                    long start = System.nanoTime();
                    try { entries.entries.putIfAbsent(key, build(page, viewer.mapping, key)); }
                    catch (RuntimeException error) {
                        warning.accept(Messages.tr("player-profiles.001", page.id(), error.getMessage()));
                    }
                    worked += System.nanoTime() - start;
                    if (restMillis > 0 && worked >= restMillis * 1_000_000) {
                        try { Thread.sleep(worked / 1_000_000, (int) (worked % 1_000_000)); }
                        catch (InterruptedException interrupted) { return; }
                        worked = 0;
                    }
                }
            });
        } catch (RejectedExecutionException closed) { /* shutting down */ }
    }

    synchronized void forget(UUID player) {
        Viewer viewer = viewers.remove(player);
        if (viewer == null) return;
        cancel(viewer);
        leave(player, viewer);
    }

    /** Players currently holding a profile. */
    int count() { return viewers.size(); }
    /** Distinct mappings with entries in memory. */
    int mappings() { return shared.size(); }
    /** Entries in memory over every mapping. */
    int entries() { return shared.values().stream().mapToInt(s -> s.entries.size()).sum(); }

    /** Whether the background builder has finished this player's current selection (checks). */
    boolean warmed(UUID player) {
        Viewer viewer = viewers.get(player);
        return viewer != null && viewer.warming != null && viewer.warming.isDone();
    }

    synchronized void close() {
        builder.shutdownNow();
        viewers.clear();
        shared.clear();
    }

    /** The player's entries under {@code mapping}; a new mapping leaves the old one (and its selection) behind. */
    private synchronized Shared attach(UUID player, Calibration.Mapping mapping) {
        String key = mapping.key();
        Viewer viewer = viewers.get(player);
        if (viewer != null && viewer.mappingKey.equals(key)) return shared.get(key);
        if (viewer != null) {
            cancel(viewer);
            leave(player, viewer);
        }
        viewers.put(player, new Viewer(mapping));
        Shared entries = shared.computeIfAbsent(key, k -> new Shared());
        entries.users.add(player);
        return entries;
    }

    private void leave(UUID player, Viewer viewer) {
        Shared entries = shared.get(viewer.mappingKey);
        if (entries == null) return;
        entries.users.remove(player);
        if (entries.users.isEmpty()) shared.remove(viewer.mappingKey);
        else prune(entries);
    }

    /** Keeps only what some player of this mapping can be shown. */
    private void prune(Shared entries) {
        Set<Key> kept = new HashSet<>();
        for (UUID user : entries.users) {
            Viewer viewer = viewers.get(user);
            if (viewer != null) kept.addAll(viewer.wanted);
        }
        entries.entries.keySet().retainAll(kept);
    }

    private static void cancel(Viewer viewer) {
        Future<?> warming = viewer.warming;
        if (warming != null) warming.cancel(true);
    }

    private Entry build(Layouts.Page page, Calibration.Mapping mapping, Key key) {
        var prepared = MenuCache.prepare(page, mapping, key.mode());
        return new Entry(prepared, HitGeometry.compile(page, mapping, prepared, step, key.mode()));
    }
}

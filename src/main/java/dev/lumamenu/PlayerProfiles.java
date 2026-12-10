package dev.lumamenu;

import java.util.*;

/**
 * Displays and hit outlines per calibration mapping, in memory only. An entry depends on nothing but the mapping, the
 * page, the render mode and look-down, so every online player with the same mapping (all client-mod players, players
 * sharing a preset) uses one set. Entries are built when a page is first shown under the mapping (a fraction of a
 * millisecond, about one for the largest pages) and each mapping keeps only its {@code capacity} most recently shown
 * ones, so a player costs memory for the pages they actually open, not for every page of every layout. A mapping
 * goes when its last player leaves or moves to another mapping; everything goes on reload (new pages) or shutdown.
 * Nothing here is written to disk.
 */
final class PlayerProfiles {
    record Entry(List<DisplayRenderer.Prepared> prepared, HitGeometry.Surface hit) {}
    record Key(String page, RenderMode mode, boolean down) {}

    /** One mapping's recently shown entries and the players using it. */
    private final class Shared {
        final Map<Key, Entry> entries = new LinkedHashMap<>(16, .75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<Key, PlayerProfiles.Entry> eldest) {
                return size() > capacity;
            }
        };
        final Set<UUID> users = new HashSet<>();
    }

    private final Map<String, Shared> shared = new HashMap<>();
    /** Each player's mapping key. */
    private final Map<UUID, String> viewers = new HashMap<>();
    private final int capacity;
    private int step;

    PlayerProfiles(int step, int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity " + capacity);
        this.step = step;
        this.capacity = capacity;
    }

    /** Look-down applies to compatible pages that ask for it; elsewhere the request falls back to the plain variant. */
    static Key key(Layouts.Page page, RenderMode mode, boolean down) {
        return new Key(page.id(), mode, down && mode == RenderMode.COMPATIBLE && page.lookDown());
    }

    /** New compiled pages (reload): every entry is stale and dropped. */
    synchronized void reset(int nextStep) {
        step = nextStep;
        viewers.clear();
        shared.clear();
    }

    /** The entry, built now when the mapping has not shown this page recently. */
    synchronized Entry get(UUID player, Calibration.Mapping mapping, Layouts.Page page, RenderMode mode, boolean down) {
        Shared entries = attach(player, mapping);
        Key key = key(page, mode, down);
        Entry entry = entries.entries.get(key);
        if (entry == null) entries.entries.put(key, entry = build(page, mapping, key));
        return entry;
    }

    /** The player now draws with {@code mapping}; the entries of a mapping nobody uses any more are released. */
    synchronized void use(UUID player, Calibration.Mapping mapping) { attach(player, mapping); }

    synchronized void forget(UUID player) {
        String key = viewers.remove(player);
        if (key != null) leave(player, key);
    }

    /** Players currently holding a profile. */
    synchronized int count() { return viewers.size(); }
    /** Distinct mappings with entries in memory. */
    synchronized int mappings() { return shared.size(); }
    /** Entries in memory over every mapping. */
    synchronized int entries() { return shared.values().stream().mapToInt(s -> s.entries.size()).sum(); }
    /** Most entries one mapping keeps. */
    int capacity() { return capacity; }

    synchronized void close() {
        viewers.clear();
        shared.clear();
    }

    private Shared attach(UUID player, Calibration.Mapping mapping) {
        String key = mapping.key();
        String before = viewers.put(player, key);
        if (before != null && !before.equals(key)) leave(player, before);
        Shared entries = shared.computeIfAbsent(key, k -> new Shared());
        entries.users.add(player);
        return entries;
    }

    private void leave(UUID player, String key) {
        Shared entries = shared.get(key);
        if (entries == null) return;
        entries.users.remove(player);
        if (entries.users.isEmpty()) shared.remove(key);
    }

    private Entry build(Layouts.Page page, Calibration.Mapping mapping, Key key) {
        var prepared = MenuCache.prepare(page, mapping, key.mode());
        return new Entry(prepared, HitGeometry.compile(page, mapping, prepared, step, key.mode()));
    }
}

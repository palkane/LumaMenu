package dev.lumamenu;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/** Last external passenger list for each connection's own entity. Empty is known, not missing. */
final class ViewerPassengers<K> {
    private final ConcurrentHashMap<K, int[]> lists = new ConcurrentHashMap<>();

    int[] replace(K key, int[] outgoing, int[] menu) {
        lists.put(key, menu.length == 0 ? outgoing.clone() : without(outgoing, menu));
        if (menu.length == 0) return null;
        int[] merged = DisplayRenderer.compose(outgoing, menu);
        return Arrays.equals(outgoing, merged) ? null : merged;
    }

    void remove(K key, int[] ids) {
        lists.computeIfPresent(key, (ignored, riders) -> without(riders, ids));
    }

    private static int[] without(int[] riders, int[] ids) {
        if (riders.length == 0 || ids.length == 0) return riders;
        return Arrays.stream(riders).filter(id -> Arrays.stream(ids).noneMatch(i -> i == id)).toArray();
    }

    boolean hasRiders(K key) {
        int[] ids = lists.get(key);
        return ids != null && ids.length != 0;
    }

    int[] mount(K key, int[] fallback, int[] menu) {
        return DisplayRenderer.compose(lists.getOrDefault(key, fallback), menu);
    }

    void forget(K key) { lists.remove(key); }
}

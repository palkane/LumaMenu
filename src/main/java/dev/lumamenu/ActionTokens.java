package dev.lumamenu;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.api.BinaryTagHolder;
import net.kyori.adventure.text.event.ClickEvent;

import java.util.*;

/** A published page grants one action, for one UUID, once. */
final class ActionTokens {
    static final class Page {
        final UUID nonce;
        private final List<Runnable> actions = new ArrayList<>();
        Page() { this(UUID.randomUUID()); }
        private Page(UUID nonce) { this.nonce = nonce; }
        /** The same nonce with no actions bound yet: for presenting again a Dialog the client already shows. */
        Page renewed() { return new Page(nonce); }
        ClickEvent bind(Runnable action) {
            int index = actions.size();
            actions.add(action);
            return ClickEvent.custom(Key.key("lumamenu", "action/" + nonce + "/" + index),
                BinaryTagHolder.binaryTagHolder("{}"));
        }
    }
    private final Map<UUID, Page> pages = new HashMap<>();
    void publish(UUID player, Page page) { pages.put(player, page); }
    void remove(UUID player) { pages.remove(player); }
    /** The page still waiting for this player's click; null once one was taken or the page was withdrawn. */
    Page published(UUID player) { return pages.get(player); }
    Runnable take(UUID player, String identifier) {
        String[] parts = identifier.split("/", -1);
        Page page = pages.get(player);
        if (page == null || parts.length != 3 || !parts[0].equals("action")
            || !page.nonce.toString().equals(parts[1])) return null;
        int index;
        try { index = Integer.parseInt(parts[2]); }
        catch (NumberFormatException ignored) { return null; }
        if (index < 0 || index >= page.actions.size()) return null;
        pages.remove(player);
        return page.actions.get(index);
    }
}

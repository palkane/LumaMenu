package dev.lumamenu;

import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBossBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerClearTitles;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleSubtitle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleText;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleTimes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The HUD a menu sits under, hidden from one client with packets while a menu or calibration is open and given back
 * after it: boss bars, the sidebar (and the team-colour sidebars), title and subtitle, the action bar and new chat.
 * The client draws all of them behind any screen, the menu's Dialog included.
 * <ul>
 *   <li>Boss bars, sidebar display slots and the title are mirrored for every connection, so what showed before the
 *   menu comes back. While hidden their packets only update the mirror; closing sends the mirror (a title for its
 *   remaining time only).</li>
 *   <li>The action bar is cleared; the latest one sent meanwhile comes back while still fresh, with the HUD crosshair
 *   (see {@link ClientHud}) when {@code replace-crosshair} is on.</li>
 *   <li>Chat lines already on screen cannot be taken back: no packet clears the client's chat. New chat packets are
 *   held as encoded and sent in order on closing, so player chat keeps its global index (the client disconnects on a
 *   gap or reordering). LumaMenu's own messages ({@link #say}) go out at once.</li>
 * </ul>
 * A connection's mirror is only touched on its event loop (the packet listener and {@link Wire#run}), which keeps
 * hiding and restoring in order with the packets around them.
 */
final class HudMask {
    interface Wire {
        /** Sends past every packet listener; called on the user's event loop. */
        void send(Object user, PacketWrapper<?> packet);
        /** Sends an encoded packet (id and payload) past every packet listener and takes the buffer. */
        void sendRaw(Object user, Object buffer);
        void release(Object buffer);
        /** Runs on the user's event loop, at once when already there. */
        void run(Object user, Runnable task);
        /** Runs on the server thread after {@code ticks}. */
        void later(Runnable task, long ticks);
        long nanoTime();
    }

    static final int FADE_IN = 10, STAY = 70, FADE_OUT = 20;
    /** Display slots the client draws on the right: the sidebar and the sixteen team-colour sidebars. */
    static boolean sidebar(int slot) { return slot == 1 || slot >= 3 && slot <= 18; }
    /**
     * Held chat packets beyond this are let through after the held ones: the server disconnects a player with 4096
     * unacknowledged chat messages, and a client acknowledges only what it received.
     */
    static final int HOLD_LIMIT = 1024;
    private static final long TICK_NANOS = 50_000_000L;
    /** The client shows an action bar for 60 ticks; one younger than this comes back on closing. */
    private static final long ACTION_BAR_FRESH_NANOS = 2_000_000_000L;
    /** Ticks after a restored, shortened title has gone before the real fade times are sent back. */
    static final int TIMES_MARGIN = 20;

    private record Bar(Component title, float health, BossBar.Color color, BossBar.Overlay overlay,
                       EnumSet<BossBar.Flag> flags) {}

    private static final class State {
        final Map<UUID, Bar> bars = new LinkedHashMap<>();
        final Map<Integer, String> sidebars = new LinkedHashMap<>();
        int fadeIn = FADE_IN, stay = STAY, fadeOut = FADE_OUT;
        Component title, subtitle;
        long titleEnd;
        /** Counts title packets, so a later restore of the fade times knows whether a newer title came. */
        int titles;
        /** Set on the server thread when a menu asks to hide, so LumaMenu's own messages already bypass the hold. */
        volatile boolean wanted;
        boolean hidden;
        boolean crosshair;
        Component actionBar;
        long actionBarTime;
        final List<Object> held = new ArrayList<>();
        boolean overflow;
    }

    private final Wire wire;
    private final Map<Object, State> states = new ConcurrentHashMap<>();

    HudMask(Wire wire) { this.wire = wire; }

    private State state(Object user) { return states.computeIfAbsent(user, key -> new State()); }

    /** Server thread: a menu opened. {@code crosshair}: the HUD crosshair rides the action bar. */
    void hide(Object user, boolean crosshair) {
        State state = state(user);
        state.wanted = true;
        wire.run(user, () -> {
            if (states.get(user) != state || state.hidden || !state.wanted) return;
            state.hidden = true;
            state.crosshair = crosshair;
            state.actionBar = null;
            state.overflow = false;
            for (UUID id : state.bars.keySet())
                wire.send(user, new WrapperPlayServerBossBar(id, WrapperPlayServerBossBar.Action.REMOVE));
            for (int slot : state.sidebars.keySet()) wire.send(user, new WrapperPlayServerDisplayScoreboard(slot, ""));
            expire(state);
            if (state.title != null || state.subtitle != null) wire.send(user, new WrapperPlayServerClearTitles(false));
            wire.send(user, new WrapperPlayServerActionBar(Component.empty()));
        });
    }

    /** Server thread: the menu has gone; everything hidden or held comes back. */
    void show(Object user) {
        State state = states.get(user);
        if (state == null) return;
        state.wanted = false;
        wire.run(user, () -> {
            if (states.get(user) != state || !state.hidden || state.wanted) return;
            state.hidden = false;
            state.bars.forEach((id, bar) -> {
                var packet = new WrapperPlayServerBossBar(id, WrapperPlayServerBossBar.Action.ADD);
                packet.setTitle(bar.title());
                packet.setHealth(bar.health());
                packet.setColor(bar.color());
                packet.setOverlay(bar.overlay());
                packet.setFlags(EnumSet.copyOf(bar.flags()));
                wire.send(user, packet);
            });
            state.sidebars.forEach((slot, objective) -> wire.send(user, new WrapperPlayServerDisplayScoreboard(slot, objective)));
            restoreTitle(user, state);
            Component bar = state.actionBar != null && wire.nanoTime() - state.actionBarTime < ACTION_BAR_FRESH_NANOS
                ? state.actionBar : null;
            state.actionBar = null;
            if (state.crosshair)
                bar = bar == null ? ClientHud.CROSSHAIR_TEXT
                    : ClientHud.withoutCrosshair(bar) != bar ? bar : bar.append(ClientHud.CROSSHAIR_TEXT);
            if (bar != null) wire.send(user, new WrapperPlayServerActionBar(bar));
            flush(user, state);
        });
    }

    /** The title still running comes back for what is left of it, faded in already. */
    private void restoreTitle(Object user, State state) {
        expire(state);
        if (state.title == null) {
            if (state.subtitle != null) wire.send(user, new WrapperPlayServerSetTitleSubtitle(state.subtitle));
            return;
        }
        int left = (int) Math.max(1, (state.titleEnd - wire.nanoTime() + TICK_NANOS - 1) / TICK_NANOS);
        int fadeOut = Math.min(state.fadeOut, left);
        wire.send(user, new WrapperPlayServerSetTitleTimes(0, left - fadeOut, fadeOut));
        if (state.subtitle != null) wire.send(user, new WrapperPlayServerSetTitleSubtitle(state.subtitle));
        wire.send(user, new WrapperPlayServerSetTitleText(state.title));
        // Fade times persist on the client and resetting them restarts a running title: send the real ones once it
        // has gone, unless another title packet has replaced them meanwhile.
        int titles = state.titles;
        wire.later(() -> wire.run(user, () -> {
            if (states.get(user) != state || state.titles != titles) return;
            wire.send(user, new WrapperPlayServerSetTitleTimes(state.fadeIn, state.stay, state.fadeOut));
        }), left + TIMES_MARGIN);
    }

    private void flush(Object user, State state) {
        for (Object buffer : state.held) wire.sendRaw(user, buffer);
        state.held.clear();
    }

    /** Server thread: whether LumaMenu's own messages must bypass the hold ({@link #say}). */
    boolean hiding(Object user) {
        State state = states.get(user);
        return state != null && state.wanted;
    }

    /** Server thread: a LumaMenu message while hiding, shown at once and not held. */
    void say(Object user, Component text) {
        wire.run(user, () -> wire.send(user, new WrapperPlayServerSystemChatMessage(false, text)));
    }

    /** Event loop: whether this connection's HUD is hidden now. */
    boolean hidden(Object user) {
        State state = states.get(user);
        return state != null && state.hidden;
    }

    /** Event loop: whether any sidebar slot shows an objective (only then do removed objectives matter). */
    boolean showsSidebar(Object user) {
        State state = states.get(user);
        return state != null && !state.sidebars.isEmpty();
    }

    /** Event loop, every boss bar packet; true when it must not reach the client. */
    boolean bossBar(Object user, WrapperPlayServerBossBar packet) {
        State state = state(user);
        UUID id = packet.getUUID();
        Bar bar = state.bars.get(id);
        switch (packet.getAction()) {
            case ADD -> state.bars.put(id, new Bar(packet.getTitle(), packet.getHealth(), packet.getColor(),
                packet.getOverlay(), flags(packet.getFlags())));
            case REMOVE -> state.bars.remove(id);
            case UPDATE_HEALTH -> { if (bar != null) state.bars.put(id, new Bar(bar.title(), packet.getHealth(), bar.color(), bar.overlay(), bar.flags())); }
            case UPDATE_TITLE -> { if (bar != null) state.bars.put(id, new Bar(packet.getTitle(), bar.health(), bar.color(), bar.overlay(), bar.flags())); }
            case UPDATE_STYLE -> { if (bar != null) state.bars.put(id, new Bar(bar.title(), bar.health(), packet.getColor(), packet.getOverlay(), bar.flags())); }
            case UPDATE_FLAGS -> { if (bar != null) state.bars.put(id, new Bar(bar.title(), bar.health(), bar.color(), bar.overlay(), flags(packet.getFlags()))); }
        }
        return state.hidden;
    }
    private static EnumSet<BossBar.Flag> flags(Set<BossBar.Flag> flags) {
        return flags == null || flags.isEmpty() ? EnumSet.noneOf(BossBar.Flag.class) : EnumSet.copyOf(flags);
    }

    /** Event loop, every display-slot packet; true when it must not reach the client. */
    boolean display(Object user, int slot, String objective) {
        if (!sidebar(slot)) return false;
        State state = state(user);
        if (objective == null || objective.isEmpty()) state.sidebars.remove(slot);
        else state.sidebars.put(slot, objective);
        return state.hidden;
    }

    /** Event loop: the client drops a removed objective from its display slots, and so does the mirror. */
    void objectiveRemoved(Object user, String objective) {
        State state = states.get(user);
        if (state != null) state.sidebars.values().removeIf(objective::equals);
    }

    /**
     * Event loop, title packets, mirrored as the client keeps them. While hidden only the title text is held back:
     * the client then shows no title, so subtitle, fade times and clearing reach it unchanged (keeping its times).
     */
    boolean title(Object user, Component text) {
        State state = state(user);
        expire(state);
        state.title = text;
        state.titleEnd = wire.nanoTime() + (long) (state.fadeIn + state.stay + state.fadeOut) * TICK_NANOS;
        state.titles++;
        return state.hidden;
    }
    void subtitle(Object user, Component text) {
        State state = state(user);
        expire(state);
        state.subtitle = text;
        state.titles++;
    }
    void times(Object user, int fadeIn, int stay, int fadeOut) {
        State state = state(user);
        expire(state);
        if (fadeIn >= 0) state.fadeIn = fadeIn;
        if (stay >= 0) state.stay = stay;
        if (fadeOut >= 0) state.fadeOut = fadeOut;
        // As on the client: new times restart a running title.
        if (state.title != null)
            state.titleEnd = wire.nanoTime() + (long) (state.fadeIn + state.stay + state.fadeOut) * TICK_NANOS;
        state.titles++;
    }
    void clearTitles(Object user, boolean reset) {
        State state = state(user);
        state.title = null;
        state.subtitle = null;
        state.titleEnd = 0;
        if (reset) { state.fadeIn = FADE_IN; state.stay = STAY; state.fadeOut = FADE_OUT; }
        state.titles++;
    }
    /** The client drops title and subtitle together when the title's time runs out. */
    private void expire(State state) {
        if (state.title != null && wire.nanoTime() - state.titleEnd >= 0) {
            state.title = null;
            state.subtitle = null;
        }
    }

    /** Event loop, an action bar while hidden: kept as the latest and not shown. */
    void actionBar(Object user, Component text) {
        State state = state(user);
        state.actionBar = text;
        state.actionBarTime = wire.nanoTime();
    }

    /**
     * Event loop, an encoded chat packet while hidden: true when held (the mask then owns the buffer). Past
     * {@link #HOLD_LIMIT} the held ones are sent now and the rest of this menu's chat passes.
     */
    boolean hold(Object user, Object buffer) {
        State state = states.get(user);
        if (state == null || !state.hidden || state.overflow) return false;
        if (state.held.size() >= HOLD_LIMIT) {
            state.overflow = true;
            flush(user, state);
            return false;
        }
        state.held.add(buffer);
        return true;
    }

    /** The connection closed: its mirror goes and held chat is released unsent. */
    void forget(Object user) {
        State state = states.remove(user);
        if (state == null) return;
        state.wanted = false;
        wire.run(user, () -> {
            for (Object buffer : state.held) wire.release(buffer);
            state.held.clear();
        });
    }
}

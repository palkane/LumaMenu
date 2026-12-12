package dev.lumamenu;

import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPostEffects;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBossBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerClearTitles;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleSubtitle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleText;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleTimes;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The HUD a menu sits under, hidden from one client with packets while a menu or calibration is open and given back
 * after it: boss bars, the sidebar (and the team-colour sidebars), title and subtitle, and the action bar. The client
 * draws all of them behind any screen, the menu's Dialog included. Chat stays visible: notices arrive there.
 * <ul>
 *   <li>Boss bars, sidebar display slots and the title are mirrored for every connection, so what showed before the
 *   menu comes back. While hidden their packets only update the mirror; closing sends the mirror (a title for its
 *   remaining time only).</li>
 *   <li>The action bar is cleared; the latest one sent meanwhile comes back while still fresh, with the HUD crosshair
 *   (see {@link ClientHud}) when {@code replace-crosshair} is on.</li>
 * </ul>
 * A connection's mirror is only touched on its event loop (the packet listener and {@link Wire#run}), which keeps
 * hiding and restoring in order with the packets around them.
 */
final class HudMask {
    interface Wire {
        /** Sends past every packet listener; called on the user's event loop. */
        void send(Object user, PacketWrapper<?> packet);
        /** Runs on the user's event loop, at once when already there. */
        void run(Object user, Runnable task);
        /** Runs on the server thread after {@code ticks}. */
        void later(Runnable task, long ticks);
        long nanoTime();
    }

    static final int FADE_IN = 10, STAY = 70, FADE_OUT = 20;
    /** Display slots the client draws on the right: the sidebar and the sixteen team-colour sidebars. */
    static boolean sidebar(int slot) { return slot == 1 || slot >= 3 && slot <= 18; }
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
        /** What the server thread last asked for; a hide or show task that arrives after the other is skipped. */
        volatile boolean wanted;
        boolean hidden;
        List<ResourceLocation> effects = List.of();
        volatile boolean wantDepth;
        boolean marking;
        boolean crosshair;
        Component actionBar;
        long actionBarTime;
    }

    private final Wire wire;
    private final Map<Object, State> states = new ConcurrentHashMap<>();

    HudMask(Wire wire) { this.wire = wire; }

    private State state(Object user) { return states.computeIfAbsent(user, key -> new State()); }

    // POST_EFFECTS replaces the whole list. Keep the latest server list, never persist a menu effect on the player.
    List<ResourceLocation> effects(Object user, List<ResourceLocation> effects) {
        State state = state(user);
        state.effects = List.copyOf(effects);
        return markedEffects(state);
    }

    private static List<ResourceLocation> markedEffects(State state) {
        if (!state.marking) return state.effects;
        ResourceLocation marker = new ResourceLocation(ResourceNamespace.id("menu_depth"));
        if (state.effects.contains(marker)) return state.effects;
        var result = new ArrayList<>(state.effects);
        result.add(marker);
        return result;
    }

    // Only the world rig needs a mask: a modded client draws the menu after GUI blur.
    void markDepth(Object user, boolean enabled) {
        State state = enabled ? state(user) : states.get(user);
        if (state == null || state.wantDepth == enabled) return;
        state.wantDepth = enabled;
        wire.run(user, () -> {
            if (states.get(user) != state || state.wantDepth != enabled || state.marking == enabled) return;
            state.marking = enabled;
            wire.send(user, new WrapperPlayServerPostEffects(markedEffects(state)));
        });
    }

    /** Server thread: a menu opened. {@code crosshair}: the HUD crosshair rides the action bar. */
    void hide(Object user, boolean crosshair) {
        State state = state(user);
        state.wanted = true;
        wire.run(user, () -> {
            if (states.get(user) != state || state.hidden || !state.wanted) return;
            state.hidden = true;
            state.crosshair = crosshair;
            state.actionBar = null;
            for (UUID id : state.bars.keySet())
                wire.send(user, new WrapperPlayServerBossBar(id, WrapperPlayServerBossBar.Action.REMOVE));
            for (int slot : state.sidebars.keySet()) wire.send(user, new WrapperPlayServerDisplayScoreboard(slot, ""));
            expire(state);
            if (state.title != null || state.subtitle != null) wire.send(user, new WrapperPlayServerClearTitles(false));
            wire.send(user, new WrapperPlayServerActionBar(Component.empty()));
        });
    }

    /** Server thread: the menu has gone; everything hidden comes back. */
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

    /** The connection closed: its mirror goes. */
    void forget(Object user) {
        State state = states.remove(user);
        if (state != null) state.wanted = false;
    }
}

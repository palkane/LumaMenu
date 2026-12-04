package dev.lumamenu;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.entity.Player;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Plays {@link Animations} on the displays of a shown menu. A display interpolates its own transformation, text
 * opacity and background colour on the client between two metadata packets (index 8 start delay, 9 duration), so a
 * linear movement costs one packet per keyframe instead of one per tick; curved easings are sampled every
 * {@link #QUANTUM} ticks, and values the client cannot interpolate (text colour, content) are stepped at the same rate.
 * A step ends on the value just before a keyframe; where the value leaps there ({@code hold}, content, a repeat wrapping
 * to another start) the leap is sent on its own with no interpolation.
 *
 * <p>Every animated display keeps its authored values ({@link Slot#authored}); each step composes them with the
 * running tracks and the menu transition and sends only what differs from what the client holds
 * ({@code View.state}). Metadata the renderer wants to change for an animated display goes through
 * {@link Run#intercept} and is folded into the authored values.
 */
final class Animator {
    /** Ticks a menu shows its starting pose before its enter motion begins, so the client has drawn it once. */
    static final int ENTER_DELAY = 2;
    /** Longest native interpolation step, and the sampling interval of curved or stepped values. */
    static final int LONGEST = 40, QUANTUM = 2;
    /** Ticks a stopped track takes to glide back to the authored value. */
    static final int GLIDE = 2;
    private static final int[] CONTROLLED = {11, 12, 13, 14, 23, 25, 26};
    private static final Set<String> TEXTS = Set.of("text", "glyph");

    private final BiConsumer<Player, PacketWrapper<?>> sender;
    private Function<Runnable, Runnable> scheduler;
    private final Set<Run> runs = new LinkedHashSet<>();
    private Runnable cancel;
    private long now;

    Animator(BiConsumer<Player, PacketWrapper<?>> sender, Function<Runnable, Runnable> scheduler) {
        this.sender = sender;
        this.scheduler = scheduler;
    }

    /** Replaces the tick source (checks drive {@link #tick} themselves). */
    void scheduler(Function<Runnable, Runnable> scheduler) { this.scheduler = scheduler; }
    long now() { return now; }
    boolean active() { return !runs.isEmpty(); }

    private static final class TrackRun {
        final Animations.Track track;
        final long start;
        TrackRun(Animations.Track track, long start) { this.track = track; this.start = start; }
    }

    /** The menu-wide enter or exit motion. */
    private static final class Move {
        final Animations.Phase phase;
        final boolean enter;
        final long start;
        Move(Animations.Phase phase, boolean enter, long start) { this.phase = phase; this.enter = enter; this.start = start; }
        boolean over(long t) { return t - start >= phase.duration(); }
        /** {scaleX, scaleY, dx, dy, opacity} at tick {@code t}. */
        double[] at(long t) {
            double e = phase.easing().apply(Math.max(0, Math.min(1, (t - start) / (double) phase.duration())));
            double[] edge = {phase.scaleX(), phase.scaleY(), phase.dx(), phase.dy(), phase.opacity()};
            double[] rest = {1, 1, 0, 0, 1};
            double[] result = new double[5];
            for (int i = 0; i < 5; i++) {
                double from = enter ? edge[i] : rest[i], to = enter ? rest[i] : edge[i];
                result[i] = from + (to - from) * e;
            }
            return result;
        }
    }

    /** One animated display. */
    final class Slot {
        final int index;
        final Map<Integer, EntityData<?>> authored = new LinkedHashMap<>();
        final List<TrackRun> tracks = new ArrayList<>();
        long nextAt = Long.MAX_VALUE;
        long glideUntil;
        /** The text opacity (0..255) the client shows after the last step. */
        int opacity = 255;
        /** The duration index may be non-zero on the client. */
        boolean unsettled;
        Slot(int index) { this.index = index; }
    }

    final class Run {
        final DisplayRenderer.View view;
        final Calibration.Mapping mapping;
        UnaryOperator<String> variables;
        final Map<Integer, Slot> slots = new LinkedHashMap<>();
        private Move move;
        private Runnable exitDone;
        private Animations.Plan plan = Animations.Plan.NONE;
        private boolean over;

        Run(DisplayRenderer.View view, Calibration.Mapping mapping, UnaryOperator<String> variables) {
            this.view = view;
            this.mapping = mapping;
            this.variables = variables;
        }

        /**
         * The metadata of display {@code i} as it spawns: {@code data} with the pose, opacity and colours of the start of
         * the open tracks and enter motion. Displays no running animation touches pass through.
         */
        List<EntityData<?>> initial(int i, List<EntityData<?>> data) {
            Slot slot = slots.get(i);
            if (slot == null) return data;
            slot.authored.clear();
            slot(i, data);
            List<EntityData<?>> composed = compose(this, slot, slot.nextAt);
            List<EntityData<?>> result = new ArrayList<>(data);
            for (EntityData<?> entry : composed) {
                boolean replaced = false;
                for (int k = 0; k < result.size(); k++)
                    if (result.get(k).getIndex() == entry.getIndex()) { result.set(k, entry); replaced = true; break; }
                if (!replaced) result.add(entry);
            }
            return result;
        }

        /**
         * Registers the open tracks and the enter motion (a fresh menu only) before the displays spawn; their first
         * step comes {@link #ENTER_DELAY} ticks after {@link #launch}.
         */
        void open(Animations.Plan plan, boolean fresh) {
            this.plan = plan;
            long origin = now + ENTER_DELAY;
            if (fresh && plan.transition() != null && plan.transition().enter() != null && !plan.transition().enter().identity()) {
                move = new Move(plan.transition().enter(), true, origin);
                for (int i = 0; i < view.ids.length; i++) slots.computeIfAbsent(i, Slot::new).nextAt = origin;
            }
            for (Animations.Bound bound : plan.opening()) {
                for (int i : bound.slots()) {
                    Slot slot = slots.computeIfAbsent(i, Slot::new);
                    slot.tracks.add(new TrackRun(bound.track(), origin));
                    slot.nextAt = origin;
                }
            }
        }

        /** The displays have spawned: playback starts. */
        void launch() {
            if (!slots.isEmpty()) wake(this);
        }

        /** Starts {@code bound} now, replacing a run of the same track. */
        void start(Animations.Bound bound) {
            long begin = now + 1;
            for (int i : bound.slots()) {
                if (view.hidden[i] || view.state[i] == null) continue;
                Slot slot = slot(i, null);
                slot.tracks.removeIf(r -> r.track.id().equals(bound.track().id()));
                slot.tracks.add(new TrackRun(bound.track(), begin));
                slot.nextAt = Math.min(slot.nextAt, begin);
            }
            wake(this);
        }

        /** Stops {@code id}: its displays glide back to the authored values. */
        boolean stop(String id) {
            boolean any = false;
            for (Slot slot : slots.values()) {
                if (!slot.tracks.removeIf(r -> r.track.id().equals(id))) continue;
                any = true;
                slot.glideUntil = now + 1 + GLIDE;
                slot.nextAt = Math.min(slot.nextAt, now + 1);
            }
            if (any) wake(this);
            return any;
        }

        boolean running(String id) {
            for (Slot slot : slots.values()) for (TrackRun r : slot.tracks) if (r.track.id().equals(id)) return true;
            return false;
        }

        /** Plays the exit motion, then {@code done}; false (nothing played) when the plan has no exit. */
        boolean exit(Runnable done) {
            if (plan.transition() == null || plan.transition().leave() == null
                || plan.transition().leave().identity()) return false;
            long begin = now + 1;
            move = new Move(plan.transition().leave(), false, begin);
            exitDone = done;
            for (int i = 0; i < view.ids.length; i++) {
                if (view.hidden[i] || view.state[i] == null) continue;
                slot(i, null).nextAt = begin;
            }
            wake(this);
            return true;
        }

        /**
         * Keeps the metadata of an animated display out of the way: indices this run composes join the authored values
         * and reach the client with the next step; the rest returns unchanged.
         */
        List<EntityData<?>> intercept(int i, List<EntityData<?>> data) {
            Slot slot = slots.get(i);
            if (slot == null) return data;
            String kind = view.prepared.get(i).visual().kind();
            List<EntityData<?>> rest = new ArrayList<>(data.size());
            boolean absorbed = false;
            for (EntityData<?> entry : data) {
                if (controlled(entry.getIndex(), kind)) { slot.authored.put(entry.getIndex(), entry); absorbed = true; }
                else rest.add(entry);
            }
            if (absorbed) {
                slot.nextAt = Math.min(slot.nextAt, now + 1);
                wake(this);
            }
            return rest;
        }

        /** Ends playback; displays still on the client keep the last values but get a zero interpolation duration. */
        void cancel() {
            if (over) return;
            over = true;
            runs.remove(this);
            if (view.player.isOnline()) for (Slot slot : slots.values()) if (slot.unsettled) {
                send(view, slot.index, List.of(new EntityData<>(9, EntityDataTypes.INT, 0)));
                slot.unsettled = false;
            }
            exitDone = null;
            stopTask();
        }

        /** Whether an exit motion is still playing. */
        boolean leaving() { return exitDone != null; }

        /** Ends the exit at once. */
        void finish() {
            Runnable done = exitDone;
            exitDone = null;
            over = true;
            runs.remove(this);
            stopTask();
            if (done != null) done.run();
        }

        Slot slot(int i, List<EntityData<?>> source) {
            Slot slot = slots.computeIfAbsent(i, Slot::new);
            if (!slot.authored.isEmpty()) return slot;
            String kind = view.prepared.get(i).visual().kind();
            for (int index : CONTROLLED) {
                if (!controlled(index, kind)) continue;
                EntityData<?> entry = null;
                if (source != null) for (EntityData<?> d : source) if (d.getIndex() == index) entry = d;
                if (entry == null && view.state[i] != null) entry = view.state[i].get(index);
                if (entry != null) slot.authored.put(index, entry);
            }
            Object opacity = slot.authored.containsKey(26) ? slot.authored.get(26).getValue() : null;
            slot.opacity = opacity instanceof Byte b ? b & 0xFF : 255;
            return slot;
        }
    }

    /**
     * Whether {@link #compose} writes {@code index} for a display of {@code kind}: only those may be held back as
     * authored values, anything else (an item icon's stack, a text's background) must reach the client unchanged.
     */
    static boolean controlled(int index, String kind) {
        return switch (index) {
            case 11, 12, 13, 14 -> true;
            case 23 -> TEXTS.contains(kind) || kind.equals("image");
            case 25 -> kind.equals("plane");
            case 26 -> TEXTS.contains(kind);
            default -> false;
        };
    }

    Run begin(DisplayRenderer.View view, Calibration.Mapping mapping, UnaryOperator<String> variables) {
        return new Run(view, mapping, variables);
    }

    private void wake(Run run) {
        if (run.over) return;
        runs.add(run);
        if (cancel == null) cancel = scheduler.apply(this::tick);
    }
    private void stopTask() {
        if (runs.isEmpty() && cancel != null) {
            cancel.run();
            cancel = null;
        }
    }

    /** One server tick. */
    void tick() {
        now++;
        for (Run run : List.copyOf(runs)) {
            if (run.over) continue;
            if (!run.view.player.isOnline()) { run.finish(); continue; }
            for (Slot slot : List.copyOf(run.slots.values())) if (slot.nextAt <= now) process(run, slot);
            if (run.move != null && !run.move.enter && run.move.over(now)) { run.finish(); continue; }
            if (run.move != null && run.move.enter && run.move.over(now)) run.move = null;
            boolean busy = run.exitDone != null;
            for (Slot slot : run.slots.values()) busy |= slot.nextAt != Long.MAX_VALUE;
            if (!busy) runs.remove(run);
        }
        stopTask();
    }

    private void process(Run run, Slot slot) {
        DisplayRenderer.View view = run.view;
        long t = now;
        if (view.state[slot.index] == null || slot.authored.isEmpty()) { slot.nextAt = Long.MAX_VALUE; return; }
        // A hidden display is not animated, but what intercept held back for it must still reach the client.
        if (view.hidden[slot.index]) { settle(run, slot, List.copyOf(slot.authored.values())); return; }
        if (leap(run, slot, t)) { slot.nextAt = t + 1; return; }
        double soonest = Double.POSITIVE_INFINITY;
        boolean rotating = false;
        String kind = view.prepared.get(slot.index).visual().kind();
        for (TrackRun r : slot.tracks) {
            double ticks = t - r.start;
            if (ticks < 0) { soonest = Math.min(soonest, -ticks); continue; }
            if (r.track.finished(ticks)) continue;
            double wait = r.track.nextBreak(ticks) - ticks;
            if (r.track.curved(ticks) || !r.track.natives(kind) || r.track.property() == Animations.Property.OPACITY
                    && !kind.equals("plane")) wait = Math.min(wait, QUANTUM);
            soonest = Math.min(soonest, wait);
            rotating |= r.track.property() == Animations.Property.ROTATION;
        }
        Move move = run.move;
        if (move != null && !move.over(t)) {
            double wait = move.start > t ? move.start - t : move.phase.easing().linear() ? move.start + move.phase.duration() - t
                : Math.min(QUANTUM, move.start + move.phase.duration() - t);
            soonest = Math.min(soonest, wait);
        }
        if (slot.glideUntil > t) soonest = Math.min(soonest, slot.glideUntil - t);
        if (soonest == Double.POSITIVE_INFINITY) {
            List<EntityData<?>> frame = compose(run, slot, t);
            settle(run, slot, frame);
            return;
        }
        int len = (int) Math.max(1, Math.min(LONGEST, Math.round(soonest)));
        if (rotating || move != null && !move.over(t)) {
            var from = compose(run, slot, t);
            while (len > 1 && (spin(slot, t, len) > 90 || turn(from, compose(run, slot, t + len, true)) > Math.PI / 2 + 1e-3))
                len = Math.max(1, len / 2);
        }
        List<EntityData<?>> frame = compose(run, slot, t + len, true);
        if (hop(run, slot, frame)) { slot.nextAt = t + 1; return; }
        List<EntityData<?>> changed = DisplayRenderer.changes(view.state[slot.index], frame);
        if (!changed.isEmpty()) {
            List<EntityData<?>> packet = new ArrayList<>(changed.size() + 2);
            packet.add(new EntityData<>(8, EntityDataTypes.INT, 0));
            packet.add(new EntityData<>(9, EntityDataTypes.INT, len));
            packet.addAll(changed);
            for (var entry : changed) view.state[slot.index].put(entry.getIndex(), entry);
            send(view, slot.index, packet);
            slot.unsettled = true;
        }
        for (var entry : frame) if (entry.getIndex() == 26 && entry.getValue() instanceof Byte b) slot.opacity = b & 0xFF;
        slot.nextAt = t + len;
    }

    /** Nothing moves any more: send what is still different at once and drop the slot when it is back to authored. */
    private void settle(Run run, Slot slot, List<EntityData<?>> frame) {
        DisplayRenderer.View view = run.view;
        List<EntityData<?>> changed = DisplayRenderer.changes(view.state[slot.index], frame);
        List<EntityData<?>> packet = new ArrayList<>(changed.size() + 1);
        if (slot.unsettled || !changed.isEmpty()) packet.add(new EntityData<>(9, EntityDataTypes.INT, 0));
        packet.addAll(changed);
        for (var entry : changed) view.state[slot.index].put(entry.getIndex(), entry);
        if (!packet.isEmpty()) send(view, slot.index, packet);
        slot.unsettled = false;
        slot.nextAt = Long.MAX_VALUE;
        for (var entry : frame) if (entry.getIndex() == 26 && entry.getValue() instanceof Byte b) slot.opacity = b & 0xFF;
        if (slot.tracks.isEmpty() && (run.move == null || run.move.enter)) run.slots.remove(slot.index);
    }

    /**
     * A track leaps at {@code t} (see {@link Animations.Track#jumps}): the previous step arrived at the value before the
     * leap, so the value from now on is sent with no interpolation and the next step starts a tick later.
     */
    private boolean leap(Run run, Slot slot, long t) {
        boolean any = false;
        for (TrackRun r : slot.tracks) any |= r.track.jumps(t - r.start);
        if (!any) return false;
        DisplayRenderer.View view = run.view;
        List<EntityData<?>> frame = compose(run, slot, t);
        List<EntityData<?>> changed = DisplayRenderer.changes(view.state[slot.index], frame);
        if (!changed.isEmpty()) {
            List<EntityData<?>> packet = new ArrayList<>(changed.size() + 2);
            packet.add(new EntityData<>(8, EntityDataTypes.INT, 0));
            packet.add(new EntityData<>(9, EntityDataTypes.INT, 0));
            packet.addAll(changed);
            for (var entry : changed) view.state[slot.index].put(entry.getIndex(), entry);
            send(view, slot.index, packet);
            slot.unsettled = false;
        }
        for (var entry : frame) if (entry.getIndex() == 26 && entry.getValue() instanceof Byte b) slot.opacity = b & 0xFF;
        return true;
    }

    /**
     * Text opacity is interpolated as a signed byte, so a step across 127/128 (255 is -1) would pass through
     * transparent. When the next value lies on the other side, the opacity jumps to the near edge of that side first.
     */
    private boolean hop(Run run, Slot slot, List<EntityData<?>> frame) {
        for (int k = 0; k < frame.size(); k++) {
            EntityData<?> entry = frame.get(k);
            if (entry.getIndex() != 26 || !(entry.getValue() instanceof Byte b)) continue;
            int target = b & 0xFF;
            if ((slot.opacity <= 127) == (target <= 127)) return false;
            int edge = target >= 128 ? 128 : 127;
            var jump = new EntityData<>(26, EntityDataTypes.BYTE, (byte) edge);
            run.view.state[slot.index].put(26, jump);
            send(run.view, slot.index, List.of(new EntityData<>(9, EntityDataTypes.INT, 0), jump));
            slot.opacity = edge;
            slot.unsettled = false;
            return true;
        }
        return false;
    }

    private void send(DisplayRenderer.View view, int i, List<EntityData<?>> data) {
        sender.accept(view.player, new WrapperPlayServerEntityMetadata(view.ids[i], data));
    }

    /** The most degrees any axis of the slot's rotation tracks turns over {@code len} ticks from {@code t}. */
    private static double spin(Slot slot, long t, int len) {
        double most = 0;
        for (TrackRun r : slot.tracks) {
            if (r.track.property() != Animations.Property.ROTATION) continue;
            double[] a = r.track.vector(t - r.start), b = r.track.vector(t + len - r.start, true);
            for (int i = 0; i < 3; i++) most = Math.max(most, Math.abs(b[i] - a[i]));
        }
        return most;
    }

    /** Angle between the left rotations of two composed frames (the client interpolates the shorter way). */
    private static double turn(List<EntityData<?>> a, List<EntityData<?>> b) {
        Quaternion4f p = null, q = null;
        for (var entry : a) if (entry.getIndex() == 13) p = (Quaternion4f) entry.getValue();
        for (var entry : b) if (entry.getIndex() == 13) q = (Quaternion4f) entry.getValue();
        if (p == null || q == null) return 0;
        double dot = Math.abs(p.getX() * q.getX() + p.getY() * q.getY() + p.getZ() * q.getZ() + p.getW() * q.getW());
        return 2 * Math.acos(Math.min(1, dot));
    }

    // ---- composition ---------------------------------------------------------------------------------------------

    /** The metadata of the slot's display at tick {@code t}: authored values under the running tracks and motion. */
    List<EntityData<?>> compose(Run run, Slot slot, long t) { return compose(run, slot, t, false); }

    /** {@code target}: the pose a step ends in (see {@link Animations.Track#progress(double, boolean)}). */
    List<EntityData<?>> compose(Run run, Slot slot, long t, boolean target) {
        DisplayRenderer.View view = run.view;
        DisplayRenderer.Prepared p = view.prepared.get(slot.index);
        Layouts.Visual v = p.visual();
        double dx = 0, dy = 0, rx = 0, ry = 0, rz = 0, opacity = 1;
        float kx = 1, ky = 1, kz = 1;
        Integer color = null;
        String text = null;
        for (TrackRun r : slot.tracks) {
            double ticks = t - r.start;
            switch (r.track.property()) {
                case OFFSET -> { double[] x = r.track.vector(ticks, target); dx += x[0]; dy += x[1]; }
                case SCALE -> { double[] x = r.track.vector(ticks, target); kx *= (float) x[0]; ky *= (float) x[1]; kz *= (float) x[2]; }
                case ROTATION -> { double[] x = r.track.vector(ticks, target); rx += x[0]; ry += x[1]; rz += x[2]; }
                case OPACITY -> opacity *= r.track.vector(ticks, target)[0];
                case COLOR -> color = r.track.color(ticks, target);
                case CONTENT -> text = r.track.text(ticks, target);
            }
        }
        double mx = 1, my = 1, ox = 0, oy = 0;
        if (run.move != null) {
            double[] m = run.move.at(t);
            mx = m[0]; my = m[1]; ox = m[2]; oy = m[3]; opacity *= m[4];
        }
        boolean enhanced = view.mode == RenderMode.ENHANCED;
        double unit = enhanced ? DisplayRenderer.MENU_GAIN : p.depth();
        double sx = run.mapping.sx(), sy = run.mapping.sy();
        List<EntityData<?>> out = new ArrayList<>(8);
        EntityData<?> translation = slot.authored.get(11), scale = slot.authored.get(12), left = slot.authored.get(13),
            right = slot.authored.get(14);
        boolean geometry = dx != 0 || dy != 0 || kx != 1 || ky != 1 || kz != 1 || rx != 0 || ry != 0 || rz != 0
            || mx != 1 || my != 1 || ox != 0 || oy != 0;
        if (translation != null && scale != null && left != null) {
            if (!geometry) {
                out.add(translation);
                out.add(scale);
                out.add(left);
                if (right != null) out.add(right);
            } else {
                Pose base = new Pose(vec((Vector3f) translation.getValue()), vec((Vector3f) scale.getValue()),
                    quat((Quaternion4f) left.getValue()),
                    right == null ? new Quaternionf() : quat((Quaternion4f) right.getValue()));
                Pose next = pose(base, Transforms.center(v), unit * dx / sx, -unit * dy / sy, kx, ky, kz,
                    (float) rx, (float) ry, (float) rz, mx, my, unit * ox / sx, -unit * oy / sy, view.anchor);
                out.add(new EntityData<>(11, EntityDataTypes.VECTOR3F, new Vector3f(next.t.x, next.t.y, next.t.z)));
                out.add(new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(next.s.x, next.s.y, next.s.z)));
                out.add(new EntityData<>(13, EntityDataTypes.QUATERNION, new Quaternion4f(next.l.x, next.l.y, next.l.z, next.l.w)));
                boolean tilted = Math.abs(next.r.w) < .999999f || right != null;
                if (tilted) out.add(new EntityData<>(14, EntityDataTypes.QUATERNION,
                    new Quaternion4f(next.r.x, next.r.y, next.r.z, next.r.w)));
            }
        }
        switch (v.kind()) {
            case "plane" -> {
                EntityData<?> background = slot.authored.get(25);
                if (background != null) {
                    int argb = (Integer) background.getValue();
                    int alpha = argb >>> 24;
                    int rgb = color != null ? color : argb & 0xFFFFFF;
                    int shown = alpha == 0 ? 0 : (int) Math.round(alpha * Math.max(0, Math.min(1, opacity)));
                    out.add(new EntityData<>(25, EntityDataTypes.INT, (shown << 24) | rgb));
                }
            }
            case "text", "glyph" -> {
                EntityData<?> base = slot.authored.get(26);
                int authored = base != null && base.getValue() instanceof Byte b ? b & 0xFF : 255;
                int shown = Math.max(4, Math.min(255, (int) Math.round(authored * Math.max(0, Math.min(1, opacity)))));
                out.add(new EntityData<>(26, EntityDataTypes.BYTE, (byte) shown));
                EntityData<?> component = slot.authored.get(23);
                if ((color != null || text != null) && component != null) out.add(rebuilt(run, slot, v, p, color, text));
                else if (component != null) out.add(component);
            }
            case "image" -> {
                EntityData<?> stack = slot.authored.get(23);
                if (color != null && stack != null && !DisplayRenderer.dynamicImage(v))
                    out.add(new EntityData<>(23, EntityDataTypes.ITEMSTACK, DisplayRenderer.planeStack(v.itemModel(), color)));
                else if (stack != null) out.add(stack);
            }
            default -> { }
        }
        return out;
    }

    private EntityData<?> rebuilt(Run run, Slot slot, Layouts.Visual v, DisplayRenderer.Prepared p, Integer color, String text) {
        UnaryOperator<String> variables = run.variables;
        int tint = color != null ? color : DisplayRenderer.color(v, variables);
        Component component;
        if (v.kind().equals("text"))
            component = TextLayout.component(variables.apply(text != null ? text : v.content()), tint, v.text(), v.source());
        else if (ItemFaces.sprite(v)) component = ItemFaces.component(v, tint);
        else if (v.glyph() != null && v.source().isEmpty())
            component = Component.text(v.content()).font(net.kyori.adventure.key.Key.key(v.glyph().font())).color(TextColor.color(tint));
        else return slot.authored.get(23);
        return new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, component);
    }

    /** A display transformation as the client composes it: translation, then left rotation, scale, right rotation. */
    record Pose(org.joml.Vector3f t, org.joml.Vector3f s, Quaternionf l, Quaternionf r) {}

    /**
     * {@code base} moved by the camera-plane shift {@code (ox, oy)}, scaled by {@code k} and turned by the Euler
     * angles {@code rot} (degrees) around the model centre {@code center}; then the whole menu is scaled by
     * {@code (mx, my)} about the camera axis and shifted by {@code (tx, ty)}. {@code anchor} is the rider point the
     * displays' translations are relative to.
     */
    static Pose pose(Pose base, org.joml.Vector3f center, double ox, double oy, float kx, float ky, float kz,
                     float rx, float ry, float rz, double mx, double my, double tx, double ty, org.joml.Vector3d anchor) {
        org.joml.Vector3f t = new org.joml.Vector3f(base.t), s = new org.joml.Vector3f(base.s);
        Quaternionf l = new Quaternionf(base.l), r = new Quaternionf(base.r);
        if (kx != 1 || ky != 1 || kz != 1 || rx != 0 || ry != 0 || rz != 0 || ox != 0 || oy != 0) {
            org.joml.Vector3f local = r.transform(new org.joml.Vector3f(center)).mul(base.s);
            org.joml.Vector3f centre = base.l.transform(new org.joml.Vector3f(local)).add(base.t);
            s.mul(kx, ky, kz);
            l = new Quaternionf().rotationXYZ((float) Math.toRadians(rx), (float) Math.toRadians(ry),
                (float) Math.toRadians(rz)).mul(base.l);
            org.joml.Vector3f moved = r.transform(new org.joml.Vector3f(center)).mul(s);
            l.transform(moved);
            t = centre.add((float) ox, (float) oy, 0).sub(moved);
        }
        if (mx != 1 || my != 1 || tx != 0 || ty != 0) {
            t.set((float) (mx * (anchor.x + t.x) + tx - anchor.x), (float) (my * (anchor.y + t.y) + ty - anchor.y), t.z);
            if (Math.abs(l.x) < 1e-6f && Math.abs(l.y) < 1e-6f && Math.abs(l.z) < 1e-6f) {
                s.mul((float) mx, (float) my, 1);
                if (l.w < 0) l.set(0, 0, 0, 1);
            } else {
                Matrix3f linear = new Matrix3f().rotation(l).scale(s).rotate(r);
                Matrix3f flat = new Matrix3f().scaling((float) mx, (float) my, 1).mul(linear);
                Matrix4f matrix = new Matrix4f().set(flat);
                var lengths = matrix.getScale(new org.joml.Vector3f());
                float normalization = 64 / Math.max(lengths.x, Math.max(lengths.y, lengths.z));
                var ignored = new org.joml.Vector3f();
                var scale = new org.joml.Vector3f();
                Quaternionf left = new Quaternionf(), right = new Quaternionf();
                ServerMath.svdDecompose(new Matrix4f(matrix).scale(normalization), ignored, left, scale, right);
                scale.div(normalization);
                s = scale;
                l = left;
                r = right;
            }
        }
        return new Pose(t, s, l, r);
    }

    private static org.joml.Vector3f vec(Vector3f v) { return new org.joml.Vector3f(v.getX(), v.getY(), v.getZ()); }
    private static Quaternionf quat(Quaternion4f q) { return new Quaternionf(q.getX(), q.getY(), q.getZ(), q.getW()); }

}

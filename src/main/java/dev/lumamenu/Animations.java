package dev.lumamenu;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Page motion, the {@code motion:} of a layout page: {@code enter}/{@code leave} move the whole menu as it opens and
 * closes, {@code loops} move single elements while it is open. Loops and the channels of a {@link Timelines timeline}
 * share the keyframe tracks defined here; playback is {@link Animator}.
 *
 * <p>Keys are whole ticks. Properties: {@code at} [dx, dy] canvas units from the element's place (y downwards);
 * {@code zoom} n, [x, y] or [x, y, z] factors around its centre; {@code turn} [x, y, z] degrees added around its
 * centre; {@code alpha} 0..255 of its own opacity; {@code color} '#RRGGBB'; {@code text} a text element's text;
 * {@code size} [w, h] canvas units of a single element, either may be {@code auto}; {@code shown} true/false.
 */
final class Animations {
    static final int MAX_TICKS = 6000;
    static final List<String> PROPERTIES = List.of("at", "zoom", "turn", "alpha", "color", "text", "size", "shown");
    private static final Set<String> MOTION = Set.of("enter", "leave", "loops");
    private static final Set<String> SHAPE = Set.of("at", "zoom", "alpha");
    private static final Set<String> LOOP;
    static {
        Set<String> loop = new java.util.HashSet<>(Set.of("element", "curve", "curves", "repeat", "start"));
        loop.addAll(PROPERTIES);
        LOOP = Set.copyOf(loop);
    }

    enum Property {
        OFFSET, SCALE, ROTATION, OPACITY, COLOR, CONTENT,
        /** Canvas size of one element: becomes {@link #SCALE} once bound to that element. */
        SIZE;
        boolean supports(String kind) {
            return switch (this) {
                case OFFSET, SCALE, ROTATION, SIZE -> true;
                case OPACITY -> kind.equals("text") || kind.equals("plane") || kind.equals("glyph");
                case COLOR -> kind.equals("text") || kind.equals("plane") || kind.equals("glyph") || kind.equals("image");
                case CONTENT -> kind.equals("text");
            };
        }
    }
    enum Repeat {
        ONCE, FOREVER, BOUNCE;
        static Repeat of(String name) {
            return switch (name) {
                case "once" -> ONCE;
                case "forever" -> FOREVER;
                case "bounce" -> BOUNCE;
                default -> throw new IllegalArgumentException(Messages.tr("motion.repeat", name));
            };
        }
    }
    /** {@code open}: with the page; {@code play}: by a {@code play:} action or the API. */
    enum Start {
        OPEN, PLAY;
        static Start of(String name) {
            return switch (name) {
                case "open" -> OPEN;
                case "play" -> PLAY;
                default -> throw new IllegalArgumentException(Messages.tr("motion.start", name));
            };
        }
    }

    /** Maps segment progress 0..1 to value progress 0..1: the CSS curves, {@code step} or a cubic bezier. */
    record Easing(String name, double x1, double y1, double x2, double y2) {
        static final Easing LINEAR = new Easing("linear", 0, 0, 1, 1);
        static final Easing STEP = new Easing("step", 0, 0, 1, 1);
        static final Easing EASE_IN = new Easing("ease-in", .42, 0, 1, 1);
        static final Easing EASE_OUT = new Easing("ease-out", 0, 0, .58, 1);
        static final Easing EASE_IN_OUT = new Easing("ease-in-out", .42, 0, .58, 1);
        static Easing of(String name) {
            return switch (name) {
                case "linear" -> LINEAR;
                case "step" -> STEP;
                case "ease-in" -> EASE_IN;
                case "ease-out" -> EASE_OUT;
                case "ease-in-out" -> EASE_IN_OUT;
                default -> throw new IllegalArgumentException(Messages.tr("motion.curve", name));
            };
        }
        static Easing bezier(double x1, double y1, double x2, double y2) {
            if (x1 < 0 || x1 > 1 || x2 < 0 || x2 > 1) throw new IllegalArgumentException(Messages.tr("motion.bezier"));
            return new Easing("bezier", x1, y1, x2, y2);
        }
        /** A curve name or {@code [x1, y1, x2, y2]}. */
        static Easing parse(Object raw) {
            if (raw instanceof List<?> curve) {
                if (curve.size() != 4) throw new IllegalArgumentException(Messages.tr("motion.bezier-size"));
                double[] n = new double[4];
                for (int i = 0; i < 4; i++) {
                    if (!(curve.get(i) instanceof Number number) || !Double.isFinite(number.doubleValue()))
                        throw new IllegalArgumentException(Messages.tr("motion.bezier-size"));
                    n[i] = number.doubleValue();
                }
                return bezier(n[0], n[1], n[2], n[3]);
            }
            return of(String.valueOf(raw));
        }
        boolean linear() { return this == LINEAR || name.equals("linear"); }
        boolean step() { return name.equals("step"); }
        double apply(double u) {
            if (u <= 0) return 0;
            if (u >= 1) return 1;
            if (linear()) return u;
            if (step()) return 0;
            double lo = 0, hi = 1, t = u;
            for (int i = 0; i < 40; i++) {
                double x = coordinate(t, x1, x2);
                if (Math.abs(x - u) < 1e-7) break;
                if (x < u) lo = t; else hi = t;
                t = (lo + hi) / 2;
            }
            return coordinate(t, y1, y2);
        }
        private static double coordinate(double t, double a, double b) {
            double s = 1 - t;
            return 3 * s * s * t * a + 3 * s * t * t * b + t * t * t;
        }
    }

    /**
     * One key at {@code at} (0..1 of the track's ticks); {@code vector} for offset/scale/rotation/opacity/size (a size
     * axis below zero is {@code auto}). {@code easing} shapes the segment that starts here; null takes the track's.
     */
    record Key(double at, double[] vector, int color, String text, Easing easing) {
        Key(double at, double[] vector, int color, String text) { this(at, vector, color, text, null); }
        /** By value, so compiled pages that carry keys compare equal after a cache round trip. */
        @Override public boolean equals(Object other) {
            return other instanceof Key key && Double.compare(at, key.at) == 0 && Arrays.equals(vector, key.vector)
                && color == key.color && Objects.equals(text, key.text) && Objects.equals(easing, key.easing);
        }
        @Override public int hashCode() { return Objects.hash(at, Arrays.hashCode(vector), color, text, easing); }
        @Override public String toString() {
            return "Key[at=" + at + ", vector=" + Arrays.toString(vector) + ", color=" + color + ", text=" + text + ", easing=" + easing + "]";
        }
    }

    record Track(String id, String target, Property property, int duration, Easing easing, Repeat repeat, Start start,
                 List<Key> keys) {
        Track {
            keys = List.copyOf(keys);
            if (duration < 1 || duration > MAX_TICKS) throw new IllegalArgumentException(Messages.tr("motion.ticks", id, MAX_TICKS));
            if (keys.size() < 2) throw new IllegalArgumentException(Messages.tr("motion.two-keys", id));
            double last = -1;
            for (Key key : keys) {
                if (key.at < 0 || key.at > 1 || key.at < last) throw new IllegalArgumentException(Messages.tr("motion.key-order", id));
                last = key.at;
            }
        }
        /** Native display interpolation reproduces this property (the rest is stepped every few ticks). */
        boolean natives(String kind) {
            return switch (property) {
                case OFFSET, SCALE, ROTATION, SIZE -> true;
                case OPACITY -> true;
                case COLOR -> kind.equals("plane");
                case CONTENT -> false;
            };
        }
        double cycle() { return repeat == Repeat.BOUNCE ? 2.0 * duration : duration; }
        boolean finished(double ticks) { return repeat == Repeat.ONCE && ticks >= duration; }
        /** Progress 0..1 along the keys after {@code ticks} since the start. */
        double progress(double ticks) { return progress(ticks, false); }
        /**
         * {@code target}: the value a step ends in. A repeating track whose step ends exactly where the cycle wraps ends
         * in its last key (a full turn is not the start value again), so the client interpolates the whole way.
         */
        double progress(double ticks, boolean target) {
            if (ticks <= 0) return 0;
            return switch (repeat) {
                case ONCE -> Math.min(1, ticks / duration);
                case FOREVER -> target && ticks % duration == 0 ? 1 : (ticks % duration) / duration;
                case BOUNCE -> {
                    double m = ticks % (2.0 * duration);
                    yield (m < duration ? m : 2.0 * duration - m) / duration;
                }
            };
        }
        /**
         * Which side of {@code u} the value at {@code ticks} is taken from. {@code target} asks for the limit from earlier
         * ticks (where a step ending at {@code ticks} arrives), otherwise the value from then on; while the keys play
         * forwards earlier ticks lie below {@code u}, while a bounce plays them back they lie above. At a key that ends a
         * {@code step} or zero-length segment the two sides differ: that is a jump (see {@link #jumps}).
         */
        private boolean below(double ticks, boolean target) {
            if (ticks <= 0) return false;
            if (repeat == Repeat.BOUNCE) {
                double m = ticks % (2.0 * duration);
                boolean forwards = target ? m > 0 && m <= duration : m < duration;
                return target == forwards;
            }
            return target && !(repeat == Repeat.ONCE && ticks > duration);
        }
        /**
         * The segment index {@code j} holding {@code u}: {@code keys[j].at <= u < keys[j+1].at}, or with {@code below}
         * {@code keys[j].at < u <= keys[j+1].at}; clamped to the ends.
         */
        int segment(double u) { return segment(u, false); }
        int segment(double u, boolean below) {
            for (int j = 0; j < keys.size() - 1; j++) if (below ? u <= keys.get(j + 1).at : u < keys.get(j + 1).at) return j;
            return keys.size() - 2;
        }
        /** Value progress within the segment of {@code u}: eased 0..1; a {@code step} reaches its end only after it. */
        double eased(double u) { return eased(u, false); }
        double eased(double u, boolean below) {
            int j = segment(u, below);
            double a = keys.get(j).at, b = keys.get(j + 1).at;
            if (u <= a) return 0;
            if (u >= b) return below && easing(j).step() ? 0 : 1;
            return easing(j).apply((u - a) / (b - a));
        }
        private boolean beforeFirst(double u, boolean below) { return below ? u <= keys.getFirst().at : u < keys.getFirst().at; }
        private boolean afterLast(double u, boolean below) { return below ? u > keys.getLast().at : u >= keys.getLast().at; }
        /** The easing of the segment that starts at key {@code j}. */
        Easing easing(int j) { return keys.get(j).easing == null ? easing : keys.get(j).easing; }
        double[] vector(double ticks) { return vector(ticks, false); }
        double[] vector(double ticks, boolean target) {
            double u = progress(ticks, target);
            boolean below = below(ticks, target);
            if (beforeFirst(u, below)) return keys.getFirst().vector.clone();
            if (afterLast(u, below)) return keys.getLast().vector.clone();
            int j = segment(u, below);
            double[] from = keys.get(j).vector, to = keys.get(j + 1).vector, result = new double[from.length];
            double e = eased(u, below);
            for (int i = 0; i < result.length; i++) result[i] = from[i] + (to[i] - from[i]) * e;
            return result;
        }
        int color(double ticks) { return color(ticks, false); }
        int color(double ticks, boolean target) {
            double u = progress(ticks, target);
            boolean below = below(ticks, target);
            if (beforeFirst(u, below)) return keys.getFirst().color;
            if (afterLast(u, below)) return keys.getLast().color;
            int j = segment(u, below);
            return mix(keys.get(j).color, keys.get(j + 1).color, eased(u, below));
        }
        String text(double ticks) { return text(ticks, false); }
        String text(double ticks, boolean target) {
            double u = progress(ticks, target);
            boolean below = below(ticks, target);
            if (afterLast(u, below)) return keys.getLast().text;
            int j = -1;
            for (int i = 0; i < keys.size(); i++) if (below ? keys.get(i).at < u : keys.get(i).at <= u) j = i;
            return keys.get(Math.max(j, 0)).text;
        }
        /**
         * Whether the value leaps at {@code ticks}: a step ending there arrives somewhere else than the value from then
         * on (a {@code step} or zero-length segment ends, text switches, a repeat wraps to a different start). The
         * client cannot interpolate a leap, so it is sent on its own with no interpolation.
         */
        boolean jumps(double ticks) {
            if (ticks <= 0 || repeat == Repeat.ONCE && ticks > duration) return false;
            return switch (property) {
                case COLOR -> color(ticks, true) != color(ticks, false);
                case CONTENT -> !text(ticks, true).equals(text(ticks, false));
                case OFFSET, SCALE, ROTATION, OPACITY, SIZE -> {
                    double[] a = vector(ticks, true), b = vector(ticks, false);
                    boolean apart = false;
                    for (int i = 0; i < a.length; i++) {
                        double gap = a[i] - b[i];
                        // Whole turns land on the same orientation.
                        if (property == Property.ROTATION) gap = Math.IEEEremainder(gap, 360);
                        apart |= Math.abs(gap) > 1e-6;
                    }
                    yield apart;
                }
            };
        }
        /** Ticks since the start of the next key or turn after {@code ticks}; infinity when none. */
        double nextBreak(double ticks) {
            if (finished(ticks)) return Double.POSITIVE_INFINITY;
            double cycle = cycle(), start = Math.floor(ticks / cycle) * cycle, local = ticks - start;
            double best = start + cycle;
            for (Key key : keys) {
                double forward = key.at * duration;
                if (forward > local + 1e-9) best = Math.min(best, start + forward);
                if (repeat == Repeat.BOUNCE) {
                    double back = 2.0 * duration - forward;
                    if (back > local + 1e-9) best = Math.min(best, start + back);
                }
            }
            if (repeat == Repeat.ONCE) best = Math.min(best, duration);
            return best;
        }
        /** Whether the value moves along a curve (not linear, not a step) at {@code ticks}. */
        boolean curved(double ticks) {
            Easing e = easing(segment(progress(ticks)));
            return !e.linear() && !e.step();
        }
    }

    /** Whole-menu motion: {@code duration} ticks eased from/to an offset in canvas units, a zoom and an opacity 0..1. */
    record Phase(int duration, Easing easing, double dx, double dy, double scaleX, double scaleY, double opacity) {
        Phase {
            if (duration < 1 || duration > MAX_TICKS) throw new IllegalArgumentException(Messages.tr("motion.phase-ticks", MAX_TICKS));
            if (!(scaleX > 0) || !(scaleY > 0)) throw new IllegalArgumentException(Messages.tr("motion.zoom"));
            if (opacity < 0 || opacity > 1) throw new IllegalArgumentException(Messages.tr("motion.alpha"));
        }
        boolean identity() { return dx == 0 && dy == 0 && scaleX == 1 && scaleY == 1 && opacity == 1; }
    }
    /** {@code enter} is the state the menu starts from, {@code leave} the state it ends in; either may be absent. */
    record Transition(String id, Phase enter, Phase leave) {}
    /** A page's {@code motion:}: its transition (or null) and its loops by ID. */
    record Motion(Transition transition, Map<String, Track> loops) {
        static final Motion NONE = new Motion(null, Map.of());
        Motion { loops = loops == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(loops)); }
    }

    /** A track resolved against one page: the indices of the visuals it moves. */
    record Bound(Track track, int[] slots) {}
    /** What a page plays: its transition and the tracks that start when it opens. */
    record Plan(Transition transition, List<Bound> opening) {
        static final Plan NONE = new Plan(null, List.of());
        boolean empty() { return transition == null && opening.isEmpty(); }
    }

    private Animations() {}

    /** The page's transition and its {@code start: open} loops. */
    static Plan plan(Layouts.Page page) {
        Motion motion = page.motion();
        if (motion.transition() == null && motion.loops().isEmpty()) return Plan.NONE;
        List<Bound> opening = new ArrayList<>();
        for (Track track : motion.loops().values()) if (track.start == Start.OPEN) opening.add(bind(page, track));
        return new Plan(motion.transition(), opening);
    }

    /** Indices of the page's visuals whose ID is {@code target} or lies below it. */
    static List<Integer> match(Layouts.Page page, String target) {
        List<Layouts.Visual> visuals = page.visuals();
        List<Integer> found = new ArrayList<>();
        for (int i = 0; i < visuals.size(); i++) {
            String id = visuals.get(i).id();
            if (id.equals(target) || id.startsWith(target + "/")) found.add(i);
        }
        return found;
    }
    /** {@code track} on {@code page}: every visual whose ID is the target or lies below it. A size becomes a zoom. */
    static Bound bind(Layouts.Page page, Track track) {
        List<Layouts.Visual> visuals = page.visuals();
        List<Integer> found = match(page, track.target);
        if (found.isEmpty())
            throw new IllegalArgumentException(Messages.tr("motion.no-element", page.id(), track.id, track.target));
        List<Integer> usable = found.stream().filter(i -> track.property.supports(visuals.get(i).kind())).toList();
        if (usable.isEmpty())
            throw new IllegalArgumentException(Messages.tr("motion.unsupported", page.id(), track.id, track.target,
                visuals.get(found.getFirst()).kind(), name(track.property)));
        if (track.property == Property.SIZE) {
            if (usable.size() > 1)
                throw new IllegalArgumentException(Messages.tr("motion.size-single", page.id(), track.id, track.target, usable.size()));
            Layouts.Visual visual = visuals.get(usable.getFirst());
            List<Key> keys = new ArrayList<>();
            for (Key key : track.keys) {
                double[] v = key.vector;
                keys.add(new Key(key.at, new double[]{v[0] < 0 ? 1 : clampScale(v[0] / visual.width()),
                    v[1] < 0 ? 1 : clampScale(v[1] / visual.height()), 1}, 0, "", key.easing));
            }
            Track zoom = new Track(track.id, track.target, Property.SCALE, track.duration, track.easing, track.repeat,
                track.start, keys);
            return new Bound(zoom, new int[]{usable.getFirst()});
        }
        return new Bound(track, usable.stream().mapToInt(Integer::intValue).toArray());
    }
    private static double clampScale(double factor) { return Math.max(.001, Math.min(100, factor)); }

    private static String name(Property property) {
        return switch (property) {
            case OFFSET -> "at";
            case SCALE -> "zoom";
            case ROTATION -> "turn";
            case OPACITY -> "alpha";
            case COLOR -> "color";
            case CONTENT -> "text";
            case SIZE -> "size";
        };
    }

    /** The {@code motion:} of a page, or {@link Motion#NONE}. */
    static Motion motion(ConfigurationSection page) {
        Object raw = page.get("motion");
        if (raw == null) return Motion.NONE;
        if (!(raw instanceof ConfigurationSection section)) throw new IllegalArgumentException(Messages.tr("layouts.object", "motion"));
        keys(section, MOTION);
        Phase enter = phase(section, "enter", "from", Easing.EASE_OUT);
        Phase leave = phase(section, "leave", "to", Easing.EASE_IN);
        Map<String, Track> loops = new LinkedHashMap<>();
        ConfigurationSection loopSection = section.contains("loops") ? object(section, "loops") : null;
        if (loopSection != null) for (String id : loopSection.getKeys(false)) {
            Layouts.checkId(id);
            try { loops.put(id, loop(id, object(loopSection, id))); }
            catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(Messages.tr("motion.loop", id, error.getMessage()), error);
            }
        }
        return new Motion(enter == null && leave == null ? null : new Transition("motion", enter, leave), loops);
    }

    /** Every loop binds on the page and every {@code play:}/{@code stop:} of its controls names one of its loops. */
    static void check(Layouts.Page page) {
        for (Track track : page.motion().loops().values()) bind(page, track);
        for (Layouts.Control control : page.controls())
            for (String action : Stream.concat(control.actions().stream(), control.doubleActions().stream()).toList()) {
                if (!action.startsWith("play:") && !action.startsWith("stop:")) continue;
                String name = Layouts.argument(action);
                if (name.contains("{")) continue;
                if (!page.motion().loops().containsKey(name))
                    throw new IllegalArgumentException(Messages.tr("motion.no-loop", page.id(), control.id(), name));
            }
    }

    private static Phase phase(ConfigurationSection motion, String key, String shapeKey, Easing fallback) {
        if (!motion.contains(key)) return null;
        ConfigurationSection section = object(motion, key);
        keys(section, Set.of("ticks", "curve", shapeKey));
        try {
            ConfigurationSection shape = section.contains(shapeKey) ? object(section, shapeKey) : null;
            if (shape != null) keys(shape, SHAPE);
            double[] at = shape != null && shape.contains("at") ? pair(shape.get("at"), "at", -2000, 2000) : new double[]{0, 0};
            double[] zoom = new double[]{1, 1};
            if (shape != null && shape.contains("zoom")) {
                Object raw = shape.get("zoom");
                zoom = raw instanceof Number ? new double[]{range(raw, "zoom", .001, 100), range(raw, "zoom", .001, 100)}
                    : pair(raw, "zoom", .001, 100);
            }
            double alpha = shape != null && shape.contains("alpha") ? range(shape.get("alpha"), "alpha", 0, 255) / 255 : 1;
            return new Phase(section.contains("ticks") ? whole(section.get("ticks"), "ticks") : 8,
                section.contains("curve") ? Easing.parse(section.get("curve")) : fallback, at[0], at[1], zoom[0], zoom[1], alpha);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(Messages.tr("motion.phase", key, error.getMessage()), error);
        }
    }

    private static Track loop(String id, ConfigurationSection section) {
        keys(section, LOOP);
        String element = section.getString("element", "");
        if (element.isBlank()) throw new IllegalArgumentException(Messages.tr("motion.element"));
        String property = null;
        for (String name : PROPERTIES) if (section.contains(name)) {
            if (property != null) throw new IllegalArgumentException(Messages.tr("motion.one-property", String.join(", ", PROPERTIES)));
            property = name;
        }
        if (property == null) throw new IllegalArgumentException(Messages.tr("motion.one-property", String.join(", ", PROPERTIES)));
        TreeMap<Integer, Object> keys = ticks(section.get(property));
        if (keys.size() < 2) throw new IllegalArgumentException(Messages.tr("motion.two-keys", id));
        int duration = keys.lastKey();
        if (duration < 1) throw new IllegalArgumentException(Messages.tr("motion.ticks", id, MAX_TICKS));
        return track(id, element, property, keys, section.get("curve"), section.get("curves"), duration,
            Repeat.of(section.getString("repeat", "once")), Start.of(section.getString("start", "open")));
    }

    /**
     * A track over {@code duration} ticks from tick-keyed values of {@code property}; {@code curve} is the default curve
     * (linear when absent), {@code curves} overrides it per key tick for the segment that starts there.
     */
    static Track track(String id, String element, String property, TreeMap<Integer, Object> ticks, Object curve,
                       Object curves, int duration, Repeat repeat, Start start) {
        if (!PROPERTIES.contains(property))
            throw new IllegalArgumentException(Messages.tr("motion.property", property, String.join(", ", PROPERTIES)));
        boolean shown = property.equals("shown");
        Easing easing = curve == null || shown ? Easing.LINEAR : Easing.parse(curve);
        Map<Integer, Easing> segment = new LinkedHashMap<>();
        if (curves != null) for (var entry : ticks(curves).entrySet()) {
            if (!ticks.containsKey(entry.getKey()))
                throw new IllegalArgumentException(Messages.tr("motion.curves-key", entry.getKey()));
            segment.put(entry.getKey(), Easing.parse(entry.getValue()));
        }
        Property kind = switch (property) {
            case "at" -> Property.OFFSET;
            case "zoom" -> Property.SCALE;
            case "turn" -> Property.ROTATION;
            case "alpha", "shown" -> Property.OPACITY;
            case "color" -> Property.COLOR;
            case "text" -> Property.CONTENT;
            default -> Property.SIZE;
        };
        List<Key> keys = new ArrayList<>();
        for (var entry : ticks.entrySet()) {
            if (entry.getKey() > duration) throw new IllegalArgumentException(Messages.tr("motion.key-range", entry.getKey(), duration));
            double at = (double) entry.getKey() / duration;
            Easing own = shown ? Easing.STEP : segment.get(entry.getKey());
            keys.add(key(property, at, entry.getValue(), own));
        }
        if (keys.size() == 1) keys.add(new Key(1, keys.getFirst().vector(), keys.getFirst().color(), keys.getFirst().text(), null));
        return new Track(id, element, kind, duration, easing, repeat, start, keys);
    }

    /** {@code {tick: value}} with whole ticks 0..{@link #MAX_TICKS}, in tick order. */
    static TreeMap<Integer, Object> ticks(Object raw) {
        Map<?, ?> map = raw instanceof ConfigurationSection section ? section.getValues(false)
            : raw instanceof Map<?, ?> m ? m : null;
        if (map == null || map.isEmpty()) throw new IllegalArgumentException(Messages.tr("motion.keys"));
        TreeMap<Integer, Object> result = new TreeMap<>();
        for (var entry : map.entrySet()) {
            Object key = entry.getKey();
            int tick;
            if (key instanceof Integer || key instanceof Long) tick = ((Number) key).intValue();
            else if (key instanceof String text && text.matches("\\d{1,5}")) tick = Integer.parseInt(text);
            else throw new IllegalArgumentException(Messages.tr("motion.tick", key));
            // A key such as 2.5 splits into a nested section in Bukkit YAML: it is not a whole tick either.
            if (entry.getValue() instanceof ConfigurationSection || entry.getValue() instanceof Map<?, ?>)
                throw new IllegalArgumentException(Messages.tr("motion.tick", key));
            if (tick < 0 || tick > MAX_TICKS) throw new IllegalArgumentException(Messages.tr("motion.tick", key));
            result.put(tick, entry.getValue());
        }
        return result;
    }

    private static Key key(String property, double at, Object value, Easing easing) {
        if (value == null) throw new IllegalArgumentException(Messages.tr("motion.value", property));
        return switch (property) {
            case "at" -> {
                double[] p = pair(value, "at", -2000, 2000);
                yield new Key(at, new double[]{p[0], p[1], 0}, 0, "", easing);
            }
            case "zoom" -> {
                double[] v;
                if (value instanceof Number) { double n = range(value, "zoom", 0, 100); v = new double[]{n, n, n}; }
                else if (value instanceof List<?> list && list.size() == 2) { double[] p = pair(value, "zoom", 0, 100); v = new double[]{p[0], p[1], 1}; }
                else v = numbers(value, "zoom", 3, 0, 100);
                // A display cannot be scaled to nothing; zero reads as the smallest scale.
                for (int i = 0; i < v.length; i++) v[i] = clampScale(v[i]);
                yield new Key(at, v, 0, "", easing);
            }
            case "turn" -> new Key(at, numbers(value, "turn", 3, -36000, 36000), 0, "", easing);
            case "alpha" -> new Key(at, new double[]{range(value, "alpha", 0, 255) / 255}, 0, "", easing);
            case "shown" -> {
                if (!(value instanceof Boolean flag)) throw new IllegalArgumentException(Messages.tr("motion.shown"));
                yield new Key(at, new double[]{flag ? 1 : 0}, 0, "", easing);
            }
            case "color" -> {
                if (!(value instanceof String text) || !text.matches("#[0-9A-Fa-f]{6}"))
                    throw new IllegalArgumentException(Messages.tr("motion.color"));
                yield new Key(at, new double[0], Integer.parseInt(text.substring(1), 16), "", easing);
            }
            case "text" -> {
                if (value instanceof List<?> || value instanceof Map<?, ?> || value instanceof ConfigurationSection)
                    throw new IllegalArgumentException(Messages.tr("motion.text"));
                yield new Key(at, new double[0], 0, String.valueOf(value), easing);
            }
            default -> {
                if (!(value instanceof List<?> list) || list.size() != 2) throw new IllegalArgumentException(Messages.tr("layouts.pair", "size", 2));
                double[] v = new double[2];
                for (int i = 0; i < 2; i++)
                    v[i] = "auto".equals(list.get(i)) ? -1 : range(list.get(i), "size", .01, 2048);
                yield new Key(at, v, 0, "", easing);
            }
        };
    }

    private static double[] pair(Object raw, String name, double min, double max) { return numbers(raw, name, 2, min, max); }
    private static double[] numbers(Object raw, String name, int count, double min, double max) {
        if (!(raw instanceof List<?> list) || list.size() != count) throw new IllegalArgumentException(Messages.tr("layouts.pair", name, count));
        double[] result = new double[count];
        for (int i = 0; i < count; i++) result[i] = range(list.get(i), name, min, max);
        return result;
    }
    private static double range(Object raw, String name, double min, double max) {
        if (!(raw instanceof Number number) || !Double.isFinite(number.doubleValue())
            || number.doubleValue() < min || number.doubleValue() > max)
            throw new IllegalArgumentException(Messages.tr("layouts.range", name, min, max));
        return number.doubleValue();
    }
    static int whole(Object raw, String name) {
        if (!(raw instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue()))
            throw new IllegalArgumentException(Messages.tr("layouts.whole", name));
        return number.intValue();
    }
    private static ConfigurationSection object(ConfigurationSection parent, String key) {
        ConfigurationSection section = parent.getConfigurationSection(key);
        if (section == null) throw new IllegalArgumentException(Messages.tr("layouts.object", key));
        return section;
    }
    private static void keys(ConfigurationSection source, Set<String> allowed) {
        for (String key : source.getKeys(false))
            if (!allowed.contains(key)) throw new IllegalArgumentException(Messages.tr("layouts.unknown-key", source.getCurrentPath(), key));
    }

    static int mix(int from, int to, double t) {
        int r = (int) Math.round(((from >> 16) & 255) + (((to >> 16) & 255) - ((from >> 16) & 255)) * t);
        int g = (int) Math.round(((from >> 8) & 255) + (((to >> 8) & 255) - ((from >> 8) & 255)) * t);
        int b = (int) Math.round((from & 255) + ((to & 255) - (from & 255)) * t);
        return (r << 16) | (g << 8) | b;
    }
}

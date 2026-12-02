package dev.lumamenu;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Timelines from {@code timelines/<id>.yml}: {@code ticks} long, played over the layout page named by {@code page}.
 * Playing one opens that page like a menu (the player can leave it with its close control or Esc) and starts every
 * channel at once; it ends by closing the menu unless {@code after: stay} (or {@code repeat: true}, which plays the
 * signals again every turn). Moving to another page ends the timeline and leaves that page open.
 *
 * <p>A channel sets one property ({@code set}, see {@link Animations}) of one element from tick-keyed values.
 * {@code signals} maps ticks to lists of {@code sound: id[-volume[-pitch]]}, {@code console: command} ({@code {player}}
 * is the viewer) and {@code say: text}; they never close the menu.
 */
final class Timelines {
    static final Registry EMPTY = new Registry(Map.of());
    private static final Set<String> ROOT = Set.of("format", "page", "ticks", "repeat", "after", "permission", "channels",
        "signals");
    private static final Set<String> CHANNEL = Set.of("element", "set", "keys", "curve", "curves");

    /** {@code kind} is sound, console or say; {@code tick} counts from the start of the turn. */
    record Signal(int tick, String kind, String text) {}

    static final class Timeline {
        final String id, page, permission;
        final int ticks;
        final boolean repeat, stay;
        final List<Animations.Track> channels;
        final List<Signal> signals;
        private final Map<String, Animations.Plan> plans = new ConcurrentHashMap<>();

        Timeline(String id, String page, String permission, int ticks, boolean repeat, boolean stay,
                 List<Animations.Track> channels, List<Signal> signals) {
            this.id = id;
            this.page = page;
            this.permission = permission;
            this.ticks = ticks;
            this.repeat = repeat;
            this.stay = stay;
            this.channels = List.copyOf(channels);
            this.signals = List.copyOf(signals);
        }

        /** The channels resolved on the page: they all start when it opens. */
        Animations.Plan plan(Layouts.Page page) {
            return plans.computeIfAbsent(page.id(), id -> {
                List<Animations.Bound> bound = new ArrayList<>();
                for (Animations.Track track : channels) bound.add(Animations.bind(page, track));
                return new Animations.Plan(null, bound);
            });
        }
    }

    static final class Registry {
        final Map<String, Timeline> timelines;
        Registry(Map<String, Timeline> timelines) { this.timelines = Collections.unmodifiableMap(new LinkedHashMap<>(timelines)); }
    }

    private Timelines() {}

    /** {@code plugins/LumaMenu/timelines/}, beside the layouts. */
    static Path directory(Path layouts) { return layouts.toAbsolutePath().resolveSibling("timelines"); }

    static Registry load(Path directory, Map<String, Layouts.Page> pages) throws IOException, InvalidConfigurationException {
        if (!Files.isDirectory(directory)) return EMPTY;
        Map<String, Timeline> timelines = new LinkedHashMap<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path path : files.filter(p -> p.toString().endsWith(".yml")).sorted().toList()) {
                String id = path.getFileName().toString().replaceFirst("\\.yml$", "");
                YamlConfiguration yaml = new YamlConfiguration();
                yaml.load(path.toFile());
                try { timelines.put(id, parse(id, yaml)); }
                catch (IllegalArgumentException error) {
                    throw new IllegalArgumentException(Messages.tr("timelines.file", path.getFileName(), error.getMessage()), error);
                }
            }
        }
        return validate(new Registry(timelines), pages);
    }

    static Registry validate(Registry registry, Map<String, Layouts.Page> pages) {
        for (Timeline timeline : registry.timelines.values()) {
            Layouts.Page page = pages.get(timeline.page);
            if (page == null) throw new IllegalArgumentException(Messages.tr("timelines.no-page", timeline.id, timeline.page));
            try { timeline.plan(page); }
            catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(Messages.tr("timelines.file", timeline.id, error.getMessage()), error);
            }
        }
        return registry;
    }

    static Timeline parse(String id, ConfigurationSection root) {
        Layouts.checkId(id);
        for (String key : root.getKeys(false))
            if (!ROOT.contains(key)) throw new IllegalArgumentException(Messages.tr("timelines.key", key));
        if (!Integer.valueOf(1).equals(root.get("format"))) throw new IllegalArgumentException(Messages.tr("timelines.format"));
        String page = root.getString("page", "");
        if (page.isBlank()) throw new IllegalArgumentException(Messages.tr("timelines.page"));
        if (!root.contains("ticks")) throw new IllegalArgumentException(Messages.tr("timelines.ticks", Animations.MAX_TICKS));
        int ticks = Animations.whole(root.get("ticks"), "ticks");
        if (ticks < 1 || ticks > Animations.MAX_TICKS) throw new IllegalArgumentException(Messages.tr("timelines.ticks", Animations.MAX_TICKS));
        Object repeatRaw = root.get("repeat", false);
        if (!(repeatRaw instanceof Boolean repeat)) throw new IllegalArgumentException(Messages.tr("timelines.repeat"));
        String after = root.getString("after", repeat ? "stay" : "close");
        if (!after.equals("close") && !after.equals("stay")) throw new IllegalArgumentException(Messages.tr("timelines.after"));
        List<Animations.Track> channels = new ArrayList<>();
        int number = 0;
        for (Map<?, ?> map : root.getMapList("channels")) {
            for (Object key : map.keySet()) if (!CHANNEL.contains(String.valueOf(key)))
                throw new IllegalArgumentException(Messages.tr("timelines.channel-key", key));
            String element = map.get("element") == null ? "" : String.valueOf(map.get("element"));
            String set = map.get("set") == null ? "" : String.valueOf(map.get("set"));
            if (element.isBlank()) throw new IllegalArgumentException(Messages.tr("motion.element"));
            try {
                channels.add(Animations.track(id + "#" + number++, element, set, Animations.ticks(map.get("keys")),
                    map.get("curve"), map.get("curves"), ticks, repeat ? Animations.Repeat.FOREVER : Animations.Repeat.ONCE,
                    Animations.Start.OPEN));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(Messages.tr("timelines.channel", element, set, error.getMessage()), error);
            }
        }
        List<Signal> signals = new ArrayList<>();
        if (root.contains("signals")) for (var entry : Animations.ticks(root.get("signals")).entrySet()) {
            int tick = entry.getKey();
            // A repeating timeline starts its next turn at its last tick: a signal there would be the next turn's tick 0.
            if (repeat ? tick >= ticks : tick > ticks) throw new IllegalArgumentException(Messages.tr("timelines.signal-tick", tick, ticks));
            List<?> list = entry.getValue() instanceof List<?> l ? l : List.of(entry.getValue());
            for (Object item : list) signals.add(signal(tick, String.valueOf(item)));
        }
        return new Timeline(id, page, root.getString("permission", ""), ticks, repeat, after.equals("stay"), channels, signals);
    }

    private static Signal signal(int tick, String raw) {
        int colon = raw.indexOf(':');
        String kind = colon < 0 ? "" : raw.substring(0, colon).strip(), text = colon < 0 ? "" : raw.substring(colon + 1).strip();
        if (!Set.of("sound", "console", "say").contains(kind)) throw new IllegalArgumentException(Messages.tr("timelines.signal", raw));
        if (text.isEmpty()) throw new IllegalArgumentException(Messages.tr("timelines.signal", raw));
        if (kind.equals("sound")) {
            MenuEngine.Sound sound = MenuEngine.Sound.parse(text);
            if (sound.volume() > 10 || sound.pitch() < .5 || sound.pitch() > 2)
                throw new IllegalArgumentException(Messages.tr("timelines.sound", raw));
        }
        return new Signal(tick, kind, text);
    }
}

package dev.lumamenu;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Layout files ({@code format: 4}), compiled only on reload. An element names its kind as its own key; {@code at} is
 * measured from the top-left of the page's {@code area}, which is centred in the fixed Dialog body. All stored
 * positions use the Dialog's top-left origin.
 */
final class Layouts {
    static final int FORMAT = 4;
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Set<String> ROOT = Set.of("format", "id", "title", "permission",
        "look-down", "corner-close", "on-open", "on-close", "area", "pages", "data", "session",
        "collections", "entries", "messages", "samples", "characters", "forms", "close-with-escape",
        "theme", "reach-up", "cinematic");
    private static final Set<String> PAGE = Set.of("title", "permission", "look-down", "corner-close", "on-open",
        "on-close", "area", "elements", "grids", "close-with-escape", "reach-up", "cinematic", "motion");
    /** reach-up: click areas may extend this far above the canvas, onto rows only taller screens give the body. */
    static final int MAX_REACH = 90;
    static final Set<String> EVENT_ACTIONS = Set.of("say", "sound");
    /** Single-click actions wait this long for a second click when a control also declares double actions. */
    static final int DOUBLE_CLICK_TICKS = 6;
    /** Element kinds; each element has exactly one of these keys, whose value is the kind's main value. */
    static final Set<String> ELEMENT_KINDS = Set.of("text", "button", "tab", "item", "block", "image", "rect", "frame",
        "line", "panel", "card", "badge", "bar", "group", "grid");
    private static final Set<String> ELEMENT;
    static {
        Set<String> keys = new HashSet<>(ELEMENT_KINDS);
        keys.addAll(Set.of("at", "layer", "size", "zoom", "turn", "stretch", "bounds", "hidden", "show-if", "click",
            "double-click", "hint", "passive", "permission", "color", "font-size", "align", "wrap", "lines", "alpha",
            "font", "look", "tone", "selected", "icon", "icon-size", "header", "model", "profile", "tints", "dim",
            "tintable", "thickness"));
        ELEMENT = Set.copyOf(keys);
    }
    /** Kinds drawn from the file's theme ({@link Themes}); a {@code button} joins them with {@code look: theme}. */
    static final Set<String> THEMED = Set.of("panel", "card", "tab", "badge", "bar");
    /** {@code plane}: TextDisplay background; {@code image}: flat model of a vanilla texture; {@code glyph}: a font picture. */
    static final Set<String> KINDS = Set.of("text", "plane", "image", "glyph", "item", "block");
    /** Kinds drawn by ItemDisplay, whose faces darken with the world's directional light (see look-down). */
    static final Set<String> ITEM_DISPLAYS = Set.of("image", "item", "block");
    /** Always available to {@code {name}} templates, besides state keys and API values. */
    static final Set<String> BUILT_INS = Set.of("player", "uuid", "server", "page", "theme");
    static final Set<String> VARIABLE_TYPES = Set.of("papi", "skript", "session", "literal", "external");
    private static final Pattern TOKEN = Pattern.compile("\\{([^{}]+)}");
    private static final Pattern VARIABLE = Pattern.compile("[A-Za-z0-9_:-]+");

    /** A catalog entry for grids ({@code entries}): one icon source at most, actions on click. */
    record Entry(String label, String image, String model, List<String> actions, List<String> tooltip) {
        Entry {
            Objects.requireNonNull(label);
            Objects.requireNonNull(image);
            Objects.requireNonNull(model);
            actions = List.copyOf(actions);
            tooltip = List.copyOf(tooltip);
        }
    }
    /**
     * {@code collections}: {@code external} lists come from the API; the others are a Skript list read after calling
     * {@code load(player)} and written through {@code write(player, ids, token)} while {@code editState} is true.
     * Variable names may contain {@code {uuid}}/{@code {player}}.
     */
    record Collection(boolean external, String load, String list, String status, String loading, String ready,
                      String write, String token, String result, int capacity, int timeout, String empty,
                      String editState, List<String> saved) {
        Collection { saved = saved == null ? List.of() : List.copyOf(saved); }
    }
    /**
     * {@code forms}, shown as one native input Dialog ({@link MenuEngine.Input} sizes each box from its
     * limit); {@code submit} and {@code cancel} label its two buttons. Texts may hold variables, expanded when it opens.
     */
    record Form(String title, String submit, String cancel, List<Field> fields) {
        Form {
            Objects.requireNonNull(title);
            Objects.requireNonNull(submit);
            Objects.requireNonNull(cancel);
            fields = List.copyOf(fields);
            if (fields.isEmpty()) throw new IllegalArgumentException(Messages.tr("layouts.110"));
        }
    }
    record Field(String key, String label, String initial, int maxLength) {
        Field {
            Objects.requireNonNull(key);
            Objects.requireNonNull(label);
            Objects.requireNonNull(initial);
            if (maxLength < 1 || maxLength > MenuEngine.MAX_INPUT)
                throw new IllegalArgumentException(Messages.tr("layouts.109", MenuEngine.MAX_INPUT));
        }
    }
    /** A grid of entry slots; {@code items} is a fixed list, otherwise the collection's current list is shown. */
    record Grid(String id, String collection, List<String> items, int slots, String emptyLabel,
                List<String> emptyActions, String unknownLabel) {
        Grid {
            items = items == null ? null : List.copyOf(items);
            emptyActions = List.copyOf(emptyActions);
        }
        static String key(String grid, int slot, String field) { return "grid:" + grid + ":" + slot + ":" + field; }
    }
    /**
     * A {@code data} entry: evaluated at every presentation, never stored. {@code source} is a PAPI text, a Skript
     * variable name ({@code {uuid}}/{@code {player}} replaced), a session key, a literal template or an API value key;
     * the result passes through {@code values} (unmapped results become {@code fallback}) and is shortened to
     * {@code maxLength} numbers when positive.
     */
    record Variable(String type, String source, String fallback, int maxLength, Map<String, String> values) {
        Variable {
            if (!VARIABLE_TYPES.contains(type)) throw new IllegalArgumentException(Messages.tr("layouts.108", type));
            Objects.requireNonNull(source);
            Objects.requireNonNull(fallback);
            values = values == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }
    }

    record Visual(String id, String kind, double x, double y, double z,
                  double width, double height, double size, int color, String content,
                  String source, String itemModel, double rx, double ry, double rz,
                  double bx, double by, double bz, List<Transforms.Step> transforms, TextLayout.Format text,
                  CraftEngineImages.Glyph glyph, List<String> visibleIf, boolean inventoryPose, String colorSource,
                  String fillSource, boolean dim) {
        Visual {
            if (id == null || !KINDS.contains(kind) || !finite(x, y, z, width, height, size, rx, ry, rz, bx, by, bz)
                || width <= 0 || height <= 0 || size <= 0 || bx <= 0 || by <= 0 || bz <= 0)
                throw new IllegalArgumentException(Messages.tr("layouts.107"));
            Objects.requireNonNull(content);
            Objects.requireNonNull(source);
            Objects.requireNonNull(itemModel);
            transforms = transforms == null ? List.of() : List.copyOf(transforms);
            // Caches written before text formats store none.
            text = text == null ? TextLayout.Format.DEFAULT : text;
            if (kind.equals("glyph") != (glyph != null)) throw new IllegalArgumentException(Messages.tr("layouts.106"));
            // Caches written before visible-if have no conditions.
            visibleIf = visibleIf == null ? List.of() : List.copyOf(visibleIf);
            // Caches written before color variables have none; {@code color} is then the fixed color.
            colorSource = colorSource == null ? "" : colorSource;
            // Caches written before bars have none; a plane with one is drawn this fraction wide from its left edge.
            fillSource = fillSource == null ? "" : fillSource;
            if (!fillSource.isEmpty() && !kind.equals("plane")) throw new IllegalArgumentException(Messages.tr("layouts.105"));
            if (dim && !kind.equals("item") && !kind.equals("block") && !kind.equals("glyph"))
                throw new IllegalArgumentException(Messages.tr("layouts.104"));
        }
        Visual(String id, String kind, double x, double y, double z,
               double width, double height, double size, int color, String content,
               String source, String itemModel, double rx, double ry, double rz,
               double bx, double by, double bz, List<Transforms.Step> transforms, TextLayout.Format text,
               CraftEngineImages.Glyph glyph, List<String> visibleIf, boolean inventoryPose, String colorSource) {
            this(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, text, glyph, visibleIf, inventoryPose, colorSource, "", false);
        }
        Visual(String id, String kind, double x, double y, double z,
               double width, double height, double size, int color, String content,
               String source, String itemModel, double rx, double ry, double rz,
               double bx, double by, double bz, List<Transforms.Step> transforms, TextLayout.Format text,
               CraftEngineImages.Glyph glyph, List<String> visibleIf) {
            this(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, text, glyph, visibleIf, false, "");
        }
        Visual(String id, String kind, double x, double y, double z,
               double width, double height, double size, int color, String content,
               String source, String itemModel, double rx, double ry, double rz,
               double bx, double by, double bz, List<Transforms.Step> transforms, TextLayout.Format text,
               CraftEngineImages.Glyph glyph) {
            this(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, text, glyph, null);
        }
        Visual(String id, String kind, double x, double y, double z,
               double width, double height, double size, int color, String content,
               String source, String itemModel, double rx, double ry, double rz,
               double bx, double by, double bz, List<Transforms.Step> transforms, TextLayout.Format text) {
            this(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, text, null);
        }
        Visual(String id, String kind, double x, double y, double z,
               double width, double height, double size, int color, String content,
               String source, String itemModel, double rx, double ry, double rz,
               double bx, double by, double bz, List<Transforms.Step> transforms) {
            this(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, null);
        }
        Visual(String id, String kind, double x, double y, double z,
               double width, double height, double size, int color, String content,
               String source, String itemModel, double rx, double ry, double rz,
               double bx, double by, double bz) {
            this(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, List.of());
        }
        Visual transformed(Transforms.Step step) {
            List<Transforms.Step> next = new ArrayList<>();
            next.add(step);
            next.addAll(transforms);
            return new Visual(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, next, text, glyph, visibleIf, inventoryPose, colorSource, fillSource, dim);
        }
        /** Item models drawn as in the inventory (26.3 GUI display context) because the layout gave no rotation. */
        Visual inInventoryPose() {
            return new Visual(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, text, glyph, visibleIf, true, colorSource, fillSource, dim);
        }
        /** Color taken at presentation from {@code template} ({@code '#RRGGBB'} after variables); {@code color} if invalid. */
        Visual colored(String template) {
            return new Visual(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, text, glyph, visibleIf, inventoryPose, template, fillSource, dim);
        }
        /** Width taken at presentation as {@code template}'s fraction (0..1, {@code a/b} or {@code n%}) of the full width. */
        Visual filled(String template) {
            return new Visual(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, text, glyph, visibleIf, inventoryPose, colorSource, template, dim);
        }
        Visual shifted(double dx, double dy) {
            return new Visual(id, kind, x + dx, y + dy, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, text, glyph, visibleIf, inventoryPose, colorSource, fillSource, dim);
        }
        /** Item or block drawn without light, nearly black (e.g. something the player does not own yet). */
        Visual dimmed() {
            return new Visual(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, text, glyph, visibleIf, inventoryPose, colorSource, fillSource, true);
        }
        /** Shown only while every condition expands to {@code true}; outer conditions come first. */
        Visual when(String condition) {
            List<String> next = new ArrayList<>();
            next.add(condition);
            next.addAll(visibleIf);
            return new Visual(id, kind, x, y, z, width, height, size, color, content, source, itemModel,
                rx, ry, rz, bx, by, bz, transforms, text, glyph, next, inventoryPose, colorSource, fillSource, dim);
        }
    }
    /** {@code actions} run immediately unless {@code doubleActions} exist; then they are the delayed single click. */
    record Control(String id, Calibration.Box box, double z, String permission,
                   String tooltip, boolean clickable, List<String> actions, Visual geometry,
                   List<String> doubleActions, List<String> visibleIf) {
        Control {
            Objects.requireNonNull(id);
            Objects.requireNonNull(box);
            Objects.requireNonNull(permission);
            Objects.requireNonNull(tooltip);
            if (!Double.isFinite(z)) throw new IllegalArgumentException(Messages.tr("layouts.103"));
            actions = List.copyOf(actions);
            actions.forEach(Layouts::validateAction);
            // Caches written before gestures have no double list.
            doubleActions = doubleActions == null ? List.of() : List.copyOf(doubleActions);
            doubleActions.forEach(Layouts::validateAction);
            visibleIf = visibleIf == null ? List.of() : List.copyOf(visibleIf);
        }
        Control(String id, Calibration.Box box, double z, String permission,
                String tooltip, boolean clickable, List<String> actions, Visual geometry,
                List<String> doubleActions) {
            this(id, box, z, permission, tooltip, clickable, actions, geometry, doubleActions, null);
        }
        Control(String id, Calibration.Box box, double z, String permission,
                String tooltip, boolean clickable, List<String> actions, Visual geometry) {
            this(id, box, z, permission, tooltip, clickable, actions, geometry, List.of());
        }
        Control(String id, Calibration.Box box, double z, String permission,
                String tooltip, boolean clickable, List<String> actions) {
            this(id, box, z, permission, tooltip, clickable, actions, null, List.of());
        }
        Control when(String condition) {
            List<String> next = new ArrayList<>();
            next.add(condition);
            next.addAll(visibleIf);
            return new Control(id, box, z, permission, tooltip, clickable, actions, geometry, doubleActions, next);
        }
        Control shifted(int dx, int dy) {
            return new Control(id, new Calibration.Box(box.x() + dx, box.y() + dy, box.width(), box.height()), z,
                permission, tooltip, clickable, actions, geometry, doubleActions, visibleIf);
        }
        boolean gesture() { return !doubleActions.isEmpty(); }
        boolean acts() { return !actions.isEmpty() || gesture(); }
    }
    /** {@code click}, and {@code double-click}; with a double-click list the click list waits for a second click. */
    record Gestures(List<String> first, List<String> doubled) {
        boolean acts() { return !first.isEmpty() || !doubled.isEmpty(); }
    }
    /**
     * An element whose {@code at} names variables. It is compiled at offset 0; when shown, its displays and click
     * areas move by the expanded number times {@code fx/fy} canvas units (unparsable values count as 0).
     */
    record Move(String x, String y, double fx, double fy, Set<String> visuals, Set<String> controls) {
        Move {
            x = x == null ? "" : x;
            y = y == null ? "" : y;
            visuals = Set.copyOf(visuals);
            controls = Set.copyOf(controls);
        }
    }
    record Region(Calibration.Box box, int control) {
        Region {
            Objects.requireNonNull(box);
            if (control < 0) throw new IllegalArgumentException(Messages.tr("layouts.102"));
        }
    }
    record Page(String id, String title, String permission, List<Visual> visuals,
                List<Control> controls, List<Region> regions, List<HitSurface.Patch> surface,
                int surfaceOriginX, int surfaceOriginY, int surfaceWidth, int surfaceHeight,
                int surfaceRows, int surfaceAdvance, int bodyWidth, HitSurface.Chrome chrome,
                boolean lookDown, Boolean cornerClose, List<String> openEvents, List<String> closeEvents,
                String file, Map<String, Variable> variables, Map<String, String> state,
                List<Grid> grids, Map<String, Entry> entries, Map<String, Collection> collections,
                Map<String, String> messages, List<Move> moves, Map<String, Form> forms, Boolean escape,
                Cinematic cinematic, Animations.Motion motion) {
        Page {
            motion = motion == null ? Animations.Motion.NONE : motion;
            // Caches written before chat forms have none.
            forms = forms == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(forms));
            // Caches written before offset variables have no moves.
            moves = moves == null ? List.of() : List.copyOf(moves);
            // A theme copy is its layout page's ID plus "~theme" (see Themes.variant).
            checkId(Themes.base(id));
            if (!id.equals(Themes.base(id))) checkId(id.substring(Themes.base(id).length() + 1));
            Objects.requireNonNull(title);
            Objects.requireNonNull(permission);
            visuals = List.copyOf(visuals);
            controls = List.copyOf(controls);
            // Caches written before page events have none.
            openEvents = openEvents == null ? List.of() : List.copyOf(openEvents);
            closeEvents = closeEvents == null ? List.of() : List.copyOf(closeEvents);
            // Caches written before templates have no variables or state; declaration order matters.
            variables = variables == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(variables));
            state = state == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(state));
            grids = grids == null ? List.of() : List.copyOf(grids);
            entries = entries == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(entries));
            collections = collections == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(collections));
            messages = messages == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(messages));
            regions = List.copyOf(regions);
            surface = List.copyOf(surface);
            // Missing dimensions use the current fixed Dialog surface.
            if (surfaceWidth == 0) surfaceWidth = 452;
            if (surfaceHeight == 0) surfaceHeight = Calibration.HEIGHT;
            if (surfaceRows == 0) surfaceRows = HitSurface.ROWS;
            if (surfaceAdvance == 0) surfaceAdvance = HitSurface.ADVANCE;
            if (bodyWidth == 0) bodyWidth = HitSurface.BODY_WIDTH;
            if (chrome == null)
                chrome = HitSurface.chrome(regions, surfaceOriginX, surfaceOriginY, surfaceWidth, surfaceRows);
            if (visuals.size() > 256 || controls.size() > 6000)
                throw new IllegalArgumentException(Messages.tr("layouts.101", id));
            for (Region region : regions)
                if (region.control >= controls.size()) throw new IllegalArgumentException(Messages.tr("layouts.100"));
            for (HitSurface.Patch patch : surface)
                if (patch.control() >= controls.size()) throw new IllegalArgumentException(Messages.tr("layouts.099"));
        }
        Page(String id, String title, String permission, List<Visual> visuals,
             List<Control> controls, List<Region> regions, List<HitSurface.Patch> surface,
             int surfaceOriginX, int surfaceOriginY, int surfaceWidth, int surfaceHeight,
             int surfaceRows, int surfaceAdvance, int bodyWidth, HitSurface.Chrome chrome, boolean lookDown) {
            this(id, title, permission, visuals, controls, regions, surface, surfaceOriginX, surfaceOriginY,
                surfaceWidth, surfaceHeight, surfaceRows, surfaceAdvance, bodyWidth, chrome, lookDown,
                null, null, null, null);
        }
        Page(String id, String title, String permission, List<Visual> visuals,
             List<Control> controls, List<Region> regions, List<HitSurface.Patch> surface,
             int surfaceOriginX, int surfaceOriginY, int surfaceWidth, int surfaceHeight,
             int surfaceRows, int surfaceAdvance, int bodyWidth, HitSurface.Chrome chrome,
             boolean lookDown, Boolean cornerClose, List<String> openEvents, List<String> closeEvents, String file) {
            this(id, title, permission, visuals, controls, regions, surface, surfaceOriginX, surfaceOriginY,
                surfaceWidth, surfaceHeight, surfaceRows, surfaceAdvance, bodyWidth, chrome, lookDown,
                cornerClose, openEvents, closeEvents, file, null, null, null, null, null, null, null, null, null, null, null);
        }
        String message(String key) { return messages.getOrDefault(key, key); }
        /**
         * {@code close-with-escape}: Esc may close the corner-× Dialog (noticed when a movement key is next pressed).
         * Unset on the page and its layout file: the server's {@code close-with-escape} setting.
         */
        boolean closeWithEscape(boolean fallback) { return escape == null ? fallback : escape; }
        /** Canvas shift of every move (x, y pairs) for the given expansion; null when nothing moves. */
        double[] shifts(java.util.function.UnaryOperator<String> values) {
            if (moves.isEmpty()) return null;
            double[] result = new double[moves.size() * 2];
            boolean any = false;
            for (int i = 0; i < moves.size(); i++) {
                Move move = moves.get(i);
                result[2 * i] = number(values, move.x()) * move.fx();
                result[2 * i + 1] = number(values, move.y()) * move.fy();
                any |= result[2 * i] != 0 || result[2 * i + 1] != 0;
            }
            return any ? result : null;
        }
        private static double number(java.util.function.UnaryOperator<String> values, String template) {
            if (template.isEmpty()) return 0;
            try {
                double value = Double.parseDouble(values.apply(template).trim());
                return Double.isFinite(value) && Math.abs(value) <= 10000 ? value : 0;
            } catch (NumberFormatException invalid) { return 0; }
        }
        /** This page with every move applied: displays shifted exactly, click boxes by whole units, areas re-resolved. */
        Page moved(double[] shifts) {
            Map<String, double[]> visualShift = new HashMap<>(), controlShift = new HashMap<>();
            for (int i = 0; i < moves.size(); i++) {
                double[] d = {shifts[2 * i], shifts[2 * i + 1]};
                java.util.function.BinaryOperator<double[]> sum = (a, b) -> new double[]{a[0] + b[0], a[1] + b[1]};
                for (String v : moves.get(i).visuals()) visualShift.merge(v, d, sum);
                for (String c : moves.get(i).controls()) controlShift.merge(c, d, sum);
            }
            List<Visual> nextVisuals = new ArrayList<>(visuals.size());
            for (Visual v : visuals) {
                double[] d = visualShift.get(v.id());
                nextVisuals.add(d == null ? v : v.shifted(d[0], d[1]));
            }
            List<Control> nextControls = new ArrayList<>(controls.size());
            for (Control c : controls) {
                double[] d = controlShift.get(c.id());
                nextControls.add(d == null ? c : c.shifted((int) Math.round(d[0]), (int) Math.round(d[1])));
            }
            List<Region> nextRegions = resolve(nextControls, surfaceWidth, surfaceHeight, surfaceOriginX, surfaceOriginY);
            return new Page(id, title, permission, nextVisuals, nextControls, nextRegions,
                HitSurface.compile(nextRegions, surfaceOriginX, surfaceOriginY, surfaceRows),
                surfaceOriginX, surfaceOriginY, surfaceWidth, surfaceHeight, surfaceRows, surfaceAdvance, bodyWidth,
                HitSurface.chrome(nextRegions, surfaceOriginX, surfaceOriginY, surfaceWidth, surfaceRows, chrome.row()),
                lookDown, cornerClose, openEvents, closeEvents, file, variables, state, grids, entries,
                collections, messages, moves, forms, escape, cinematic, motion);
        }
        boolean cornerClose(boolean fallback) { return cornerClose == null ? fallback : cornerClose; }
        /** State keys, shared by every page of one layout file during a session. */
        String family() { return file == null ? id : file; }
    }

    /** Images live next to the layouts folder: {@code plugins/LumaMenu/images/}. */
    static Path images(Path layouts) { return layouts.toAbsolutePath().resolveSibling("images"); }

    static Map<String, Page> load(Path directory) throws IOException, InvalidConfigurationException {
        return load(directory, ImageCatalog.scan(images(directory)));
    }
    static Map<String, Page> load(Path directory, ImageCatalog catalog) throws IOException, InvalidConfigurationException {
        Map<String, Page> pages = new LinkedHashMap<>();
        try (var files = Files.list(directory)) {
            for (Path path : files.filter(p -> p.toString().endsWith(".yml")).sorted().toList())
                file(path, catalog).forEach((id, page) -> {
                    if (pages.putIfAbsent(id, page) != null) throw new IllegalArgumentException(Messages.tr("layouts.097", id));
                });
        }
        if (pages.isEmpty()) throw new IllegalArgumentException(Messages.tr("layouts.096"));
        validateLinks(pages);
        validateEntries(pages);
        return Collections.unmodifiableMap(pages);
    }

    /** Pages of one layout file, each tagged with that file's ID. */
    static Map<String, Page> file(Path path) throws IOException, InvalidConfigurationException {
        return file(path, ImageCatalog.scan(images(path.toAbsolutePath().getParent())));
    }
    static Map<String, Page> file(Path path, ImageCatalog catalog) throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(path.toFile());
        String expected = path.getFileName().toString().replaceFirst("\\.yml$", "");
        try { return parse(expected, yaml, catalog); }
        catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(Messages.tr("layouts.in-file", path.getFileName(), error.getMessage()), error);
        }
    }

    /** Replaces only the pages that came from {@code file}; other compiled pages are kept without rereading YAML. */
    static Map<String, Page> replaceFile(Map<String, Page> current, String file, Map<String, Page> fresh) {
        for (Page page : current.values())
            if (page.file == null) throw new IllegalArgumentException(Messages.tr("layouts.098"));
        Map<String, Page> pages = new LinkedHashMap<>();
        for (Page page : current.values()) if (!page.file.equals(file)) pages.put(page.id, page);
        fresh.forEach((id, page) -> {
            if (pages.putIfAbsent(id, page) != null) throw new IllegalArgumentException(Messages.tr("layouts.097", id));
        });
        if (pages.isEmpty()) throw new IllegalArgumentException(Messages.tr("layouts.096"));
        validateLinks(pages);
        validateEntries(pages);
        return Collections.unmodifiableMap(pages);
    }

    static Map<String, Page> parse(String expected, ConfigurationSection root) {
        return parse(expected, root, ImageCatalog.EMPTY);
    }
    static Map<String, Page> parse(String expected, ConfigurationSection root, ImageCatalog catalog) {
        String id = header(expected, root);
        Template template = template(root);
        // A file naming its theme keeps it; otherwise every other theme gets a copy players may choose.
        Map<String, Page> result = new LinkedHashMap<>(pages(id, root, catalog.themed(root.getString("theme", null)),
            template, ""));
        if (!root.contains("theme")) {
            Map<String, Page> base = Map.copyOf(result);
            for (String theme : catalog.themes().names()) {
                if (theme.equals(catalog.themes().fallback())) continue;
                // Pages drawing nothing from the theme look the same in every theme and need no copy.
                pages(id, root, catalog.themed(theme), template, theme).forEach((variant, page) -> {
                    if (!page.visuals().equals(base.get(Themes.base(variant)).visuals())) result.put(variant, page);
                });
            }
        }
        return result;
    }
    /** The file's ID after checking {@code format}, the root keys and the theme name. */
    private static String header(String expected, ConfigurationSection root) {
        if (!Integer.valueOf(FORMAT).equals(root.get("format")))
            throw new IllegalArgumentException(Messages.tr("layouts.format", FORMAT));
        keys(root, ROOT);
        String id = root.getString("id", expected);
        checkId(id);
        if (!expected.equals(id)) throw new IllegalArgumentException(Messages.tr("layouts.095"));
        if (root.contains("theme") && !root.isString("theme")) throw new IllegalArgumentException(Messages.tr("layouts.094"));
        return id;
    }
    /**
     * One page of a layout text compiled as reload would, for the web editor: the file's own theme when it names one,
     * else {@code theme} (null: the default). Theme copies of other pages are not built.
     */
    static Page preview(String expected, ConfigurationSection root, ImageCatalog catalog, String theme, String pageId) {
        String id = header(expected, root);
        Template template = template(root);
        ImageCatalog themed = catalog.themed(root.contains("theme") ? root.getString("theme") : theme);
        ConfigurationSection family = section(root, "pages", true);
        checkId(pageId);
        ConfigurationSection source = section(family, pageId, true);
        keys(source, PAGE);
        return page(pageId, source, root, id, themed, template);
    }

    /** The file's pages compiled with {@code catalog}'s theme; a non-empty {@code theme} suffixes their IDs. */
    private static Map<String, Page> pages(String id, ConfigurationSection root, ImageCatalog catalog,
                                           Template template, String theme) {
        Map<String, Page> result = new LinkedHashMap<>();
        java.util.function.UnaryOperator<String> named = page -> theme.isEmpty() ? page : Themes.variant(page, theme);
        ConfigurationSection family = section(root, "pages", true);
        for (String pageId : family.getKeys(false)) {
            checkId(pageId);
            ConfigurationSection source = section(family, pageId, true);
            keys(source, PAGE);
            result.put(named.apply(pageId), page(named.apply(pageId), source, root, id, catalog, template));
        }
        if (result.isEmpty()) throw new IllegalArgumentException(Messages.tr("layouts.092"));
        return result;
    }

    /** File-level {@code data} (declaration order) and initial {@code session} values, shared by its pages. */
    private record Template(Map<String, Variable> variables, Map<String, String> state, Map<String, Entry> entries,
                            Map<String, Collection> collections, Map<String, String> messages,
                            Map<String, Form> forms) {}

    private static Template template(ConfigurationSection root) {
        Map<String, String> state = new LinkedHashMap<>();
        ConfigurationSection states = section(root, "session", false);
        if (states != null) for (String key : states.getKeys(false)) {
            variableName(key);
            if (states.isConfigurationSection(key) || states.isList(key))
                throw new IllegalArgumentException(Messages.tr("layouts.091", key));
            state.put(key, states.getString(key, ""));
        }
        Map<String, Variable> variables = new LinkedHashMap<>();
        ConfigurationSection specs = section(root, "data", false);
        if (specs != null) for (String key : specs.getKeys(false)) {
            variableName(key);
            ConfigurationSection spec = section(specs, key, true);
            keys(spec, Set.of("type", "source", "fallback", "preview", "max-length", "values"));
            String type = required(spec, "type");
            if (!VARIABLE_TYPES.contains(type)) throw new IllegalArgumentException(Messages.tr("layouts.090", key, type));
            String source = spec.getString("source", type.equals("external") ? key : "");
            if (source.isEmpty()) throw new IllegalArgumentException(Messages.tr("layouts.089", key));
            Map<String, String> mapped = null;
            ConfigurationSection values = section(spec, "values", false);
            if (values != null) {
                mapped = new LinkedHashMap<>();
                for (String value : values.getKeys(false)) mapped.put(value, values.getString(value, ""));
            }
            variables.put(key, new Variable(type, source, spec.getString("fallback", ""),
                integer(spec, "max-length", 0, 0, 128), mapped));
        }
        // {key} would show the data entry, never the session value; only a session entry reading that same key may share it.
        variables.forEach((key, variable) -> {
            if (state.containsKey(key) && !(variable.type().equals("session") && variable.source().equals(key)))
                throw new IllegalArgumentException(Messages.tr("layouts.088", key, key));
        });
        Map<String, Entry> entries = new LinkedHashMap<>();
        ConfigurationSection catalog = section(root, "entries", false);
        if (catalog != null) for (String key : catalog.getKeys(false)) {
            if (!key.matches("[a-zA-Z0-9:_-]+")) throw new IllegalArgumentException(Messages.tr("layouts.087", key));
            ConfigurationSection entry = section(catalog, key, true);
            keys(entry, Set.of("label", "image", "click", "model", "hint"));
            String model = entry.getString("model", ""), image = entry.getString("image", "");
            if (!model.isEmpty() && (!model.matches("[a-z0-9_.-]+:[a-z0-9/._-]+") || model.contains("..") || !image.isEmpty()))
                throw new IllegalArgumentException(Messages.tr("layouts.085", key));
            String label = entry.getString("label", key);
            List<String> tooltip = entry.contains("hint") ? List.of(text(entry.get("hint")).split("\n", -1))
                : List.of(label);
            entries.put(key, new Entry(label, image, model, actions(entry.get("click")), tooltip));
        }
        Map<String, Collection> collections = new LinkedHashMap<>();
        ConfigurationSection sources = section(root, "collections", false);
        if (sources != null) for (String key : sources.getKeys(false)) {
            checkId(key);
            ConfigurationSection spec = section(sources, key, true);
            keys(spec, Set.of("external", "load", "list", "status", "loading", "ready", "write", "token", "result",
                "capacity", "timeout", "empty", "edit-session", "saved"));
            if (bool(spec, "external", false)) {
                if (spec.getKeys(false).size() != 1) throw new IllegalArgumentException(Messages.tr("layouts.084", key));
                collections.put(key, new Collection(true, "", "", "", "", "", "", "", "", 0, 0, "", "", List.of()));
                continue;
            }
            for (String field : List.of("load", "list", "status", "ready", "write", "token", "result"))
                if (spec.getString(field, "").isBlank()) throw new IllegalArgumentException(Messages.tr("layouts.083", key, field));
            String edit = spec.getString("edit-session", "");
            if (!state.containsKey(edit)) throw new IllegalArgumentException(Messages.tr("layouts.082", key));
            collections.put(key, new Collection(false, spec.getString("load"), spec.getString("list"),
                spec.getString("status"), spec.getString("loading", "loading"), spec.getString("ready"),
                spec.getString("write"), spec.getString("token"), spec.getString("result"),
                integer(spec, "capacity", 8, 1, 64), integer(spec, "timeout", 320, 1, 1200),
                spec.getString("empty", "none"), edit, actions(spec.get("saved"))));
        }
        Map<String, String> messages = new LinkedHashMap<>();
        ConfigurationSection texts = section(root, "messages", false);
        if (texts != null) for (String key : texts.getKeys(false)) messages.put(key, texts.getString(key, ""));
        Map<String, Form> forms = new LinkedHashMap<>();
        ConfigurationSection formSection = section(root, "forms", false);
        if (formSection != null) for (String formId : formSection.getKeys(false)) {
            checkId(formId);
            ConfigurationSection form = section(formSection, formId, true);
            keys(form, Set.of("title", "submit", "cancel", "fields"));
            ConfigurationSection fieldSection = section(form, "fields", true);
            List<Field> fields = new ArrayList<>();
            for (String key : fieldSection.getKeys(false)) {
                checkId(key);
                ConfigurationSection field = section(fieldSection, key, true);
                keys(field, Set.of("label", "initial", "max-length"));
                fields.add(new Field(key, field.getString("label", key), field.getString("initial", ""),
                    integer(field, "max-length", 64, 1, MenuEngine.MAX_INPUT)));
            }
            try {
                forms.put(formId, new Form(form.getString("title", ""), form.getString("submit", Messages.tr("layouts.081")),
                    form.getString("cancel", Messages.tr("layouts.080")), fields));
            } catch (IllegalArgumentException error) { throw new IllegalArgumentException(Messages.tr("layouts.in-file", formId, error.getMessage()), error); }
        }
        return new Template(variables, state, entries, collections, messages, forms);
    }
    private static void variableName(String key) {
        if (!VARIABLE.matcher(key).matches() || BUILT_INS.contains(key))
            throw new IllegalArgumentException(Messages.tr("layouts.079", key));
    }

    /** Declared variables this page can reach, with literal sources followed, in declaration order. */
    private static Map<String, Variable> referenced(List<Visual> visuals, List<Control> controls, List<String> events,
                                                    Map<String, Variable> declared, Template template, List<Grid> grids,
                                                    List<Move> moves) {
        Deque<String> texts = new ArrayDeque<>(events);
        if (usesEntries(grids, controls)) for (Entry entry : template.entries().values()) {
            texts.add(entry.label()); texts.addAll(entry.actions()); texts.addAll(entry.tooltip());
        }
        for (Grid grid : grids) { texts.add(grid.emptyLabel()); texts.add(grid.unknownLabel()); texts.addAll(grid.emptyActions()); }
        for (Collection collection : template.collections().values()) texts.addAll(collection.saved());
        for (Form form : template.forms().values()) {
            texts.add(form.title()); texts.add(form.submit()); texts.add(form.cancel());
            for (Field field : form.fields()) { texts.add(field.label()); texts.add(field.initial()); }
        }
        for (Move move : moves) { texts.add(move.x()); texts.add(move.y()); }
        for (Visual v : visuals) {
            texts.add(v.content()); texts.add(v.source()); texts.add(v.itemModel()); texts.add(v.colorSource());
            texts.add(v.fillSource());
            texts.addAll(v.visibleIf());
        }
        for (Control c : controls) {
            texts.add(c.tooltip()); texts.addAll(c.actions()); texts.addAll(c.doubleActions()); texts.addAll(c.visibleIf());
        }
        Set<String> used = new HashSet<>();
        while (!texts.isEmpty()) {
            var match = TOKEN.matcher(texts.pop());
            while (match.find()) {
                String name = match.group(1);
                Variable variable = declared.get(name);
                if (variable != null && used.add(name) && variable.type().equals("literal")) texts.add(variable.source());
            }
        }
        Map<String, Variable> result = new LinkedHashMap<>();
        declared.forEach((name, variable) -> { if (used.contains(name)) result.put(name, variable); });
        return result;
    }

    /**
     * Checks an entry picture: a CE item (the item icon), a catalog PNG or CE texture (a glyph) or a vanilla texture
     * (true: an item display). CE font images are fitted by their own font metrics, which a slot's variable glyph
     * cannot follow, so they fail at reload.
     */
    private static boolean entryImage(String source, ImageCatalog catalog) {
        if (CraftEngineImages.glyphSource(source))
            throw new IllegalArgumentException(Messages.tr("layouts.078", source));
        if (CraftEngineImages.itemSource(source)) { catalog.craftEngine().item(source); return false; }
        return !catalog.resolve(source).glyph();
    }

    /** A fixed picture filling {@code width} x {@code height}: a glyph, or the flat model of a vanilla texture. */
    private static Visual picture(String id, ImageCatalog.Image image, double x, double y, double z, double width,
                                  double height, double size) {
        if (!image.glyph()) return visual(id, "image", x, y, z, width, height, size, 0xFFFFFF, "", "", image.model(),
            0, 0, 0, 1, 1, 1);
        var glyph = ImageCatalog.glyph(image);
        return new Visual(id, "glyph", x, y, z, width, height, size, image.color(), glyph.character(), "", image.reference(),
            0, 0, 0, 1, 1, 1, List.of(), null, glyph);
    }

    /**
     * Page {@code grids}: per slot a background image, two item-display icons (item model, flat image) and two labels
     * (beside an icon, or centred), all driven at presentation by {@code grid:<id>:<slot>:*} values and show-if; one
     * click area per slot runs {@code slot: <grid> <slot>}. Slots fill rows left to right, rows downwards.
     */
    private static List<Grid> grids(String page, ConfigurationSection source, double cw, double ch,
                                    List<Visual> visuals, List<Control> controls, ImageCatalog catalog,
                                    Template template, Animations.Motion motion) {
        ConfigurationSection section = section(source, "grids", false);
        if (section == null) return List.of();
        List<Grid> result = new ArrayList<>();
        for (String gridId : section.getKeys(false)) {
            checkId(gridId);
            ConfigurationSection grid = section(section, gridId, true);
            keys(grid, Set.of("collection", "items", "slots", "columns", "at", "step", "size", "background", "icon-at",
                "icon-size", "model-size", "text-x", "color", "empty-label", "empty-click", "unknown-label"));
            String collection = required(grid, "collection");
            if (!template.collections().containsKey(collection))
                throw new IllegalArgumentException(Messages.tr("layouts.077", page, collection));
            int slots = integer(grid, "slots", 8, 1, 64), columns = integer(grid, "columns", 4, 1, 64);
            List<String> items = null;
            if (grid.contains("items")) {
                items = grid.getStringList("items");
                if (items.size() > slots) throw new IllegalArgumentException(Messages.tr("layouts.076", gridId));
                for (String key : items)
                    if (!template.entries().containsKey(key)) throw new IllegalArgumentException(Messages.tr("layouts.019", gridId, key));
            }
            double[] size = numbers(grid, "size", 2, new double[]{0, 0}, .01, 2048);
            double[] step = numbers(grid, "step", 2, new double[]{0, 0}, .01, 2048);
            double[] at = numbers(grid, "at", 2, new double[]{0, 0}, -2048, 2048);
            double[] iconAt = numbers(grid, "icon-at", 2, new double[]{0, 0}, -2048, 2048);
            double w = size[0], h = size[1], stepX = step[0], stepY = step[1];
            double iconSize = number(grid, "icon-size", 0, .01, 2048);
            double modelSize = grid.contains("model-size") ? integer(grid, "model-size", 10, 1, 96) : Math.max(1, Math.round(iconSize));
            double iconX = iconAt[0], iconY = iconAt[1];
            double textX = number(grid, "text-x", 0, -2048, 2048);
            String background = required(grid, "background");
            Themes.Theme theme = catalog.theme();
            boolean themed = background.equals("theme");
            boolean dynamic = ImageCatalog.dynamic(background);
            var backgroundImage = themed || dynamic ? null : catalog.resolve(background);
            boolean targeted = motion.loops().values().stream()
                .anyMatch(track -> track.target().equals(gridId) || track.target().startsWith(gridId + "/"));
            var tiles = themed || targeted ? null
                : GridBatch.tiles(catalog, template.variables(), background, slots, columns, w, h, stepX, stepY);
            if (tiles != null) {
                double[] first = canvas(at[0], at[1], cw, ch);
                visuals.add(tiles.visual(gridId, background, first[0], first[1]));
            }
            int color = color(Themes.resolve(grid.getString("color", themed ? "@text" : "#343537"), theme));
            boolean vanillaEntries = false;
            for (Entry entry : template.entries().values()) {
                if (!entry.image().isEmpty()) {
                    try { vanillaEntries |= entryImage(entry.image(), catalog); }
                    catch (IllegalArgumentException error) { throw new IllegalArgumentException(Messages.tr("layouts.075", error.getMessage()), error); }
                }
            }
            for (int i = 0; i < slots; i++) {
                double x = at[0] + i % columns * stepX;
                double y = at[1] + (i / columns) * stepY;
                double ix = x + iconX, iy = y + iconY;
                double lx = x + textX;
                double[] base = canvas(x, y, cw, ch), icon = canvas(ix, iy, cw, ch);
                double labelLeft = canvas(lx, y, cw, ch)[0], right = base[0] + w / 2;
                String prefix = gridId + "/" + i;
                int slot = i;
                java.util.function.Function<String, String> key = field -> "{" + Grid.key(gridId, slot, field) + "}";
                if (themed) {
                    // Used slots look like themed buttons; empty ones keep only a light outline.
                    String filled = key.apply("filled"), vacant = key.apply("vacant");
                    List<Visual> used = new ArrayList<>(), empty = new ArrayList<>();
                    var t = new Themed(prefix, base[0], base[1], 0, w, h, 8, theme, used);
                    t.plane("/fill", 0, 0, w, h, "button");
                    t.plane("/shade", 0, h / 2 - 1, w, 2, "button-shade");
                    t.border("/edge", w, h, "button-border");
                    new Themed(prefix + "/empty", base[0], base[1], 0, w, h, 8, theme, empty).border("", w, h, "slot-empty");
                    used.forEach(v -> visuals.add(v.when(filled)));
                    empty.forEach(v -> visuals.add(v.when(vacant)));
                } else if (tiles == null) {
                    visuals.add(dynamic
                        ? visual(prefix + "/base", "image", base[0], base[1], 0, w, h, 8, 0xFFFFFF,
                            "", background, "", 0, 0, 0, 1, 1, 1)
                        : picture(prefix + "/base", backgroundImage, base[0], base[1], 0, w, h, 8));
                }
                visuals.add(visual(prefix + "/item", "item", icon[0], icon[1], .01, modelSize, modelSize, 8, 0xFFFFFF,
                    "", "minecraft:paper", key.apply("item"), 0, 0, 0, 1, 1, 1).inInventoryPose().when(key.apply("has-item")));
                // Entry pictures drawn as glyphs need no item display unless some entry names a vanilla texture.
                visuals.add((vanillaEntries
                    ? visual(prefix + "/image", "image", icon[0], icon[1], .01, iconSize, iconSize, 8, 0xFFFFFF,
                        "", key.apply("image"), "", 0, 0, 0, 1, 1, 1)
                    : new Visual(prefix + "/image", "glyph", icon[0], icon[1], .01, iconSize, iconSize, 8, 0xFFFFFF,
                        ImageCatalog.UNIT.character(), key.apply("image"), "", 0, 0, 0, 1, 1, 1, List.of(), null,
                        ImageCatalog.UNIT)).when(key.apply("has-image")));
                double lineWidth = Math.max(1, right - labelLeft - 2);
                box(labelLeft + lineWidth / 2, base[1], lineWidth, 10);
                visuals.add(new Visual(prefix + "/label-icon", "text", labelLeft + lineWidth / 2, base[1], .02, lineWidth, 10,
                    8, color, key.apply("label"), "", "", 0, 0, 0, 1, 1, 1, List.of(),
                    new TextLayout.Format("left", (int) Math.round(lineWidth), 1, 255), null, List.of(key.apply("icon"))));
                box(base[0], base[1], Math.max(1, w - 4), 10);
                visuals.add(new Visual(prefix + "/label", "text", base[0], base[1], .02, Math.max(1, w - 4), 10, 8, color,
                    key.apply("label"), "", "", 0, 0, 0, 1, 1, 1, List.of(),
                    new TextLayout.Format("center", (int) Math.round(Math.max(1, w - 4)), 1, 255), null,
                    List.of(key.apply("plain"))));
                controls.add(new Control(prefix, box(base[0], base[1], w, h), .03, "", key.apply("hint"), true,
                    List.of("slot: " + gridId + " " + i)));
            }
            result.add(new Grid(gridId, collection, items, slots, grid.getString("empty-label", ""),
                actions(grid.get("empty-click")), grid.getString("unknown-label", "")));
        }
        if (visuals.size() > 256) throw new IllegalArgumentException(Messages.tr("layouts.074", page));
        return result;
    }

    /** Area coordinates to Dialog coordinates: the area is centred in the Dialog body. */
    private static double[] canvas(double x, double y, double cw, double ch) {
        return new double[]{x + Math.floor((452 - cw) / 2), y + Math.floor((Calibration.HEIGHT - ch) / 2)};
    }

    private static Page page(String id, ConfigurationSection source, ConfigurationSection root, String file,
                             ImageCatalog catalog, Template template) {
        double[] area = numbers(source.contains("area") ? source : root, "area", 2,
            new double[]{452, Calibration.HEIGHT}, 1, 452);
        double width = area[0], height = area[1];
        if (height > Calibration.HEIGHT) throw new IllegalArgumentException(Messages.tr("layouts.range", "area", 1, Calibration.HEIGHT));
        // The Dialog body is centred horizontally and padded to whole rows vertically, so only these sizes line up.
        if (width != Math.rint(width) || (452 - (int) width) % 2 != 0)
            throw new IllegalArgumentException(Messages.tr("layouts.072", id));
        if (height != Math.rint(height) || (Calibration.HEIGHT - (int) height) % 18 != 0)
            throw new IllegalArgumentException(Messages.tr("layouts.071", id));
        ConfigurationSection elements = section(source, "elements", true);
        List<Visual> visuals = new ArrayList<>();
        List<Control> controls = new ArrayList<>();
        List<Move> moves = new ArrayList<>();
        elements(elements, "", 0, 0, 0, 1, width, height, visuals, controls, false, catalog, moves);
        Animations.Motion motion = Animations.motion(source);
        List<Grid> grids = grids(id, source, width, height, visuals, controls, catalog, template, motion);
        for (Control control : controls)
            for (String action : java.util.stream.Stream.concat(control.actions().stream(),
                    control.doubleActions().stream()).toList()) {
                if ((action.startsWith("set:") || action.startsWith("toggle:")) && !action.contains("{")
                    && !template.state().containsKey(argument(action).split(" ", 2)[0]))
                    throw new IllegalArgumentException(Messages.tr("layouts.069", id, control.id(), action));
                if (action.startsWith("form:") && !action.contains("{")) {
                    Form form = template.forms().get(argument(action));
                    if (form == null) throw new IllegalArgumentException(Messages.tr("layouts.068", id, control.id(), action));
                    for (Field field : form.fields())
                        if (!template.state().containsKey(field.key()))
                            throw new IllegalArgumentException(Messages.tr("layouts.067", id, control.id(), field.key()));
                }
            }
        visuals.sort(Comparator.comparingDouble(Visual::z));
        controls.sort(Comparator.comparingDouble(Control::z));
        // Unturned blocks become TextDisplay faces (shader packs light no TextDisplay), within the page's display limit.
        visuals = new ArrayList<>(ItemFaces.expand(visuals, motion, moves, 256));
        String title = source.getString("title", root.getString("title", id));
        String permission = source.getString("permission", root.getString("permission", ""));
        // Unset: look down exactly when an ItemDisplay is on the page.
        boolean lookDown = bool(source, "look-down", bool(root, "look-down",
            visuals.stream().anyMatch(v -> ITEM_DISPLAYS.contains(v.kind()))));
        Object corner = source.contains("corner-close") ? source.get("corner-close") : root.get("corner-close");
        if (corner != null && !(corner instanceof Boolean)) throw new IllegalArgumentException(Messages.tr("layouts.066"));
        Object escape = source.contains("close-with-escape") ? source.get("close-with-escape") : root.get("close-with-escape");
        if (escape != null && !(escape instanceof Boolean)) throw new IllegalArgumentException(Messages.tr("layouts.065"));
        List<String> openEvents = events((source.contains("on-open") ? source : root).get("on-open"));
        List<String> closeEvents = events((source.contains("on-close") ? source : root).get("on-close"));
        int originX = (int) Math.floor((452 - width) / 2);
        int canvasY = (int) Math.floor((Calibration.HEIGHT - height) / 2);
        int reach = integer(source.contains("reach-up") ? source : root, "reach-up", 0, 0, MAX_REACH);
        if (reach % 9 != 0) throw new IllegalArgumentException(Messages.tr("layouts.064", id, MAX_REACH));
        // The surface starts reach units above the canvas; the "×" stays on the canvas top row.
        int originY = canvasY - reach;
        List<Region> regions = resolve(controls, (int) width, (int) height + reach, originX, originY);
        int rows = (int) Math.ceil((height + reach) / 9);
        var surface = HitSurface.compile(regions, originX, originY, rows);
        int footerRows = HitSurface.usableRows(rows, originY, true);
        if (Boolean.FALSE.equals(corner) && surface.stream().anyMatch(p -> p.row() >= footerRows))
            throw new IllegalArgumentException(Messages.tr("layouts.063", id, (footerRows * 9)));
        int advance = (int) width + 2;
        int bodyWidth = advance + 8;
        if (bodyWidth > 1024) throw new IllegalArgumentException(Messages.tr("layouts.062", id));
        Page page = new Page(id, title, permission, visuals, controls, regions,
            surface, originX, originY,
            (int) width, (int) height + reach, rows, advance, bodyWidth,
            HitSurface.chrome(regions, originX, originY, (int) width, rows, reach / 9), lookDown, (Boolean) corner,
            openEvents, closeEvents, file, referenced(visuals, controls,
                java.util.stream.Stream.concat(openEvents.stream(), closeEvents.stream()).toList(), template.variables(),
                template, grids, moves),
            template.state(), grids, usesEntries(grids, controls) ? template.entries() : Map.of(), template.collections(),
            template.messages(), moves, template.forms(), (Boolean) escape, cinematic(source, root), motion);
        Animations.check(page);
        return page;
    }

    /**
     * Camera shot of a {@code cinematic:} page: the camera leaves the eye, flies {@code distance} ahead (raised by {@code height}, shifted
     * {@code side} to the camera's right so the player stands on the screen's left) and turns round to face the player
     * in {@code ticks}; then each top-level node slides in from the right, {@code stagger} ticks apart, from wholly off
     * screen ({@code slide} camera-plane units at least; see {@code DisplayRenderer.away}). Closing flies
     * back in {@code return-ticks} (0: cut straight back); {@code look-at-camera} turns the stand-in's head to the camera.
     * The subject is the stand-in's column, {@code subject-height} above its feet (0: the viewer's height plus 0.5) and
     * {@code subject-radius} around them. {@code clear-view} empties, for the viewer alone until the camera is back,
     * every block in a box round the viewer's feet, from above the one they stand on, reaching out each way and up as
     * far as any framing puts the camera eye or the subject from the feet, plus a block (see {@code DisplayRenderer.reach}); {@code light} (1..15) fills that
     * space with light blocks of that level instead of air, so the set is lit wherever it is. {@code hide-entities}
     * hides every other entity but the viewer's vehicles and riders from the viewer meanwhile. {@code orbit} turns the camera's place
     * round the viewer by that many degrees (180: behind them, facing their back). {@code shots} are named framings
     * (distance, side, height, orbit and subject; the rest from the page) a plugin moves the camera to with
     * {@link LumaMenuApi#shot}, gliding round the viewer; the pitch never changes, so the menu riding the camera stays put.
     * {@code backdrop} ({@code '#RRGGBB'}) is a wall of that colour filling the view behind the subject of every framing,
     * from the moment the camera leaves the eye until it is back; {@code backdrop} holds it opaque, 0 for none.
     * {@code set} (with {@code clear-view}) names a structure file {@code sets/<set>.nbt} the viewer alone sees built
     * round them while the camera is out: its bottom layer on the block they stand on, its middle column at their
     * feet, its north side turned the way they face (whole quarter turns), and the framings square to its walls; its air
     * is the cleared space's air or light, so a closed set lit by its own light blocks takes {@code light: 0}. With
     * {@code fade}, the viewer's own body is turned square to the set too while the view is black (riders such as a
     * backpack follow it), and turned back, with their view, in the closing blackout.
     * {@code fade} (ticks, 0: none) blacks the view out before the camera leaves and after it is back, so the set
     * goes up and comes down unseen.
     */
    record Cinematic(double distance, double side, double height, double pitch, int ticks,
                     double slide, int slideTicks, int stagger, int returnTicks, boolean lookAtCamera,
                     double subjectHeight, double subjectRadius, boolean clearView, boolean hideEntities,
                     Map<String, Framing> shots, double orbit, int light, int backdrop, String set, int fade) {
        Cinematic {
            // Caches written before these fields existed read them as 0 and null.
            if (subjectRadius <= 0) subjectRadius = .5;
            shots = shots == null ? Map.of() : Map.copyOf(shots);
        }
        /** The page's own framing for null, else the named shot (null when the page has none by that name). */
        Framing framing(String shot) {
            return shot == null ? new Framing(distance, side, height, subjectHeight, subjectRadius, orbit) : shots.get(shot);
        }
    }

    /** Where the camera stands relative to the viewer's eye (turned {@code orbit} degrees round them), and the subject column it keeps clear. */
    record Framing(double distance, double side, double height, double subjectHeight, double subjectRadius, double orbit) {
        /** The framing {@code t} of the way from {@code a} to this one. */
        Framing from(Framing a, double t) {
            return new Framing(a.distance + (distance - a.distance) * t, a.side + (side - a.side) * t,
                a.height + (height - a.height) * t, a.subjectHeight + (subjectHeight - a.subjectHeight) * t,
                a.subjectRadius + (subjectRadius - a.subjectRadius) * t, a.orbit + (orbit - a.orbit) * t);
        }
    }

    private static final Set<String> FRAMING = Set.of("distance", "side", "height", "subject-height", "subject-radius", "orbit");

    private static Cinematic cinematic(ConfigurationSection source, ConfigurationSection root) {
        Object raw = source.contains("cinematic") ? source.get("cinematic") : root.get("cinematic");
        if (raw == null || Boolean.FALSE.equals(raw)) return null;
        ConfigurationSection c = raw instanceof ConfigurationSection section ? section : null;
        if (c == null && !Boolean.TRUE.equals(raw)) throw new IllegalArgumentException(Messages.tr("layouts.061"));
        if (c != null) keys(c, Set.of("distance", "side", "height", "pitch", "ticks", "slide", "slide-ticks", "stagger",
            "return-ticks", "look-at-camera", "subject-height", "subject-radius", "clear-view", "hide-entities", "shots",
            "orbit", "light", "backdrop", "set", "fade"));
        Object backdrop = c == null ? null : c.get("backdrop");
        String set = c == null ? null : c.getString("set");
        if (set != null) {
            checkId(set);
            if (!bool(c, "clear-view", false)) throw new IllegalArgumentException(Messages.tr("layouts.060"));
        }
        if (backdrop != null && !(backdrop instanceof String color && color.matches("#[0-9A-Fa-f]{6}")))
            throw new IllegalArgumentException(Messages.tr("layouts.059"));
        if (c != null && c.contains("light") && !bool(c, "clear-view", false))
            throw new IllegalArgumentException(Messages.tr("layouts.058"));
        Framing own = framing(c, new Framing(2.8, 1.1, .1, 0, .5, 0));
        Map<String, Framing> shots = new LinkedHashMap<>();
        ConfigurationSection named = c == null ? null : section(c, "shots", false);
        if (named != null) for (String name : named.getKeys(false)) {
            checkId(name);
            ConfigurationSection shot = section(named, name, true);
            keys(shot, FRAMING);
            shots.put(name, framing(shot, own));
        }
        return new Cinematic(own.distance(), own.side(), own.height(),
            optional(c, "pitch", 4), c == null ? 24 : integer(c, "ticks", 24, 4, 100),
            optional(c, "slide", 1.2), c == null ? 8 : integer(c, "slide-ticks", 8, 1, 60),
            c == null ? 2 : integer(c, "stagger", 2, 0, 20),
            c == null ? 18 : integer(c, "return-ticks", 18, 0, 100),
            c != null && bool(c, "look-at-camera", false), own.subjectHeight(), own.subjectRadius(),
            c != null && bool(c, "clear-view", false), c != null && bool(c, "hide-entities", false), shots, own.orbit(),
            c == null ? 0 : integer(c, "light", 0, 0, 15), backdrop == null ? 0 : 0xFF000000 | color((String) backdrop),
            set, c == null ? 0 : integer(c, "fade", 0, 0, 40));
    }

    /** Structure files of {@code cinematic.set}, beside the layouts. */
    static Path sets(Path layouts) { return layouts.toAbsolutePath().resolveSibling("sets"); }

    /** Every {@code cinematic.set} the pages name has its file. */
    static void checkSets(Path layouts, java.util.Collection<Page> pages) {
        Path sets = sets(layouts);
        for (Page page : pages) {
            Cinematic c = page.cinematic();
            if (c != null && c.set() != null && !Files.isRegularFile(sets.resolve(c.set() + ".nbt")))
                throw new IllegalArgumentException(Messages.tr("layouts.057", page.id(), c.set()));
        }
    }

    private static Framing framing(ConfigurationSection c, Framing fallback) {
        if (c == null) return fallback;
        return new Framing(optional(c, "distance", fallback.distance()), optional(c, "side", fallback.side()),
            optional(c, "height", fallback.height()), number(c, "subject-height", fallback.subjectHeight(), 0, 64),
            number(c, "subject-radius", fallback.subjectRadius(), .1, 8), number(c, "orbit", fallback.orbit(), -180, 180));
    }

    private static void elements(ConfigurationSection parent, String path, double px, double py, double pz, double ps,
                                 double cw, double ch, List<Visual> visuals, List<Control> controls,
                                 boolean inheritedTransform, ImageCatalog catalog, List<Move> moves) {
        for (String name : parent.getKeys(false)) {
            checkId(name);
            String id = path + name;
            ConfigurationSection node = section(parent, name, true);
            keys(node, ELEMENT);
            if (bool(node, "hidden", false)) continue;
            String kind = kind(id, node);
            Object showIf = node.get("show-if");
            if (showIf != null && !(showIf instanceof String))
                throw new IllegalArgumentException(Messages.tr("layouts.054", id));
            String condition = (String) showIf;
            // An item from another namespace than minecraft is a CraftEngine item sharing that ID.
            String craftEngineItem = null;
            String itemValue = kind.equals("item") ? node.getString("item", "") : "";
            if (itemValue.contains(":") && !itemValue.startsWith("minecraft:") && !node.contains("model")) {
                craftEngineItem = node.getString("item", "");
                if (!craftEngineItem.matches("[a-z0-9_.-]+:[a-z0-9/._-]+") || craftEngineItem.contains(".."))
                    throw new IllegalArgumentException(Messages.tr("layouts.056", id));
                if (node.contains("color") || node.contains("bounds") || node.contains("tintable"))
                    throw new IllegalArgumentException(Messages.tr("layouts.055", id));
            }
            // A non-vanilla item drawn flat in the inventory shows as its picture, by a TextDisplay.
            ImageCatalog.Image itemSprite = null;
            if (kind.equals("item") && !node.contains("profile") && !node.contains("tints")) {
                String fixedModel = craftEngineItem != null
                    ? catalog.craftEngine().item(CraftEngineImages.PREFIX + "item/" + craftEngineItem)
                    : node.getString("model", "").indexOf('{') < 0 ? node.getString("model", "") : "";
                itemSprite = catalog.sprite(fixedModel);
            }
            Object[] at = at(id, node);
            String xVariable = at[0] instanceof String text ? text : "", yVariable = at[1] instanceof String text ? text : "";
            double x = px + (xVariable.isEmpty() ? (Double) at[0] : 0) * ps;
            double y = py + (yVariable.isEmpty() ? (Double) at[1] : 0) * ps;
            double z = pz + optional(node, "layer", 0);
            double scale = ps * number(node, "zoom", 1, .01, 100);
            double[] turn = numbers(node, "turn", 3, new double[]{0, 0, 0}, -10000, 10000);
            double[] stretch = numbers(node, "stretch", 3, new double[]{1, 1, 1}, .01, 100);
            double rx = turn[0], ry = turn[1], rz = turn[2], ax = stretch[0], ay = stretch[1], az = stretch[2];
            boolean model = Set.of("item", "block").contains(kind) && itemSprite == null;
            boolean stretchedModel = model && (ax != 1 || ay != 1 || az != 1);
            double pivotX = x + Math.floor((452 - cw) / 2);
            double pivotY = y + Math.floor((Calibration.HEIGHT - ch) / 2);
            // A model turns itself (its own display rotation) unless stretched; everything else turns round its pivot.
            var transform = new Transforms.Step(pivotX, pivotY, model && !stretchedModel ? 0 : rx,
                model && !stretchedModel ? 0 : ry, model && !stretchedModel ? 0 : rz, ax, ay, az);
            boolean spatial = inheritedTransform || !transform.identity();
            int visualStart = visuals.size(), controlStart = controls.size();
            if (node.contains("bounds") && !Set.of("item", "block").contains(kind))
                throw new IllegalArgumentException(Messages.tr("layouts.052", id));
            if (kind.equals("group")) {
                if (node.contains("click") || node.contains("double-click") || node.contains("hint"))
                    throw new IllegalArgumentException(Messages.tr("layouts.051", id));
                elements(section(node, "group", true), id + "/", x, y, z, scale, cw, ch, visuals, controls, spatial,
                    catalog, moves);
                finish(visuals, controls, visualStart, controlStart, transform, condition);
                move(id, xVariable, yVariable, ps, spatial, visuals, controls, visualStart, controlStart, moves);
                continue;
            }
            x += Math.floor((452 - cw) / 2);
            y += Math.floor((Calibration.HEIGHT - ch) / 2);
            double[] declared = size(node);
            Gestures gestures = gestures(node);
            String permission = node.getString("permission", "");
            boolean clickable = !bool(node, "passive", false);
            if (kind.equals("grid")) {
                int step = integer(node, "grid", 10, 1, 100);
                double gridWidth = (Double.isNaN(declared[0]) ? cw : declared[0]) * scale;
                double gridHeight = (Double.isNaN(declared[1]) ? ch : declared[1]) * scale;
                double spacing = step * scale;
                String lineText = node.getString("color", "#888888");
                String lineTemplate = lineText.indexOf('{') >= 0 ? lineText : "";
                int lineColor = color(lineTemplate.isEmpty() ? lineText : "#888888");
                for (double dx = -gridWidth / 2; dx <= gridWidth / 2 + 1e-7; dx += spacing)
                    visuals.add(visual(id + "/x" + Math.round((dx + gridWidth / 2) / scale), "plane",
                        x + dx, y, z, scale, gridHeight, 8, lineColor, "", "", "", 0, 0, 0, 1, 1, 1).colored(lineTemplate));
                for (double dy = -gridHeight / 2; dy <= gridHeight / 2 + 1e-7; dy += spacing)
                    visuals.add(visual(id + "/y" + Math.round((dy + gridHeight / 2) / scale), "plane",
                        x, y + dy, z, gridWidth, scale, 8, lineColor, "", "", "", 0, 0, 0, 1, 1, 1).colored(lineTemplate));
                if (visuals.size() > 256) throw new IllegalArgumentException(Messages.tr("layouts.049", id));
                if (gestures.acts() || node.contains("hint")) {
                    for (int row = 0; row <= (int) (gridHeight / spacing + 1e-7); row++)
                        for (int column = 0; column <= (int) (gridWidth / spacing + 1e-7); column++) {
                            double cx = x - gridWidth / 2 + column * spacing;
                            double cy = y - gridHeight / 2 + row * spacing;
                            Calibration.Box cellBox = box(cx, cy, spacing, spacing);
                            int left = Math.max(cellBox.x(), (int) Math.floor((452 - cw) / 2));
                            int top = Math.max(cellBox.y(), (int) Math.floor((Calibration.HEIGHT - ch) / 2));
                            int right = Math.min(cellBox.x() + cellBox.width(),
                                (int) Math.floor((452 - cw) / 2) + (int) cw);
                            int bottom = Math.min(cellBox.y() + cellBox.height(),
                                (int) Math.floor((Calibration.HEIGHT - ch) / 2) + (int) ch);
                            if (!spatial && (right <= left || bottom <= top)) continue;
                            String cell = id + "/r" + row + "c" + column;
                            String tip = Messages.tr("layouts.048", column, row, (int) cx, (int) cy);
                            controls.add(new Control(cell, spatial ? cellBox
                                : new Calibration.Box(left, top, right - left, bottom - top), z,
                                permission, tip, clickable, gestures.first(),
                                spatial ? visual(cell, "plane", cx, cy, z, spacing, spacing, 8, 0,
                                    "", "", "", 0, 0, 0, 1, 1, 1) : null, gestures.doubled()));
                        }
                }
                finish(visuals, controls, visualStart, controlStart, transform, condition);
                continue;
            }
            String content = Set.of("text", "button", "tab").contains(kind) ? node.getString(kind, "") : "";
            double size = number(node, "font-size", 8, 1, 64) * scale;
            if (node.contains("font") && !kind.equals("text")) throw new IllegalArgumentException(Messages.tr("layouts.047", id));
            TextLayout.Format format = textFormat(node, kind, size / scale);
            int lines = TextLayout.lineCount(content, format);
            double defaultWidth = switch (kind) {
                case "text" -> format.wraps() ? format.lineWidth() * size / scale / 8
                    : Math.max(1, TextLayout.measure(content) * size / scale / 8);
                case "button" -> 100;
                case "tab" -> 74;
                case "badge" -> 6;
                case "bar" -> 100;
                case "item", "block" -> 32;
                default -> 16;
            };
            double width = (Double.isNaN(declared[0]) ? defaultWidth : declared[0]) * scale;
            double defaultHeight = switch (kind) {
                case "text" -> 10 * lines * size / scale / 8;
                case "button" -> 26;
                case "tab" -> 18;
                case "badge" -> 6;
                case "bar" -> 4;
                case "line" -> number(node, "thickness", 1, .01, Calibration.HEIGHT);
                case "item", "block" -> width / scale;
                default -> 16;
            };
            double height = (Double.isNaN(declared[1]) ? defaultHeight : declared[1]) * scale;
            if (!kind.equals("image") && node.contains("tintable"))
                throw new IllegalArgumentException(Messages.tr("layouts.046", id));
            String imageSource = "", imageModel = "", imageKind = "image";
            CraftEngineImages.Glyph glyph = null;
            int pictureColor = 0xFFFFFF;
            if (kind.equals("image")) {
                imageSource = required(node, "image");
                if (ImageCatalog.dynamic(imageSource)) {
                    // A variable picture (catalog PNG or CraftEngine texture) is chosen when shown.
                    glyph = ImageCatalog.UNIT;
                    imageKind = "glyph";
                } else {
                    double aspect;
                    try {
                        if (CraftEngineImages.glyphSource(imageSource)) {
                            glyph = catalog.craftEngine().glyph(imageSource);
                            aspect = glyph.aspect();
                            imageKind = "glyph";
                        } else if (CraftEngineImages.itemSource(imageSource)) {
                            imageModel = catalog.craftEngine().item(imageSource);
                            var sprite = catalog.sprite(imageModel);
                            if (sprite != null) {
                                glyph = ImageCatalog.glyph(sprite);
                                pictureColor = sprite.color();
                                imageModel = sprite.reference();
                                aspect = glyph.aspect();
                                imageKind = "glyph";
                            } else {
                                aspect = 1;
                                imageKind = "item";
                            }
                        } else {
                            var image = catalog.resolve(imageSource);
                            aspect = image.aspect();
                            if (image.glyph()) {
                                glyph = ImageCatalog.glyph(image);
                                pictureColor = image.color();
                                imageModel = image.reference();
                                imageKind = "glyph";
                            } else imageModel = image.model();
                        }
                    } catch (IllegalArgumentException error) {
                        throw new IllegalArgumentException(Messages.tr("layouts.in-file", id, error.getMessage()), error);
                    }
                    // size is a box; the picture keeps its own aspect inside it.
                    if (width / height > aspect) width = height * aspect;
                    else height = width / aspect;
                    imageSource = "";
                }
            }
            String look = node.getString("look", "flat");
            if (node.contains("look") && !kind.equals("button"))
                throw new IllegalArgumentException(Messages.tr("layouts.044", id));
            if (!Set.of("flat", "vanilla", "theme").contains(look))
                throw new IllegalArgumentException(Messages.tr("layouts.043", id));
            Themes.Theme theme = catalog.theme();
            boolean themedButton = kind.equals("button") && look.equals("theme");
            themedFields(id, kind, themedButton, node);
            String tone = node.getString("tone", "normal");
            if (!Set.of("normal", "primary", "disabled").contains(tone))
                throw new IllegalArgumentException(Messages.tr("layouts.042", id));
            if (Set.of("panel", "card", "badge").contains(kind) && !"theme".equals(node.getString(kind)))
                throw new IllegalArgumentException(Messages.tr("layouts.kind-value", id, kind, node.getString(kind)));
            boolean selected = bool(node, "selected", false);
            boolean painted = Set.of("rect", "frame", "line").contains(kind);
            if (painted && node.contains("color"))
                throw new IllegalArgumentException(Messages.tr("layouts.kind-value", id, "color", node.getString("color")));
            String defaultColor = switch (kind) {
                case "button" -> !themedButton ? look.equals("vanilla") ? "#6F6F6F" : "#FFFFFF"
                    : tone.equals("primary") ? "@on-accent" : tone.equals("disabled") ? "@muted" : "@button-text";
                case "tab" -> selected ? "@on-accent" : "@button-text";
                case "panel" -> "@panel";
                case "card" -> "@card";
                case "bar", "badge" -> "@accent";
                default -> "#FFFFFF";
            };
            defaultColor = Themes.resolve(defaultColor, theme);
            String colorText = Themes.resolve(node.getString(painted ? kind : "color", defaultColor), theme);
            // A color with variables is resolved when shown; until then (or if invalid) the kind's default applies.
            String colorTemplate = colorText.indexOf('{') >= 0 ? colorText : "";
            int color = color(colorTemplate.isEmpty() ? colorText : defaultColor);
            java.util.function.UnaryOperator<Visual> tinted = v -> colorTemplate.isEmpty() ? v : v.colored(colorTemplate);
            double[] bounds = numbers(node, "bounds", 3, new double[]{1, 1, 1}, .01, 16);
            double bx = bounds[0], by = bounds[1], bz = bounds[2];
            String source = model ? node.getString(kind, "") : "";
            String itemModel = node.getString("model", "");
            if (craftEngineItem != null) {
                source = "minecraft:paper";
                itemModel = catalog.craftEngine().item(CraftEngineImages.PREFIX + "item/" + craftEngineItem);
            }
            if (node.contains("model") && !kind.equals("item"))
                throw new IllegalArgumentException(Messages.tr("layouts.041", id));
            // A variable item model (e.g. an icon chosen by the plugin) is checked when shown; it fits a unit cube.
            boolean dynamicModel = itemModel.indexOf('{') >= 0;
            if (!itemModel.isEmpty() && !node.contains("bounds") && craftEngineItem == null && !dynamicModel)
                throw new IllegalArgumentException(Messages.tr("layouts.040", id));
            // A player head's owner (name or UUID, variables allowed); item visuals keep it in their unused content.
            String profile = node.getString("profile", "");
            if (!profile.isEmpty() && (!kind.equals("item") || !source.equals("minecraft:player_head") || !itemModel.isEmpty()))
                throw new IllegalArgumentException(Messages.tr("layouts.039", id));
            // Item model tints (custom_model_data colors, in order); item visuals keep the template in colorSource.
            String tints = node.getString("tints", "");
            if (!tints.isEmpty() && !kind.equals("item"))
                throw new IllegalArgumentException(Messages.tr("layouts.038", id));
            if (!tints.isEmpty() && tints.indexOf('{') < 0 && DisplayRenderer.tints(tints) == null)
                throw new IllegalArgumentException(Messages.tr("layouts.037", id, DisplayRenderer.MAX_TINTS));
            switch (kind) {
                case "rect", "line" -> visuals.add(tinted.apply(visual(id, "plane", x, y, z, width, height, size,
                    color, "", "", "", 0, 0, 0, 1, 1, 1)));
                // Untinted unless asked: the item model's tint default is white, which leaves the pixels as drawn.
                case "image" -> {
                    boolean tintable = bool(node, "tintable", false);
                    int tint = tintable ? color : pictureColor;
                    java.util.function.UnaryOperator<Visual> imageTint = tintable ? tinted : v -> v;
                    if (glyph != null) {
                        box(x, y, width, height);
                        // A variable glyph image keeps its source expression; the picture is chosen when shown.
                        // A fixed picture keeps its preview reference (catalog PNG or CE texture) in the item model.
                        visuals.add(imageTint.apply(new Visual(id, "glyph", x, y, z, width, height, size, tint,
                            glyph.character(), imageSource, imageModel, 0, 0, 0, 1, 1, 1, List.of(), null, glyph)));
                    } else if (imageKind.equals("item"))
                        visuals.add(visual(id, "item", x, y, z, width, height, size, 0xFFFFFF, "", "minecraft:paper",
                            imageModel, 0, 0, 0, 1, 1, 1));
                    else visuals.add(imageTint.apply(visual(id, "image", x, y, z, width, height, size, tint, "",
                        imageSource, imageModel, 0, 0, 0, 1, 1, 1)));
                }
                case "frame" -> {
                    double t = number(node, "thickness", 1, .01, 100) * scale;
                    if (t * 2 >= Math.min(width, height)) throw new IllegalArgumentException(Messages.tr("layouts.036", id));
                    visuals.add(tinted.apply(visual(id + "/top", "plane", x, y - (height - t) / 2, z, width, t, size, color, "", "", "", 0, 0, 0, 1, 1, 1)));
                    visuals.add(tinted.apply(visual(id + "/bottom", "plane", x, y + (height - t) / 2, z, width, t, size, color, "", "", "", 0, 0, 0, 1, 1, 1)));
                    visuals.add(tinted.apply(visual(id + "/left", "plane", x - (width - t) / 2, y, z, t, height - t * 2, size, color, "", "", "", 0, 0, 0, 1, 1, 1)));
                    visuals.add(tinted.apply(visual(id + "/right", "plane", x + (width - t) / 2, y, z, t, height - t * 2, size, color, "", "", "", 0, 0, 0, 1, 1, 1)));
                }
                case "text" -> {
                    String font = textFont(id, node, declared);
                    try { TextLayout.validate(content, color, format); }
                    catch (IllegalArgumentException error) {
                        throw new IllegalArgumentException(Messages.tr("layouts.node", id, error.getMessage()), error);
                    }
                    box(x, y, width, height);
                    // A font text keeps its font in the otherwise unused source field.
                    visuals.add(tinted.apply(new Visual(id, "text", x, y, z, width, height, size, color, content, font, "",
                        0, 0, 0, 1, 1, 1, List.of(), format)));
                }
                case "button" -> {
                    if (content.isEmpty()) throw new IllegalArgumentException(Messages.tr("layouts.035", id));
                    if (themedButton) {
                        Themed t = new Themed(id, x, y, z, width, height, size, theme, visuals);
                        if (skin(t, catalog, "button", tone, width, height, scale)) {
                            t.label(content, color, colorTemplate, icon(id, node, catalog, x, y, z, width, size, visuals));
                            break;
                        }
                        switch (tone) {
                            case "primary" -> {
                                t.plane("/fill", 0, 0, width, height, "accent");
                                t.plane("/shade", 0, height / 2 - 1, width, 2, "accent-dark");
                                t.plane("/light", 0, -height / 2 + .5, width, 1, "accent-light");
                            }
                            case "disabled" -> {
                                t.plane("/fill", 0, 0, width, height, "disabled");
                                t.border("/edge", width, height, "disabled-border");
                            }
                            default -> {
                                t.plane("/fill", 0, 0, width, height, "button");
                                t.plane("/shade", 0, height / 2 - 1, width, 2, "button-shade");
                                if (theme.has("button-light")) {
                                    t.plane("/light-top", 0, -height / 2 + 1.5, width - 2, 1, "button-light");
                                    t.plane("/light-left", -width / 2 + 1.5, -.5, 1, height - 3, "button-light");
                                }
                                t.border("/edge", width, height, "button-border");
                            }
                        }
                        t.label(content, color, colorTemplate, icon(id, node, catalog, x, y, z, width, size, visuals));
                        break;
                    }
                    if (look.equals("vanilla")) {
                        if (Math.min(width, height) < 6 * scale)
                            throw new IllegalArgumentException(Messages.tr("layouts.034", id));
                        visuals.add(visual(id + "/bg", "plane", x, y, z, width, height, size, 0, "", "", "", 0, 0, 0, 1, 1, 1));
                        visuals.add(tinted.apply(visual(id + "/fill", "plane", x, y, z, width - 2 * scale, height - 2 * scale,
                            size, color, "", "", "", 0, 0, 0, 1, 1, 1)));
                        visuals.add(visual(id + "/top", "plane", x, y - height / 2 + 1.5 * scale, z,
                            width - 2 * scale, scale, size, 0xAAAAAA, "", "", "", 0, 0, 0, 1, 1, 1));
                        visuals.add(visual(id + "/bottom", "plane", x, y + height / 2 - 1.5 * scale, z,
                            width - 2 * scale, scale, size, 0x555555, "", "", "", 0, 0, 0, 1, 1, 1));
                        visuals.add(visual(id + "/left", "plane", x - width / 2 + 1.5 * scale, y, z,
                            scale, height - 4 * scale, size, 0xAAAAAA, "", "", "", 0, 0, 0, 1, 1, 1));
                        visuals.add(visual(id + "/right", "plane", x + width / 2 - 1.5 * scale, y, z,
                            scale, height - 4 * scale, size, 0x555555, "", "", "", 0, 0, 0, 1, 1, 1));
                    } else {
                        visuals.add(tinted.apply(visual(id + "/bg", "plane", x, y, z, width, height, size, color, "", "", "", 0, 0, 0, 1, 1, 1)));
                    }
                    visuals.add(visual(id + "/label", "text", x, y, z + .001, width, height, size, 0xFFFFFF, content, "", "", 0, 0, 0, 1, 1, 1));
                }
                case "panel" -> {
                    Themed t = new Themed(id, x, y, z, width, height, size, theme, visuals);
                    double header = number(node, "header", 0, 0, height - 2);
                    t.plane("/glow", 0, 0, width + 2, height + 2, "panel-glow");
                    visuals.add(tinted.apply(visual(id + "/fill", "plane", x, y, z + .0001, width, height, size,
                        color, "", "", "", 0, 0, 0, 1, 1, 1)));
                    t.border("/edge", width, height, "panel-border");
                    boolean bevel = theme.has("panel-shade");
                    if (!bevel) t.plane("/light", 0, -height / 2 + 1.5, width - 2, 1, "panel-highlight");
                    if (theme.has("panel-inset")) t.border("/inset", width - 6, height - 6, "panel-inset");
                    if (header >= 2) {
                        t.plane("/header", 0, -height / 2 + header / 2, width - 2, header - 2, "header");
                        t.plane("/header-line", 0, -height / 2 + header - 1.5, width - 2, 1, "header-line");
                        if (theme.has("header-gem")) t.plane("/header-gem", 0, -height / 2 + header - 1.5, 4, 3, "header-gem");
                    }
                    // Vanilla container bevel, over the edge and header: light top/left, shade bottom/right.
                    if (bevel) {
                        t.plane("/light-top", -.5, -height / 2 + 1, width - 1, 2, "panel-highlight");
                        t.plane("/light-left", -width / 2 + 1, -.5, 2, height - 1, "panel-highlight");
                        t.plane("/shade-bottom", .5, height / 2 - 1, width - 1, 2, "panel-shade");
                        t.plane("/shade-right", width / 2 - 1, .5, 2, height - 1, "panel-shade");
                    }
                    if (!theme.corner().isEmpty()) {
                        double c = theme.cornerSize();
                        String[] names = {"tl", "tr", "bl", "br"};
                        for (int i = 0; i < 4; i++) {
                            ImageCatalog.Image image;
                            try { image = catalog.resolve(theme.corner() + "-" + names[i] + ".png"); }
                            catch (IllegalArgumentException error) {
                                throw new IllegalArgumentException(Messages.tr("layouts.033", id, theme.name(), error.getMessage()), error);
                            }
                            visuals.add(picture(id + "/corner-" + names[i], image, x + (i % 2 == 0 ? -1 : 1) * width / 2,
                                y + (i < 2 ? -1 : 1) * height / 2, z + .0004, c, c, size));
                        }
                    }
                }
                case "card" -> {
                    Themed t = new Themed(id, x, y, z, width, height, size, theme, visuals);
                    if (!colorTemplate.isEmpty() || !skin(t, catalog, "card", "", width, height, scale)) {
                        visuals.add(tinted.apply(visual(id + "/fill", "plane", x, y, z, width, height, size,
                            color, "", "", "", 0, 0, 0, 1, 1, 1)));
                        t.border("/edge", width, height, "card-border");
                        if (theme.has("card-light")) {
                            t.plane("/light-bottom", .5, height / 2 - .5, width - 1, 1, "card-light");
                            t.plane("/light-right", width / 2 - .5, .5, 1, height - 1, "card-light");
                        }
                        if (theme.has("card-stripe")) t.plane("/stripe", -width / 2 + 1, 0, 2, height, "card-stripe");
                    }
                }
                case "tab" -> {
                    if (content.isEmpty()) throw new IllegalArgumentException(Messages.tr("layouts.032", id));
                    Themed t = new Themed(id, x, y, z, width, height, size, theme, visuals);
                    if (!skin(t, catalog, "tab", selected ? "selected" : "normal", width, height, scale)) {
                        if (selected) {
                            t.plane("/fill", 0, 0, width, height, "accent");
                            t.plane("/shade", 0, height / 2 - .5, width, 1, "accent-dark");
                        } else {
                            t.plane("/fill", 0, 0, width, height, "button");
                            t.border("/edge", width, height, "button-border");
                        }
                    }
                    t.label(content, color, colorTemplate, icon(id, node, catalog, x, y, z, width, size, visuals));
                }
                case "badge" -> {
                    if (Math.min(width, height) < 3) throw new IllegalArgumentException(Messages.tr("layouts.031", id));
                    visuals.add(tinted.apply(visual(id + "/h", "plane", x, y, z, width, height - 2, size,
                        color, "", "", "", 0, 0, 0, 1, 1, 1)));
                    visuals.add(tinted.apply(visual(id + "/v", "plane", x, y, z, width - 2, height, size,
                        color, "", "", "", 0, 0, 0, 1, 1, 1)));
                }
                case "bar" -> {
                    String value = node.getString("bar", "");
                    if (value.isEmpty()) throw new IllegalArgumentException(Messages.tr("layouts.030", id));
                    if (value.indexOf('{') < 0 && Double.isNaN(fraction(value)))
                        throw new IllegalArgumentException(Messages.tr("layouts.029", id));
                    new Themed(id, x, y, z, width, height, size, theme, visuals).plane("/track", 0, 0, width, height, "track");
                    // Planes grow from their local origin, the left edge, so the fill keeps its left edge in place.
                    visuals.add(tinted.apply(visual(id + "/fill", "plane", x, y, z + .0001, width, height, size,
                        color, "", "", "", 0, 0, 0, 1, 1, 1)).filled(value));
                }
                case "item", "block" -> {
                    if (source.isEmpty()) throw new IllegalArgumentException(Messages.tr("layouts.028", id));
                    if (itemSprite != null) {
                        var picture = ImageCatalog.glyph(itemSprite);
                        double fitWidth = width, fitHeight = height;
                        if (fitWidth / fitHeight > picture.aspect()) fitWidth = fitHeight * picture.aspect();
                        else fitHeight = fitWidth / picture.aspect();
                        box(x, y, fitWidth, fitHeight);
                        Visual flat = new Visual(id, "glyph", x, y, z, fitWidth, fitHeight, size, itemSprite.color(),
                            picture.character(), "", itemSprite.reference(), 0, 0, 0, 1, 1, 1, List.of(), null, picture);
                        visuals.add(bool(node, "dim", false) ? flat.dimmed() : flat);
                        break;
                    }
                    DisplayRenderer.validateSource(kind, source, dynamicModel ? "" : itemModel);
                    Visual item = visual(id, kind, x, y, z, width, height, size, color,
                        profile, source, itemModel, stretchedModel ? 0 : rx, stretchedModel ? 0 : ry,
                        stretchedModel ? 0 : rz, bx, by, bz);
                    if (!tints.isEmpty()) item = item.colored(tints);
                    if (bool(node, "dim", false)) item = item.dimmed();
                    visuals.add(node.contains("turn") ? item : item.inInventoryPose());
                }
                default -> throw new IllegalArgumentException(Messages.tr("layouts.027", id, kind));
            }
            String tooltip = text(node.get("hint"));
            if (gestures.acts() || !tooltip.isEmpty()) {
                if (!Set.of("text", "button", "tab", "card", "item", "block", "image").contains(kind))
                    throw new IllegalArgumentException(Messages.tr("layouts.026", id));
                controls.add(new Control(id, box(x, y, width, height), z, permission, tooltip, clickable,
                    gestures.first(), spatial && !model ? visual(id, "plane", x, y, z, width, height, size, 0,
                        "", "", "", 0, 0, 0, 1, 1, 1) : null, gestures.doubled()));
            }
            finish(visuals, controls, visualStart, controlStart, transform, condition);
            move(id, xVariable, yVariable, ps, spatial, visuals, controls, visualStart, controlStart, moves);
            if (visuals.size() > 256) throw new IllegalArgumentException(Messages.tr("layouts.025"));
        }
    }

    /** The element's one kind key. */
    private static String kind(String id, ConfigurationSection node) {
        String found = null;
        for (String key : node.getKeys(false)) {
            if (!ELEMENT_KINDS.contains(key)) continue;
            if (found != null) throw new IllegalArgumentException(Messages.tr("layouts.kind", id, String.join(", ", ELEMENT_KINDS)));
            found = key;
        }
        if (found == null) throw new IllegalArgumentException(Messages.tr("layouts.kind", id, String.join(", ", ELEMENT_KINDS)));
        return found;
    }

    /** {@code at: [x, y]}: each a number, or a text naming variables (placed when shown, see {@link Move}). */
    private static Object[] at(String id, ConfigurationSection node) {
        Object raw = node.get("at");
        if (raw == null) return new Object[]{0d, 0d};
        if (!(raw instanceof List<?> list) || list.size() != 2) throw new IllegalArgumentException(Messages.tr("layouts.pair", "at", 2));
        Object[] result = new Object[2];
        for (int i = 0; i < 2; i++) {
            Object value = list.get(i);
            if (value instanceof String text && text.indexOf('{') >= 0) result[i] = text;
            else if (value instanceof Number number && Double.isFinite(number.doubleValue())
                && Math.abs(number.doubleValue()) <= 10000) result[i] = number.doubleValue();
            else throw new IllegalArgumentException(Messages.tr("layouts.range", "at", -10000, 10000));
        }
        return result;
    }

    /** {@code size: [w, h]}; either may be {@code auto} (NaN here) for the kind's own measure. */
    private static double[] size(ConfigurationSection node) {
        Object raw = node.get("size");
        if (raw == null) return new double[]{Double.NaN, Double.NaN};
        if (!(raw instanceof List<?> list) || list.size() != 2) throw new IllegalArgumentException(Messages.tr("layouts.pair", "size", 2));
        double[] result = new double[2];
        for (int i = 0; i < 2; i++) {
            Object value = list.get(i);
            if ("auto".equals(value)) result[i] = Double.NaN;
            else if (value instanceof Number number && Double.isFinite(number.doubleValue())
                && number.doubleValue() >= .01 && number.doubleValue() <= 2048) result[i] = number.doubleValue();
            else throw new IllegalArgumentException(Messages.tr("layouts.range", "size", .01, 2048));
        }
        return result;
    }

    /** {@code key: [n₁ … nₖ]} of plain numbers within [min, max]; {@code fallback} when absent. */
    private static double[] numbers(ConfigurationSection source, String key, int count, double[] fallback,
                                    double min, double max) {
        Object raw = source.get(key);
        if (raw == null) return fallback.clone();
        if (!(raw instanceof List<?> list) || list.size() != count)
            throw new IllegalArgumentException(Messages.tr("layouts.pair", key, count));
        double[] result = new double[count];
        for (int i = 0; i < count; i++) {
            if (!(list.get(i) instanceof Number number) || !Double.isFinite(number.doubleValue())
                || number.doubleValue() < min || number.doubleValue() > max)
                throw new IllegalArgumentException(Messages.tr("layouts.range", key, min, max));
            result[i] = number.doubleValue();
        }
        return result;
    }

    /** Fields of themed kinds, rejected elsewhere so a typo never silently does nothing. */
    private static void themedFields(String id, String type, boolean themedButton, ConfigurationSection node) {
        Map<String, Set<String>> owners = Map.of("header", Set.of("panel"), "selected", Set.of("tab"),
            "tone", Set.of("theme-button"), "icon", Set.of("theme-button", "tab"),
            "icon-size", Set.of("theme-button", "tab"));
        String kind = themedButton ? "theme-button" : type;
        owners.forEach((field, types) -> {
            if (node.contains(field) && !types.contains(kind))
                throw new IllegalArgumentException(Messages.tr("layouts.024", id, field, String.join("/", types)
                    .replace("theme-button", Messages.tr("layouts.111"))));
        });
    }

    /** {@code 0.4}, {@code 2/5} or {@code 40%} as 0..1 (clamped); NaN when it is none of these. */
    static double fraction(String text) {
        String value = text.trim();
        try {
            double result;
            if (value.endsWith("%")) result = Double.parseDouble(value.substring(0, value.length() - 1).trim()) / 100;
            else if (value.contains("/")) {
                String[] parts = value.split("/", 2);
                double whole = Double.parseDouble(parts[1].trim());
                result = whole == 0 ? 0 : Double.parseDouble(parts[0].trim()) / whole;
            } else result = Double.parseDouble(value);
            return Double.isFinite(result) ? Math.max(0, Math.min(1, result)) : Double.NaN;
        } catch (NumberFormatException invalid) { return Double.NaN; }
    }

    /** A themed button/tab icon: an item in the inventory pose at the left, or null without {@code icon}. */
    private static Double icon(String id, ConfigurationSection node, ImageCatalog catalog, double x, double y, double z,
                               double width, double size, List<Visual> visuals) {
        if (!node.contains("icon")) return null;
        String source = node.getString("icon", "");
        if (!source.matches("[a-z0-9_.-]+:[a-z0-9/._-]+") || source.contains(".."))
            throw new IllegalArgumentException(Messages.tr("layouts.023", id));
        double iconSize = number(node, "icon-size", 16, 1, 64);
        String item = "minecraft:paper", model = "";
        if (source.startsWith("minecraft:")) item = source;
        else model = catalog.craftEngine().item(CraftEngineImages.PREFIX + "item/" + source);
        DisplayRenderer.validateSource("item", item, model);
        double left = x - width / 2 + 6;
        var sprite = model.isEmpty() ? null : catalog.sprite(model);
        if (sprite != null) {
            var glyph = ImageCatalog.glyph(sprite);
            double w = iconSize, h = iconSize;
            if (glyph.aspect() > 1) h = w / glyph.aspect();
            else w = h * glyph.aspect();
            visuals.add(new Visual(id + "/icon", "glyph", left + iconSize / 2, y, z + .001, w, h, size, sprite.color(),
                glyph.character(), "", sprite.reference(), 0, 0, 0, 1, 1, 1, List.of(), null, glyph));
        } else visuals.add(visual(id + "/icon", "item", left + iconSize / 2, y, z + .001, iconSize, iconSize, size,
            0xFFFFFF, "", item, model, 0, 0, 0, 1, 1, 1).inInventoryPose());
        return left + iconSize + 5;
    }

    /** Planes of one themed node, colored from its theme, layered just above the node's own z. */
    private static final class Themed {
        final String id;
        final double x, y, z, width, height, size;
        final Themes.Theme theme;
        final List<Visual> visuals;
        double layer;
        Themed(String id, double x, double y, double z, double width, double height, double size, Themes.Theme theme,
               List<Visual> visuals) {
            this.id = id; this.x = x; this.y = y; this.z = z; this.width = width; this.height = height;
            this.size = size; this.theme = theme; this.visuals = visuals;
        }
        void plane(String suffix, double dx, double dy, double w, double h, String token) {
            visuals.add(visual(id + suffix, "plane", x + dx, y + dy, z + layer, w, h, size, theme.color(token),
                "", "", "", 0, 0, 0, 1, 1, 1));
            layer += .0001;
        }
        void border(String suffix, double w, double h, String token) {
            plane(suffix + "-top", 0, -h / 2 + .5, w, 1, token);
            plane(suffix + "-bottom", 0, h / 2 - .5, w, 1, token);
            plane(suffix + "-left", -w / 2 + .5, 0, 1, h - 2, token);
            plane(suffix + "-right", w / 2 - .5, 0, 1, h - 2, token);
        }
        /** Centred, or left-aligned from {@code start} when an icon sits at the left. */
        void label(String content, int color, String colorTemplate, Double start) {
            Visual label;
            if (start == null) label = visual(id + "/label", "text", x, y, z + .001, width, 10 * size / 8, size, color, content,
                "", "", 0, 0, 0, 1, 1, 1);
            else {
                double lineWidth = Math.max(1, x + width / 2 - 2 - start);
                box(start + lineWidth / 2, y, lineWidth, 10 * size / 8);
                label = new Visual(id + "/label", "text", start + lineWidth / 2, y, z + .001, lineWidth, 10 * size / 8, size,
                    color, content, "", "", 0, 0, 0, 1, 1, 1, List.of(),
                    new TextLayout.Format("left", (int) Math.round(lineWidth * 8 / size), 1, 255));
            }
            visuals.add(colorTemplate.isEmpty() ? label : label.colored(colorTemplate));
        }
    }

    /** Draws images/theme/&lt;theme&gt;/&lt;kind&gt;-&lt;w&gt;x&lt;h&gt;[-&lt;tone&gt;].png as one glyph; false when the theme has no such skin. */
    private static boolean skin(Themed t, ImageCatalog catalog, String kind, String tone, double width, double height,
                                double scale) {
        String name = "theme/" + t.theme.name() + "/" + kind + "-" + units(width / scale) + "x" + units(height / scale)
            + (tone.isEmpty() ? "" : "-" + tone) + ".png";
        ImageCatalog.Image image = catalog.find(name);
        if (image == null) return false;
        CraftEngineImages.Glyph glyph = ImageCatalog.glyph(image);
        box(t.x, t.y, width, height);
        t.visuals.add(new Visual(t.id + "/skin", "glyph", t.x, t.y, t.z + t.layer, width, height, t.size, 0xFFFFFF,
            glyph.character(), "", image.reference(), 0, 0, 0, 1, 1, 1, List.of(), null, glyph));
        t.layer += .0001;
        return true;
    }

    /** A layout-unit length as it appears in skin file names: 56, 59.5. */
    private static String units(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-6) return Long.toString(Math.round(value));
        return new java.math.BigDecimal(value).stripTrailingZeros().toPlainString();
    }

    /** Records a variable position; positions under turn/stretch are not plain shifts, so they fail at reload. */
    private static void move(String id, String xVariable, String yVariable, double ps, boolean spatial,
                             List<Visual> visuals, List<Control> controls, int firstVisual, int firstControl,
                             List<Move> moves) {
        if (xVariable.isEmpty() && yVariable.isEmpty()) return;
        var ownVisuals = visuals.subList(firstVisual, visuals.size());
        var ownControls = controls.subList(firstControl, controls.size());
        if (spatial || ownVisuals.stream().anyMatch(v -> !v.transforms().isEmpty())
            || ownControls.stream().anyMatch(c -> c.geometry() != null))
            throw new IllegalArgumentException(Messages.tr("layouts.022", id));
        Set<String> visualIds = new HashSet<>(), controlIds = new HashSet<>();
        ownVisuals.forEach(v -> visualIds.add(v.id()));
        ownControls.forEach(c -> controlIds.add(c.id()));
        moves.add(new Move(xVariable, yVariable, ps, ps, visualIds, controlIds));
    }
    private static void finish(List<Visual> visuals, List<Control> controls, int firstVisual, int firstControl,
                               Transforms.Step step, String condition) {
        transform(visuals, controls, firstVisual, firstControl, step);
        if (condition == null) return;
        for (int i = firstVisual; i < visuals.size(); i++) visuals.set(i, visuals.get(i).when(condition));
        for (int i = firstControl; i < controls.size(); i++) controls.set(i, controls.get(i).when(condition));
    }
    private static void transform(List<Visual> visuals, List<Control> controls, int firstVisual,
                                  int firstControl, Transforms.Step step) {
        if (step.identity()) return;
        for (int i = firstVisual; i < visuals.size(); i++) visuals.set(i, visuals.get(i).transformed(step));
        for (int i = firstControl; i < controls.size(); i++) {
            var c = controls.get(i);
            if (c.geometry != null) controls.set(i, new Control(c.id, c.box, c.z, c.permission, c.tooltip,
                c.clickable, c.actions, c.geometry.transformed(step), c.doubleActions, c.visibleIf));
        }
    }

    private static Visual visual(String id, String kind, double x, double y, double z, double w, double h,
                                 double size, int color, String content, String source, String model,
                                 double rx, double ry, double rz, double bx, double by, double bz) {
        box(x, y, w, h);
        return new Visual(id, kind, x, y, z, w, h, size, color, content, source, model, rx, ry, rz, bx, by, bz);
    }
    private static Calibration.Box box(double x, double y, double width, double height) {
        int left = (int) Math.floor(x - width / 2 + 1e-7);
        int top = (int) Math.floor(y - height / 2 + 1e-7);
        return new Calibration.Box(left, top, (int) Math.ceil(x + width / 2 - 1e-7) - left,
            (int) Math.ceil(y + height / 2 - 1e-7) - top);
    }

    /** Rasterize once at reload, then emit disjoint stripe-local rectangles for the hit font. */
    static List<Region> resolve(List<Control> controls) {
        return resolve(controls, Calibration.WIDTH, Calibration.HEIGHT, 0, 0);
    }

    static List<Region> resolve(List<Control> controls, int width, int height, int originX, int originY) {
        return resolve(controls, width, height, originX, originY, Map.of(), 1);
    }

    static List<Region> resolve(List<Control> controls, int width, int height, int originX, int originY,
                                Map<Integer, java.awt.geom.Path2D.Double> outlines, int step) {
        return resolve(controls, width, height, originX, originY, outlines, step, Map.of());
    }

    static List<Region> resolve(List<Control> controls, int width, int height, int originX, int originY,
                                Map<Integer, java.awt.geom.Path2D.Double> outlines, int defaultStep,
                                Map<Integer, Integer> precision) {
        return resolve(controls, width, height, originX, originY, outlines, defaultStep, precision, Set.of());
    }

    static List<Region> resolve(List<Control> controls, int width, int height, int originX, int originY,
                                Map<Integer, java.awt.geom.Path2D.Double> outlines, int defaultStep,
                                Map<Integer, Integer> precision, Set<Integer> hidden) {
        int[][] pixels = new int[height][width];
        for (int[] row : pixels) Arrays.fill(row, -1);
        for (int index = 0; index < controls.size(); index++) {
            if (hidden.contains(index)) continue;
            var outline = outlines.get(index);
            if (outline != null) {
                int step = precision.getOrDefault(index, defaultStep);
                var bounds = outline.getBounds2D();
                int left = Math.max(0, (int) Math.floor((bounds.getMinX() - originX) / step) * step);
                int top = Math.max(0, (int) Math.floor((bounds.getMinY() - originY) / step) * step);
                int right = Math.min(width, (int) Math.ceil(bounds.getMaxX() - originX));
                int bottom = Math.min(height, (int) Math.ceil(bounds.getMaxY() - originY));
                for (int y = top; y < bottom; y += step) for (int x = left; x < right; x += step) {
                    int w = Math.min(step, width - x), h = Math.min(step, height - y);
                    // Keep every cell intersecting the silhouette, including thin rotated elements.
                    if (outline.intersects(x + originX, y + originY, w, h))
                        for (int yy = y; yy < y + h; yy++) Arrays.fill(pixels[yy], x, x + w, index);
                }
                continue;
            }
            var box = controls.get(index).box;
            int left = box.x() - originX, top = box.y() - originY;
            int right = Math.min(width, left + box.width()), bottom = Math.min(height, top + box.height());
            left = Math.max(0, left); top = Math.max(0, top);
            if (left >= right || top >= bottom) continue;
            for (int y = top; y < bottom; y++) Arrays.fill(pixels[y], left, right, index);
        }
        return stripes(pixels, originX, originY);
    }

    /** Disjoint rectangles, none crossing a 9-row stripe, of the owners in {@code pixels} (−1: nobody). */
    static List<Region> stripes(int[][] pixels, int originX, int originY) {
        int height = pixels.length, width = height == 0 ? 0 : pixels[0].length;
        List<Region> result = new ArrayList<>();
        for (int stripe = 0; stripe < height; stripe += 9) {
            boolean[][] used = new boolean[9][width];
            for (int y = stripe; y < Math.min(height, stripe + 9); y++)
                for (int x = 0; x < width; x++) {
                    int value = pixels[y][x];
                    if (value < 0 || used[y - stripe][x]) continue;
                    int right = x + 1;
                    while (right < width && pixels[y][right] == value && !used[y - stripe][right]) right++;
                    int bottom = y + 1;
                    outer: while (bottom < Math.min(height, stripe + 9)) {
                        for (int xx = x; xx < right; xx++)
                            if (pixels[bottom][xx] != value || used[bottom - stripe][xx]) break outer;
                        bottom++;
                    }
                    for (int yy = y; yy < bottom; yy++) Arrays.fill(used[yy - stripe], x, right, true);
                    result.add(new Region(new Calibration.Box(x + originX, y + originY,
                        right - x, bottom - y), value));
                }
        }
        return List.copyOf(result);
    }

    static void validateLinks(Map<String, Page> pages) {
        for (Page page : pages.values()) for (Control control : page.controls)
            for (String action : java.util.stream.Stream.concat(control.actions.stream(),
                    control.doubleActions.stream()).toList()) {
                if (action.startsWith("page:") && !pages.containsKey(argument(action)))
                    throw new IllegalArgumentException(Messages.tr("layouts.021", page.id, argument(action)));
            }
    }

    /**
     * Freshly compiled pages only: {@code entry:} names a declared collection and, for Skript collections, a catalog
     * entry. Not run on restored caches, whose pages may predate entries reaching grid-less pages.
     */
    static void validateEntries(Map<String, Page> pages) {
        for (Page page : pages.values()) for (Control control : page.controls)
            for (String action : java.util.stream.Stream.concat(control.actions.stream(), control.doubleActions.stream()).toList()) {
                if (!action.startsWith("entry:")) continue;
                String[] parts = argument(action).split(" ", 2);
                Collection collection = page.collections().get(parts[0]);
                if (collection == null) throw new IllegalArgumentException(Messages.tr("layouts.020", page.id, parts[0]));
                if (!collection.external() && !parts[1].contains("{") && !page.entries().containsKey(parts[1]))
                    throw new IllegalArgumentException(Messages.tr("layouts.019", page.id, parts[1]));
            }
    }

    /** Pages reach the file's entries when they show a grid or a control runs {@code entry:} directly. */
    private static boolean usesEntries(List<Grid> grids, List<Control> controls) {
        return !grids.isEmpty() || controls.stream().anyMatch(control -> java.util.stream.Stream.concat(
            control.actions().stream(), control.doubleActions().stream()).anyMatch(action -> action.startsWith("entry:")));
    }
    /** Actions without an argument. */
    static final Set<String> BARE_ACTIONS = Set.of("close", "back", "home", "calibrate");
    /** Actions written {@code kind: argument}. */
    static final Set<String> ACTION_KINDS = Set.of("page", "callback", "say", "run", "run-here", "console", "sound",
        "set", "toggle", "notice", "entry", "slot", "form", "theme", "play", "stop");
    static void validateAction(String action) {
        if (BARE_ACTIONS.contains(action)) return;
        int colon = action.indexOf(':');
        String kind = colon < 0 ? "" : action.substring(0, colon);
        // notice may be empty to clear it; set needs a key and a value.
        if (!ACTION_KINDS.contains(kind)
            || argument(action).isEmpty() && !kind.equals("notice")
            || Set.of("set", "entry", "slot").contains(kind) && argument(action).split(" ", 2).length != 2)
            throw new IllegalArgumentException(Messages.tr("layouts.018", action));
    }
    static String argument(String action) { return action.substring(action.indexOf(':') + 1).trim(); }
    private static List<String> actions(Object value) {
        if (value == null) return List.of();
        if (value instanceof String text) {
            text = text.trim();
            validateAction(text);
            return List.of(text);
        }
        if (value instanceof List<?> list) {
            List<String> values = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof String)) throw new IllegalArgumentException(Messages.tr("layouts.017"));
                values.addAll(actions(item));
            }
            return List.copyOf(values);
        }
        throw new IllegalArgumentException(Messages.tr("layouts.016"));
    }
    /**
     * {@code click} runs at once; with {@code double-click} too, a click waits {@link #DOUBLE_CLICK_TICKS} for a
     * second one and runs only the matching list.
     */
    static Gestures gestures(ConfigurationSection node) {
        return new Gestures(actions(node.get("click")), actions(node.get("double-click")));
    }
    private static List<String> events(Object value) {
        List<String> result = actions(value);
        for (String action : result) {
            int colon = action.indexOf(':');
            if (colon < 0 || !EVENT_ACTIONS.contains(action.substring(0, colon)))
                throw new IllegalArgumentException(Messages.tr("layouts.013", action));
        }
        return result;
    }
    private static String text(Object value) {
        if (value == null) return "";
        if (value instanceof String text) return text;
        if (value instanceof List<?> list && list.stream().allMatch(String.class::isInstance))
            return String.join("\n", list.stream().map(String.class::cast).toList());
        throw new IllegalArgumentException(Messages.tr("layouts.012"));
    }
    /**
     * {@code font: ns:id} on a text element: one line in that resource-pack font, for glyph pictures. Both sides of
     * {@code size} must be given and the content's total advance should equal its width in font pixels; a glyph's top
     * sits its ascent above the box top (ascent 0 at the top, negative further down). See {@link Transforms#center}.
     */
    private static String textFont(String id, ConfigurationSection node, double[] declared) {
        if (!node.contains("font")) return "";
        String font = node.getString("font", "");
        if (!font.matches("[a-z0-9_.-]+:[a-z0-9/._-]+")) throw new IllegalArgumentException(Messages.tr("layouts.011", id));
        if (Double.isNaN(declared[0]) || Double.isNaN(declared[1]))
            throw new IllegalArgumentException(Messages.tr("layouts.010", id));
        if (node.contains("wrap") || node.contains("lines") || node.contains("align"))
            throw new IllegalArgumentException(Messages.tr("layouts.009", id));
        if (node.getString("text", "").indexOf('\n') >= 0) throw new IllegalArgumentException(Messages.tr("layouts.008", id));
        return font;
    }
    /** align/wrap/lines/alpha for text only; wrap is converted to font pixels. */
    private static TextLayout.Format textFormat(ConfigurationSection node, String type, double size) {
        boolean any = node.contains("align") || node.contains("wrap") || node.contains("lines") || node.contains("alpha");
        if (!any) return TextLayout.Format.DEFAULT;
        if (!type.equals("text")) throw new IllegalArgumentException(Messages.tr("layouts.007"));
        if (node.contains("wrap") != node.contains("lines"))
            throw new IllegalArgumentException(Messages.tr("layouts.006"));
        int lineWidth = node.contains("wrap") ? (int) Math.round(number(node, "wrap", 1, 1, 2048) * 8 / size) : 0;
        if (node.contains("wrap") && lineWidth < 1) throw new IllegalArgumentException(Messages.tr("layouts.005"));
        return new TextLayout.Format(node.getString("align", "center"), lineWidth,
            node.contains("lines") ? integer(node, "lines", 1, 1, 32) : 0, integer(node, "alpha", 255, 4, 255));
    }
    private static int color(String color) {
        if (!color.matches("#[0-9A-Fa-f]{6}")) throw new IllegalArgumentException(Messages.tr("layouts.004"));
        return Integer.parseInt(color.substring(1), 16);
    }
    static void checkId(String id) {
        if (id == null || !ID.matcher(id).matches()) throw new IllegalArgumentException(Messages.tr("layouts.003", id));
    }
    private static ConfigurationSection section(ConfigurationSection source, String key, boolean required) {
        ConfigurationSection section = source.getConfigurationSection(key);
        if (source.contains(key) && section == null || required && section == null)
            throw new IllegalArgumentException(Messages.tr("layouts.object", key));
        return section;
    }
    private static void keys(ConfigurationSection source, Set<String> allowed) {
        for (String key : source.getKeys(false))
            if (!allowed.contains(key)) throw new IllegalArgumentException(Messages.tr("layouts.unknown-key", source.getCurrentPath(), key));
    }
    private static String required(ConfigurationSection source, String key) {
        Object value = source.get(key);
        if (!(value instanceof String text) || text.isBlank()) throw new IllegalArgumentException(Messages.tr("layouts.002", key));
        return text;
    }
    private static boolean bool(ConfigurationSection source, String key, boolean fallback) {
        Object value = source.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Boolean result)) throw new IllegalArgumentException(Messages.tr("layouts.001", key));
        return result;
    }
    private static double optional(ConfigurationSection source, String key, double fallback) {
        return source == null ? fallback : number(source, key, fallback, -10000, 10000);
    }
    private static int integer(ConfigurationSection source, String key, int fallback, int min, int max) {
        double value = number(source, key, fallback, min, max);
        if (value != Math.rint(value)) throw new IllegalArgumentException(Messages.tr("layouts.whole", key));
        return (int) value;
    }
    private static double number(ConfigurationSection source, String key, double fallback, double min, double max) {
        Object raw = source.get(key);
        if (raw == null) return fallback;
        if (!(raw instanceof Number number) || !Double.isFinite(number.doubleValue())
            || number.doubleValue() < min || number.doubleValue() > max)
            throw new IllegalArgumentException(Messages.tr("layouts.range", key, min, max));
        return number.doubleValue();
    }
    private static boolean finite(double... values) {
        for (double value : values) if (!Double.isFinite(value)) return false;
        return true;
    }
}

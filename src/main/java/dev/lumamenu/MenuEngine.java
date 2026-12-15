package dev.lumamenu;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import static dev.lumamenu.LumaMenuApi.Reason;

/** Session and action logic is independent of Bukkit's Dialog transport. */
final class MenuEngine implements LumaMenuApi {
    interface Host {
        void requireMain();
        void checkClient(Player player);
        default boolean cornerClose() { return true; }
        /** Default {@code close-with-escape} for pages that do not set it. */
        default boolean closeWithEscape() { return true; }
        /**
         * {@code escape-footer}: a corner page whose Esc is allowed and whose last two canvas rows hold nothing this
         * player can click (hover-only areas there are dropped) is shown with a hidden native close footer, so Esc
         * reports the close at once.
         */
        default boolean escapeFooter() { return false; }
        /**
         * {@code screen-change-notice}: the line a calibrated player without the client mod sees atop every menu once
         * the GUI height no longer matches the calibration (see HitSurface.notice); empty turns it off.
         */
        default String screenNotice() { return ""; }
        /** {@code zoom}: menus are drawn larger on GUIs taller than the reference (see {@link MenuZoom}). */
        default boolean zoom() { return false; }
        default void begin(Player player) {}
        default void end(Player player) {}
        /**
         * The whole menu, calibration included (with or without the client mod, across camera-rig hand-overs): the
         * client's boss bars, sidebar, title and action bar are hidden ({@link HudMask}) until {@link #unmask}.
         */
        default void mask(Player player) {}
        default void unmask(Player player) {}
        /**
         * Eyes in water or lava: the vanilla client then scales the FOV down (by its "FOV effects" setting), so the
         * calibrated screen mapping no longer fits. Checked only when a menu opens: while a menu holds the camera the
         * client sends no movement, so the server never sees an open menu's viewer sink into water.
         */
        default boolean submerged(Player player) { return false; }
        /** The Dialog body padding of the player's client: 4 from 1.21.11, else 0 ({@link ClientVersions#pad}). */
        default int dialogPad(UUID player) { return Calibration.PAD; }
        /** Whether the player's client has the enhanced-mode shaders (the exported pack carries them per version). */
        default boolean enhanced(UUID player) { return true; }
        /** Whether a cinematic page may fly its Mannequin camera for the player (1.21.9 on both ends). */
        default boolean cinematic(Player player) { return true; }
        /** Whether the camera rig may look down (straight down, or along the light in the Nether; see DisplayRenderer.Look). */
        default boolean look(Player player, boolean down) { return false; }
        /** Whether the viewer is still crouching. A Dialog makes the client release sneak, so a crouching opener stands up a few ticks later; displays built before that would sit 0.3 low on the rig. */
        default boolean crouching(Player player) { return false; }
        /**
         * {@link Close#CORNER}: no footer, Dialog-body "×" (Esc only with {@code escape}); a corner Dialog closed by Esc
         * tells the server nothing, {@link #input} notices the next movement key. {@link Close#NATIVE}: the visible
         * native close button. {@link Close#HIDDEN}: the same footer with a blank 1-wide button. Both footers send
         * {@code exit} on Esc and take two body rows.
         */
        void show(Player player, Component body, ClickEvent exit, int bodyWidth, Close close, boolean escape);
        /** The same with a Dialog title (one line in the fixed 33-high header, so the body does not move). */
        default void show(Player player, Component body, ClickEvent exit, int bodyWidth, Close close, boolean escape,
                          Component title) {
            show(player, body, exit, bodyWidth, close, escape);
        }
        void hide(Player player);
        void message(Player player, String text);
        void command(Player player, String command);
        void console(String command);
        /** A {@code sound:} action, {@code id[-volume[-pitch]]}. */
        default void sound(Player player, String sound) {
            Sound parsed = Sound.parse(sound);
            sound(player, parsed.id(), parsed.volume(), parsed.pitch());
        }
        void sound(Player player, String sound, float volume, float pitch);
        /** Runs {@code task} on the server thread after {@code ticks}; the returned action cancels it. */
        Runnable later(Runnable task, long ticks);
        default void closed(Player player, UUID session, String page, Plugin owner, Reason reason) {}
        /** PlaceholderAPI for {@code player}; null without PAPI or when the text is left unchanged. */
        default String placeholders(Player player, String text) { return null; }
        /** A Skript variable by its full name; null without Skript or when unset. */
        default Object skript(String name) { return null; }
        /** {@code {server}}: this server's folder name. */
        default String server() { return ""; }
        /** Runs a Skript function with these arguments; fails when Skript or the function is missing. */
        default void skriptCall(String function, Object... arguments) { throw new IllegalStateException(Messages.tr("luma-menu-plugin.006")); }
        /** A Skript list variable's values in Skript's order; empty when unset. */
        default List<Object> skriptList(String name) { return List.of(); }
        default void skriptSet(String name, Object value) {}
        /**
         * Shows a native form Dialog in place of the menu's Dialog (the displays stay). {@code submitted} gets the
         * text of every input, {@code cancelled} runs on the cancel button or Esc; either runs once, on the server thread.
         */
        default void form(Player player, FormView form, Consumer<Map<String, String>> submitted, Runnable cancelled) {
            throw new IllegalStateException(Messages.tr("menu-engine.044"));
        }
        /** Clicks per calibration corner: 2, 3 or 4 ({@code calibration-clicks}). */
        default int calibrationClicks() { return Calibration.DEFAULT_CLICKS; }
        /**
         * Native list of the player's calibration presets. The adjustment picker only switches or updates the active
         * preset. The management view has one button per label (index into the labels) with rename
         * and delete buttons beside it, then "new preset" when {@code canAdd}; close and Esc cancel. {@code chosen}
         * runs once, on the server thread.
         */
        default void presets(Player player, PresetView view, Consumer<PresetChoice> chosen) {
            throw new IllegalStateException(Messages.tr("menu-engine.043"));
        }
        void failure(Throwable error);
    }
    enum Close {
        CORNER, NATIVE, HIDDEN;
        boolean footer() { return this != CORNER; }
    }
    record PresetView(List<String> labels, boolean canAdd, String adjust) {
        PresetView(List<String> labels, boolean canAdd) { this(labels, canAdd, null); }
    }
    enum PresetAction { USE, RENAME, DELETE, ADD, CANCEL, QUICK }
    record PresetChoice(PresetAction action, int index) {}
    /** A form as shown: texts already expanded. */
    record FormView(String title, String submit, String cancel, List<Input> inputs) {}
    /** Native Dialog input name of a form's {@code index}th field: only letters, digits and '_' are accepted there. */
    static String inputName(int index) { return "f" + index; }
    /**
     * The box grows with {@code maxLength}: up to {@link #SINGLE_LINE_INPUT} a single line {@code width} GUI pixels
     * wide (about one CJK glyph per character), beyond it {@code lines} rows of {@link #INPUT_WIDTH}. Line breaks
     * typed into a multi-line box are stored as spaces.
     */
    record Input(String key, String label, String initial, int maxLength, int width, int lines) {
        Input(String key, String label, String initial, int maxLength) {
            this(key, label, initial, maxLength, inputWidth(maxLength), inputLines(maxLength));
        }
        boolean multiline() { return lines > 0; }
        /** Multi-line height as the client computes it for that many rows: 9 pixels each plus padding. */
        int height() { return lines * 9 + 8; }
    }
    static final int SINGLE_LINE_INPUT = 48;
    static final int INPUT_WIDTH = 300;
    static final int MAX_INPUT = 256;
    static int inputWidth(int maxLength) {
        return maxLength > SINGLE_LINE_INPUT ? INPUT_WIDTH : Math.clamp(9L * maxLength + 12, 80, INPUT_WIDTH);
    }
    /** 0 for a single line (which reaches full width at 32 characters); else one row per 32 characters, 2..8 rows. */
    static int inputLines(int maxLength) {
        return maxLength > SINGLE_LINE_INPUT ? Math.clamp((maxLength + 31) / 32, 2, 8) : 0;
    }
    /**
     * The menu Dialog last shown ({@code page}, its token nonce) and the presentation count: an action chain stops
     * after a handler presented the menu again even when its Dialog stayed on the client unchanged.
     */
    record Stamp(UUID session, UUID page, long presented) {
        boolean sameDialog(Stamp other) {
            return other != null && session.equals(other.session) && page.equals(other.page);
        }
    }
    /** The menu Dialog as sent, minus the actions behind its tokens. */
    private record Shown(ActionTokens.Page actions, Component body, ClickEvent exit, Close close, boolean escape, Component title) {
        boolean same(Shown other) {
            return other != null && actions.nonce.equals(other.actions.nonce) && close == other.close
                && escape == other.escape && exit.equals(other.exit) && body.equals(other.body) && title.equals(other.title);
        }
    }
    private long presentations;
    private final Plugin plugin;
    private final Host host;
    private final DisplayRenderer displays;
    private final Calibration.Store calibration;
    private final MenuCache cache;
    private final RenderPreferences preferences;
    /** Players with the client mod: no calibration, enhanced displays drawn in the mod's GUI pass. */
    private final ClientMods clients;
    private MenuCache.State compiled;
    /** {@link #pages()} for {@link #compiled}: built once per compiled state, callers poll it every tick. */
    private Set<String> pageIds;
    private final Map<UUID, Session> sessions = new HashMap<>();
    /** {@link #afterClose} calls waiting for the player's closed menu to leave the screen. */
    private final Map<UUID, List<Runnable>> leaving = new HashMap<>();
    private final Map<UUID, Stamp> stamps = new ConcurrentHashMap<>();
    private final ActionTokens tokens = new ActionTokens();
    /** Players who see their real Dialog hit areas tinted; in memory only. */
    private final Set<UUID> debug = new HashSet<>();
    private boolean closingAll;
    /** Hit surfaces with visible-if controls removed, per compiled state; rebuilt only for new combinations. */
    private record HiddenHit(String page, String mapping, RenderMode mode, boolean down, Set<Integer> hidden) {}
    private final Map<HiddenHit, HitGeometry.Surface> hiddenHits = new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<HiddenHit, HitGeometry.Surface> eldest) {
            return size() > 64;
        }
    };
    /** Pages placed by variable offsets, per compiled state: built once per placement, then reused like the cache. */
    private record Placement(String page, String mapping, RenderMode mode, boolean down, List<Double> shifts) {}
    private record Placed(Layouts.Page page, List<DisplayRenderer.Prepared> prepared,
                          Map<Set<Integer>, HitGeometry.Surface> hits) {}
    private final Map<Placement, Placed> placements = new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Placement, Placed> eldest) {
            return size() > 64;
        }
    };

    MenuEngine(Plugin plugin, Host host, DisplayRenderer displays, Calibration.Store calibration,
               MenuCache cache, MenuCache.State compiled, RenderPreferences preferences) {
        this(plugin, host, displays, calibration, cache, compiled, preferences, new ClientMods());
    }
    MenuEngine(Plugin plugin, Host host, DisplayRenderer displays, Calibration.Store calibration,
               MenuCache cache, MenuCache.State compiled, RenderPreferences preferences, ClientMods clients) {
        this.plugin = plugin;
        this.host = host;
        this.displays = displays;
        this.calibration = calibration;
        this.cache = cache;
        this.compiled = compiled;
        this.pageIds = pageIds(compiled);
        this.preferences = preferences;
        this.clients = clients;
        this.profiles = new PlayerProfiles(compiled.rotationHitStep(), PROFILE_ENTRIES);
    }
    /** Most recently shown pages one calibration mapping keeps built (see {@link PlayerProfiles}). */
    static final int PROFILE_ENTRIES = 64;
    /** Online players' displays and hit outlines; memory only, see {@link PlayerProfiles}. */
    private final PlayerProfiles profiles;

    /**
     * {@code id[-volume[-pitch]]}: up to two trailing numbers after a dash are the volume (default 0.5) and the pitch
     * (default 1); everything before them, dashes included, is the sound ID.
     */
    record Sound(String id, float volume, float pitch) {
        static Sound parse(String text) {
            String[] parts = text.strip().split("-", -1);
            int numbers = 0;
            while (numbers < 2 && numbers < parts.length - 1 && parts[parts.length - 1 - numbers].matches("\\d+(\\.\\d+)?|\\.\\d+"))
                numbers++;
            String id = String.join("-", java.util.Arrays.copyOf(parts, parts.length - numbers));
            if (id.isBlank()) throw new IllegalArgumentException(Messages.tr("menu-engine.sound", text));
            float volume = numbers > 0 ? Float.parseFloat(parts[parts.length - numbers]) : .5f;
            float pitch = numbers > 1 ? Float.parseFloat(parts[parts.length - 1]) : 1f;
            return new Sound(id, volume, pitch);
        }
    }
    /** timelines/*.yml as last loaded; replaced together with the compiled pages. */
    private volatile Timelines.Registry timelines = Timelines.EMPTY;
    void timelines(Timelines.Registry registry) { timelines = Objects.requireNonNull(registry); }
    Timelines.Registry timelines() { return timelines; }

    private volatile Themes themes = Themes.builtIn();
    private ThemeChoices themeChoices = memoryChoices();
    private static ThemeChoices memoryChoices() {
        try { return new ThemeChoices(null); }
        catch (IOException impossible) { throw new IllegalStateException(impossible); }
    }
    /** themes.yml as last loaded and the players' saved choices; reload rereads the file. */
    void themes(Themes themes, ThemeChoices choices) {
        this.themes = Objects.requireNonNull(themes);
        this.themeChoices = Objects.requireNonNull(choices);
    }
    Themes themes() { return themes; }
    /** The theme this player sees: a saved choice still in themes.yml, else the default. */
    String theme(Player player) {
        host.requireMain();
        return themes.effective(themeChoices.get(player.getUniqueId()));
    }
    /** Saves a theme choice; an open menu is drawn again in it. */
    void theme(Player player, String name) throws IOException {
        host.requireMain();
        checkPlayer(player);
        if (!themes.names().contains(name)) throw new IllegalArgumentException(Messages.tr("menu-engine.042", name));
        String before = shownTheme(player);
        themeChoices.save(player.getUniqueId(), name);
        profile(player);
        Session session = sessions.get(player.getUniqueId());
        if (session == null || session.attempt != null || session.suspended || before.equals(shownTheme(player))) return;
        try { present(session, true); }
        catch (RuntimeException error) { close(player, Reason.ERROR, true); throw error; }
    }
    private String shownTheme(Player player) {
        Session session = sessions.get(player.getUniqueId());
        return session == null || session.page == null ? "" : shown(session);
    }
    /**
     * The click sound of the theme the shown page was compiled in, unless the control plays its own {@code sound:}
     * action: a themed copy's theme, a pinned layout's {@code theme:}, else the default. Pages that look the same in
     * every theme have no copies, so the player's choice changes their sound no more than their look.
     */
    private void clickSound(Session session, Layouts.Control control) {
        for (String action : control.actions()) if (action.trim().startsWith("sound:")) return;
        for (String action : control.doubleActions()) if (action.trim().startsWith("sound:")) return;
        Layouts.Page page = compiled.pages().get(shown(session));
        String sound = themes.get(themes.effective(page == null ? null : page.theme())).clickSound();
        if (!sound.isEmpty()) host.sound(session.player, sound);
    }
    /**
     * The sound event key of a {@code sound:} id: a key ({@code block.amethyst_block.step}, namespace optional) is used
     * as written, underscores included; an upper-case Bukkit constant name ({@code UI_BUTTON_CLICK}) is looked up
     * through {@code constant}, since its underscores stand for both dots and underscores of the key.
     */
    static String soundKey(String id, java.util.function.UnaryOperator<String> constant) {
        if (id.contains(":")) return id;
        if (id.equals(id.toUpperCase(Locale.ROOT))) return constant.apply(id);
        return "minecraft:" + id;
    }
    /** The compiled page drawn for this session: its page in the player's theme when the layout follows players. */
    private String shown(Session session) { return shown(session.player.getUniqueId(), session.page); }
    private String shown(UUID player, String page) {
        String theme = themes.effective(themeChoices.get(player));
        if (theme.equals(themes.fallback())) return page;
        String variant = Themes.variant(page, theme);
        return compiled.pages().containsKey(variant) ? variant : page;
    }

    /** The mode menus are drawn in: always enhanced with the client mod, else the saved preference. */
    @Override public RenderMode mode(Player player) {
        host.requireMain();
        return mode(player.getUniqueId());
    }
    private RenderMode mode(UUID player) {
        if (clients.screen(player) != null) return RenderMode.ENHANCED;
        return host.enhanced(player) ? preferences.get(player) : RenderMode.COMPATIBLE;
    }
    /** Whether the player's menus are drawn by the client mod. */
    boolean modded(Player player) { host.requireMain(); return clients.screen(player.getUniqueId()) != null; }
    /** Saves the preference; with the client mod it only applies once the mod is gone. */
    @Override public void mode(Player player, RenderMode mode) throws IOException {
        host.requireMain();
        checkPlayer(player);
        Objects.requireNonNull(mode);
        if (mode == RenderMode.ENHANCED && clients.screen(player.getUniqueId()) == null && !host.enhanced(player.getUniqueId()))
            throw new IllegalStateException(Messages.tr("menu-engine.048"));
        Session session = sessions.get(player.getUniqueId());
        RenderMode drawn = clients.screen(player.getUniqueId()) != null ? RenderMode.ENHANCED : mode;
        if (session != null && session.attempt == null) {
            String shown = shown(session);
            Layouts.Page page = compiled.pages().get(shown);
            profiles.get(player.getUniqueId(), drawn(player.getUniqueId(), page), page, drawn, page.lookDown());
        }
        preferences.save(player.getUniqueId(), mode);
        profile(player);
        if (session == null || session.attempt != null || session.mode == drawn) return;
        session.mode = drawn;
        try { present(session, true); }
        catch (RuntimeException error) { close(player, Reason.ERROR, true); throw error; }
    }

    /** Layout pages; theme copies ({@code id~theme}) are internal. */
    @Override public Set<String> pages() {
        host.requireMain();
        return pageIds;
    }
    private static Set<String> pageIds(MenuCache.State state) {
        Set<String> ids = new LinkedHashSet<>();
        for (String id : state.pages().keySet()) if (!id.contains(Themes.VARIANT)) ids.add(id);
        return java.util.Collections.unmodifiableSet(ids);
    }
    @Override public boolean openPage(Player player, String page) {
        host.requireMain();
        try {
            if (calibrated(player)) open(plugin, player, page, Map.of(), action -> {}, closed -> {});
            else measure(player, page);
            return true;
        } catch (RuntimeException error) {
            host.message(player, error.getMessage() == null ? Messages.tr("menu-engine.041") : error.getMessage());
            return false;
        }
    }
    @Override public UUID session(Player player) {
        host.requireMain();
        Session session = sessions.get(player.getUniqueId());
        return session == null || session.attempt != null ? null : session.id;
    }
    @Override public String page(Player player) {
        host.requireMain();
        Session session = sessions.get(player.getUniqueId());
        return session == null || session.attempt != null ? null : session.page;
    }
    @Override public boolean refresh(Player player) {
        host.requireMain();
        Session session = sessions.get(player.getUniqueId());
        if (session == null || session.attempt != null) return false;
        if (!session.active()) { close(player, invalidReason(session), true); return false; }
        // Same page: only what changed is sent (texts, colors, bars, visible-if), nothing respawns.
        try { present(session, false); }
        catch (RuntimeException error) { close(player, Reason.ERROR, true); throw error; }
        return true;
    }
    /** Layout file IDs with their page IDs, in compiled order. */
    Map<String, List<String>> files() {
        host.requireMain();
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (var page : compiled.pages().values())
            if (!page.id().contains(Themes.VARIANT))
                result.computeIfAbsent(page.file() == null ? "?" : page.file(), key -> new ArrayList<>()).add(page.id());
        return result;
    }
    /** A calibration is saved, or the client mod places the menu itself. */
    @Override public boolean calibrated(Player player) {
        host.requireMain();
        return mapping(player.getUniqueId()) != null;
    }
    int activeCount() { host.requireMain(); return sessions.size(); }
    /** Every compiled page, theme copies included (the web editor checks a candidate file's links against them). */
    Map<String, Layouts.Page> compiledPages() { host.requireMain(); return compiled.pages(); }
    String server() { return host.server(); }
    boolean debug(Player player) { host.requireMain(); return debug.contains(player.getUniqueId()); }
    /** Toggles the hit-area overlay and re-presents an open menu or calibration so it applies at once. */
    void debug(Player player, boolean enabled) {
        host.requireMain();
        if (enabled) debug.add(player.getUniqueId()); else debug.remove(player.getUniqueId());
        Session session = sessions.get(player.getUniqueId());
        if (session == null) return;
        if (!session.active()) { close(player, invalidReason(session), true); return; }
        try {
            if (session.attempt != null) presentCalibration(session);
            else present(session, false);
        } catch (RuntimeException error) { close(player, Reason.ERROR, true); throw error; }
    }
    /** The player left: drop their hit-debug flag and their in-memory profile. */
    void forget(UUID player) { debug.remove(player); profiles.forget(player); clients.forget(player); }
    /** Players whose profile is currently held in memory. */
    int profileCount() { host.requireMain(); return profiles.count(); }
    /** Distinct calibration mappings and entries the profiles hold (players with one mapping share its entries). */
    int profileMappings() { host.requireMain(); return profiles.mappings(); }
    int profileEntries() { host.requireMain(); return profiles.entries(); }
    /**
     * Points the player's profile at their current mapping (join, new calibration or preset, client mod report, mode
     * or theme change), so a mapping nobody draws with any more is released at once; without a mapping the profile
     * is released. Entries are built when pages are shown, not here.
     */
    void profile(Player player) {
        host.requireMain();
        UUID id = player.getUniqueId();
        Calibration.Mapping mapping = mapping(id);
        if (mapping == null) profiles.forget(id);
        else profiles.use(id, mapping);
    }
    /**
     * A client mod report ({@link ClientMods#CLIENT}). A calibration in progress is no longer needed. An open menu
     * stays open and is drawn again by whoever draws it now: the mod's first report (it arrives shortly after join,
     * often after a menu opened on join) moves it from the camera rig to the mod; a mod gone moves it back to the rig,
     * or closes it when the player has no calibration to draw with. A new GUI height moves the Dialog body, so the
     * menu is shown again in the new frame. A width change alone needs nothing: the mod centres the canvas itself.
     */
    void client(Player player, byte[] message) {
        host.requireMain();
        UUID id = player.getUniqueId();
        ClientMods.Screen before = clients.update(id, message), after = clients.screen(id);
        if (Objects.equals(before, after)) return;
        profile(player);
        Session session = sessions.get(id);
        if (session == null) return;
        if (session.attempt != null) {
            if (after != null) close(player, Reason.REPLACED, true);
            return;
        }
        boolean handOver = (before == null) != (after == null);
        if (handOver && after == null && mapping(id) == null) { close(player, Reason.REPLACED, true); return; }
        if (!handOver && before.height() == after.height()) return;
        try {
            if (handOver) {
                // The rig's client state (inventory mask, HUD) belongs to players without the mod only.
                if (after != null) host.end(player);
                session.mode = mode(id);
                if (after == null) host.begin(player);
            }
            present(session, true);
        }
        catch (RuntimeException error) { close(player, Reason.ERROR, true); throw error; }
    }
    /** Plugin disable: release every profile. */
    void shutdown() { profiles.close(); }
    int rotationHitStep() { host.requireMain(); return compiled.rotationHitStep(); }
    Stamp stamp(UUID player) { return stamps.get(player); }
    /**
     * The player's current mapping: the client mod's fixed one, else the saved calibration (another server sharing
     * the calibration file may have changed it). A calibration measured on a client with the other Dialog body
     * padding (before or since 1.21.11) does not fit this client: the player calibrates again.
     */
    private Calibration.Mapping mapping(UUID player) {
        if (clients.screen(player) != null) return ClientMods.MAPPING;
        Calibration.Mapping saved = calibration.get(player);
        return saved != null && calibration.frame(player).pad() == host.dialogPad(player) ? saved : null;
    }
    /** The player's Dialog body frame: from the GUI height the client mod reports, else from the calibration. */
    private Calibration.Frame frame(UUID player) {
        var screen = clients.screen(player);
        return screen != null ? screen.frame() : calibration.frame(player);
    }
    private PlayerProfiles.Entry entry(Player player, Calibration.Mapping mapping, Layouts.Page page, RenderMode mode,
                                       boolean down) {
        return profiles.get(player.getUniqueId(), mapping, page, mode, down);
    }
    /** How much {@code page} is zoomed for the player ({@link MenuZoom}), drawn with {@code mapping}. */
    private MenuZoom zoom(UUID player, Calibration.Mapping mapping, Layouts.Page page) {
        return host.zoom() ? MenuZoom.of(frame(player), mapping, page) : MenuZoom.NONE;
    }
    /** The mapping the player's displays of {@code page} are built with: their calibration, zoomed. */
    private Calibration.Mapping drawn(UUID player, Layouts.Page page) {
        Calibration.Mapping mapping = mapping(player);
        return mapping == null ? null : zoom(player, mapping, page).drawn(mapping);
    }
    private record Zoomed(Object canvas, MenuZoom zoom, String page, Calibration.Frame frame) {
        @Override public boolean equals(Object other) {
            return other instanceof Zoomed z && z.canvas == canvas && z.zoom.equals(zoom) && z.page.equals(page)
                && z.frame.equals(frame);
        }
        @Override public int hashCode() { return Objects.hash(System.identityHashCode(canvas), zoom, page, frame); }
    }
    /** Zoomed click areas of recently shown surfaces (a page's canvas areas are one object per mapping entry). */
    private final Map<Zoomed, MenuZoom.Surface> zoomedHits = new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Zoomed, MenuZoom.Surface> eldest) { return size() > 256; }
    };
    /** A menu or calibration is open for the player. */
    boolean busy(UUID player) { host.requireMain(); return sessions.containsKey(player); }

    @Override public Handle open(Plugin owner, Player player, String page, Map<String, String> values,
                                 Consumer<Action> callback, Consumer<Closed> closed) {
        return open(owner, player, page, values, callback, closed, null);
    }

    /** {@code timeline}: what this menu plays over its page (see {@link Timelines}); null for a plain menu. */
    private Session open(Plugin owner, Player player, String page, Map<String, String> values,
                         Consumer<Action> callback, Consumer<Closed> closed, Timelines.Timeline timeline) {
        host.requireMain();
        checkPlayer(player);
        Objects.requireNonNull(owner);
        if (!owner.isEnabled()) throw new IllegalStateException(Messages.tr("menu-engine.040"));
        Layouts.Page target = page(player, layoutPage(page));
        Calibration.Mapping mapping = mapping(player.getUniqueId());
        if (mapping == null) throw new IllegalStateException(Messages.tr("menu-engine.039"));
        // Built (or found) before anything changes on the client, so a page that cannot be drawn fails here.
        Layouts.Page drawn = compiled.pages().get(shown(player.getUniqueId(), target.id()));
        entry(player, zoom(player.getUniqueId(), mapping, drawn).drawn(mapping), drawn, mode(player), drawn.lookDown());
        Map<String, String> checked = checkedValues(values);
        if (submerged(player)) {
            // Not shown at all: the closed callback still arrives, a tick later as for any other close.
            if (sessions.containsKey(player.getUniqueId())) close(player, Reason.SUBMERGED, true);
            host.message(player, submergedNotice());
            Session refused = new Session(owner, player, callback, closed);
            host.later(() -> {
                if (!owner.isEnabled()) return;
                try { closed.accept(new Closed(refused.id, player, Reason.SUBMERGED)); }
                catch (RuntimeException error) { host.failure(error); }
            }, 1);
            return refused;
        }
        Session previous = sessions.get(player.getUniqueId());
        // A calibration hands over too: that is how its check page appears without the menu closing in between.
        boolean takeover = previous != null && previous.player == player && !previous.suspended && previous.active();
        if (takeover) {
            // The open menu hands over without closing: camera rig, inventory mask, HUD and Dialog stay on the client.
            detach(previous);
            ended(previous, Reason.REPLACED);
            if (sessions.containsKey(player.getUniqueId())) throw new IllegalStateException(Messages.tr("menu-engine.006"));
        } else replace(player);
        Session session = new Session(owner, player, callback, closed);
        session.timeline = timeline;
        session.page = target.id();
        session.values.putAll(checked);
        if (takeover && previous.owner == owner && previous.page != null
                && compiled.pages().get(previous.page).family().equals(target.family())) {
            // Same owner and layout file: back returns through the previous pages; state starts fresh as on any open.
            session.history.addAll(previous.history);
            if (!previous.page.equals(target.id())) session.history.push(previous.page);
        }
        sessions.put(player.getUniqueId(), session);
        if (!takeover) displays.settle(player);
        session.waitStand = !takeover && (host.crouching(player) || session.keys != 0);
        try {
            if (!takeover) {
                host.mask(player);
                host.begin(player);
            }
            present(session, true);
            if (session.waitStand) stand(session, 0, 0);
            events(session, target.openEvents());
            if (timeline != null) playing(session, timeline, Animator.ENTER_DELAY);
        }
        catch (RuntimeException error) {
            close(player, Reason.ERROR, true);
            throw error;
        }
        return session;
    }

    void demo(Player player, String page) {
        if (!calibrated(player)) {
            measure(player, page);
            return;
        }
        open(plugin, player, page, Map.of("status", Messages.tr("menu-engine.038"), "probe", Messages.tr("menu-engine.037")),
            action -> {
                if (action.page().equals("coordinates") && action.value().equals("probe")) {
                    Calibration.Box box = compiled.pages().get(action.page()).controls().stream()
                        .filter(control -> control.id().equals(action.control())).findFirst().orElseThrow().box();
                    action.handle().update(Map.of("probe", action.control() + " · X " + box.x() + ".." + (box.x() + box.width() - 1)
                        + " / Y " + box.y() + ".." + (box.y() + box.height() - 1)));
                } else action.handle().update(Map.of("status", Messages.tr("menu-engine.036")));
            },
            closed -> {});
    }

    /**
     * {@code /lumamenu calibrate}, the {@code calibrate} action and the API: the player's preset list, or straight
     * into a first calibration when they have none. An open menu closes first.
     */
    @Override public void calibrate(Player player) { presets(player, null); }
    /** False when the client mod makes calibration unnecessary: nothing took the screen over, the menu stays usable. */
    private boolean presets(Player player, String after) {
        host.requireMain();
        checkPlayer(player);
        UUID id = player.getUniqueId();
        if (clients.screen(id) != null) {
            host.message(player, Messages.tr("menu-engine.035"));
            return false;
        }
        if (after != null) page(player, after);
        var store = calibration.presets();
        Calibration.Mapping current = calibration.get(id);
        if (store.list(id).isEmpty() && current != null) {
            // A calibration made before presets becomes the first one.
            try { store.save(id, 1, CalibrationPresets.name(1), current, calibration.frame(id)); }
            catch (IOException error) { throw new IllegalStateException(Messages.tr("menu-engine.028"), error); }
        }
        if (store.list(id).isEmpty()) { measure(player, after); return true; }
        showPresets(player, after);
        return true;
    }
    private void showPresets(Player player, String after) {
        UUID id = player.getUniqueId();
        if (sessions.containsKey(id)) close(player, Reason.CLOSED, false);
        var store = calibration.presets();
        List<CalibrationPresets.Preset> shown = store.list(id);
        int active = store.active(id);
        List<String> labels = new ArrayList<>();
        for (var preset : shown) labels.add(label(preset, preset.slot() == active));
        host.presets(player, new PresetView(labels, shown.size() < CalibrationPresets.MAX),
            choice -> guarded(player, () -> chosen(player, after, shown, choice)));
    }
    /** "▶ 预设 2 · 界面高 252": the one in use is marked; v3 entries never measured the screen height. */
    static String label(CalibrationPresets.Preset preset, boolean active) {
        return (active ? "▶ " : "") + preset.name()
            + (preset.frame().screen() == 0 ? Messages.tr("menu-engine.034") : Messages.tr("menu-engine.033", preset.frame().screen()));
    }
    private void chosen(Player player, String after, List<CalibrationPresets.Preset> shown, PresetChoice choice) {
        if (!player.isOnline()) return;
        UUID id = player.getUniqueId();
        var store = calibration.presets();
        switch (choice.action()) {
            case CANCEL -> { if (after != null && calibrated(player) && !busy(id)) demo(player, after); }
            case ADD -> {
                if (store.free(id) == 0) { host.message(player, Messages.tr("menu-engine.032", CalibrationPresets.MAX)); showPresets(player, after); }
                else measure(player, after);
            }
            case USE, RENAME, DELETE -> {
                if (choice.index() < 0 || choice.index() >= shown.size()) return;
                var picked = shown.get(choice.index());
                // The list may have changed meanwhile (another server or Dialog): act only on that same stored preset.
                var stored = store.list(id).stream()
                    .filter(p -> p.slot() == picked.slot() && p.name().equals(picked.name())).findFirst().orElse(null);
                if (stored == null) { host.message(player, Messages.tr("menu-engine.031")); showPresets(player, after); return; }
                if (choice.action() == PresetAction.RENAME) { rename(player, after, stored); return; }
                try {
                    if (choice.action() == PresetAction.USE) {
                        if (stored.frame().pad() != host.dialogPad(id)) {
                            host.message(player, Messages.tr("menu-engine.049", stored.name()));
                            showPresets(player, after);
                            return;
                        }
                        use(player, stored);
                        host.message(player, Messages.tr("menu-engine.030", stored.name()));
                        if (after != null) demo(player, after);
                        return;
                    }
                    boolean wasActive = store.active(id) == stored.slot();
                    store.remove(id, stored.slot());
                    var rest = store.list(id);
                    if (wasActive && rest.isEmpty()) { calibration.remove(id); profile(player); }
                    else if (wasActive) use(player, rest.getFirst());
                    host.message(player, Messages.tr("menu-engine.029", stored.name(), (wasActive && !rest.isEmpty() ? Messages.tr("menu-engine.047", rest.getFirst().name()) : Messages.tr("luma-menu-plugin.063")), (rest.isEmpty() ? Messages.tr("menu-engine.046") : "")));
                } catch (IOException error) { throw new IllegalStateException(Messages.tr("menu-engine.028"), error); }
                showPresets(player, after);
            }
        }
    }
    /**
     * A native form with the preset's name; saving renames it (blank restores the default name), cancel or Esc and
     * every outcome return to the preset list.
     */
    private void rename(Player player, String after, CalibrationPresets.Preset preset) {
        int limit = CalibrationPresets.NAME_LIMIT;
        var form = new FormView(Messages.tr("menu-engine.050", preset.name()), Messages.tr("menu-engine.051"),
            Messages.tr("menu-engine.052"), List.of(new Input("name", Messages.tr("menu-engine.053", limit),
                cut(preset.name(), limit), limit)));
        host.form(player, form, answers -> guarded(player, () -> {
            if (!player.isOnline()) return;
            try {
                String name = calibration.presets().rename(player.getUniqueId(), preset.slot(), preset.name(),
                    answers.getOrDefault("name", ""));
                host.message(player, name == null ? Messages.tr("menu-engine.031") : Messages.tr("menu-engine.054", name));
            } catch (IllegalArgumentException invalid) {
                host.message(player, invalid.getMessage());
            } catch (IOException error) { throw new IllegalStateException(Messages.tr("menu-engine.028"), error); }
            showPresets(player, after);
        }), () -> guarded(player, () -> { if (player.isOnline()) showPresets(player, after); }));
    }
    /** Makes the preset the calibration in use; pages are built for it as they are shown. */
    private void use(Player player, CalibrationPresets.Preset preset) throws IOException {
        UUID id = player.getUniqueId();
        calibration.presets().activate(id, preset.slot());
        calibration.save(id, preset.mapping(), preset.frame());
        profile(player);
    }
    /** Starts a calibration that is saved as a new preset (or over the one in use when all slots are taken). */
    void measure(Player player) { measure(player, null, 0); }
    private void measure(Player player, String after) { measure(player, after, 0); }
    /** {@code slot} 0: the first free preset; otherwise that preset is measured again. */
    private void measure(Player player, String after, int slot) {
        host.requireMain();
        checkPlayer(player);
        if (after != null) page(player, after);
        replace(player);
        Session session = new Session(plugin, player, action -> {}, closed -> {});
        session.attempt = new Calibration.Attempt(host.calibrationClicks(), host.dialogPad(player.getUniqueId()));
        session.afterCalibration = after;
        session.slot = slot;
        sessions.put(player.getUniqueId(), session);
        displays.settle(player);
        try { host.mask(player); host.begin(player); presentCalibration(session); }
        catch (RuntimeException error) {
            close(player, Reason.ERROR, true);
            throw error;
        }
        int clicks = session.attempt.clicks();
        host.message(player, session.attempt.diagonal() ? Messages.tr("calibration.diagonal")
            : Messages.tr("menu-engine.027", clicks, 4 * clicks));
    }
    /** Built-in page shown after a calibration, with the hit areas tinted (layouts/calibration-check.yml). */
    static final String CHECK_PAGE = "calibration-check";
    /**
     * Takes the finished calibration over with the check page: its {@code calibrate} action measures {@code slot}
     * again, closing it (button, × or Esc) returns to {@code after}.
     */
    private void check(Player player, int slot, String after) {
        Handle handle = open(plugin, player, CHECK_PAGE, Map.of(), action -> {}, closed -> {
            if (closed.reason() != Reason.CLOSED || after == null) return;
            host.later(() -> guarded(player, () -> {
                if (player.isOnline() && !busy(player.getUniqueId()) && calibrated(player)) demo(player, after);
            }), 1);
        });
        Session session = (Session) handle;
        session.overlay = true;
        session.slot = slot;
        session.afterCalibration = after;
        present(session, false);
    }

    /** Image item models the compiled pages reference, grid entry images included, for the resource-pack export. */
    Set<String> imageModels(ImageCatalog images) {
        host.requireMain();
        return imageModels(compiled.pages().values(), images);
    }
    static Set<String> imageModels(Collection<Layouts.Page> pages, ImageCatalog images) {
        Set<String> models = new TreeSet<>();
        for (var page : pages) {
            for (var visual : page.visuals())
                if (visual.itemModel().startsWith(ImageCatalog.MODEL_PREFIX)) models.add(visual.itemModel());
            for (var entry : page.entries().values()) {
                String source = entry.image();
                if (source.isEmpty() || CraftEngineImages.glyphSource(source) || CraftEngineImages.itemSource(source))
                    continue;
                var image = images.find(source);
                if (image != null && !image.glyph()) models.add(image.model());
            }
        }
        return models;
    }

    /** A reload compiled off the server thread; {@link #apply} takes it over. */
    record Reload(Themes themes, MenuCache.State state, Timelines.Registry timelines) {}

    void reload(Path layouts) throws Exception {
        reload(layouts, compiled.rotationHitStep());
    }
    void reload(Path layouts, int step) throws Exception {
        host.requireMain();
        apply(prepare(layouts, step));
    }
    /** Rereads one layout file only; every other page keeps its compiled definition. */
    void reloadFile(Path layouts, String file) throws Exception {
        host.requireMain();
        apply(prepareFile(layouts, file, compiled.pages(), compiled.rotationHitStep()));
    }
    /**
     * Reads and compiles every layout with the themes and timelines, and writes the compiled cache. Touches nothing
     * the server thread uses, so it runs on any thread; nothing changes until {@link #apply}.
     */
    Reload prepare(Path layouts, int step) throws Exception {
        Themes nextThemes = Themes.load(Themes.file(layouts));
        MenuCache.State next = MenuCache.compile(Layouts.load(layouts), List.of(), step);
        return finish(layouts, nextThemes, next);
    }
    /** {@link #prepare} for one layout file over {@code current}, the compiled pages when the reload began. */
    Reload prepareFile(Path layouts, String file, Map<String, Layouts.Page> current, int step) throws Exception {
        Layouts.checkId(file);
        Path path = layouts.resolve(file + ".yml");
        Map<String, Layouts.Page> fresh = java.nio.file.Files.exists(path) ? Layouts.file(path) : Map.of();
        Themes nextThemes = Themes.load(Themes.file(layouts));
        if (fresh.isEmpty() && current.values().stream().noneMatch(p -> file.equals(p.file())))
            throw new IllegalArgumentException(Messages.tr("menu-engine.026", file));
        MenuCache.State next = MenuCache.compile(Layouts.replaceFile(current, file, fresh), List.of(), step);
        return finish(layouts, nextThemes, next);
    }
    private Reload finish(Path layouts, Themes nextThemes, MenuCache.State next) throws Exception {
        Layouts.checkSets(layouts, next.pages().values());
        Timelines.Registry nextTimelines = Timelines.load(Timelines.directory(layouts), next.pages());
        cache.save(next);
        return new Reload(nextThemes, next, nextTimelines);
    }
    /** Takes a prepared reload over: open menus close and every profile is dropped (point the players at theirs again). */
    void apply(Reload next) {
        host.requireMain();
        themes = next.themes();
        closeAll(Reason.RELOAD);
        timelines = next.timelines();
        compiled = next.state();
        pageIds = pageIds(compiled);
        profiles.reset(compiled.rotationHitStep());
        hiddenHits.clear();
        placements.clear();
        zoomedHits.clear();
    }

    void click(Player player, String identifier) {
        host.requireMain();
        Session session = sessions.get(player.getUniqueId());
        if (session == null) return;
        if (!session.active()) { close(player, invalidReason(session), true); return; }
        Runnable action = tokens.take(player.getUniqueId(), identifier);
        if (action == null) return;
        guarded(player, action);
    }
    private void guarded(Player player, Runnable action) {
        try { action.run(); }
        catch (Exception error) {
            host.failure(error);
            close(player, Reason.ERROR, true);
            host.message(player, error.getMessage() == null ? Messages.tr("menu-engine.025") : error.getMessage());
        }
    }

    private void present(Session session, boolean entities) {
        session.check();
        // A form stands in for the menu's Dialog: changes wait for it to come back (a page change respawns then).
        if (session.suspended) { session.respawn |= entities; return; }
        Layouts.Page page = page(session.player, shown(session));
        if (!session.busy && page.collections().entrySet().stream().anyMatch(e -> !e.getValue().external()
                && !session.lists().containsKey(e.getKey()))) load(session, page);
        MenuVariables values = session.variables();
        Set<Integer> hiddenControls = new TreeSet<>(), hiddenVisuals = new TreeSet<>();
        for (int i = 0; i < page.controls().size(); i++)
            if (!values.visible(page.controls().get(i).visibleIf())) hiddenControls.add(i);
        for (int i = 0; i < page.visuals().size(); i++)
            if (!values.visible(page.visuals().get(i).visibleIf())) hiddenVisuals.add(i);
        var base = mapping(session.player.getUniqueId());
        var zoom = zoom(session.player.getUniqueId(), base, page);
        var mapping = zoom.drawn(base);
        // Level and downward views share the same flattened geometry; only the camera rig differs.
        boolean profileDown = page.lookDown() && session.mode == RenderMode.COMPATIBLE;
        double[] shifts = page.shifts(values::apply);
        Placed placed = shifts == null ? null : placements.computeIfAbsent(new Placement(page.id(), mapping.key(),
            session.mode, profileDown, Arrays.stream(shifts).boxed().toList()), key -> {
                Layouts.Page moved = page.moved(shifts);
                return new Placed(moved, MenuCache.prepare(moved, mapping, session.mode), new HashMap<>());
            });
        UUID id = session.player.getUniqueId();
        boolean overlay = session.overlay || debug.contains(id);
        Map<Integer, Layouts.Control> acting = new LinkedHashMap<>();
        Map<Integer, String> tips = new HashMap<>();
        Set<Integer> allowed = new HashSet<>();
        for (int i = 0; i < page.controls().size(); i++) {
            Layouts.Control control = page.controls().get(i);
            if (hiddenControls.contains(i) || !permitted(session.player, control.permission())) continue;
            allowed.add(i);
            String tip = values.apply(control.tooltip());
            if (overlay) {
                var box = (placed == null ? page : placed.page()).controls().get(i).box();
                tip = Messages.tr("menu-engine.024", control.id(), box.x(), (box.x() + box.width() - 1), box.y(), (box.y() + box.height() - 1), (control.clickable() && control.acts() ? "" : Messages.tr("menu-engine.045")), (tip.isEmpty() ? "" : "\n" + tip));
            }
            tips.put(i, tip);
            if (control.clickable() && control.acts()) acting.put(i, control);
        }
        var cached = placed == null ? entry(session.player, mapping, page, session.mode, profileDown) : null;
        var prepared = placed == null ? cached.prepared() : placed.prepared();
        var timeline = session.timeline != null && session.timeline.page.equals(Themes.base(page.id()))
            ? session.timeline.plan(page) : null;
        if (timeline != null) prepared = DisplayRenderer.timelineModels(prepared, timeline);
        var cinematic = page.cinematic() != null && host.cinematic(session.player) ? page.cinematic() : null;
        boolean down = profileDown && cinematic == null && (page.forceLookDown() || displays.needsLight(prepared, values, hiddenVisuals));
        boolean reframe = entities || down != session.down;
        if (reframe) session.down = host.look(session.player, down);
        if (session.waitStand) { /* displays are built once the viewer stands */ }
        else if (reframe) displays.show(session.player, prepared, values, session.mode, session.down, hiddenVisuals,
            clients.screen(id), cinematic, timeline != null ? timeline : Animations.plan(page), mapping);
        else displays.move(session.player, prepared, values, hiddenVisuals);
        boolean corner = page.cornerClose(host.cornerClose());
        boolean escape = page.closeWithEscape(host.closeWithEscape());
        // A page that offers this player its own close control needs no Dialog "×" (Esc stays off as well).
        boolean chrome = corner && !ownClose(page, allowed);
        var canvasHit = placed != null ? placed.hits().computeIfAbsent(Set.copyOf(hiddenControls), hidden ->
                HitGeometry.compile(placed.page(), mapping, placed.prepared(), compiled.rotationHitStep(), session.mode, hidden))
            : hiddenControls.isEmpty() ? cached.hit()
            : hiddenHits.computeIfAbsent(new HiddenHit(page.id(), mapping.key(), session.mode, profileDown,
                Set.copyOf(hiddenControls)), key -> HitGeometry.compile(page, mapping,
                cached.prepared(), compiled.rotationHitStep(), session.mode, key.hidden()));
        var frame = frame(id);
        // A zoomed page's canvas areas are scaled into the wider body; its surface then spans body rows of its own.
        var zoomed = !zoom.zoomed() ? null : zoomedHits.computeIfAbsent(new Zoomed(canvasHit, zoom, page.id(), frame),
            key -> zoom.zoom(canvasHit, placed == null ? page : placed.page(), frame));
        var hit = zoomed == null ? canvasHit : zoomed.hit();
        int originY = zoomed == null ? page.surfaceOriginY() : zoomed.originY();
        int lineAdvance = zoom.advance();
        var surface = chrome ? hit.chrome().surface() : hit.surface();
        int footerRows = zoomed == null ? HitSurface.usableRows(page.surfaceRows(), page.surfaceOriginY(), true)
            : Math.min(zoomed.rows(), zoomed.footerRows());
        // Whether anything this player can use right now sits in the two rows a footer takes. The hidden footer only
        // waits for clickable controls; hover-only areas there just lose their tooltip.
        boolean low = allowed.stream().anyMatch(index -> surface.stream()
            .anyMatch(patch -> patch.control() == index && patch.row() >= footerRows));
        boolean lowClick = acting.keySet().stream().anyMatch(index -> surface.stream()
            .anyMatch(patch -> patch.control() == index && patch.row() >= footerRows));
        Close close = !corner ? Close.NATIVE : escape && host.escapeFooter() && !lowClick ? Close.HIDDEN : Close.CORNER;
        if (close == Close.NATIVE && low)
            throw new IllegalStateException(Messages.tr("menu-engine.022", page.id()));
        int rows = close.footer() ? footerRows : zoomed != null ? zoomed.rows()
            : HitSurface.usableRows(page.surfaceRows(), page.surfaceOriginY(), false);
        // reach-up rows above this player's frame are off the Dialog body and stay unclickable.
        int from = zoomed != null ? 0 : HitSurface.firstRow(page.surfaceOriginY(), frame);
        // When row `from` is the body's first line, areas just above it are lifted into the widget's top margin.
        boolean first = zoomed == null && Math.floorDiv(page.surfaceOriginY(), 9) + from + frame.extra() == 0;
        var lifts = first ? HitSurface.lifts(hit.regions(), page.surfaceOriginX(), page.surfaceOriginY() + 9 * from,
            frame.pad())
            : List.<HitSurface.Lift>of();
        // The client mod reports every GUI size change itself; old fixed-body calibrations carry no height to compare.
        String noticeText = host.screenNotice();
        boolean offerAdjustment = !noticeText.isEmpty() && frame.screen() != 0 && clients.screen(id) == null
            && !CHECK_PAGE.equals(session.page);
        Component title = Component.text(debug.contains(id) ? displays.debugCounts(prepared, values) : " ");
        java.util.function.Function<ActionTokens.Page, Shown> build = actions -> {
            Map<Integer, ClickEvent> clicks = new HashMap<>();
            acting.forEach((index, control) -> clicks.put(index, actions.bind(() -> {
                session.check();
                // Collections are loading or saving: ignore the click but hand out fresh tokens.
                if (session.busy) { present(session, false); return; }
                if (!permitted(session.player, control.permission())) throw new IllegalStateException(Messages.tr("menu-engine.023"));
                clickSound(session, control);
                if (control.gesture()) gesture(session, control);
                else execute(session, control, control.actions(), values);
            })));
            ClickEvent exit = actions.bind(session::close);
            // Every body is as wide as the calibration probe's (or the zoomed body); a narrower canvas is padded to
            // its place in the line.
            Component lines = zoomed == null
                ? HitSurface.bind(surface, lifts, clicks, tips, allowed, from, rows, page.surfaceOriginX(),
                    page.surfaceAdvance(), HitSurface.ADVANCE, chrome ? hit.chrome() : null, exit, overlay)
                : HitSurface.bind(surface, lifts, clicks, tips, allowed, 0, rows, 0, lineAdvance, lineAdvance,
                    chrome ? hit.chrome() : null, exit, overlay);
            Component notice = !offerAdjustment ? null : HitSurface.notice(noticeText, frame, lineAdvance,
                actions.bind(() -> adjust(session)));
            Component body = HitSurface.frame(lines, originY, from, rows, lineAdvance, close.footer(), frame, notice);
            return new Shown(actions, body, exit, close, escape, title);
        };
        // Only values changed and the client still shows this menu's Dialog with unused tokens: if the Dialog comes out
        // the same, it is not sent again and keeps its nonce, so a click already on its way (typing text refreshes
        // every tick) still counts. New actions are bound to the same token indices with the current values.
        Shown last = session.shown;
        Shown next = !entities && last != null && tokens.published(id) == last.actions()
            ? build.apply(last.actions().renewed()) : null;
        boolean resend = next == null || !next.same(last);
        if (resend) next = build.apply(new ActionTokens.Page());
        tokens.publish(id, next.actions());
        stamps.put(id, new Stamp(session.id, next.actions().nonce, ++presentations));
        session.shown = next;
        if (!resend) return;
        host.show(session.player, next.body(), next.exit(), zoom.bodyWidth(), close, escape, next.title());
        session.escape = close == Close.CORNER && escape;
        session.grace = ESCAPE_GRACE_TICKS;
    }

    /**
     * Movement keys as a bit set: forward, backward, left, right, jump, sneak. Sprint is left out (a toggled sprint
     * may flip on its own).
     */
    static int keys(org.bukkit.Input input) {
        if (input == null) return 0;
        return (input.isForward() ? 1 : 0) | (input.isBackward() ? 2 : 0) | (input.isLeft() ? 4 : 0)
            | (input.isRight() ? 8 : 0) | (input.isJump() ? 16 : 0) | (input.isSneak() ? 32 : 0);
    }
    /**
     * A Dialog closed by Esc tells the server nothing, and with the camera on the menu rig the client sends no
     * rotation either. An open Dialog releases every key, so a newly pressed movement key means the Dialog is gone.
     */
    void input(Player player, org.bukkit.Input input) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) return;
        int now = keys(input), pressed = now & ~session.keys;
        session.keys = now;
        if (pressed != 0 && session.escape && !session.suspended && session.attempt == null && session.grace == 0)
            close(session.player, Reason.CLOSED, true);
    }
    /**
     * Digging, swinging, using or creative-inventory packets cannot come from behind an open Dialog either. With the
     * client in creative (experience bar hidden) they would also act as creative there, so the menu closes at once.
     */
    void interacted(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session != null && !session.suspended && session.attempt == null && session.grace == 0)
            close(session.player, Reason.CLOSED, true);
    }
    /** Ticks after showing in which key changes (the release as the Dialog opens) only update the baseline. */
    static final int ESCAPE_GRACE_TICKS = 5;

    /** Whether a clickable control this player may use closes the menu directly. */
    static boolean ownClose(Layouts.Page page, Set<Integer> allowed) {
        for (int index : allowed) {
            Layouts.Control control = page.controls().get(index);
            if (control.clickable() && (control.actions().contains("close") || control.doubleActions().contains("close")))
                return true;
        }
        return false;
    }

    /**
     * A second click on the same control within {@link Layouts#DOUBLE_CLICK_TICKS} runs the double actions; otherwise
     * the single actions run when the window ends. Every click still re-presents, so the second click has a token.
     */
    private void gesture(Session session, Layouts.Control control) {
        Gesture pending = session.gesture;
        if (pending != null && pending.page.equals(session.page) && pending.control.equals(control.id())) {
            session.gesture = null;
            pending.cancel.run();
            execute(session, control, control.doubleActions(), session.variables());
            return;
        }
        if (pending != null) {
            // A click elsewhere settles the earlier control as a single click first.
            session.gesture = null;
            pending.cancel.run();
            pending.single.run();
            if (!session.active()) return;
        }
        String page = session.page;
        Gesture[] self = new Gesture[1];
        Runnable single = () -> {
            if (session.gesture == self[0]) session.gesture = null;
            if (!session.active() || !page.equals(session.page)) return;
            execute(session, control, control.actions(), session.variables());
        };
        Runnable cancel = host.later(() -> guarded(session.player, () -> {
            if (session.gesture == self[0]) single.run();
        }), Layouts.DOUBLE_CLICK_TICKS);
        self[0] = new Gesture(page, control.id(), cancel, single);
        session.gesture = self[0];
        present(session, false);
    }

    private void execute(Session session, Layouts.Control control, List<String> list, MenuVariables values) {
        Stamp before = stamp(session.player.getUniqueId());
        for (int index = 0; index < list.size(); index++) {
            String raw = list.get(index);
            if (!session.active() || !Objects.equals(before, stamp(session.player.getUniqueId()))) break;
            String action = values.apply(raw);
            if (action.equals("home")) break;
            if (action.equals("close")) { session.close(); return; }
            if (action.equals("back")) { session.back(); return; }
            if (action.equals("calibrate")) {
                if (session.overlay) { measure(session.player, session.afterCalibration, session.slot); return; }
                if (presets(session.player, session.page)) return;
                continue;
            }
            if (action.startsWith("theme:")) {
                try { theme(session.player, Layouts.argument(action)); }
                catch (IOException error) { throw new IllegalStateException(Messages.tr("menu-engine.021"), error); }
                continue;
            }
            String argument = Layouts.argument(action);
            switch (action.substring(0, action.indexOf(':'))) {
                case "page" -> { session.open(argument); return; }
                case "say" -> host.message(session.player, argument);
                // The menu closes right after the command, unless the command opened another LumaMenu (see closeAfterCommand).
                case "run" -> { closeAfterCommand(session, () -> host.command(session.player, argument)); return; }
                case "run-here" -> host.command(session.player, argument);
                case "console" -> { closeAfterCommand(session, () -> host.console(argument)); return; }
                case "sound" -> host.sound(session.player, argument);
                case "play" -> play(session.player, argument);
                case "stop" -> stop(session.player, argument);
                case "callback" -> session.callback.accept(new Action(session, session.page, control.id(), argument));
                // Session changes show once the whole chain has run.
                case "set" -> {
                    String[] parts = argument.split(" ", 2);
                    if (parts.length != 2) throw new IllegalArgumentException(Messages.tr("menu-engine.020", action));
                    session.store(parts[0], parts[1], false);
                }
                case "toggle" -> session.store(argument,
                    Boolean.toString(!Boolean.parseBoolean(session.state(argument).get(argument))), false);
                case "notice" -> session.state().put("notice", argument);
                case "slot" -> {
                    String[] parts = argument.split(" ", 2);
                    Layouts.Page page = compiled.pages().get(session.page);
                    Layouts.Grid grid = page.grids().stream().filter(g -> g.id().equals(parts[0])).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException(Messages.tr("menu-engine.019", parts[0])));
                    String id = slot(session, grid, Integer.parseInt(parts[1]));
                    execute(session, control, id.isEmpty() ? grid.emptyActions()
                        : List.of("entry: " + grid.collection() + " " + id), values);
                    return;
                }
                case "entry" -> {
                    if (entry(session, control, argument, values)) return;
                }
                // Answers go to the same-named state keys; the rest of the chain runs once the menu is back.
                case "form" -> {
                    List<String> rest = List.copyOf(list.subList(index + 1, list.size()));
                    form(session, argument, answers -> answers.forEach((key, value) -> session.store(key, value, true)),
                        rest.isEmpty() ? null : () -> execute(session, control, rest, session.variables()));
                    return;
                }
                default -> throw new IllegalArgumentException(Messages.tr("menu-engine.018", action));
            }
        }
        if (session.active() && Objects.equals(before, stamp(session.player.getUniqueId()))) present(session, false);
    }

    /**
     * {@code forms} as a native Dialog with text inputs. It replaces only the menu's Dialog, so the menu's
     * click areas cannot overlap it, and the displays stay behind it. Submitting runs {@code submitted}, brings the
     * menu's Dialog back, then runs {@code after}; cancel or Esc brings it back without either.
     */
    private void form(Session session, String id, Consumer<Map<String, String>> submitted, Runnable after) {
        session.check();
        if (session.suspended) throw new IllegalStateException(Messages.tr("menu-engine.017"));
        Layouts.Form form = compiled.pages().get(session.page).forms().get(id);
        if (form == null) throw new IllegalArgumentException(Messages.tr("menu-engine.016", id));
        MenuVariables values = session.variables();
        var view = new FormView(values.apply(form.title()), values.apply(form.submit()), values.apply(form.cancel()),
            form.fields().stream().map(field -> new Input(field.key(), values.apply(field.label()),
                cut(values.apply(field.initial()), field.maxLength()), field.maxLength())).toList());
        Object identity = new Object();
        session.suspended = true;
        session.respawn = false;
        session.form = identity;
        if (session.gesture != null) { session.gesture.cancel.run(); session.gesture = null; }
        // The menu's Dialog is gone: its click tokens die; the stamp stays so a foreign Dialog still closes the menu.
        tokens.remove(session.player.getUniqueId());
        try {
            host.form(session.player, view, answers -> guarded(session.player, () -> {
                if (session.form != identity) return;
                session.form = null;
                if (!session.suspended || !session.active()) return;
                Map<String, String> declared = new LinkedHashMap<>();
                for (Layouts.Field field : form.fields()) {
                    String value = answers.get(field.key());
                    if (value != null) value = value.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
                    if (value == null || value.codePointCount(0, value.length()) > field.maxLength()) {
                        host.message(session.player, Messages.tr("menu-engine.015", field.label()));
                        resume(session);
                        return;
                    }
                    declared.put(field.key(), value);
                }
                submitted.accept(Map.copyOf(declared));
                if (resume(session) && after != null) after.run();
            }), () -> guarded(session.player, () -> {
                if (session.form != identity) return;
                session.form = null;
                resume(session);
            }));
        } catch (RuntimeException error) { close(session.player, Reason.ERROR, true); throw error; }
    }
    /** At most {@code limit} code points: a longer initial value would be rejected by the input box. */
    private static String cut(String text, int limit) {
        return text.codePointCount(0, text.length()) <= limit ? text : text.substring(0, text.offsetByCodePoints(0, limit));
    }
    /** Shows the menu's Dialog again; false when the session ended meanwhile (closed, replaced or invalid). */
    private boolean resume(Session session) {
        if (!session.suspended) return false;
        session.suspended = false;
        if (!session.active()) return false;
        boolean entities = session.respawn;
        session.respawn = false;
        present(session, entities);
        return true;
    }

    /** The entry ID a grid slot shows now: fixed items, else the collection's loaded list; empty when unused. */
    private static String slot(Session session, Layouts.Grid grid, int index) {
        List<String> items = grid.items() != null ? grid.items() : session.lists().getOrDefault(grid.collection(), List.of());
        return index < items.size() ? items.get(index) : "";
    }

    /**
     * {@code grid:<id>:<slot>:*} values for every grid on the page. Labels and hints the layout wrote (entries, empty
     * and unknown labels) are also listed in {@code templates}: they may hold the page's variables. A slot's own ID
     * shown as its label is data and is not listed.
     */
    private static void gridValues(Session session, Layouts.Page page, Map<String, String> values, Set<String> templates) {
        for (Layouts.Grid grid : page.grids())
            for (int i = 0; i < grid.slots(); i++) {
                String id = slot(session, grid, i);
                Layouts.Entry entry = page.entries().get(id);
                String label = entry != null ? entry.label() : id.isEmpty() ? grid.emptyLabel()
                    : grid.unknownLabel().isEmpty() ? id : grid.unknownLabel();
                String item = "", image = "";
                if (entry != null && !entry.model().isEmpty()) item = entry.model();
                else if (entry != null && !entry.image().isEmpty()) {
                    if (CraftEngineImages.itemSource(entry.image()))
                        item = entry.image().substring((CraftEngineImages.PREFIX + "item/").length());
                    else image = entry.image();
                }
                boolean icon = !(item + image).isEmpty();
                values.put(Layouts.Grid.key(grid.id(), i, "label"), label);
                values.put(Layouts.Grid.key(grid.id(), i, "hint"), entry == null ? label : String.join("\n", entry.tooltip()));
                values.put(Layouts.Grid.key(grid.id(), i, "item"), item);
                values.put(Layouts.Grid.key(grid.id(), i, "image"), image);
                values.put(Layouts.Grid.key(grid.id(), i, "has-item"), Boolean.toString(!item.isEmpty()));
                values.put(Layouts.Grid.key(grid.id(), i, "has-image"), Boolean.toString(!image.isEmpty()));
                values.put(Layouts.Grid.key(grid.id(), i, "icon"), Boolean.toString(icon));
                values.put(Layouts.Grid.key(grid.id(), i, "plain"), Boolean.toString(!icon));
                values.put(Layouts.Grid.key(grid.id(), i, "filled"), Boolean.toString(!id.isEmpty()));
                values.put(Layouts.Grid.key(grid.id(), i, "vacant"), Boolean.toString(id.isEmpty()));
                if (entry != null || id.isEmpty() || !grid.unknownLabel().isEmpty()) {
                    templates.add(Layouts.Grid.key(grid.id(), i, "label"));
                    templates.add(Layouts.Grid.key(grid.id(), i, "hint"));
                }
            }
    }

    private static String key(Player player, String pattern) {
        return pattern.replace("{uuid}", player.getUniqueId().toString()).replace("{player}", player.getName());
    }

    /**
     * {@code entry: <collection> <id>}: an external collection calls back with the ID; a Skript
     * collection in edit state adds/removes the ID and saves through Skript, otherwise the entry's own actions run.
     * Returns true when it took over presenting.
     */
    private boolean entry(Session session, Layouts.Control control, String argument, MenuVariables values) {
        String[] parts = argument.split(" ", 2);
        Layouts.Page page = compiled.pages().get(session.page);
        Layouts.Collection spec = page.collections().get(parts[0]);
        if (spec == null) throw new IllegalArgumentException(Messages.tr("menu-engine.014", parts[0]));
        String id = parts[1];
        if (spec.external()) {
            session.callback.accept(new Action(session, session.page, control.id(), id));
            return false;
        }
        if (!Boolean.parseBoolean(session.state().get(spec.editState()))) {
            Layouts.Entry entry = page.entries().get(id);
            if (entry == null) { session.state().put("notice", page.message("unknown")); return false; }
            execute(session, control, entry.actions(), values);
            return true;
        }
        List<String> next = new ArrayList<>(session.lists().getOrDefault(parts[0], List.of()));
        if (!next.remove(id)) {
            if (!page.entries().containsKey(id)) { session.state().put("notice", page.message("unknown")); return false; }
            if (next.size() >= spec.capacity()) { session.state().put("notice", page.message("full")); return false; }
            next.add(id);
        }
        Player player = session.player;
        if (host.skript(key(player, spec.token())) != null && host.skript(key(player, spec.result())) == null) {
            session.state().put("notice", page.message("busy"));
            return false;
        }
        String token = UUID.randomUUID().toString();
        session.busy = true;
        try { host.skriptCall(spec.write(), player, next.isEmpty() ? spec.empty() : String.join(",", next), token); }
        catch (RuntimeException error) { session.busy = false; throw error; }
        awaitSave(session, control, parts[0], spec, token, 0);
        return false;
    }

    private void awaitSave(Session session, Layouts.Control control, String collection, Layouts.Collection spec,
                           String token, int ticks) {
        if (!session.active()) return;
        Player player = session.player;
        Layouts.Page page = compiled.pages().get(session.page);
        if (!token.equals(String.valueOf(host.skript(key(player, spec.token()))))) {
            session.busy = false;
            session.state().put("notice", page.message("unconfirmed"));
            present(session, false);
            return;
        }
        Object result = host.skript(key(player, spec.result()));
        if (result == null && ticks < spec.timeout()) {
            host.later(() -> guarded(player, () -> awaitSave(session, control, collection, spec, token, ticks + 1)), 1);
            return;
        }
        session.busy = false;
        if (result == null) session.state().put("notice", page.message("unconfirmed"));
        else {
            host.skriptSet(key(player, spec.token()), null);
            host.skriptSet(key(player, spec.result()), null);
            if (Boolean.TRUE.equals(result)) {
                session.lists().put(collection, read(player, spec));
                execute(session, control, spec.saved(), session.variables());
                return;
            }
            session.state().put("notice", page.message("save-failed"));
        }
        present(session, false);
    }

    private List<String> read(Player player, Layouts.Collection spec) {
        return List.copyOf(new LinkedHashSet<>(host.skriptList(key(player, spec.list())).stream().map(String::valueOf).toList()));
    }

    /** Loads the page family's Skript collections one after another; clicks wait until every list is read. */
    private void load(Session session, Layouts.Page page) {
        List<Map.Entry<String, Layouts.Collection>> pending = page.collections().entrySet().stream()
            .filter(e -> !e.getValue().external() && !session.lists().containsKey(e.getKey())).toList();
        if (pending.isEmpty()) return;
        session.busy = true;
        var first = pending.getFirst();
        try { host.skriptCall(first.getValue().load(), session.player); }
        catch (RuntimeException error) { session.busy = false; throw error; }
        host.later(() -> guarded(session.player, () -> awaitLoad(session, page, first.getKey(), first.getValue(), 1)), 1);
    }

    private void awaitLoad(Session session, Layouts.Page page, String collection, Layouts.Collection spec, int ticks) {
        if (!session.active()) return;
        Player player = session.player;
        if (spec.loading().equals(String.valueOf(host.skript(key(player, spec.status()))))) {
            if (ticks >= spec.timeout()) throw new IllegalStateException(page.message("load-failed"));
            host.later(() -> guarded(player, () -> awaitLoad(session, page, collection, spec, ticks + 1)), 1);
            return;
        }
        if (!Boolean.TRUE.equals(host.skript(key(player, spec.ready())))) throw new IllegalStateException(page.message("load-failed"));
        session.lists().put(collection, read(player, spec));
        session.busy = false;
        // The next collection (if any) starts from present, which finds it still missing.
        present(session, false);
    }

    /** Page on-open/on-close: say and sound only, so they can never navigate or recurse. */
    private void events(Session session, List<String> list) {
        if (list.isEmpty() || !session.player.isOnline()) return;
        MenuVariables values = session.variables();
        for (String raw : list) {
            String action = values.apply(raw);
            String argument = Layouts.argument(action);
            if (action.startsWith("say:")) host.message(session.player, argument);
            else if (action.startsWith("sound:")) host.sound(session.player, argument);
        }
    }

    private void adjust(Session session) {
        session.check();
        Player player = session.player;
        UUID id = player.getUniqueId();
        if (session.busy || clients.screen(id) != null) { present(session, false); return; }
        var store = calibration.presets();
        var shown = store.list(id);
        int slot = store.active(id);
        var active = shown.stream().filter(p -> p.slot() == slot && p.frame().screen() > 0
            && p.frame().pad() == host.dialogPad(id)).findFirst().orElse(null);
        if (shown.isEmpty()) { presets(player, null); return; }
        session.suspend();
        Object identity = new Object();
        session.form = identity;
        session.respawn = true;
        var labels = shown.stream().map(p -> label(p, p.slot() == slot)).toList();
        host.presets(player, new PresetView(labels, false, active == null ? "" : active.name()),
            choice -> guarded(player, () -> {
                if (!session.active() || !session.suspended || session.form != identity) return;
                session.form = null;
                if (clients.screen(id) != null) { resume(session); return; }
                if (choice.action() == PresetAction.QUICK && active != null) {
                    session.adjusting = active;
                    session.attempt = Calibration.Attempt.quick(active);
                    presentCalibration(session);
                    return;
                }
                if (choice.action() == PresetAction.USE && choice.index() >= 0 && choice.index() < shown.size()) {
                    var picked = shown.get(choice.index());
                    if (!store.list(id).contains(picked)) host.message(player, Messages.tr("menu-engine.031"));
                    else if (picked.frame().pad() != host.dialogPad(id)) host.message(player, Messages.tr("menu-engine.049", picked.name()));
                    else try { use(player, picked); }
                    catch (IOException error) { throw new IllegalStateException(Messages.tr("menu-engine.028"), error); }
                }
                resume(session);
            }));
    }

    private void finishAdjustment(Session session, Calibration.Result result) {
        var previous = session.adjusting;
        var player = session.player;
        UUID id = player.getUniqueId();
        session.attempt = null;
        session.adjusting = null;
        session.notice = null;
        if (result != null) {
            var store = calibration.presets();
            try {
                if (!store.replaceActive(id, previous, result)) host.message(player, Messages.tr("menu-engine.031"));
                else {
                    try { calibration.save(id, result.mapping(), result.frame()); }
                    catch (IOException failure) {
                        store.replaceActive(id, new CalibrationPresets.Preset(previous.slot(), previous.name(),
                            result.mapping(), result.frame()), new Calibration.Result(previous.mapping(), previous.frame()));
                        throw failure;
                    }
                    profile(player);
                    host.message(player, Messages.tr("calibration.quick.saved", previous.name()));
                }
            } catch (IOException error) { throw new IllegalStateException(Messages.tr("menu-engine.013"), error); }
        }
        session.respawn = true;
        resume(session);
    }

    private void presentCalibration(Session session) {
        session.check();
        ActionTokens.Page actions = new ActionTokens.Page();
        List<HitSurface.Hit> hits = new ArrayList<>();
        for (Calibration.Box box : session.attempt.cells())
            hits.add(new HitSurface.Hit(box, actions.bind(() -> {
                session.check();
                Calibration.Attempt before = session.attempt;
                int corner = before.targetIndex();
                try { session.attempt.choose(box); }
                catch (Calibration.Rejected rejected) {
                    if (before.quick()) {
                        host.message(session.player, Messages.tr("calibration.quick.retry"));
                        finishAdjustment(session, null);
                        return;
                    }
                    // A click that does not fit the others (usually a slip) only repeats this corner; a second
                    // rejection in a row starts over, since an earlier corner may be the wrong one.
                    session.attempt = session.rejected ? before.restart() : before.restartCorner();
                    session.notice = Messages.tr(session.rejected ? "calibration.restart" : "calibration.retry-corner");
                    session.rejected = !session.rejected;
                    host.message(session.player, session.notice);
                    presentCalibration(session);
                    return;
                }
                if (session.attempt.complete() || session.attempt.targetIndex() != corner) session.rejected = false;
                session.notice = null;
                if (session.attempt.complete()) {
                    if (session.attempt.quick()) { finishAdjustment(session, session.attempt.settled()); return; }
                    String name;
                    int slot;
                    try {
                        var settled = session.attempt.settled();
                        Calibration.Mapping mapping = settled.mapping();
                        UUID id = session.player.getUniqueId();
                        var store = calibration.presets();
                        slot = session.slot > 0 ? session.slot : store.free(id);
                        if (slot == 0) slot = Math.max(1, store.active(id));
                        name = CalibrationPresets.name(slot);
                        store.save(id, slot, name, mapping, settled.frame());
                        calibration.save(id, mapping, settled.frame());
                        // Nothing is compiled here: each page is built for the new mapping when it is shown.
                        profile(session.player);
                    } catch (IOException error) { throw new IllegalStateException(Messages.tr("menu-engine.013"), error); }
                    String after = session.afterCalibration;
                    host.message(session.player, Messages.tr("menu-engine.012", name, CalibrationPresets.MAX));
                    if (compiled.pages().containsKey(CHECK_PAGE)) check(session.player, slot, after);
                    else {
                        session.close();
                        if (after != null) demo(session.player, after);
                    }
                } else presentCalibration(session);
            }), Messages.tr("menu-engine.011", session.attempt.label())));
        displays.calibration(session.player, session.attempt);
        session.escape = false;
        ClickEvent exit = actions.bind(() -> {
            if (session.adjusting != null) finishAdjustment(session, null);
            else session.close();
        });
        ClickEvent range = session.attempt.canChangeRange() ? actions.bind(() -> {
            session.check();
            session.attempt.changeRange();
            presentCalibration(session);
        }) : null;
        ClickEvent undo = session.attempt.canUndo() ? actions.bind(() -> {
            session.check();
            session.attempt = session.attempt.undo();
            session.rejected = false;
            session.notice = null;
            presentCalibration(session);
        }) : null;
        tokens.publish(session.player.getUniqueId(), actions);
        stamps.put(session.player.getUniqueId(), new Stamp(session.id, actions.nonce, ++presentations));
        session.shown = null;
        host.show(session.player, HitSurface.body(hits, session.adjusting == null ? null : exit, debug.contains(session.player.getUniqueId()),
                session.attempt.rows(), range, session.attempt.rangeLabel(), undo, !session.attempt.leftTarget()),
            exit, HitSurface.BODY_WIDTH, Close.CORNER, false, calibrationTitle(session));
    }

    /** "点准十字正中心 · 左上 1/4 · 第 1/3 次", or what went wrong with the last click in gold. */
    private Component calibrationTitle(Session session) {
        Component title = Component.text(Messages.tr("calibration.title", session.attempt.label()));
        return session.notice == null ? title
            : Component.text(session.notice + "  ", net.kyori.adventure.text.format.NamedTextColor.GOLD).append(title);
    }

    /** {@code play:} and the API: starts a loop of the player's open page; false without a menu or such a loop. */
    @Override public boolean play(Player player, String loop) {
        host.requireMain();
        Session session = sessions.get(player.getUniqueId());
        if (session == null || session.page == null) return false;
        Layouts.Page page = page(player, shown(session));
        Animations.Track track = page.motion().loops().get(loop);
        if (track == null) return false;
        return displays.animate(player, Animations.bind(page, track));
    }
    /** {@code stop:} and the API: stops a running loop, easing it back to its place. */
    @Override public boolean stop(Player player, String loop) {
        host.requireMain();
        return displays.stopAnimation(player, loop);
    }

    /** Opens the timeline's page for the player and plays it; throws when it cannot start. */
    @Override public boolean timeline(Player player, String id) {
        host.requireMain();
        Timelines.Timeline timeline = timelines.timelines.get(id);
        if (timeline == null) throw new IllegalArgumentException(Messages.tr("menu-engine.009", id));
        if (!timeline.permission.isBlank() && !player.hasPermission(timeline.permission)) throw new IllegalStateException(Messages.tr("menu-engine.008"));
        open(plugin, player, timeline.page, Map.of(), action -> {}, closed -> {}, timeline);
        return true;
    }
    @Override public boolean redressStandIn(Player player) {
        host.requireMain();
        return displays.redress(player);
    }
    @Override public boolean shot(Player player, String shot) {
        host.requireMain();
        return displays.shot(player, shot);
    }
    @Override public void afterClose(Player player, Runnable then) {
        host.requireMain();
        if (!displays.leaving(player)) { then.run(); return; }
        leaving.computeIfAbsent(player.getUniqueId(), id -> new ArrayList<>()).add(then);
    }
    /** The closed menu has left the player's screen. */
    private void left(Player player) {
        List<Runnable> waiting = leaving.remove(player.getUniqueId());
        if (waiting == null) return;
        for (Runnable then : waiting) {
            try { then.run(); }
            catch (RuntimeException error) { host.failure(error); }
        }
    }
    @Override public boolean stopTimeline(Player player) {
        host.requireMain();
        Session session = sessions.get(player.getUniqueId());
        if (session == null || session.timeline == null) return false;
        close(player, Reason.CLOSED, true);
        return true;
    }
    /**
     * One turn of the timeline, starting {@code delay} ticks from now (the first turn when the first step begins): its
     * signals, then the next turn of a repeat or the end. A turn starting now sends its tick-0 signals in this tick.
     */
    private void playing(Session session, Timelines.Timeline timeline, long delay) {
        Player player = session.player;
        session.timers.clear();
        for (Timelines.Signal signal : timeline.signals) {
            Runnable fire = () -> guarded(player, () -> {
                if (!plays(session, timeline)) return;
                switch (signal.kind()) {
                    case "sound" -> {
                        Sound sound = Sound.parse(signal.text());
                        host.sound(player, sound.id(), sound.volume(), sound.pitch());
                    }
                    case "say" -> host.message(player, signal.text().replace("{player}", player.getName()));
                    default -> host.console(signal.text().replace("{player}", player.getName()));
                }
            });
            if (delay + signal.tick() == 0) fire.run();
            else session.timers.add(host.later(fire, delay + signal.tick()));
        }
        if (timeline.repeat)
            session.timers.add(host.later(() -> guarded(player, () -> {
                if (plays(session, timeline)) playing(session, timeline, 0);
            }), delay + timeline.ticks));
        else if (!timeline.stay)
            session.timers.add(host.later(() -> guarded(player, () -> {
                if (plays(session, timeline)) close(player, Reason.CLOSED, true);
            }), delay + timeline.ticks + 1));
    }
    private boolean plays(Session session, Timelines.Timeline timeline) {
        return sessions.get(session.player.getUniqueId()) == session && session.timeline == timeline;
    }
    /** The session moves to {@code page}: off its timeline's page the timeline stops, and that page stays open. */
    private static void leaveTimeline(Session session, String page) {
        if (session.timeline == null || session.timeline.page.equals(Themes.base(page))) return;
        session.timers.forEach(Runnable::run);
        session.timers.clear();
        session.timeline = null;
    }

    @Override public void close(Player player) { close(player, Reason.CLOSED, true); }
    void close(Player player, Reason reason, boolean hideDialog) {
        host.requireMain();
        Session session = sessions.get(player.getUniqueId());
        if (session == null || session.player != player) return;
        detach(session);
        Runnable end = () -> {
            try { host.end(player); }
            catch (RuntimeException error) { host.failure(error); }
            try { host.unmask(player); }
            catch (RuntimeException error) { host.failure(error); }
            left(player);
        };
        boolean deferred = false;
        // On a plain close (button, Esc) a cinematic camera flies back first; the client restore runs when it lands.
        try { deferred = displays.closeLater(player, reason == Reason.CLOSED ? end : null); }
        catch (RuntimeException error) { host.failure(error); }
        if (hideDialog && player.isOnline()) {
            try { host.hide(player); }
            catch (RuntimeException error) { host.failure(error); }
        }
        if (!deferred) end.run();
        ended(session, reason);
    }
    /**
     * {@code command:}/{@code console:} end the menu once the command has run, in the same tick: a LumaMenu the
     * command opens meanwhile takes the session over (see {@link #open}) instead of a close and a fresh open. Clicks
     * stop before the command runs. A foreign Dialog the command shows still ends the menu through {@link #replaced}.
     */
    private void closeAfterCommand(Session session, Runnable command) {
        UUID id = session.player.getUniqueId();
        tokens.remove(id);
        if (session.gesture != null) { session.gesture.cancel.run(); session.gesture = null; }
        try { command.run(); }
        finally { if (sessions.get(id) == session) close(session.player, Reason.CLOSED, true); }
    }
    /** Removes the session from the player without touching the client. */
    private void detach(Session session) {
        UUID id = session.player.getUniqueId();
        sessions.remove(id);
        stamps.remove(id);
        tokens.remove(id);
        if (session.gesture != null) { session.gesture.cancel.run(); session.gesture = null; }
        session.form = null;
        session.suspended = false;
    }
    /** Close events and notifications of a session that has just been detached. */
    private void ended(Session session, Reason reason) {
        Player player = session.player;
        session.timers.forEach(Runnable::run);
        session.timers.clear();
        Layouts.Page closedPage = session.page == null ? null : compiled.pages().get(session.page);
        if (closedPage != null) {
            try { events(session, closedPage.closeEvents()); }
            catch (RuntimeException error) { host.failure(error); }
        }
        if (session.owner.isEnabled()) {
            try { session.closed.accept(new Closed(session.id, player, reason)); }
            catch (RuntimeException error) { host.failure(error); }
        }
        if (session.page != null) {
            try { host.closed(player, session.id, session.page, session.owner, reason); }
            catch (RuntimeException error) { host.failure(error); }
        }
    }
    void replaced(UUID player, Stamp expected) {
        host.requireMain();
        Session session = sessions.get(player);
        if (session != null && expected.sameDialog(stamp(player))) close(session.player, Reason.REPLACED, false);
    }
    void closeAll(Reason reason) {
        closingAll = true;
        try {
            for (Session session : List.copyOf(sessions.values())) close(session.player, reason, true);
            displays.settleAll();
        } finally { closingAll = false; }
    }
    void ownerDisabled(Plugin owner) {
        for (Session session : List.copyOf(sessions.values()))
            if (session.owner == owner) close(session.player, Reason.OWNER_DISABLED, true);
    }
    /** Ticks after the viewer has stood up before the rig is built, so vanilla's camera eye-height easing has settled. */
    static final int STAND_SETTLE = 6;

    /**
     * A Dialog makes the client release sneak, so a viewer who opened crouched stands up a few ticks later and the rider
     * point rises 0.3. Displays and camera rig are therefore built once the pose has settled (or after 20 ticks, when
     * a block overhead keeps the viewer crouched), not from the pose at the moment of opening.
     * <p>Standing alone is not enough: vanilla eases the camera eye height toward its camera entity's by half the gap
     * each tick (see {@link DisplayRenderer#show}), so a camera switched on the first standing tick would still slide
     * the view for several ticks. The rig is therefore built {@link #STAND_SETTLE} ticks after the server has seen the
     * standing pose and the key release; the Dialog is already out, so the wait is not visible.
     * <p>The same wait covers movement keys held at the moment of opening: once the camera is on the rig the client
     * no longer refreshes its movement input from the keys (LocalPlayer.applyInput needs the camera on the player),
     * so a key held while switching would leave the body walking on, unseen by the server. The Dialog releases the
     * keys first, and the rig is built after the server has seen the release.
     */
    private void stand(Session session, int settled, int waited) {
        host.later(() -> guarded(session.player, () -> {
            if (!session.waitStand || sessions.get(session.player.getUniqueId()) != session || !session.active()) return;
            boolean ready = !host.crouching(session.player) && session.keys == 0;
            if (!ready && waited < 20) { stand(session, 0, waited + 1); return; }
            if (ready && settled < STAND_SETTLE) { stand(session, settled + 1, waited + 1); return; }
            session.waitStand = false;
            present(session, true);
        }), 1);
    }

    void tick() {
        for (Session session : List.copyOf(sessions.values())) {
            if (!session.active()) close(session.player, invalidReason(session), true);
            else if (session.grace > 0) session.grace--;
        }
    }
    static String submergedNotice() { return Messages.tr("notice.submerged"); }
    /** The client mod draws in screen space and is not affected by the narrowed underwater FOV. */
    private boolean submerged(Player player) {
        return clients.screen(player.getUniqueId()) == null && host.submerged(player);
    }
    private Reason invalidReason(Session session) {
        if (!session.player.isOnline()) return Reason.PLAYER_QUIT;
        if (!session.world.equals(session.player.getWorld().getUID())) return Reason.WORLD_CHANGED;
        if (!session.owner.isEnabled()) return Reason.OWNER_DISABLED;
        return Reason.PERMISSION_LOST;
    }
    private void checkPlayer(Player player) {
        if (closingAll) throw new IllegalStateException(Messages.tr("menu-engine.007"));
        if (!player.isOnline() || !player.hasPermission("lumamenu.use"))
            throw new IllegalStateException(Messages.tr("luma-menu-plugin.051"));
        host.checkClient(player);
    }
    private void replace(Player player) {
        Session previous = sessions.get(player.getUniqueId());
        if (previous != null) close(previous.player, Reason.REPLACED, true);
        if (sessions.containsKey(player.getUniqueId())) throw new IllegalStateException(Messages.tr("menu-engine.006"));
    }
    private Layouts.Page page(Player player, String id) {
        Layouts.Page page = compiled.pages().get(id);
        if (page == null) throw new IllegalArgumentException(Messages.tr("menu-engine.004", id));
        if (!permitted(player, page.permission())) throw new IllegalStateException(Messages.tr("menu-engine.005"));
        return page;
    }
    /** Theme copies are chosen by the engine, never opened by ID. */
    private static String layoutPage(String id) {
        if (id != null && id.contains(Themes.VARIANT)) throw new IllegalArgumentException(Messages.tr("menu-engine.004", id));
        return id;
    }
    private static boolean permitted(Player player, String permission) {
        return permission.isEmpty() || player.hasPermission(permission);
    }
    private static Map<String, String> checkedValues(Map<String, String> values) {
        Map<String, String> checked = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (key == null || !key.matches("[a-zA-Z0-9_-]+") || Set.of("player", "page").contains(key)
                || value == null || value.indexOf('\r') >= 0)
                // Line breaks are kept for multi-line texts and tooltips.
                throw new IllegalArgumentException(Messages.tr("menu-engine.003"));
            checked.put(key, value);
        });
        return checked;
    }

    private record Gesture(String page, String control, Runnable cancel, Runnable single) {}

    private final class Session implements Handle {
        final UUID id = UUID.randomUUID();
        final Plugin owner;
        final Player player;
        final UUID world;
        final Consumer<Action> callback;
        final Consumer<Closed> closed;
        final Deque<String> history = new ArrayDeque<>();
        final Map<String, String> values = new LinkedHashMap<>();
        /** Template state per layout file: kept while the session moves between that file's pages. */
        final Map<String, Map<String, String>> states = new HashMap<>();
        final Map<String, Set<String>> trusted = new HashMap<>();
        /** Loaded Skript collection lists per layout file. */
        final Map<String, Map<String, List<String>>> lists = new HashMap<>();
        /** A Skript collection is loading or saving. */
        boolean busy;
        String page;
        Calibration.Attempt attempt;
        CalibrationPresets.Preset adjusting;
        /** Calibration: the last click was rejected (the next rejection starts over) and what to tell about it. */
        boolean rejected;
        String notice;
        String afterCalibration;
        RenderMode mode;
        boolean down;
        Gesture gesture;
        /** The timeline this session plays, and the timers of its signals and end. */
        Timelines.Timeline timeline;
        final List<Runnable> timers = new ArrayList<>();
        /** A form Dialog stands in for the menu's Dialog; {@link #form} identifies it, stale answers are ignored. */
        boolean suspended;
        Object form;
        /** A presentation skipped while suspended needed new displays (page changed). */
        boolean respawn;
        /** Opened while crouching or with a movement key held: the Dialog is out, the displays wait until the viewer has stood up and released the keys (see {@link #stand}). */
        boolean waitStand;
        /** The shown corner Dialog may be closed by Esc: a newly pressed key after {@link #grace} ticks closes the menu. */
        boolean escape;
        int grace;
        /** Movement keys last reported by the client, see {@link #keys}. */
        int keys;
        /** Calibration check page: hit areas tinted, {@code calibrate} measures {@link #slot} again. */
        boolean overlay;
        /** The menu Dialog last sent; null after a calibration Dialog. */
        Shown shown;
        /** The preset a calibration saves to (0: first free), or that the check page measures again. */
        int slot;
        Session(Plugin owner, Player player, Consumer<Action> callback, Consumer<Closed> closed) {
            this.owner = owner;
            this.player = player;
            this.world = player.getWorld().getUID();
            this.callback = Objects.requireNonNull(callback);
            this.closed = Objects.requireNonNull(closed);
            this.mode = mode(player.getUniqueId());
            this.keys = keys(player.getCurrentInput());
        }
        @Override public UUID id() { return id; }
        @Override public Player player() { return player; }
        @Override public String page() { return page; }
        @Override public boolean active() {
            host.requireMain();
            return sessions.get(player.getUniqueId()) == this && player.isOnline() && owner.isEnabled()
                && world.equals(player.getWorld().getUID()) && player.hasPermission("lumamenu.use")
                && (page == null || permitted(player, compiled.pages().get(page).permission()));
        }
        void check() { if (!active()) throw new IllegalStateException(Messages.tr("menu-engine.002")); }
        MenuVariables variables() {
            Layouts.Page current = compiled.pages().get(page);
            Map<String, String> base = new LinkedHashMap<>();
            Set<String> templates = new HashSet<>();
            gridValues(this, current, base, templates);
            base.put("player", player.getName());
            base.put("uuid", player.getUniqueId().toString());
            base.put("server", host.server());
            base.put("page", page == null ? "" : page);
            base.put("theme", themes.effective(themeChoices.get(player.getUniqueId())));
            base.putAll(values);
            templates.removeAll(values.keySet());
            return MenuVariables.evaluate(current, base, templates, values, state(), trusted(), new MenuVariables.Sources() {
                public String placeholders(String text) { return host.placeholders(player, text); }
                public Object skript(String name) { return host.skript(name); }
            });
        }
        Map<String, List<String>> lists() {
            return lists.computeIfAbsent(compiled.pages().get(page).family(), key -> new HashMap<>());
        }
        Map<String, String> state() {
            Layouts.Page current = compiled.pages().get(page);
            return states.computeIfAbsent(current.family(), key -> new LinkedHashMap<>(current.state()));
        }
        /** State keys of this page family whose current value an operator typed into a form. */
        Set<String> trusted() {
            return trusted.computeIfAbsent(compiled.pages().get(page).family(), key -> new HashSet<>());
        }
        /** Stores a value; only an operator's typed answer may keep its {@code %placeholder%} live. */
        void store(String key, String value, boolean typed) {
            state(key).put(key, value);
            if (typed && player.isOp()) trusted().add(key);
            else trusted().remove(key);
        }
        /** The state map holding {@code key}, which the page's file must declare. */
        Map<String, String> state(String key) {
            var state = state();
            if (!state.containsKey(key)) throw new IllegalArgumentException(Messages.tr("menu-engine.001", key));
            return state;
        }
        @Override public void open(String target) {
            open(target, Map.of());
        }
        @Override public void open(String target, Map<String, String> next) {
            check();
            Map<String, String> checked = checkedValues(next);
            MenuEngine.this.page(player, layoutPage(target));
            values.putAll(checked);
            if (Objects.equals(page, target)) { present(this, false); return; }
            history.push(page);
            page = target;
            leaveTimeline(this, target);
            try { present(this, true); events(this, compiled.pages().get(target).openEvents()); }
            catch (RuntimeException error) { MenuEngine.this.close(player, Reason.ERROR, true); throw error; }
        }
        @Override public boolean back() {
            check();
            if (history.isEmpty()) { close(); return false; }
            String target = history.peek();
            MenuEngine.this.page(player, target);
            history.pop();
            page = target;
            leaveTimeline(this, target);
            try { present(this, true); events(this, compiled.pages().get(target).openEvents()); }
            catch (RuntimeException error) { MenuEngine.this.close(player, Reason.ERROR, true); throw error; }
            return true;
        }
        @Override public void update(Map<String, String> next) {
            check();
            values.putAll(checkedValues(next));
            try {
                present(this, false);
            } catch (RuntimeException error) { MenuEngine.this.close(player, Reason.ERROR, true); throw error; }
        }
        @Override public void openForm(String form, Consumer<Map<String, String>> submitted) {
            check();
            Objects.requireNonNull(submitted);
            Consumer<Map<String, String>> owned = answers -> { if (owner.isEnabled()) submitted.accept(answers); };
            MenuEngine.this.form(this, form, owned, null);
        }
        @Override public void suspend() {
            check();
            if (suspended && form == null) return;
            form = null;
            suspended = true;
            respawn = false;
            if (gesture != null) { gesture.cancel.run(); gesture = null; }
            // Without a stamp the owner's own Dialog is not taken for a replacement of the menu.
            stamps.remove(player.getUniqueId());
            tokens.remove(player.getUniqueId());
        }
        @Override public void resume() {
            check();
            try { MenuEngine.this.resume(this); }
            catch (RuntimeException error) { MenuEngine.this.close(player, Reason.ERROR, true); throw error; }
        }
        @Override public void close() {
            host.requireMain();
            if (sessions.get(player.getUniqueId()) == this) MenuEngine.this.close(player, Reason.CLOSED, true);
        }
    }
}

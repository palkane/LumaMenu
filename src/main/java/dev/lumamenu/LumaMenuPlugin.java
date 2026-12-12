package dev.lumamenu;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.wrapper.configuration.server.WrapperConfigServerPostEffects;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPostEffects;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBossBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerClearTitles;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleSubtitle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleText;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleTimes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCustomClickAction;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.SoundCategory;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

import static dev.lumamenu.LumaMenuApi.Reason;

public final class LumaMenuPlugin extends JavaPlugin implements Listener, TabCompleter, CommandExecutor {
    private MenuEngine engine;
    private PacketListenerAbstract dialogMonitor;
    private PacketListenerAbstract inventoryGuard;
    private PacketListenerAbstract riderGuard;
    private PacketListenerAbstract hudGuard;
    private PacketListenerAbstract stageGuard;
    private Path layouts;
    private ClientInventory inventory;
    private ClientHud hud;
    private HudMask hudMask;
    private DisplayRenderer renderer;
    private PacketListenerAbstract clickListener;
    private PacketDialogs dialogs;
    /** Protocol of this server's game version (see {@link ClientVersions}). */
    private int serverProtocol;
    private Settings settings;
    private MenuCache cache;
    /** Players already offered the join calibration this login. */
    private final Set<UUID> joinPrompted = new HashSet<>();
    private final Set<UUID> joinPack = new HashSet<>();
    private final Set<UUID> joinWorld = new HashSet<>();
    private MenuBench bench;

    record Settings(boolean cornerClose, boolean hideWarning, int rotationHitStep, boolean calibrateOnJoin,
                    boolean closeWithEscape, boolean hideExperienceBar, boolean replaceCrosshair, int calibrationClicks,
                    boolean escapeFooter, boolean hideFocusOutline, Set<String> benchExclude, String screenNotice,
                    boolean blockIcons, String blockIconsClientJar, boolean zoom, boolean backgroundBlur) {}
    private BlockIcons blockIcons;
    /** Vanilla block items of this server, read once at enable. */
    private List<String> vanillaItems = List.of();

    @Override public void onEnable() {
        try {
            serverProtocol = ClientVersions.server(Bukkit.getMinecraftVersion());
            if (serverProtocol == 0) throw new IllegalStateException(Messages.tr("luma-menu-plugin.061"));
            var packetPlugin = Bukkit.getPluginManager().getPlugin("packetevents");
            if (packetPlugin == null || !packetPlugin.getPluginMeta().getVersion().startsWith("2.14.0"))
                throw new IllegalStateException(Messages.tr("luma-menu-plugin.060"));
            Path data = getDataFolder().toPath();
            if (!Files.exists(data.resolve("config.yml"))) release("config.yml", firstLanguage());
            Messages.use(getConfig().getString("language", firstLanguage()), data);
            ResourceNamespace.configure(getConfig().getString("resource-namespace", ResourceNamespace.OWN));
            settings = readSettings(getConfig());
            blockIcons = new BlockIcons(data, Bukkit.getMinecraftVersion(), getLogger()::info);
            vanillaItems = vanillaItems();
            ItemFaces.glint = shining()::contains;
            // Saved icons are used when nothing they come from changed; otherwise they are built after enable.
            boolean drawIcons = false;
            if (settings.blockIcons()) {
                try {
                    BlockIcons.State icons = blockIcons.cached(clientJar(settings), vanillaItems);
                    if (icons != null) BlockIcons.use(icons);
                    else drawIcons = true;
                } catch (Exception error) { getLogger().log(Level.WARNING, Messages.tr("block-icons.006", error), error); }
            }
            layouts = data.resolve("layouts");
            Files.createDirectories(layouts);
            // A bundled layout written now is missing from a saved cache, so that cache is compiled afresh.
            boolean added = false;
            for (String name : List.of("showcase.yml", "motion.yml", "calibration-check.yml"))
                if (!Files.exists(layouts.resolve(name))) {
                    release("layouts/" + name, Messages.language());
                    added = true;
                }
            if (!Files.exists(data.resolve("timelines/motion-intro.yml"))) saveResource("timelines/motion-intro.yml", false);
            if (!Files.exists(data.resolve("themes.yml"))) release("themes.yml", Messages.language());
            Calibration.Store calibration = new Calibration.Store(data.resolve("calibration.properties"));
            cache = new MenuCache(data.resolve("cache/compiled.json.gz"));
            MenuCache.State state;
            // Compiled pages carry texts of the message language (default form buttons…) and the rules of the LumaMenu
            // version that built them, so a new language or version compiles afresh.
            boolean stale = !cacheStamp().equals(cachedStamp());
            if (cache.exists() && !added && !stale) {
                MenuCache.State restored = cache.read();
                // Player profiles are no longer kept on disk; older caches lose theirs (rewritten in the background).
                state = MenuCache.pagesOnly(restored);
                if (state != restored)
                    cache.saveLater(state, error -> getLogger().warning(Messages.tr("luma-menu-plugin.059", error)));
                getLogger().info("Restored " + state.pages().size() + " compiled pages; no YAML recompilation."
                    + " Player profiles are built in memory when players join.");
            } else {
                state = MenuCache.compile(Layouts.load(layouts), List.of(), settings.rotationHitStep());
                cache.save(state);
                markStamp();
                getLogger().info("Compiled and saved " + state.pages().size() + (added ? " pages with new bundled layouts."
                    : stale && cache.exists() ? " pages for " + cacheStamp().replace('\n', ' ') + "." : " initial pages."));
            }
            renderer = new DisplayRenderer((player, packet) ->
                PacketEvents.getAPI().getPlayerManager().sendPacket(player, packet));
            renderer.dresser((player, gear) -> Bukkit.getPluginManager().callEvent(new LumaMenuStandInEvent(player, gear)));
            Files.createDirectories(Layouts.sets(layouts));
            CinematicStage stage = new CinematicStage(this, Layouts.sets(layouts));
            renderer.stage(stage);
            Bukkit.getPluginManager().registerEvents(stage, this);
            stageGuard = stage.guard();
            PacketEvents.getAPI().getEventManager().registerListener(stageGuard);
            inventory = new ClientInventory((player, packet) ->
                PacketEvents.getAPI().getPlayerManager().sendPacket(player, packet));
            hud = new ClientHud((player, packet) ->
                PacketEvents.getAPI().getPlayerManager().sendPacket(player, packet));
            hudMask = new HudMask(new HudMask.Wire() {
                @Override public void send(Object user, com.github.retrooper.packetevents.wrapper.PacketWrapper<?> packet) {
                    ((User) user).sendPacketSilently(packet);
                }
                @Override public void run(Object user, Runnable task) {
                    ChannelHelper.runInEventLoop(((User) user).getChannel(), task);
                }
                @Override public void later(Runnable task, long ticks) {
                    if (isEnabled()) Bukkit.getScheduler().runTaskLater(LumaMenuPlugin.this, task, ticks);
                }
                @Override public long nanoTime() { return System.nanoTime(); }
            });
            dialogs = new PacketDialogs((id, packet) -> {
                Player player = Bukkit.getPlayer(id);
                if (player != null) PacketEvents.getAPI().getPlayerManager().sendPacketSilently(player, packet);
            });
            engine = new MenuEngine(this, new Platform(), renderer, calibration, cache, state,
                new RenderPreferences(data.resolve("render-modes.properties")), new ClientMods());
            engine.themes(Themes.load(data.resolve("themes.yml")), new ThemeChoices(data.resolve("player-themes.properties")));
            try { engine.timelines(Timelines.load(Timelines.directory(layouts), engine.compiledPages())); }
            catch (Exception error) { getLogger().log(Level.WARNING, Messages.tr("luma-menu-plugin.057"), error); }
            Path pack = exportPack();
            Bukkit.getPluginManager().registerEvents(this, this);
            Objects.requireNonNull(getCommand("lumamenu")).setExecutor(this);
            Objects.requireNonNull(getCommand("lumamenu")).setTabCompleter(this);
            Bukkit.getServicesManager().register(LumaMenuApi.class, engine, this, ServicePriority.Normal);
            Bukkit.getServicesManager().register(LumaMenuEditing.class, editorBridge(), this, ServicePriority.Normal);
            registerDialogMonitor();
            registerClickListener();
            registerInventoryGuard();
            registerRiderGuard(renderer);
            registerHudGuard();
            registerClientMod();
            bench = new MenuBench(this, engine, data, () -> settings.benchExclude());
            bench.register();
            Bukkit.getScheduler().runTaskTimer(this, engine::tick, 1, 1);
            Bukkit.getOnlinePlayers().forEach(engine::profile);
            if (drawIcons) Bukkit.getScheduler().runTask(this, () -> reload(null).whenComplete((done, error) -> {
                if (error != null) getLogger().log(Level.WARNING, Messages.tr("block-icons.006", error), error);
                else getLogger().info(Messages.tr("block-icons.007"));
            }));
            getLogger().info("LumaMenu ready; " + Bukkit.getName() + " " + Bukkit.getMinecraftVersion() + " (protocol "
                + serverProtocol + "), clients " + ClientVersions.OLDEST + "-" + ClientVersions.NEWEST + ". Merge pack: " + pack);
        } catch (Exception error) {
            getLogger().log(Level.SEVERE, "LumaMenu startup failed; existing files retained", error);
            Bukkit.getPluginManager().disablePlugin(this);
        }
    }

    /** The scanned images and the exported merge pack. */
    private record Pack(ImageCatalog images, Path file) {}
    /** Rescans {@code images/} and exports the pack with every image {@code pages} use; any thread. */
    private Pack buildPack(Settings with, Collection<Layouts.Page> pages) throws java.io.IOException {
        ImageCatalog images = ImageCatalog.scan(Layouts.images(layouts));
        return new Pack(images, MenuResources.export(getDataFolder().toPath().resolve("resourcepack"), with.hideWarning(),
            with.replaceCrosshair(), with.hideFocusOutline(), with.escapeFooter(), images,
            MenuEngine.imageModels(pages, images), with.backgroundBlur() && serverProtocol == ClientVersions.SCOPED_BLUR));
    }
    /** Rescans {@code images/}, hands the catalog to the renderer and re-exports the pack with every used image. */
    private Path exportPack() throws java.io.IOException {
        Pack pack = buildPack(settings, engine.compiledPages().values());
        renderer.images(pack.images());
        return pack.file();
    }

    /** A reload is being prepared: one at a time, so an older one never lands over a newer one. */
    private boolean reloading;

    /**
     * {@code /lumamenu reload [file]}: one layout file, or (null) every layout, the themes and config.yml. Reading,
     * compiling, writing the compiled cache and exporting the pack run off the server thread; the server thread only
     * takes the result over (open menus close then), so a failed reload changes nothing. Completes on the server thread.
     */
    private CompletableFuture<String> reload(String file) {
        if (reloading) return CompletableFuture.failedFuture(new IllegalStateException(Messages.tr("luma-menu-plugin.067")));
        long start = System.nanoTime();
        Path data = getDataFolder().toPath();
        String previous = Messages.language();
        Settings next;
        if (file == null) {
            try {
                var candidate = new org.bukkit.configuration.file.YamlConfiguration();
                candidate.load(data.resolve("config.yml").toFile());
                Messages.use(candidate.getString("language", firstLanguage()), data);
                next = readSettings(candidate);
            } catch (Exception error) {
                restoreLanguage(previous, data);
                return CompletableFuture.failedFuture(error);
            }
        } else next = settings;
        Map<String, Layouts.Page> current = engine.compiledPages();
        int step = file == null ? next.rotationHitStep() : engine.rotationHitStep();
        reloading = true;
        CompletableFuture<String> result = new CompletableFuture<>();
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            MenuEngine.Reload prepared = null;
            Pack pack = null;
            Throwable failure = null;
            try {
                if (file == null) refreshIcons(next);
                prepared = file == null ? engine.prepare(layouts, step) : engine.prepareFile(layouts, file, current, step);
                pack = buildPack(next, prepared.state().pages().values());
            } catch (Throwable error) { failure = error; }
            MenuEngine.Reload ready = prepared;
            Pack exported = pack;
            Throwable failed = failure;
            try {
                Bukkit.getScheduler().runTask(this, () -> {
                    reloading = false;
                    if (failed != null) {
                        if (file == null) restoreLanguage(previous, data);
                        result.completeExceptionally(failed);
                        return;
                    }
                    long taking = System.nanoTime();
                    engine.apply(ready);
                    if (file == null) {
                        markStamp();
                        settings = next;
                    }
                    renderer.images(exported.images());
                    Bukkit.getOnlinePlayers().forEach(engine::profile);
                    long now = System.nanoTime();
                    result.complete(file != null
                        ? Messages.tr("luma-menu-plugin.056", file, engine.pages().size(), (now - start) / 1_000_000, (now - taking) / 1_000_000)
                        : Messages.tr("luma-menu-plugin.055", engine.pages().size(), engine.profileCount(), engine.rotationHitStep(), (now - start) / 1_000_000, (now - taking) / 1_000_000));
                });
            } catch (org.bukkit.plugin.IllegalPluginAccessException disabled) { /* the plugin was disabled meanwhile */ }
        });
        return result;
    }

    /** A failed full reload goes back to the language in use before it. */
    private void restoreLanguage(String language, Path data) {
        try { Messages.use(language, data); }
        catch (Exception error) { getLogger().log(Level.WARNING, "lang/" + language + ".properties", error); }
    }

    /** A new install speaks the server's language when LumaMenu ships it, English otherwise. */
    private static String firstLanguage() {
        return Locale.getDefault().getLanguage().equals("zh") ? "zh_CN" : Messages.DEFAULT;
    }
    /** Writes the bundled {@code defaults/<language>/<name>} (English when that language has none) to the data folder. */
    private void release(String name, String language) throws java.io.IOException {
        String bundled = Messages.BUNDLED.contains(language) ? language : Messages.DEFAULT;
        try (var input = getResource("defaults/" + bundled + "/" + name)) {
            if (input == null) throw new java.io.FileNotFoundException("defaults/" + bundled + "/" + name);
            Path target = getDataFolder().toPath().resolve(name);
            Files.createDirectories(target.getParent());
            Files.copy(input, target);
        }
    }

    /**
     * What the saved compiled pages depend on besides the layout files: message language, LumaMenu version and the item
     * icons (unturned blocks compile to their faces).
     */
    private String cacheStamp() {
        return Messages.language() + "\n" + getPluginMeta().getVersion() + "\n" + BlockIcons.current().hash();
    }

    /** Item icons for a full reload, off the server thread: the saved ones, or built anew when their inputs changed. */
    private void refreshIcons(Settings with) {
        if (!with.blockIcons()) { BlockIcons.use(null); return; }
        try {
            Path jar = clientJar(with);
            BlockIcons.State icons = blockIcons.cached(jar, vanillaItems);
            BlockIcons.use(icons != null ? icons : blockIcons.generate(jar, vanillaItems));
        } catch (Exception error) { getLogger().log(Level.WARNING, Messages.tr("block-icons.006", error), error); }
    }
    /** The configured client jar ({@code block-icons-client-jar}), or null to download it. */
    private Path clientJar(Settings with) {
        if (with.blockIconsClientJar().isBlank()) return null;
        Path jar = Path.of(with.blockIconsClientJar());
        return jar.isAbsolute() ? jar : getDataFolder().toPath().resolve(jar);
    }
    /** Every vanilla item, as {@code minecraft:<id>}. */
    @SuppressWarnings("deprecation")
    private static List<String> vanillaItems() {
        List<String> keys = new ArrayList<>();
        for (org.bukkit.Material material : org.bukkit.Material.values())
            if (!material.isLegacy() && material.isItem() && !material.isAir()) keys.add(material.getKey().toString());
        return keys;
    }
    /** Vanilla items whose plain stack has an enchantment glint, as {@code minecraft:<id>}. */
    @SuppressWarnings({"deprecation", "UnstableApiUsage"})
    private static Set<String> shining() {
        Set<String> keys = new HashSet<>();
        for (org.bukkit.Material material : org.bukkit.Material.values())
            if (!material.isLegacy() && material.isItem() && !material.isAir()) {
                var type = material.asItemType();
                if (type != null && type.hasDefaultData(io.papermc.paper.datacomponent.DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE)
                        && Boolean.TRUE.equals(type.getDefaultData(io.papermc.paper.datacomponent.DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE)))
                    keys.add(material.getKey().toString());
            }
        return keys;
    }
    private String cachedStamp() {
        try { return Files.readString(getDataFolder().toPath().resolve("cache/stamp")).strip(); }
        catch (java.io.IOException missing) { return null; }
    }
    private void markStamp() {
        try {
            Path mark = getDataFolder().toPath().resolve("cache/stamp");
            Files.createDirectories(mark.getParent());
            Files.writeString(mark, cacheStamp());
            Files.deleteIfExists(mark.resolveSibling("language"));
        } catch (java.io.IOException error) { getLogger().warning("cache/stamp: " + error.getMessage()); }
    }

    private EditorBridge editorBridge() {
        return new EditorBridge(this, getDataFolder().toPath(), new EditorBridge.Host() {
            public Map<String, Layouts.Page> pages() { return engine.compiledPages(); }
            public CompletableFuture<String> reload(String file) { return LumaMenuPlugin.this.reload(file); }
            public boolean cornerClose() { return settings.cornerClose(); }
            public boolean closeWithEscape() { return settings.closeWithEscape(); }
            public String server() { return engine.server(); }
        });
    }

    /** The menu API for scripts that reach plugins by name (also registered with the ServicesManager); null before startup. */
    public LumaMenuApi getMenuApi() { return engine; }

    @Override public void onDisable() {
        if (bench != null) bench.unregister();
        if (engine != null) {
            engine.closeAll(Reason.PLUGIN_DISABLED);
            engine.shutdown();
        }
        if (dialogMonitor != null) PacketEvents.getAPI().getEventManager().unregisterListener(dialogMonitor);
        if (clickListener != null) PacketEvents.getAPI().getEventManager().unregisterListener(clickListener);
        if (inventoryGuard != null) PacketEvents.getAPI().getEventManager().unregisterListener(inventoryGuard);
        if (riderGuard != null) PacketEvents.getAPI().getEventManager().unregisterListener(riderGuard);
        if (hudGuard != null) PacketEvents.getAPI().getEventManager().unregisterListener(hudGuard);
        if (stageGuard != null) PacketEvents.getAPI().getEventManager().unregisterListener(stageGuard);
        getServer().getMessenger().unregisterIncomingPluginChannel(this);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this);
        Bukkit.getServicesManager().unregisterAll(this);
        if (cache != null) {
            try { cache.close(60); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            catch (IllegalStateException error) { getLogger().warning(error.getMessage()); }
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (engine == null) { sender.sendMessage(Messages.tr("luma-menu-plugin.054")); return true; }
        String sub = args.length == 0 ? "open" : args[0].toLowerCase(Locale.ROOT);
        try {
            if (Set.of("reload", "status", "export").contains(sub)) {
                if (!sender.hasPermission("lumamenu.admin")) throw new IllegalStateException(Messages.tr("luma-menu-plugin.037"));
                switch (sub) {
                    case "reload" -> {
                        if (args.length > 2) throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.053"));
                        reload(args.length == 2 ? args[1].replaceFirst("\\.yml$", "") : null).whenComplete((text, error) -> {
                            if (error == null) { sender.sendMessage(Messages.tr("luma-menu-plugin.024", text)); return; }
                            sender.sendMessage(Messages.tr("luma-menu-plugin.024", error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()));
                            if (!(error instanceof IllegalArgumentException || error instanceof IllegalStateException))
                                getLogger().log(Level.WARNING, "LumaMenu reload failed", error);
                        });
                    }
                    case "status" -> sender.sendMessage("LumaMenu " + getPluginMeta().getVersion()
                        + " pages=" + engine.pages().size() + " profiles=" + engine.profileCount()
                        + " profile-mappings=" + engine.profileMappings() + " profile-entries=" + engine.profileEntries()
                        + " sessions=" + engine.activeCount() + " rotation-hit-step=" + engine.rotationHitStep()
                        + " compiled-cache=ready");
                    case "export" -> sender.sendMessage(Messages.tr("luma-menu-plugin.052", exportPack()));
                }
                return true;
            }
            if (sub.equals("list")) {
                if (!sender.hasPermission("lumamenu.use")) throw new IllegalStateException(Messages.tr("luma-menu-plugin.051"));
                engine.files().forEach((file, pages) -> sender.sendMessage(file + ".yml: " + String.join(", ", pages)));
                return true;
            }
            if (sub.equals("bench") && args.length >= 2 && args[1].equalsIgnoreCase("stop")) {
                if (!sender.hasPermission("lumamenu.admin")) throw new IllegalStateException(Messages.tr("luma-menu-plugin.037"));
                if (args.length > 3) throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.050"));
                Player target = args.length == 3 ? Bukkit.getPlayerExact(args[2]) : sender instanceof Player self ? self : null;
                if (target == null) throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.049"));
                sender.sendMessage(bench.stop(target, Messages.tr("luma-menu-plugin.048", sender.getName()))
                    ? Messages.tr("luma-menu-plugin.047", target.getName()) : Messages.tr("luma-menu-plugin.046", target.getName()));
                return true;
            }
            if (sub.equals("timeline")) {
                if (!sender.hasPermission("lumamenu.admin")) throw new IllegalStateException(Messages.tr("luma-menu-plugin.037"));
                String usage = Messages.tr("luma-menu-plugin.044");
                if (args.length < 2 || args.length > 3) throw new IllegalArgumentException(usage);
                Player target = args.length == 3 ? Bukkit.getPlayerExact(args[2]) : sender instanceof Player self ? self : null;
                if (target == null) throw new IllegalArgumentException(usage);
                if (args[1].equalsIgnoreCase("stop"))
                    sender.sendMessage(Messages.tr("luma-menu-plugin.024", (engine.stopTimeline(target) ? Messages.tr("luma-menu-plugin.066") : Messages.tr("luma-menu-plugin.065", target.getName()))));
                else {
                    engine.timeline(target, args[1]);
                    sender.sendMessage(Messages.tr("luma-menu-plugin.043", target.getName(), args[1]));
                }
                return true;
            }
            if (!(sender instanceof Player player)) throw new IllegalStateException(Messages.tr("luma-menu-plugin.042"));
            switch (sub) {
                case "bench" -> {
                    if (!player.hasPermission("lumamenu.admin")) throw new IllegalStateException(Messages.tr("luma-menu-plugin.037"));
                    String usage = Messages.tr("luma-menu-plugin.041", MenuBench.MAX_BURST);
                    if (args.length > 4) throw new IllegalArgumentException(usage);
                    try {
                        bench.start(player, args.length > 1 ? Integer.parseInt(args[1]) : MenuBench.DEFAULT_INTERVAL,
                            args.length > 2 ? Integer.parseInt(args[2]) : MenuBench.DEFAULT_ROUNDS,
                            args.length > 3 ? Integer.parseInt(args[3]) : MenuBench.DEFAULT_BURST);
                    } catch (NumberFormatException error) {
                        throw new IllegalArgumentException(usage);
                    }
                }
                case "open" -> engine.demo(player, args.length > 1 ? args[1] : "showcase");
                case "calibrate", "align" -> engine.calibrate(player);
                case "close" -> engine.close(player);
                case "edit" -> {
                    if (!player.hasPermission("lumamenu.admin")) throw new IllegalStateException(Messages.tr("luma-menu-plugin.037"));
                    if (args.length > 2) throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.040"));
                    var launcher = Bukkit.getServicesManager().load(LumaMenuEditing.Launcher.class);
                    if (launcher == null) throw new IllegalStateException(Messages.tr("luma-menu-plugin.039"));
                    String file = args.length == 2 ? args[1].replaceFirst("\\.yml$", "") : "";
                    if (!file.isEmpty() && !engine.files().containsKey(file))
                        throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.038", file));
                    launcher.open(player, file);
                }
                case "debug" -> {
                    if (!player.hasPermission("lumamenu.admin")) throw new IllegalStateException(Messages.tr("luma-menu-plugin.037"));
                    if (args.length > 2) throw new IllegalArgumentException("/lumamenu debug [on|off]");
                    boolean enabled = args.length == 2 ? switch (args[1].toLowerCase(Locale.ROOT)) {
                        case "on" -> true;
                        case "off" -> false;
                        default -> throw new IllegalArgumentException("/lumamenu debug [on|off]");
                    } : !engine.debug(player);
                    engine.debug(player, enabled);
                    player.sendMessage(enabled
                        ? Messages.tr("luma-menu-plugin.036")
                        : Messages.tr("luma-menu-plugin.035"));
                }
                case "mode" -> {
                    if (args.length > 2) throw new IllegalArgumentException("/lumamenu mode [compatible|enhanced]");
                    if (args.length == 2) {
                        RenderMode chosen = RenderMode.parse(args[1]);
                        engine.mode(player, chosen);
                        if (engine.modded(player))
                            player.sendMessage(Messages.tr("luma-menu-plugin.034", chosen.label()));
                        else player.sendMessage(Messages.tr("luma-menu-plugin.033", engine.mode(player).label(), (engine.mode(player) == RenderMode.ENHANCED ? Messages.tr("luma-menu-plugin.064") : Messages.tr("luma-menu-plugin.063"))));
                    } else if (engine.modded(player)) {
                        player.sendMessage(Messages.tr("luma-menu-plugin.032"));
                    } else {
                        player.sendMessage(Messages.tr("luma-menu-plugin.031", engine.mode(player).label()));
                        player.sendMessage(Component.text(Messages.tr("luma-menu-plugin.030"), NamedTextColor.GREEN)
                            .clickEvent(ClickEvent.runCommand("/lumamenu mode compatible"))
                            .append(Component.text("  ", NamedTextColor.WHITE))
                            .append(Component.text(Messages.tr("luma-menu-plugin.029"), NamedTextColor.YELLOW)
                                .clickEvent(ClickEvent.runCommand("/lumamenu mode enhanced"))));
                    }
                }
                case "theme" -> {
                    if (args.length > 2) throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.028"));
                    var themes = engine.themes();
                    if (args.length == 2) {
                        engine.theme(player, args[1].toLowerCase(Locale.ROOT));
                        player.sendMessage(Messages.tr("luma-menu-plugin.027", themes.get(engine.theme(player)).label()));
                    } else {
                        player.sendMessage(Messages.tr("luma-menu-plugin.026", themes.get(engine.theme(player)).label()));
                        Component choices = Component.empty();
                        for (String name : themes.names())
                            choices = choices.append(Component.text("[" + themes.get(name).label() + "]  ", NamedTextColor.LIGHT_PURPLE)
                                .clickEvent(ClickEvent.runCommand("/lumamenu theme " + name)));
                        player.sendMessage(choices);
                    }
                }
                default -> sender.sendMessage(Messages.tr("luma-menu-plugin.025"));
            }
        } catch (Exception error) {
            sender.sendMessage(Messages.tr("luma-menu-plugin.024", (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage())));
            if (!(error instanceof IllegalArgumentException || error instanceof IllegalStateException))
                getLogger().log(Level.WARNING, "LumaMenu command failed", error);
        }
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (engine == null) return List.of();
        if (args.length == 1) {
            List<String> values = new ArrayList<>(List.of("open", "list", "calibrate", "close", "mode", "theme"));
            if (sender.hasPermission("lumamenu.admin")) values.addAll(List.of("debug", "edit", "bench", "reload", "status", "export", "timeline"));
            return values.stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("open"))
            return engine.pages().stream().filter(s -> s.startsWith(args[1])).sorted().toList();
        if (args.length == 2 && (args[0].equalsIgnoreCase("reload") || args[0].equalsIgnoreCase("edit"))
            && sender.hasPermission("lumamenu.admin"))
            return engine.files().keySet().stream().filter(s -> s.startsWith(args[1])).sorted().toList();
        if (args.length == 2 && args[0].equalsIgnoreCase("bench") && sender.hasPermission("lumamenu.admin"))
            return List.of("2", "1", "5", "stop").stream().filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        if (args.length == 3 && args[0].equalsIgnoreCase("bench") && args[1].equalsIgnoreCase("stop")
            && sender.hasPermission("lumamenu.admin"))
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).filter(s -> s.startsWith(args[2])).toList();
        if (args.length == 2 && args[0].equalsIgnoreCase("timeline") && sender.hasPermission("lumamenu.admin"))
            return java.util.stream.Stream.concat(engine.timelines().timelines.keySet().stream(), java.util.stream.Stream.of("stop"))
                .filter(s -> s.startsWith(args[1])).sorted().toList();
        if (args.length == 2 && args[0].equalsIgnoreCase("debug"))
            return List.of("on", "off").stream().filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        if (args.length == 2 && args[0].equalsIgnoreCase("theme"))
            return engine.themes().names().stream().filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        if (args.length == 2 && args[0].equalsIgnoreCase("mode"))
            return Arrays.stream(RenderMode.values()).map(RenderMode::key)
                .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        return List.of();
    }

    /** A calibrated player's profile follows their mapping; pages are built as they are shown, quitting releases it. */
    @EventHandler public void join(PlayerJoinEvent event) { engine.profile(event.getPlayer()); }
    @EventHandler public void input(org.bukkit.event.player.PlayerInputEvent event) { engine.input(event.getPlayer(), event.getInput()); }
    @EventHandler public void quit(PlayerQuitEvent event) {
        engine.close(event.getPlayer(), Reason.PLAYER_QUIT, false);
        engine.forget(event.getPlayer().getUniqueId());
        inventory.forget(event.getPlayer().getUniqueId());
        hud.forget(event.getPlayer().getUniqueId());
        dialogs.forget(event.getPlayer().getUniqueId());
        joinPrompted.remove(event.getPlayer().getUniqueId());
        joinPack.remove(event.getPlayer().getUniqueId());
        joinWorld.remove(event.getPlayer().getUniqueId());
    }
    @EventHandler public void world(PlayerChangedWorldEvent event) { engine.close(event.getPlayer(), Reason.WORLD_CHANGED, true); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void teleport(PlayerTeleportEvent event) { engine.close(event.getPlayer(), Reason.TELEPORT, true); }
    @EventHandler public void death(PlayerDeathEvent event) { engine.close(event.getEntity(), Reason.PLAYER_DIED, true); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void damage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) engine.close(player, Reason.DAMAGED, true);
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void mode(PlayerGameModeChangeEvent event) { engine.close(event.getPlayer(), Reason.REPLACED, true); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void inventory(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) engine.close(player, Reason.INVENTORY_OPENED, true);
    }
    @EventHandler public void ownerDisabled(PluginDisableEvent event) {
        if (event.getPlugin() != this) engine.ownerDisabled(event.getPlugin());
    }
    @EventHandler public void resource(PlayerResourcePackStatusEvent event) {
        Player player = event.getPlayer();
        if (event.getStatus() != PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED) {
            engine.close(player, Reason.RESOURCE_PACK_CHANGED, true);
            return;
        }
        joinPack.add(player.getUniqueId());
        joinCalibrate(player);
    }
    /** The client mod reports its screen before the client's "loaded world" packet, so only then is {@code calibrated} known. */
    @EventHandler public void loaded(io.papermc.paper.event.player.PlayerClientLoadedWorldEvent event) {
        joinWorld.add(event.getPlayer().getUniqueId());
        joinCalibrate(event.getPlayer());
    }
    /** Join calibration waits for both the pack (hit glyphs and markers) and the loaded world (client mod report). */
    private void joinCalibrate(Player player) {
        UUID id = player.getUniqueId();
        if (!settings.calibrateOnJoin() || !joinPack.contains(id) || !joinWorld.contains(id) || !joinPrompted.add(id)) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!player.isOnline() || engine.calibrated(player) || engine.busy(id)) return;
            try { engine.calibrate(player); }
            catch (RuntimeException error) {
                getLogger().info("Join calibration skipped for " + player.getName() + ": " + error.getMessage());
            }
        }, 20);
    }

    /** The player's client protocol as PacketEvents (with ViaVersion, the real client's) reports it; 0 if unknown. */
    private static int protocol(UUID id) {
        Player player = Bukkit.getPlayer(id);
        var user = player == null ? null : PacketEvents.getAPI().getPlayerManager().getUser(player);
        return user == null ? 0 : user.getClientVersion().getProtocolVersion();
    }

    private void registerDialogMonitor() {
        dialogMonitor = new PacketListenerAbstract(PacketListenerPriority.MONITOR) {
            @Override public void onPacketSend(PacketSendEvent event) {
                if (event.getPacketType() != PacketType.Play.Server.SHOW_DIALOG
                    && event.getPacketType() != PacketType.Play.Server.CLEAR_DIALOG) return;
                Object target = event.getPlayer();
                if (!(target instanceof Player player)) return;
                if (event.isCancelled()) return;
                MenuEngine.Stamp stamp = engine.stamp(player.getUniqueId());
                if (stamp == null) return;
                if (event.getPacketType() == PacketType.Play.Server.SHOW_DIALOG) {
                    try {
                        if (new MenuDialogPacket(event).isMenu()) return;
                    } catch (RuntimeException error) {
                        getLogger().log(Level.WARNING, "Unable to inspect replacement Dialog; cleaning LumaMenu", error);
                    }
                }
                UUID id = player.getUniqueId();
                if (isEnabled()) Bukkit.getScheduler().runTask(LumaMenuPlugin.this, () -> engine.replaced(id, stamp));
            }
        };
        PacketEvents.getAPI().getEventManager().registerListener(dialogMonitor);
    }

    /**
     * Clicks in LumaMenu's Dialogs ({@code lumamenu:} custom actions) are read off the wire: Paper only reports them
     * from 1.21.7. They go no further than LumaMenu.
     */
    private void registerClickListener() {
        clickListener = new PacketListenerAbstract(PacketListenerPriority.LOW) {
            @Override public void onPacketReceive(PacketReceiveEvent event) {
                if (event.getPacketType() != PacketType.Play.Client.CUSTOM_CLICK_ACTION) return;
                var packet = new WrapperPlayClientCustomClickAction(event);
                if (!packet.getId().getNamespace().equals("lumamenu")) return;
                event.setCancelled(true);
                UUID id = event.getUser().getUUID();
                String path = packet.getId().getKey();
                var payload = packet.getPayload();
                if (id == null || !isEnabled()) return;
                Bukkit.getScheduler().runTask(LumaMenuPlugin.this, () -> {
                    Player player = Bukkit.getPlayer(id);
                    if (player == null || dialogs.click(id, path, payload)) return;
                    engine.click(player, path);
                });
            }
        };
        PacketEvents.getAPI().getEventManager().registerListener(clickListener);
    }

    private void registerInventoryGuard() {
        // Last, so whatever other plugins send still reaches the client once the menu closes and resyncs.
        inventoryGuard = new PacketListenerAbstract(PacketListenerPriority.HIGHEST) {
            @Override public void onPacketSend(PacketSendEvent event) {
                var type = event.getPacketType();
                if (type != PacketType.Play.Server.WINDOW_ITEMS && type != PacketType.Play.Server.SET_SLOT
                    && type != PacketType.Play.Server.SET_PLAYER_INVENTORY
                    && type != PacketType.Play.Server.SET_CURSOR_ITEM) return;
                UUID id = event.getUser().getUUID();
                if (id == null || !inventory.masked(id) || event.isCancelled()) return;
                if (type == PacketType.Play.Server.WINDOW_ITEMS) {
                    var packet = new WrapperPlayServerWindowItems(event);
                    if (packet.getWindowId() != 0) return;
                    packet.setItems(ClientInventory.hidden());
                    packet.setCarriedItem(com.github.retrooper.packetevents.protocol.item.ItemStack.EMPTY);
                    event.markForReEncode(true);
                } else if (type == PacketType.Play.Server.SET_SLOT) {
                    int window = new WrapperPlayServerSetSlot(event).getWindowId();
                    if (window == 0 || window == -1 || window == -2) event.setCancelled(true);
                } else event.setCancelled(true);
            }
        };
        PacketEvents.getAPI().getEventManager().registerListener(inventoryGuard);
    }

    private void registerRiderGuard(DisplayRenderer renderer) {
        var mirror = new ViewerPassengers<User>();
        renderer.selfMount((player, menu) -> {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            if (user == null) return;
            int vehicle = player.getEntityId();
            int stand = renderer.standIn(player.getUniqueId());
            int[] fallback = DisplayRenderer.realPassengers(player);
            // Resolve against earlier writes on this connection. Our own write must not become the external baseline.
            ChannelHelper.runInEventLoop(user.getChannel(), () -> {
                for (var packet : DisplayRenderer.mounts(vehicle, stand, mirror.mount(user, fallback, new int[0]), menu))
                    user.sendPacketSilently(packet);
            });
        });
        riderGuard = new PacketListenerAbstract(PacketListenerPriority.HIGHEST) {
            @Override public void onUserDisconnect(UserDisconnectEvent event) { mirror.forget(event.getUser()); }
            @Override public void onPacketSend(PacketSendEvent event) {
                var type = event.getPacketType();
                if (event.isCancelled()) return;
                User user = event.getUser();
                if (type == PacketType.Play.Server.RESPAWN || type == PacketType.Play.Server.JOIN_GAME) {
                    mirror.forget(user);
                    return;
                }
                if (type == PacketType.Play.Server.DESTROY_ENTITIES && mirror.hasRiders(user)) {
                    mirror.remove(user, new WrapperPlayServerDestroyEntities(event).getEntityIds());
                    return;
                }
                if (type != PacketType.Play.Server.SET_PASSENGERS || user.getUUID() == null) return;
                var packet = new WrapperPlayServerSetPassengers(event);
                int[] list = packet.getPassengers();
                int vehicle = packet.getEntityId();
                if (vehicle != user.getEntityId()) {
                    if (list.length != 0 && mirror.hasRiders(user)) mirror.remove(user, list);
                    return;
                }
                int[] menu = renderer.menuRiders(user.getUUID(), vehicle);
                int[] merged = mirror.replace(user, list, menu);
                int stand = renderer.standIn(user.getUUID());
                if (stand != 0) {
                    // The viewer's own riders ride the stand-in meanwhile; the menu's stay on the viewer untouched.
                    packet.setEntityId(stand);
                    packet.setPassengers(mirror.mount(user, list, new int[0]));
                    event.markForReEncode(true);
                    return;
                }
                if (merged == null) return;
                packet.setPassengers(merged);
                event.markForReEncode(true);
            }
        };
        PacketEvents.getAPI().getEventManager().registerListener(riderGuard);
    }

    /** Interactions that need the Dialog gone; with a creative-told client they close the menu (see ClientHud). */
    private static final Set<PacketTypeCommon> INTERACTIONS = Set.of(PacketType.Play.Client.PLAYER_DIGGING,
        PacketType.Play.Client.CREATIVE_INVENTORY_ACTION, PacketType.Play.Client.PLAYER_ABILITIES,
        PacketType.Play.Client.ANIMATION, PacketType.Play.Client.INTERACT_ENTITY, PacketType.Play.Client.USE_ITEM,
        PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT, PacketType.Play.Client.PICK_ITEM,
        PacketType.Play.Client.PICK_ITEM_FROM_BLOCK, PacketType.Play.Client.PICK_ITEM_FROM_ENTITY);

    /** HUD packets {@link HudMask} mirrors or hides; system chat only for the action bar it may carry. */
    private static final Set<PacketTypeCommon> HUD_PACKETS = Set.of(PacketType.Play.Server.BOSS_BAR,
        PacketType.Play.Server.DISPLAY_SCOREBOARD, PacketType.Play.Server.SCOREBOARD_OBJECTIVE,
        PacketType.Play.Server.SET_TITLE_TEXT, PacketType.Play.Server.SET_TITLE_SUBTITLE,
        PacketType.Play.Server.SET_TITLE_TIMES, PacketType.Play.Server.CLEAR_TITLES, PacketType.Play.Server.ACTION_BAR,
        PacketType.Play.Server.SYSTEM_CHAT_MESSAGE);

    private void registerHudGuard() {
        // Last, so what is mirrored or hidden is what other plugins finally send.
        hudGuard = new PacketListenerAbstract(PacketListenerPriority.HIGHEST) {
            @Override public void onPacketSend(PacketSendEvent event) {
                var type = event.getPacketType();
                if (event.isCancelled()) return;
                if (type == PacketType.Play.Server.POST_EFFECTS || type == PacketType.Configuration.Server.POST_EFFECTS) {
                    User user = event.getUser();
                    if (user == null || serverProtocol != ClientVersions.SCOPED_BLUR
                            || user.getClientVersion().getProtocolVersion() != ClientVersions.SCOPED_BLUR) return;
                    var packet = type == PacketType.Play.Server.POST_EFFECTS
                        ? new WrapperPlayServerPostEffects(event)
                        : new WrapperConfigServerPostEffects(event);
                    var effects = hudMask.effects(user, packet.getPostEffects());
                    if (!effects.equals(packet.getPostEffects())) {
                        packet.setPostEffects(effects);
                        event.markForReEncode(true);
                    }
                    return;
                }
                if (!HUD_PACKETS.contains(type)) return;
                User user = event.getUser();
                if (user == null) return;
                boolean hide = false;
                if (type == PacketType.Play.Server.BOSS_BAR)
                    hide = hudMask.bossBar(user, new WrapperPlayServerBossBar(event));
                else if (type == PacketType.Play.Server.DISPLAY_SCOREBOARD) {
                    var packet = new WrapperPlayServerDisplayScoreboard(event);
                    hide = hudMask.display(user, packet.getPosition(), packet.getScoreName());
                } else if (type == PacketType.Play.Server.SCOREBOARD_OBJECTIVE) {
                    if (!hudMask.showsSidebar(user)) return;
                    var packet = new WrapperPlayServerScoreboardObjective(event);
                    if (packet.getMode() == WrapperPlayServerScoreboardObjective.ObjectiveMode.REMOVE)
                        hudMask.objectiveRemoved(user, packet.getName());
                } else if (type == PacketType.Play.Server.SET_TITLE_TEXT)
                    hide = hudMask.title(user, new WrapperPlayServerSetTitleText(event).getTitle());
                else if (type == PacketType.Play.Server.SET_TITLE_SUBTITLE)
                    hudMask.subtitle(user, new WrapperPlayServerSetTitleSubtitle(event).getSubtitle());
                else if (type == PacketType.Play.Server.SET_TITLE_TIMES) {
                    var packet = new WrapperPlayServerSetTitleTimes(event);
                    hudMask.times(user, packet.getFadeInTicks(), packet.getStayTicks(), packet.getFadeOutTicks());
                } else if (type == PacketType.Play.Server.CLEAR_TITLES)
                    hudMask.clearTitles(user, new WrapperPlayServerClearTitles(event).getReset());
                else if (!hudMask.hidden(user)) return;
                else if (type == PacketType.Play.Server.ACTION_BAR) {
                    hudMask.actionBar(user, new WrapperPlayServerActionBar(event).getActionBarText());
                    hide = true;
                } else {
                    // Chat stays visible; only a system message drawn as the action bar is hidden.
                    var packet = new WrapperPlayServerSystemChatMessage(event);
                    if (!packet.isOverlay()) return;
                    hudMask.actionBar(user, packet.getMessage());
                    hide = true;
                }
                if (hide) event.setCancelled(true);
            }
            @Override public void onUserDisconnect(UserDisconnectEvent event) { hudMask.forget(event.getUser()); }
            @Override public void onPacketReceive(PacketReceiveEvent event) {
                if (!INTERACTIONS.contains(event.getPacketType())) return;
                UUID id = event.getUser().getUUID();
                if (id == null || !hud.creative(id)) return;
                // The server ignores creative slots from a survival player anyway; do not let them through.
                if (event.getPacketType() == PacketType.Play.Client.CREATIVE_INVENTORY_ACTION) event.setCancelled(true);
                if (!isEnabled()) return;
                Bukkit.getScheduler().runTask(LumaMenuPlugin.this, () -> {
                    Player player = Bukkit.getPlayer(id);
                    if (player != null) engine.interacted(player);
                });
            }
        };
        PacketEvents.getAPI().getEventManager().registerListener(hudGuard);
    }

    /**
     * The LumaMenu client mod announces itself and its GUI size on {@link ClientMods#CLIENT}; registering the channel
     * is what lets the mod send (Paper lists incoming channels to the client on join).
     */
    private void registerClientMod() {
        getServer().getMessenger().registerOutgoingPluginChannel(this, ClientMods.SCENE);
        getServer().getMessenger().registerIncomingPluginChannel(this, ClientMods.CLIENT, (channel, player, message) -> {
            Runnable report = () -> {
                if (!player.isOnline()) return;
                try { engine.client(player, message); }
                catch (IllegalArgumentException error) {
                    getLogger().info("Ignored LumaMenu client report from " + player.getName() + ": " + error.getMessage());
                }
            };
            if (Bukkit.isPrimaryThread()) report.run(); else Bukkit.getScheduler().runTask(this, report);
        });
    }

    private final class Platform implements MenuEngine.Host {
        @Override public boolean cornerClose() { return settings.cornerClose(); }
        @Override public boolean closeWithEscape() { return settings.closeWithEscape(); }
        @Override public boolean escapeFooter() { return settings.escapeFooter(); }
        @Override public String screenNotice() { return settings.screenNotice(); }
        @Override public boolean zoom() { return settings.zoom(); }
        @Override public int calibrationClicks() { return settings.calibrationClicks(); }
        @Override public boolean submerged(Player player) {
            return player.isUnderWater() || player.getEyeLocation().getBlock().getType() == org.bukkit.Material.LAVA;
        }
        /** The client mod hides the HUD and hand itself and draws no world camera, so it needs none of this. */
        @Override public void begin(Player player) {
            if (engine.modded(player)) return;
            inventory.begin(player);
            try {
                hud.begin(player, settings.hideExperienceBar());
                if (settings.backgroundBlur() && serverProtocol == ClientVersions.SCOPED_BLUR) {
                    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
                    if (user != null && user.getClientVersion().getProtocolVersion() == ClientVersions.SCOPED_BLUR)
                        hudMask.markDepth(user, true);
                }
            } catch (RuntimeException error) {
                try { end(player); }
                catch (RuntimeException cleanup) { error.addSuppressed(cleanup); }
                throw error;
            }
        }
        @Override public void end(Player player) {
            try {
                User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
                if (user != null) hudMask.markDepth(user, false);
            } finally {
                try { hud.end(player); }
                finally { inventory.end(player); }
            }
        }
        @Override public void mask(Player player) {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            if (user != null) hudMask.hide(user, settings.replaceCrosshair());
        }
        @Override public void unmask(Player player) {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            if (user != null && player.isOnline()) hudMask.show(user);
        }
        @Override public boolean look(Player player, boolean down) { return down; }
        @Override public boolean crouching(Player player) { return player.getPose() == org.bukkit.entity.Pose.SNEAKING; }
        @Override public void requireMain() {
            if (!Bukkit.isPrimaryThread()) throw new IllegalStateException(Messages.tr("luma-menu-plugin.023"));
        }
        @Override public void checkClient(Player player) {
            if (!ClientVersions.supported(protocol(player.getUniqueId())))
                throw new IllegalStateException(Messages.tr("luma-menu-plugin.022"));
            if (!player.hasResourcePack()) throw new IllegalStateException(Messages.tr("luma-menu-plugin.021"));
        }
        @Override public int dialogPad(UUID player) { return ClientVersions.pad(protocol(player)); }
        @Override public boolean enhanced(UUID player) { return protocol(player) == ClientVersions.NEWEST; }
        @Override public boolean cinematic(Player player) {
            return ClientVersions.cinematic(serverProtocol, protocol(player.getUniqueId()));
        }
        @Override public void show(Player player, Component body, ClickEvent exit, int bodyWidth, MenuEngine.Close close,
                                   boolean escape) {
            dialogs.show(player.getUniqueId(), PacketDialogs.menu(body, exit, bodyWidth, close, escape));
        }
        @Override public void show(Player player, Component body, ClickEvent exit, int bodyWidth, MenuEngine.Close close,
                                   boolean escape, Component title) {
            dialogs.show(player.getUniqueId(), PacketDialogs.menu(body, exit, bodyWidth, close, escape, title));
        }
        @Override public void hide(Player player) { dialogs.hide(player.getUniqueId()); }
        @Override public void message(Player player, String text) { player.sendMessage(Component.text(text)); }
        @Override public void command(Player player, String command) {
            player.performCommand(command.startsWith("/") ? command.substring(1) : command);
        }
        @Override public void console(String command) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command.startsWith("/") ? command.substring(1) : command);
        }
        @Override public Runnable later(Runnable task, long ticks) {
            var scheduled = Bukkit.getScheduler().runTaskLater(LumaMenuPlugin.this, task, ticks);
            return scheduled::cancel;
        }
        @Override public void closed(Player player, UUID session, String page, org.bukkit.plugin.Plugin owner,
                                     Reason reason) {
            Bukkit.getPluginManager().callEvent(new LumaMenuClosedEvent(player, session, page, owner, reason));
        }
        @Override public void sound(Player player, String sound, float volume, float pitch) {
            String key = MenuEngine.soundKey(sound, name -> io.papermc.paper.registry.RegistryAccess.registryAccess()
                .getRegistry(RegistryKey.SOUND_EVENT).keyStream()
                .filter(event -> event.getNamespace().equals(org.bukkit.NamespacedKey.MINECRAFT)
                    && event.getKey().toUpperCase(Locale.ROOT).replace('.', '_').equals(name))
                .findFirst().orElseThrow(() -> new IllegalArgumentException(Messages.tr("luma-menu-plugin.020", name))).toString());
            player.playSound(player.getLocation(), key, SoundCategory.MASTER, volume, pitch);
        }
        @Override public void failure(Throwable error) { getLogger().log(Level.WARNING, "LumaMenu operation failed", error); }
        @Override public void form(Player player, MenuEngine.FormView form,
                                   java.util.function.Consumer<Map<String, String>> submitted, Runnable cancelled) {
            dialogs.form(player.getUniqueId(), form, submitted, cancelled);
        }
        @Override public void presets(Player player, MenuEngine.PresetView view,
                                      java.util.function.Consumer<MenuEngine.PresetChoice> chosen) {
            dialogs.presets(player.getUniqueId(), view, chosen);
        }
        /** Reflection, so PlaceholderAPI stays optional. */
        @Override public String placeholders(Player player, String text) {
            var papi = Bukkit.getPluginManager().getPlugin("PlaceholderAPI");
            if (papi == null || !papi.isEnabled()) return null;
            try {
                String value = (String) Class.forName("me.clip.placeholderapi.PlaceholderAPI", true,
                        papi.getClass().getClassLoader())
                    .getMethod("setPlaceholders", org.bukkit.OfflinePlayer.class, String.class).invoke(null, player, text);
                return value == null || value.equals(text) ? null : value;
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(Messages.tr("luma-menu-plugin.012"), error); }
        }
        /** Skript stores variable names in lower case; reflection keeps Skript optional. */
        @Override public Object skript(String name) {
            var skript = Bukkit.getPluginManager().getPlugin("Skript");
            if (skript == null || !skript.isEnabled()) return null;
            try {
                return Class.forName("ch.njol.skript.variables.Variables", true, skript.getClass().getClassLoader())
                    .getMethod("getVariable", String.class, org.bukkit.event.Event.class, boolean.class)
                    .invoke(null, name.toLowerCase(Locale.ROOT), null, false);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(Messages.tr("luma-menu-plugin.011"), error); }
        }
        @Override public void skriptCall(String function, Object... arguments) {
            try {
                Object found = skriptClass("ch.njol.skript.lang.function.Functions")
                    .getMethod("getFunction", String.class).invoke(null, function);
                if (found == null) throw new IllegalStateException(Messages.tr("luma-menu-plugin.010", function));
                Object[][] parameters = new Object[arguments.length][];
                for (int i = 0; i < arguments.length; i++) parameters[i] = new Object[]{arguments[i]};
                Class<?> type = skriptClass("ch.njol.skript.lang.function.Function");
                try { type.getMethod("execute", Object[][].class).invoke(found, (Object) parameters); }
                finally { type.getMethod("resetReturnValue").invoke(found); }
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(Messages.tr("luma-menu-plugin.009", function), error); }
        }
        @Override public List<Object> skriptList(String name) {
            if (!skriptEnabled()) return List.of();
            try {
                var values = (Iterator<?>) skriptClass("ch.njol.skript.variables.Variables")
                    .getMethod("getVariableIterator", String.class, boolean.class, org.bukkit.event.Event.class)
                    .invoke(null, name, false, null);
                var second = skriptClass("ch.njol.util.Pair").getMethod("getSecond");
                List<Object> result = new ArrayList<>();
                while (values.hasNext()) result.add(second.invoke(values.next()));
                return result;
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(Messages.tr("luma-menu-plugin.008", name), error); }
        }
        @Override public void skriptSet(String name, Object value) {
            if (!skriptEnabled()) return;
            try {
                skriptClass("ch.njol.skript.variables.Variables")
                    .getMethod("setVariable", String.class, Object.class, org.bukkit.event.Event.class, boolean.class)
                    .invoke(null, name, value, null, false);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(Messages.tr("luma-menu-plugin.007", name), error); }
        }
        private boolean skriptEnabled() {
            var skript = Bukkit.getPluginManager().getPlugin("Skript");
            return skript != null && skript.isEnabled();
        }
        private Class<?> skriptClass(String name) throws ClassNotFoundException {
            var skript = Bukkit.getPluginManager().getPlugin("Skript");
            if (skript == null || !skript.isEnabled()) throw new IllegalStateException(Messages.tr("luma-menu-plugin.006"));
            return Class.forName(name, true, skript.getClass().getClassLoader());
        }
        @Override public String server() {
            return getDataFolder().getAbsoluteFile().getParentFile().getParentFile().getName();
        }
    }

    static Settings readSettings(org.bukkit.configuration.ConfigurationSection config) {
        for (String key : List.of("corner-close", "hide-warning", "calibrate-on-join", "close-with-escape",
                "hide-experience-bar", "replace-crosshair", "escape-footer", "hide-focus-outline", "block-icons", "zoom", "background-blur"))
            if (config.contains(key) && !config.isBoolean(key))
                throw new IllegalArgumentException(Messages.tr("layouts.001", key));
        return new Settings(config.getBoolean("corner-close", true), config.getBoolean("hide-warning", true),
            HitGeometry.step(config.get("rotation-hit-step")), config.getBoolean("calibrate-on-join", true),
            config.getBoolean("close-with-escape", true), config.getBoolean("hide-experience-bar", true),
            config.getBoolean("replace-crosshair", false), clicks(config), config.getBoolean("escape-footer", true),
            config.getBoolean("hide-focus-outline", true), benchExclude(config), screenNotice(config),
            config.getBoolean("block-icons", true), config.getString("block-icons-client-jar", ""),
            config.getBoolean("zoom", true), config.getBoolean("background-blur", false));
    }
    static String screenNotice() { return Messages.tr("notice.screen-change"); }
    /** Plain one-line text: its color carries the calibrated height, so color codes cannot apply. */
    private static String screenNotice(org.bukkit.configuration.ConfigurationSection config) {
        Object value = config.get("screen-change-notice", screenNotice());
        if (!(value instanceof String text)) throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.005"));
        if (text.contains("&") || text.contains("§") || text.contains("\n"))
            throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.004"));
        if (TextLayout.measure(text) > HitSurface.ADVANCE)
            throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.003", HitSurface.ADVANCE));
        return text;
    }
    /** Layout file IDs {@code /lumamenu bench} skips (menus players do not open from the menu, e.g. block UIs). */
    private static Set<String> benchExclude(org.bukkit.configuration.ConfigurationSection config) {
        if (!config.contains("bench-exclude")) return Set.of();
        if (!config.isList("bench-exclude")) throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.002"));
        Set<String> files = new LinkedHashSet<>();
        for (Object value : config.getList("bench-exclude", List.of())) {
            if (!(value instanceof String file)) throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.002"));
            String id = file.replaceFirst("\\.yml$", "");
            Layouts.checkId(id);
            files.add(id);
        }
        return Set.copyOf(files);
    }
    private static int clicks(org.bukkit.configuration.ConfigurationSection config) {
        Object value = config.get("calibration-clicks", Calibration.DEFAULT_CLICKS);
        if (!(value instanceof Integer clicks) || !Calibration.STEPS.containsKey(clicks))
            throw new IllegalArgumentException(Messages.tr("luma-menu-plugin.001"));
        return clicks;
    }
}

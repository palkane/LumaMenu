package dev.lumamenu;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBossBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerClearTitles;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleSubtitle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleText;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleTimes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerClearDialog;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage;
import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import io.papermc.paper.registry.set.RegistrySet;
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
    private final OwnDialogs ownDialogs = new OwnDialogs();
    private Settings settings;
    private MenuCache cache;
    /** Players already offered the join calibration this login. */
    private final Set<UUID> joinPrompted = new HashSet<>();
    private final Set<UUID> joinPack = new HashSet<>();
    private final Set<UUID> joinWorld = new HashSet<>();
    private MenuBench bench;

    record Settings(boolean cornerClose, boolean hideWarning, int rotationHitStep, boolean calibrateOnJoin,
                    boolean closeWithEscape, boolean hideExperienceBar, boolean replaceCrosshair, int calibrationClicks,
                    boolean escapeFooter, boolean hideFocusOutline, Set<String> benchExclude, String screenNotice) {}

    @Override public void onEnable() {
        try {
            if (!Bukkit.getMinecraftVersion().equals("26.3"))
                throw new IllegalStateException(Messages.tr("luma-menu-plugin.061"));
            var packetPlugin = Bukkit.getPluginManager().getPlugin("packetevents");
            if (packetPlugin == null || !packetPlugin.getPluginMeta().getVersion().startsWith("2.14.0"))
                throw new IllegalStateException(Messages.tr("luma-menu-plugin.060"));
            Path data = getDataFolder().toPath();
            if (!Files.exists(data.resolve("config.yml"))) release("config.yml", firstLanguage());
            Messages.use(getConfig().getString("language", firstLanguage()), data);
            ResourceNamespace.configure(getConfig().getString("resource-namespace", ResourceNamespace.OWN));
            settings = readSettings(getConfig());
            layouts = data.resolve("layouts");
            Files.createDirectories(layouts);
            // A bundled layout written now is missing from a saved cache, so that cache is compiled afresh.
            boolean added = false;
            for (String name : List.of("showcase.yml", "demo.yml", "coordinates.yml", "transforms.yml", "features.yml",
                    "calibration-check.yml", "motion.yml"))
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
                @Override public void sendRaw(Object user, Object buffer) { ((User) user).sendPacketSilently(buffer); }
                @Override public void release(Object buffer) { ByteBufHelper.release(buffer); }
                @Override public void run(Object user, Runnable task) {
                    ChannelHelper.runInEventLoop(((User) user).getChannel(), task);
                }
                @Override public void later(Runnable task, long ticks) {
                    if (isEnabled()) Bukkit.getScheduler().runTaskLater(LumaMenuPlugin.this, task, ticks);
                }
                @Override public long nanoTime() { return System.nanoTime(); }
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
            registerInventoryGuard();
            registerRiderGuard(renderer);
            registerHudGuard();
            registerClientMod();
            bench = new MenuBench(this, engine, data, () -> settings.benchExclude());
            bench.register();
            Bukkit.getScheduler().runTaskTimer(this, engine::tick, 1, 1);
            Bukkit.getOnlinePlayers().forEach(engine::warm);
            getLogger().info("LumaMenu ready; Paper/Leaf26.3 protocol777. Merge pack: " + pack);
        } catch (Exception error) {
            getLogger().log(Level.SEVERE, "LumaMenu startup failed; existing files retained", error);
            Bukkit.getPluginManager().disablePlugin(this);
        }
    }

    /** Rescans {@code images/}, hands the catalog to the renderer and re-exports the pack with every used image. */
    private Path exportPack() throws java.io.IOException {
        ImageCatalog images = ImageCatalog.scan(Layouts.images(layouts));
        renderer.images(images);
        return MenuResources.export(getDataFolder().toPath().resolve("resourcepack"), settings.hideWarning(),
            settings.replaceCrosshair(), settings.hideFocusOutline(), settings.escapeFooter(), images,
            engine.imageModels(images));
    }

    /** {@code /lumamenu reload [file]}: one layout file, or (null) every layout, the themes and config.yml. */
    private String reload(String file) throws Exception {
        long start = System.nanoTime();
        if (file != null) {
            engine.reloadFile(layouts, file);
            Bukkit.getOnlinePlayers().forEach(engine::warm);
            exportPack();
            return Messages.tr("luma-menu-plugin.056", file, engine.pages().size(), (System.nanoTime() - start) / 1_000_000);
        }
        var candidate = new org.bukkit.configuration.file.YamlConfiguration();
        candidate.load(getDataFolder().toPath().resolve("config.yml").toFile());
        String previous = Messages.language();
        Settings next;
        try {
            Messages.use(candidate.getString("language", firstLanguage()), getDataFolder().toPath());
            next = readSettings(candidate);
            engine.reload(layouts, next.rotationHitStep());
        } catch (Exception error) {
            Messages.use(previous, getDataFolder().toPath());
            throw error;
        }
        markStamp();
        Bukkit.getOnlinePlayers().forEach(engine::warm);
        settings = next;
        exportPack();
        return Messages.tr("luma-menu-plugin.055", engine.pages().size(), engine.profileCount(), engine.rotationHitStep(), (System.nanoTime() - start) / 1_000_000);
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

    /** What the saved compiled pages depend on besides the layout files: message language and LumaMenu version. */
    private String cacheStamp() { return Messages.language() + "\n" + getPluginMeta().getVersion(); }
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
            public String reload(String file) throws Exception { return LumaMenuPlugin.this.reload(file); }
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
                        sender.sendMessage(Messages.tr("luma-menu-plugin.024", reload(args.length == 2 ? args[1].replaceFirst("\\.yml$", "") : null)));
                    }
                    case "status" -> sender.sendMessage("LumaMenu " + getPluginMeta().getVersion()
                        + " pages=" + engine.pages().size() + " profiles=" + engine.profileCount()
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

    @EventHandler public void click(PlayerCustomClickEvent event) {
        if (!event.getIdentifier().namespace().equals("lumamenu")
            || !(event.getCommonConnection() instanceof PlayerGameConnection connection)) return;
        Runnable action = () -> engine.click(connection.getPlayer(), event.getIdentifier().value());
        if (Bukkit.isPrimaryThread()) action.run(); else Bukkit.getScheduler().runTask(this, action);
    }
    /** A calibrated player's profile is built in the background right away; quitting releases it. */
    @EventHandler public void join(PlayerJoinEvent event) { engine.warm(event.getPlayer()); }
    @EventHandler public void input(org.bukkit.event.player.PlayerInputEvent event) { engine.input(event.getPlayer(), event.getInput()); }
    @EventHandler public void quit(PlayerQuitEvent event) {
        engine.close(event.getPlayer(), Reason.PLAYER_QUIT, false);
        engine.forget(event.getPlayer().getUniqueId());
        inventory.forget(event.getPlayer().getUniqueId());
        hud.forget(event.getPlayer().getUniqueId());
        ownDialogs.clear(event.getPlayer().getUniqueId());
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

    private void registerDialogMonitor() {
        dialogMonitor = new PacketListenerAbstract(PacketListenerPriority.MONITOR) {
            @Override public void onPacketSend(PacketSendEvent event) {
                if (event.getPacketType() != PacketType.Play.Server.SHOW_DIALOG
                    && event.getPacketType() != PacketType.Play.Server.CLEAR_DIALOG) return;
                Object target = event.getPlayer();
                if (!(target instanceof Player player)) return;
                if (event.getPacketType() == PacketType.Play.Server.SHOW_DIALOG
                    && ownDialogs.consume(player.getUniqueId())) return;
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
        // Late, so other plugins' passenger edits are kept; vanilla SET_PASSENGERS would otherwise dismount the menu.
        riderGuard = new PacketListenerAbstract(PacketListenerPriority.HIGHEST) {
            @Override public void onPacketSend(PacketSendEvent event) {
                if (event.getPacketType() != PacketType.Play.Server.SET_PASSENGERS || event.isCancelled()) return;
                UUID id = event.getUser().getUUID();
                if (id == null || !renderer.riding(id)) return;
                var packet = new WrapperPlayServerSetPassengers(event);
                int[] merged = renderer.passengers(id, packet.getEntityId(), packet.getPassengers());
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

    /** HUD packets {@link HudMask} mirrors or hides; chat ones only matter while a menu hides the HUD. */
    private static final Set<PacketTypeCommon> HUD_PACKETS = Set.of(PacketType.Play.Server.BOSS_BAR,
        PacketType.Play.Server.DISPLAY_SCOREBOARD, PacketType.Play.Server.SCOREBOARD_OBJECTIVE,
        PacketType.Play.Server.SET_TITLE_TEXT, PacketType.Play.Server.SET_TITLE_SUBTITLE,
        PacketType.Play.Server.SET_TITLE_TIMES, PacketType.Play.Server.CLEAR_TITLES, PacketType.Play.Server.ACTION_BAR,
        PacketType.Play.Server.SYSTEM_CHAT_MESSAGE, PacketType.Play.Server.CHAT_MESSAGE,
        PacketType.Play.Server.DISGUISED_CHAT, PacketType.Play.Server.DELETE_CHAT);

    private void registerHudGuard() {
        // Last, so what is mirrored or held is what other plugins finally send.
        hudGuard = new PacketListenerAbstract(PacketListenerPriority.HIGHEST) {
            @Override public void onPacketSend(PacketSendEvent event) {
                var type = event.getPacketType();
                if (!HUD_PACKETS.contains(type) || event.isCancelled()) return;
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
                    // Copied before any wrapper reads the event: held chat goes out later exactly as encoded.
                    Object encoded = event.getFullBufferClone();
                    if (type == PacketType.Play.Server.SYSTEM_CHAT_MESSAGE) {
                        var packet = new WrapperPlayServerSystemChatMessage(event);
                        if (packet.isOverlay()) {
                            ByteBufHelper.release(encoded);
                            hudMask.actionBar(user, packet.getMessage());
                            event.setCancelled(true);
                            return;
                        }
                    }
                    hide = hudMask.hold(user, encoded);
                    if (!hide) ByteBufHelper.release(encoded);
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
        @Override public int calibrationClicks() { return settings.calibrationClicks(); }
        @Override public boolean submerged(Player player) {
            return player.isUnderWater() || player.getEyeLocation().getBlock().getType() == org.bukkit.Material.LAVA;
        }
        /** The client mod hides the HUD and hand itself and draws no world camera, so it needs none of this. */
        @Override public void begin(Player player) {
            if (engine.modded(player)) return;
            inventory.begin(player);
            try { hud.begin(player, settings.hideExperienceBar()); }
            catch (RuntimeException error) {
                inventory.end(player);
                throw error;
            }
        }
        @Override public void end(Player player) {
            ownDialogs.clear(player.getUniqueId());
            try { hud.end(player); }
            finally { inventory.end(player); }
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
        @Override public void requireMain() {
            if (!Bukkit.isPrimaryThread()) throw new IllegalStateException(Messages.tr("luma-menu-plugin.023"));
        }
        @Override public void checkClient(Player player) {
            var user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            if (user == null || user.getClientVersion().getProtocolVersion() != 777)
                throw new IllegalStateException(Messages.tr("luma-menu-plugin.022"));
            if (!player.hasResourcePack()) throw new IllegalStateException(Messages.tr("luma-menu-plugin.021"));
        }
        @Override public void show(Player player, Component body, ClickEvent exit, int bodyWidth, MenuEngine.Close close,
                                   boolean escape) {
            show(player, body, exit, bodyWidth, close, escape, Component.text(" "));
        }
        @Override public void show(Player player, Component body, ClickEvent exit, int bodyWidth, MenuEngine.Close close,
                                   boolean escape, Component title) {
            var payload = (ClickEvent.Payload.Custom) exit.payload();
            Dialog dialog = Dialog.create(factory -> {
                // A notice adds a 33-high footer but drops the list's empty grid and its 10 spacing, so with two fewer
                // body rows its footer+content height equals the corner list's and the body sits at the same Y. The
                // hidden footer's button is blank and 1 wide: it only carries Esc.
                var action = DialogAction.customClick(payload.key(), payload.nbt());
                DialogType type = switch (close) {
                    case CORNER -> DialogType.dialogList(RegistrySet.keySet(RegistryKey.DIALOG, List.of())).build();
                    case NATIVE -> DialogType.notice(ActionButton.builder(Component.text(Messages.tr("hit-surface.001"))).width(60).action(action).build());
                    case HIDDEN -> DialogType.notice(ActionButton.builder(Component.empty()).width(1).action(action).build());
                };
                factory.empty().base(DialogBase.builder(title).pause(false)
                    .canCloseWithEscape(close.footer() || escape)
                    .afterAction(DialogBase.DialogAfterAction.NONE)
                    .body(List.of(DialogBody.plainMessage(body, bodyWidth))).build())
                    .type(type);
            });
            ownDialogs.expect(player.getUniqueId());
            try { player.showDialog(dialog); }
            catch (RuntimeException error) { ownDialogs.cancel(player.getUniqueId()); throw error; }
        }
        /**
         * Sent silently: the Dialog monitor only sees other plugins' Dialogs. Its stamp is read when the packet is
         * flushed, so our own clear before a same-tick replacement (重新定位 on the check page) used to close the new
         * calibration as REPLACED and leave its Dialog on screen with no live click.
         */
        @Override public void hide(Player player) {
            PacketEvents.getAPI().getPlayerManager().sendPacketSilently(player, new WrapperPlayServerClearDialog());
        }
        /** While a menu hides the HUD, LumaMenu's own messages skip the chat hold. */
        @Override public void message(Player player, String text) {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            if (user != null && hudMask.hiding(user)) hudMask.say(user, Component.text(text));
            else player.sendMessage(Component.text(text));
        }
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
        /** Native multi-action Dialog with text inputs; Paper keeps the click callbacks, each used once. */
        @Override public void form(Player player, MenuEngine.FormView form,
                                   java.util.function.Consumer<Map<String, String>> submitted, Runnable cancelled) {
            boolean[] done = {false};
            java.util.function.Consumer<Runnable> once = task -> {
                Runnable run = () -> { if (done[0]) return; done[0] = true; task.run(); };
                if (Bukkit.isPrimaryThread()) run.run();
                else if (isEnabled()) Bukkit.getScheduler().runTask(LumaMenuPlugin.this, run);
            };
            var options = net.kyori.adventure.text.event.ClickCallback.Options.builder()
                .uses(1).lifetime(java.time.Duration.ofHours(1)).build();
            // Layout field keys may hold '-', which vanilla input names (letters, digits, '_') refuse.
            List<io.papermc.paper.registry.data.dialog.input.DialogInput> inputs = java.util.stream.IntStream
                .range(0, form.inputs().size()).mapToObj(index -> {
                    var input = form.inputs().get(index);
                    var text = io.papermc.paper.registry.data.dialog.input.DialogInput.text(MenuEngine.inputName(index),
                        Component.text(input.label())).initial(input.initial()).maxLength(input.maxLength())
                        .width(input.width());
                    if (input.multiline()) text.multiline(
                        io.papermc.paper.registry.data.dialog.input.TextDialogInput.MultilineOptions.create(null,
                            input.height()));
                    return (io.papermc.paper.registry.data.dialog.input.DialogInput) text.build();
                })
                .toList();
            var submit = ActionButton.builder(Component.text(form.submit()))
                .action(DialogAction.customClick((view, audience) -> once.accept(() -> {
                    Map<String, String> values = new LinkedHashMap<>();
                    for (int i = 0; i < form.inputs().size(); i++) {
                        String text = view.getText(MenuEngine.inputName(i));
                        if (text != null) values.put(form.inputs().get(i).key(), text);
                    }
                    submitted.accept(values);
                }), options)).build();
            var cancel = ActionButton.builder(Component.text(form.cancel()))
                .action(DialogAction.customClick((view, audience) -> once.accept(cancelled), options)).build();
            Dialog dialog = Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text(form.title())).pause(false).canCloseWithEscape(true)
                    .afterAction(DialogBase.DialogAfterAction.NONE).inputs(inputs).build())
                .type(DialogType.multiAction(List.of(submit)).exitAction(cancel).build()));
            ownDialogs.expect(player.getUniqueId());
            try { player.showDialog(dialog); }
            catch (RuntimeException error) { ownDialogs.cancel(player.getUniqueId()); throw error; }
        }
        @Override public void presets(Player player, MenuEngine.PresetView view,
                                      java.util.function.Consumer<MenuEngine.PresetChoice> chosen) {
            boolean[] done = {false};
            java.util.function.Function<MenuEngine.PresetChoice, io.papermc.paper.registry.data.dialog.action.DialogActionCallback> pick =
                choice -> (view0, audience) -> {
                    Runnable run = () -> { if (done[0]) return; done[0] = true; chosen.accept(choice); };
                    if (Bukkit.isPrimaryThread()) run.run();
                    else if (isEnabled()) Bukkit.getScheduler().runTask(LumaMenuPlugin.this, run);
                };
            var options = net.kyori.adventure.text.event.ClickCallback.Options.builder()
                .uses(1).lifetime(java.time.Duration.ofHours(1)).build();
            List<ActionButton> buttons = new ArrayList<>();
            for (int i = 0; i < view.labels().size(); i++) {
                buttons.add(ActionButton.builder(Component.text(view.labels().get(i))).width(200)
                    .tooltip(Component.text(Messages.tr("luma-menu-plugin.019")))
                    .action(DialogAction.customClick(pick.apply(new MenuEngine.PresetChoice(MenuEngine.PresetAction.USE, i)), options)).build());
                buttons.add(ActionButton.builder(Component.text(Messages.tr("luma-menu-plugin.018"), NamedTextColor.RED)).width(50)
                    .action(DialogAction.customClick(pick.apply(new MenuEngine.PresetChoice(MenuEngine.PresetAction.DELETE, i)), options)).build());
            }
            if (view.canAdd())
                buttons.add(ActionButton.builder(Component.text(Messages.tr("luma-menu-plugin.017"))).width(200)
                    .tooltip(Component.text(Messages.tr("luma-menu-plugin.016")))
                    .action(DialogAction.customClick(pick.apply(new MenuEngine.PresetChoice(MenuEngine.PresetAction.ADD, -1)), options)).build());
            var cancel = ActionButton.builder(Component.text(Messages.tr("hit-surface.001"))).width(100)
                .action(DialogAction.customClick(pick.apply(new MenuEngine.PresetChoice(MenuEngine.PresetAction.CANCEL, -1)), options)).build();
            String note = view.labels().isEmpty() ? Messages.tr("luma-menu-plugin.015")
                : Messages.tr("luma-menu-plugin.014", CalibrationPresets.MAX, (view.canAdd() ? Messages.tr("luma-menu-plugin.063") : Messages.tr("luma-menu-plugin.062")));
            Dialog dialog = Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text(Messages.tr("luma-menu-plugin.013"))).pause(false).canCloseWithEscape(true)
                    .body(List.of(DialogBody.plainMessage(Component.text(note), 260))).build())
                .type(DialogType.multiAction(buttons).columns(2).exitAction(cancel).build()));
            ownDialogs.expect(player.getUniqueId());
            try { player.showDialog(dialog); }
            catch (RuntimeException error) { ownDialogs.cancel(player.getUniqueId()); throw error; }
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
                "hide-experience-bar", "replace-crosshair", "escape-footer", "hide-focus-outline"))
            if (config.contains(key) && !config.isBoolean(key))
                throw new IllegalArgumentException(Messages.tr("layouts.001", key));
        return new Settings(config.getBoolean("corner-close", true), config.getBoolean("hide-warning", true),
            HitGeometry.step(config.get("rotation-hit-step")), config.getBoolean("calibrate-on-join", true),
            config.getBoolean("close-with-escape", true), config.getBoolean("hide-experience-bar", true),
            config.getBoolean("replace-crosshair", false), clicks(config), config.getBoolean("escape-footer", true),
            config.getBoolean("hide-focus-outline", true), benchExclude(config), screenNotice(config));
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

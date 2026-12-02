package dev.lumamenu;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Compiles every layout of a layouts folder and writes each page's compiled form, one page per line, so a layout
 * migration can prove every page still compiles to the same displays, click areas and actions. The page motion and
 * the timelines beside the layouts go to the output file plus {@code .motion}: per page its transition and bound
 * tracks, per timeline its bound channels and signals.
 * Args: layouts folder, output file.
 */
public final class LayoutDump {
    /** Action names in their current spelling, so dumps from both sides of the rename compare. */
    private static final Map<String, String> ACTIONS = Map.of("open:", "page:", "command-in-place:", "run-here:",
        "command:", "run:", "tell:", "say:", "animate:", "play:", "stop-animation:", "stop:");
    private static final Pattern ELEMENT = Pattern.compile("(?<=\\[|, )(open:|command-in-place:|command:|tell:|animate:|stop-animation:)");
    private static final Pattern RETURN = Pattern.compile("(?<=\\[|, )return(?=[,\\]])");

    public static void main(String[] args) throws Exception {
        Messages.use("zh_CN", null);
        PacketEvents.setAPI(new OfflineApi());
        Path layouts = Path.of(args[0]);
        var pages = new TreeMap<>(Layouts.load(layouts, ImageCatalog.scan(Layouts.images(layouts))));
        List<String> lines = new ArrayList<>();
        pages.forEach((id, page) -> lines.add(id + "\t" + normalize(page.toString())));
        Files.write(Path.of(args[1]), lines);
        List<String> motion = new ArrayList<>();
        pages.forEach((id, page) -> {
            if (!id.equals(Themes.base(id))) return;
            Animations.Plan plan = Animations.plan(page);
            List<String> play = new ArrayList<>();
            for (Animations.Track track : page.motion().loops().values())
                if (track.start() == Animations.Start.PLAY) play.add(bound(Animations.bind(page, track)));
            if (plan.empty() && play.isEmpty()) return;
            motion.add(id + "\ttransition " + transition(plan.transition()));
            plan.opening().stream().map(LayoutDump::bound).sorted().forEach(b -> motion.add(id + "\topen " + b));
            play.stream().sorted().forEach(b -> motion.add(id + "\tplay " + b));
        });
        var timelines = Timelines.load(Timelines.directory(layouts), pages);
        new TreeMap<>(timelines.timelines).forEach((id, t) -> {
            motion.add("timeline " + id + "\t" + t.page + " ticks=" + t.ticks + " repeat=" + t.repeat + " stay=" + t.stay
                + " permission=" + t.permission);
            for (var b : t.plan(pages.get(t.page)).opening()) motion.add("timeline " + id + "\tchannel " + bound(b));
            for (var s : t.signals) {
                String text = s.text();
                if (s.kind().equals("sound")) {
                    var sound = MenuEngine.Sound.parse(text);
                    text = sound.id() + "|" + num(sound.volume()) + "|" + num(sound.pitch());
                }
                motion.add("timeline " + id + "\tsignal " + s.tick() + " " + s.kind() + " " + text);
            }
        });
        Files.write(Path.of(args[1] + ".motion"), motion);
        System.out.println("LayoutDump: " + pages.size() + " pages, " + timelines.timelines.size() + " timelines from " + layouts);
    }

    static String normalize(String text) {
        int motion = text.lastIndexOf(", motion=Motion[");
        if (motion >= 0) text = text.substring(0, motion) + "]";
        text = ELEMENT.matcher(text).replaceAll(match -> ACTIONS.get(match.group(1)));
        return RETURN.matcher(text).replaceAll("home").replace("Variable[type=state,", "Variable[type=session,");
    }

    static String transition(Animations.Transition t) {
        if (t == null) return "none";
        return "enter=" + phase(t.enter()) + " leave=" + phase(t.leave());
    }
    static String phase(Animations.Phase p) {
        if (p == null) return "none";
        return p.duration() + "/" + easing(p.easing()) + "/" + num(p.dx()) + "," + num(p.dy()) + "/" + num(p.scaleX()) + ","
            + num(p.scaleY()) + "/" + num(p.opacity());
    }
    static String bound(Animations.Bound b) {
        var t = b.track();
        StringBuilder out = new StringBuilder(t.id() + " slots=" + Arrays.toString(b.slots()) + " " + t.property() + " ticks="
            + t.duration() + " " + easing(t.easing()) + " " + t.repeat().name().toLowerCase(Locale.ROOT) + " keys=");
        for (var k : t.keys()) {
            out.append("[").append(num(k.at())).append(" ");
            for (double v : k.vector()) out.append(num(v)).append(",");
            out.append(" ").append(Integer.toHexString(k.color())).append(" '").append(k.text()).append("' ")
                .append(k.easing() == null ? "-" : easing(k.easing())).append("]");
        }
        return out.toString();
    }
    static String easing(Animations.Easing e) {
        return e.name().equals("bezier") ? "bezier(" + num(e.x1()) + "," + num(e.y1()) + "," + num(e.x2()) + "," + num(e.y2()) + ")" : e.name();
    }
    static String num(double v) { return String.format(Locale.ROOT, "%.4f", v + 0.0); }

    private static final class OfflineApi extends PacketEventsAPI<Object> {
        public boolean isLoaded() { return true; }
        public void init() {}
        public boolean isInitialized() { return true; }
        public boolean isTerminated() { return false; }
        public Object getPlugin() { return null; }
        public ServerManager getServerManager() { return () -> ServerVersion.V_26_3; }
        public com.github.retrooper.packetevents.manager.protocol.ProtocolManager getProtocolManager() { return null; }
        public com.github.retrooper.packetevents.manager.player.PlayerManager getPlayerManager() { return null; }
        public com.github.retrooper.packetevents.netty.NettyManager getNettyManager() {
            return new io.github.retrooper.packetevents.impl.netty.NettyManagerImpl();
        }
        public com.github.retrooper.packetevents.injector.ChannelInjector getInjector() { return null; }
    }
}

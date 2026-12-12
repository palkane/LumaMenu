import com.google.gson.*;
import com.mojang.blaze3d.font.*;
import com.mojang.serialization.JsonOps;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.font.*;
import net.minecraft.client.gui.font.glyphs.*;
import net.minecraft.client.gui.font.providers.*;
import net.minecraft.network.chat.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.RandomSource;

import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** Offline execution of actual 26.3 codecs/font/hit visitors. No GPU upload or player/client control. */
public final class NativeHitChecks {
    private static int checks, pixels;
    private static final Map<String, Map<Integer, BakedGlyph>> fonts = new HashMap<>();
    private static final List<GlyphProvider> providers = new ArrayList<>();
    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
        checks++;
    }
    private static ResourceManager manager(Path pack) {
        return (ResourceManager) Proxy.newProxyInstance(NativeHitChecks.class.getClassLoader(),
            new Class[]{ResourceManager.class}, (proxy, method, args) -> {
                if (method.getName().equals("open")) {
                    Identifier id = (Identifier) args[0];
                    return Files.newInputStream(pack.resolve("assets/" + id.getNamespace() + "/" + id.getPath()));
                }
                throw new UnsupportedOperationException(method.toString());
            });
    }
    private static BakedGlyph bake(UnbakedGlyph glyph) {
        return glyph.bake(new UnbakedGlyph.Stitcher() {
            public BakedGlyph stitch(GlyphInfo info, GlyphBitmap bitmap) {
                return new BakedSheetGlyph(info, null, null, 0, 1, 0, 1,
                    bitmap.getLeft(), bitmap.getRight(), bitmap.getTop(), bitmap.getBottom());
            }
            public BakedGlyph getMissing() { throw new AssertionError("missing glyph"); }
        });
    }
    private static void load(Path pack, String name, boolean mutant) throws Exception {
        Map<Integer, BakedGlyph> glyphs = new HashMap<>();
        var json = JsonParser.parseString(Files.readString(pack.resolve("assets/lumamenu/font/" + name + ".json")))
            .getAsJsonObject();
        for (var entry : json.getAsJsonArray("providers")) {
            var def = entry.getAsJsonObject();
            GlyphProvider provider;
            if (def.get("type").getAsString().equals("bitmap")) {
                if (mutant) { def.addProperty("height", 9); def.addProperty("ascent", 1); }
                var decoded = BitmapProvider.Definition.CODEC.codec().parse(JsonOps.INSTANCE, def).getOrThrow();
                provider = decoded.unpack().left().orElseThrow().load(manager(pack));
            } else {
                provider = SpaceProvider.Definition.CODEC.codec().parse(JsonOps.INSTANCE, def)
                    .getOrThrow().unpack().left().orElseThrow().load(manager(pack));
            }
            providers.add(provider);
            for (int code : provider.getSupportedGlyphs()) {
                var glyph = provider.getGlyph(code);
                if (name.equals("hit") && !mutant) {
                    int width = code < 0xF1200 ? 1 : 2 << ((code - 0xF1200) / 81);
                    check(glyph.info().getAdvance() == width, "transparent glyph advance: " + width);
                }
                if (name.equals("hit_debug") && code != 0xF2FFF)
                    check(glyph.info().getAdvance() == 2, "visible debug glyph advance is width+1 in 26.3");
                if (name.equals("hit_debug") && code == 0xF2FFF) check(glyph.info().getAdvance() == -1, "debug step back");
                glyphs.put(code, bake(glyph));
            }
        }
        fonts.put("lumamenu:" + name, glyphs);
    }
    /**
     * Registers a CraftEngine-style bitmap font provider under {@code font}; returns each glyph's real 26.3 quad
     * (left, right, top, bottom in text pixels from the pen position).
     */
    static Map<Integer, float[]> bitmap(Path pack, String font, JsonObject definition) throws Exception {
        var decoded = BitmapProvider.Definition.CODEC.codec().parse(JsonOps.INSTANCE, definition).getOrThrow();
        var provider = decoded.unpack().left().orElseThrow().load(manager(pack));
        providers.add(provider);
        Map<Integer, float[]> quads = new HashMap<>();
        var glyphs = fonts.computeIfAbsent(font, key -> new HashMap<>());
        for (int code : provider.getSupportedGlyphs()) {
            var glyph = provider.getGlyph(code);
            glyphs.put(code, bake(glyph));
            glyph.bake(new UnbakedGlyph.Stitcher() {
                public BakedGlyph stitch(GlyphInfo info, GlyphBitmap bitmap) {
                    quads.put(code, new float[]{bitmap.getLeft(), bitmap.getRight(), bitmap.getTop(), bitmap.getBottom()});
                    return null;
                }
                public BakedGlyph getMissing() { throw new AssertionError("missing glyph"); }
            });
        }
        return quads;
    }
    /** A space provider's character: advances {@code advance} and draws nothing. */
    static void space(String font, int code, float advance) {
        fonts.computeIfAbsent(font, key -> new HashMap<>()).put(code, bake(new EmptyGlyph(advance)));
    }
    static Font font() { return font(List.of()); }

    private static Font font(List<FontWidths.Run> defaultWidths) { return font(defaultWidths, false); }
    /** {@code visible}: default-font characters are drawn as full-height quads of their real width, like the client's. */
    private static Font font(List<FontWidths.Run> defaultWidths, boolean visible) {
        return new Font(new Font.Provider() {
            public GlyphSource glyphs(FontDescription description) {
                if (description instanceof FontDescription.AtlasSprite) return new GlyphSource() {
                    // An atlas sprite object as 26.3 PlainTextRenderable lays it out: 8x8 from the pen, its top a pixel
                    // above the line, advancing 8; its pixels come from the atlas, which offline layout does not need.
                    public BakedGlyph getGlyph(int code) {
                        return new BakedSheetGlyph(GlyphInfo.simple(8), null, null, 0, 1, 0, 1, 0, 8, -1, 7);
                    }
                    public BakedGlyph getRandomGlyph(RandomSource random, int code) { return getGlyph(code); }
                };
                String id = ((FontDescription.Resource) description).id().toString();
                return new GlyphSource() {
                    public BakedGlyph getGlyph(int code) {
                        var glyph = fonts.getOrDefault(id, Map.of()).get(code);
                        if (glyph == null && (code == 10 || code == 32)) return bake(new EmptyGlyph(4));
                        if (glyph == null && id.equals("minecraft:default"))
                            for (var run : defaultWidths)
                                if (code >= run.start() && code < run.start() + run.length())
                                    return visible && run.advance() > 1
                                        ? new BakedSheetGlyph(GlyphInfo.simple(run.advance()), null, null, 0, 1, 0, 1,
                                            0, run.advance() - 1, 0, 8)
                                        : bake(new EmptyGlyph(run.advance()));
                        if (glyph == null) throw new AssertionError("missing " + id + " glyph " + code);
                        return glyph;
                    }
                    public BakedGlyph getRandomGlyph(RandomSource random, int code) { return getGlyph(code); }
                };
            }
            public EffectGlyph effect() { return null; }
        });
    }
    private static String action(Style style) {
        return style.getClickEvent() instanceof ClickEvent.Custom click ? click.id().toString() : null;
    }
    private static void fixture(Font font, Path path) throws Exception {
        var json = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        int width = json.get("width").getAsInt(), height = json.get("height").getAsInt();
        int originX = json.get("originX").getAsInt(), originY = json.get("originY").getAsInt();
        int rowsExpected = json.get("rows").getAsInt(), advance = json.get("advance").getAsInt();
        int bodyWidth = json.get("bodyWidth").getAsInt();
        // Lift fixtures start that many units above the first hit row; there overlapping glyphs resolve last-wins.
        int lift = json.has("lift") ? json.get("lift").getAsInt() : 0, shift = 6 - lift;
        var component = ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, json.get("body")).getOrThrow();
        {
            var common = new net.minecraft.server.dialog.CommonDialogData(Component.literal(" "), Optional.empty(),
                true, false, net.minecraft.server.dialog.DialogAction.NONE,
                List.of(new net.minecraft.server.dialog.body.PlainMessage(component, bodyWidth)), List.of());
            var dialog = new net.minecraft.server.dialog.DialogListDialog(common, net.minecraft.core.HolderSet.direct(),
                Optional.empty(), 1, 1);
            var packet = new net.minecraft.network.protocol.common.ClientboundShowDialogPacket(
                net.minecraft.core.Holder.direct(dialog));
            var buffer = io.netty.buffer.Unpooled.buffer();
            try {
                var codec = net.minecraft.network.protocol.common.ClientboundShowDialogPacket.CONTEXT_FREE_STREAM_CODEC;
                codec.encode(buffer, packet);
                int bytes = buffer.readableBytes();
                var decoded = codec.decode(buffer);
                check(decoded.dialog().value().common().body().getFirst()
                    instanceof net.minecraft.server.dialog.body.PlainMessage message
                    && message.contents().equals(component), "full native ShowDialog packet roundtrip");
                System.out.println(path.getFileName() + " ShowDialog wire bytes: " + bytes);
            } finally { buffer.release(); }
        }
        if (path.getFileName().toString().equals("demo.json")) {
            var footerBody = DialogGeometry.rows(net.minecraft.util.Mth.clamp(rowsExpected - 2, 1, rowsExpected));
            int shifted = 0;
            for (int h = 120; h <= 720; h++) {
                var corner = DialogGeometry.measure(component, font, bodyWidth, DialogGeometry.Mode.CORNER, 480, h);
                var notice = DialogGeometry.measure(footerBody, font, bodyWidth, DialogGeometry.Mode.NOTICE, 480, h);
                var old = DialogGeometry.measure(component, font, bodyWidth, DialogGeometry.Mode.LIST_FOOTER, 480, h);
                check(notice.bodyY() == corner.bodyY() && notice.maxScroll() == corner.maxScroll()
                        && notice.bodyHeight() == corner.bodyHeight() - 18,
                    "native close page body Y equals calibration frame at 480x" + h);
                check(notice.escape() && DialogGeometry.sentExit(notice) && !corner.escape(),
                    "native close page Esc sends the close action at 480x" + h);
                if (old.bodyY() != corner.bodyY() || old.maxScroll() != corner.maxScroll()) shifted++;
            }
            var reported = DialogGeometry.measure(component, font, bodyWidth, DialogGeometry.Mode.LIST_FOOTER, 480, 252);
            check(shifted > 0 && reported.bodyY() == 33 && reported.maxScroll() == 12
                && DialogGeometry.measure(component, font, bodyWidth, DialogGeometry.Mode.CORNER, 480, 252).bodyY() == 49,
                "fault control: list exit footer reproduces the reported 16-unit shift at 480x252");
            System.out.println("Footer geometry: notice matches calibration for 480x120..720; old list footer shifted at "
                + shifted + " heights");
            var frame = DialogGeometry.rows(rowsExpected);
            int odd = 0;
            for (int screen = 300; screen <= 700; screen++)
                for (int canvas = 452; canvas >= 40; canvas -= 52) {
                    var full = DialogGeometry.measure(frame, font, 462, DialogGeometry.Mode.CORNER, screen, 252);
                    var narrow = DialogGeometry.measure(frame, font, canvas + 10, DialogGeometry.Mode.CORNER, screen, 252);
                    if (full.bodyX() + 462 > screen - 10) continue;
                    check(narrow.bodyX() == full.bodyX() + (452 - canvas) / 2 && narrow.bodyY() == full.bodyY(),
                        "even canvas " + canvas + " starts at its frame origin on a " + screen + "-wide screen");
                    var oddBody = DialogGeometry.measure(frame, font, canvas + 9, DialogGeometry.Mode.CORNER, screen, 252);
                    if (oddBody.bodyX() != full.bodyX() + (452 - canvas + 1) / 2) odd++;
                }
            check(odd > 0, "fault control: odd canvas widths drift by half a unit on some screens");
            System.out.println("Canvas geometry: even widths 452..88 align on every 300..700-wide screen that fits the frame; odd widths drift " + odd);
        }
        var lines = font.split(component, bodyWidth);
        check(lines.size() == rowsExpected, path + " actual native row framing");
        boolean coordinates = path.getFileName().toString().equals("coordinates.json");
        check(NativeDialogChecks.noScroll(component, font, bodyWidth, false, coordinates),
            path + " full native Dialog cannot scroll at 480x247 without footer");
        if (coordinates) {
            check(!NativeDialogChecks.noScroll(component, font, bodyWidth, true, true),
                "fault control: restoring footer reproduces actual screen wheel movement");
            check(!NativeDialogChecks.noScroll(component.copy().append("\n\n\n"), font, bodyWidth, false, false),
                "fault control: restoring excess rows reproduces native wheel movement");
        }
        List<ActiveArea> areas = new ArrayList<>();
        List<TextRenderable.Styled> overlay = new ArrayList<>();
        boolean debug = path.getFileName().toString().endsWith("-debug.json");
        List<Font.PreparedText> prepared = new ArrayList<>();
        for (int row = 0; row < lines.size(); row++) {
            check(font.width(lines.get(row)) == advance, path + " no actual font wrapping");
            var text = font.prepareText(lines.get(row), 0, row * 9, -1, false, false, 0);
            prepared.add(text);
            text.visit(new Font.GlyphVisitor() {
                public void acceptGlyph(TextRenderable.Styled glyph) {
                    if (action(glyph.style()) != null) areas.add(glyph);
                    else if (glyph.style().getFont() instanceof FontDescription.Resource r
                        && r.id().toString().equals("lumamenu:hit_debug")) overlay.add(glyph);
                }
                public void acceptEmptyArea(EmptyArea area) { if (action(area.style()) != null) areas.add(area); }
            });
        }
        String[][] actual = new String[height][width], expected = new String[height][width];
        for (var area : areas) {
            for (int y = Math.max(0, (int) Math.floor(area.activeTop()) - shift);
                 y < Math.min(height, (int) Math.ceil(area.activeBottom()) - shift); y++)
                for (int x = Math.max(0, (int) Math.floor(area.activeLeft()));
                     x < Math.min(width, (int) Math.ceil(area.activeRight())); x++)
                    if (net.minecraft.client.gui.ActiveTextCollector.isPointInRectangle(x + .5f, y + shift + .5f,
                            area.activeLeft(), area.activeTop(), area.activeRight(), area.activeBottom())) {
                        if (lift == 0 && actual[y][x] != null && !actual[y][x].equals(action(area.style())))
                            throw new AssertionError(path + " overlapping callbacks " + x + "," + y);
                        actual[y][x] = action(area.style());
                    }
        }
        for (var entry : json.getAsJsonArray("boxes")) {
            var box = entry.getAsJsonObject();
            int left = box.get("x").getAsInt() - originX, top = box.get("y").getAsInt() - originY;
            for (int y = top; y < top + box.get("height").getAsInt(); y++)
                for (int x = left; x < left + box.get("width").getAsInt(); x++)
                    expected[y][x] = box.get("id").getAsString();
        }
        if (debug) {
            // The tinted overlay must paint exactly the pixels that carry a menu callback (not the corner "×").
            boolean[][] painted = new boolean[height][width];
            for (var glyph : overlay)
                for (int y = Math.max(0, (int) Math.floor(glyph.top()) - shift); y < Math.min(height, (int) Math.ceil(glyph.bottom()) - shift); y++)
                    for (int x = Math.max(0, (int) Math.floor(glyph.left())); x < Math.min(width, (int) Math.ceil(glyph.right())); x++)
                        if (x + .5f > glyph.left() && x + .5f < glyph.right() && y + shift + .5f > glyph.top() && y + shift + .5f < glyph.bottom())
                            painted[y][x] = true;
            String close = json.has("close") ? json.get("close").getAsString() : null;
            for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                boolean menu = expected[y][x] != null && !expected[y][x].equals(close);
                if (painted[y][x] != menu) throw new AssertionError(path + " debug overlay mismatch at " + x + "," + y);
            }
            check(!overlay.isEmpty() || Arrays.stream(expected).flatMap(Arrays::stream).allMatch(Objects::isNull),
                path + " debug overlay drawn");
        }
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            if (!Objects.equals(actual[y][x], expected[y][x]))
                throw new AssertionError(path + " native pixel callback mismatch at " + x + "," + y);
            if (coordinates && !(y < 9 && x >= width - 10) && actual[y][x] == null)
                throw new AssertionError(path + " uncovered test pixel at " + x + "," + y);
            pixels++;
        }
        checks++;
        Constructor<?> ctor = Class.forName("net.minecraft.client.gui.ActiveTextCollector$1").getDeclaredConstructors()[0];
        ctor.setAccessible(true);
        for (var entry : json.getAsJsonArray("boxes")) {
            var box = entry.getAsJsonObject();
            Set<String> found = new HashSet<>();
            String[] last = {null};
            Consumer<Style> consumer = style -> { if (action(style) != null) { found.add(action(style)); last[0] = action(style); } };
            var visitor = (Font.GlyphVisitor) ctor.newInstance(box.get("x").getAsFloat() - originX + .5f,
                box.get("y").getAsFloat() - originY + shift + .5f, consumer);
            prepared.forEach(text -> text.visit(visitor));
            check(lift == 0 ? found.equals(Set.of(box.get("id").getAsString())) : box.get("id").getAsString().equals(last[0]),
                path + " actual visitor chooses intended action");
        }
        if (json.has("absolute")) {
            // The calibration probe is 462 wide: a body of the same width shares its X on every screen width.
            var probe = DialogGeometry.rows(16);
            var narrowBody = ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, json.get("narrow")).getOrThrow();
            int narrowWidth = json.get("narrowWidth").getAsInt(), shifted = 0;
            for (int screenWidth = 400; screenWidth <= 700; screenWidth++) {
                int probeX = DialogGeometry.measure(probe, font, 462, DialogGeometry.Mode.CORNER, screenWidth, 252).bodyX();
                check(DialogGeometry.measure(component, font, bodyWidth, DialogGeometry.Mode.CORNER, screenWidth, 252).bodyX() == probeX,
                    path + " padded body shares the probe's X on a " + screenWidth + "-wide screen");
                var narrow = DialogGeometry.measure(narrowBody, font, narrowWidth, DialogGeometry.Mode.CORNER, screenWidth, 252);
                if (narrow.bodyX() != probeX + (462 - narrowWidth) / 2) shifted++;
            }
            check(shifted > 0, path + " fault control: the narrower body drifts from the probe on some screen widths");
            // Real clicks at absolute screen positions on the user's 480x252 GUI.
            int screenHeight = json.get("screen").getAsInt();
            var layout = DialogGeometry.measure(component, font, bodyWidth, DialogGeometry.Mode.CORNER, 480, screenHeight);
            var narrowLayout = DialogGeometry.measure(narrowBody, font, narrowWidth, DialogGeometry.Mode.CORNER, 480, screenHeight);
            int clicked = 0, narrowMisses = 0;
            for (var entry : json.getAsJsonArray("boxes")) {
                var box = entry.getAsJsonObject();
                float gx = layout.bodyX() + 4 + box.get("x").getAsInt() + .5f;
                float gy = layout.bodyY() + 10 + box.get("y").getAsInt() - originY + .5f;
                var sent = NativeDialogChecks.click(component, font, bodyWidth, 480, screenHeight, gx, gy, true);
                check(sent.size() == 1 && sent.getFirst().toString().equals(box.get("id").getAsString()),
                    path + " absolute screen click lands on " + box);
                float right = layout.bodyX() + 4 + box.get("x").getAsInt() + box.get("width").getAsInt() - .5f;
                check(NativeDialogChecks.click(component, font, bodyWidth, 480, screenHeight, right, gy, true)
                    .equals(sent), path + " absolute screen click lands on the right edge of " + box);
                var missed = NativeDialogChecks.click(narrowBody, font, narrowWidth, 480, screenHeight, right, gy, true);
                if (!(missed.size() == 1 && missed.getFirst().toString().equals(box.get("id").getAsString()))) narrowMisses++;
                clicked++;
            }
            check(clicked > 0 && narrowMisses > 0, path + " fault control: the narrower body misses some of the same clicks");
            System.out.println(path.getFileName() + " absolute clicks " + clicked + "; narrower body shifted on "
                + shifted + " screen widths and missed " + narrowMisses + " clicks at 480 wide (probe X "
                + layout.bodyX() + ", narrow X " + narrowLayout.bodyX() + ")");
        }
        if (json.has("notice")) {
            // The notice's glyphs carry the calibrated height in their color, and real screen clicks on the boxes,
            // including the pixels under the notice, still reach the hit glyphs drawn after it.
            int screenHeight = json.get("screen").getAsInt();
            List<float[]> notice = new ArrayList<>();
            List<Style> styles = new ArrayList<>();
            prepared.getFirst().visit(new Font.GlyphVisitor() {
                public void acceptGlyph(TextRenderable.Styled glyph) {
                    add(glyph.style(), glyph.left(), glyph.right(), glyph.top(), glyph.bottom());
                }
                public void acceptEmptyArea(EmptyArea area) {
                    add(area.style(), area.activeLeft(), area.activeRight(), area.activeTop(), area.activeBottom());
                }
                private void add(Style style, float l, float r, float t, float b) {
                    if (style.getColor() == null || style.getColor().getValue() >> 16 != 7) return;
                    notice.add(new float[]{l, r, t, b});
                    styles.add(style);
                }
            });
            check(!notice.isEmpty(), path + " notice glyphs on the first line");
            for (var style : styles) {
                int rgb = style.getColor().getValue();
                Integer shadow = style.getShadowColor();
                check((rgb >> 8 & 0xB0) == 0x80 && ((rgb >> 8 & 15) << 8 | rgb & 255) == screenHeight
                        && shadow != null && shadow == (0xFF060000 | rgb & 0xFFFF),
                    path + " notice color #" + Integer.toHexString(rgb) + " carries height " + screenHeight);
            }
            float left = (bodyWidth - advance) / 2f;
            int clicked = 0, under = 0;
            for (var entry : json.getAsJsonArray("boxes")) {
                var box = entry.getAsJsonObject();
                int x0 = box.get("x").getAsInt() - originX, y0 = box.get("y").getAsInt() - originY;
                int w = box.get("width").getAsInt(), h = box.get("height").getAsInt();
                List<int[]> points = new ArrayList<>(List.of(new int[]{x0 + w / 2, y0 + h / 2}));
                for (var g : notice)
                    for (int x = Math.max(x0, (int) Math.ceil(g[0])); x < Math.min(x0 + w, g[1]); x += 7)
                        for (int y = y0; y < y0 + h; y++)
                            if (y + shift + .5f > g[2] && y + shift + .5f < g[3]) points.add(new int[]{x, y});
                for (int[] p : points) {
                    var sent = NativeDialogChecks.click(component, font, bodyWidth, 480, screenHeight,
                        left + p[0] + .5f, 10 + p[1] + .5f);
                    check(sent.size() == 1 && sent.getFirst().toString().equals(box.get("id").getAsString()),
                        path + " real click at " + p[0] + "," + p[1] + " reaches " + box + " through the notice, sent " + sent);
                    boolean covered = notice.stream().anyMatch(g -> p[0] + .5f > g[0] && p[0] + .5f < g[1]
                        && p[1] + shift + .5f > g[2] && p[1] + shift + .5f < g[3]);
                    if (covered) under++;
                    clicked++;
                }
            }
            check(under > 0, path + " some clicks land on pixels the notice covers");
            System.out.println(path.getFileName() + " notice glyphs " + notice.size() + "; real screen clicks " + clicked
                + ", " + under + " under the notice");
        }
        if (lift > 0 && !debug) {
            // Through the real screen: clicks in the widget's top margin reach the lifted areas.
            int screenHeight = json.get("screen").getAsInt(), clicked = 0;
            for (var entry : json.getAsJsonArray("boxes")) {
                var box = entry.getAsJsonObject();
                int y = box.get("y").getAsInt() - originY;
                if (y > lift || box.get("id").getAsString().equals(json.get("close").getAsString())) continue;
                // The body line is centred in the widget, inside its 4-unit padding.
                float left = (bodyWidth - advance) / 2f;
                var sent = NativeDialogChecks.click(component, font, bodyWidth, 480, screenHeight,
                    left + box.get("x").getAsInt() - originX + .5f, y + .5f);
                check(sent.size() == 1 && sent.getFirst().toString().equals(box.get("id").getAsString()),
                    path + " real screen click in the lift band at " + box + " sent " + sent);
                clicked++;
            }
            check(clicked > 0, path + " lift band clicks exercised");
            System.out.println(path.getFileName() + " real lift-band screen clicks: " + clicked);
        }
        System.out.println("PASS " + path.getFileName() + " regions=" + json.getAsJsonArray("boxes").size());
    }

    private static void models(Path pack) throws Exception {
        net.minecraft.client.renderer.item.ItemModels.bootstrap();
        net.minecraft.client.color.item.ItemTintSources.bootstrap();
        var item = net.minecraft.client.renderer.item.ClientItem.CODEC.parse(JsonOps.INSTANCE,
            JsonParser.parseString(Files.readString(pack.resolve("assets/lumamenu/items/target.json"))))
            .getOrThrow();
        check(item.model() != null, "actual native item definition accepts calibration target");
        try (var reader = Files.newBufferedReader(pack.resolve("assets/lumamenu/models/item/target.json"))) {
            var model = net.minecraft.client.resources.model.cuboid.CuboidModel.fromStream(reader);
            var geometry = (net.minecraft.client.resources.model.cuboid.UnbakedCuboidGeometry) model.geometry();
            check(geometry.elements().size() == 3, "native calibration cross geometry");
            for (var element : geometry.elements()) {
                check(element.from().z() == 8 && element.to().z() == 8, "zero calibration model thickness");
                check(element.lightEmission() == 15 && element.shadeDirectionOverride() == net.minecraft.core.Direction.UP,
                    "native26.3 calibration model settings");
            }
        }
        for (String[] field : List.of(
            new String[]{"net.minecraft.world.entity.Display", "DATA_TRANSLATION_ID", "11"},
            new String[]{"net.minecraft.world.entity.Display", "DATA_BRIGHTNESS_OVERRIDE_ID", "16"},
            new String[]{"net.minecraft.world.entity.Display$TextDisplay", "DATA_TEXT_ID", "23"},
            new String[]{"net.minecraft.world.entity.Display$ItemDisplay", "DATA_ITEM_STACK_ID", "23"},
            new String[]{"net.minecraft.world.entity.Display$BlockDisplay", "DATA_BLOCK_STATE_ID", "23"})) {
            Field accessor = Class.forName(field[0]).getDeclaredField(field[1]);
            accessor.setAccessible(true);
            Object value = accessor.get(null);
            int id = (int) value.getClass().getMethod("id").invoke(value);
            check(id == Integer.parseInt(field[2]), "native tracked-data index " + field[1]);
        }
    }
    public static void main(String[] args) throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        Path root = Path.of(args[0]), pack = root.resolve("pack");
        try {
            load(pack, "space", false);
            load(pack, "hit", false);
            load(pack, "hit_debug", false);
            load(pack, "chrome", false);
            load(pack, "crosshair", false);
            models(pack);
            NativePlaneChecks.run(root);
            NativeModeChecks.run(root);
            NativeCameraRigChecks.run(root);
            NativeImageChecks.run(root);
            var defaultWidths = TextLayoutChecks.run(root);
            NativeFrameChecks.run(root, font(defaultWidths));
            // replace-crosshair off (fixture pack), then a pack exported with it on.
            NativeCrosshairChecks.invisible(font());
            load(root.resolve("crosshair-pack"), "crosshair", false);
            NativeCrosshairChecks.run(root, font(), fonts.get("lumamenu:crosshair").get(0xE000));
            // Real default-font widths: the screen-change notice is ordinary visible text in the first body line.
            try (var fixtures = Files.list(root.resolve("fixtures"))) {
                for (Path path : fixtures.sorted().toList()) fixture(font(defaultWidths, true), path);
            }
            load(pack, "hit", true);
            boolean caught = false;
            try { fixture(font(), root.resolve("fixtures/adjacent-single-units.json")); }
            catch (AssertionError expected) { caught = true; }
            check(caught, "fault control: whole-line glyph height must break actual one-unit hit checks");
            System.out.println("Native26.3 checks passed: " + (checks + NativeDialogChecks.checks() + NativeFrameChecks.checks() + NativeCrosshairChecks.checks)
                + "; exact GUI pixels checked: " + pixels
                + "; text layout " + TextLayoutChecks.checks + "; fault control rejected; no GPU/client interaction.");
        } finally {
            for (var provider : providers) provider.close();
        }
    }
}

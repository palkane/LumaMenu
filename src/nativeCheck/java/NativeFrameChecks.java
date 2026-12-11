import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.Identifier;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Per-player frames in the real 26.3 Dialog screens: the probe's fixed Y, and full-height bodies that never scroll. */
final class NativeFrameChecks {
    private static int checks;
    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
        checks++;
    }
    static int checks() { return checks; }

    /** MenuZoom.spread per GUI height (from MenuChecks); gui.vsh computes the same. */
    private static java.util.Map<Integer, Integer> spreads = java.util.Map.of();
    private static int spread(int height) { return spreads.getOrDefault(height, 0); }
    /** gui.vsh's luma_menu_outline for a screen of this GUI size (Screen.width/height): a 462 or a zoomed body. */
    static boolean outlineVertex(int width, int height, double x, double y) {
        int rows = Math.max(20, Math.floorDiv(height - 58, 9));
        int left = Math.max(10, Math.floorDiv(width - 462, 2)), top = height - 23 - 9 * rows;
        int body = 462 + 2 * spread(height), wide = Math.max(10, Math.floorDiv(width - body, 2));
        return (near(x, left, left + 1, left + 461, left + 462) || near(x, wide, wide + 1, wide + body - 1, wide + body))
            && (near(y, top, top + 1, height - 16, height - 15) || near(y, top, top + 1, height - 34, height - 33));
    }

    /**
     * Zoomed bodies (MenuZoom) in the real 26.3 Dialog: on every screen at least 4:3 the wider body keeps its rows and
     * sits exactly spread units left of the 462 one, so each line's units keep their place; every click MenuChecks
     * expects there lands on that control; its focus outline is hidden. Adds the outlines to {@code cases} for the GPU.
     */
    static void zoom(Path root, Font font, com.google.gson.JsonArray cases) throws Exception {
        var json = JsonParser.parseString(Files.readString(root.resolve("zoom-bodies.json"))).getAsJsonObject();
        var map = new java.util.HashMap<Integer, Integer>();
        for (var entry : json.getAsJsonObject("spreads").entrySet()) map.put(Integer.parseInt(entry.getKey()), entry.getValue().getAsInt());
        spreads = map;
        int bodies = 0, clicks = 0;
        for (var element : json.getAsJsonArray("bodies")) {
            var fixture = element.getAsJsonObject();
            int screen = fixture.get("screen").getAsInt(), rows = fixture.get("rows").getAsInt();
            int width = fixture.get("bodyWidth").getAsInt(), spread = fixture.get("spread").getAsInt();
            check(spread == spread(screen) && width == 462 + 2 * spread, "fixture spread matches MenuZoom at " + screen);
            var body = ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, fixture.get("body")).getOrThrow();
            for (int screenWidth : new int[]{(int) Math.ceil(screen * 4 / 3.0), (int) Math.round(screen * 16 / 9.0),
                    (int) Math.round(screen * 21 / 9.0)}) {
                var base = DialogGeometry.measure(DialogGeometry.rows(rows), font, 462, DialogGeometry.Mode.CORNER, screenWidth, screen);
                var zoomed = DialogGeometry.measure(body, font, width, DialogGeometry.Mode.CORNER, screenWidth, screen);
                check(zoomed.maxScroll() == 0 && zoomed.bodyWidth() == width && zoomed.bodyY() == base.bodyY()
                        && zoomed.bodyHeight() == base.bodyHeight() && zoomed.bodyX() == base.bodyX() - spread,
                    "zoomed body " + width + " keeps the frame's rows, " + spread + " left of the 462 body at "
                        + screenWidth + "x" + screen + ": " + zoomed + " vs " + base);
                for (int[] quad : outline(zoomed.bodyX(), zoomed.bodyY(), zoomed.bodyWidth(), zoomed.bodyHeight()))
                    check(hidden(screenWidth, screen, quad), "zoomed focus outline is hidden at " + screenWidth + "x" + screen);
                if (spread > 1) for (int[] quad : outline(zoomed.bodyX() + 1, zoomed.bodyY(), zoomed.bodyWidth(), zoomed.bodyHeight()))
                    check(!hidden(screenWidth, screen, quad), "fault control: a zoomed outline one unit right stays visible");
                var item = new com.google.gson.JsonObject();
                item.addProperty("width", screenWidth); item.addProperty("height", screen);
                item.addProperty("guiWidth", screenWidth); item.addProperty("guiHeight", screen);
                item.addProperty("x", zoomed.bodyX()); item.addProperty("y", zoomed.bodyY());
                item.addProperty("w", zoomed.bodyWidth()); item.addProperty("h", zoomed.bodyHeight());
                cases.add(item);
                for (var click : fixture.getAsJsonArray("clicks")) {
                    var c = click.getAsJsonObject();
                    var sent = NativeDialogChecks.click(body, font, width, screenWidth, screen,
                        4 + c.get("x").getAsInt() + .5f, 10 + c.get("y").getAsInt() + .5f);
                    check(sent.size() == 1 && sent.getFirst().getPath().equals(c.get("id").getAsString()),
                        "a real click at " + c + " on the zoomed body at " + screenWidth + "x" + screen + " sends " + sent);
                    clicks++;
                }
                bodies++;
            }
        }
        System.out.println("Zoomed bodies: " + bodies + " placed " + "exactly and " + clicks + " real clicks on their controls");
    }
    /**
     * position_tex_color.vsh's luma_footer_button: the hidden close footer's blank button is 1×20 at
     * (⌊(W−1)/2⌋, H−26); every vertex of its nine-slice quads lies on those two columns and two rows.
     */
    static boolean footerVertex(int width, int height, double x, double y) {
        int left = Math.floorDiv(width - 1, 2), top = height - 26;
        return near(x, left, left + 1) && near(y, top, top + 20);
    }
    private static boolean footerHidden(int width, int height, int[] quad) {
        return footerVertex(width, height, quad[0], quad[1]) && footerVertex(width, height, quad[0], quad[3])
            && footerVertex(width, height, quad[2], quad[1]) && footerVertex(width, height, quad[2], quad[3]);
    }
    private static boolean near(double value, int... lines) {
        for (int line : lines) if (Math.abs(value - line) < .01) return true;
        return false;
    }
    /** The 4 quads GuiGraphicsExtractor.outline fills, as {x0, y0, x1, y1}. */
    static int[][] outline(int x, int y, int width, int height) {
        return new int[][]{{x, y, x + width, y + 1}, {x, y + height - 1, x + width, y + height},
            {x, y + 1, x + 1, y + height - 1}, {x + width - 1, y + 1, x + width, y + height - 1}};
    }
    private static boolean hidden(int width, int height, int[] quad) {
        return outlineVertex(width, height, quad[0], quad[1]) && outlineVertex(width, height, quad[0], quad[3])
            && outlineVertex(width, height, quad[2], quad[1]) && outlineVertex(width, height, quad[2], quad[3]);
    }

    /**
     * hide-focus-outline: the real body widget of every frame (corner list, hidden footer) on many GUI sizes has all
     * 16 outline corners on gui.vsh's lines; outlines one unit off, or of a legacy 20-row body, are not fully hidden.
     * Writes the cases for the GPU check (src/test/python/gui_outline_shader.py).
     */
    static void focusOutlines(Path root, Font font) throws Exception {
        var cases = new com.google.gson.JsonArray();
        zoom(root, font, cases);
        int frames = 0, legacyKept = 0, footers = 0;
        java.util.List<int[]> sizes = new java.util.ArrayList<>();
        for (int width = 320; width <= 1100; width += 13) for (int height = 238; height <= 720; height += 4) sizes.add(new int[]{width, height});
        for (int height = 238; height <= 720; height++) sizes.add(new int[]{480, height});
        for (int width = 300; width <= 1100; width++) sizes.add(new int[]{width, 252});
        for (int[] size : sizes) {
            int width = size[0], height = size[1], rows = Math.max(20, Math.floorDiv(height - 58, 9));
            for (var mode : new DialogGeometry.Mode[]{DialogGeometry.Mode.CORNER, DialogGeometry.Mode.HIDDEN}) {
                var body = DialogGeometry.measure(DialogGeometry.rows(mode == DialogGeometry.Mode.CORNER ? rows : rows - 2),
                    font, 462, mode, width, height);
                check(body.maxScroll() == 0 && body.bodyWidth() == 462, "frame body fits at " + width + "x" + height);
                for (int[] quad : outline(body.bodyX(), body.bodyY(), body.bodyWidth(), body.bodyHeight()))
                    check(hidden(width, height, quad), mode + " focus outline is hidden at " + width + "x" + height);
                for (int[] quad : outline(body.bodyX() + 1, body.bodyY(), body.bodyWidth(), body.bodyHeight()))
                    check(!hidden(width, height, quad), "fault control: an outline one unit right stays visible at "
                        + width + "x" + height);
                for (int[] quad : outline(body.bodyX(), body.bodyY() - 1, body.bodyWidth(), body.bodyHeight()))
                    check(!hidden(width, height, quad), "fault control: an outline one unit up stays visible at "
                        + width + "x" + height);
                if (mode == DialogGeometry.Mode.HIDDEN) {
                    var footer = body.buttons().stream().filter(b -> b[1] >= body.bodyY() + body.bodyHeight()).toList();
                    check(footer.size() == 1, "one footer button at " + width + "x" + height);
                    int[] b = footer.getFirst();
                    int[] quad = {b[0], b[1], b[0] + b[2], b[1] + b[3]};
                    check(footerHidden(width, height, quad), "the hidden footer button " + Arrays.toString(b)
                        + " is the shader's 1x20 at " + width + "x" + height);
                    // The nine-slice of a 1-wide button: empty left/right pieces on its two columns, one inner column.
                    for (int[] piece : new int[][]{{b[0], b[1], b[0], b[1] + 20}, {b[0] + 1, b[1], b[0] + 1, b[1] + 20}})
                        check(footerHidden(width, height, piece), "every nine-slice piece is hidden at " + width + "x" + height);
                    for (int[] shifted : new int[][]{{b[0] + 1, b[1], b[0] + 2, b[1] + 20}, {b[0], b[1] - 1, b[0] + 1, b[1] + 19},
                            {b[0] - 99, b[1], b[0] + 101, b[1] + 20}, {b[0], b[1], b[0] + 1, b[1] + 21}})
                        check(!footerHidden(width, height, shifted), "fault control: a quad off by a unit or a wider "
                            + "button stays visible at " + width + "x" + height);
                    footers++;
                }
                frames++;
                if (frames % 37 == 0 || width == 480 && height == 252) {
                    var item = new com.google.gson.JsonObject();
                    item.addProperty("width", width); item.addProperty("height", height);
                    item.addProperty("guiWidth", width); item.addProperty("guiHeight", height);
                    item.addProperty("x", body.bodyX()); item.addProperty("y", body.bodyY());
                    item.addProperty("w", body.bodyWidth()); item.addProperty("h", body.bodyHeight());
                    if (mode == DialogGeometry.Mode.HIDDEN) footer(item, body);
                    cases.add(item);
                }
            }
            if (height >= 300) {
                var legacy = DialogGeometry.measure(DialogGeometry.rows(20), font, 462, DialogGeometry.Mode.CORNER, width, height);
                boolean all = true;
                for (int[] quad : outline(legacy.bodyX(), legacy.bodyY(), legacy.bodyWidth(), legacy.bodyHeight()))
                    all &= hidden(width, height, quad);
                if (!all) legacyKept++;
            }
        }
        check(legacyKept > 0, "a legacy 20-row body (old calibration) keeps its outline");
        // Real windows give fractional GUI sizes; the screen is their ceiling, as gui.vsh assumes.
        double[][] windows = {{1920, 1009, 4}, {1920, 1080, 4}, {2560, 1369, 6}, {1366, 705, 3}, {1280, 689, 3}, {1600, 837, 3}};
        for (double[] window : windows) {
            double guiWidth = window[0] / window[2], guiHeight = window[1] / window[2];
            int width = (int) Math.ceil(guiWidth), height = (int) Math.ceil(guiHeight);
            int rows = Math.max(20, Math.floorDiv(height - 58, 9));
            var body = DialogGeometry.measure(DialogGeometry.rows(rows), font, 462, DialogGeometry.Mode.CORNER, width, height);
            if (body.maxScroll() != 0) continue;
            var item = new com.google.gson.JsonObject();
            item.addProperty("width", width); item.addProperty("height", height);
            item.addProperty("guiWidth", guiWidth); item.addProperty("guiHeight", guiHeight);
            item.addProperty("x", body.bodyX()); item.addProperty("y", body.bodyY());
            item.addProperty("w", body.bodyWidth()); item.addProperty("h", body.bodyHeight());
            cases.add(item);
            var hidden = DialogGeometry.measure(DialogGeometry.rows(rows - 2), font, 462, DialogGeometry.Mode.HIDDEN, width, height);
            var footerItem = item.deepCopy();
            footerItem.addProperty("x", hidden.bodyX()); footerItem.addProperty("y", hidden.bodyY());
            footerItem.addProperty("w", hidden.bodyWidth()); footerItem.addProperty("h", hidden.bodyHeight());
            footer(footerItem, hidden);
            cases.add(footerItem);
        }
        var json = new com.google.gson.JsonObject();
        json.add("cases", cases);
        Files.writeString(root.resolve("focus-outlines.json"), json.toString());
        System.out.println("Focus outlines: " + frames + " frame bodies hidden exactly, unit shifts kept; "
            + cases.size() + " cases written for the GPU check; " + footers + " hidden footer buttons on the shader's 1x20");
    }

    /** The hidden footer's button rectangle, for the GPU check of position_tex_color.vsh. */
    private static void footer(com.google.gson.JsonObject item, DialogGeometry.Layout body) {
        int[] b = body.buttons().stream().filter(button -> button[1] >= body.bodyY() + body.bodyHeight()).findFirst().orElseThrow();
        var footer = new com.google.gson.JsonArray();
        for (int value : b) footer.add(value);
        item.add("footer", footer);
    }

    static void run(Path root, Font font) throws Exception {
        var json = JsonParser.parseString(Files.readString(root.resolve("screen-frames.json"))).getAsJsonObject();
        int probeRows = json.get("probeRows").getAsInt(), probeTop = json.get("probeTop").getAsInt();
        var probe = DialogGeometry.rows(probeRows);
        for (int screen = 236; screen <= 720; screen++) {
            var layout = DialogGeometry.measure(probe, font, 462, DialogGeometry.Mode.CORNER, 480, screen);
            check(layout.bodyY() + 10 == probeTop && layout.maxScroll() == 0,
                "calibration probe keeps its preferred Y at 480x" + screen);
        }
        for (var element : json.getAsJsonArray("largeProbes")) {
            var probeCase = element.getAsJsonObject();
            int screen = probeCase.get("screen").getAsInt(), width = (int) Math.round(screen * 16 / 9.0);
            var body = ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, probeCase.get("body")).getOrThrow();
            var layout = DialogGeometry.measure(body, font, 462, DialogGeometry.Mode.CORNER, width, screen);
            check(layout.bodyY() + 10 == probeTop && layout.maxScroll() == 0,
                "every range keeps the probe at its preferred Y at " + width + "x" + screen);
            var crossClick = NativeDialogChecks.click(body, font, 462, width, screen,
                4 + probeCase.get("x").getAsFloat(), 10 + probeCase.get("y").getAsFloat());
            check(crossClick.equals(java.util.List.of(Identifier.parse("lumamenu:cell"))),
                "the chosen range receives the cross's click at " + screen + " (" + probeCase.get("x") + ", "
                    + probeCase.get("y") + "): " + crossClick);
            check(NativeDialogChecks.click(body, font, 462, width, screen, 340, 14)
                .equals(java.util.List.of(Identifier.parse("lumamenu:range"))), "the range switch receives a real click");
            check(NativeDialogChecks.click(body, font, 462, width, screen, 450, 10)
                .equals(java.util.List.of(Identifier.parse("lumamenu:exit"))), "the range switch keeps the corner close aligned");
        }
        // Height step (Calibration.Attempt.heightRows): a guess g gives a tall body that is bottom-pinned and does not
        // scroll on every screen g−8..g+13, so its Y = screen−23−9·rows shows the screen height.
        int guesses = 0;
        for (int screen = 238; screen <= 720; screen++)
            for (int guess = screen - 13; guess <= screen + 8; guess++) {
                int rows = Math.max(probeRows, Math.floorDiv(guess - 64, 9));
                var tall = DialogGeometry.measure(DialogGeometry.rows(rows), font, 462, DialogGeometry.Mode.CORNER, 480, screen);
                check(tall.maxScroll() == 0 && tall.bodyY() == screen - 23 - 9 * rows && tall.bodyY() >= 33 && tall.bodyY() <= 62,
                    "height body for guess " + guess + " shows the height of a 480x" + screen + " screen");
                guesses++;
            }
        int overflow = 0, highest = Integer.MAX_VALUE, lowest = 0;
        for (var element : json.getAsJsonArray("screens")) {
            var frame = element.getAsJsonObject();
            int screen = frame.get("screen").getAsInt(), rows = frame.get("rows").getAsInt();
            int extra = frame.get("extra").getAsInt(), top = frame.get("top").getAsInt();
            var corner = DialogGeometry.measure(DialogGeometry.rows(rows), font, 462, DialogGeometry.Mode.CORNER, 480, screen);
            check(corner.maxScroll() == 0, "frame body cannot scroll at 480x" + screen);
            check(corner.bodyY() + 10 + 9 * extra == top, "frame puts the calibration box at its top at 480x" + screen);
            var notice = DialogGeometry.measure(DialogGeometry.rows(rows - 2), font, 462, DialogGeometry.Mode.NOTICE, 480, screen);
            check(notice.maxScroll() == 0 && notice.bodyY() == corner.bodyY(),
                "native close page keeps the frame's body Y at 480x" + screen);
            var hidden = DialogGeometry.measure(DialogGeometry.rows(rows - 2), font, 462, DialogGeometry.Mode.HIDDEN, 480, screen);
            check(hidden.maxScroll() == 0 && hidden.bodyY() == corner.bodyY() && hidden.bodyHeight() == notice.bodyHeight(),
                "hidden close footer keeps the frame's body Y at 480x" + screen);
            // The header's warning button stays (its sprite is hidden by hide-warning); the footer holds one button.
            var footerButtons = hidden.buttons().stream().filter(b -> b[1] >= hidden.bodyY() + hidden.bodyHeight()).toList();
            check(hidden.escape() && DialogGeometry.sentExit(hidden) && footerButtons.size() == 1
                    && footerButtons.getFirst()[2] == 1 && Math.abs(footerButtons.getFirst()[0] - 240) <= 1,
                "hidden close footer: Esc sends the close, its only button is 1 wide at the center at 480x" + screen);
            // Off by one pixel in the measured height must still fit.
            for (int nearby = screen - 1; nearby <= screen + 1; nearby++)
                check(DialogGeometry.measure(DialogGeometry.rows(rows), font, 462, DialogGeometry.Mode.CORNER, 480, nearby)
                    .maxScroll() == 0, "frame for " + screen + " still fits a " + nearby + "-high screen");
            if (DialogGeometry.measure(DialogGeometry.rows(rows + 1), font, 462, DialogGeometry.Mode.CORNER, 480, screen)
                    .maxScroll() > 0) overflow++;
            highest = Math.min(highest, corner.bodyY());
            lowest = Math.max(lowest, corner.bodyY());
        }
        check(overflow > 0, "fault control: one more row scrolls on some screens");
        focusOutlines(root, font);
        check(highest >= 33 && lowest <= 33 + 10 + 8, "frame bodies start within a row of the header");
        System.out.println("Screen frames: probe at Y " + (probeTop - 10) + " for 480x236..720; frames for "
            + json.getAsJsonArray("screens").size() + " heights never scroll, body Y " + highest + ".." + lowest
            + "; one extra row scrolls on " + overflow + "; height bodies checked for " + guesses + " guesses");
    }
}

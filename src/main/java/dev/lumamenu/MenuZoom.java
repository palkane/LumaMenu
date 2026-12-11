package dev.lumamenu;

import java.util.List;

/**
 * Menus drawn larger on taller GUIs. The canvas is 452×180 GUI units, so on a GUI scale of 2 or less a menu is small
 * and text below font size 8 gets fewer screen pixels than its glyph has texels (strokes drop out). A player whose GUI
 * is {@code H} high gets zoom k = H / {@link #REFERENCE} (a 1080p window at GUI scale 3 is the reference look), in
 * steps of 1/{@link #STEPS}: the displays are drawn with the mapping scaled by 1/k about the camera axis, and the click
 * areas are the canvas areas scaled by k about the same point, laid into a wider Dialog body. That body's width depends
 * on the GUI height alone, so gui.vsh can find its focus outline; it stays within a 4:3 screen and the Dialog's 1024.
 * Each page then shrinks k until its own surface (reach-up rows included) fits the player's frame above the footer.
 * Only clients that pad the Dialog body (1.21.11 and later) and v4 calibrations or client mod reports are zoomed.
 */
record MenuZoom(int steps, int spread, double ox, double oy) {
    static final int REFERENCE = 360, STEPS = 32, BODY_LIMIT = 1024;
    /** Extra units each side of the widest zoomed canvas, so an axis a little off the canvas centre still fits. */
    static final int SLACK = 8;
    static final MenuZoom NONE = new MenuZoom(STEPS, 0, 0, 0);

    MenuZoom {
        if (steps < STEPS || spread < 0 || (steps == STEPS) != (spread == 0))
            throw new IllegalArgumentException("zoom " + steps + "/" + spread);
    }

    boolean zoomed() { return steps > STEPS; }
    double scale() { return steps / (double) STEPS; }

    /** k·{@link #STEPS} for a GUI {@code screen} units high, at least {@link #STEPS} (no zoom). */
    static int steps(int screen) { return Math.max(STEPS, screen * STEPS / REFERENCE); }

    /** How far the zoomed body's lines reach out on each side of the 462-wide body; 0: no zoom at this height. */
    static int spread(int screen) {
        int steps = steps(screen);
        if (steps <= STEPS) return 0;
        int widest = Math.min(BODY_LIMIT, screen * 4 / 3 - 20);
        int most = Math.floorDiv(widest - HitSurface.BODY_WIDTH, 2);
        if (most <= 0) return 0;
        return Math.min(most, (Calibration.WIDTH / 2 * (steps - STEPS) + STEPS - 1) / STEPS + SLACK);
    }

    /** Width of the Dialog body for this zoom. */
    int bodyWidth() { return HitSurface.BODY_WIDTH + 2 * spread; }
    /** Width of each body line (the body's text width). */
    int advance() { return HitSurface.ADVANCE + 2 * spread; }

    /** The mapping the displays are drawn with: the canvas scaled by k about the camera axis. */
    Calibration.Mapping drawn(Calibration.Mapping mapping) {
        if (!zoomed()) return mapping;
        return new Calibration.Mapping(mapping.sx() / scale(), mapping.sy() / scale(), mapping.ox(), mapping.oy());
    }

    /**
     * The zoom for {@code page}: the largest step up to the frame's whose zoomed surface fits between the body's line
     * ends and its rows above the close footer; {@link #NONE} when the frame is not zoomed or nothing above 1 fits.
     */
    static MenuZoom of(Calibration.Frame frame, Calibration.Mapping mapping, Layouts.Page page) {
        if (frame.screen() == 0 || frame.pad() != Calibration.PAD) return NONE;
        int spread = spread(frame.screen());
        if (spread == 0) return NONE;
        for (int steps = steps(frame.screen()); steps > STEPS; steps--) {
            var zoom = new MenuZoom(steps, spread, mapping.ox(), mapping.oy());
            if (zoom.fits(frame, page)) return zoom;
        }
        return NONE;
    }

    private double x(double canvas) { return ox + scale() * (canvas - ox); }
    private double y(double canvas) { return oy + scale() * (canvas - oy); }
    private int left(Layouts.Page page) { return (int) Math.floor(x(page.surfaceOriginX()) + 1e-9); }
    private int right(Layouts.Page page) { return (int) Math.ceil(x(page.surfaceOriginX() + page.surfaceWidth()) - 1e-9); }
    private int topRow(Layouts.Page page) { return Math.floorDiv((int) Math.floor(y(page.surfaceOriginY()) + 1e-9), 9); }
    private int bottomRow(Layouts.Page page) {
        return -Math.floorDiv(-(int) Math.ceil(y(page.surfaceOriginY() + page.surfaceHeight()) - 1e-9), 9);
    }
    /** Rows of the frame (calibration-box rows, negative above it) a zoomed page may use: above the close footer. */
    private static int lastRow(Calibration.Frame frame) { return HitSurface.frameRows(true) + frame.trail(); }

    boolean fits(Calibration.Frame frame, Layouts.Page page) {
        return left(page) >= -spread && right(page) <= Calibration.WIDTH + spread
            && topRow(page) >= -frame.extra() && bottomRow(page) <= lastRow(frame);
    }

    /**
     * Click areas of a zoomed page in body coordinates: X from the start of the zoomed body's lines (−spread), Y from
     * the calibration box; {@code originY}/{@code rows} are the surface's rows, {@code footerRows} the first of them
     * a close footer covers.
     */
    record Surface(HitGeometry.Surface hit, int originX, int originY, int rows, int footerRows) {}

    /**
     * {@code canvas}'s areas scaled by k: each body unit takes the control owning the canvas point under its centre,
     * so neighbouring areas stay neighbours. The "×" goes on the first zoomed row inside the canvas top.
     */
    Surface zoom(HitGeometry.Surface canvas, Layouts.Page page, Calibration.Frame frame) {
        if (!zoomed()) throw new IllegalStateException("not zoomed");
        int cx0 = page.surfaceOriginX(), cy0 = page.surfaceOriginY();
        int cw = page.surfaceWidth(), ch = page.surfaceHeight();
        int[][] owner = new int[ch][cw];
        for (int[] row : owner) java.util.Arrays.fill(row, -1);
        for (var region : canvas.regions()) {
            var box = region.box();
            for (int y = Math.max(0, box.y() - cy0); y < Math.min(ch, box.y() - cy0 + box.height()); y++)
                java.util.Arrays.fill(owner[y], Math.max(0, box.x() - cx0), Math.min(cw, box.x() - cx0 + box.width()),
                    region.control());
        }
        int originX = -spread, originY = 9 * topRow(page), rows = bottomRow(page) - topRow(page);
        int width = right(page) - originX, height = 9 * rows;
        int[] columns = new int[width], lines = new int[height];
        double k = scale();
        for (int x = 0; x < width; x++) columns[x] = (int) Math.floor(ox + (originX + x + .5 - ox) / k) - cx0;
        for (int y = 0; y < height; y++) lines[y] = (int) Math.floor(oy + (originY + y + .5 - oy) / k) - cy0;
        int[][] pixels = new int[height][width];
        for (int y = 0; y < height; y++) {
            int line = lines[y];
            java.util.Arrays.fill(pixels[y], -1);
            if (line < 0 || line >= ch) continue;
            for (int x = 0; x < width; x++) {
                int column = columns[x];
                if (column >= 0 && column < cw) pixels[y][x] = owner[line][column];
            }
        }
        List<Layouts.Region> regions = Layouts.stripes(pixels, originX, originY);
        double canvasTop = y(cy0 + 9 * page.chrome().row());
        int chromeRow = Math.clamp((long) Math.ceil((canvasTop - originY) / 9 - 1e-9), 0, rows - 1);
        var hit = new HitGeometry.Surface(regions, HitSurface.compile(regions, originX, originY, rows),
            HitSurface.chrome(regions, originX, originY, width, rows, chromeRow));
        return new Surface(hit, originX, originY, rows, lastRow(frame) - originY / 9);
    }
}

package dev.lumamenu;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Two diagonal or four corner targets determine one scale and the axis offset; units are GUI pixels.
 *
 * <p>The upper targets are measured on a short probe body that every screen at least 236 high keeps at the Dialog's
 * preferred Y (header 33 + 30), so its rows sit at a known GUI height; on a taller GUI the player picks a range whose
 * first corner lands on it ({@link Attempt#RANGES}). The lower targets on a bottom-pinned body then give the GUI height.
 * Each player gets a body that fills the screen down to the bottom margin without scrolling
 * ({@link Frame}).
 */
final class Calibration {
    static final int WIDTH = 452, HEIGHT = 180;
    /**
     * Cell sizes per click on one corner, the last being the final precision. After the initial grid, the chosen
     * cell widens to at most {@link #REFINE_CELLS} cells across (see {@link Attempt#widen}). Clicks are whole units,
     * so 1 is as fine as it gets: a fourth click adds no precision.
     */
    static final Map<Integer, int[]> STEPS = Map.of(2, new int[]{27, 3}, 3, new int[]{32, 8, 1}, 4, new int[]{32, 8, 2, 1});
    static final int DEFAULT_CLICKS = 2;
    /** Cells across a refinement grid; 10x10 stays inside the Dialog body budget. */
    static final int REFINE_CELLS = 10;
    static final int PROBE_ROWS = 16, PROBE_HEIGHT = PROBE_ROWS * 9;
    /**
     * Padding of the Dialog plain-message widget around its text on 1.21.11 and later; earlier clients draw none
     * ({@link ClientVersions#pad}). The widget is 9·rows + 2·pad high and sits at Y max(33, min(63, H − bottom − that))
     * with bottom 15 (empty list grid) or 33 (notice footer); it scrolls by whatever exceeds H − bottom − 33.
     */
    static final int PAD = 4;
    /** GUI Y of probe row 0: body at 63, widget padding 4, hit glyphs 6 below the text top. */
    static final int PROBE_TOP = probeTop(PAD);
    /** GUI Y of probe row 0 for a widget padding of {@code pad}. */
    static int probeTop(int pad) { return 63 + pad + 6; }
    /** The first (top-left) corner; the others are placed from the scale it shows (see Attempt). */
    static final List<Point> TARGETS = List.of(new Point(-.45, -.23), new Point(.45, -.23));
    /** Corners go at most this far out (tan units) and stay {@link #SIDE_ROOM} units from the body centre. */
    static final double MAX_SIDE = .9, SIDE_ROOM = 210, MAX_DOWN = .35, MIN_TARGET_Y = .05;

    /**
     * Rows of one player's Dialog body: {@code extra} above the 20-row calibration box (reachable by {@code reach-up}
     * pages) and {@code trail} below it. The whole body ends at the screen's bottom margin and never scrolls.
     * {@code screen} 0 is a v3 calibration: the old fixed 20-row body.
     */
    record Frame(int screen, int extra, int trail, int pad) {
        static final Frame LEGACY = new Frame(0, 0, 0);
        /** Kept free between the body and the header so a GUI height misjudged by a pixel or two still fits. */
        static final int MARGIN = 2;
        Frame {
            if (screen != 0 && (screen < 200 || screen > 4000) || extra < 0 || trail < 0 || extra + trail > 400
                || pad != PAD && (pad != 0 || screen == 0))
                throw new IllegalArgumentException(Messages.tr("calibration.013"));
        }
        /** A frame measured on a client that pads the Dialog body (1.21.11 and later, and every v3/v4 entry). */
        Frame(int screen, int extra, int trail) { this(screen, extra, trail, PAD); }
        /**
         * The body is 9r+2·pad+10 high (rows, widget padding, empty button grid) and must fit in screen−38 (header
         * 33, bottom 5). It is that tall, so the native layout pins it to the bottom; the 20-row box then starts at
         * GUI y screen−189−pad−9·trail. Trailing rows keep the box near the screen centre as on a 252-high screen.
         */
        static Frame of(int screen) { return of(screen, MARGIN); }
        static Frame of(int screen, int margin) { return of(screen, margin, PAD); }
        static Frame of(int screen, int margin, int pad) {
            int rows = Math.max(HitSurface.ROWS, Math.floorDiv(screen - 48 - 2 * pad - margin, 9));
            int trail = Math.clamp(Math.round((screen / 2.0 - 126) / 9), 0, rows - HitSurface.ROWS);
            return new Frame(screen, rows - HitSurface.ROWS - trail, trail, pad);
        }
        int rows() { return extra + HitSurface.ROWS + trail; }
        /** GUI Y of calibration-box row 0. */
        int top() { return screen - 189 - pad - 9 * trail; }
        /** Whether this frame is the default one for its screen height (else a coarse large-GUI calibration). */
        boolean standard() { return equals(of(screen, MARGIN, pad)); }
    }
    /** The calibration mapping in the player's frame. */
    record Result(Mapping mapping, Frame frame) {}

    record Point(double x, double y) {
        double distance(Point other) { return Math.hypot(x - other.x, y - other.y); }
    }

    record Box(int x, int y, int width, int height) {
        Box {
            if (x < -1024 || y < -1024 || width < 1 || height < 1
                || x + width > 2048 || y + height > 2048)
                throw new IllegalArgumentException(Messages.tr("calibration.012"));
        }
        Point center() { return new Point(x + width / 2.0, y + height / 2.0); }
        boolean contains(int px, int py) {
            return px >= x && py >= y && px < x + width && py < y + height;
        }
    }

    record Mapping(double sx, double sy, double ox, double oy) {
        Mapping {
            if (!Double.isFinite(sx) || !Double.isFinite(sy) || !Double.isFinite(ox)
                || !Double.isFinite(oy) || sx < 10 || sy < 10 || sx > 2000 || sy > 2000
                || ox < 0 || ox > WIDTH || oy < 0 || oy > HEIGHT)
                throw new IllegalArgumentException(Messages.tr("calibration.011"));
        }
        Point project(Point point) { return new Point(ox + sx * point.x, oy + sy * point.y); }
        Point cameraPlane(Point point) { return new Point((point.x - ox) / sx, (point.y - oy) / sy); }
        String key() {
            return Double.toHexString(sx) + "/" + Double.toHexString(sy) + "/"
                + Double.toHexString(ox) + "/" + Double.toHexString(oy);
        }
    }

    static Mapping fit(List<Point> samples) { return fit(samples, TARGETS); }
    /**
     * One scale for both axes: the camera projects GUI pixels squarely (px per tan unit is f·H/2 on both axes), so the
     * wide X span also steadies Y. Least squares over both targets; a pair whose axes disagree is a missed click.
     */
    static Mapping fit(List<Point> samples, List<Point> targets) {
        Fit fit = fitProbe(samples, targets);
        return new Mapping(fit.scale, fit.scale, fit.ox, fit.oy);
    }

    private record Fit(double scale, double ox, double oy) {}

    private static Fit fitProbe(List<Point> samples, List<Point> targets) {
        if (samples.size() != 2 || targets.size() != 2) throw new IllegalArgumentException(Messages.tr("calibration.010"));
        Point first = samples.getFirst(), last = samples.getLast();
        double tx = targets.getLast().x - targets.getFirst().x, ty = targets.getLast().y - targets.getFirst().y;
        double dx = last.x - first.x, dy = last.y - first.y;
        // Level targets (same Y) must land level too, within a few units.
        boolean level = Math.abs(ty) < .05;
        if (dx <= 0 || (level ? Math.abs(dy - dx / tx * ty) > 3 + .02 * dx
                : dy * ty <= 0 || Math.abs(dx / tx / (dy / ty) - 1) > .15))
            throw new Rejected();
        double scale = (dx * tx + dy * ty) / (tx * tx + ty * ty);
        double ox = (first.x + last.x - scale * (targets.getFirst().x + targets.getLast().x)) / 2;
        double oy = (first.y + last.y - scale * (targets.getFirst().y + targets.getLast().y)) / 2;
        return new Fit(scale, ox, oy);
    }

    /**
     * Two diagonal corners or four fine-mode corners, nothing at the centre (the crosshair hides a target there). The top
     * two are measured on the probe, whose fixed Y gives a rough screen height; the bottom two on a tall body built for
     * that guess and pinned to the bottom, so where they land gives the exact height. All four X fit one scale (GUI
     * pixels are square), the bottom pair fixes the frame offset directly.
     */
    /** Clicks that disagree with each other: a slip the player can redo, unlike a screen that cannot be measured. */
    static final class Rejected extends IllegalArgumentException {
        Rejected() { super(Messages.tr("calibration.003")); }
    }

    static final class Attempt {
        /** Tall-body rows for a guess g: fits without scrolling and stays bottom-pinned for heights g−8..g+13. */
        static int heightRows(int guess) { return heightRows(guess, PAD); }
        static int heightRows(int guess, int pad) { return Math.max(PROBE_ROWS, Math.floorDiv(guess - 56 - 2 * pad, 9)); }
        private static final int HEIGHT_TRIES = 4;
        /**
         * First (top-left) corner of each range. A taller GUI puts the axis further down and spreads the corners wider,
         * so its corner sits higher and nearer the axis to land on the same probe. Every range uses the 16-row probe,
         * which keeps its fixed Y on every screen: a range that does not suit the screen only leaves the cross off the
         * grid, it cannot skew the measured height.
         */
        static final List<Point> RANGES = List.of(TARGETS.getFirst(), new Point(-.084, -.281), new Point(-.135, -.45),
            new Point(-.185, -.616), new Point(-.296, -.986), new Point(-.405, -1.35));

        private final int[] steps;
        private final double previousRatio;
        private int quickRange;
        boolean quick() { return previousRatio > 0; }
        boolean diagonal() { return steps.length == 2; }
        static Attempt quick(CalibrationPresets.Preset preset) {
            int screen = preset.frame().screen();
            if (screen == 0) throw new Rejected();
            return new Attempt(2, preset.frame().pad(), preset.mapping().sx() / screen);
        }
        /** Dialog body padding of the client being measured (see {@link #PAD}). */
        private final int pad;
        private final List<Point> samples = new ArrayList<>();
        private final List<Point> targets = new ArrayList<>(List.of(TARGETS.getFirst()));
        private int range;
        private int round, tries, tallRows, guess, lowest = 0, highest = Integer.MAX_VALUE;
        private Box area = new Box(0, 0, WIDTH, PROBE_HEIGHT), bounds = area;
        private Fit candidate;
        private Result settled;
        private boolean complete;
        /** Every cell chosen so far and where the current corner began, so a click can be taken back by replay. */
        private final List<Box> chosen = new ArrayList<>();
        private int cornerStart;

        Attempt() { this(DEFAULT_CLICKS); }
        /** {@code clicks} per corner: 2, 3 or 4 (see {@link #STEPS}). */
        Attempt(int clicks) { this(clicks, PAD); }
        /** {@code pad}: the client's Dialog body padding, 4 or 0 ({@link ClientVersions#pad}). */
        Attempt(int clicks, int pad) { this(clicks, pad, 0); }
        private Attempt(int clicks, int pad, double previousRatio) {
            this.previousRatio = previousRatio;
            if (quick()) targets.set(0, quickTarget());
            steps = STEPS.get(clicks);
            if (steps == null) throw new IllegalArgumentException(Messages.tr("calibration.009"));
            if (pad != PAD && pad != 0) throw new IllegalArgumentException(Messages.tr("calibration.013"));
            this.pad = pad;
        }
        int pad() { return pad; }
        int clicks() { return steps.length; }
        private boolean bottom() { return candidate != null; }
        int targetIndex() { return samples.size(); }
        int step() { return diagonal() && bottom() ? (round == 0 ? 8 : 1) : steps[round]; }
        float markerScale() { return quick() ? (float) Math.min(.004, .9 / (previousRatio * (bottom() ? guess : 130 / fraction()))) : .004f / (1 << Math.min(round, 2)); }
        Point target() { return targets.get(targetIndex()); }
        /** Dialog body rows of the current step. */
        int rows() { return bottom() ? tallRows : PROBE_ROWS; }
        boolean complete() { return complete; }
        boolean canChangeRange() { return !complete && samples.isEmpty() && round == 0; }
        String rangeLabel() { return quick() ? (quickRange + 1) + "/4" : range == 0 ? Messages.tr("calibration.008") : (range + 1) + "/" + RANGES.size(); }
        void changeRange() {
            if (!canChangeRange()) throw new IllegalStateException(Messages.tr("calibration.007"));
            if (quick()) {
                quickRange = (quickRange + 1) % 4;
                targets.set(0, quickTarget());
                return;
            }
            range = (range + 1) % RANGES.size();
            targets.set(0, RANGES.get(range));
        }
        boolean canUndo() { return !complete && !chosen.isEmpty(); }
        /** The same attempt one click earlier. */
        Attempt undo() {
            if (!canUndo()) throw new IllegalStateException(Messages.tr("calibration.005"));
            return replay(chosen.size() - 1);
        }
        /** The same attempt back at the first click of the corner being measured (after a rejected click). */
        Attempt restartCorner() { return replay(Math.min(cornerStart, chosen.size())); }
        /** The same attempt from scratch, keeping the chosen range. */
        Attempt restart() { return replay(0); }
        /** A fresh attempt fed the first {@code keep} cells again: choosing is deterministic, so it lands where this one was. */
        private Attempt replay(int keep) {
            Attempt next = new Attempt(steps.length, pad, previousRatio);
            for (int i = 0; i < quickRange; i++) next.changeRange();
            for (int i = 0; i < range; i++) next.changeRange();
            for (Box cell : chosen.subList(0, keep)) next.choose(cell);
            return next;
        }
        /** The corner whose cross is shown is on the left half of the screen. */
        boolean leftTarget() { return target().x < 0; }
        /** The standard probe mapping from the top two corners. */
        Mapping result() {
            if (!complete) throw new IllegalStateException(Messages.tr("calibration.006"));
            return new Mapping(candidate.scale, candidate.scale, candidate.ox, candidate.oy);
        }
        Result settled() {
            if (!complete) throw new IllegalStateException(Messages.tr("calibration.006"));
            return settled;
        }
        String label() {
            if (quick()) return Messages.tr("calibration.quick.step", targetIndex() + 1);
            if (diagonal()) return Messages.tr("calibration.corner." + (bottom() ? 3 : 0)) + " · " + (2 * targetIndex() + round + 1) + "/4";
            return Messages.tr("calibration.corner." + targetIndex()) + " · " + (targetIndex() + 1) + "/4 · " + (round + 1) + "/" + steps.length;
        }
        List<Box> cells() {
            if (complete) return List.of();
            if (quick()) return quickCells();
            List<Box> cells = new ArrayList<>();
            for (int y = area.y; y < area.y + area.height; y += step())
                for (int x = area.x; x < area.x + area.width; x += step())
                    cells.add(new Box(x, y, Math.min(step(), area.x + area.width - x),
                        Math.min(step(), area.y + area.height - y)));
            return List.copyOf(cells);
        }
        void choose(Box cell) {
            if (complete || !cells().contains(cell)) throw new IllegalStateException(Messages.tr("calibration.005"));
            if (round == 0) cornerStart = chosen.size();
            chosen.add(cell);
            if (!quick() && round < steps.length - 1) {
                if (round == 0) bounds = area;
                area = widen(cell, diagonal() && bottom() ? 1 : steps[round + 1]);
                round++;
                return;
            }
            samples.add(cell.center());
            round = 0;
            if (diagonal()) {
                if (samples.size() == 1) startDiagonal();
                else finishDiagonal();
                return;
            }
            switch (samples.size()) {
                case 1 -> {
                    // The camera axis is within a few units of the body centre 226, so the first X gives the scale.
                    double scale = (WIDTH / 2.0 - samples.getFirst().x) / -targets.getFirst().x;
                    if (scale <= 0) throw new Rejected();
                    targets.add(new Point(Math.min(MAX_SIDE, SIDE_ROOM / scale), targets.getFirst().y));
                    area = new Box(0, 0, WIDTH, PROBE_HEIGHT);
                }
                case 2 -> {
                    candidate = fitProbe(samples, targets);
                    measure((int) Math.round(2 * (probeTop(pad) + candidate.oy)));
                }
                case 3 -> area = around(targets.get(3));
                default -> measured();
            }
        }
        // At fixed FOV, scale / GUI height is constant. On the fixed probe the first target lands
        // at (.5 * width - .8 * fraction * height, fraction * height); only the Y band must be encoded.
        // The second is level with the camera on a bottom-pinned body: its Y independently gives height.
        private double fraction() { return .35 / (1 << quickRange); }
        private Point quickTarget() {
            return new Point(-.8 * fraction() / previousRatio, (fraction() - .5) / previousRatio);
        }
        private List<Box> quickCells() {
            List<Box> cells = new ArrayList<>();
            if (!bottom()) {
                for (int y = 0; y < PROBE_HEIGHT; y += 2) {
                    int x = (int) Math.round(226.5 - .8 * (probeTop(pad) + y + 1));
                    cells.add(new Box(x - 12, y, 24, 2));
                }
            } else {
                int cx = (int) Math.round(candidate.ox + candidate.scale * target().x);
                int cy = (int) Math.round(9 * tallRows + 9 + pad - guess * .5);
                for (int y = cy - 5; y < cy + 5; y++)
                    for (int x = cx - 15; x < cx + 15; x += 3) cells.add(new Box(x, y, 3, 1));
            }
            return List.copyOf(cells);
        }
        private void startDiagonal() {
            Point first = samples.getFirst(), left = targets.getFirst();
            double top = probeTop(pad) + first.y;
            double scale = quick() ? previousRatio * top / fraction() : (226.5 - first.x) / -left.x;
            if (scale < 10 || scale > 2050) throw new Rejected();
            guess = (int) Math.round(quick() ? top / fraction() : 2 * (top - left.y * scale));
            if (guess < 200 || guess > 4000) throw new Rejected();
            candidate = new Fit(scale, 226.5, guess * .5 - probeTop(pad));
            diagonalBody();
        }
        private void diagonalBody() {
            tallRows = heightRows(guess, pad);
            double side = Math.min(MAX_SIDE, (quick() ? 165 : SIDE_ROOM) / candidate.scale);
            double down = quick() ? 0 : Math.min(.22, (guess * .5 - 42) / candidate.scale);
            if (targets.size() > 1) targets.removeLast();
            targets.add(new Point(side, down));
            area = around(targets.getLast());
        }
        private void finishDiagonal() {
            Point first = samples.getFirst(), last = samples.getLast();
            Point a = targets.getFirst(), b = targets.getLast();
            double scale = quick() ? (last.x - 226.5) / b.x : (last.x - first.x) / (b.x - a.x);
            double ox = quick() ? 226.5 : first.x - scale * a.x;
            if (Math.abs(ox - 226.5) > 4 || Math.abs(scale / candidate.scale - 1) > .15 || scale < 10 || scale > 2000)
                throw new Rejected();
            double top = probeTop(pad) + first.y - scale * a.y;
            double low = last.y - scale * b.y;
            int bottom = 9 * tallRows + 9 + pad;
            int screen = (int) Math.round(quick() ? 2 * (bottom - low) : bottom + top - low);
            if (screen < 200 || screen > 4000) throw new Rejected();
            if (quick()) {
                if (Math.abs(guess - screen) > 10 || Math.abs(scale / (previousRatio * screen) - 1) > .04
                        || Math.abs(top - screen * .5) > 5) throw new Rejected();
                scale = previousRatio * screen;
            } else {
                int bodyY = screen - 15 - 2 * pad - 9 * tallRows;
                if (bodyY <= 35 || bodyY >= 60) {
                    if (++tries >= HEIGHT_TRIES) throw new Rejected();
                    guess = screen + (bodyY >= 60 ? 10 : -10);
                    candidate = new Fit(scale, ox, top - probeTop(pad));
                    samples.removeLast();
                    diagonalBody();
                    return;
                }
            }
            candidate = new Fit(scale, ox, top - probeTop(pad));
            Frame frame = Frame.of(screen, quick() ? Frame.MARGIN : 5, pad);
            settled = new Result(new Mapping(scale, scale, ox, low + 180 - 9 * tallRows + 9 * frame.trail()), frame);
            complete = true;
        }
        /**
         * The next grid: the chosen cell plus a margin of finer cells on every side, kept inside this corner's first
         * grid. A click that slipped into the neighbouring cell still leaves the cross on the next grid.
         */
        private Box widen(Box cell, int next) {
            int margin = Math.max(0, (REFINE_CELLS * next - Math.max(cell.width, cell.height)) / 2);
            int left = Math.max(bounds.x, cell.x - margin), top = Math.max(bounds.y, cell.y - margin);
            int right = Math.min(bounds.x + bounds.width, cell.x + cell.width + margin);
            int bottom = Math.min(bounds.y + bounds.height, cell.y + cell.height + margin);
            return new Box(left, top, right - left, bottom - top);
        }
        /** Bottom corners on a tall body built for {@code guess}; their cells start around where they should land. */
        private void measure(int guess) {
            this.guess = guess;
            tallRows = heightRows(guess, pad);
            double scale = candidate.scale;
            double side = Math.min(MAX_SIDE, SIDE_ROOM / scale), down = Math.min(MAX_DOWN, (guess / 2.0 - 24) / scale);
            if (down < MIN_TARGET_Y) throw new IllegalArgumentException(Messages.tr("calibration.004"));
            while (targets.size() > 2) targets.removeLast();
            targets.add(new Point(-side, down));
            targets.add(new Point(side, down));
            area = around(targets.get(2));
        }
        /** Cells around a bottom target's predicted place on the tall body (the guess may be off by tens of units). */
        private Box around(Point target) {
            double x = candidate.ox + candidate.scale * target.x;
            double y = probeTop(pad) + candidate.oy + candidate.scale * target.y - (guess - 9 - pad - 9 * tallRows);
            int radius = diagonal() ? 40 : 48;
            int left = Math.clamp((long) Math.floor(x) - radius, 0, WIDTH - 1);
            int right = Math.clamp((long) Math.floor(x) + radius, left + 1, WIDTH);
            int top = Math.clamp((long) Math.floor(y) - 40, 0, 9 * tallRows - 1);
            int bottom = Math.clamp((long) Math.floor(y) + 40, top + 1, 9 * tallRows);
            return new Box(left, top, right - left, bottom - top);
        }
        /**
         * The axis sits at GUI probeTop+oy (top corners) and oy' below tall row 0 (bottom corners), so that body starts
         * at Y = probeTop+oy−(pad+6)−oy', i.e. height = Y+15+2·pad+9·rows. A body pinned to the header (Y 33, it overflowed) or
         * left at its preferred Y 63 (it was short) does not show the height: measure the bottom corners again.
         */
        private void measured() {
            double mx = 0, mtx = 0;
            for (int i = 0; i < 4; i++) { mx += samples.get(i).x / 4; mtx += targets.get(i).x / 4; }
            double num = 0, den = 0;
            for (int i = 0; i < 4; i++) {
                num += (samples.get(i).x - mx) * (targets.get(i).x - mtx);
                den += (targets.get(i).x - mtx) * (targets.get(i).x - mtx);
            }
            double scale = num / den, ox = mx - scale * mtx;
            if (Math.abs(scale / candidate.scale - 1) > .15) throw new Rejected();
            double top = 0, low = 0;
            for (int i = 0; i < 2; i++) top += (samples.get(i).y - scale * targets.get(i).y) / 2;
            for (int i = 2; i < 4; i++) low += (samples.get(i).y - scale * targets.get(i).y) / 2;
            int bodyY = (int) Math.round(probeTop(pad) + top - (pad + 6) - low);
            int screen = bodyY + 15 + 2 * pad + 9 * tallRows;
            // Coarser final cells blur bodyY by about a cell, so a pinned body must not pass for a free one.
            int slack = steps[steps.length - 1] - 1;
            boolean overflow = bodyY <= 33 + slack, shortBody = bodyY >= 62 - slack;
            if (overflow || shortBody) {
                // Overflowing means the screen is lower than this body needs; a short body, that it is higher.
                if (overflow) highest = Math.min(highest, screen - 1 + slack);
                else lowest = Math.max(lowest, screen + 1 - slack);
                if (++tries >= HEIGHT_TRIES || lowest > highest)
                    throw new IllegalArgumentException(Messages.tr("calibration.002"));
                while (samples.size() > 2) samples.removeLast();
                // A guess covers heights guess−8..guess+13.
                measure(shortBody || highest - lowest <= 21 ? lowest + 8 : highest - 13);
                return;
            }
            Frame frame = Frame.of(screen, range != 0 && slack > 0 ? 5 : Frame.MARGIN, pad);
            // Both bodies are pinned to the same bottom: tall row r is frame row r − tallRows + 20 + trail.
            settled = new Result(new Mapping(scale, scale, ox, low + 180 - 9 * tallRows + 9 * frame.trail()), frame);
            complete = true;
        }
    }

    /** Per-player mappings; re-read when the file changes, so servers sharing the data folder see each other's. */
    static final class Store {
        private final SharedProperties file;
        private Map<UUID, Mapping> values = Map.of();
        private Map<UUID, Frame> frames = Map.of();
        private final CalibrationPresets presets;
        /** {@code file} null keeps everything in memory; presets live next to it in calibration-presets.properties. */
        Store(Path file) throws IOException {
            this.file = new SharedProperties(file,
                "LumaMenu calibration v3 (fixed 452x180 body) / v4 (screen extra trail), camera rig", "calibration-");
            this.presets = new CalibrationPresets(file == null ? null : file.resolveSibling("calibration-presets.properties"));
            sync();
        }
        CalibrationPresets presets() { return presets; }
        /** Re-reads a changed file; a file another server left unreadable keeps the values already loaded. */
        private void sync() throws IOException {
            if (file.refresh()) parse();
        }
        private void parse() throws IOException {
            Map<UUID, Mapping> nextValues = new HashMap<>();
            Map<UUID, Frame> nextFrames = new HashMap<>();
            Properties properties = file.properties();
            try {
                for (String id : properties.stringPropertyNames()) {
                    Entry entry = decode(properties.getProperty(id));
                    if (entry == null) continue;
                    UUID player = UUID.fromString(id);
                    nextValues.put(player, entry.mapping());
                    nextFrames.put(player, entry.frame());
                }
            } catch (IllegalArgumentException error) { throw new IOException(Messages.tr("calibration.001"), error); }
            values = nextValues;
            frames = nextFrames;
        }
        private void quietSync() {
            try { sync(); } catch (IOException ignored) { /* keep the last good values */ }
        }
        Mapping get(UUID player) { quietSync(); return values.get(player); }
        Frame frame(UUID player) { quietSync(); return frames.getOrDefault(player, Frame.LEGACY); }
        Collection<Mapping> all() { quietSync(); return List.copyOf(values.values()); }
        void save(UUID player, Mapping mapping) throws IOException { save(player, mapping, Frame.LEGACY); }
        void save(UUID player, Mapping mapping, Frame frame) throws IOException {
            file.put(player.toString(), encode(mapping, frame));
            try { parse(); }
            catch (IOException otherServerEntry) {
                Map<UUID, Mapping> nextValues = new HashMap<>(values);
                Map<UUID, Frame> nextFrames = new HashMap<>(frames);
                nextValues.put(player, mapping);
                nextFrames.put(player, frame);
                values = nextValues;
                frames = nextFrames;
            }
        }
        /** The player has no calibration any more (their last preset was deleted). */
        void remove(UUID player) throws IOException {
            Map<String, String> change = new HashMap<>();
            change.put(player.toString(), null);
            file.putAll(change);
            try { parse(); }
            catch (IOException otherServerEntry) {
                Map<UUID, Mapping> nextValues = new HashMap<>(values);
                Map<UUID, Frame> nextFrames = new HashMap<>(frames);
                nextValues.remove(player);
                nextFrames.remove(player);
                values = nextValues;
                frames = nextFrames;
            }
        }
    }

    record Entry(Mapping mapping, Frame frame) {}
    /**
     * v3 {@code 3 sx sy ox oy} (fixed 20-row body), v4 {@code 4 sx sy ox oy H extra trail} (padded Dialog body) or
     * v5 {@code 5 sx sy ox oy H extra trail pad} (only written for an unpadded body, i.e. clients before 1.21.11).
     */
    static String encode(Mapping mapping, Frame frame) {
        Objects.requireNonNull(mapping);
        Objects.requireNonNull(frame);
        String base = mapping.sx + " " + mapping.sy + " " + mapping.ox + " " + mapping.oy;
        if (frame.screen() == 0) return "3 " + base;
        String rows = base + " " + frame.screen() + " " + frame.extra() + " " + frame.trail();
        return frame.pad() == PAD ? "4 " + rows : "5 " + rows + " " + frame.pad();
    }
    /** Null for v1/v2 entries, which must be calibrated again; malformed text throws IllegalArgumentException. */
    static Entry decode(String value) {
        String[] fields = value.split(" ");
        // v1: the old 205-high surface; v2: measured through the spectator view, whose flying FOV
        // modifier (1.1) the camera rig no longer applies. Both must be calibrated again.
        if (fields[0].equals("1") || fields[0].equals("2")) return null;
        // v3: fixed 20-row body; v4: probe-measured screen height and per-player rows; v5: v4 with the body padding.
        if (!(fields[0].equals("3") && fields.length == 5 || fields[0].equals("4") && fields.length == 8
              || fields[0].equals("5") && fields.length == 9))
            throw new IllegalArgumentException();
        return new Entry(new Mapping(Double.parseDouble(fields[1]), Double.parseDouble(fields[2]),
            Double.parseDouble(fields[3]), Double.parseDouble(fields[4])),
            fields.length == 5 ? Frame.LEGACY : new Frame(Integer.parseInt(fields[5]), Integer.parseInt(fields[6]),
                Integer.parseInt(fields[7]), fields.length == 9 ? Integer.parseInt(fields[8]) : PAD));
    }

    static void atomicReplace(Path temp, Path file) throws IOException {
        try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (AtomicMoveNotSupportedException error) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}

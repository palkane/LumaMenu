package dev.lumamenu;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * An item's GUI model as the faces text draws it: every visible quad projected into the 16-pixel slot (0..1, y down)
 * and put in painter's order, since text has no depth test. A face is one atlas sprite whose four corners
 * {@code text.vsh} moves to {@link Face#record}: per corner its slot position and the offset, in texture pixels, from
 * the sprite corner the glyph would sample to the texture coordinate wanted; then its colour (light times tint).
 */
final class IconFaces {
    /**
     * A face: the sprite drawn, its 20-value record (4 corners of x, y, u offset, v offset; then r, g, b, a) and the
     * texture it samples.
     */
    record Face(String sprite, double[] record, IconAssets.Texture texture) {}

    /**
     * A face as one TextDisplay draws it: the sprite (or the rectangle {@code crop} of it, x, y, width, height in
     * texture pixels; null for the whole of it), its square mapped onto the slot (0..1, y down) by the affine
     * {@code (s, t) -> (a·s + c·t + e, b·s + d·t + f)} with s right and t down, in colour {@code argb}.
     */
    record Flat(String sprite, int[] crop, int sheetWidth, int sheetHeight, double[] affine, int argb) {
        /** Path (below the namespace) of the atlas sprite cut out as {@code crop}. */
        String cropPath() {
            return "face_crop/" + sprite.replace(':', '/') + "/" + crop[0] + "_" + crop[1] + "_" + crop[2] + "_" + crop[3];
        }
        /** The atlas sprite this face shows: the texture's copy in the icon atlas, or its cut-out rectangle. */
        String shown() { return crop == null ? BlockIcons.sprite(sprite) : ResourceNamespace.id(cropPath()); }
    }

    /**
     * {@code face} as a {@link Flat}; null when no single sprite square maps onto it: a triangle or a cut that is not a
     * parallelogram, a mirrored or skewed texture region, or a partial region off whole texture pixels.
     */
    static Flat flat(Face face) {
        double[] r = face.record();
        int width = face.texture().width(), height = face.texture().height();
        double[][] p = new double[4][], t = new double[4][];
        double u0 = Double.MAX_VALUE, v0 = Double.MAX_VALUE, u1 = -Double.MAX_VALUE, v1 = -Double.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            p[i] = new double[]{r[i * 4], r[i * 4 + 1]};
            t[i] = new double[]{EDGES[i][0] * width + r[i * 4 + 2], EDGES[i][1] * height + r[i * 4 + 3]};
            u0 = Math.min(u0, t[i][0]); v0 = Math.min(v0, t[i][1]); u1 = Math.max(u1, t[i][0]); v1 = Math.max(v1, t[i][1]);
        }
        if (u1 - u0 < 1e-3 || v1 - v0 < 1e-3) return null;
        double[][] corner = new double[4][];
        for (int i = 0; i < 4; i++) {
            double s = (t[i][0] - u0) / (u1 - u0), q = (t[i][1] - v0) / (v1 - v0);
            if (Math.abs(s - Math.round(s)) > 1e-4 || Math.abs(q - Math.round(q)) > 1e-4) return null;
            int index = (int) Math.round(s) + 2 * (int) Math.round(q);
            if (corner[index] != null) return null;
            corner[index] = p[i];
        }
        double[] origin = corner[0], right = corner[1], down = corner[2], far = corner[3];
        double a = right[0] - origin[0], b = right[1] - origin[1], c = down[0] - origin[0], d = down[1] - origin[1];
        if (Math.abs(origin[0] + a + c - far[0]) > 2e-3 || Math.abs(origin[1] + b + d - far[1]) > 2e-3) return null;
        if (a * d - b * c < 1e-6) return null;
        int[] crop = null;
        if (u0 > 1e-3 || v0 > 1e-3 || Math.abs(u1 - width) > 1e-3 || Math.abs(v1 - height) > 1e-3) {
            double[] box = {u0, v0, u1 - u0, v1 - v0};
            crop = new int[4];
            for (int i = 0; i < 4; i++) {
                crop[i] = (int) Math.round(box[i]);
                if (Math.abs(box[i] - crop[i]) > 1e-3) return null;
            }
            if (crop[0] < 0 || crop[1] < 0 || crop[0] + crop[2] > width || crop[1] + crop[3] > height) return null;
        }
        int argb = 0;
        for (int c4 = 0; c4 < 4; c4++) argb |= (int) Math.round(r[16 + (c4 + 3) % 4] * 255) << (8 * (3 - c4));
        return new Flat(face.sprite(), crop, face.texture().sheetWidth(), face.texture().sheetHeight(),
            new double[]{a, b, c, d, origin[0], origin[1]}, argb);
    }

    private record Point(double x, double y, double z, double u, double v) {}
    private record Polygon(Point[] points, IconAssets.Texture texture, double[] color) {}

    private static final double EPS = 1e-6;
    /** Corners of a glyph quad as emitted: top-left, bottom-left, bottom-right, top-right (the sprite's u, v there). */
    private static final double[][] EDGES = {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
    private static final Vector3f[] ITEMS_3D, ITEMS_FLAT;
    static {
        Vector3f light0 = new Vector3f(.2f, 1, -.7f).normalize(), light1 = new Vector3f(-.2f, 1, .7f).normalize();
        Matrix4f flat = new Matrix4f().rotationY((float) (-Math.PI / 8)).rotateX((float) (Math.PI * 3 / 4));
        ITEMS_FLAT = new Vector3f[]{flat.transformDirection(light0, new Vector3f()), flat.transformDirection(light1, new Vector3f())};
        Matrix4f item3D = new Matrix4f().scaling(1, -1, 1).rotateYXZ(1.0821041f, 3.2375858f, 0)
            .rotateYXZ((float) (-Math.PI / 8), (float) (Math.PI * 3 / 4), 0);
        ITEMS_3D = new Vector3f[]{item3D.transformDirection(light0, new Vector3f()), item3D.transformDirection(light1, new Vector3f())};
    }

    private IconFaces() {}

    /** The item's faces in drawing order; texture IDs used as atlas sprite IDs. */
    static List<Face> faces(List<IconModels.Layer> layers) {
        List<Polygon> polygons = new ArrayList<>();
        Vector3f[] lights = layers.getFirst().blockLight() ? ITEMS_3D : ITEMS_FLAT;
        for (IconModels.Layer layer : layers) {
            Matrix3f normals = IconModels.normalMatrix(layer.pose());
            for (IconModels.Quad quad : layer.quads()) {
                Point[] points = new Point[4];
                for (int i = 0; i < 4; i++) {
                    Vector3f p = layer.pose().transformPosition(quad.corners()[i], new Vector3f());
                    points[i] = new Point(p.x, p.y, p.z, quad.u()[i], quad.v()[i]);
                }
                double facing = normal(points)[2];
                if (facing <= EPS) {
                    if (!quad.doubleSided() || facing >= -EPS) continue;
                    points = new Point[]{points[0], points[3], points[2], points[1]};
                }
                Vector3f normal = normals.transform(quad.normal(), new Vector3f()).normalize();
                normal.y = -normal.y;
                double light = Math.min(1, (Math.max(0, lights[0].dot(normal)) + Math.max(0, lights[1].dot(normal))) * .6 + .4);
                if (!Double.isFinite(light)) light = 1;
                int tint = quad.tintIndex() >= 0 && quad.tintIndex() < layer.tints().length ? layer.tints()[quad.tintIndex()] : -1;
                double[] color = {(tint >> 16 & 255) / 255.0 * light, (tint >> 8 & 255) / 255.0 * light,
                    (tint & 255) / 255.0 * light, (tint >>> 24) / 255.0};
                polygons.add(new Polygon(points, quad.texture(), color));
            }
        }
        List<Face> faces = new ArrayList<>();
        for (Polygon polygon : painterOrder(polygons)) {
            String sprite = polygon.texture().id();
            int width = polygon.texture().width(), height = polygon.texture().height();
            Point[] p = polygon.points();
            for (int first = 1; first + 1 < p.length; first += 2) {
                // Polygons split by the ordering become fans of quads; a triangle repeats its last corner.
                Point[] corners = {p[0], p[first], p[first + 1], p[Math.min(first + 2, p.length - 1)]};
                double[] record = new double[20];
                for (int i = 0; i < 4; i++) {
                    record[i * 4] = round(.5 + corners[i].x(), 1e-4);
                    record[i * 4 + 1] = round(.5 - corners[i].y(), 1e-4);
                    record[i * 4 + 2] = round((corners[i].u() - EDGES[i][0]) * width, 1e-3);
                    record[i * 4 + 3] = round((corners[i].v() - EDGES[i][1]) * height, 1e-3);
                }
                for (int c = 0; c < 4; c++) record[16 + c] = Math.round(Math.min(1, polygon.color()[c]) * 255) / 255.0;
                faces.add(new Face(sprite, record, polygon.texture()));
            }
        }
        return faces;
    }

    private static double round(double value, double step) { return Math.round(value / step) * step + 0.0; }

    /** Newell normal: +z toward the viewer for a front face (counter-clockwise with y up). */
    private static double[] normal(Point[] points) {
        double nx = 0, ny = 0, nz = 0;
        for (int i = 0; i < points.length; i++) {
            Point a = points[i], b = points[(i + 1) % points.length];
            nx += (a.y() - b.y()) * (a.z() + b.z());
            ny += (a.z() - b.z()) * (a.x() + b.x());
            nz += (a.x() - b.x()) * (a.y() + b.y());
        }
        double length = Math.sqrt(nx * nx + ny * ny + nz * nz);
        return length < 1e-12 ? new double[]{0, 0, 0} : new double[]{nx / length, ny / length, nz / length};
    }

    /** Back to front by a BSP tree: faces crossing a splitter's plane are cut in two instead of sorted by centre. */
    private static List<Polygon> painterOrder(List<Polygon> polygons) {
        if (polygons.isEmpty()) return List.of();
        Polygon splitter = polygons.getFirst();
        Point origin = splitter.points()[0];
        double[] n = normal(splitter.points());
        List<Polygon> back = new ArrayList<>(), front = new ArrayList<>(), coplanar = new ArrayList<>();
        for (Polygon polygon : polygons) {
            double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
            for (Point p : polygon.points()) {
                double d = distance(p, origin, n);
                low = Math.min(low, d);
                high = Math.max(high, d);
            }
            if (low >= -EPS && high <= EPS) coplanar.add(polygon);
            else if (low >= -EPS) front.add(polygon);
            else if (high <= EPS) back.add(polygon);
            else {
                Polygon ahead = clip(polygon, origin, n, true), behind = clip(polygon, origin, n, false);
                if (ahead != null) front.add(ahead);
                if (behind != null) back.add(behind);
            }
        }
        List<Polygon> ordered = new ArrayList<>(painterOrder(back));
        ordered.addAll(coplanar);
        ordered.addAll(painterOrder(front));
        return ordered;
    }

    private static double distance(Point p, Point origin, double[] n) {
        return (p.x() - origin.x()) * n[0] + (p.y() - origin.y()) * n[1] + (p.z() - origin.z()) * n[2];
    }

    /** The part of {@code polygon} in front of (or behind) the plane; null when nothing is left. */
    private static Polygon clip(Polygon polygon, Point origin, double[] n, boolean keepFront) {
        Point[] points = polygon.points();
        List<Point> kept = new ArrayList<>();
        double sign = keepFront ? 1 : -1;
        for (int i = 0; i < points.length; i++) {
            Point current = points[i], previous = points[(i + points.length - 1) % points.length];
            double d = distance(current, origin, n) * sign, before = distance(previous, origin, n) * sign;
            if ((d > EPS && before < -EPS) || (d < -EPS && before > EPS)) {
                double t = before / (before - d);
                kept.add(new Point(previous.x() + t * (current.x() - previous.x()), previous.y() + t * (current.y() - previous.y()),
                    previous.z() + t * (current.z() - previous.z()), previous.u() + t * (current.u() - previous.u()),
                    previous.v() + t * (current.v() - previous.v())));
            }
            if (d >= -EPS) kept.add(current);
        }
        return kept.size() < 3 ? null : new Polygon(kept.toArray(Point[]::new), polygon.texture(), polygon.color());
    }
}

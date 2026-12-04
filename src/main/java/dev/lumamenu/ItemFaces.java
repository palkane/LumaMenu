package dev.lumamenu;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;

import java.util.*;

/**
 * Unturned items and blocks drawn by TextDisplays: each face of the item's inventory icon ({@link BlockIcons.Icon#flat}) is one
 * TextDisplay showing the face's atlas sprite (an {@code object} text component, the texture the player has loaded)
 * mapped by an affine transform onto where the face appears in the 16-pixel slot, coloured with the inventory's face
 * light. TextDisplays take no directional world light and need no core shader, so shader packs leave them as they are.
 * Faces come in the icon's painter order, each in its own layer, so later faces cover earlier ones.
 */
final class ItemFaces {
    private ItemFaces() {}

    /** Glyph font of a face visual: its content is then {@code atlas sprite}, not a font character. */
    static final String SPRITE = "lumamenu-sprite";
    /**
     * An atlas sprite object in a TextDisplay: 8 pixels wide and tall, advancing 8, its top a pixel above the line
     * (26.3 {@code PlainTextRenderable}); centred in its one-glyph line ({@code 1 - 8/2} from the origin) under the first
     * line's top 9 up: x -3..5, y 2..10 text pixels.
     */
    static final CraftEngineImages.Glyph GLYPH = new CraftEngineImages.Glyph(SPRITE, "", -3, 2, 5, 10);

    /**
     * Items whose stack shines by default (an enchanted book, a nether star): a sprite has no glint, so they keep their
     * ItemDisplay. Set from the server's item components; replaceable by checks that run without a server.
     */
    static java.util.function.Predicate<String> glint = item -> false;

    static boolean sprite(Layouts.Visual v) { return v.glyph() != null && v.glyph().font().equals(SPRITE); }

    private static final Map<String, Component> components = new java.util.concurrent.ConcurrentHashMap<>();
    /** The text a face visual shows: its sprite in its colour. */
    static Component component(Layouts.Visual v, int color) {
        String[] parts = v.content().split(" ", 2);
        return components.computeIfAbsent(v.content() + " " + color, key -> {
            var json = new com.google.gson.JsonObject();
            json.addProperty("type", "object");
            json.addProperty("atlas", parts[0]);
            json.addProperty("sprite", parts[1]);
            json.addProperty("color", String.format("#%06x", color & 0xFFFFFF));
            return GsonComponentSerializer.gson().deserialize(json.toString());
        });
    }

    /** Item or block {@code v} drawn exactly like an inventory slot: unturned, unstretched, square, plain. */
    static boolean slotPose(Layouts.Visual v) {
        return (v.kind().equals("item") || v.kind().equals("block")) && v.inventoryPose() && v.transforms().isEmpty()
            && v.rx() == 0 && v.ry() == 0 && v.rz() == 0 && v.bx() == 1 && v.by() == 1 && v.bz() == 1
            && v.content().isEmpty() && v.colorSource().isEmpty() && !DisplayRenderer.dynamicItem(v)
            && v.width() == v.height();
    }

    /**
     * A plain vanilla item texture ({@code image: minecraft:item/<name>}: untinted, unturned, no transforms) seen as the
     * item of that name in the inventory pose, so it is drawn by the same TextDisplay faces; {@code v} otherwise.
     */
    static Layouts.Visual asItem(Layouts.Visual v) {
        String prefix = ImageCatalog.MODEL_PREFIX + "vanilla/item/";
        if (!v.kind().equals("image") || !v.itemModel().startsWith(prefix) || !v.source().isEmpty()
            || v.color() != 0xFFFFFF || !v.colorSource().isEmpty() || !v.transforms().isEmpty()
            || v.rx() != 0 || v.ry() != 0 || v.rz() != 0) return v;
        return new Layouts.Visual(v.id(), "item", v.x(), v.y(), v.z(), v.width(), v.height(), v.size(), 0xFFFFFF, "",
            "minecraft:" + v.itemModel().substring(prefix.length()), "", 0, 0, 0, 1, 1, 1, List.of(), v.text(), null,
            v.visibleIf(), true, "", "", v.dim());
    }

    /** The faces of {@code v} as TextDisplay visuals ({@code <id>/face-<n>}); null when it keeps its ItemDisplay. */
    static List<Layouts.Visual> faces(Layouts.Visual v) {
        v = asItem(v);
        if (!slotPose(v)) return null;
        if (glint.test(v.source())) return null;
        BlockIcons.Icon icon = BlockIcons.icon(v.itemModel().isEmpty() ? v.source() : v.itemModel());
        if (icon == null || icon.flat() == null || icon.flat().isEmpty()) return null;
        List<Layouts.Visual> faces = new ArrayList<>();
        double size = v.width(), left = v.x() - size / 2, top = v.y() - size / 2;
        for (IconFaces.Flat flat : icon.flat()) {
            double[] m = flat.affine();
            double cx = left + size * (m[0] / 2 + m[2] / 2 + m[4]), cy = top + size * (m[1] / 2 + m[3] / 2 + m[5]);
            // The face's linear map in camera axes (y up), flipped from the slot's y down: R(phi)·diag(s1, s2)·R(theta).
            double[] svd = svd(size * m[0], -size * m[2], -size * m[1], size * m[3]);
            if (svd == null) return null;
            Layouts.Visual face = new Layouts.Visual(v.id() + "/face-" + faces.size(), "glyph", cx, cy, v.z(), 1, 1,
                v.size(), flat.argb() & 0xFFFFFF, BlockIcons.ATLAS + " " + flat.shown(), "", "", 0, 0, svd[3],
                1, 1, 1, List.of(new Transforms.Step(cx, cy, 0, 0, svd[0], svd[1], svd[2], 1)), null, GLYPH,
                v.visibleIf(), false, "", "", v.dim());
            faces.add(face);
        }
        return faces;
    }

    /**
     * {@code [[m00, m01], [m10, m11]] = R(phi)·diag(s1, s2)·R(theta)} with angles in degrees: {@code {phi, s1, s2,
     * theta}}; null when the map mirrors or collapses.
     */
    static double[] svd(double m00, double m01, double m10, double m11) {
        double e = (m00 + m11) / 2, f = (m00 - m11) / 2, g = (m10 + m01) / 2, h = (m10 - m01) / 2;
        double q = Math.hypot(e, h), r = Math.hypot(f, g);
        double s1 = q + r, s2 = q - r;
        if (!(s2 > 1e-9)) return null;
        double a1 = Math.atan2(g, f), a2 = Math.atan2(h, e);
        double theta = (a2 - a1) / 2, phi = (a2 + a1) / 2;
        return new double[]{Math.toDegrees(phi), s1, s2, Math.toDegrees(theta)};
    }

    /**
     * {@code visuals} (in drawing order) with every unturned block that has faces replaced by them, in place, while the
     * page stays within {@code limit} displays; visuals a {@code motion} loop moves keep their ItemDisplay (a loop
     * would move each face on its own). {@code moves} that moved a replaced visual move its faces instead.
     */
    static List<Layouts.Visual> expand(List<Layouts.Visual> visuals, Animations.Motion motion, List<Layouts.Move> moves,
                                       int limit) {
        if (BlockIcons.current().icons().isEmpty()) return visuals;
        Set<String> targets = new HashSet<>();
        for (Animations.Track track : motion.loops().values()) targets.add(track.target());
        List<Layouts.Visual> result = new ArrayList<>(visuals.size());
        Map<String, List<String>> renamed = new HashMap<>();
        int count = visuals.size();
        for (Layouts.Visual v : visuals) {
            List<Layouts.Visual> faces = targets.stream().anyMatch(t -> v.id().equals(t) || v.id().startsWith(t + "/"))
                ? null : faces(v);
            if (faces == null || count + faces.size() - 1 > limit) { result.add(v); continue; }
            count += faces.size() - 1;
            result.addAll(faces);
            renamed.put(v.id(), faces.stream().map(Layouts.Visual::id).toList());
        }
        if (!renamed.isEmpty()) moves.replaceAll(move -> {
            Set<String> ids = new LinkedHashSet<>();
            for (String id : move.visuals()) ids.addAll(renamed.getOrDefault(id, List.of(id)));
            return new Layouts.Move(move.x(), move.y(), move.fx(), move.fy(), ids, move.controls());
        });
        return result;
    }
}

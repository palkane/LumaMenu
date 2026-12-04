package dev.lumamenu;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.awt.image.BufferedImage;
import java.util.*;

/**
 * 26.3 client item models as the GUI draws them, for block icons: item model definitions ({@code items/<id>.json}:
 * model, composite, condition, select, range_dispatch, special) evaluated for a plain stack in the GUI context, cuboid
 * models baked as {@code FaceBakery} does, generated item models as their front layers, and special renderers by
 * {@link IconSpecials}. Every layer keeps the GUI display transform of its model and its local transformation.
 */
final class IconModels {
    /**
     * A quad in block units (the model's 0..1 cube): corners in the order the client bakes them, texture coordinates
     * 0..1 of the texture, the normal the lighting uses, the texture, its tint index and how it blends.
     */
    record Quad(Vector3f[] corners, double[] u, double[] v, Vector3f normal, IconAssets.Texture texture, int tintIndex,
                boolean translucent, boolean doubleSided) {}
    /** One layer of the item: its quads, the matrix placing them in the GUI, its tints and whether it is lit like a block. */
    record Layer(List<Quad> quads, Matrix4f pose, int[] tints, boolean blockLight) {}

    private static final int DEPTH = 32;
    private final IconAssets assets;
    private final IconSpecials specials;
    /** Live properties: what they show follows the world (where the holder points, the time), not the stack. */
    private static final Set<String> LIVE = Set.of("minecraft:compass", "minecraft:time", "minecraft:local_time");
    private boolean live;

    IconModels(IconAssets assets) {
        this.assets = assets;
        this.specials = new IconSpecials(assets);
    }

    /** The layers of the item drawn by client item model {@code id} ({@code items/<path>.json}); empty when none. */
    List<Layer> item(String id) {
        JsonObject definition = assets.json(id, "items");
        live = false;
        if (definition == null || !(definition.get("model") instanceof JsonObject model)) return List.of();
        List<Layer> layers = new ArrayList<>();
        node(model, new Matrix4f(), layers, 0);
        return layers;
    }

    /** Layers of a CraftEngine-style model node (the vanilla shape); used for CE items. */
    List<Layer> node(JsonObject model) {
        live = false;
        List<Layer> layers = new ArrayList<>();
        node(model, new Matrix4f(), layers, 0);
        return layers;
    }

    /** Whether the last item built picks its model by a {@link #LIVE} property (a compass, a clock). */
    boolean live() { return live; }

    private void node(JsonObject node, Matrix4f parent, List<Layer> out, int depth) {
        if (depth > DEPTH) return;
        if (node.has("property") && LIVE.contains(IconAssets.key(string(node, "property", "")))) live = true;
        Matrix4f transform = new Matrix4f(parent).mul(transformation(node.get("transformation")));
        String type = IconAssets.key(string(node, "type", "minecraft:model"));
        switch (type) {
            case "minecraft:model" -> {
                String model = string(node, "model", "");
                if (model.isEmpty()) return;
                Resolved resolved = resolve(model);
                if (resolved == null) return;
                out.add(new Layer(resolved.quads(), resolved.gui().mul(transform, new Matrix4f()), tints(node.get("tints")),
                    resolved.blockLight()));
            }
            case "minecraft:composite" -> {
                if (node.get("models") instanceof JsonArray models)
                    for (JsonElement child : models) if (child instanceof JsonObject object) node(object, transform, out, depth + 1);
            }
            case "minecraft:condition" -> {
                if (node.get("on_false") instanceof JsonObject branch) node(branch, transform, out, depth + 1);
            }
            case "minecraft:select" -> {
                JsonObject chosen = null;
                if (IconAssets.key(string(node, "property", "")).equals("minecraft:display_context")
                        && node.get("cases") instanceof JsonArray cases)
                    for (JsonElement entry : cases)
                        if (entry instanceof JsonObject option && matches(option.get("when"), "gui")
                                && option.get("model") instanceof JsonObject model) { chosen = model; break; }
                if (chosen == null && node.get("fallback") instanceof JsonObject fallback) chosen = fallback;
                if (chosen != null) node(chosen, transform, out, depth + 1);
            }
            case "minecraft:range_dispatch" -> {
                JsonObject chosen = null;
                double best = Double.NEGATIVE_INFINITY;
                if (node.get("entries") instanceof JsonArray entries)
                    for (JsonElement entry : entries)
                        if (entry instanceof JsonObject option && option.has("threshold") && option.get("model") instanceof JsonObject model) {
                            double threshold = option.get("threshold").getAsDouble();
                            if (threshold <= 0 && threshold >= best) { best = threshold; chosen = model; }
                        }
                if (chosen == null && node.get("fallback") instanceof JsonObject fallback) chosen = fallback;
                if (chosen != null) node(chosen, transform, out, depth + 1);
            }
            case "minecraft:special" -> {
                if (!(node.get("model") instanceof JsonObject special)) return;
                Resolved base = resolve(string(node, "base", ""));
                IconSpecials.Special drawn = specials.quads(special);
                if (drawn.quads().isEmpty()) return;
                Matrix4f gui = base == null ? noTransform() : base.gui();
                out.add(new Layer(drawn.quads(), gui.mul(transform, new Matrix4f()), drawn.tints(), base == null || base.blockLight()));
            }
            default -> { }
        }
    }

    private static boolean matches(JsonElement when, String value) {
        if (when == null) return false;
        if (when.isJsonArray()) {
            for (JsonElement each : when.getAsJsonArray()) if (each.isJsonPrimitive() && each.getAsString().equals(value)) return true;
            return false;
        }
        return when.isJsonPrimitive() && when.getAsString().equals(value);
    }

    /** A cuboid model's quads, its GUI display transform (as {@code ItemTransform.apply}) and its GUI light. */
    record Resolved(List<Quad> quads, Matrix4f gui, boolean blockLight) {}

    Resolved resolve(String id) {
        if (id.isEmpty()) return null;
        Map<String, JsonElement> textures = new HashMap<>();
        JsonArray elements = null;
        JsonObject guiTransform = null;
        String guiLight = null;
        boolean generated = false;
        String next = IconAssets.key(id);
        for (int i = 0; i < DEPTH && next != null; i++) {
            if (next.equals("minecraft:builtin/generated")) { generated = true; break; }
            JsonObject model = assets.json(next, "models");
            if (model == null) return null;
            if (model.get("textures") instanceof JsonObject own)
                for (var entry : own.entrySet()) textures.putIfAbsent(entry.getKey(), entry.getValue());
            if (elements == null && model.get("elements") instanceof JsonArray list) elements = list;
            if (guiTransform == null && model.get("display") instanceof JsonObject display && display.get("gui") instanceof JsonObject gui)
                guiTransform = gui;
            if (guiLight == null && model.has("gui_light")) guiLight = model.get("gui_light").getAsString();
            next = model.has("parent") ? IconAssets.key(model.get("parent").getAsString()) : null;
        }
        boolean blockLight = !"front".equals(guiLight);
        Matrix4f gui = guiTransform == null ? noTransform() : itemTransform(guiTransform);
        List<Quad> quads = new ArrayList<>();
        if (elements != null) for (JsonElement element : elements) {
            if (element instanceof JsonObject object) element(object, textures, quads);
        } else if (generated) generated(textures, quads);
        return new Resolved(quads, gui, blockLight);
    }

    /** {@code ItemTransform.apply} for the GUI (no left-hand fix). */
    static Matrix4f itemTransform(JsonObject transform) {
        Vector3f rotation = vector(transform.get("rotation"), 0);
        Vector3f translation = vector(transform.get("translation"), 0).mul(.0625f);
        translation.set(clamp(translation.x, 5), clamp(translation.y, 5), clamp(translation.z, 5));
        Vector3f scale = vector(transform.get("scale"), 1);
        scale.set(clamp(scale.x, 4), clamp(scale.y, 4), clamp(scale.z, 4));
        return new Matrix4f().translate(translation)
            .rotate(new Quaternionf().rotationXYZ((float) Math.toRadians(rotation.x), (float) Math.toRadians(rotation.y),
                (float) Math.toRadians(rotation.z)))
            .scale(scale).translate(-.5f, -.5f, -.5f);
    }
    static Matrix4f noTransform() { return new Matrix4f().translate(-.5f, -.5f, -.5f); }
    private static float clamp(float value, float limit) { return Math.max(-limit, Math.min(limit, value)); }

    private static Vector3f vector(JsonElement element, float fallback) {
        if (!(element instanceof JsonArray array) || array.size() != 3) return new Vector3f(fallback);
        return new Vector3f(array.get(0).getAsFloat(), array.get(1).getAsFloat(), array.get(2).getAsFloat());
    }

    /** 26.3 {@code Transformation.EXTENDED_CODEC}: translation, left rotation, scale, right rotation; or a row-major matrix. */
    static Matrix4f transformation(JsonElement element) {
        Matrix4f result = new Matrix4f();
        if (element instanceof JsonArray array && array.size() == 16) {
            for (int i = 0; i < 16; i++) result.setRowColumn(i >> 2, i & 3, array.get(i).getAsFloat());
            return result;
        }
        if (!(element instanceof JsonObject object)) return result;
        if (object.has("translation")) result.translation(vector(object.get("translation"), 0));
        if (object.has("left_rotation")) result.rotate(quaternion(object.get("left_rotation")));
        if (object.has("scale")) result.scale(vector(object.get("scale"), 1));
        if (object.has("right_rotation")) result.rotate(quaternion(object.get("right_rotation")));
        return result;
    }

    private static Quaternionf quaternion(JsonElement element) {
        if (element instanceof JsonArray array && array.size() == 4)
            return new Quaternionf(array.get(0).getAsFloat(), array.get(1).getAsFloat(), array.get(2).getAsFloat(),
                array.get(3).getAsFloat()).normalize();
        if (element instanceof JsonObject axisAngle) {
            Vector3f axis = vector(axisAngle.get("axis"), 0);
            return new Quaternionf().rotationAxis(axisAngle.get("angle").getAsFloat(), axis.normalize());
        }
        return new Quaternionf();
    }

    /** Tint colours of a {@code minecraft:model} node for a plain stack (ARGB, opaque). */
    private int[] tints(JsonElement element) {
        if (!(element instanceof JsonArray array)) return new int[0];
        int[] colors = new int[array.size()];
        for (int i = 0; i < colors.length; i++) {
            colors[i] = -1;
            if (!(array.get(i) instanceof JsonObject tint)) continue;
            String type = IconAssets.key(string(tint, "type", ""));
            Integer color = switch (type) {
                case "minecraft:constant" -> color(tint.get("value"));
                case "minecraft:grass" -> grass(tint.has("temperature") ? tint.get("temperature").getAsDouble() : .5,
                    tint.has("downfall") ? tint.get("downfall").getAsDouble() : 1);
                default -> color(tint.get("default"));
            };
            colors[i] = color == null ? -1 : color | 0xFF000000;
        }
        return colors;
    }

    private Integer grass(double temperature, double downfall) {
        IconAssets.Texture map = assets.texture("minecraft:colormap/grass");
        if (map == null) return null;
        BufferedImage image = map.image();
        temperature = Math.max(0, Math.min(1, temperature));
        double rain = Math.max(0, Math.min(1, downfall)) * temperature;
        int x = (int) ((1 - temperature) * 255), y = (int) ((1 - rain) * 255);
        if (x >= image.getWidth() || y >= image.getHeight()) return 0xFFFF00FF;
        return image.getRGB(x, y);
    }

    static Integer color(JsonElement value) {
        if (value == null) return null;
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) return value.getAsInt();
        if (value instanceof JsonArray rgb && rgb.size() >= 3) {
            int result = 0;
            for (int i = 0; i < 3; i++) result = result << 8 | Math.max(0, Math.min(255, Math.round(rgb.get(i).getAsFloat() * 255)));
            return result;
        }
        if (value.isJsonPrimitive()) {
            String hex = value.getAsString().strip();
            if (hex.startsWith("#")) hex = hex.substring(1);
            try { return (int) Long.parseLong(hex, 16); } catch (NumberFormatException odd) { return null; }
        }
        return null;
    }

    static String string(JsonObject object, String key, String fallback) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
    }

    /** A texture slot's sprite and whether it is forced translucent; null when the slot does not resolve. */
    private record Material(String sprite, boolean forceTranslucent) {}

    private static Material material(String reference, Map<String, JsonElement> textures) {
        String ref = reference;
        boolean force = false;
        for (int i = 0; i < DEPTH; i++) {
            if (!ref.startsWith("#")) return new Material(IconAssets.key(ref), force);
            JsonElement slot = textures.get(ref.substring(1));
            if (slot == null) return null;
            if (slot instanceof JsonObject object) {
                force |= object.has("force_translucent") && object.get("force_translucent").getAsBoolean();
                if (!object.has("sprite")) return null;
                ref = object.get("sprite").getAsString();
            } else ref = slot.getAsString();
        }
        return null;
    }

    private static final String[] FACES = {"down", "up", "north", "south", "west", "east"};
    /** {@code FaceInfo}: per face, per corner, which of min/max each axis takes (0 = min, 1 = max). */
    private static final int[][][] CORNERS = {
        {{0, 0, 1}, {0, 0, 0}, {1, 0, 0}, {1, 0, 1}},
        {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}},
        {{1, 1, 0}, {1, 0, 0}, {0, 0, 0}, {0, 1, 0}},
        {{0, 1, 1}, {0, 0, 1}, {1, 0, 1}, {1, 1, 1}},
        {{0, 1, 0}, {0, 0, 0}, {0, 0, 1}, {0, 1, 1}},
        {{1, 1, 1}, {1, 0, 1}, {1, 0, 0}, {1, 1, 0}}};
    private static final Vector3f[] DIRECTIONS = {new Vector3f(0, -1, 0), new Vector3f(0, 1, 0), new Vector3f(0, 0, -1),
        new Vector3f(0, 0, 1), new Vector3f(-1, 0, 0), new Vector3f(1, 0, 0)};

    private void element(JsonObject element, Map<String, JsonElement> textures, List<Quad> out) {
        Vector3f from = vector(element.get("from"), 0), to = vector(element.get("to"), 0);
        Matrix4f rotation = null;
        Vector3f origin = null;
        if (element.get("rotation") instanceof JsonObject spec) {
            origin = vector(spec.get("origin"), 0).mul(.0625f);
            Matrix4f matrix = new Matrix4f();
            if (spec.has("axis") || spec.has("angle")) {
                float angle = spec.has("angle") ? spec.get("angle").getAsFloat() : 0;
                String axis = string(spec, "axis", "y");
                Vector3f unit = switch (axis) { case "x" -> new Vector3f(1, 0, 0); case "z" -> new Vector3f(0, 0, 1); default -> new Vector3f(0, 1, 0); };
                if (angle != 0) matrix.rotation((float) Math.toRadians(angle), unit);
            } else {
                float x = spec.has("x") ? spec.get("x").getAsFloat() : 0, y = spec.has("y") ? spec.get("y").getAsFloat() : 0,
                    z = spec.has("z") ? spec.get("z").getAsFloat() : 0;
                matrix.rotationZYX((float) Math.toRadians(z), (float) Math.toRadians(y), (float) Math.toRadians(x));
            }
            if (spec.has("rescale") && spec.get("rescale").getAsBoolean() && !isIdentity(matrix)) {
                Vector3f scale = new Vector3f();
                for (int axis = 0; axis < 3; axis++) {
                    Vector3f unit = new Vector3f(axis == 0 ? 1 : 0, axis == 1 ? 1 : 0, axis == 2 ? 1 : 0);
                    matrix.transformDirection(unit);
                    float max = Math.max(Math.abs(unit.x), Math.max(Math.abs(unit.y), Math.abs(unit.z)));
                    scale.setComponent(axis, 1 / max);
                }
                matrix.scale(scale);
            }
            rotation = matrix;
        }
        if (!(element.get("faces") instanceof JsonObject faces)) return;
        for (int f = 0; f < 6; f++) {
            if (!(faces.get(FACES[f]) instanceof JsonObject face)) continue;
            Material material = material(string(face, "texture", ""), textures);
            if (material == null) continue;
            IconAssets.Texture texture = assets.texture(material.sprite());
            if (texture == null) texture = missing();
            float[] uvs;
            if (face.get("uv") instanceof JsonArray uv && uv.size() == 4)
                uvs = new float[]{uv.get(0).getAsFloat(), uv.get(1).getAsFloat(), uv.get(2).getAsFloat(), uv.get(3).getAsFloat()};
            else uvs = defaultUv(from, to, f);
            int shift = Math.floorMod((face.has("rotation") ? face.get("rotation").getAsInt() : 0) / 90, 4);
            Vector3f[] corners = new Vector3f[4];
            double[] u = new double[4], v = new double[4];
            for (int i = 0; i < 4; i++) {
                int[] pick = CORNERS[f][i];
                Vector3f corner = new Vector3f(pick[0] == 0 ? from.x : to.x, pick[1] == 0 ? from.y : to.y, pick[2] == 0 ? from.z : to.z).div(16);
                if (rotation != null) corner.sub(origin).mulPosition(rotation).add(origin);
                corners[i] = corner;
                int index = (i + shift) % 4;
                u[i] = (index == 0 || index == 1 ? uvs[0] : uvs[2]) / 16.0;
                v[i] = (index == 0 || index == 3 ? uvs[1] : uvs[3]) / 16.0;
            }
            Vector3f normal = facing(corners);
            if (normal == null) normal = new Vector3f(0, 1, 0);
            boolean translucent = material.forceTranslucent() || translucent(texture, uvs);
            int tint = face.has("tintindex") ? face.get("tintindex").getAsInt() : -1;
            out.add(new Quad(corners, u, v, normal, texture, tint, translucent, false));
        }
    }

    private static boolean isIdentity(Matrix4f matrix) { return matrix.equals(new Matrix4f(), 1e-6f); }

    /** {@code FaceBakery.defaultFaceUV}. */
    private static float[] defaultUv(Vector3f from, Vector3f to, int face) {
        return switch (face) {
            case 0 -> new float[]{from.x, 16 - to.z, to.x, 16 - from.z};
            case 1 -> new float[]{from.x, from.z, to.x, to.z};
            case 2 -> new float[]{16 - to.x, 16 - to.y, 16 - from.x, 16 - from.y};
            case 3 -> new float[]{from.x, 16 - to.y, to.x, 16 - from.y};
            case 4 -> new float[]{from.z, 16 - to.y, to.z, 16 - from.y};
            default -> new float[]{16 - to.z, 16 - to.y, 16 - from.z, 16 - from.y};
        };
    }

    /** {@code FaceBakery.calculateFacing}: the cardinal direction closest to the quad's normal; null when degenerate. */
    private static Vector3f facing(Vector3f[] corners) {
        Vector3f a = new Vector3f(corners[1]).sub(corners[0]), b = new Vector3f(corners[2]).sub(corners[1]);
        Vector3f normal = a.cross(b).normalize();
        if (!normal.isFinite()) return null;
        Vector3f best = null;
        float closest = 0;
        for (Vector3f direction : DIRECTIONS) {
            float product = normal.dot(direction);
            if (product >= 0 && product > closest) { closest = product; best = direction; }
        }
        return best == null ? null : new Vector3f(best);
    }

    /** {@code SpriteContents.computeTransparency} over the face's texture region: any partly transparent texel. */
    static boolean translucent(IconAssets.Texture texture, float[] uvs) {
        if (!texture.translucent()) return false;
        BufferedImage image = texture.image();
        int x0 = (int) Math.floor(Math.min(uvs[0], uvs[2]) / 16 * image.getWidth()), x1 = (int) Math.ceil(Math.max(uvs[0], uvs[2]) / 16 * image.getWidth());
        int y0 = (int) Math.floor(Math.min(uvs[1], uvs[3]) / 16 * image.getHeight()), y1 = (int) Math.ceil(Math.max(uvs[1], uvs[3]) / 16 * image.getHeight());
        for (int y = Math.max(0, y0); y < Math.min(image.getHeight(), y1); y++)
            for (int x = Math.max(0, x0); x < Math.min(image.getWidth(), x1); x++) {
                int alpha = image.getRGB(x, y) >>> 24;
                if (alpha != 0 && alpha != 255) return true;
            }
        return false;
    }

    /**
     * Generated item models seen from the front: per layer the 16x16 front quad at z 8.5 (the client also bakes the
     * back and the pixel edges, which the GUI view never shows), tinted by the layer index.
     */
    private void generated(Map<String, JsonElement> textures, List<Quad> out) {
        for (int layer = 0; ; layer++) {
            if (!textures.containsKey("layer" + layer)) break;
            Material material = material("#layer" + layer, textures);
            if (material == null) continue;
            IconAssets.Texture texture = assets.texture(material.sprite());
            if (texture == null) continue;
            float z = 8.5f / 16;
            Vector3f[] corners = {new Vector3f(0, 1, z), new Vector3f(0, 0, z), new Vector3f(1, 0, z), new Vector3f(1, 1, z)};
            out.add(new Quad(corners, new double[]{0, 0, 1, 1}, new double[]{0, 1, 1, 0}, new Vector3f(0, 0, 1), texture, layer,
                material.forceTranslucent() || texture.translucent(), false));
        }
    }

    private static IconAssets.Texture missing;
    /** The client's missing texture: magenta and black checks. */
    static synchronized IconAssets.Texture missing() {
        if (missing == null) {
            BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) image.setRGB(x, y, (x < 8) == (y < 8) ? 0xFFF800F8 : 0xFF000000);
            missing = new IconAssets.Texture("minecraft:missingno", image, false);
        }
        return missing;
    }

    /** The normal matrix of {@code pose} (inverse transpose of its linear part). */
    static Matrix3f normalMatrix(Matrix4f pose) { return new Matrix3f(pose).invert().transpose(); }
}

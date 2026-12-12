package dev.lumamenu;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** Batches only the backgrounds; slot IDs, icons, labels and hit regions stay independent. */
final class GridBatch {
    private static final String PREFIX = ResourceNamespace.id("grid/");
    private static final Pattern VARIABLE = Pattern.compile("\\{([A-Za-z0-9_:-]+)}");

    record Tiles(int slots, int columns, int w, int h, int dx, int dy, boolean stretch) {
        int width() { return (columns - 1) * dx + w; }
        int height() { return (slots - 1) / columns * dy + h; }
        String key() { return slots + "_" + columns + "_" + w + "_" + h + "_" + dx + "_" + dy + "_" + (stretch ? 1 : 0); }

        Layouts.Visual visual(String id, String source, double x, double y) {
            return new Layouts.Visual(id + "/tile-batch", "image", x + (width() - w) / 2.0,
                y + (height() - h) / 2.0, 0, width(), height(), 8, 0xFFFFFF, "",
                source, PREFIX + key(), 0, 0, 0, 1, 1, 1);
        }

        /** Item model coordinates (Y up), with aspect-fit applied inside each variable tile. */
        double[] bounds(int slot, double aspect) {
            double iw = stretch ? w : Math.min(w, h * aspect);
            double ih = stretch ? h : Math.min(h, w / aspect);
            // NONE_CONTEXT faces the viewer after a half turn around Y.
            double x = width() - slot % columns * dx - (w + iw) / 2;
            double y = height() - slot / columns * dy - (h + ih) / 2;
            return new double[]{16 * x / width(), 16 * y / height(), 16 * (x + iw) / width(), 16 * (y + ih) / height()};
        }
    }

    static Tiles tiles(ImageCatalog catalog, Map<String, Layouts.Variable> variables, String source,
                       int slots, int columns, double w, double h, double dx, double dy) {
        if (slots < 2 || w <= 0 || h <= 0 || dx < w || dy < h) return null;
        for (double n : new double[]{w, h, dx, dy}) if (n != Math.rint(n)) return null;
        var paths = sources(source, variables);
        if (paths.isEmpty()) return null;
        boolean stretch = !ImageCatalog.dynamic(source);
        for (String path : paths) {
            var image = catalog.local(path);
            // A non-centred glyph has a different anchor (or cannot be drawn as a dynamic glyph at all).
            if (image == null || !image.centred()
                || !Files.notExists(image.file().resolveSibling(image.file().getFileName() + ".mcmeta"))) return null;
        }
        return new Tiles(slots, Math.min(slots, columns), (int) w, (int) h, (int) dx, (int) dy, stretch);
    }

    /** Only closed sets of local PNGs have models that can be exported before the menu opens. */
    private static Set<String> sources(String source, Map<String, Layouts.Variable> variables) {
        if (source.contains("%")) return Set.of();
        if (!ImageCatalog.dynamic(source)) return Set.of(source);
        var match = VARIABLE.matcher(source);
        if (!match.matches()) return Set.of();
        var variable = variables.get(match.group(1));
        if (variable == null || variable.values() == null || variable.maxLength() != 0) return Set.of();
        Set<String> paths = new TreeSet<>(variable.values().values());
        paths.add(variable.fallback());
        paths.remove("");
        if (paths.stream().anyMatch(path -> path.contains("%") || ImageCatalog.dynamic(path))) return Set.of();
        return paths;
    }

    static boolean tile(Layouts.Visual v) { return v.kind().equals("image") && v.itemModel().startsWith(PREFIX); }

    static String model(Layouts.Visual v, ImageCatalog.Image image) {
        return v.itemModel() + "/" + ImageCatalog.path(image.source());
    }

    static void models(Set<String> models, Layouts.Visual v, Map<String, Layouts.Variable> variables, ImageCatalog catalog) {
        for (String source : sources(v.source(), variables)) {
            var image = catalog.local(source);
            if (image != null) models.add(model(v, image));
        }
    }

    static void write(Path pack, String model, Map<String, ImageCatalog.Image> images) throws IOException {
        if (!model.startsWith(PREFIX)) return;
        String path = model.substring(PREFIX.length());
        int slash = path.indexOf('/');
        var image = images.get(path.substring(slash + 1));
        if (image == null) return;
        int[] n = Arrays.stream(path.substring(0, slash).split("_")).mapToInt(Integer::parseInt).toArray();
        var shape = new Tiles(n[0], n[1], n[2], n[3], n[4], n[5], n[6] == 1);
        // Use the original PNG, not the tiled/padded atlas used by the glyph fallback.
        String texture = ResourceNamespace.id("grid/" + ImageCatalog.path(image.source()));
        Path png = pack.resolve("assets/lumamenu/textures/grid/" + ImageCatalog.path(image.source()) + ".png");
        if (Files.notExists(png)) {
            Files.createDirectories(png.getParent());
            Files.copy(image.file(), png);
        }
        var parts = new ArrayList<>();
        var face = Map.of("texture", "#image", "uv", List.of(0, 0, 16, 16));
        for (int i = 0; i < shape.slots(); i++) {
            var b = shape.bounds(i, image.aspect());
            String part = "grid/" + path + "/" + i;
            var element = Map.of("from", List.of(b[0], b[1], 8), "to", List.of(b[2], b[3], 8),
                "light_emission", 15, "faces", Map.of("north", face, "south", face));
            MenuResources.json(pack, "assets/lumamenu/models/" + part + ".json",
                Map.of("gui_light", "front", "textures", Map.of("image", texture, "particle", texture),
                    "elements", List.of(element)));
            parts.add(Map.of("type", "minecraft:model", "model", ResourceNamespace.id(part)));
        }
        // All upstream grid slots show their background, so the composite needs no occupancy flags.
        MenuResources.json(pack, "assets/lumamenu/items/grid/" + path + ".json",
            Map.of("model", Map.of("type", "minecraft:composite", "models", parts)));
    }

    private GridBatch() {}
}

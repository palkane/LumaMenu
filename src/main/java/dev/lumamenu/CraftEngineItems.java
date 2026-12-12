package dev.lumamenu;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Resolves CraftEngine IDs to client model IDs and explicitly requested PNGs to font pictures. */
final class CraftEngineItems {
    /**
     * An explicit PNG: its texture ({@code namespace:path}) and PNG, the first frame's size, the frame grid of an
     * animation ({@code columns} x {@code rows}, 1 x 1 otherwise), the frame's advancing width and the tint.
     */
    record Sprite(String texture, Path file, int width, int height, int columns, int rows, int actual, int color) {}

    private static final Pattern ARGUMENT = Pattern.compile("\\$\\{([A-Za-z0-9_]+)(?::-([^}]*))?}");
    private static final int DEPTH = 32;

    private final Path resources;
    /** CE item ID to its client item model. */
    private final Map<String, String> models = new HashMap<>();
    private final Map<String, Optional<Sprite>> textures = new HashMap<>();
    private final Map<String, Object> templates = new HashMap<>();

    private CraftEngineItems(Path resources) { this.resources = resources; }

    static CraftEngineItems load(Path resources) {
        var items = new CraftEngineItems(resources);
        items.read();
        return items;
    }

    /** The client item model of CE item {@code id}; null when CE has no such item. */
    String model(String id) { return models.get(id); }
    boolean has(String id) { return models.containsKey(id); }
    /** A CE pack PNG ({@code namespace:path}) as a one-frame picture, untinted; null when no pack has it. */
    Sprite texture(String texture) { return textures.computeIfAbsent(texture, t -> Optional.ofNullable(picture(t, 0xFFFFFF))).orElse(null); }

    private void read() {
        Map<String, Object> items = new LinkedHashMap<>();
        if (!Files.isDirectory(resources)) return;
        List<Path> files;
        try (var walk = Files.walk(resources)) {
            files = walk.filter(p -> p.toString().endsWith(".yml") && p.toString().replace('\\', '/').contains("/configuration/"))
                .sorted().toList();
        } catch (IOException error) { throw new IllegalArgumentException(Messages.tr("craft-engine-images.001", resources), error); }
        var options = new LoaderOptions();
        options.setMaxAliasesForCollections(1000);
        options.setCodePointLimit(64 * 1024 * 1024);
        for (Path file : files) {
            Object root;
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                root = new Yaml(new SafeConstructor(options)).load(reader);
            } catch (Exception unreadable) { continue; }
            if (!(root instanceof Map<?, ?> sections)) continue;
            for (var section : sections.entrySet()) {
                String name = String.valueOf(section.getKey());
                int mark = name.indexOf('#');
                String base = mark < 0 ? name : name.substring(0, mark);
                if (!(section.getValue() instanceof Map<?, ?> entries)) continue;
                for (var entry : entries.entrySet()) {
                    String id = String.valueOf(entry.getKey());
                    if (base.equals("items") && entry.getValue() instanceof Map<?, ?>) items.putIfAbsent(id, entry.getValue());
                    else if (base.equals("templates")) templates.putIfAbsent(id, entry.getValue());
                }
            }
        }
        for (var entry : items.entrySet()) {
            String id = entry.getKey();
            Object expanded;
            try { expanded = expand(entry.getValue(), builtIns(id), 0); }
            catch (IllegalStateException unresolved) { expanded = entry.getValue(); }
            Map<?, ?> item = (Map<?, ?>) expanded;
            Object declared = item.containsKey("item_model") ? item.get("item_model") : item.get("item-model");
            String model = key(declared instanceof String text && !text.isBlank() && !text.contains("${") ? text : id,
                namespace(id));
            models.put(id, model);
        }
    }

    private static Map<String, Object> builtIns(String id) {
        return Map.of("__NAMESPACE__", namespace(id), "__ID__", id.indexOf(':') < 0 ? id : id.substring(id.indexOf(':') + 1));
    }
    private static String namespace(String id) { return id.indexOf(':') < 0 ? "minecraft" : id.substring(0, id.indexOf(':')); }
    private static String key(String value, String namespace) {
        String text = value.strip();
        return text.indexOf(':') < 0 ? namespace + ":" + text : text;
    }

    /** CE template expansion: the templates merged in order, then the node's own keys over them. */
    private Object expand(Object node, Map<String, Object> builtIns, int depth) {
        if (depth > DEPTH) throw new IllegalStateException("depth");
        if (node instanceof Map<?, ?> map && map.containsKey("template")) {
            Object named = map.get("template");
            List<?> names = named instanceof List<?> list ? list : List.of(named);
            Map<String, Object> arguments = new HashMap<>(builtIns);
            if (map.get("arguments") instanceof Map<?, ?> given)
                for (var entry : given.entrySet()) arguments.put(String.valueOf(entry.getKey()), entry.getValue());
            Object result = new LinkedHashMap<String, Object>();
            for (Object name : names) {
                Object template = templates.get(String.valueOf(name));
                if (template == null) throw new IllegalStateException("template " + name);
                result = merge(result, expand(substitute(template, arguments), builtIns, depth + 1));
            }
            Map<Object, Object> rest = new LinkedHashMap<>(map);
            rest.remove("template");
            rest.remove("arguments");
            return merge(result, expand(rest, builtIns, depth + 1));
        }
        if (node instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            for (var entry : map.entrySet()) result.put(entry.getKey(), expand(entry.getValue(), builtIns, depth + 1));
            return result;
        }
        if (node instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            for (Object x : list) result.add(expand(x, builtIns, depth + 1));
            return result;
        }
        return node;
    }

    private static Object substitute(Object node, Map<String, Object> arguments) {
        if (node instanceof String text) {
            Matcher whole = ARGUMENT.matcher(text);
            if (whole.matches()) {
                if (arguments.containsKey(whole.group(1))) return arguments.get(whole.group(1));
                if (whole.group(2) != null) return scalar(whole.group(2));
                throw new IllegalStateException(whole.group(1));
            }
            Matcher part = ARGUMENT.matcher(text);
            StringBuilder out = new StringBuilder();
            while (part.find()) {
                String value;
                if (arguments.containsKey(part.group(1))) value = String.valueOf(arguments.get(part.group(1)));
                else if (part.group(2) != null) value = unquote(part.group(2));
                else throw new IllegalStateException(part.group(1));
                part.appendReplacement(out, Matcher.quoteReplacement(value));
            }
            part.appendTail(out);
            return out.toString();
        }
        if (node instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            for (var entry : map.entrySet()) result.put(substitute(entry.getKey(), arguments), substitute(entry.getValue(), arguments));
            return result;
        }
        if (node instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            for (Object x : list) result.add(substitute(x, arguments));
            return result;
        }
        return node;
    }
    private static Object scalar(String text) { return new Yaml(new SafeConstructor(new LoaderOptions())).load(text); }
    private static String unquote(String text) {
        String value = text.strip();
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"") ? value.substring(1, value.length() - 1) : value;
    }

    @SuppressWarnings("unchecked")
    private static Object merge(Object base, Object over) {
        if (base instanceof Map<?, ?> a && over instanceof Map<?, ?> b) {
            Map<Object, Object> result = new LinkedHashMap<>((Map<Object, Object>) a);
            for (var entry : b.entrySet())
                result.put(entry.getKey(), a.containsKey(entry.getKey()) ? merge(a.get(entry.getKey()), entry.getValue()) : entry.getValue());
            return result;
        }
        return over;
    }

    /** {@code namespace:path} of {@code type} in the first CE pack (by name) that has it; null when none does. */
    private Path asset(String location, String type, String extension) {
        int colon = location.indexOf(':');
        String namespace = location.substring(0, colon), path = location.substring(colon + 1);
        if (path.contains("..") || namespace.contains("..") || namespace.contains("/")) return null;
        try (var packs = Files.list(resources)) {
            for (Path pack : packs.filter(Files::isDirectory).sorted().toList()) {
                Path file = pack.resolve("resourcepack/assets").resolve(namespace).resolve(type).resolve(path + extension);
                if (Files.isRegularFile(file)) return file;
            }
        } catch (IOException error) { return null; }
        return null;
    }

    /** The texture's first frame as a picture; null for a texture outside CE's packs or too large for a glyph. */
    private Sprite picture(String texture, int color) {
        Path file = asset(texture, "textures", ".png");
        if (file == null) return null;
        BufferedImage image;
        try { image = ImageIO.read(file.toFile()); } catch (IOException unreadable) { return null; }
        if (image == null) return null;
        int width = image.getWidth(), height = image.getHeight(), frameWidth = width, frameHeight = height;
        Path meta = file.resolveSibling(file.getFileName() + ".mcmeta");
        if (Files.isRegularFile(meta)) {
            try (Reader reader = Files.newBufferedReader(meta, StandardCharsets.UTF_8)) {
                if (JsonParser.parseReader(reader) instanceof JsonObject root && root.get("animation") instanceof JsonObject animation) {
                    // 26.3 AnimationMetadataSection: frames default to squares of the shorter side.
                    int side = Math.min(width, height);
                    frameWidth = animation.has("width") ? animation.get("width").getAsInt() : side;
                    frameHeight = animation.has("height") ? animation.get("height").getAsInt() : side;
                }
            } catch (Exception unreadable) { return null; }
        }
        if (frameWidth < 1 || frameHeight < 1 || width % frameWidth != 0 || height % frameHeight != 0
            || frameWidth > ImageCatalog.GLYPH_LIMIT || frameHeight > ImageCatalog.GLYPH_LIMIT) return null;
        return new Sprite(texture, file, frameWidth, frameHeight, width / frameWidth, height / frameHeight,
            ImageCatalog.actualWidth(image, 0, 0, frameWidth, frameHeight), color);
    }
}

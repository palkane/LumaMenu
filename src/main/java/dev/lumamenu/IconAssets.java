package dev.lumamenu;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The client resources block icons are drawn from: CraftEngine packs ({@code resources/<pack>/resourcepack}, by name)
 * over the vanilla client jar, as the merged pack players get. Every file read is remembered with its content hash,
 * so an icon's inputs ({@link #mark}/{@link #since}) can be compared with those of the cached icon.
 */
final class IconAssets implements Closeable {
    /** A texture ({@code namespace:path} under {@code textures/}): its first animation frame (or the whole image). */
    /** A texture's first frame; {@code sheetWidth/sheetHeight}: the whole file (an animation strip is taller). */
    record Texture(String id, BufferedImage image, boolean translucent, int sheetWidth, int sheetHeight) {
        Texture(String id, BufferedImage image, boolean translucent) {
            this(id, image, translucent, image.getWidth(), image.getHeight());
        }
        int width() { return image.getWidth(); }
        int height() { return image.getHeight(); }
    }

    private final List<Path> packs;
    private final ZipFile client;
    private final Map<String, Optional<byte[]>> files = new HashMap<>();
    private final Map<String, String> hashes = new HashMap<>();
    private final Map<String, Optional<JsonObject>> json = new HashMap<>();
    private final Map<String, Optional<Texture>> textures = new HashMap<>();
    /** Synthesized models (CraftEngine {@code generation}) by model ID; they take precedence over files. */
    private final Map<String, JsonObject> generated = new HashMap<>();
    private final List<String> read = new ArrayList<>();

    IconAssets(Path craftEngineResources, Path clientJar) throws IOException {
        List<Path> found = new ArrayList<>();
        if (craftEngineResources != null && Files.isDirectory(craftEngineResources))
            try (var list = Files.list(craftEngineResources)) {
                for (Path pack : list.filter(Files::isDirectory).sorted().toList())
                    if (Files.isDirectory(pack.resolve("resourcepack/assets"))) found.add(pack.resolve("resourcepack"));
            }
        packs = List.copyOf(found);
        client = new ZipFile(clientJar.toFile());
    }

    @Override public void close() throws IOException { client.close(); }

    void generate(String model, JsonObject definition) { generated.put(key(model), definition); }

    /** Position in the list of files read so far; {@link #since} lists the files read after it. */
    int mark() { return read.size(); }
    /** Hash over the paths and contents of the files read since {@code mark} (each counted once). */
    String since(int mark, String salt) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(salt.getBytes(StandardCharsets.UTF_8));
            for (String path : new TreeSet<>(read.subList(mark, read.size()))) {
                digest.update(path.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(hashes.getOrDefault(path, "-").getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 16);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static String key(String id) { return id.indexOf(':') < 0 ? "minecraft:" + id : id; }

    /** {@code assets/<namespace>/<folder>/<path><extension>} of {@code id}; null when no source has it. */
    byte[] bytes(String id, String folder, String extension) {
        String location = key(id);
        int colon = location.indexOf(':');
        String path = "assets/" + location.substring(0, colon) + "/" + folder + "/" + location.substring(colon + 1) + extension;
        if (path.contains("..")) return null;
        read.add(path);
        return files.computeIfAbsent(path, p -> {
            byte[] data = load(p);
            hashes.put(p, data == null ? "-" : digest(data));
            return Optional.ofNullable(data);
        }).orElse(null);
    }

    private static String digest(byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private byte[] load(String path) {
        try {
            for (Path pack : packs) {
                Path file = pack.resolve(path);
                if (Files.isRegularFile(file)) return Files.readAllBytes(file);
            }
            ZipEntry entry = client.getEntry(path);
            if (entry == null) return null;
            try (InputStream input = client.getInputStream(entry)) { return input.readAllBytes(); }
        } catch (IOException unreadable) { return null; }
    }

    JsonObject json(String id, String folder) {
        if (folder.equals("models")) {
            JsonObject synthesized = generated.get(key(id));
            if (synthesized != null) { read.add("generated:" + key(id)); hashes.put("generated:" + key(id), synthesized.toString()); return synthesized; }
        }
        String location = folder + "|" + key(id);
        byte[] data = bytes(id, folder, ".json");
        return json.computeIfAbsent(location, l -> {
            if (data == null) return Optional.empty();
            try {
                JsonElement parsed = JsonParser.parseString(new String(data, StandardCharsets.UTF_8));
                return parsed.isJsonObject() ? Optional.of(parsed.getAsJsonObject()) : Optional.empty();
            } catch (RuntimeException malformed) { return Optional.empty(); }
        }).orElse(null);
    }

    /** {@code textures/<path>.png} of {@code id}: its first animation frame; null when missing or unreadable. */
    Texture texture(String id) {
        String location = key(id);
        byte[] data = bytes(location, "textures", ".png");
        byte[] meta = bytes(location, "textures", ".png.mcmeta");
        return textures.computeIfAbsent(location, l -> {
            if (data == null) return Optional.empty();
            try {
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(data));
                if (image == null) return Optional.empty();
                int width = image.getWidth(), height = image.getHeight();
                if (meta != null) {
                    // 26.3 AnimationMetadataSection: frames default to squares of the shorter side.
                    JsonElement root = JsonParser.parseString(new String(meta, StandardCharsets.UTF_8));
                    if (root.isJsonObject() && root.getAsJsonObject().get("animation") instanceof JsonObject animation) {
                        int side = Math.min(width, height);
                        width = animation.has("width") ? animation.get("width").getAsInt() : side;
                        height = animation.has("height") ? animation.get("height").getAsInt() : side;
                    }
                }
                BufferedImage frame = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
                boolean translucent = false;
                for (int y = 0; y < height; y++)
                    for (int x = 0; x < width; x++) {
                        int argb = image.getRGB(x, y);
                        int alpha = argb >>> 24;
                        if (alpha != 0 && alpha != 255) translucent = true;
                        frame.setRGB(x, y, argb);
                    }
                return Optional.of(new Texture(location, frame, translucent, image.getWidth(), image.getHeight()));
            } catch (IOException | RuntimeException unreadable) { return Optional.empty(); }
        }).orElse(null);
    }

    /** Names (without {@code .json}) of the files directly in {@code assets/<namespace>/<folder>} of the client jar. */
    List<String> vanilla(String namespace, String folder) {
        String prefix = "assets/" + namespace + "/" + folder + "/";
        List<String> names = new ArrayList<>();
        var entries = client.entries();
        while (entries.hasMoreElements()) {
            String name = entries.nextElement().getName();
            if (name.startsWith(prefix) && name.endsWith(".json") && name.indexOf('/', prefix.length()) < 0)
                names.add(name.substring(prefix.length(), name.length() - 5));
        }
        Collections.sort(names);
        return names;
    }
}

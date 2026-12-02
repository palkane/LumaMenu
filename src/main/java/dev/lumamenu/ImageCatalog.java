package dev.lumamenu;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;

/**
 * PNG images for {@code type: image}. Each image becomes a flat item model: the texture is padded with transparent
 * pixels to multiples of 16 (so no sprite lowers the item atlas mip level) and the face UV covers only the original
 * pixels. Vanilla {@code minecraft:item/...} and {@code minecraft:block/...} textures and CraftEngine PNGs
 * ({@code craftengine:<pack>/<path>}) are referenced, not copied. CraftEngine font images and items are resolved by
 * {@link CraftEngineImages} and drawn as glyphs or items instead.
 */
final class ImageCatalog {
    /** {@code code}/{@code actual}: the image's character in {@link #FONT} and its advancing width; 0 when it has none. */
    record Image(String source, String model, int width, int height, int paddedWidth, int paddedHeight,
                 Path file, String texture, int code, int actual) {
        Image(String source, String model, int width, int height, int paddedWidth, int paddedHeight,
              Path file, String texture) {
            this(source, model, width, height, paddedWidth, paddedHeight, file, texture, 0, 0);
        }
        double aspect() { return (double) width / height; }
    }
    /**
     * With {@code image-render: glyph}, catalog images are drawn as characters of this bitmap font by TextDisplays,
     * which the world's directional light never shades, so such pages need not look down. Each image is drawn twice
     * its pixel size with ascent {@code height - 2} and followed by a space completing the line to {@code 2 * width + 2};
     * every glyph then spans {@code [-width, width] x [-height, height]} text pixels around the display origin, the
     * same centre a flat image model has, so a variable image only changes its characters and scale.
     */
    static final net.kyori.adventure.key.Key FONT = ResourceNamespace.key("images");
    /** The 26.3 font atlas is 256x256: larger glyphs do not fit. */
    static final int GLYPH_LIMIT = 256;
    private static final int FIRST_GLYPH = 0xF4000, FIRST_SPACE = 0xF5000;
    /** The text-pixel rectangle every variable glyph image is compiled with before its picture is known. */
    static final CraftEngineImages.Glyph UNIT = new CraftEngineImages.Glyph(FONT.asString(), "", -.5, -.5, .5, .5);
    static final ImageCatalog EMPTY = new ImageCatalog(Map.of());
    static final String MODEL_PREFIX = ResourceNamespace.id("image/");
    private static final String VANILLA = MODEL_PREFIX + "vanilla/";
    private static final String CRAFT_ENGINE = MODEL_PREFIX + "ce/";
    private static final Pattern VANILLA_SOURCE = Pattern.compile("minecraft:(item|block)/[a-z0-9_./-]+");
    private static final Pattern SAFE = Pattern.compile("[a-z0-9_./-]+");
    /** Vanilla item and block textures are 16x16; the rare larger ones still keep their square aspect. */
    private static final int VANILLA_SIZE = 16;
    private final Map<String, Image> images;
    private final CraftEngineImages craftEngine;
    private final Themes themes;
    /** The theme of the layout file being compiled; the default one outside {@link #themed}. */
    private final Themes.Theme theme;
    /** The page being compiled draws its catalog images as {@link #FONT} glyphs ({@code image-render: glyph}). */
    private final boolean glyphs;

    private ImageCatalog(Map<String, Image> images) { this(images, null, Themes.builtIn()); }
    private ImageCatalog(Map<String, Image> images, CraftEngineImages craftEngine, Themes themes) {
        this(images, craftEngine, themes, themes.get(null), false);
    }
    private ImageCatalog(Map<String, Image> images, CraftEngineImages craftEngine, Themes themes, Themes.Theme theme,
                         boolean glyphs) {
        this.images = Map.copyOf(images);
        this.craftEngine = craftEngine;
        this.themes = themes;
        this.theme = theme;
        this.glyphs = glyphs;
    }

    /** The same images with {@code name}'s theme (null: the default) for themed nodes and {@code '@color'}s. */
    ImageCatalog themed(String name) { return new ImageCatalog(images, craftEngine, themes, themes.get(name), glyphs); }
    /** The same catalog for a page whose images are drawn as glyphs ({@code true}) or flat item models. */
    ImageCatalog glyphs(boolean value) {
        return value == glyphs ? this : new ImageCatalog(images, craftEngine, themes, theme, value);
    }
    boolean glyphs() { return glyphs; }

    /** {@code image}'s glyph: its characters in {@link #FONT} and the rectangle a TextDisplay draws them in. */
    static CraftEngineImages.Glyph glyph(Image image) {
        if (image.code() == 0) throw new IllegalArgumentException(Messages.tr("image-catalog.008", GLYPH_LIMIT, GLYPH_LIMIT, image.source()));
        return new CraftEngineImages.Glyph(FONT.asString(), characters(image),
            -image.width(), -image.height(), image.width(), image.height());
    }
    static String characters(Image image) {
        return Character.toString(image.code()) + Character.toString(FIRST_SPACE + completion(image));
    }
    /** The bitmap advances {@code 2 * actual + 1}; this space makes the line {@code 2 * width + 2}. */
    private static int completion(Image image) { return 2 * (image.width() - image.actual()) + 1; }
    Themes.Theme theme() { return theme; }
    Themes themes() { return themes; }
    /** The same images and CraftEngine sources with other themes (the web editor previews unsaved themes.yml). */
    ImageCatalog withThemes(Themes next) { return new ImageCatalog(images, craftEngine, next); }

    /**
     * Every PNG under {@code directory}, keyed by its slash-separated relative path; a missing directory has none.
     * CraftEngine sources come from {@code plugins/CraftEngine/resources}, beside this plugin's folder; themes from
     * {@code themes.yml} beside {@code images/}.
     */
    static ImageCatalog scan(Path directory) throws IOException {
        Path plugins = directory.toAbsolutePath().getParent() == null ? null
            : directory.toAbsolutePath().getParent().getParent();
        var craftEngine = plugins == null ? null : new CraftEngineImages(plugins.resolve("CraftEngine/resources"));
        Themes themes = Themes.load(directory.toAbsolutePath().resolveSibling("themes.yml"));
        if (!Files.isDirectory(directory)) return new ImageCatalog(Map.of(), craftEngine, themes);
        Map<String, Image> images = new TreeMap<>();
        Set<String> models = new HashSet<>();
        int glyphs = 0;
        try (var paths = Files.walk(directory)) {
            for (Path file : paths.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".png")).sorted().toList()) {
                String source = directory.relativize(file).toString().replace('\\', '/');
                BufferedImage image = ImageIO.read(file.toFile());
                if (image == null) throw new IOException(Messages.tr("image-catalog.007", source));
                int width = image.getWidth(), height = image.getHeight();
                if (width < 1 || height < 1 || width > 1024 || height > 1024)
                    throw new IOException(Messages.tr("image-catalog.006", source));
                String path = path(source);
                if (!models.add(path)) throw new IOException(Messages.tr("image-catalog.005", source));
                boolean glyph = width <= GLYPH_LIMIT && height <= GLYPH_LIMIT;
                images.put(source, new Image(source, MODEL_PREFIX + path, width, height,
                    pad(width), pad(height), file, ResourceNamespace.id("item/image/" + path),
                    glyph ? FIRST_GLYPH + glyphs++ : 0, glyph ? actualWidth(image) : 0));
            }
        }
        if (glyphs > FIRST_SPACE - FIRST_GLYPH) throw new IOException(Messages.tr("image-catalog.004", glyphs));
        return new ImageCatalog(images, craftEngine, themes);
    }

    static boolean dynamic(String source) { return source.indexOf('{') >= 0; }

    /** A PNG path relative to {@code images/}, or a vanilla item/block texture. */
    Image resolve(String source) {
        Image image = images.get(source);
        if (image != null) return image;
        if (source.startsWith(CraftEngineImages.PREFIX)) {
            var texture = craftEngine().texture(source);
            return new Image(source, CRAFT_ENGINE + texture.texture().replace(':', '/'), texture.width(),
                texture.height(), texture.width(), texture.height(), null, texture.texture());
        }
        if (VANILLA_SOURCE.matcher(source).matches()) {
            String texture = source.substring("minecraft:".length());
            return new Image(source, VANILLA + texture, VANILLA_SIZE, VANILLA_SIZE, VANILLA_SIZE, VANILLA_SIZE,
                null, source);
        }
        throw new IllegalArgumentException(Messages.tr("image-catalog.003", source));
    }

    CraftEngineImages craftEngine() {
        if (craftEngine == null) throw new IllegalArgumentException(Messages.tr("image-catalog.002"));
        return craftEngine;
    }

    /** Runtime lookup for a variable-built source; null when it names no image. */
    Image find(String source) {
        try { return resolve(source); }
        catch (IllegalArgumentException missing) { return null; }
    }

    Collection<Image> all() { return images.values(); }

    /**
     * Writes every catalog image plus the vanilla references the compiled pages use. Vanilla textures are only
     * referenced; variable-built sources can therefore only name catalog images.
     */
    void write(Path pack, Collection<String> usedModels) throws IOException {
        List<Object> providers = new ArrayList<>();
        Map<String, Integer> spaces = new TreeMap<>();
        for (Image image : images.values()) {
            BufferedImage source = ImageIO.read(image.file.toFile());
            BufferedImage padded = new BufferedImage(image.paddedWidth, image.paddedHeight, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < image.height; y++)
                for (int x = 0; x < image.width; x++) padded.setRGB(x, y, source.getRGB(x, y));
            Path texture = pack.resolve("assets/lumamenu/textures/item/image/" + path(image.source) + ".png");
            Files.createDirectories(texture.getParent());
            if (!ImageIO.write(padded, "png", texture.toFile())) throw new IOException(Messages.tr("image-catalog.001"));
            model(pack, image);
            if (image.code == 0) continue;
            // The font atlas needs no padding: the bitmap keeps the original pixels.
            Path glyph = pack.resolve("assets/lumamenu/textures/font/image/" + path(image.source) + ".png");
            Files.createDirectories(glyph.getParent());
            Files.copy(image.file, glyph, StandardCopyOption.REPLACE_EXISTING);
            providers.add(Map.of("type", "bitmap", "file", "lumamenu:font/image/" + path(image.source) + ".png",
                "height", 2 * image.height, "ascent", image.height - 2,
                "chars", List.of(Character.toString(image.code))));
            spaces.put(Character.toString(FIRST_SPACE + completion(image)), completion(image));
        }
        if (!providers.isEmpty()) {
            providers.addFirst(Map.of("type", "space", "advances", spaces));
            write(pack, "assets/lumamenu/font/images.json", new com.google.gson.Gson().toJson(Map.of("providers", providers)));
        }
        for (String model : new TreeSet<>(usedModels))
            if (model.startsWith(VANILLA)) {
                String texture = model.substring(VANILLA.length());
                model(pack, resolve("minecraft:" + texture));
            } else if (model.startsWith(CRAFT_ENGINE)) {
                String texture = model.substring(CRAFT_ENGINE.length()).replaceFirst("/", ":");
                model(pack, new Image(model, model, VANILLA_SIZE, VANILLA_SIZE, VANILLA_SIZE, VANILLA_SIZE, null, texture));
            }
    }

    private static void model(Path pack, Image image) throws IOException {
        String path = image.model.substring(MODEL_PREFIX.length());
        float u = 16f * image.width / image.paddedWidth, v = 16f * image.height / image.paddedHeight;
        String face = "{\"texture\":\"#image\",\"uv\":[0,0," + u + "," + v + "],\"tintindex\":0}";
        write(pack, "assets/lumamenu/models/image/" + path + ".json",
            "{\"gui_light\":\"front\",\"textures\":{\"image\":\"" + image.texture + "\",\"particle\":\"" + image.texture
                + "\"},\"elements\":[{\"from\":[0,0,8],\"to\":[16,16,8],\"light_emission\":15,"
                + "\"faces\":{\"north\":" + face + ",\"south\":" + face + "}}]}");
        write(pack, "assets/lumamenu/items/image/" + path + ".json",
            "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"" + image.model + "\","
                + "\"tints\":[{\"type\":\"minecraft:custom_model_data\",\"index\":0,\"default\":16777215}]}}");
    }

    private static void write(Path pack, String name, String text) throws IOException {
        Path path = pack.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    static int pad(int size) { return (size + 15) / 16 * 16; }

    /** 26.3 {@code BitmapProvider.getActualGlyphWidth}: trailing fully transparent columns do not advance. */
    private static int actualWidth(BufferedImage image) {
        for (int x = image.getWidth() - 1; x >= 0; x--)
            for (int y = 0; y < image.getHeight(); y++)
                if ((image.getRGB(x, y) >>> 24) != 0) return x + 1;
        return 1;
    }

    /** Resource-location path for a source; names needing changes get a stable hash so they cannot collide. */
    static String path(String source) {
        String base = source.endsWith(".png") ? source.substring(0, source.length() - 4) : source;
        String lower = base.toLowerCase(Locale.ROOT);
        String safe = lower.replaceAll("[^a-z0-9_./-]", "_").replace("..", "_");
        if (safe.equals(base) && SAFE.matcher(safe).matches()) return safe;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            return safe + "_" + HexFormat.of().formatHex(digest, 0, 4);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}

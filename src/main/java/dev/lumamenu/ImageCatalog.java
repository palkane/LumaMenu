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
 * Pictures for {@code image:} elements and flat CraftEngine items. Everything that is not a vanilla texture is drawn
 * by a TextDisplay as characters of the bitmap font {@link #FONT}: the PNGs under {@code images/} (copied into the
 * pack, split into tiles of at most {@link #GLYPH_LIMIT} pixels), and CraftEngine textures and flat items (their
 * texture referenced in place). Vanilla {@code minecraft:item/...} and {@code minecraft:block/...} textures stay flat
 * item models drawn by ItemDisplays. CraftEngine font images are resolved by {@link CraftEngineImages}.
 */
final class ImageCatalog {
    /**
     * A picture source. Catalog images and CraftEngine textures have {@code characters} in {@link #FONT}; vanilla
     * textures have none and are drawn as the flat item model {@code model}.
     */
    record Image(String source, String model, int width, int height, Path file, String texture, String characters,
                 int color) {
        double aspect() { return (double) width / height; }
        boolean glyph() { return !characters.isEmpty(); }
        /**
         * Text-pixel top of the drawn picture: {@code height}, centring it, unless it has three or more tile rows.
         * A bitmap's ascent may not exceed its height, so the top row sits at most {@code 2 * cellHeight + 2} high.
         */
        int top() { return Math.min(height, 2 * tiles(width, height)[3] + 2); }
        /** Whether the picture spans exactly {@code [-height, height]}, as a variable picture must. */
        boolean centred() { return top() == height; }
        /** Where the web editor fetches the picture: {@code images/<source>}, or {@code ce/<namespace>/<path>}. */
        String reference() { return texture.isEmpty() ? "images/" + source : "ce/" + texture.replace(':', '/'); }
    }
    /**
     * Every picture is drawn twice its pixel size; its characters end with a space completing the line to
     * {@code 2 * width + 2}, so a picture spans {@code [-width, width] x [-height, height]} text pixels around the
     * display origin and a variable picture only changes its characters and scale. Pictures over 512 pixels tall are
     * the exception ({@link Image#top}): drawn higher, they can only be fixed sources. A tile drawn by a TextDisplay is
     * never shaded by the world's directional light, so pages of such pictures need not look down.
     */
    static final net.kyori.adventure.key.Key FONT = ResourceNamespace.key("images");
    /** The 26.3 font atlas is 256x256: larger glyphs do not fit. */
    static final int GLYPH_LIMIT = 256;
    private static final int FIRST_GLYPH = 0xF4000, SPACES = 0xF6000, SPACE_RANGE = 0x1000;
    static final String IMAGE_CODES = "image-glyphs.properties";
    /** CraftEngine pictures, keyed by texture in {@link #CODES}, append-only so a pack that players hold stays valid. */
    private static final int FIRST_SPRITE = 0x100000, LAST_SPRITE = 0x10FFFD;
    static final String CODES = "item-glyphs.properties";
    /** The text-pixel rectangle every variable picture is compiled with before its picture is known. */
    static final CraftEngineImages.Glyph UNIT = new CraftEngineImages.Glyph(FONT.asString(), "", -.5, -.5, .5, .5);
    static final ImageCatalog EMPTY = new ImageCatalog(Map.of());
    static final String MODEL_PREFIX = ResourceNamespace.id("image/");
    private static final String VANILLA = MODEL_PREFIX + "vanilla/";
    private static final Pattern VANILLA_SOURCE = Pattern.compile("minecraft:(item|block)/[a-z0-9_./-]+");
    private static final Pattern SAFE = Pattern.compile("[a-z0-9_./-]+");
    /** Vanilla item and block textures are 16x16; the rare larger ones still keep their square aspect. */
    private static final int VANILLA_SIZE = 16;
    private final Map<String, Image> images;
    private final CraftEngineImages craftEngine;
    private final Themes themes;
    /** The theme of the layout file being compiled; the default one outside {@link #themed}. */
    private final Themes.Theme theme;
    /** Character of each CraftEngine texture this catalog draws; null without CraftEngine resources. */
    private final Codes codes;

    private ImageCatalog(Map<String, Image> images) { this(images, null, Themes.builtIn(), null); }
    private ImageCatalog(Map<String, Image> images, CraftEngineImages craftEngine, Themes themes, Codes codes) {
        this(images, craftEngine, themes, themes.get(null), codes);
    }
    private ImageCatalog(Map<String, Image> images, CraftEngineImages craftEngine, Themes themes, Themes.Theme theme,
                         Codes codes) {
        this.images = Map.copyOf(images);
        this.craftEngine = craftEngine;
        this.themes = themes;
        this.theme = theme;
        this.codes = codes;
    }

    /** Append-only across servers: cached pages and already distributed packs must agree even after a removal. */
    static final class Codes {
        private final SharedProperties store;
        private final int first, last;
        private final Map<String, Integer> codes = new java.util.concurrent.ConcurrentHashMap<>();

        Codes(Path file, int first, int last) throws IOException {
            this.first = first;
            this.last = last;
            store = new SharedProperties(file, "LumaMenu: font characters (do not edit)", "glyphs");
            store.refresh();
            codes.putAll(read(store.properties()));
        }
        private Map<String, Integer> read(Properties current) {
            Map<String, Integer> entries = new HashMap<>();
            Set<Integer> taken = new HashSet<>();
            for (String key : current.stringPropertyNames()) {
                int code;
                try { code = Integer.parseInt(current.getProperty(key), 16); }
                catch (NumberFormatException invalid) { code = -1; }
                if (code < first || code > last || !taken.add(code))
                    throw new IllegalStateException(Messages.tr("image-catalog.010", key));
                entries.put(key, code);
            }
            return entries;
        }
        Integer get(String key) { return codes.get(key); }
        Map<String, Integer> all() { return Map.copyOf(codes); }

        /** Allocate in caller order, rechecking the shared table under lock. */
        synchronized void assign(Collection<String> keys) throws IOException {
            if (codes.keySet().containsAll(keys)) return;
            store.update(current -> {
                Set<Integer> taken = new HashSet<>(read(current).values());
                Map<String, String> added = new LinkedHashMap<>();
                int next = first;
                for (String key : keys) {
                    if (current.containsKey(key) || added.containsKey(key)) continue;
                    while (taken.contains(next)) next++;
                    if (next > last) throw new IllegalStateException(Messages.tr("image-catalog.004", taken.size() + added.size()));
                    added.put(key, Integer.toHexString(next++));
                }
                return added;
            });
            codes.putAll(read(store.properties()));
        }
    }

    /** The same images with {@code name}'s theme (null: the default) for themed nodes and {@code '@color'}s. */
    ImageCatalog themed(String name) { return new ImageCatalog(images, craftEngine, themes, themes.get(name), codes); }

    /** {@code image}'s glyph: its characters in {@link #FONT} and the rectangle a TextDisplay draws them in. */
    static CraftEngineImages.Glyph glyph(Image image) {
        if (!image.glyph()) throw new IllegalArgumentException(Messages.tr("image-catalog.003", image.source()));
        int top = image.top();
        return new CraftEngineImages.Glyph(FONT.asString(), image.characters(),
            -image.width(), top - 2 * image.height(), image.width(), top);
    }
    Themes.Theme theme() { return theme; }
    Themes themes() { return themes; }
    /** The same images and CraftEngine sources with other themes (the web editor previews unsaved themes.yml). */
    ImageCatalog withThemes(Themes next) { return new ImageCatalog(images, craftEngine, next, codes); }

    /** Character for a space advancing {@code advance} text pixels (scaled 1), in the same font. */
    private static int space(int advance) {
        if (advance <= -SPACE_RANGE || advance >= SPACE_RANGE) throw new IllegalArgumentException(Messages.tr("image-catalog.009", advance));
        return SPACES + SPACE_RANGE + advance;
    }

    /**
     * Characters drawing tiles of {@code cellWidth} x {@code cellHeight} (row by row, {@code codes[row][column]} with
     * advancing widths {@code actual}) as one picture of {@code width} x {@code height} pixels: after every tile a
     * space moves the pen to the next tile's left edge, back to the start for a new row, and finally to
     * {@code 2 * width + 2}. Each row sits lower by its own font ascent, so one line holds the whole picture.
     */
    static String characters(int[][] codes, int[][] actual, int cellWidth, int width) {
        StringBuilder text = new StringBuilder();
        int pen = 0, rows = codes.length;
        for (int r = 0; r < rows; r++) {
            int columns = codes[r].length;
            for (int c = 0; c < columns; c++) {
                text.appendCodePoint(codes[r][c]);
                pen += 2 * actual[r][c] + 1;
                int target = c + 1 < columns ? 2 * cellWidth * (c + 1) : r + 1 < rows ? 0 : 2 * width + 2;
                if (target != pen) text.appendCodePoint(space(target - pen));
                pen = target;
            }
        }
        return text.toString();
    }

    /** Tile grid of a {@code width} x {@code height} picture: columns, rows, cell width, cell height. */
    static int[] tiles(int width, int height) {
        int columns = (width + GLYPH_LIMIT - 1) / GLYPH_LIMIT, rows = (height + GLYPH_LIMIT - 1) / GLYPH_LIMIT;
        return new int[]{columns, rows, (width + columns - 1) / columns, (height + rows - 1) / rows};
    }

    /**
     * Every PNG under {@code directory}, keyed by its slash-separated relative path; a missing directory has none.
     * CraftEngine sources come from {@code plugins/CraftEngine/resources}, beside this plugin's folder; themes from
     * {@code themes.yml} and CraftEngine picture characters from {@link #CODES} beside {@code images/}.
     */
    static ImageCatalog scan(Path directory) throws IOException {
        Path folder = directory.toAbsolutePath().getParent();
        Path plugins = folder == null ? null : folder.getParent();
        var craftEngine = plugins == null ? null : new CraftEngineImages(plugins.resolve("CraftEngine/resources"));
        Themes themes = Themes.load(directory.toAbsolutePath().resolveSibling("themes.yml"));
        Map<String, Image> images = new TreeMap<>();
        if (Files.isDirectory(directory)) {
            Set<String> paths = new HashSet<>();
            record Picture(String source, Path file, int width, int height, int[][] actual) {
                String tile(int row, int col) { return source + "#" + row + "," + col; }
            }
            List<Picture> pictures = new ArrayList<>();
            List<String> keys = new ArrayList<>();
            List<Path> files;
            try (var walk = Files.walk(directory)) {
                files = walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".png")).sorted().toList();
            }
            for (Path file : files) {
                String source = directory.relativize(file).toString().replace('\\', '/');
                BufferedImage image = ImageIO.read(file.toFile());
                if (image == null) throw new IOException(Messages.tr("image-catalog.007", source));
                int width = image.getWidth(), height = image.getHeight();
                if (width < 1 || height < 1 || width > 1024 || height > 1024)
                    throw new IOException(Messages.tr("image-catalog.006", source));
                String path = path(source);
                if (!paths.add(path)) throw new IOException(Messages.tr("image-catalog.005", source));
                int[] grid = tiles(width, height);
                int[][] actual = new int[grid[1]][grid[0]];
                Picture picture = new Picture(source, file, width, height, actual);
                pictures.add(picture);
                for (int r = 0; r < grid[1]; r++)
                    for (int c = 0; c < grid[0]; c++) {
                        keys.add(picture.tile(r, c));
                        int x = c * grid[2], y = r * grid[3];
                        actual[r][c] = actualWidth(image, x, y, Math.min(grid[2], width - x), Math.min(grid[3], height - y));
                    }
            }
            // First scan preserves the original sorted-file, row-major numbering; later scans only append.
            Codes tiles = new Codes(folder.resolve(IMAGE_CODES), FIRST_GLYPH, SPACES - 1);
            tiles.assign(keys);
            for (Picture picture : pictures) {
                int[] grid = tiles(picture.width, picture.height);
                int[][] codes = new int[grid[1]][grid[0]];
                for (int r = 0; r < grid[1]; r++)
                    for (int c = 0; c < grid[0]; c++) codes[r][c] = tiles.get(picture.tile(r, c));
                images.put(picture.source, new Image(picture.source, "", picture.width, picture.height, picture.file, "",
                    characters(codes, picture.actual, grid[2], picture.width), 0xFFFFFF));
            }
        }
        Codes codes = null;
        if (craftEngine != null) {
            codes = new Codes(folder.resolve(CODES), FIRST_SPRITE, LAST_SPRITE);
            Set<String> textures = new TreeSet<>();
            for (var sprite : craftEngine.items().sprites()) textures.add(sprite.texture());
            codes.assign(textures);
        }
        return new ImageCatalog(images, craftEngine, themes, codes);
    }

    static boolean dynamic(String source) { return source.indexOf('{') >= 0; }

    /** A PNG path relative to {@code images/}, a CraftEngine texture or a vanilla item/block texture. */
    Image resolve(String source) {
        Image image = images.get(source);
        if (image != null) return image;
        if (source.startsWith(CraftEngineImages.PREFIX)) {
            String texture = craftEngine().texture(source);
            var sprite = craftEngine().items().texture(texture);
            if (sprite == null)
                throw new IllegalArgumentException(Messages.tr("image-catalog.008", GLYPH_LIMIT, GLYPH_LIMIT, source));
            try { codes.assign(List.of(texture)); }
            catch (IOException error) { throw new IllegalArgumentException(error.getMessage(), error); }
            return picture(sprite, source);
        }
        if (VANILLA_SOURCE.matcher(source).matches()) {
            String texture = source.substring("minecraft:".length());
            return new Image(source, VANILLA + texture, VANILLA_SIZE, VANILLA_SIZE, null, source, "", 0xFFFFFF);
        }
        throw new IllegalArgumentException(Messages.tr("image-catalog.003", source));
    }

    /** The picture of a CraftEngine item drawn flat (by client item model or CE item ID); null when it has none. */
    Image sprite(String model) {
        if (craftEngine == null || model.isEmpty()) return null;
        return picture(craftEngine.items().sprite(model), model);
    }

    /** The client item model to draw for {@code value}: a CE item ID's own model, anything else unchanged. */
    String model(String value) {
        if (craftEngine == null || value.isEmpty()) return value;
        String model = craftEngine.items().model(value);
        return model == null ? value : model;
    }

    private Image picture(CraftEngineItems.Sprite sprite, String source) {
        if (sprite == null || codes == null) return null;
        Integer code = codes.get(sprite.texture());
        if (code == null) return null;
        String characters = characters(new int[][]{{code}}, new int[][]{{sprite.actual()}}, sprite.width(), sprite.width());
        return new Image(source, "", sprite.width(), sprite.height(), sprite.file(), sprite.texture(), characters, sprite.color());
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

    /** A local catalog PNG, never an external texture even if backed by a file. */
    Image local(String source) { return images.get(source); }

    Collection<Image> all() { return images.values(); }

    /**
     * Writes the font of every catalog image (copied, padded to whole tiles) and flat CraftEngine texture (referenced
     * in place), plus the flat models of the vanilla textures the compiled pages use.
     */
    void write(Path pack, Collection<String> usedModels) throws IOException {
        List<Object> providers = new ArrayList<>();
        Map<String, Integer> spaces = new TreeMap<>();
        for (Image image : images.values()) {
            int[] grid = tiles(image.width, image.height);
            int columns = grid[0], rows = grid[1], cellWidth = grid[2], cellHeight = grid[3];
            Path glyph = pack.resolve("assets/lumamenu/textures/font/image/" + path(image.source) + ".png");
            Files.createDirectories(glyph.getParent());
            if (columns == 1 && rows == 1) Files.copy(image.file, glyph, StandardCopyOption.REPLACE_EXISTING);
            else {
                BufferedImage source = ImageIO.read(image.file.toFile());
                BufferedImage padded = new BufferedImage(columns * cellWidth, rows * cellHeight, BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < image.height; y++)
                    for (int x = 0; x < image.width; x++) padded.setRGB(x, y, source.getRGB(x, y));
                if (!ImageIO.write(padded, "png", glyph.toFile())) throw new IOException(Messages.tr("image-catalog.001"));
            }
            int[] chars = image.characters.codePoints().filter(c -> c < SPACES).toArray();
            for (int r = 0; r < rows; r++) {
                List<String> grid2 = new ArrayList<>();
                for (int row = 0; row < rows; row++) {
                    StringBuilder line = new StringBuilder();
                    for (int c = 0; c < columns; c++) line.appendCodePoint(row == r ? chars[r * columns + c] : 0);
                    grid2.add(line.toString());
                }
                providers.add(bitmap("lumamenu:font/image/" + path(image.source) + ".png", 2 * cellHeight,
                    image.top() - 2 - 2 * cellHeight * r, grid2));
            }
            image.characters.codePoints().filter(c -> c >= SPACES).forEach(c -> spaces.put(Character.toString(c), c - SPACES - SPACE_RANGE));
        }
        if (codes != null) {
            // Every listed texture CE still has, so variable icons of any flat item find their character.
            for (var entry : new TreeMap<>(codes.all()).entrySet()) {
                var sprite = craftEngine.items().texture(entry.getKey());
                if (sprite == null) continue;
                int code = entry.getValue();
                List<String> grid = new ArrayList<>();
                for (int r = 0; r < sprite.rows(); r++) {
                    StringBuilder line = new StringBuilder();
                    for (int c = 0; c < sprite.columns(); c++) line.appendCodePoint(r == 0 && c == 0 ? code : 0);
                    grid.add(line.toString());
                }
                String texture = sprite.texture();
                providers.add(bitmap(texture + ".png", 2 * sprite.height(), sprite.height() - 2, grid));
                int completion = 2 * sprite.width() + 2 - (2 * sprite.actual() + 1);
                spaces.put(Character.toString(space(completion)), completion);
            }
        }
        if (!providers.isEmpty()) {
            providers.addFirst(Map.of("type", "space", "advances", spaces));
            write(pack, "assets/lumamenu/font/images.json", new com.google.gson.Gson().toJson(Map.of("providers", providers)));
        }
        Map<String, Image> gridImages = new HashMap<>();
        for (Image image : images.values()) gridImages.put(path(image.source()), image);
        for (String model : new TreeSet<>(usedModels)) {
            if (model.startsWith(VANILLA)) model(pack, resolve("minecraft:" + model.substring(VANILLA.length())));
            else GridBatch.write(pack, model, gridImages);
        }
        BlockIcons.write(pack, BlockIcons.current());
    }

    private static Map<String, Object> bitmap(String file, int height, int ascent, List<String> chars) {
        Map<String, Object> provider = new LinkedHashMap<>();
        provider.put("type", "bitmap");
        provider.put("file", file);
        provider.put("height", height);
        provider.put("ascent", ascent);
        provider.put("chars", chars);
        return provider;
    }

    private static void model(Path pack, Image image) throws IOException {
        String path = image.model.substring(MODEL_PREFIX.length());
        String face = "{\"texture\":\"#image\",\"uv\":[0,0,16,16],\"tintindex\":0}";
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

    /** 26.3 {@code BitmapProvider.getActualGlyphWidth}: trailing fully transparent columns do not advance. */
    static int actualWidth(BufferedImage image, int x0, int y0, int width, int height) {
        for (int x = width - 1; x >= 0; x--)
            for (int y = 0; y < height; y++)
                if ((image.getRGB(x0 + x, y0 + y) >>> 24) != 0) return x + 1;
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

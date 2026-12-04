package dev.lumamenu;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;

/**
 * Item icons in text: every item of the server (vanilla, and CraftEngine items placing blocks) built in GUI text
 * from the real faces of its model, as the 26.3 inventory shows it. Each face is a text {@code object} component
 * showing the face's texture from {@link #ATLAS}; {@code text.vsh} moves the four corners of that sprite to where the
 * face appears and samples its texture. The cached face_data texture contains numerical records, not item pictures;
 * the atlas stitcher loads the material sprites directly from the active pack, under sprite IDs of LumaMenu's own
 * ({@link #sprite}) so that no ID is defined in two atlases, and face_data sits in the same atlas. Only GUI text runs that
 * shader: lore, chat and Dialog text, not text displays in the world. For menu text displays an item's faces are also
 * kept as plain sprites with the affine map of each ({@link Icon#flat}, drawn by {@link ItemFaces}).
 * <p>
 * A face is passed to the shader as: a run of {@link #FONT} spaces moving the glyph {@code (face % PAGE + 33)·2000} pixels left
 * (the shader reads the face number from how far left it is, and moves it back), the sprite in colour
 * {@link #HIDDEN} (hidden) with the shadow's RGB carrying {@link #payload} (the shadow is what is drawn), then spaces
 * undoing the move and the sprite's 8-pixel advance. The face table is built from the client jar (downloaded from
 * Mojang once, or a configured file) with CraftEngine's packs over it and cached in {@code cache/block-icons/}: when no
 * input changed ({@link #fingerprint}) the saved table is used as is; otherwise only the items whose files changed are
 * built again. A face keeps its number while any item uses it, so text already sent keeps its shape. The table is cached as numerical texels, not rendered icons.
 */
final class BlockIcons {
    /** Bumped whenever the faces change, so every cached item is built again. */
    static final String GENERATOR = "9";
    static final net.kyori.adventure.key.Key FONT = ResourceNamespace.key("item_faces");
    static final String ATLAS = "minecraft:map_decorations";

    /**
     * The sprite ID under which texture {@code texture} is added to {@link #ATLAS}: a name of LumaMenu's own, since 26.3
     * warns about (and will reject) a sprite ID that another atlas (blocks, items) already defines.
     */
    static String sprite(String texture) {
        if (texture.equals("minecraft:missingno")) return texture;
        return ResourceNamespace.id(spritePath(texture));
    }
    static String spritePath(String texture) { return "sprite/" + IconAssets.key(texture).replace(':', '/'); }
    static final int PAGE = 2048, PAGES = 64, LIMIT = PAGE * PAGES;
    /** Space characters of {@link #FONT}: {@code SHIFT + bit} moves -(2000 &lt;&lt; bit), {@code SHIFT + 14 + bit} back. */
    static final int SHIFT = 0xF1000, BACK = 0xF1020, ADVANCES = 0xF1100, MAX_ADVANCE = 256;
    /** Main-glyph colour of a face (hidden by the shader); the shadow carries the payload. Its top bit is clear. */
    static final String HIDDEN = "#3eef02";
    /** Largest icon size and offset range of {@link Icon#component}, as {@link #payload} can carry them. */
    static final int MAX_SIZE = 128, MIN_Y = -512, MAX_Y = 511;
    private static final Set<String> BLOCK_BEHAVIORS = Set.of("block_item", "wall_block_item",
        "liquid_collision_block_item", "double_high_block_item");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /** One face of an item: the sprite it shows and its row in the face table. */
    record Part(String atlas, String sprite, int face) {}

    /**
     * An item's faces in drawing order; {@code flat}: the same faces as TextDisplay sprites ({@link IconFaces.Flat}),
     * null when one of them cannot be drawn that way or the item follows the world ({@link IconModels#live}).
     */
    record Icon(List<Part> parts, List<IconFaces.Flat> flat) {
        Icon(List<Part> parts) { this(parts, null); }
        /**
         * The icon as GUI text: {@code size} pixels square, its top {@code y} pixels below where a sprite glyph's top
         * would be, followed by a space so that it advances {@code size + 2} in all.
         */
        Component component(int size, int y) {
            if (size < 1 || size > MAX_SIZE || y < MIN_Y || y > MAX_Y) throw new IllegalArgumentException("icon size/offset");
            String font = FONT.asString();
            JsonArray extra = new JsonArray();
            for (Part part : parts) {
                extra.add(text(shift(part.face(), false), font));
                JsonObject sprite = new JsonObject();
                sprite.addProperty("type", "object");
                sprite.addProperty("atlas", part.atlas());
                sprite.addProperty("sprite", part.atlas().equals(ATLAS) ? sprite(part.sprite()) : part.sprite());
                sprite.addProperty("color", HIDDEN);
                sprite.addProperty("shadow_color", 0xFF000000 | payload(size, y) | part.face() / PAGE << 17);
                extra.add(sprite);
                extra.add(text(shift(part.face(), true) + Character.toString(BACK), font));
            }
            StringBuilder advance = new StringBuilder();
            for (int left = size + 2; left > 0; left -= MAX_ADVANCE) advance.appendCodePoint(ADVANCES + Math.min(left, MAX_ADVANCE));
            extra.add(text(advance.toString(), font));
            JsonObject root = new JsonObject();
            root.addProperty("text", "");
            root.add("extra", extra);
            return GsonComponentSerializer.gson().deserialize(root.toString());
        }

        private static JsonObject text(String text, String font) {
            JsonObject object = new JsonObject();
            object.addProperty("text", text);
            object.addProperty("font", font);
            return object;
        }
    }

    /**
     * Shadow RGB of a face: marker bit, page number (6 bits, added by the caller at bit 17), size - 1 (7 bits),
     * y + 512 (10 bits). Only RGB carries it: 26.3 {@code Font} multiplies the shadow's alpha by the text's (chat lines
     * fading in and out), so the alpha stays 255 and the shader takes the text's opacity from it.
     */
    static int payload(int size, int y) { return 1 << 23 | (size - 1) << 10 | (y - MIN_Y); }

    /** The spaces moving a face glyph left by {@code (face % PAGE + 33)·2000} pixels, or back. */
    static String shift(int face, boolean back) {
        int value = face % PAGE + 33;
        StringBuilder text = new StringBuilder();
        for (int bit = 0; bit < 14; bit++) if ((value & 1 << bit) != 0) text.appendCodePoint(SHIFT + bit + (back ? 14 : 0));
        return text.toString();
    }

    /** Items by client item model ID (and CraftEngine item ID), the face table and atlas additions, and their hash. */
    record State(Map<String, Icon> icons, List<double[]> faces, Set<String> additions, String hash, byte[] geometry) {
        static final State EMPTY = new State(Map.of(), List.of(), Set.of(), "", new byte[0]);
    }

    private static volatile State current = State.EMPTY;
    static State current() { return current; }
    static void use(State state) { current = state == null ? State.EMPTY : state; }

    /** The icon of an item (client item model, vanilla item or CraftEngine item ID); null when it has none. */
    static Icon icon(String item) {
        if (item == null || item.isEmpty()) return null;
        return current.icons().get(IconAssets.key(item));
    }

    private final Path cache, craftEngine;
    private final String version;
    private final Consumer<String> log;

    BlockIcons(Path dataFolder, String version, Consumer<String> log) {
        this.cache = dataFolder.resolve("cache/block-icons");
        Path plugins = dataFolder.toAbsolutePath().getParent();
        this.craftEngine = plugins == null ? null : plugins.resolve("CraftEngine/resources");
        this.version = version;
        this.log = log;
    }

    /** The saved icons when nothing they come from changed; null when they must be built ({@link #generate}). */
    State cached(Path configuredJar, Collection<String> vanilla) throws IOException {
        JsonObject index = index();
        if (index == null || !GENERATOR.equals(IconModels.string(index, "generator", ""))) return null;
        Path jar = configuredJar != null ? configuredJar : cache.resolve("client-" + version + ".jar");
        if (!Files.isRegularFile(jar)) return null;
        if (!fingerprint(jar, vanilla).equals(IconModels.string(index, "fingerprint", ""))) return null;
        return state(index);
    }

    /** Builds the items that changed (all of them the first time), saves the table and returns the new set. */
    State generate(Path configuredJar, Collection<String> vanilla) throws IOException {
        Files.createDirectories(cache);
        try (FileChannel channel = FileChannel.open(cache.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            // Another server sharing the folder may have built them meanwhile.
            State ready = cached(configuredJar, vanilla);
            if (ready != null) return ready;
            long start = System.nanoTime();
            Path jar = configuredJar != null ? configuredJar : download();
            String fingerprint = fingerprint(jar, vanilla);
            JsonObject previous = index();
            boolean same = previous != null && GENERATOR.equals(IconModels.string(previous, "generator", ""));
            JsonObject before = same && previous.get("items") instanceof JsonObject items ? items : new JsonObject();
            List<double[]> saved = new ArrayList<>();
            if (same && previous.get("faces") instanceof JsonArray records)
                for (JsonElement record : records) saved.add(GSON.fromJson(record, double[].class));
            // Item → its faces as (atlas, sprite, record), in drawing order; numbered once all are known.
            Map<String, List<Drawn>> built = new LinkedHashMap<>();
            Map<String, JsonElement> flats = new HashMap<>();
            Map<String, String> hashes = new HashMap<>();
            Set<List<Double>> used = new HashSet<>();
            JsonObject omitted = new JsonObject();
            int made = 0, reused = 0, failed = 0, large = 0;

            try (IconAssets assets = new IconAssets(craftEngine, jar)) {

                IconModels models = new IconModels(assets);
                Map<String, JsonObject> nodes = new TreeMap<>();
                for (String key : vanilla) nodes.put(IconAssets.key(key), null);
                nodes.putAll(craftEngineBlocks(assets));
                for (var entry : nodes.entrySet()) {
                    String key = entry.getKey();
                    int mark = assets.mark();
                    List<IconModels.Layer> layers;
                    try { layers = entry.getValue() == null ? models.item(key) : models.node(entry.getValue()); }
                    catch (RuntimeException broken) { omitted.addProperty(key, broken.getClass().getSimpleName()); failed++; continue; }
                    String hash = assets.since(mark, GENERATOR + "|" + key + "|" + entry.getValue());
                    List<Drawn> parts = kept(before.get(key), hash, saved);
                    JsonElement flat = JsonNull.INSTANCE;
                    if (parts != null) {
                        reused++;
                        if (before.get(key).getAsJsonObject().get("flat") instanceof JsonArray kept) flat = kept;
                    } else {
                        if (layers.isEmpty() || layers.stream().allMatch(l -> l.quads().isEmpty())) { omitted.addProperty(key, "no geometry"); failed++; continue; }
                        parts = new ArrayList<>();
                        List<IconFaces.Flat> drawn = models.live() ? null : new ArrayList<>();
                        for (IconFaces.Face face : IconFaces.faces(layers)) {
                            parts.add(new Drawn(ATLAS, face.sprite(), boxed(face.record())));
                            if (drawn != null) {
                                IconFaces.Flat one = IconFaces.flat(face);
                                if (one == null) drawn = null; else drawn.add(one);
                            }
                        }
                        if (drawn != null) flat = GSON.toJsonTree(drawn);
                        made++;
                    }
                    if (parts.isEmpty()) { omitted.addProperty(key, "no geometry"); failed++; continue; }
                    Set<List<Double>> fresh = new HashSet<>();
                    for (Drawn part : parts) if (!used.contains(part.record())) fresh.add(part.record());
                    if (used.size() + fresh.size() > LIMIT) { omitted.addProperty(key, "faces: " + parts.size()); large++; continue; }
                    used.addAll(fresh);
                    built.put(key, parts);
                    flats.put(key, flat);
                    hashes.put(key, hash);
                }
            }
            List<double[]> faces = allocate(saved, used);
            Map<List<Double>, Integer> slots = new HashMap<>();
            for (int slot = 0; slot < faces.size(); slot++) if (used.contains(boxed(faces.get(slot)))) slots.put(boxed(faces.get(slot)), slot);
            JsonObject items = new JsonObject();
            built.forEach((key, parts) -> {
                JsonArray saving = new JsonArray();
                for (Drawn part : parts) {
                    JsonArray entry = new JsonArray();
                    entry.add(part.atlas());
                    entry.add(part.sprite());
                    entry.add(slots.get(part.record()));
                    saving.add(entry);
                }
                JsonObject item = new JsonObject();
                item.addProperty("hash", hashes.get(key));
                item.add("parts", saving);
                item.add("flat", flats.get(key));
                items.add(key, item);
            });
            JsonObject index = new JsonObject();
            index.addProperty("generator", GENERATOR);
            index.addProperty("fingerprint", fingerprint);
            index.add("items", items);
            index.add("omitted", omitted);
            JsonObject names = new JsonObject();
            aliases.forEach((id, model) -> { if (items.has(model)) names.addProperty(id, model); });
            index.add("aliases", names);
            Set<String> additions = new TreeSet<>();
            for (List<Drawn> parts : built.values()) for (Drawn part : parts) additions.add(part.sprite());
            index.add("additions", GSON.toJsonTree(additions));
            index.add("faces", GSON.toJsonTree(faces));
            index.addProperty("geometry", Base64.getEncoder().encodeToString(geometry(faces)));
            Path indexFile = cache.resolve("index.json"), indexTemp = cache.resolve("index.json.tmp");
            Files.writeString(indexTemp, GSON.toJson(index));
            Calibration.atomicReplace(indexTemp, indexFile);
            if (large > 0) log.accept(Messages.tr("block-icons.008", large, LIMIT));
            log.accept(Messages.tr("block-icons.001", items.size(), made, reused, failed, faces.size(),
                (System.nanoTime() - start) / 1_000_000));
            return state(index);
        }
    }

    /** A face of an item being built: its sprite and its table record. */
    private record Drawn(String atlas, String sprite, List<Double> record) {}

    /** The faces saved for an item when its files did not change; null when it must be built again. */
    private static List<Drawn> kept(JsonElement saved, String hash, List<double[]> faces) {
        if (!(saved instanceof JsonObject old) || !hash.equals(IconModels.string(old, "hash", ""))
            || !(old.get("parts") instanceof JsonArray parts)) return null;
        List<Drawn> kept = new ArrayList<>();
        for (JsonElement element : parts) {
            JsonArray part = element.getAsJsonArray();
            int slot = part.get(2).getAsInt();
            if (slot < 0 || slot >= faces.size()) return null;
            kept.add(new Drawn(part.get(0).getAsString(), part.get(1).getAsString(), boxed(faces.get(slot))));
        }
        return kept;
    }

    /**
     * The face table for the records in use: a record keeps the number it had, so text already sent keeps its shape;
     * new records take freed numbers first. Unused numbers left in between hold an empty record.
     */
    static List<double[]> allocate(List<double[]> saved, Set<List<Double>> used) {
        List<double[]> slots = new ArrayList<>();
        Set<List<Double>> placed = new HashSet<>();
        for (double[] record : saved) {
            List<Double> key = boxed(record);
            slots.add(used.contains(key) && placed.add(key) ? record : null);
        }
        Iterator<List<Double>> fresh = used.stream().filter(record -> !placed.contains(record))
            .sorted(BlockIcons::compare).iterator();
        for (int slot = 0; fresh.hasNext(); slot++) {
            if (slot == slots.size()) slots.add(null);
            if (slots.get(slot) == null) slots.set(slot, unboxed(fresh.next()));
        }
        while (!slots.isEmpty() && slots.getLast() == null) slots.removeLast();
        slots.replaceAll(record -> record == null ? new double[20] : record);
        return slots;
    }

    private static int compare(List<Double> a, List<Double> b) {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
            int order = Double.compare(a.get(i), b.get(i));
            if (order != 0) return order;
        }
        return Integer.compare(a.size(), b.size());
    }

    private static double[] unboxed(List<Double> values) {
        double[] array = new double[values.size()];
        for (int i = 0; i < array.length; i++) array[i] = values.get(i);
        return array;
    }

    private static List<Double> boxed(double[] values) {
        List<Double> list = new ArrayList<>(values.length);
        for (double value : values) list.add(value);
        return list;
    }

    private JsonObject index() {
        Path file = cache.resolve("index.json");
        if (!Files.isRegularFile(file)) return null;
        try {
            JsonElement root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            return root.isJsonObject() ? root.getAsJsonObject() : null;
        } catch (IOException | RuntimeException unreadable) { return null; }
    }

    private static State state(JsonObject index) {
        Map<String, Icon> icons = new HashMap<>();
        if (index.get("items") instanceof JsonObject items)
            for (var entry : items.entrySet()) {
                List<Part> parts = new ArrayList<>();
                for (JsonElement element : entry.getValue().getAsJsonObject().getAsJsonArray("parts")) {
                    JsonArray part = element.getAsJsonArray();
                    parts.add(new Part(part.get(0).getAsString(), part.get(1).getAsString(), part.get(2).getAsInt()));
                }
                List<IconFaces.Flat> flat = null;
                if (entry.getValue().getAsJsonObject().get("flat") instanceof JsonArray drawn)
                    flat = List.of(GSON.fromJson(drawn, IconFaces.Flat[].class));
                icons.put(entry.getKey(), new Icon(List.copyOf(parts), flat));
            }
        if (index.get("aliases") instanceof JsonObject names)
            for (var entry : names.entrySet()) {
                Icon icon = icons.get(entry.getValue().getAsString());
                if (icon != null) icons.putIfAbsent(entry.getKey(), icon);
            }
        List<double[]> faces = new ArrayList<>();
        if (index.get("faces") instanceof JsonArray saved) for (JsonElement record : saved) faces.add(GSON.fromJson(record, double[].class));
        Set<String> additions = new TreeSet<>();
        if (index.get("additions") instanceof JsonArray added) for (JsonElement sprite : added) additions.add(sprite.getAsString());
        return new State(Map.copyOf(icons), List.copyOf(faces), Set.copyOf(additions), IconModels.string(index, "fingerprint", ""), Base64.getDecoder().decode(index.get("geometry").getAsString()));
    }

    /**
     * What the icons depend on: the drawing rules, the client jar (path, size, time), the block list and every
     * CraftEngine pack and configuration file (path, size, time).
     */
    String fingerprint(Path jar, Collection<String> vanilla) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            Consumer<String> add = text -> { digest.update(text.getBytes(StandardCharsets.UTF_8)); digest.update((byte) 0); };
            add.accept(GENERATOR);
            BasicFileAttributes client = Files.readAttributes(jar, BasicFileAttributes.class);
            add.accept(jar.toAbsolutePath() + "|" + client.size() + "|" + client.lastModifiedTime().toMillis());
            for (String key : new TreeSet<>(vanilla)) add.accept(key);
            if (craftEngine != null && Files.isDirectory(craftEngine)) {
                List<String> files = new ArrayList<>();
                Files.walkFileTree(craftEngine, EnumSet.of(FileVisitOption.FOLLOW_LINKS), 32, new SimpleFileVisitor<>() {
                    @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                        String path = craftEngine.relativize(file).toString().replace('\\', '/');
                        if (path.contains("/resourcepack/assets/") || path.contains("/configuration/"))
                            files.add(path + "|" + attributes.size() + "|" + attributes.lastModifiedTime().toMillis());
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFileFailed(Path file, IOException error) { return FileVisitResult.CONTINUE; }
                });
                Collections.sort(files);
                files.forEach(add);
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 16);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /**
     * CraftEngine items that place blocks, by client item model: their {@code model} section in the vanilla item model
     * shape ({@code generation} becomes a synthesized model at {@code path}).
     */
    private final Map<String, String> aliases = new TreeMap<>();

    private Map<String, JsonObject> craftEngineBlocks(IconAssets assets) {
        Map<String, JsonObject> nodes = new TreeMap<>();
        aliases.clear();
        if (craftEngine == null || !Files.isDirectory(craftEngine)) return nodes;
        CraftEngineItems items = CraftEngineItems.load(craftEngine);
        for (Object block : items.blockSections()) registerModels(GSON.toJsonTree(block), assets);
        for (var entry : items.sections().entrySet()) {
            if (!placesBlock(entry.getValue().get("behavior"))) continue;
            registerModels(GSON.toJsonTree(entry.getValue().get("behavior")), assets);
            String model = items.model(entry.getKey());
            JsonElement section = GSON.toJsonTree(entry.getValue().get("model"));
            JsonObject node = node(section, assets);
            if (model != null && node != null) {
                nodes.put(IconAssets.key(model), node);
                aliases.put(entry.getKey(), IconAssets.key(model));
            }
        }
        return nodes;
    }

    private static void registerModels(JsonElement element, IconAssets assets) {
        if (element instanceof JsonObject object) {
            if (object.get("path") instanceof com.google.gson.JsonPrimitive path && path.isString()
                && object.get("generation") instanceof JsonObject generation) assets.generate(path.getAsString(), generation);
            for (var entry : object.entrySet()) registerModels(entry.getValue(), assets);
        } else if (element instanceof JsonArray array) {
            for (JsonElement child : array) registerModels(child, assets);
        }
    }

    private static boolean placesBlock(Object behavior) {
        if (behavior instanceof List<?> list) {
            for (Object each : list) if (placesBlock(each)) return true;
            return false;
        }
        if (!(behavior instanceof Map<?, ?> map) || map.get("type") == null) return false;
        String type = String.valueOf(map.get("type"));
        return BLOCK_BEHAVIORS.contains(type.substring(type.indexOf(':') + 1));
    }

    /** A CraftEngine model section as a vanilla item model node; null when it is not one. */
    private static JsonObject node(JsonElement section, IconAssets assets) {
        if (section == null || section.isJsonNull()) return null;
        if (section.isJsonPrimitive()) {
            JsonObject node = new JsonObject();
            node.addProperty("type", "minecraft:model");
            node.addProperty("model", section.getAsString());
            return node;
        }
        if (!section.isJsonObject()) return null;
        JsonObject source = section.getAsJsonObject(), node = new JsonObject();
        for (var entry : source.entrySet()) {
            String key = entry.getKey().replace('-', '_');
            JsonElement value = entry.getValue();
            switch (key) {
                case "generation" -> { }
                case "path" -> node.add("model", value);
                case "on_true", "on_false", "fallback" -> { JsonObject child = node(value, assets); if (child != null) node.add(key, child); }
                case "models" -> {
                    JsonArray models = new JsonArray();
                    if (value.isJsonArray()) for (JsonElement child : value.getAsJsonArray()) { JsonObject converted = node(child, assets); if (converted != null) models.add(converted); }
                    node.add("models", models);
                }
                case "cases", "entries" -> {
                    JsonArray cases = new JsonArray();
                    if (value.isJsonArray()) for (JsonElement option : value.getAsJsonArray())
                        if (option.isJsonObject()) {
                            JsonObject copy = option.getAsJsonObject().deepCopy();
                            JsonObject converted = node(copy.get("model"), assets);
                            if (converted != null) copy.add("model", converted);
                            cases.add(copy);
                        }
                    node.add(key, cases);
                }
                default -> node.add(key, value);
            }
        }
        if (!node.has("type")) node.addProperty("type", "minecraft:model");
        if (source.get("generation") instanceof JsonObject generation && node.has("model")) {
            JsonObject model = new JsonObject();
            for (var entry : generation.entrySet()) model.add(entry.getKey().replace('-', '_'), entry.getValue());
            assets.generate(node.get("model").getAsString(), model);
        }
        return node;
    }

    // ---- client jar ----------------------------------------------------------------------------------------------

    private static final String MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";

    /** {@code cache/block-icons/client-<version>.jar}, downloaded from Mojang (SHA-1 checked) when missing. */
    private Path download() throws IOException {
        Path jar = cache.resolve("client-" + version + ".jar");
        if (Files.isRegularFile(jar)) return jar;
        log.accept(Messages.tr("block-icons.002", version));
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NORMAL).build();
        JsonObject manifest = JsonParser.parseString(get(http, MANIFEST)).getAsJsonObject();
        String url = null;
        for (JsonElement entry : manifest.getAsJsonArray("versions"))
            if (entry.getAsJsonObject().get("id").getAsString().equals(version)) url = entry.getAsJsonObject().get("url").getAsString();
        if (url == null) throw new IOException(Messages.tr("block-icons.003", version));
        JsonObject client = JsonParser.parseString(get(http, url)).getAsJsonObject().getAsJsonObject("downloads").getAsJsonObject("client");
        String sha1 = client.get("sha1").getAsString();
        Path temp = cache.resolve("client-" + version + ".jar.part");
        try {
            HttpResponse<InputStream> response = http.send(HttpRequest.newBuilder(URI.create(client.get("url").getAsString()))
                .timeout(Duration.ofMinutes(10)).build(), HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) throw new IOException(Messages.tr("block-icons.004", response.statusCode()));
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            try (InputStream input = response.body(); var output = Files.newOutputStream(temp)) {
                byte[] buffer = new byte[1 << 16];
                for (int read; (read = input.read(buffer)) > 0; ) { digest.update(buffer, 0, read); output.write(buffer, 0, read); }
            }
            if (!HexFormat.of().formatHex(digest.digest()).equals(sha1)) throw new IOException(Messages.tr("block-icons.005"));
            Calibration.atomicReplace(temp, jar);
            return jar;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } finally { Files.deleteIfExists(temp); }
    }

    private static String get(HttpClient http, String url) throws IOException {
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).build(),
                HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IOException(Messages.tr("block-icons.004", response.statusCode()));
            return response.body();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }

    // ---- pack ----------------------------------------------------------------------------------------------------

    /**
     * Writes the face-count include (even for an empty catalog), the numerical data texture, the
     * spaces font and the textures added to {@link #ATLAS}, each under its own {@link #sprite} ID.
     */
    static void write(Path pack, State state) throws IOException {
        Path table = pack.resolve("assets/lumamenu/shaders/include/item_faces.glsl");
        Files.createDirectories(table.getParent());
        Files.writeString(table, "#define LUMA_FACES " + state.faces().size() + "\n");
        Map<String, Integer> spaces = new TreeMap<>();
        for (int bit = 0; bit < 14; bit++) {
            spaces.put(Character.toString(SHIFT + bit), -(2000 << bit));
            spaces.put(Character.toString(SHIFT + 14 + bit), 2000 << bit);
        }
        spaces.put(Character.toString(BACK), -8);
        for (int advance = 1; advance <= MAX_ADVANCE; advance++) spaces.put(Character.toString(ADVANCES + advance), advance);
        Path font = pack.resolve("assets/lumamenu/font/item_faces.json");
        Files.createDirectories(font.getParent());
        Files.writeString(font, GSON.toJson(Map.of("providers", List.of(Map.of("type", "space", "advances", spaces)))));
        if (!state.additions().isEmpty()) {
            List<Map<String, String>> sources = new ArrayList<>();
            for (String sprite : new TreeSet<>(state.additions()))
                if (!sprite.equals("minecraft:missingno"))
                    sources.add(Map.of("type", "minecraft:single", "resource", sprite, "sprite", "lumamenu:" + spritePath(sprite)));
            sources.add(Map.of("type", "minecraft:single", "resource", "lumamenu:face_data"));
            // Partial texture regions drawn by TextDisplay faces: cut out of the loaded texture (its first frame).
            Map<String, Map<String, Object>> cuts = new TreeMap<>();
            for (Icon icon : state.icons().values()) if (icon.flat() != null) for (IconFaces.Flat face : icon.flat()) {
                if (face.crop() == null) continue;
                var cut = cuts.computeIfAbsent(face.sprite(), sprite -> {
                    Map<String, Object> source = new LinkedHashMap<>();
                    source.put("type", "minecraft:unstitch");
                    source.put("resource", sprite);
                    source.put("divisor_x", face.sheetWidth());
                    source.put("divisor_y", face.sheetHeight());
                    source.put("regions", new TreeMap<String, Map<String, Object>>());
                    return source;
                });
                @SuppressWarnings("unchecked") var regions = (Map<String, Map<String, Object>>) cut.get("regions");
                int[] c = face.crop();
                regions.putIfAbsent(face.cropPath(), Map.of("sprite", "lumamenu:" + face.cropPath(),
                    "x", c[0], "y", c[1], "width", c[2], "height", c[3]));
            }
            for (var cut : cuts.values()) {
                @SuppressWarnings("unchecked") var regions = (Map<String, Map<String, Object>>) cut.get("regions");
                cut.put("regions", List.copyOf(regions.values()));
            }
            List<Object> all = new ArrayList<>(sources);
            all.addAll(cuts.values());
            Path image = pack.resolve("assets/lumamenu/textures/face_data.png");
            Files.createDirectories(image.getParent());
            Files.write(image, state.geometry());
            Path atlas = pack.resolve("assets/minecraft/atlases/map_decorations.json");
            Files.createDirectories(atlas.getParent());
            Files.writeString(atlas, GSON.toJson(Map.of("sources", all)));
        }
    }

    static byte[] geometry(List<double[]> faces) throws IOException {
        if (faces.isEmpty()) return new byte[0];
        int width = 512, header = 128;
        var image = new java.awt.image.BufferedImage(width, header + (faces.size() * 20 + width - 1) / width,
            java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < header; y++) for (int x = 0; x < header; x++)
            image.setRGB(x, y, 0xda0000 | x << 8 | y);
        image.setRGB(header, 0, 0x38bb67);
        int pixel = 0;
        for (double[] face : faces) for (double value : face) {
            image.setRGB(pixel % width, header + pixel / width, Float.floatToIntBits((float) value) >>> 8);
            pixel++;
        }
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }
}

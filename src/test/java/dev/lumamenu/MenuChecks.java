package dev.lumamenu;

import com.github.retrooper.packetevents.*;
import com.github.retrooper.packetevents.manager.server.*;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import com.google.gson.*;
import net.kyori.adventure.text.*;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.key.Key;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.zip.ZipFile;

/** Real YAML, cache/calibration files, pack assets and packet codecs.
 * Only Bukkit players/plugins, Dialog transport and network writes are substituted.
 */
public final class MenuChecks {
    private static int checks;
    private static Path root;
    private static final Calibration.Mapping MAPPING = new Calibration.Mapping(200, 200, 226, 90);

    /** Item icons in text: the face glyph run, its payload, numbering kept across rebuilds and the shader table. */
    private static void itemIcons() throws Exception {
        BlockIcons.Icon icon = new BlockIcons.Icon(List.of(new BlockIcons.Part("minecraft:blocks", "minecraft:block/stone", 0),
            new BlockIcons.Part("minecraft:chests", "minecraft:entity/chest/normal", 4062)));
        JsonObject json = JsonParser.parseString(GsonComponentSerializer.gson().serialize(icon.component(16, -3))).getAsJsonObject();
        JsonArray extra = json.getAsJsonArray("extra");
        check(extra.size() == 7, "item icon: three components per face and a closing space");
        var own = JsonParser.parseString(GsonComponentSerializer.gson().serialize(new BlockIcons.Icon(List.of(
            new BlockIcons.Part(BlockIcons.ATLAS, "minecraft:block/stone", 0))).component(16, 0))).getAsJsonObject()
            .getAsJsonArray("extra").get(1).getAsJsonObject();
        check(own.get("atlas").getAsString().equals(BlockIcons.ATLAS)
                && own.get("sprite").getAsString().equals(BlockIcons.sprite("minecraft:block/stone")),
            "item icon: a face in the icon atlas shows its own sprite ID, not the blocks atlas one");
        Path pack = root.resolve("item-icons");
        BlockIcons.write(pack, new BlockIcons.State(Map.of(), List.of(new double[20]), Set.of("minecraft:entity/bed/red"), "", BlockIcons.geometry(List.of(new double[20]))));
        JsonObject advances = JsonParser.parseString(Files.readString(pack.resolve("assets/lumamenu/font/item_faces.json")))
            .getAsJsonObject().getAsJsonArray("providers").get(0).getAsJsonObject().getAsJsonObject("advances");
        int pen = 0;
        int[] faces = {0, 4062};
        for (int part = 0; part < 2; part++) {
            JsonObject move = extra.get(part * 3).getAsJsonObject(), sprite = extra.get(part * 3 + 1).getAsJsonObject(),
                back = extra.get(part * 3 + 2).getAsJsonObject();
            check(move.get("font").getAsString().equals(BlockIcons.FONT.asString()), "item icon: spaces in the icon font");
            int start = pen;
            for (int cp : move.get("text").getAsString().codePoints().toArray()) pen += advances.get(Character.toString(cp)).getAsInt();
            check(start - pen == (faces[part] % BlockIcons.PAGE + 33) * 2000, "item icon: face " + faces[part] + " moved (face + 33)*2000 left");
            check(sprite.has("sprite") && sprite.get("color").getAsString().equalsIgnoreCase(BlockIcons.HIDDEN),
                "item icon: hidden object sprite");
            check(part == 0 ? !sprite.has("atlas") || sprite.get("atlas").getAsString().equals("minecraft:blocks")
                : sprite.get("atlas").getAsString().equals("minecraft:chests"), "item icon: sprite keeps its atlas");
            int payload = sprite.get("shadow_color").getAsInt();
            check(payload >>> 24 == 0xFF && (payload >> 23 & 1) == 1 && (payload >> 17 & 63) == faces[part] / BlockIcons.PAGE
                    && (payload >> 10 & 127) == 15 && (payload & 1023) == 512 - 3,
                "item icon: payload RGB carries marker, page, size and y; alpha stays opaque for the text's fading");
            check(!String.format("#%06x", payload & 0xFFFFFF).equalsIgnoreCase(BlockIcons.HIDDEN),
                "item icon: a payload never looks like the hidden main glyph");
            pen += 8;
            for (int cp : back.get("text").getAsString().codePoints().toArray()) pen += advances.get(Character.toString(cp)).getAsInt();
            check(pen == 0, "item icon: face " + faces[part] + " leaves the pen where it started");
        }
        for (int cp : extra.get(6).getAsJsonObject().get("text").getAsString().codePoints().toArray())
            pen += advances.get(Character.toString(cp)).getAsInt();
        check(pen == 18, "item icon: advances size + 2");
        check(BlockIcons.shift(8000, false).codePoints().count() > 0 && (8000 + 33) * 2000 < 1 << 24,
            "item icon: the largest face number stays exact in floats");
        try { icon.component(0, 0); check(false, "item icon: size 0 rejected"); }
        catch (IllegalArgumentException expected) { checks++; }
        try { icon.component(BlockIcons.MAX_SIZE + 1, 0); check(false, "item icon: size above the payload rejected"); }
        catch (IllegalArgumentException expected) { checks++; }
        try { icon.component(16, BlockIcons.MAX_Y + 1); check(false, "item icon: offset above the payload rejected"); }
        catch (IllegalArgumentException expected) { checks++; }
        check(icon.component(BlockIcons.MAX_SIZE, BlockIcons.MIN_Y) != null && (BlockIcons.payload(BlockIcons.MAX_SIZE, BlockIcons.MAX_Y)
                | (BlockIcons.PAGES - 1) << 17) == 0xFFFFFF, "item icon: the largest size, offset and page fill the RGB exactly");
        check(Integer.parseInt(BlockIcons.HIDDEN.substring(1), 16) >>> 23 == 0, "item icon: the hidden colour has no marker bit");
        check(Files.readString(pack.resolve("assets/lumamenu/shaders/include/item_faces.glsl")).startsWith("#define LUMA_FACES 1\n"),
            "item icon: face table written");
        var iconAtlas = JsonParser.parseString(Files.readString(pack.resolve("assets/minecraft/atlases/map_decorations.json")))
            .getAsJsonObject().getAsJsonArray("sources");
        check(iconAtlas.asList().stream().anyMatch(e -> e.getAsJsonObject().get("resource").getAsString().equals("minecraft:entity/bed/red")
                && e.getAsJsonObject().get("sprite").getAsString().equals("lumamenu:sprite/minecraft/entity/bed/red")),
            "item icon: a face texture is added to the icon atlas under a sprite ID of its own");
        check(iconAtlas.asList().stream().allMatch(e -> e.getAsJsonObject().has("sprite")
                ? e.getAsJsonObject().get("sprite").getAsString().startsWith("lumamenu:")
                : e.getAsJsonObject().get("resource").getAsString().startsWith("lumamenu:")),
            "item icon: the icon atlas defines no sprite ID that another atlas has (26.3 duplicate sprite)");
        check(BlockIcons.sprite("minecraft:block/stone").equals(ResourceNamespace.id("sprite/minecraft/block/stone"))
                && BlockIcons.sprite("block/stone").equals(BlockIcons.sprite("minecraft:block/stone"))
                && BlockIcons.sprite("minecraft:missingno").equals("minecraft:missingno"),
            "item icon: sprite IDs follow the resource namespace");
        double[] a = record(1), b = record(2), c = record(3), d = record(4);
        List<double[]> table = BlockIcons.allocate(List.of(a, b, c), Set.of(boxed(a), boxed(c), boxed(d)));
        check(table.size() == 3 && table.get(0) == a && Arrays.equals(table.get(1), d) && table.get(2) == c,
            "item icon: kept faces keep their number, new ones take freed numbers");
        table = BlockIcons.allocate(List.of(a, b, c), Set.of(boxed(c)));
        check(table.size() == 3 && Arrays.equals(table.get(0), new double[20]) && table.get(2) == c,
            "item icon: freed numbers in between hold an empty face");
        table = BlockIcons.allocate(List.of(a, b, c), Set.of(boxed(a)));
        check(table.size() == 1, "item icon: freed numbers at the end are dropped");
        var data = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(BlockIcons.geometry(List.of(a,b,c))));
        check(Float.intBitsToFloat(data.getRGB(40,128) << 8) == 3f, "item icon: numerical face texture roundtrip");
    }

    /** A face record: corners (x, y) in the slot with the texture pixel each samples, in glyph corner order. */
    private static IconFaces.Face face(String sprite, double[][] corners, double[][] texels, int size) {
        double[][] edges = {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
        double[] record = new double[20];
        for (int i = 0; i < 4; i++) {
            record[i * 4] = corners[i][0];
            record[i * 4 + 1] = corners[i][1];
            record[i * 4 + 2] = texels[i][0] - edges[i][0] * size;
            record[i * 4 + 3] = texels[i][1] - edges[i][1] * size;
        }
        record[16] = .8; record[17] = .6; record[18] = .4; record[19] = 1;
        var image = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        return new IconFaces.Face(sprite, record, new IconAssets.Texture(sprite, image, false, size, size * 2));
    }

    /**
     * Flat items as TextDisplay faces: a generated item model is one front sprite; an item picking its model by where it
     * points or the time is live and keeps its ItemDisplay, as does an item shining by default.
     */
    private static void flatItems() throws Exception {
        Path jar = Files.createTempFile("lumamenu-items", ".jar");
        try {
            try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
                Map<String, String> files = new LinkedHashMap<>();
                files.put("assets/minecraft/items/emerald.json", "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"minecraft:item/emerald\"}}");
                files.put("assets/minecraft/items/compass.json", "{\"model\":{\"type\":\"minecraft:range_dispatch\",\"property\":\"minecraft:compass\","
                    + "\"target\":\"spawn\",\"entries\":[],\"fallback\":{\"type\":\"minecraft:model\",\"model\":\"minecraft:item/emerald\"}}}");
                files.put("assets/minecraft/models/item/generated.json", "{\"parent\":\"builtin/generated\"}");
                files.put("assets/minecraft/models/item/emerald.json", "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"minecraft:item/emerald\"}}");
                for (var file : files.entrySet()) {
                    zip.putNextEntry(new java.util.zip.ZipEntry(file.getKey()));
                    zip.write(file.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
                var image = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                for (int y = 4; y < 12; y++) for (int x = 4; x < 12; x++) image.setRGB(x, y, 0xFF22CC44);
                zip.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/textures/item/emerald.png"));
                ImageIO.write(image, "png", zip);
                zip.closeEntry();
            }
            try (var assets = new IconAssets(null, jar)) {
                var models = new IconModels(assets);
                var faces = IconFaces.faces(models.item("minecraft:emerald"));
                check(!models.live() && faces.size() == 1, "a generated item is one face: " + faces.size());
                var flat = IconFaces.flat(faces.getFirst());
                check(flat != null && flat.crop() == null && flat.shown().equals(BlockIcons.sprite("minecraft:item/emerald"))
                        && java.util.stream.IntStream.range(0, 6).allMatch(i -> Math.abs(flat.affine()[i] - new double[]{1, 0, 0, 1, 0, 0}[i]) < 1e-6),
                    "a generated item's face is its whole sprite over the slot: " + (flat == null ? null : Arrays.toString(flat.affine())));
                check(!IconFaces.faces(models.item("minecraft:compass")).isEmpty() && models.live(),
                    "an item picking its model by the compass is live");
                models.item("minecraft:emerald");
                check(!models.live(), "the live mark is per item");

                BlockIcons.use(new BlockIcons.State(Map.of("minecraft:emerald", new BlockIcons.Icon(List.of(), List.of(flat)),
                    "minecraft:nether_star", new BlockIcons.Icon(List.of(), List.of(flat))), List.of(),
                    Set.of("minecraft:item/emerald"), "flat-items-test", new byte[0]));
                var shining = ItemFaces.glint;
                ItemFaces.glint = "minecraft:nether_star"::equals;
                try {
                    var page = Layouts.parse("flat", yamlOf("""
                        format: 4
                        id: flat
                        pages:
                          flat:
                            elements:
                              gem: {item: 'minecraft:emerald', size: [16, 16], at: [100, 90]}
                              star: {item: 'minecraft:nether_star', size: [16, 16], at: [140, 90]}
                              pic: {image: 'minecraft:item/emerald', size: [16, 16], at: [180, 90]}
                              tinted: {image: 'minecraft:item/emerald', size: [16, 16], tintable: true, color: '#FF0000', at: [220, 90]}
                        """)).get("flat");
                    Map<String, Layouts.Visual> byId = new HashMap<>();
                    page.visuals().forEach(v -> byId.put(v.id(), v));
                    check(byId.containsKey("gem/face-0") && !byId.containsKey("gem") && byId.get("star").kind().equals("item"),
                        "a flat item becomes a face TextDisplay; one shining by default keeps its ItemDisplay");
                    check(byId.containsKey("pic/face-0") && !byId.containsKey("pic") && byId.get("tinted").kind().equals("image"),
                        "a plain vanilla item texture image is drawn by the item's face TextDisplay; a tinted one keeps its flat model");
                } finally {
                    ItemFaces.glint = shining;
                    BlockIcons.use(null);
                }
            }
        } finally { Files.deleteIfExists(jar); }
    }

    /**
     * Unturned blocks as TextDisplay faces: a face becomes its sprite (or a cut-out of it) under an affine map; the page
     * swaps such a block for its faces, which land exactly on the icon's parallelograms, and keeps everything else.
     */
    private static void itemFaces() throws Exception {
        String texture = "minecraft:block/bookshelf";
        var top = face(texture, new double[][]{{.5, .0625}, {.0625, .28}, {.5, .4975}, {.9375, .28}},
            new double[][]{{0, 0}, {0, 16}, {16, 16}, {16, 0}}, 16);
        var left = face(texture, new double[][]{{.0625, .28}, {.0625, .72}, {.5, .9375}, {.5, .4975}},
            new double[][]{{0, 8}, {0, 16}, {16, 16}, {16, 8}}, 16);
        var right = face(texture, new double[][]{{.5, .4975}, {.5, .9375}, {.9375, .72}, {.9375, .28}},
            new double[][]{{0, 16}, {16, 16}, {16, 0}, {0, 0}}, 16);
        var flatTop = IconFaces.flat(top);
        var flatLeft = IconFaces.flat(left);
        var flatRight = IconFaces.flat(right);
        check(flatTop != null && flatTop.crop() == null && flatTop.shown().equals(BlockIcons.sprite(texture))
                && java.util.stream.IntStream.range(0, 6).allMatch(i -> Math.abs(flatTop.affine()[i] - new double[]{.4375, .2175, -.4375, .2175, .5, .0625}[i]) < 1e-9)
                && flatTop.argb() == (0xFF << 24 | 204 << 16 | 153 << 8 | 102),
            "a whole-texture face maps the sprite square onto its parallelogram in its light: " + flatTop);
        check(flatLeft != null && Arrays.equals(flatLeft.crop(), new int[]{0, 8, 16, 8}) && flatLeft.sheetHeight() == 32
                && flatLeft.shown().equals(ResourceNamespace.id("face_crop/minecraft/block/bookshelf/0_8_16_8")),
            "a partial texture region is shown by a cut-out sprite");
        check(flatRight != null && flatRight.crop() == null, "a quarter-turned texture is still one sprite");
        check(IconFaces.flat(face(texture, new double[][]{{.1, .1}, {.1, .5}, {.5, .5}, {.5, .5}},
                new double[][]{{0, 0}, {0, 16}, {16, 16}, {16, 16}}, 16)) == null
                && IconFaces.flat(face(texture, new double[][]{{.1, .1}, {.1, .5}, {.5, .5}, {.5, .1}},
                    new double[][]{{16, 0}, {16, 16}, {0, 16}, {0, 0}}, 16)) == null
                && IconFaces.flat(face(texture, new double[][]{{.1, .1}, {.1, .5}, {.6, .5}, {.5, .1}},
                    new double[][]{{0, 0}, {0, 16}, {16, 16}, {16, 0}}, 16)) == null
                && IconFaces.flat(face(texture, new double[][]{{.1, .1}, {.1, .5}, {.5, .5}, {.5, .1}},
                    new double[][]{{0, 0}, {0, 7.5}, {16, 7.5}, {16, 0}}, 16)) == null,
            "triangles, mirrored textures, non-parallelograms and cuts off whole pixels stay with the ItemDisplay");
        for (double[] m : new double[][]{{3, 1, -2, 4}, {0, -2, 5, 0}, {1, 0, 0, 1}, {-2, 1, -1, -3}}) {
            double[] d = ItemFaces.svd(m[0], m[1], m[2], m[3]);
            double p = Math.toRadians(d[0]), t = Math.toRadians(d[3]);
            double[] r = {Math.cos(p) * d[1] * Math.cos(t) - Math.sin(p) * d[2] * Math.sin(t),
                -Math.cos(p) * d[1] * Math.sin(t) - Math.sin(p) * d[2] * Math.cos(t),
                Math.sin(p) * d[1] * Math.cos(t) + Math.cos(p) * d[2] * Math.sin(t),
                -Math.sin(p) * d[1] * Math.sin(t) + Math.cos(p) * d[2] * Math.cos(t)};
            for (int i = 0; i < 4; i++) check(Math.abs(r[i] - m[i]) < 1e-9, "2x2 decomposition rebuilds " + Arrays.toString(m));
        }
        check(ItemFaces.svd(1, 0, 0, -1) == null, "a mirroring map has no rotation-scale-rotation form");

        BlockIcons.use(new BlockIcons.State(Map.of("minecraft:bookshelf", new BlockIcons.Icon(List.of(),
            List.of(flatTop, flatLeft, flatRight))), List.of(), Set.of(texture), "faces-test", new byte[0]));
        try {
            var page = Layouts.parse("faces", yamlOf("""
                format: 4
                id: faces
                data: {dx: {type: literal, source: '3'}}
                pages:
                  faces:
                    elements:
                      shelf: {item: 'minecraft:bookshelf', size: [32, 32], at: [100, 90], click: 'callback: shelf'}
                      turned: {item: 'minecraft:bookshelf', size: [16, 16], turn: [0, 45, 0], at: [160, 90]}
                      dark: {item: 'minecraft:bookshelf', size: [16, 16], dim: true, at: [200, 90]}
                      stone: {item: 'minecraft:stone', size: [16, 16], at: [240, 90]}
                      wide: {item: 'minecraft:bookshelf', size: [16, 12], at: [280, 90]}
                      held: {item: 'minecraft:paper', model: '{dx}', size: [16, 16], at: [320, 90]}
                      g: {at: ['{dx}', 40], group: {inner: {item: 'minecraft:bookshelf', size: [16, 16], at: [0, 0]}}}
                """)).get("faces");
            Map<String, Layouts.Visual> byId = new HashMap<>();
            page.visuals().forEach(v -> byId.put(v.id(), v));
            check(byId.keySet().containsAll(List.of("shelf/face-0", "shelf/face-1", "shelf/face-2", "dark/face-0",
                    "g/inner/face-0")) && !byId.containsKey("shelf") && byId.get("turned").kind().equals("item")
                    && byId.get("stone").kind().equals("item") && byId.get("wide").kind().equals("item")
                    && byId.get("held").kind().equals("item") && byId.get("dark/face-0").dim(),
                "unturned square blocks with faces become face TextDisplays; turned, faceless, stretched and variable ones stay items");
            check(page.moves().stream().anyMatch(m -> m.visuals().containsAll(List.of("g/inner/face-0", "g/inner/face-2"))),
                "a variable position moves the faces of the block it moved");
            check(page.controls().stream().anyMatch(c -> c.id().equals("shelf") && c.box().width() == 32),
                "the block keeps its click area");
            var shelfFace = byId.get("shelf/face-0");
            check(ItemFaces.sprite(shelfFace) && DisplayRenderer.textDisplay(shelfFace) && !DisplayRenderer.dynamicGlyph(shelfFace),
                "a face is a fixed TextDisplay glyph");
            var json = JsonParser.parseString(GsonComponentSerializer.gson().serialize(
                ItemFaces.component(shelfFace, 0xCC9966))).getAsJsonObject();
            check(json.get("atlas").getAsString().equals(BlockIcons.ATLAS) && json.get("sprite").getAsString().equals(BlockIcons.sprite(texture))
                    && json.get("color").getAsString().equalsIgnoreCase("#cc9966"),
                "a face shows its atlas sprite in its light");
            var motion = Layouts.parse("faces", yamlOf("""
                format: 4
                id: faces
                pages:
                  faces:
                    motion:
                      loops: {bob: {element: shelf, at: {0: [0, 0], 10: [0, -4]}}}
                    elements:
                      shelf: {item: 'minecraft:bookshelf', size: [32, 32], at: [100, 90]}
                """)).get("faces");
            check(motion.visuals().size() == 1 && motion.visuals().getFirst().kind().equals("item"),
                "a block a loop moves keeps its ItemDisplay");

            // Where the faces land: projected back to the canvas they are the icon's parallelograms in the 32-unit box.
            var prepared = DisplayRenderer.prepare(page, MAPPING);
            JsonArray fixtures = new JsonArray();
            List<PacketWrapper<?>> sent = new ArrayList<>();
            var client = new Client();
            var renderer = displays((p, packet) -> { serialize(packet); sent.add(packet); });
            renderer.show(client.player, prepared, Map.of());
            var metadata = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
                .map(WrapperPlayServerEntityMetadata.class::cast).toList();
            IconFaces.Flat[] flats = {flatTop, flatLeft, flatRight};
            for (int n = 0; n < 3; n++) {
                int index = page.visuals().indexOf(byId.get("shelf/face-" + n));
                var p = prepared.get(index);
                double[] m = flats[n].affine();
                List<double[]> expected = new ArrayList<>();
                for (double[] st : new double[][]{{0, 0}, {1, 0}, {0, 1}, {1, 1}})
                    expected.add(new double[]{84 + 32 * (m[0] * st[0] + m[2] * st[1] + m[4]),
                        74 + 32 * (m[1] * st[0] + m[3] * st[1] + m[5])});
                var path = HitGeometry.outline(p, MAPPING).getPathIterator(null);
                double[] point = new double[6];
                Set<Integer> matched = new HashSet<>();
                boolean stray = false;
                StringBuilder seen = new StringBuilder();
                for (; !path.isDone(); path.next()) {
                    if (path.currentSegment(point) == java.awt.geom.PathIterator.SEG_CLOSE) continue;
                    seen.append(String.format(" (%.4f,%.4f)", point[0], point[1]));
                    int found = -1;
                    for (int e = 0; e < 4; e++)
                        if (Math.hypot(expected.get(e)[0] - point[0], expected.get(e)[1] - point[1]) < 1e-3) found = e;
                    if (found < 0) stray = true; else matched.add(found);
                }
                check(matched.size() == 4 && !stray, "face " + n + " lands on its parallelogram:" + seen + " vs "
                    + expected.stream().map(e -> String.format("(%.4f,%.4f)", e[0], e[1])).toList());
                var data = metadata.get(index).getEntityMetadata();
                check(value(data, 16).equals(15728880), "faces are fully lit TextDisplays");
                JsonObject fixture = new JsonObject();
                fixture.addProperty("wire", wire(metadata.get(index)));
                fixture.add("prepared", new Gson().toJsonTree(p));
                fixture.add("mapping", new Gson().toJsonTree(MAPPING));
                fixture.addProperty("pitch", client.eye.getPitch());
                fixture.addProperty("sprite", flats[n].shown());
                fixture.add("expected", new Gson().toJsonTree(expected));
                fixtures.add(fixture);
            }
            renderer.close(client.player);
            Files.writeString(Path.of("build/native-evidence/item-faces.json"), new Gson().toJson(fixtures));
            Path pack = Files.createTempDirectory(root, "faces-pack-");
            BlockIcons.write(pack, BlockIcons.current());
            String atlas = Files.readString(pack.resolve("assets/minecraft/atlases/map_decorations.json"));
            check(atlas.contains("\"minecraft:unstitch\"") && atlas.contains("\"lumamenu:face_crop/minecraft/block/bookshelf/0_8_16_8\"")
                    && atlas.contains("\"divisor_y\":32"),
                "cut-out face sprites are unstitched from the loaded texture, measured on its whole sheet");
        } finally { BlockIcons.use(null); }
    }

    private static double[] record(double value) {
        double[] record = new double[20];
        Arrays.fill(record, value);
        return record;
    }

    private static List<Double> boxed(double[] values) {
        List<Double> list = new ArrayList<>();
        for (double value : values) list.add(value);
        return list;
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    private static void near(double actual, double expected, String message) {
        check(Math.abs(actual - expected) < 1e-6, message + ": actual=" + actual + " expected=" + expected);
    }
    private interface Throwing { void run() throws Exception; }
    private static void rejects(Throwing action, String message) throws Exception {
        try { action.run(); }
        catch (IllegalArgumentException | IllegalStateException | IOException
               | org.bukkit.configuration.InvalidConfigurationException expected) { checks++; return; }
        throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        root = Path.of("build/menu-checks");
        Files.createDirectories(root);
        Messages.use("zh_CN", null);
        PacketEvents.setAPI(new OfflineApi());
        compiler();
        calibration();
        cacheAndSessions();
        playerProfiles();
        renderModes();
        rotatedSessions();
        interactions();
        effectSessions();
        presets();
        clientMods();
        screenNotice();
        zoom();
        calibrationCheck();
        calibrationUndo();
        templates();
        offsets();
        forms();
        escapes();
        grids();
        themes();
        playerThemes();
        text();
        coordinates();
        renderer();
        clientInventory();
        clientHud();
        hudMask();
        lookDown();
        bodyCompaction();
        packetDialogs();
        resources();
        images();
        itemIcons();
        itemFaces();
        flatItems();
        RotationHitChecks.run(root);
        SharedPropertiesChecks.run(root);
        MessagesChecks.run(root);
        TransformChecks.run(root);
        ModelFitChecks.run(root);
        SheetChecks.run(Path.of("build/native-evidence"));
        System.out.println("LumaMenu checks passed: " + checks + "; native fixtures: build/native-evidence");
    }

    /** In-memory player profiles: identical to the precomputed cache, built when shown, bounded, released on demand. */
    private static void playerProfiles() throws Exception {
        var pages = demo();
        var mapping = new Calibration.Mapping(213.4, 213.4, 226.3, 88.7);
        var state = MenuCache.compile(pages, List.of(mapping), 2);
        int all = pages.size() * RenderMode.values().length * 2;
        var profiles = new PlayerProfiles(2, all);
        UUID player = UUID.randomUUID();
        for (var page : pages.values())
            for (RenderMode mode : RenderMode.values())
                for (boolean down : new boolean[]{false, true}) {
                    var entry = profiles.get(player, mapping, page, mode, down);
                    check(entry.prepared().equals(state.prepared(mapping, page.id(), mode, down))
                        && entry.hit().equals(state.hit(mapping, page.id(), mode, down)),
                        "memory profile equals the precomputed cache: " + page.id() + " " + mode + " down=" + down);
                }
        UUID other = UUID.randomUUID();
        profiles.use(other, mapping);
        var first = profiles.get(other, mapping, pages.get("demo"), RenderMode.ENHANCED, false);
        check(first == profiles.get(other, mapping, pages.get("demo"), RenderMode.ENHANCED, false),
            "a built entry is reused, not rebuilt");
        check(first == profiles.get(player, mapping, pages.get("demo"), RenderMode.ENHANCED, false)
            && profiles.count() == 2 && profiles.mappings() == 1, "players with one mapping share its entries");
        profiles.forget(other);
        check(profiles.count() == 1 && profiles.mappings() == 1
            && first == profiles.get(player, mapping, pages.get("demo"), RenderMode.ENHANCED, false),
            "quitting releases the player's profile, the mapping stays for the others");
        var moved = new Calibration.Mapping(240, 240, 220, 95);
        var after = profiles.get(player, moved, pages.get("demo"), RenderMode.COMPATIBLE, false);
        check(after.prepared().equals(state.prepared(mapping, "demo", RenderMode.COMPATIBLE)) == false
            && profiles.count() == 1 && profiles.mappings() == 1 && profiles.entries() == 1,
            "a new calibration replaces the old profile instead of reusing it, the old mapping is released");
        var before = profiles.get(player, moved, pages.get("demo"), RenderMode.COMPATIBLE, false);
        profiles.reset(2);
        check(profiles.count() == 0 && before != profiles.get(player, moved, pages.get("demo"), RenderMode.COMPATIBLE, false),
            "reload drops every profile and builds fresh entries");
        profiles.close();

        var small = new PlayerProfiles(2, 2);
        var ids = new ArrayList<>(pages.keySet());
        check(ids.size() >= 3, "the demo layouts have at least three pages to evict one");
        var a = small.get(player, mapping, pages.get(ids.get(0)), RenderMode.ENHANCED, false);
        small.get(player, mapping, pages.get(ids.get(1)), RenderMode.ENHANCED, false);
        check(a == small.get(player, mapping, pages.get(ids.get(0)), RenderMode.ENHANCED, false), "a recently shown entry stays");
        small.get(player, mapping, pages.get(ids.get(2)), RenderMode.ENHANCED, false);
        check(small.entries() == 2 && a == small.get(player, mapping, pages.get(ids.get(0)), RenderMode.ENHANCED, false),
            "a mapping keeps only its most recently shown entries");
        small.use(player, moved);
        check(small.mappings() == 1 && small.entries() == 0, "moving to another mapping releases the old one's entries");
        small.close();
        check(profiles.count() == 0, "shutdown releases everything");
        var stripped = MenuCache.pagesOnly(state);
        check(stripped.profiles().isEmpty() && stripped.pages().equals(state.pages()),
            "an older cache keeps its pages and loses the player profiles");
        var disk = new MenuCache(Files.createTempDirectory(root, "pages-only-").resolve("compiled.json.gz"));
        disk.save(stripped);
        check(disk.read().equals(stripped), "a pages-only cache survives the disk round trip");
        disk.close(10);
    }

    /** The bundled example menus, plus the element/gesture fixture pages the engine checks navigate. */
    private static Map<String, Layouts.Page> demo() throws Exception {
        var pages = new LinkedHashMap<>(bundled());
        pages.putAll(Layouts.load(Path.of("src/test/resources/fixtures")));
        return pages;
    }
    /** Only the layouts a fresh install gets. */
    private static Map<String, Layouts.Page> bundled() throws Exception {
        return Layouts.load(Path.of("src/main/resources/defaults/zh_CN/layouts"));
    }
    private static YamlConfiguration yaml(String text) throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(text);
        return config;
    }
    private static YamlConfiguration yamlOf(String yaml) throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(yaml);
        return config;
    }
    private static Map<String, Layouts.Page> parse(String yaml) throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(yaml);
        return Layouts.parse("test", config);
    }
    private static void compiler() throws Exception {
        Map<String, Layouts.Page> pages = bundled();
        check(pages.keySet().stream().filter(id -> !id.contains(Themes.VARIANT)).collect(java.util.stream.Collectors.toSet())
                .equals(Set.of("showcase", "calibration-check", "motion", "motion-intro")),
            "a fresh install ships three sample layouts: the feature tour, the motion demo and the calibration check");
        pages = demo();
        check(pages.get("demo").lookDown() && pages.get("transforms").lookDown()
            && !pages.get("detail").lookDown() && !pages.get("coordinates").lookDown(),
            "pages with items look down by themselves; text and plane pages stay level");
        var auto = parse("""
            format: 4
            id: test
            pages:
              flat: {elements: {a: {rect: '#FFFFFF', at: [226, 90]}, b: {text: '', at: [226, 90]}, c: {button: x, at: [226, 90]}}}
              item: {elements: {a: {item: 'minecraft:diamond', at: [226, 90]}}}
              image: {elements: {a: {image: 'minecraft:item/diamond', at: [226, 90]}}}
              kept: {look-down: false, elements: {a: {block: 'minecraft:stone', at: [226, 90]}}}
            """);
        check(!auto.get("flat").lookDown() && auto.get("item").lookDown() && auto.get("image").lookDown()
            && !auto.get("kept").lookDown(), "ItemDisplay pages look down unless look-down is written");
        check(auto.get("flat").visuals().stream().allMatch(DisplayRenderer::textDisplay)
            && auto.get("image").visuals().getFirst().kind().equals("image"),
            "rectangles, buttons and text are TextDisplays; images keep their item model");
        var looks = parse("""
            format: 4
            id: test
            look-down: true
            pages:
              level: {look-down: false, elements: {x: {text: '', at: [226, 90]}}}
              inherited: {elements: {x: {text: '', at: [226, 90]}}}
            """);
        check(!looks.get("level").lookDown() && looks.get("inherited").lookDown(),
            "page look-down overrides the menu default");
        check(!parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {text: '', at: [226, 90]}}").get("test").lookDown(), "look-down defaults off");
        rejects(() -> parse("format: 4\nid: test\nlook-down: 1\npages:\n  test:\n    elements: {x: {text: '', at: [226, 90]}}"), "look-down requires true/false");
        rejects(() -> parse("format: 4\nid: test\nhit-surface: direct\npages:\n  test:\n    elements: {}"), "removed offset mode is rejected");
        rejects(() -> parse("format: 4\nid: test\narea: [1000, 500]\npages:\n  test:\n    elements: {}"),
            "expanded offset canvas is rejected");
        var demo = pages.get("demo");
        var overflow = parse("""
            format: 4
            id: test
            pages:
              test:
                elements:
                  background: {rect: '#FFFFFF', size: [800, 400], at: [226, 90]}
                  edge: {button: OK, size: [40, 20], click: close}
                  outside: {button: OUT, size: [20, 20], at: [600, 0], click: close}
            """).get("test");
        check(overflow.visuals().getFirst().width() == 800, "visuals may extend beyond the fixed hit canvas");
        check(overflow.regions().size() == 2 && overflow.regions().stream().allMatch(r ->
            r.control() == 0 && r.box().x() == 0 && r.box().width() == 20
                && r.box().y() >= 0 && r.box().y() + r.box().height() <= 10),
            "partly visible button clips to canvas; fully outside button has no hit region");
        fixture(overflow);
        check(demo.controls().stream().anyMatch(c -> c.id().equals("ping") && c.box().width() == 108
            && c.actions().equals(List.of("sound: UI_BUTTON_CLICK-0.5-1", "callback: ping"))),
            "familiar all/left order and full button rectangle");
        var mark = parse("""
            format: 4
            id: test
            area: [400, 180]
            pages:
              test:
                elements:
                  mark: {button: OK, size: [20, 10], at: [30, 30], click: close}
            """).get("test").visuals().getFirst();
        near(mark.x(), 56, "at is measured from the area's left edge");
        near(mark.y(), 30, "at is measured from the area's top edge, downwards");
        rejects(() -> parse("schema-version: 3\nid: test\nframe: {}"), "files without format 4 are rejected");
        rejects(() -> parse("format: 3\nid: test\npages: {test: {elements: {}}}"), "other formats are rejected");
        rejects(() -> parse("format: 4\nid: test\npages: {test: {elements: {x: {text: a, button: b}}}}"),
            "an element has exactly one kind");
        rejects(() -> parse("format: 4\nid: test\npages: {test: {elements: {x: {at: [1, 2]}}}}"), "an element needs a kind");
        rejects(() -> parse("format: 4\nid: test\npages: {test: {elements: {x: {rect: '#FFFFFF', color: '#000000'}}}}"),
            "a painted element takes its color as its value only");
        rejects(() -> parse("format: 4\nid: test\npages: {test: {elements: {x: {panel: wood}}}}"), "panel takes theme");
        rejects(() -> parse("format: 4\nid: test\npages: {test: {elements: {x: {text: a, at: [1]}}}}"), "at has two values");
        var autoSize = parse("format: 4\nid: test\npages: {test: {elements: {x: {text: abc, size: [40, auto]}}}}")
            .get("test").visuals().getFirst();
        near(autoSize.width(), 40, "size width given");
        near(autoSize.height(), 10, "size auto height keeps the text's own");
        var group = parse("""
            format: 4
            id: test
            pages:
              test:
                elements:
                  group:
                    at: [246, 80]
                    zoom: 2
                    group:
                      child:
                        rect: '#FFFFFF'
                        size: [10, 8]
                        at: [5, -5]
            """).get("test").visuals().getFirst();
        near(group.x(), 256, "nested group translates and scales its children");
        near(group.y(), 70, "nested group Y");
        near(group.width(), 20, "nested group width");
        for (String type : List.of("rect", "button", "item")) {
            var scaled = parse("""
                format: 4
                id: test
                pages:
                  test:
                    elements:
                      group:
                        zoom: 2
                        group:
                          child: {%s: %s}
                """.formatted(type, type.equals("rect") ? "'#FFFFFF'" : type.equals("item") ? "minecraft:diamond" : "OK"))
                .get("test").visuals().getFirst();
            near(scaled.width(), type.equals("button") ? 200 : type.equals("item") ? 64 : 32,
                "default width inherits group scale for " + type);
            near(scaled.height(), type.equals("button") ? 52 : type.equals("item") ? 64 : 32,
                "default height inherits group scale for " + type);
        }
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {item: minecraft:paper, at: [226, 90], model: lumamenu:target}}"),
            "custom item models require full declared bounds");
        check(!parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {text: '', at: [226, 90], turn: [30, 0, 0]}}")
            .get("test").visuals().getFirst().transforms().isEmpty(), "text rotation is compiled");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {text: '', at: [226, 90], bounds: [2, 1, 1]}}"),
            "model bounds cannot silently affect ordinary text");
        rejects(() -> parse("format: 4\nid: test\nbackend: {}\npages:\n  test:\n    elements: {}"), "old backend is not silently accepted");
        var gesture = parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {button: x, at: [226, 90], click: 'say: a', double-click: close}}")
            .get("test").controls().getFirst();
        check(gesture.gesture() && gesture.actions().equals(List.of("say: a")) && gesture.doubleActions().equals(List.of("close")),
            "click with double-click is arbitrated");
        var doubleOnly = parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {button: x, at: [226, 90], double-click: close}}")
            .get("test").controls().getFirst();
        check(doubleOnly.gesture() && doubleOnly.actions().isEmpty() && doubleOnly.acts(), "a double-only control still accepts clicks");
        var lone = parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {button: x, at: [226, 90], click: close}}")
            .get("test").controls().getFirst();
        check(!lone.gesture() && lone.actions().equals(List.of("close")), "click alone runs immediately");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {button: x, at: [226, 90], click: {left: close}}}"),
            "click is a string or a list");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {button: x, click: 'open: test'}}"),
            "renamed actions are not read in their old spelling");
        rejects(() -> parse("format: 4\nid: test\non-open: 'page: test'\npages:\n  test:\n    elements: {}"), "page events cannot navigate");
        rejects(() -> parse("format: 4\nid: test\non-close: 'run: spawn'\npages:\n  test:\n    elements: {}"), "page events cannot run commands");
        var evented = parse("format: 4\nid: test\ncorner-close: false\non-open: 'sound: UI_BUTTON_CLICK-0.5-1'\non-close: 'say: bye'\npages:\n  test:\n    elements: {}")
            .get("test");
        check(evented.openEvents().size() == 1 && evented.closeEvents().equals(List.of("say: bye"))
            && evented.cornerClose(true) == false && "test".equals(evented.file()), "events, corner-close override and source file parsed");
        rejects(() -> parse("format: 4\nid: test\ncorner-close: maybe\npages:\n  test:\n    elements: {}"), "corner-close must be boolean");
        rejects(() -> parse("format: 4\nid: test\ncorner-close: false\npages:\n  test:\n    elements: {b: {button: x, size: [40, 8], at: [50, 165], click: close}}"),
            "corner-close false rejects hits in the two rows kept for the native close button");
        check(!parse("format: 4\nid: test\ncorner-close: false\npages:\n  test:\n    elements: {b: {button: x, size: [40, 12], at: [50, 150], click: close}}").isEmpty(),
            "corner-close false accepts hits above the last two rows");
        rejects(() -> parse("format: 4\nid: test\narea: [215, 144]\npages:\n  test:\n    elements: {}"), "odd canvas width is rejected");
        rejects(() -> parse("format: 4\nid: test\narea: [216, 150]\npages:\n  test:\n    elements: {}"), "canvas height off the row grid is rejected");
        var compact = parse("format: 4\nid: test\narea: [216, 144]\npages: {compact: {elements: {b: {button: x, size: [40, 20], at: [108, 136], click: close}}}}").get("compact");
        check(compact.surfaceOriginX() == 118 && compact.surfaceOriginY() == 18 && compact.surfaceRows() == 16,
            "compact canvas is centred on the frame grid");
        Component compactBody = HitSurface.frame(HitSurface.bind(compact.chrome().surface(), Map.of(), Map.of(),
            Set.of(0), compact.surfaceRows(), compact.surfaceAdvance(), compact.chrome(), ClickEvent.runCommand("/x")),
            compact.surfaceOriginY(), compact.surfaceRows(), compact.surfaceAdvance(), false);
        check(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(compactBody)
            .split("\n", -1).length == HitSurface.ROWS, "compact body is padded to the 20 calibration rows");
        check(HitSurface.usableRows(16, 18, true) == 16 && HitSurface.usableRows(20, 0, true) == 18,
            "a compact canvas keeps all rows under the native close footer");
        fixture(compact);
        for (String action : List.of("run-here: balance", "console: say hi"))
            check(!parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {button: x, at: [226, 90], click: '" + action + "'}}").isEmpty(),
                "accepts action " + action);
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {item: minecraft:not_real, at: [226, 90]}}"),
            "unknown item source fails reload");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {block: 'minecraft:oak_log[axis=x]', at: [226, 90]}}"),
            "block alias cannot silently discard state properties");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {block: minecraft:water, at: [226, 90]}}"),
            "blocks without item forms fail with a configuration error");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {rect: '#FFFFFF', at: [226, 90], click: close}}"),
            "shape actions direct authors to concise button");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {text: '', at: [226, 90], look: vanilla}}"),
            "button-only style cannot silently change other nodes");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {button: x, at: [226, 90], look: typo}}"),
            "unknown button style fails reload");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {button: x, at: [226, 90], look: vanilla, size: [auto, 5]}}"),
            "vanilla bevel cannot consume the whole button");
        var vanilla = parse("""
            format: 4
            id: test
            pages:
              test:
                elements:
                  button:
                    button: OK
                    look: vanilla
                    size: [40, 20]
                    at: [40, 20]
                    click: close
            """).get("test");
        check(vanilla.controls().size() == 1 && vanilla.controls().getFirst().box().equals(new Calibration.Box(20, 10, 40, 20)),
            "vanilla outline and label retain one full-size click region");
        check(planeColor(vanilla, 20.5, 10.5) == 0 && planeColor(vanilla, 21.5, 11.5) == 0xAAAAAA
            && planeColor(vanilla, 40, 20) == 0x6F6F6F && planeColor(vanilla, 58.5, 28.5) == 0x555555,
            "vanilla button has black outline, light upper edge, neutral fill and dark lower edge");
        List<Layouts.Control> controls = List.of(
            control("low", new Calibration.Box(3, 7, 14, 13), 0),
            control("high", new Calibration.Box(9, 8, 12, 12), 1),
            control("last-pixel", new Calibration.Box(451, 179, 1, 1), 2));
        int[][] selection = new int[180][452];
        for (int[] row : selection) Arrays.fill(row, -1);
        for (var region : Layouts.resolve(controls)) {
            var box = region.box();
            check(box.y() / 9 == (box.y() + box.height() - 1) / 9, "compiled hits stay within font stripe");
            for (int y = box.y(); y < box.y() + box.height(); y++) for (int x = box.x(); x < box.x() + box.width(); x++) {
                if (selection[y][x] != -1) throw new AssertionError("overlapping compiled callbacks");
                selection[y][x] = region.control();
            }
        }
        for (int y = 0; y < 180; y++) for (int x = 0; x < 452; x++) {
            int expected = -1;
            for (int i = 0; i < controls.size(); i++) if (controls.get(i).box().contains(x, y)) expected = i;
            if (selection[y][x] != expected) throw new AssertionError("wrong topmost control " + x + "," + y);
        }
        checks++;
        fixture("overlap-and-last-pixel", controls);
        fixture("adjacent-single-units", List.of(
            control("a", new Calibration.Box(17, 8, 1, 1), 0),
            control("b", new Calibration.Box(18, 8, 1, 1), 0),
            control("c", new Calibration.Box(17, 9, 1, 1), 0),
            control("d", new Calibration.Box(18, 9, 1, 1), 0)));
        for (var page : pages.values()) fixture(page);
    }
    private static int planeColor(Layouts.Page page, double x, double y) {
        int color = -1;
        for (var v : page.visuals())
            if (v.kind().equals("plane") && x >= v.x() - v.width() / 2 && x < v.x() + v.width() / 2
                && y >= v.y() - v.height() / 2 && y < v.y() + v.height() / 2) color = v.color();
        return color;
    }
    private static Layouts.Control control(String id, Calibration.Box box, int z) {
        return new Layouts.Control(id, box, z, "", id, true, List.of("callback: " + id));
    }

    private static void calibration() throws Exception {
        Calibration.Attempt attempt = new Calibration.Attempt();
        rejects(attempt::result, "cannot use incomplete calibration");
        List<Layouts.Control> calibrationCells = new ArrayList<>();
        for (var box : attempt.cells())
            calibrationCells.add(control("cell-" + calibrationCells.size(), box, 0));
        fixture("calibration", calibrationCells);
        fixture("calibration-close", calibrationCells, 452, Calibration.PROBE_HEIGHT, 0, 0, Calibration.PROBE_ROWS,
            HitSurface.ADVANCE, HitSurface.BODY_WIDTH, HitSurface.compile(Layouts.resolve(calibrationCells)),
            HitSurface.chrome(Layouts.resolve(calibrationCells), 0, 0, 452, Calibration.PROBE_ROWS));
        for (int target = 0; target < 2; target++) {
            for (int round = 0; round < 3; round++) {
                var point = MAPPING.project(attempt.target());
                check(attempt.targetIndex() == target, "target stays stationary through refinement");
                check(attempt.cells().size() <= 105, "refinement keeps Dialog bounded");
                if (round == 0)
                    check(attempt.cells().stream().mapToInt(b -> b.width() * b.height()).sum()
                            == 452 * Calibration.PROBE_HEIGHT, "both top corners start with the full probe");
                Calibration.Box cell = cellAt(attempt, point);
                if (round == 2) check(cell.width() == 1 && cell.height() == 1, "one GUI unit final precision");
                attempt.choose(cell);
                check(!attempt.complete() && (target == 1 && round == 2 || attempt.rows() == Calibration.PROBE_ROWS),
                    "the top corners stay on the probe body");
            }
        }
        check(attempt.rows() == Calibration.Attempt.heightRows(327) && attempt.label().startsWith("左下")
            && attempt.cells().size() <= 105 && attempt.target().y() > 0 && attempt.target().x() < 0,
            "after the top corners the bottom corners go on a tall body");
        cornerClicks(attempt, 330, MAPPING);
        check(attempt.complete() && attempt.settled().frame().equals(Calibration.Frame.of(330)),
            "the bottom corners finish calibration with the actual GUI height");
        near(attempt.result().sx(), MAPPING.sx(), "calibration fitted X scale");
        near(attempt.result().sy(), MAPPING.sy(), "calibration fitted Y scale");
        near(attempt.result().ox(), MAPPING.ox() + .5, "one-pixel cell center sets X offset");
        near(attempt.result().oy(), MAPPING.oy() + .5, "one-pixel cell center sets Y offset");
        var reverse = attempt.result().cameraPlane(new Calibration.Point(300, 71));
        near(attempt.result().project(reverse).distance(new Calibration.Point(300, 71)), 0, "projection inverse");
        var exact = Calibration.fit(List.of(new Calibration.Point(128, 36), new Calibration.Point(326, 137.2)), List.of(new Calibration.Point(-.45, -.23), new Calibration.Point(.45, .23)));
        near(exact.sx(), 220, "two diagonals determine the scale");
        near(exact.sy(), exact.sx(), "one scale for both axes");
        near(exact.ox(), 227, "two diagonals determine horizontal offset");
        near(exact.oy(), 86.6, "two diagonals determine vertical offset");
        // A Y span 2 units short no longer shrinks Y by 2.4%: the wide X span carries the scale.
        var noisy = Calibration.fit(List.of(new Calibration.Point(128, 36), new Calibration.Point(326, 135.2)), List.of(new Calibration.Point(-.45, -.23), new Calibration.Point(.45, .23)));
        check(Math.abs(noisy.sy() / 220 - 1) < .006, "one-unit Y misclick moves the scale less than 0.6%");
        rejects(() -> Calibration.fit(List.of(new Calibration.Point(128, 36), new Calibration.Point(326, 60)), List.of(new Calibration.Point(-.45, -.23), new Calibration.Point(.45, .23))),
            "axes that disagree by more than 15% are a missed click");
        frames();
        unpaddedFrames();
        clientGenerations();
        rejects(() -> Calibration.fit(List.of(new Calibration.Point(128, 36))), "one point is insufficient");
        rejects(() -> Calibration.fit(List.of(new Calibration.Point(128, 36), new Calibration.Point(128, 146)), List.of(new Calibration.Point(-.45, -.23), new Calibration.Point(.45, .23))),
            "zero horizontal extent rejected");
        Calibration.Attempt bad = new Calibration.Attempt();
        rejects(() -> measure(bad, new Calibration.Point(326, 140)), "a top-left corner right of the centre is rejected");
        Calibration.Attempt reversed = new Calibration.Attempt();
        measure(reversed, new Calibration.Point(136, 44));
        rejects(() -> measure(reversed, new Calibration.Point(60, 44)), "reversed top corners rejected");
        Calibration.Attempt tilted = new Calibration.Attempt();
        measure(tilted, new Calibration.Point(136, 44));
        rejects(() -> measure(tilted, new Calibration.Point(406, 90)), "top corners that do not line up are rejected");
        rejects(bad::result, "failed fit does not expose a result");
        Path dir = Files.createTempDirectory(root, "calibration-");
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        Path file = dir.resolve("players.properties");
        Calibration.Store store = new Calibration.Store(file);
        store.save(first, MAPPING);
        store.save(second, new Calibration.Mapping(180, 220, 230, 103));
        check(new Calibration.Store(file).get(first).equals(MAPPING), "UUID mapping survives actual disk reopen");
        check(!new Calibration.Store(file).get(first).equals(store.get(second)), "UUID mappings remain independent");
        Path old = dir.resolve("old.properties");
        Files.writeString(old, first + "=1 200 200 226 102\n");
        byte[] oldBytes = Files.readAllBytes(old);
        check(new Calibration.Store(old).get(first) == null && Arrays.equals(oldBytes, Files.readAllBytes(old)),
            "205-high calibration requires a new attempt without overwriting old data on load");
        Path blocked = dir.resolve("blocked");
        Calibration.Store failed = new Calibration.Store(blocked);
        Files.createDirectories(blocked.resolve("occupied"));
        rejects(() -> failed.save(first, MAPPING), "actual atomic replacement failure is reported");
        check(failed.get(first) == null, "failed disk save never publishes calibration");
        Path sharedFile = dir.resolve("shared.properties");
        Calibration.Store lobby = new Calibration.Store(sharedFile), main = new Calibration.Store(sharedFile);
        lobby.save(first, MAPPING, Calibration.Frame.of(270));
        check(MAPPING.equals(main.get(first)) && main.frame(first).screen() == 270,
            "a mapping saved by one server is read by the other without restarting");
        var other = new Calibration.Mapping(180, 220, 230, 103);
        main.save(second, other);
        check(other.equals(lobby.get(second)) && MAPPING.equals(lobby.get(first)) && MAPPING.equals(main.get(first)),
            "a save on the other server keeps entries it had not read yet");
        check(MAPPING.equals(new Calibration.Store(sharedFile).get(first))
            && other.equals(new Calibration.Store(sharedFile).get(second)), "the shared file holds both servers' saves");
        Path modesFile = dir.resolve("modes.properties");
        var lobbyModes = new RenderPreferences(modesFile);
        var mainModes = new RenderPreferences(modesFile);
        lobbyModes.save(first, RenderMode.ENHANCED);
        mainModes.save(second, RenderMode.ENHANCED);
        check(mainModes.get(first) == RenderMode.ENHANCED && lobbyModes.get(second) == RenderMode.ENHANCED,
            "render modes are shared both ways");
        Path themesFile = dir.resolve("themes.properties");
        var lobbyThemes = new ThemeChoices(themesFile);
        var mainThemes = new ThemeChoices(themesFile);
        lobbyThemes.save(first, "parchment");
        mainThemes.save(second, "rift");
        check("parchment".equals(mainThemes.get(first)) && "rift".equals(lobbyThemes.get(second)),
            "theme choices are shared both ways");
    }
    /** Per-player frames: tall enough to reach the header, never scrolling, mapped from the probe. */
    private static void frames() throws Exception {
        JsonArray screens = new JsonArray();
        for (int screen = 238; screen <= 720; screen++) {
            var frame = Calibration.Frame.of(screen);
            int height = 9 * frame.rows() + 18, bodyY = screen - 5 - height;
            check(height <= screen - 38 - Calibration.Frame.MARGIN, "frame fits without scrolling at " + screen);
            check(height >= screen - 68, "frame is pinned to the bottom at " + screen);
            check(bodyY >= 33 + Calibration.Frame.MARGIN && bodyY <= 33 + Calibration.Frame.MARGIN + 8,
                "frame reaches within a row of the header at " + screen);
            check(frame.top() == bodyY + 10 + 9 * frame.extra(), "box top follows the frame rows at " + screen);
            if (screen >= 252)
                check(Math.abs(frame.top() + 90 - screen / 2.0 - 23) <= 5, "box stays near its 252-high place at " + screen);
            JsonObject row = new JsonObject();
            row.addProperty("screen", screen); row.addProperty("rows", frame.rows());
            row.addProperty("extra", frame.extra()); row.addProperty("trail", frame.trail());
            row.addProperty("top", frame.top());
            screens.add(row);
        }
        // The probe's centre (here 163.5) need not be the screen centre: the height step finds the real height.
        int settledScreens = 0;
        for (int screen = 240; screen <= 400; screen++)
            for (int offset : new int[]{-12, -5, 0, 7, 12}) {
                var probe = new Calibration.Mapping(200, 200, 226, screen / 2.0 - Calibration.PROBE_TOP + offset);
                if (probe.project(Calibration.TARGETS.getFirst()).y() < 0) continue;
                var attempt = new Calibration.Attempt();
                cornerClicks(attempt, screen, probe);
                var settled = attempt.settled();
                var frame = settled.frame();
                int body = 9 * frame.rows() + 18;
                check(Math.abs(frame.screen() - screen) <= 1 && body <= screen - 38 && body >= screen - 68,
                    "height step measures a " + screen + "-high screen with the centre off by " + offset);
                double top = screen - 193 - 9 * frame.trail();
                check(Math.abs(settled.mapping().oy() - (Calibration.PROBE_TOP + probe.oy() - top)) <= 1,
                    "the axis offset in the frame is within a unit at " + screen + "/" + offset);
                settledScreens++;
            }
        check(settledScreens > 600, "corner calibration covered the screen/centre-offset grid");
        for (int clicks : new int[]{2, 4}) {
            double worst = 0;
            for (int screen = 240; screen <= 400; screen++)
                for (int offset : new int[]{-12, 0, 12}) {
                    var probe = new Calibration.Mapping(200, 200, 226, screen / 2.0 - Calibration.PROBE_TOP + offset);
                    if (probe.project(Calibration.TARGETS.getFirst()).y() < 0) continue;
                    var attempt = new Calibration.Attempt(clicks);
                    cornerClicks(attempt, screen, probe);
                    var settled = attempt.settled();
                    check(Math.abs(settled.frame().screen() - screen) <= (clicks == 2 ? Calibration.Frame.MARGIN : 0)
                        && 9 * settled.frame().rows() + 18 <= screen - 38,
                        clicks + " clicks per corner measure a " + screen + "-high screen within the body margin");
                    double top = screen - 193 - 9 * settled.frame().trail();
                    worst = Math.max(worst, Math.abs(settled.mapping().oy() - (Calibration.PROBE_TOP + probe.oy() - top)));
                }
            check(worst <= (clicks == 2 ? 2 : 1), clicks + " clicks per corner keep the axis offset close (" + worst + ")");
        }
        // Clicks up to half a unit off the cross, swinging to the other side on every click, never leave the cross
        // off the next grid: each refinement grid reaches past the chosen cell.
        int shaky = 0;
        for (int clicks : new int[]{2, 3, 4})
            for (int screen = 240; screen <= 400; screen += 3)
                for (double shift : new double[]{0, .3, .7})
                    for (int sx : new int[]{-1, 1})
                        for (int sy : new int[]{-1, 1}) {
                            var probe = new Calibration.Mapping(200, 200, 226 + shift,
                                screen / 2.0 - Calibration.PROBE_TOP + shift);
                            if (probe.project(Calibration.TARGETS.getFirst()).y() < 0) continue;
                            var attempt = new Calibration.Attempt(clicks);
                            for (int i = 0; i < 60 && !attempt.complete(); i++) {
                                var p = where(attempt, screen, probe);
                                double side = i % 2 == 0 ? .49 : -.49;
                                int x = (int) Math.floor(p.x() + sx * side), y = (int) Math.floor(p.y() + sy * side);
                                var cell = attempt.cells().stream().filter(b -> b.contains(x, y)).findFirst();
                                check(cell.isPresent(), clicks + " clicks: a click half a unit off the cross stays on the grid ("
                                    + screen + "/" + shift + "/" + attempt.label() + ")");
                                attempt.choose(cell.get());
                            }
                            check(attempt.complete(), "shaky clicks still finish the calibration");
                            shaky++;
                        }
        check(shaky > 1000, "shaky-click cases ran");
        for (int clicks : new int[]{2, 3, 4}) {
            var attempt = new Calibration.Attempt(clicks);
            for (int i = 0; i < 60 && !attempt.complete(); i++) {
                check(attempt.cells().size() <= 105, clicks + " clicks: every grid fits the Dialog body budget");
                attempt.choose(cellAt(attempt, where(attempt, 327, MAPPING)));
            }
        }
        check(new Calibration.Attempt().clicks() == Calibration.DEFAULT_CLICKS && Calibration.DEFAULT_CLICKS == 3,
            "three clicks per corner by default");
        rejects(() -> new Calibration.Attempt(1), "one click per corner is refused");
        rejects(() -> new Calibration.Attempt(5), "five clicks per corner are refused");
        var stuck = new Calibration.Attempt();
        measure(stuck, MAPPING);
        measure(stuck, MAPPING);
        rejects(() -> { for (int i = 0; i < 60; i++) stuck.choose(stuck.cells().getFirst()); },
            "a height that never settles fails instead of saving a guess");
        rejects(stuck::settled, "failed height step exposes no result");
        check(Calibration.Frame.of(252).equals(new Calibration.Frame(252, 1, 0))
            && Calibration.Frame.of(270).equals(new Calibration.Frame(270, 2, 1)), "1009 window and 1080p frames");
        JsonObject json = new JsonObject();
        json.addProperty("probeRows", Calibration.PROBE_ROWS);
        json.addProperty("probeTop", Calibration.PROBE_TOP);
        json.add("screens", screens);
        json.add("largeProbes", largeProbes());
        Files.createDirectories(Path.of("build/native-evidence"));
        Files.writeString(Path.of("build/native-evidence/screen-frames.json"), json.toString());

        Path dir = Files.createTempDirectory(root, "frames-");
        Path file = dir.resolve("calibration.properties");
        UUID legacy = UUID.randomUUID(), measured = UUID.randomUUID();
        var store = new Calibration.Store(file);
        store.save(legacy, MAPPING);
        store.save(measured, MAPPING, Calibration.Frame.of(270));
        var reopened = new Calibration.Store(file);
        check(reopened.frame(legacy) == Calibration.Frame.LEGACY && reopened.get(legacy).equals(MAPPING)
            && reopened.frame(measured).equals(Calibration.Frame.of(270)) && reopened.get(measured).equals(MAPPING),
            "v3 and v4 calibrations share one file");
        check(Files.readString(file).contains("=3 ") && Files.readString(file).contains("=4 "), "v3 entries stay v3");

        var page = parse("""
            format: 4
            id: test
            reach-up: 27
            pages:
              test:
                elements:
                  top: {button: t, size: [40, 8], at: [30, -23], click: 'callback: top'}
                  mid: {button: m, size: [40, 8], at: [80, -14], click: 'callback: mid'}
                  low: {button: l, size: [40, 8], at: [130, -5], click: 'callback: low'}
                  box: {button: b, size: [40, 20], at: [180, 10], click: 'callback: box'}
                  edge: {button: e, size: [30, 8], at: [437, 4], click: 'callback: edge'}
            """).get("test");
        check(page.surfaceOriginY() == -27 && page.surfaceRows() == 23 && page.surfaceHeight() == 207
            && page.chrome().row() == 3, "reach-up extends the surface above the canvas, × stays on the canvas top");
        check(page.surface().stream().anyMatch(p -> p.row() == 0) && page.chrome().surface().stream()
            .filter(p -> page.controls().get(p.control()).id().equals("edge")).allMatch(p -> p.row() == 3),
            "reach rows compile; the × reserves the canvas top row");
        String button = "format: 4\npages:\n  test:\n    elements: {b: {button: b, size: [40, 20], at: [226, 90], click: close}}";
        check(parse("format: 4\nid: test\nreach-up: 18\n" + button).get("test").surfaceRows() == 22,
            "reach-up accepts whole rows");
        rejects(() -> parse("format: 4\nid: test\nreach-up: 10\n" + button), "reach-up must be whole rows");
        rejects(() -> parse("format: 4\nid: test\nreach-up: 99\n" + button), "reach-up is bounded");
        var exit = new ActionTokens.Page().bind(() -> {});
        Map<Integer, ClickEvent> clicks = new HashMap<>();
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < page.controls().size(); i++) {
            clicks.put(i, new ActionTokens.Page().bind(() -> {}));
            index.put(page.controls().get(i).id(), i);
        }
        var plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
        for (var frame : List.of(Calibration.Frame.LEGACY, Calibration.Frame.of(247), Calibration.Frame.of(252),
                Calibration.Frame.of(270), Calibration.Frame.of(360))) {
            int from = HitSurface.firstRow(page.surfaceOriginY(), frame);
            check(from == Math.max(0, 3 - frame.extra()), "first reachable reach row for " + frame);
            var body = HitSurface.frame(HitSurface.bind(page.chrome().surface(), clicks, Map.of(), clicks.keySet(),
                from, page.surfaceRows(), page.surfaceAdvance(), page.chrome(), exit, false),
                page.surfaceOriginY(), from, page.surfaceRows(), page.surfaceAdvance(), false, frame);
            check(plain.serialize(body).split("\n", -1).length == frame.rows(), "body has the frame's rows for " + frame);
            String json0 = GsonComponentSerializer.gson().serialize(body);
            check(json0.contains("lumamenu:chrome") && json0.contains(identifier(clicks.get(index.get("box")))),
                "canvas controls and × survive every frame");
            check(json0.contains(identifier(clicks.get(index.get("top")))) == frame.extra() >= 3
                && json0.contains(identifier(clicks.get(index.get("low")))) == frame.extra() >= 1,
                "reach rows appear only where the player's screen gives the body those rows");
        }
        var narrow = Calibration.Frame.of(247);
        int from = HitSurface.firstRow(page.surfaceOriginY(), narrow);
        List<Layouts.Region> regions = page.regions().stream()
            .filter(r -> r.box().y() >= page.surfaceOriginY() + 9 * from).toList();
        reachFixture(page, narrow, from, regions);
        lifts();
        padded();
    }
    /**
     * A narrower canvas is sent inside a full-width line, so its body is laid out exactly like the calibration
     * probe's. Native checks click its areas at absolute screen positions; the unpadded body is the fault control.
     */
    private static void padded() throws Exception {
        var page = demo().get("demo");
        check(page.surfaceWidth() < 452 && page.surfaceOriginX() > 0, "demo is a narrower canvas");
        var frame = Calibration.Frame.of(252);
        ActionTokens.Page actions = new ActionTokens.Page();
        Map<Integer, ClickEvent> clicks = new HashMap<>();
        for (int i = 0; i < page.controls().size(); i++) clicks.put(i, actions.bind(() -> {}));
        ClickEvent exit = actions.bind(() -> {});
        int rows = page.surfaceRows();
        var plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
        var padded = HitSurface.frame(HitSurface.bind(page.surface(), List.of(), clicks, Map.of(), clicks.keySet(), 0, rows,
            page.surfaceOriginX(), page.surfaceAdvance(), HitSurface.ADVANCE, null, exit, false),
            page.surfaceOriginY(), 0, rows, HitSurface.ADVANCE, false, frame);
        var narrow = HitSurface.frame(HitSurface.bind(page.surface(), List.of(), clicks, Map.of(), clicks.keySet(), 0, rows,
            page.surfaceAdvance(), null, exit, false), page.surfaceOriginY(), 0, rows, page.surfaceAdvance(), false, frame);
        check(plain.serialize(padded).split("\n", -1).length == frame.rows(), "padded body keeps the frame's rows");
        JsonArray boxes = new JsonArray();
        for (var region : page.regions()) {
            JsonObject value = new JsonObject();
            var box = region.box();
            value.addProperty("x", box.x()); value.addProperty("y", box.y());
            value.addProperty("width", box.width()); value.addProperty("height", box.height());
            value.addProperty("id", "lumamenu:" + identifier(clicks.get(region.control())));
            boxes.add(value);
        }
        JsonObject json = new JsonObject();
        json.add("boxes", boxes);
        json.addProperty("width", 452);
        json.addProperty("height", 9 * frame.rows());
        json.addProperty("originX", 0);
        json.addProperty("originY", -9 * frame.extra());
        json.addProperty("rows", frame.rows());
        json.addProperty("advance", HitSurface.ADVANCE);
        json.addProperty("bodyWidth", HitSurface.BODY_WIDTH);
        json.addProperty("absolute", true);
        json.addProperty("screen", frame.screen());
        json.add("body", JsonParser.parseString(GsonComponentSerializer.gson().serialize(padded)));
        json.add("narrow", JsonParser.parseString(GsonComponentSerializer.gson().serialize(narrow)));
        json.addProperty("narrowWidth", page.bodyWidth());
        Path dir = Path.of("build/native-evidence/fixtures");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("padded.json"), new Gson().toJson(json));
    }
    /** The widget's top margin: areas up to 10 units above the body's first hit row, lowest-first ownership. */
    private static void lifts() throws Exception {
        var page = parse("""
            format: 4
            id: test
            reach-up: 27
            pages:
              test:
                elements:
                  tab: {button: t, size: [40, 18], at: [40, -10], click: 'callback: tab'}
                  thin: {button: n, size: [40, 4], at: [120, -14], click: 'callback: thin'}
                  under: {button: u, size: [40, 8], at: [140, -5], click: 'callback: under'}
                  high: {button: h, size: [40, 6], at: [220, -24], click: 'callback: high'}
                  straddle: {button: s, size: [40, 10], at: [280, -19], click: 'callback: straddle'}
                  box: {button: b, size: [40, 20], at: [340, 20], click: 'callback: box'}
            """).get("test");
        var frame = Calibration.Frame.of(252);
        int from = HitSurface.firstRow(page.surfaceOriginY(), frame), rowTop = page.surfaceOriginY() + 9 * from;
        check(from == 2 && rowTop == -9 && Math.floorDiv(page.surfaceOriginY(), 9) + from + frame.extra() == 0,
            "a 252-high frame's first line is canvas row -9");
        var lifts = HitSurface.lifts(page.regions(), page.surfaceOriginX(), rowTop);
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < page.controls().size(); i++) index.put(page.controls().get(i).id(), i);
        check(lifts.stream().noneMatch(l -> l.control() == index.get("high") || l.control() == index.get("box"))
            && lifts.stream().anyMatch(l -> l.control() == index.get("straddle") && l.top() == -10)
            && lifts.stream().anyMatch(l -> l.control() == index.get("thin") && l.top() == -7),
            "lifts take only the 10 units above the first line, clipped");
        for (int i = 1; i < lifts.size(); i++) check(lifts.get(i - 1).top() <= lifts.get(i).top(), "lifts are drawn highest first");
        var unpadded = HitSurface.lifts(page.regions(), page.surfaceOriginX(), rowTop, 0);
        check(unpadded.stream().allMatch(l -> l.top() >= -6)
            && unpadded.stream().anyMatch(l -> l.control() == index.get("straddle") && l.top() == -6),
            "a client without body padding (before 1.21.11) only gets the 6 units inside the first line: " + unpadded);
        rejects(() -> HitSurface.liftGlyph(0), "lift glyphs stay above the row");
        rejects(() -> HitSurface.liftGlyph(-11), "lift glyphs stay inside the widget margin");

        ActionTokens.Page actions = new ActionTokens.Page();
        Map<Integer, ClickEvent> clicks = new HashMap<>();
        for (int i = 0; i < page.controls().size(); i++) clicks.put(i, actions.bind(() -> {}));
        ClickEvent exit = actions.bind(() -> {});
        int top = -9 * frame.extra() - HitSurface.LIFT, height = 9 * frame.rows() + HitSurface.LIFT;
        int canvasTop = page.surfaceOriginY() + 9 * page.chrome().row(), edge = page.surfaceOriginX() + page.surfaceWidth() - 10;
        String[][] owner = new String[height][page.surfaceWidth()];
        for (var region : page.regions()) {
            var box = region.box();
            for (int y = Math.max(box.y(), top); y < box.y() + box.height(); y++)
                for (int x = box.x(); x < box.x() + box.width(); x++) {
                    if (y >= canvasTop && y < canvasTop + 9 && x >= edge) continue;
                    owner[y - top][x - page.surfaceOriginX()] = "lumamenu:" + identifier(clicks.get(region.control()));
                }
        }
        // A lift glyph reaches down to the first line's first pixel; what nothing below claims stays with it.
        for (int x = 0; x < page.surfaceWidth(); x++)
            for (int y = 1; y <= HitSurface.LIFT; y++)
                if (owner[y][x] == null && owner[y - 1][x] != null) owner[y][x] = owner[y - 1][x];
        for (int y = canvasTop - top; y < canvasTop - top + 9; y++)
            for (int x = edge - page.surfaceOriginX(); x < edge - page.surfaceOriginX() + 9; x++)
                owner[y][x] = "lumamenu:" + identifier(exit);
        check(owner[rowTop - top][130 - page.surfaceOriginX()].endsWith(identifier(clicks.get(index.get("under"))))
            && owner[rowTop - top - 1][130 - page.surfaceOriginX()].endsWith(identifier(clicks.get(index.get("thin"))))
            && owner[rowTop - top][105 - page.surfaceOriginX()].endsWith(identifier(clicks.get(index.get("thin")))),
            "the row below keeps its pixels; a lift fills only unclaimed ones down to the first line");
        JsonArray boxes = new JsonArray();
        for (int y = 0; y < height; y++)
            for (int x = 0; x < page.surfaceWidth(); x++) {
                if (owner[y][x] == null) continue;
                int end = x;
                while (end + 1 < page.surfaceWidth() && owner[y][x].equals(owner[y][end + 1])) end++;
                JsonObject value = new JsonObject();
                value.addProperty("x", x + page.surfaceOriginX()); value.addProperty("y", y + top);
                value.addProperty("width", end - x + 1); value.addProperty("height", 1);
                value.addProperty("id", owner[y][x]);
                boxes.add(value);
                x = end;
            }
        JsonObject json = new JsonObject();
        json.addProperty("close", "lumamenu:" + identifier(exit));
        json.add("boxes", boxes);
        json.addProperty("width", page.surfaceWidth());
        json.addProperty("height", height);
        json.addProperty("originX", page.surfaceOriginX());
        json.addProperty("originY", top);
        json.addProperty("lift", HitSurface.LIFT);
        json.addProperty("screen", frame.screen());
        json.addProperty("rows", frame.rows());
        json.addProperty("advance", page.surfaceAdvance());
        json.addProperty("bodyWidth", page.bodyWidth());
        Path dir = Path.of("build/native-evidence/fixtures");
        Files.createDirectories(dir);
        for (boolean debug : new boolean[]{false, true}) {
            var body = HitSurface.frame(HitSurface.bind(page.chrome().surface(), lifts, clicks, Map.of(), clicks.keySet(),
                from, page.surfaceRows(), page.surfaceAdvance(), page.chrome(), exit, debug),
                page.surfaceOriginY(), from, page.surfaceRows(), page.surfaceAdvance(), false, frame);
            json.add("body", JsonParser.parseString(GsonComponentSerializer.gson().serialize(body)));
            Files.writeString(dir.resolve(debug ? "lift-debug.json" : "lift.json"), new Gson().toJson(json));
        }
        var hidden = HitSurface.bind(page.chrome().surface(), lifts, clicks, Map.of(), Set.of(index.get("box")),
            from, page.surfaceRows(), page.surfaceAdvance(), page.chrome(), exit, false);
        check(!GsonComponentSerializer.gson().serialize(hidden).contains(identifier(clicks.get(index.get("tab")))),
            "lifts of controls the player may not use are not sent");
    }
    /** Native pixel fixture of a reach-up page in a 247-high frame: one row above the box, rows counted from the frame top. */
    private static void reachFixture(Layouts.Page page, Calibration.Frame frame, int from, List<Layouts.Region> regions)
            throws Exception {
        ActionTokens.Page actions = new ActionTokens.Page();
        Map<Integer, ClickEvent> clicks = new HashMap<>();
        for (int i = 0; i < page.controls().size(); i++) clicks.put(i, actions.bind(() -> {}));
        ClickEvent exit = actions.bind(() -> {});
        int top = -9 * frame.extra(), canvasTop = page.surfaceOriginY() + 9 * page.chrome().row();
        int edge = page.surfaceOriginX() + page.surfaceWidth() - 10;
        JsonArray boxes = new JsonArray();
        for (var region : regions) {
            var box = region.box();
            if (box.y() >= canvasTop && box.y() < canvasTop + 9 && box.x() + box.width() > edge) {
                if (box.x() >= edge) continue;
                box = new Calibration.Box(box.x(), box.y(), edge - box.x(), box.height());
            }
            JsonObject value = new JsonObject();
            value.addProperty("x", box.x()); value.addProperty("y", box.y());
            value.addProperty("width", box.width()); value.addProperty("height", box.height());
            value.addProperty("id", "lumamenu:" + identifier(clicks.get(region.control())));
            boxes.add(value);
        }
        JsonObject close = new JsonObject();
        close.addProperty("x", edge); close.addProperty("y", canvasTop);
        close.addProperty("width", 9); close.addProperty("height", 9);
        close.addProperty("id", "lumamenu:" + identifier(exit));
        boxes.add(close);
        JsonObject json = new JsonObject();
        json.addProperty("close", "lumamenu:" + identifier(exit));
        json.add("boxes", boxes);
        json.addProperty("width", page.surfaceWidth());
        json.addProperty("height", 9 * frame.rows());
        json.addProperty("originX", page.surfaceOriginX());
        json.addProperty("originY", top);
        json.addProperty("rows", frame.rows());
        json.addProperty("advance", page.surfaceAdvance());
        json.addProperty("bodyWidth", page.bodyWidth());
        Path dir = Path.of("build/native-evidence/fixtures");
        Files.createDirectories(dir);
        for (boolean debug : new boolean[]{false, true}) {
            var body = HitSurface.frame(HitSurface.bind(page.chrome().surface(), clicks, Map.of(), clicks.keySet(),
                from, page.surfaceRows(), page.surfaceAdvance(), page.chrome(), exit, debug),
                page.surfaceOriginY(), from, page.surfaceRows(), page.surfaceAdvance(), false, frame);
            json.add("body", JsonParser.parseString(GsonComponentSerializer.gson().serialize(body)));
            Files.writeString(dir.resolve(debug ? "reach-up-debug.json" : "reach-up.json"), new Gson().toJson(json));
        }
        // screen-change-notice on the body's first line, which here also holds reach-up hit rows: native checks click
        // through it on the real screen.
        check(Math.floorDiv(page.surfaceOriginY(), 9) + from + frame.extra() == 0, "the notice fixture's first line holds hit rows");
        var noticed = HitSurface.frame(HitSurface.bind(page.chrome().surface(), clicks, Map.of(), clicks.keySet(),
            from, page.surfaceRows(), page.surfaceAdvance(), page.chrome(), exit, false),
            page.surfaceOriginY(), from, page.surfaceRows(), page.surfaceAdvance(), false, frame,
            HitSurface.notice(LumaMenuPlugin.screenNotice(), frame));
        json.add("body", JsonParser.parseString(GsonComponentSerializer.gson().serialize(noticed)));
        json.addProperty("notice", true);
        json.addProperty("screen", frame.screen());
        Files.writeString(dir.resolve("reach-up-notice.json"), new Gson().toJson(json));
    }
    /**
     * Where this attempt's cross appears on its current body, for a client whose probe mapping is {@code probe} on a
     * screen this high: top corners on the probe, bottom corners on the tall body as the native Dialog places it.
     */
    private static Calibration.Point where(Calibration.Attempt attempt, int screen, Calibration.Mapping probe) {
        var point = probe.project(attempt.target());
        if (attempt.rows() == Calibration.PROBE_ROWS) return point;
        int height = 9 * attempt.rows() + 18;
        int bodyY = height > screen - 38 ? 33 : Math.min(63, screen - 5 - height);
        return new Calibration.Point(point.x(), Calibration.PROBE_TOP + point.y() - 10 - bodyY);
    }
    /** Where a 452-wide body centred on a screen of this GUI height and scale shows the attempt's cross. */
    private static Calibration.Point crossHit(Calibration.Attempt attempt, int screen, double scale, int shift) {
        int rows = attempt.rows(), contentHeight = 9 * rows + 18;
        int bodyY = Math.max(33, Math.min(63, screen - 5 - contentHeight)) + shift;
        var target = attempt.target();
        return new Calibration.Point(226.5 + target.x() * scale, screen / 2.0 + target.y() * scale - bodyY - 10);
    }
    private static Calibration.Box crossCell(Calibration.Attempt attempt, Calibration.Point hit) {
        return attempt.cells().stream().filter(b -> b.contains((int) Math.floor(hit.x()), (int) Math.floor(hit.y())))
            .findFirst().orElse(null);
    }
    /** All corners as the screen shows them; null when the cross is off the grid or the attempt rejects the clicks. */
    private static Calibration.Result calibrateOn(int screen, double fov, int clicks, int range, int probeShift) {
        double scale = (screen / 2.0) / Math.tan(Math.toRadians(fov / 2.0));
        var attempt = new Calibration.Attempt(clicks);
        for (int i = 0; i < range; i++) attempt.changeRange();
        try {
            for (int i = 0; i < 80 && !attempt.complete(); i++) {
                var cell = crossCell(attempt, crossHit(attempt, screen, scale, attempt.targetIndex() < 2 ? probeShift : 0));
                if (cell == null) return null;
                attempt.choose(cell);
            }
        } catch (IllegalArgumentException rejected) { return null; }
        return attempt.settled();
    }
    private static boolean fitsScreen(Calibration.Result settled, int screen, double fov, int clicks) {
        double scale = (screen / 2.0) / Math.tan(Math.toRadians(fov / 2.0));
        double top = screen - 193 - 9 * settled.frame().trail();
        int tolerance = clicks == 2 ? 5 : 2;
        return Math.abs(settled.frame().screen() - screen) <= tolerance
            && Math.abs(settled.mapping().oy() - (screen / 2.0 - top)) <= tolerance
            && Math.abs(settled.mapping().sx() / scale - 1) <= .004 + tolerance / scale
            && 9 * settled.frame().rows() + 18 <= screen - 38;
    }
    private static JsonArray largeProbes() {
        JsonArray fixtures = new JsonArray();
        double oldScale = 360 / Math.tan(Math.toRadians(45));
        check(crossCell(new Calibration.Attempt(3), crossHit(new Calibration.Attempt(3), 720, oldScale, 0)) == null,
            "fault control: a 1440p framebuffer at GUI 2x puts the standard cross below the grid");
        for (int screen : new int[]{540, 720, 900, 1080})
            for (int fov : new int[]{60, 70, 90, 110})
                for (int clicks : new int[]{2, 3, 4}) {
                    double scale = (screen / 2.0) / Math.tan(Math.toRadians(fov / 2.0));
                    var attempt = new Calibration.Attempt(clicks);
                    int presses = 0;
                    // The Dialog widget clips the probe's last two units, so a cross there takes the next range too.
                    while (crossCell(attempt, crossHit(attempt, screen, scale, 0)) == null
                        || crossHit(attempt, screen, scale, 0).y() >= Calibration.PROBE_HEIGHT - 2) {
                        check(++presses < Calibration.Attempt.RANGES.size(),
                            "a range puts the cross on the probe at " + screen + "/" + fov);
                        attempt.changeRange();
                    }
                    check(attempt.rows() == Calibration.PROBE_ROWS, "every range keeps the 16-row probe and its fixed Y");
                    for (int i = 0; i < 60 && !attempt.complete(); i++) {
                        var hit = crossHit(attempt, screen, scale, 0);
                        var cell = crossCell(attempt, hit);
                        if (i == 0 && fov == 90 && clicks == 3) {
                            int rows = attempt.rows();
                            var event = ClickEvent.custom(Key.key("lumamenu:cell"), net.kyori.adventure.nbt.api.BinaryTagHolder.binaryTagHolder("{}"));
                            var range = ClickEvent.custom(Key.key("lumamenu:range"), net.kyori.adventure.nbt.api.BinaryTagHolder.binaryTagHolder("{}"));
                            var exit = ClickEvent.custom(Key.key("lumamenu:exit"), net.kyori.adventure.nbt.api.BinaryTagHolder.binaryTagHolder("{}"));
                            var body = HitSurface.body(List.of(new HitSurface.Hit(cell, event, null)),
                                exit, true, rows, range, attempt.rangeLabel());
                            var fixture = new JsonObject();
                            fixture.addProperty("screen", screen);
                            fixture.addProperty("x", hit.x()); fixture.addProperty("y", hit.y());
                            fixture.add("body", JsonParser.parseString(GsonComponentSerializer.gson().serialize(body)));
                            fixtures.add(fixture);
                        }
                        attempt.choose(cell);
                    }
                    var settled = attempt.settled();
                    check(fitsScreen(settled, screen, fov, clicks),
                        "large GUI completes all four corners and fits the actual frame at " + screen + "/" + fov + "/" + clicks
                            + ": got " + settled);
                }
        // Any range on any screen: the cross is off the grid, the clicks are rejected, or the result is right. A range
        // never skews the height silently (0.3.13's taller probes did on screens too low for them).
        int completed = 0;
        for (int screen = 236; screen <= 1080; screen += 3)
            for (double fov : new double[]{50, 60, 70, 90, 110, 126.5})
                for (int range = 0; range < Calibration.Attempt.RANGES.size(); range++) {
                    var settled = calibrateOn(screen, fov, 3, range, 0);
                    if (settled == null) continue;
                    completed++;
                    check(fitsScreen(settled, screen, fov, 3),
                        "range " + range + " never mis-measures " + screen + "/" + fov + ": got " + settled);
                }
        check(completed > 1000, "the range sweep completes many calibrations: " + completed);
        int skewed = 0;
        for (int range = 1; range < Calibration.Attempt.RANGES.size(); range++)
            for (int shift = -30; shift <= -6; shift += 6) {
                if (calibrateOn(720, 70, 3, range, 0) == null) continue;
                var shifted = calibrateOn(720, 70, 3, range, shift);
                if (shifted != null && !fitsScreen(shifted, 720, 70, 3)) skewed++;
            }
        check(skewed > 0, "fault control: a probe pinned above its fixed Y yields a wrong result the sweep would catch");
        return fixtures;
    }
    /**
     * Clients before 1.21.11 (protocol ≤ 773) draw the Dialog body without padding: 9r high, text at the widget's
     * top (measured on the real 1.21.6–1.21.10 Dialog screens). Frames, calibration and the stored entry follow.
     */
    private static void unpaddedFrames() throws Exception {
        check(ClientVersions.supported(771) && ClientVersions.supported(777) && !ClientVersions.supported(770)
            && !ClientVersions.supported(778), "clients 1.21.6 (771) to 26.3 (777) are supported");
        check(ClientVersions.pad(773) == 0 && ClientVersions.pad(774) == Calibration.PAD && ClientVersions.pad(777) == Calibration.PAD,
            "the Dialog body padding starts with 1.21.11");
        check(!ClientVersions.cinematic(777, 772) && !ClientVersions.cinematic(772, 777) && ClientVersions.cinematic(773, 777),
            "cinematic pages need the Mannequin (1.21.9) on server and client");
        check(ClientVersions.server("1.21.6") == 771 && ClientVersions.server("1.21.8") == 772
            && ClientVersions.server("26.1.2") == 775 && ClientVersions.server("26.3") == 777
            && ClientVersions.server("1.21.5") == 0 && ClientVersions.server("26.4") == 0, "server versions map to protocols");
        for (int screen = 238; screen <= 720; screen++) {
            var frame = Calibration.Frame.of(screen, Calibration.Frame.MARGIN, 0);
            int height = 9 * frame.rows() + 10, bodyY = screen - 5 - height;
            check(frame.pad() == 0 && height <= screen - 38 - Calibration.Frame.MARGIN
                && bodyY >= 33 + Calibration.Frame.MARGIN && bodyY <= 33 + Calibration.Frame.MARGIN + 8,
                "an unpadded frame fits, pinned to the bottom, at " + screen);
            check(frame.top() == bodyY + 6 + 9 * frame.extra(), "unpadded box top follows the frame rows at " + screen);
            check(frame.standard(), "the default unpadded frame is standard at " + screen);
        }
        int settled = 0;
        for (int screen = 240; screen <= 400; screen++)
            for (int offset : new int[]{-12, 0, 12}) {
                var probe = new Calibration.Mapping(200, 200, 226, screen / 2.0 - Calibration.probeTop(0) + offset);
                if (probe.project(Calibration.TARGETS.getFirst()).y() < 0) continue;
                var attempt = new Calibration.Attempt(3, 0);
                for (int i = 0; i < 60 && !attempt.complete(); i++) {
                    var point = probe.project(attempt.target());
                    if (attempt.rows() != Calibration.PROBE_ROWS) {
                        int height = 9 * attempt.rows() + 10;
                        int bodyY = height > screen - 38 ? 33 : Math.min(63, screen - 5 - height);
                        point = new Calibration.Point(point.x(), Calibration.probeTop(0) + point.y() - 6 - bodyY);
                    }
                    attempt.choose(cellAt(attempt, point));
                }
                var result = attempt.settled();
                double top = screen - 189 - 9 * result.frame().trail();
                check(result.frame().pad() == 0 && Math.abs(result.frame().screen() - screen) <= 1
                    && Math.abs(result.mapping().oy() - (Calibration.probeTop(0) + probe.oy() - top)) <= 1,
                    "calibration on an unpadded body measures a " + screen + "-high screen with the centre off by " + offset);
                settled++;
            }
        check(settled > 300, "unpadded calibration covered the screen grid");
        var mapping = new Calibration.Mapping(201.5, 201.5, 230.25, 88.5);
        var unpadded = Calibration.Frame.of(300, Calibration.Frame.MARGIN, 0);
        String stored = Calibration.encode(mapping, unpadded);
        check(stored.startsWith("5 ") && Calibration.decode(stored).equals(new Calibration.Entry(mapping, unpadded)),
            "an unpadded calibration is stored as v5 and read back: " + stored);
        String padded = Calibration.encode(mapping, Calibration.Frame.of(300));
        check(padded.startsWith("4 ") && Calibration.decode(padded).frame().pad() == Calibration.PAD,
            "padded calibrations keep the v4 entry");
        rejects(() -> new Calibration.Frame(0, 0, 0, 0), "the fixed v3 body is always padded");
        rejects(() -> new Calibration.Frame(300, 1, 1, 2), "the padding is 0 or 4");
        rejects(() -> new Calibration.Attempt(3, 2), "calibration pads 0 or 4");
    }
    private static void cornerClicks(Calibration.Attempt attempt, int screen, Calibration.Mapping probe) {
        for (int i = 0; i < 60 && !attempt.complete(); i++)
            attempt.choose(cellAt(attempt, where(attempt, screen, probe)));
    }
    private static Calibration.Box cellAt(Calibration.Attempt attempt, Calibration.Point point) {
        return attempt.cells().stream().filter(b -> b.contains((int) point.x(), (int) point.y())).findFirst().orElseThrow();
    }
    /** Three refinement clicks on the attempt's current target as this mapping shows it. */
    private static void measure(Calibration.Attempt attempt, Calibration.Mapping mapping) {
        for (int i = 0; i < 3; i++) attempt.choose(cellAt(attempt, mapping.project(attempt.target())));
    }
    private static void measure(Calibration.Attempt attempt, Calibration.Point point) {
        for (int i = 0; i < 3; i++) attempt.choose(cellAt(attempt, point));
    }

    private static void cacheAndSessions() throws Exception {
        Path dir = Files.createTempDirectory(root, "sessions-");
        Path legacyFile = dir.resolve("legacy-cache.json.gz");
        String legacyJson = """
            {"format":1,"pages":{"legacy":{"id":"legacy","title":"Legacy","permission":"",
            "visuals":[],"controls":[],"regions":[],"surface":[]}},"profiles":{}}
            """;
        try (var output = new java.util.zip.GZIPOutputStream(Files.newOutputStream(legacyFile))) {
            output.write(legacyJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        rejects(() -> new MenuCache(legacyFile).read(), "old 205-high cache cannot be used with the new Dialog geometry");
        Path layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        try (var files = Files.list(Path.of("src/test/resources/fixtures"))) {
            // Old cache formats predate templates, forms and page state, so those pages cannot appear in them.
            for (Path file : files.toList())
                if (!file.getFileName().toString().equals("showcase.yml"))
                    Files.copy(file, layouts.resolve(file.getFileName()));
        }
        Client client = new Client();
        Client second = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        Calibration.Store align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        align.save(second.id, MAPPING);
        MenuCache cache = new MenuCache(dir.resolve("cache.json.gz"));
        var compiled = MenuCache.compile(Layouts.load(layouts), align.all());
        cache.save(compiled);
        var restored = cache.read();
        check(restored.equals(compiled), "actual compressed cache preserves compiled geometry and transforms");
        var oldBackend = new Gson().toJsonTree(compiled).getAsJsonObject();
        // Old backend transforms must not leak into the new centered item geometry.
        for (var profile : oldBackend.getAsJsonObject("profiles").entrySet())
            for (var page : profile.getValue().getAsJsonObject().entrySet())
                for (var p : page.getValue().getAsJsonArray()) {
                    p.getAsJsonObject().addProperty("sx", 999);
                    p.getAsJsonObject().addProperty("tx", -99);
                }
        for (int format : new int[]{2, 3}) {
            oldBackend.addProperty("format", format);
            Path oldBackendFile = dir.resolve("backend-" + format + ".json.gz");
            try (var output = new java.util.zip.GZIPOutputStream(Files.newOutputStream(oldBackendFile))) {
                output.write(oldBackend.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            var migrated = new MenuCache(oldBackendFile);
            check(migrated.read().equals(compiled),
                "format-" + format + " migration rebuilds modes/hits from saved pages/mapping, not stale transforms");
            migrated.save(migrated.read());
            check(migrated.read().equals(compiled), "migrated format-4 cache roundtrips without another conversion");
        }
        JsonObject additive = new Gson().toJsonTree(compiled).getAsJsonObject();
        additive.getAsJsonObject("pages").entrySet().forEach(e -> e.getValue().getAsJsonObject().remove("chrome"));
        Path old180 = dir.resolve("old-180.json.gz");
        try (var output = new java.util.zip.GZIPOutputStream(Files.newOutputStream(old180))) {
            output.write(new Gson().toJson(additive).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        var upgraded = new MenuCache(old180);
        check(upgraded.read().equals(compiled), "old 180-high cache upgrades close geometry without losing calibration or layouts");
        upgraded.save(upgraded.read());
        check(upgraded.read().equals(compiled), "upgraded corner geometry survives compressed cache publication");
        check(restored.profiles().size() == 1, "identical calibration shares compiled transform profile");
        byte[] before = Files.readAllBytes(dir.resolve("cache.json.gz"));
        List<PacketWrapper<?>> packets = new ArrayList<>();
        DisplayRenderer renderer = displays((p, packet) -> { serialize(packet); packets.add(packet); });
        MenuEngine engine = new MenuEngine(owner.plugin, host, renderer, align, cache, restored,
            new RenderPreferences(dir.resolve("render-modes.properties")));
        List<LumaMenuApi.Action> callbacks = new ArrayList<>();
        List<LumaMenuApi.Closed> closed = new ArrayList<>();
        Files.writeString(layouts.resolve("demo.yml"), "pages: [broken");
        var handle = engine.open(owner.plugin, client.player, "demo", Map.of("status", "test"), callbacks::add, closed::add);
        check(host.begins == 1 && host.ends == 0 && host.masks == 1 && host.unmasks == 0,
            "camera and HUD mask begin before initial presentation");
        check(handle.active() && renderer.active(client.id), "open uses restored cache even when source YAML is broken");
        int hide = host.hides;
        String stale = clickAt(host.body(client.id), 172, 101);
        engine.click(client.player, stale);
        check(handle.page().equals("detail") && closed.isEmpty() && host.hides == hide, "open action changes page without closing session");
        UUID identity = handle.id();
        engine.click(client.player, stale);
        check(handle.page().equals("detail"), "old page token cannot navigate current page");
        engine.click(client.player, clickAt(host.body(client.id), 86, 127));
        check(handle.page().equals("demo") && handle.id().equals(identity) && closed.isEmpty(), "back preserves handle identity");
        check(host.begins == 1 && host.ends == 0, "page navigation does not restart spectator camera");
        String ping = clickAt(host.body(client.id), 58, 101);
        engine.click(second.player, ping);
        check(callbacks.isEmpty(), "another UUID cannot consume action");
        engine.click(client.player, ping);
        engine.click(client.player, ping);
        check(callbacks.size() == 1 && callbacks.getFirst().value().equals("ping"), "one-use action dispatches actual callback once");
        int spawns = spawnCount(packets);
        handle.update(Map.of("status", "changed"));
        check(spawnCount(packets) == spawns, "text update uses metadata, no new geometry/entities");
        check(packets.getLast() instanceof WrapperPlayServerEntityMetadata, "text callback changes actual display metadata");
        int metadataBefore = (int) packets.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance).count();
        handle.update(Map.of("status", "changed"));
        check(packets.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance).count() == metadataBefore,
            "repeating the same text value sends no display metadata");
        String inFlight = clickAt(host.body(client.id), 58, 101);
        int dialogs = host.corners.size();
        var beforeTyping = engine.stamp(client.id);
        for (String typed : List.of("t", "ty", "typ", "typing")) handle.update(Map.of("status", typed));
        check(host.corners.size() == dialogs && engine.stamp(client.id).sameDialog(beforeTyping)
                && !engine.stamp(client.id).equals(beforeTyping),
            "value-only updates keep the Dialog on the client (no resend, same nonce) but still advance the stamp");
        engine.click(client.player, inFlight);
        check(callbacks.size() == 2 && callbacks.getLast().value().equals("ping"),
            "a click sent from the Dialog before several text updates still runs");
        engine.click(client.player, inFlight);
        check(callbacks.size() == 2, "the kept token is still used once");
        handle.update(Map.of("status", "after click"));
        check(host.corners.size() == dialogs + 1 && !engine.stamp(client.id).sameDialog(beforeTyping),
            "once its token is taken the menu gets a fresh Dialog with a new nonce");
        rejects(() -> handle.open("detail", Map.of("bad", "a\rb")), "open with bad values is rejected");
        check(handle.page().equals("demo"), "rejected open with values keeps the page");
        int switchDialogs = host.corners.size();
        handle.open("detail", Map.of("status", "switched"));
        check(handle.page().equals("detail") && host.corners.size() == switchDialogs + 1,
            "open with values switches the page with a single Dialog");
        check(handle.back() && handle.page().equals("demo"), "back after open with values returns to the first page");
        var pagesBefore = engine.pages();
        check(engine.pages() == pagesBefore && pagesBefore.contains("demo"), "pages() is one shared set per compiled state");
        boolean pagesWritable;
        try { pagesBefore.add("x"); pagesWritable = true; } catch (UnsupportedOperationException expected) { pagesWritable = false; }
        check(!pagesWritable, "pages() is read-only");
        rejects(() -> engine.reload(layouts), "bad YAML rejects reload");
        check(engine.pages() == pagesBefore, "failed reload keeps the page set");
        check(handle.active() && Arrays.equals(before, Files.readAllBytes(dir.resolve("cache.json.gz"))),
            "failed reload retains live menu and previous disk cache");
        var oldStamp = engine.stamp(client.id);
        handle.open("detail");
        engine.replaced(client.id, oldStamp);
        check(handle.active(), "late replacement cannot close newer page");
        engine.replaced(client.id, engine.stamp(client.id));
        check(!handle.active() && !renderer.active(client.id) && host.hides == hide,
            "foreign Dialog replacement destroys entities without clearing replacement Dialog");
        check(closed.size() == 1 && closed.getFirst().reason() == LumaMenuApi.Reason.REPLACED, "close notification once");
        rejects(() -> handle.update(Map.of("status", "late")), "stale Java handle cannot republish");
        Files.copy(Path.of("src/test/resources/fixtures/demo.yml"), layouts.resolve("demo.yml"), StandardCopyOption.REPLACE_EXISTING);
        var next = engine.open(owner.plugin, client.player, "demo", Map.of(), callbacks::add, closed::add);
        engine.reload(layouts);
        check(!next.active() && engine.activeCount() == 0 && cache.read().pages().keySet().equals(Layouts.load(layouts).keySet()),
            "successful reload persists new cache before invalidating old sessions");
        check(engine.pages() != pagesBefore && engine.pages().equals(Layouts.load(layouts).keySet().stream()
                .filter(id -> !id.contains(Themes.VARIANT)).collect(java.util.stream.Collectors.toSet())),
            "successful reload replaces the page set");

        var damaged = engine.open(owner.plugin, client.player, "demo", Map.of(), callbacks::add, closed::add);
        var damageListener = damageListener(engine, owner.plugin);
        var source = (org.bukkit.damage.DamageSource) Proxy.newProxyInstance(MenuChecks.class.getClassLoader(),
            new Class[]{org.bukkit.damage.DamageSource.class}, (proxy, method, args) -> defaults(method.getReturnType()));
        var damage = new EntityDamageByEntityEvent(second.player, client.player,
            EntityDamageEvent.DamageCause.ENTITY_ATTACK, source,
            new EnumMap<>(Map.of(EntityDamageEvent.DamageModifier.BASE, 4d)),
            new EnumMap<>(Map.<EntityDamageEvent.DamageModifier, com.google.common.base.Function<? super Double, Double>>
                of(EntityDamageEvent.DamageModifier.BASE, ignored -> 0d)), false);
        damage.setCancelled(true);
        damageListener.callEvent(damage);
        check(damaged.active() && renderer.active(client.id), "cancelled attacks leave the menu open");
        damage.setCancelled(false);
        String damagedToken = clickAt(host.body(client.id), 58, 101);
        int damageHides = host.hides, damageEnds = host.ends, damageClosed = closed.size();
        damageListener.callEvent(damage);
        check(!damaged.active() && !renderer.active(client.id) && engine.stamp(client.id) == null
            && host.hides == damageHides + 1 && host.ends == damageEnds + 1,
            "damage forcibly clears Dialog, display entities, tokens and spectator state");
        check(closed.size() == damageClosed + 1 && closed.getLast().reason() == LumaMenuApi.Reason.DAMAGED,
            "damage notifies the owner with its own close reason");
        int damageCallbacks = callbacks.size();
        engine.click(client.player, damagedToken);
        engine.close(client.player, LumaMenuApi.Reason.PLAYER_DIED, true);
        check(callbacks.size() == damageCallbacks && closed.size() == damageClosed + 1
            && host.ends == damageEnds + 1, "late clicks or death cannot revive or close a damaged menu twice");
        engine.measure(client.player);
        damageListener.callEvent(damage);
        check(engine.activeCount() == 0 && !renderer.active(client.id)
            && align.get(client.id).equals(MAPPING), "attack also closes calibration without overwriting its saved mapping");

        var permissions = engine.open(owner.plugin, client.player, "demo", Map.of(), callbacks::add, closed::add);
        client.permitted = false;
        engine.tick();
        check(!permissions.active() && !renderer.active(client.id), "permission revocation cleans public menu");
        client.permitted = true;
        var world = engine.open(owner.plugin, client.player, "demo", Map.of(), callbacks::add, closed::add);
        client.worldId = UUID.randomUUID();
        engine.tick();
        check(!world.active() && !renderer.active(client.id), "world change cleans packet entities");
        var owned = engine.open(owner.plugin, client.player, "demo", Map.of(), callbacks::add, closed::add);
        owner.enabled = false;
        engine.ownerDisabled(owner.plugin);
        check(!owned.active() && !renderer.active(client.id), "owner disable revokes session and entities");
        owner.enabled = true;
        var quitting = engine.open(owner.plugin, client.player, "demo", Map.of(), callbacks::add, closed::add);
        client.online = false;
        engine.tick();
        check(!quitting.active() && !renderer.active(client.id), "disconnect removes session without writes to disconnected client");
        client.online = true;
        engine.measure(client.player);
        var standardProbe = host.body(client.id);
        check(noClickAt(standardProbe, 445, 4) && noClickAt(standardProbe, 449, 4)
            && !GsonComponentSerializer.gson().serialize(standardProbe).contains("lumamenu:chrome"),
            "the calibration probe draws no Dialog X");
        var standardRange = clickAt(standardProbe, 330, 4);
        engine.click(client.player, standardRange);
        var expandedProbe = host.body(client.id);
        check(expandedProbe != standardProbe
            && glyphs(expandedProbe).stream().filter("newline"::equals).count() == Calibration.PROBE_ROWS - 1
            && GsonComponentSerializer.gson().serialize(expandedProbe).contains("当前定位范围：2/"),
            "the range action re-sends the same 16-row probe for the next range");
        engine.click(client.player, standardRange);
        check(host.body(client.id) == expandedProbe && renderer.active(client.id), "changing range invalidates the old actions");
        check(noClickAt(expandedProbe, 445, 4), "the re-sent probe has no Dialog X either");
        check(!host.escapes.getLast(), "the calibration Dialog cannot be closed with Esc");
        engine.close(client.player);
        check(align.get(client.id).equals(MAPPING) && !renderer.active(client.id), "a closed calibration preserves the previous mapping");
        int calibrationStart = packets.size();
        engine.measure(client.player);
        for (int target = 0; target < 4; target++) {
            float previousSize = Float.POSITIVE_INFINITY;
            for (int round = 0; round < 3; round++) {
                int m = packets.size() - 1;
                while (!(packets.get(m) instanceof WrapperPlayServerSetPassengers mount && mount.getEntityId() == 4321)) m--;
                check(((WrapperPlayServerSetPassengers) packets.get(m)).getPassengers().length == 3
                    && packets.get(m + 2) instanceof WrapperPlayServerCamera,
                    "calibration displays and the camera rig ride the viewer, then the camera moves onto the rig");
                // What the client shows now: refinement clicks move the backing and cross in place.
                var live = live(packets.subList(calibrationStart, packets.size()));
                check(live.values().stream().filter(entity -> entity.type() == EntityTypes.INTERACTION).count() == 2,
                    "one camera rig for the whole calibration");
                var shown = live.entrySet().stream().filter(entity -> entity.getValue().type() != EntityTypes.INTERACTION).toList();
                check(shown.size() == 2 && shown.getFirst().getValue().type() == EntityTypes.TEXT_DISPLAY,
                    "calibration backing missing: a dark TextDisplay background must precede the cross");
                var marker = shown.getLast().getValue().metadata(shown.getLast().getKey());
                var size = (com.github.retrooper.packetevents.util.Vector3f) value(marker.getEntityMetadata(), 12);
                var backing = shown.getFirst().getValue().metadata(shown.getFirst().getKey());
                var backingSize = (com.github.retrooper.packetevents.util.Vector3f) value(backing.getEntityMetadata(), 12);
                check(value(backing.getEntityMetadata(), 25).equals(0xFF202020),
                    "white calibration target always has an opaque dark background");
                // The backing is a 1x10 text-pixel background: its centre is half its size past the origin.
                float backingWidth = backingSize.getX() * Transforms.TEXT_PIXEL, backingHeight = backingSize.getY() * .25f;
                var backingOrigin = viewOrigin(backing, client.eye).add(backingWidth / 2, backingHeight / 2, 0);
                var markerOrigin = viewOrigin(marker, client.eye);
                double backgroundDepth = -backingOrigin.z, markerDepth = -markerOrigin.z;
                check(backgroundDepth > markerDepth && markerDepth >= .05,
                    "backing stays behind the cross and both clear the near plane");
                near(backingWidth / backgroundDepth / (size.getX() / markerDepth), 1.5,
                    "native backing gives the same horizontal contrast margin at every refinement size");
                near(backingHeight / backgroundDepth / (size.getY() / markerDepth), 1.5,
                    "native backing gives the same vertical contrast margin at every refinement size");
                near(backingOrigin.x / backgroundDepth, markerOrigin.x / markerDepth, "backing and marker projected X match");
                near(backingOrigin.y / backgroundDepth, markerOrigin.y / markerDepth, "backing and marker projected Y match");
                near(size.getX(), .004 / (1 << round), "each calibration point starts large then halves after each refinement click");
                check(size.getX() < previousSize && size.getX() == size.getY() && size.getX() == size.getZ(),
                    "encoded visible crosshair shrinks uniformly, not only its hidden hit area");
                previousSize = size.getX();
                // Click where this client sees the cross (the second target adapts to the first click).
                var point = MAPPING.project(new Calibration.Point(markerOrigin.x / markerDepth, -markerOrigin.y / markerDepth));
                int rows = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(host.body(client.id)).split("\n", -1).length;
                check(rows == (target < 2 ? Calibration.PROBE_ROWS : Calibration.Attempt.heightRows(327)),
                    "top corners on the probe, bottom corners on the tall body");
                // On a 327-high screen the tall body is pinned to the bottom.
                int y = target < 2 ? (int) point.y()
                    : (int) Math.floor(Calibration.PROBE_TOP + point.y() - 10 - (327 - 23 - 9 * rows));
                if (target == 3 && round == 2) {
                    // The finishing click must not wait for the multi-second disk cache write: hold the writer busy
                    // (released by a watchdog after 10 s) and the click still returns at once.
                    var hold = new java.util.concurrent.CountDownLatch(1);
                    cache.writer().execute(() -> {
                        try { hold.await(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                    });
                    var watchdog = new Thread(() -> {
                        try { Thread.sleep(10_000); } catch (InterruptedException ignored) { return; }
                        hold.countDown();
                    });
                    watchdog.setDaemon(true);
                    watchdog.start();
                    long started = System.nanoTime();
                    engine.click(client.player, clickAt(host.body(client.id), (int) point.x(), y));
                    long waited = (System.nanoTime() - started) / 1_000_000;
                    check(waited < 5_000, "finishing a calibration does not wait for the disk cache write (" + waited + " ms)");
                    hold.countDown();
                    watchdog.interrupt();
                    cache.flush();
                } else engine.click(client.player, clickAt(host.body(client.id), (int) point.x(), y));
            }
        }
        check(new Calibration.Store(dir.resolve("calibration.properties")).get(client.id) != null
            && !renderer.active(client.id), "twelve encoded clicks save calibration and clean marker plus backing");
        var savedPresets = new Calibration.Store(dir.resolve("calibration.properties")).presets();
        check(savedPresets.list(client.id).size() == 1 && savedPresets.active(client.id) == 1
            && savedPresets.list(client.id).getFirst().name().equals("预设 1")
            && savedPresets.list(client.id).getFirst().mapping().equals(align.get(client.id))
            && savedPresets.list(client.id).getFirst().frame().equals(align.frame(client.id)),
            "a finished calibration is stored as the first free preset and put in use");
        check(new Calibration.Store(dir.resolve("calibration.properties")).frame(client.id).screen() > 0
            && Math.abs(align.get(client.id).oy() - (MAPPING.oy() + .5 + Calibration.PROBE_TOP
                - align.frame(client.id).top())) < 1, "a new calibration is saved as v4 with its frame offset");
        check(cache.read().profiles().isEmpty(), "player profiles are never written to the disk cache");
        check(engine.profileCount() == 1 && engine.profileMappings() == 1,
            "calibration points the player's profile at the new mapping");
        check(engine.profileEntries() <= 2 && engine.profileEntries() < engine.pages().size(),
            "calibration builds nothing ahead: only pages already shown under the mapping are kept ("
                + engine.profileEntries() + " entries, " + engine.pages().size() + " pages)");
        check(host.errors.isEmpty(), "normal navigation/calibration reports no operation failures");
        check(host.begins == host.ends && host.masks == host.unmasks && host.masks > 0,
            "all session cleanup paths end their camera and HUD mask exactly once");
        var own = engine.open(owner.plugin, client.player, "demo", Map.of(), callbacks::add, closed::add);
        check(!GsonComponentSerializer.gson().serialize(host.body(client.id)).contains("lumamenu:chrome") && host.corners.getLast(),
            "a page with its own close button gets no Dialog × and keeps Esc off");
        own.open("coordinates");
        check(GsonComponentSerializer.gson().serialize(host.body(client.id)).contains("lumamenu:chrome"),
            "a page without a close control keeps the Dialog ×");
        engine.close(client.player);
        boolean[] gone = {false};
        engine.afterClose(client.player, () -> gone[0] = true);
        check(gone[0] && !renderer.leaving(client.player), "afterClose runs at once when no closed menu is leaving the screen");
        var guarded = parse("format: 4\nid: test\npages:\n  test:\n    elements: {c: {button: x, size: [40, 20], at: [50, 50], permission: staff, click: close}, t: {button: y, size: [40, 20], at: [150, 50], click: 'callback: t'}}").get("test");
        check(MenuEngine.ownClose(guarded, Set.of(0, 1)) && !MenuEngine.ownClose(guarded, Set.of(1)),
            "a close button the player may not use does not remove the Dialog ×");
        host.corner = false;
        var footer = engine.open(owner.plugin, client.player, "demo", Map.of(), callbacks::add, closed::add);
        check(!GsonComponentSerializer.gson().serialize(host.body(client.id)).contains("lumamenu:chrome"),
            "disabled corner-close emits no Dialog X");
        check(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(host.body(client.id)).split("\n", -1).length == align.frame(client.id).rows() - 2
            && !host.corners.getLast(), "native close page drops two body rows to keep the calibrated body Y");
        engine.click(client.player, identifier(host.exits.get(client.id)));
        check(!footer.active() && host.begins == host.ends, "footer callback restores cleanup when option is off");
        host.failShow = true;
        rejects(() -> engine.open(owner.plugin, client.player, "demo", Map.of(), callbacks::add, closed::add),
            "failed dialog presentation propagates");
        check(engine.activeCount() == 0 && host.begins == host.ends && !renderer.active(client.id),
            "presentation failure also restores camera and destroys displays");
    }

    private static RegisteredListener damageListener(MenuEngine engine, Plugin owner) throws Exception {
        // No server plugin loader in the offline fixture; execute the real handler through Bukkit dispatch.
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        var unsafe = (sun.misc.Unsafe) field.get(null);
        var plugin = (LumaMenuPlugin) unsafe.allocateInstance(LumaMenuPlugin.class);
        var engineField = LumaMenuPlugin.class.getDeclaredField("engine");
        engineField.setAccessible(true);
        engineField.set(plugin, engine);
        var method = LumaMenuPlugin.class.getMethod("damage", EntityDamageEvent.class);
        var handler = method.getAnnotation(EventHandler.class);
        return new RegisteredListener(plugin, (listener, event) -> {
            try { method.invoke(listener, event); }
            catch (ReflectiveOperationException error) { throw new org.bukkit.event.EventException(error); }
        }, handler.priority(), owner, handler.ignoreCancelled());
    }

    private static void coordinates() throws Exception {
        Path dir = Files.createTempDirectory(root, "coordinates-");
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        Calibration.Store align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        MenuCache cache = new MenuCache(dir.resolve("compiled.json.gz"));
        var pages = demo();
        cache.save(MenuCache.compile(pages, align.all()));
        byte[] before = Files.readAllBytes(dir.resolve("compiled.json.gz"));
        List<PacketWrapper<?>> packets = new ArrayList<>();
        DisplayRenderer renderer = displays((p, packet) -> { serialize(packet); packets.add(packet); });
        MenuEngine engine = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        engine.demo(client.player, "demo");
        UUID session = engine.stamp(client.id).session();
        int hides = host.hides;
        engine.click(client.player, clickAt(host.body(client.id), 286, 101));
        check(engine.stamp(client.id).session().equals(session) && host.hides == hides,
            "coordinate menu opens from demo in the existing Dialog session");
        var page = pages.get("coordinates");
        dialogInspection(host.body(client.id));
        check(page.controls().stream().allMatch(c -> c.actions().contains("callback: probe")),
            "coordinate page has no bottom buttons");
        check(page.bodyWidth() == 462 && page.surfaceRows() == 20 && page.surfaceAdvance() == 454,
            "coordinate page uses normal Dialog framing");
        check(page.visuals().stream().filter(v -> v.id().startsWith("ruler/x")).count() == 47
                && page.visuals().stream().filter(v -> v.id().startsWith("ruler/y")).count() == 19,
            "crosshair ruler retains exact 10-unit ticks");
        check(page.visuals().stream().anyMatch(v -> v.id().equals("title") && v.y() < 0)
                && page.visuals().stream().anyMatch(v -> v.id().equals("result") && v.y() < 0),
            "coordinate labels extend above the grid instead of occupying test space");
        check(page.controls().stream().allMatch(c -> c.box().x() >= 0 && c.box().y() >= 0
                && c.box().x() + c.box().width() <= 452 && c.box().y() + c.box().height() <= 180),
            "all coordinate callbacks stay inside the white frame");
        String[][] covered = new String[180][452];
        for (var region : page.regions()) {
            var box = region.box();
            for (int y = box.y(); y < box.y() + box.height(); y++)
                for (int x = box.x(); x < box.x() + box.width(); x++) {
                    if (covered[y][x] != null) throw new AssertionError("grid regions overlap at " + x + "," + y);
                    covered[y][x] = page.controls().get(region.control()).id();
                }
        }
        for (int y = 0; y < 180; y++) for (int x = 0; x < 452; x++)
            if (!("ruler/r" + ((y + 5) / 10) + "c" + ((x + 5) / 10)).equals(covered[y][x]))
                throw new AssertionError("full grid missing or wrong cell at " + x + "," + y);
        check(true, "all 81360 canvas pixels map to the nearest 10-unit cross");
        check(page.controls().stream().filter(c -> c.actions().contains("callback: probe")).count() == 874,
            "every one of the 46×19 reachable grid crosses has a callback");
        int originX = 0, originY = 0;
        check(host.bodyWidths.get(client.id) == 462, "host receives the normal Dialog body width");
        int probeIndex = 0;
        for (var control : page.controls()) {
            if (!control.actions().contains("callback: probe")) continue;
            var box = control.box();
            String[] cell = control.id().substring("ruler/r".length()).split("c");
            int cx = Integer.parseInt(cell[1]) * 10, cy = Integer.parseInt(cell[0]) * 10;
            check(box.x() == Math.max(0, cx - 5) && box.y() == Math.max(0, cy - 5)
                    && box.x() + box.width() == Math.min(452, cx + 5)
                    && box.y() + box.height() == Math.min(180, cy + 5),
                "ten-unit cross hit square is clipped only at the canvas boundary");
            if (probeIndex++ % 50 != 0 && cx != 0 && cx != 450 && cy != 0 && cy != 180) continue;
            String range = control.id() + " · X " + box.x() + ".." + (box.x() + box.width() - 1)
                + " / Y " + box.y() + ".." + (box.y() + box.height() - 1);
            for (int x : List.of(box.x(), box.x() + box.width() - 1))
                for (int y : List.of(box.y(), box.y() + box.height() - 1)) {
                    if (x >= 442 && y < 9) continue;
                    int spawns = spawnCount(packets), start = packets.size();
                    engine.click(client.player, clickAt(host.body(client.id), x - originX, y - originY));
                    check(spawnCount(packets) == spawns, "probe updates text without respawning or rebuilding geometry");
                    check(packets.stream()
                        .filter(WrapperPlayServerEntityMetadata.class::isInstance).map(WrapperPlayServerEntityMetadata.class::cast)
                        .filter(packet -> packet.getEntityMetadata().stream()
                            .anyMatch(d -> d.getIndex() == 23 && d.getValue() instanceof Component))
                        .reduce((first, second) -> second)
                        .map(packet -> ((Component) value(packet.getEntityMetadata(), 23))
                            .equals(TextLayout.component(range, 0x404040, TextLayout.Format.DEFAULT)))
                        .orElse(false), "click on each visible corner reports that cell's cached inclusive bounds");
                    check(start == packets.size() || packets.subList(start, packets.size()).stream()
                        .filter(WrapperPlayServerEntityMetadata.class::isInstance).count() <= 1,
                        "a probe click sends at most the one changed text, and nothing when the text is unchanged");
                }
        }
        var centerProbe = page.controls().stream().filter(c -> c.id().equals("ruler/r9c23")).findFirst().orElseThrow().box();
        String stale = clickAt(host.body(client.id), centerProbe.x() - originX, centerProbe.y() - originY);
        engine.click(client.player, identifier(host.exits.get(client.id)));
        engine.demo(client.player, "demo");
        int start = packets.size();
        engine.click(client.player, stale);
        check(packets.size() == start && !engine.stamp(client.id).session().equals(session),
            "Esc closes coordinates and old callbacks cannot update a later demo");
        check(Arrays.equals(before, Files.readAllBytes(dir.resolve("compiled.json.gz"))),
            "coordinate opens, probes and back do not rewrite the saved transform cache");
        engine.close(client.player);
        engine.demo(client.player, "coordinates");
        engine.measure(client.player);
        engine.click(client.player, identifier(host.exits.get(client.id)));
        check(align.get(client.id).equals(MAPPING) && !renderer.active(client.id),
            "coordinate recalibration cancellation preserves saved mapping and cleans displays");
        check(host.errors.isEmpty(), "coordinate flow reports no operation failures");
    }

    private static int spawnCount(List<PacketWrapper<?>> packets) {
        return (int) packets.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance).count();
    }

    private static void renderModes() throws Exception {
        Path dir = Files.createTempDirectory(root, "render-modes-");
        Client first = new Client(), second = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        Path preferencesFile = dir.resolve("render-modes.properties");
        var preferences = new RenderPreferences(preferencesFile);
        check(preferences.get(first.id) == RenderMode.COMPATIBLE, "new players default to compatible mode");
        preferences.save(first.id, RenderMode.ENHANCED);
        preferences = new RenderPreferences(preferencesFile);
        check(preferences.get(first.id) == RenderMode.ENHANCED
            && preferences.get(second.id) == RenderMode.COMPATIBLE, "personal mode survives real file reload without affecting others");
        rejects(() -> RenderMode.parse("auto"), "no unsupported shaderpack autodetection mode");
        var calibration = new Calibration.Store(dir.resolve("calibration.properties"));
        calibration.save(first.id, MAPPING);
        calibration.save(second.id, MAPPING);
        var pages = demo();
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        var state = MenuCache.compile(pages, calibration.all(), 2);
        cache.save(state);
        check(cache.read().equals(state), "both rendering profiles and hit caches survive disk restore");
        var legacy = new Gson().toJsonTree(state).getAsJsonObject();
        legacy.remove("enhancedProfiles");
        check(new Gson().fromJson(legacy, MenuCache.State.class).equals(state),
            "old format-2 cache adds enhanced profiles from saved data, not YAML");
        var unflagged = new Gson().toJsonTree(state).getAsJsonObject();
        unflagged.getAsJsonObject("pages").entrySet()
            .forEach(entry -> entry.getValue().getAsJsonObject().remove("lookDown"));
        unflagged.remove("lookDownProfiles");
        var restoredPages = new Gson().fromJson(unflagged, MenuCache.State.class).pages();
        check(restoredPages.keySet().equals(pages.keySet()) && restoredPages.values().stream().noneMatch(Layouts.Page::lookDown)
            && restoredPages.get("demo").visuals().equals(pages.get("demo").visuals()),
            "format-4 cache written before look-down restores level pages without recompiling");
        List<DisplayRenderer.Prepared> nativeFixtures = new ArrayList<>();
        for (var page : pages.values()) {
            var compatible = state.profiles().get(MAPPING.key()).get(page.id());
            var enhanced = state.prepared(MAPPING, page.id(), RenderMode.ENHANCED);
            nativeFixtures.addAll(enhanced);
            for (int i = 0; i < compatible.size(); i++) {
                var a = compatible.get(i); var b = enhanced.get(i);
                check(a.visual().equals(b.visual()) && a.qx() == b.qx() && a.qy() == b.qy()
                    && a.qz() == b.qz() && a.qw() == b.qw() && a.rqx() == b.rqx()
                    && a.rqy() == b.rqy() && a.rqz() == b.rqz() && a.rqw() == b.rqw(),
                    "enhanced mode retains the original authored XYZ without view-ray compensation");
                if (!Set.of("item", "block").contains(a.visual().kind())) {
                    check(Math.abs(b.sx() - a.sx() / a.depth()) <= Math.ulp(b.sx()),
                        "orthographic plane/text X cancels layer depth within float storage precision");
                    check(Math.abs(b.sy() - a.sy() / a.depth()) <= Math.ulp(b.sy()),
                        "orthographic plane/text Y cancels layer depth within float storage precision");
                }
                check(b.depth() - b.halfDepth() >= .249 && b.depth() + b.halfDepth() < 63,
                    "complete enhanced bounds stay inside reserved range");
                if (i > 0) {
                    var previous = enhanced.get(i - 1);
                    check(previous.depth() - previous.halfDepth() > b.depth() + b.halfDepth(),
                        "all model bounds stay in front of the prior layer");
                }
            }
            rotatedFixture("enhanced-" + page.id(), page, state.hit(MAPPING, page.id(), RenderMode.ENHANCED));
        }
        List<PacketWrapper<?>> nativePackets = new ArrayList<>();
        var nativeRenderer = displays((p, packet) -> { serialize(packet); nativePackets.add(packet); });
        nativeRenderer.show(first.player, nativeFixtures, Map.of(), RenderMode.ENHANCED);
        JsonArray nativeData = new JsonArray();
        var enhancedByPitch = translationsByPitch(nativeFixtures, RenderMode.ENHANCED, new float[]{-89, -35, 0, 47, 89});
        int nativeIndex = 0;
        for (var packet : nativePackets) if (packet instanceof WrapperPlayServerEntityMetadata metadata) {
            if (nativeIndex == nativeFixtures.size()) break; // the camera rig follows the displays
            var entry = new Gson().toJsonTree(nativeFixtures.get(nativeIndex)).getAsJsonObject();
            entry.add("encodedTranslationByPitch", enhancedByPitch.get(nativeIndex++));
            for (var data : metadata.getEntityMetadata()) {
                if (data.getIndex() == 11 || data.getIndex() == 12) {
                    var vector = (com.github.retrooper.packetevents.util.Vector3f) data.getValue();
                    entry.add(data.getIndex() == 11 ? "encodedTranslation" : "encodedScale",
                        new Gson().toJsonTree(new float[]{vector.getX(), vector.getY(), vector.getZ()}));
                }
            }
            nativeData.add(entry);
        }
        nativeRenderer.close(first.player);
        Files.writeString(Path.of("build/native-evidence/enhanced-transforms.json"), nativeData.toString());
        var compatibleFixtures = ViewFacingChecks.run(Path.of("build/native-evidence"));
        nativePackets.clear();
        nativeRenderer.show(first.player, compatibleFixtures, Map.of(), RenderMode.COMPATIBLE);
        JsonArray compatibleData = new JsonArray();
        var compatibleByPitch = translationsByPitch(compatibleFixtures, RenderMode.COMPATIBLE, new float[]{-90, -35, 0, 47, 90});
        nativeIndex = 0;
        for (var packet : nativePackets) if (packet instanceof WrapperPlayServerEntityMetadata metadata) {
            if (nativeIndex == compatibleFixtures.size()) break; // the camera rig follows the displays
            var entry = new Gson().toJsonTree(compatibleFixtures.get(nativeIndex)).getAsJsonObject();
            entry.add("encodedTranslationByPitch", compatibleByPitch.get(nativeIndex++));
            for (var data : metadata.getEntityMetadata()) {
                if (data.getIndex() == 11 || data.getIndex() == 12) {
                    var vector = (com.github.retrooper.packetevents.util.Vector3f) data.getValue();
                    entry.add(data.getIndex() == 11 ? "encodedTranslation" : "encodedScale",
                        new Gson().toJsonTree(new float[]{vector.getX(), vector.getY(), vector.getZ()}));
                } else if (data.getIndex() == 13 || data.getIndex() == 14) {
                    var q = (com.github.retrooper.packetevents.util.Quaternion4f) data.getValue();
                    entry.add(data.getIndex() == 13 ? "encodedLeft" : "encodedRight",
                        new Gson().toJsonTree(new float[]{q.getX(), q.getY(), q.getZ(), q.getW()}));
                }
            }
            compatibleData.add(entry);
        }
        nativeRenderer.close(first.player);
        Files.writeString(Path.of("build/native-evidence/compatible-transforms.json"), compatibleData.toString());
        List<PacketWrapper<?>> packets = new ArrayList<>();
        var renderer = displays((player, packet) -> { serialize(packet); packets.add(packet); });
        var engine = new MenuEngine(owner.plugin, host, renderer, calibration, cache, cache.read(), preferences);
        List<LumaMenuApi.Action> callbacks = new ArrayList<>();
        var one = engine.open(owner.plugin, first.player, "demo", Map.of(), callbacks::add, closed -> {});
        var two = engine.open(owner.plugin, second.player, "demo", Map.of(), callbacks::add, closed -> {});
        var scale = packets.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).flatMap(p -> p.getEntityMetadata().stream())
            .filter(d -> d.getIndex() == 12).map(d -> (com.github.retrooper.packetevents.util.Vector3f) d.getValue()).toList();
        check(scale.stream().anyMatch(s -> s.getX() >= 100)
            && scale.stream().anyMatch(s -> s.getX() > 0 && s.getX() < 100),
            "coexisting players receive distinct enhanced and compatible transform metadata");
        byte[] cached = Files.readAllBytes(dir.resolve("compiled.json.gz"));
        String stale = clickAt(host.body(first.id), 58, 101);
        engine.mode(first.player, RenderMode.COMPATIBLE);
        check(one.active() && two.active() && one.page().equals("demo")
            && engine.mode(first.player) == RenderMode.COMPATIBLE, "switch preserves both active handles and page");
        check(engine.mode(second.player) == RenderMode.COMPATIBLE && host.begins == 2 && host.ends == 0,
            "switch does not restart spectator or alter other player");
        engine.click(first.player, stale);
        check(callbacks.isEmpty(), "switch invalidates previous mode action tokens");
        engine.click(first.player, clickAt(host.body(first.id), 58, 101));
        check(callbacks.size() == 1, "switch publishes working action tokens for same page");
        for (RenderMode mode : RenderMode.values()) {
            engine.mode(first.player, mode);
            one.open("transforms");
            var hit = state.hit(MAPPING, "transforms", mode);
            var region = hit.regions().stream().filter(r ->
                pages.get("transforms").controls().get(r.control()).clickable()
                    && !pages.get("transforms").controls().get(r.control()).actions().isEmpty())
                .findFirst().orElseThrow();
            int count = callbacks.size();
            engine.click(first.player, clickAt(host.body(first.id),
                region.box().x(), region.box().y()));
            check(callbacks.size() == count + 1, "mode-specific transformed hit reaches actual callback: " + mode);
        }
        check(Arrays.equals(cached, Files.readAllBytes(dir.resolve("compiled.json.gz"))),
            "open/switch/navigation do not rewrite or recompute the compiled disk cache");
        engine.close(first.player);
        engine.close(second.player);
        var restarted = new MenuEngine(owner.plugin, host, renderer, calibration, cache, cache.read(),
            new RenderPreferences(preferencesFile));
        check(restarted.mode(first.player) == RenderMode.ENHANCED, "engine restart retains selected enhanced mode");
        var restoredHandle = restarted.open(owner.plugin, first.player, "transforms", Map.of(), a -> {}, c -> {});
        check(restoredHandle.active(), "restart opens directly from persisted enhanced profile");
        restarted.close(first.player);
        Path blockedFile = dir.resolve("blocked");
        var blocked = new RenderPreferences(blockedFile);
        Files.createDirectory(blockedFile);
        rejects(() -> blocked.save(first.id, RenderMode.ENHANCED), "failed mode publication reports failure");
        check(blocked.get(first.id) == RenderMode.COMPATIBLE && Files.isDirectory(blockedFile),
            "failed preference publication leaves last in-memory and disk state intact");
        var failureEngine = new MenuEngine(owner.plugin, host, renderer, calibration, cache, state, blocked);
        var old = failureEngine.open(owner.plugin, first.player, "demo", Map.of(), a -> {}, c -> {});
        rejects(() -> failureEngine.mode(first.player, RenderMode.ENHANCED), "failed preference save stops switch");
        check(old.active() && failureEngine.mode(first.player) == RenderMode.COMPATIBLE,
            "failed save preserves existing menu and rendering mode");
        failureEngine.close(first.player);
    }

    private static String plain(List<TextLayout.Glyph> line) {
        var out = new StringBuilder();
        for (var glyph : line) out.appendCodePoint(glyph.codepoint());
        return out.toString();
    }
    private static void themes() throws Exception {
        Path dir = root.resolve("themes");
        Path layouts = dir.resolve("layouts"), images = dir.resolve("images/theme/rift");
        Files.createDirectories(layouts);
        Files.createDirectories(images);
        for (String theme : List.of("rift", "parchment")) {
            Files.createDirectories(images.resolveSibling(theme));
            for (String corner : List.of("tl", "tr", "bl", "br"))
                Files.copy(Path.of("src/test/fixtures/images/theme/" + theme + "/corner-" + corner + ".png"),
                    images.resolveSibling(theme).resolve("corner-" + corner + ".png"), StandardCopyOption.REPLACE_EXISTING);
        }
        Files.copy(Path.of("src/test/fixtures/themes.yml"), dir.resolve("themes.yml"), StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(dir.resolve("themes.yml"), Files.readString(dir.resolve("themes.yml"))
            + "  dusk:\n    colors: {accent: '#112233'}\n");
        check(Themes.load(dir.resolve("themes.yml")).get(null).color("panel") == 0xF8F6FD
            && Themes.load(dir.resolve("themes.yml")).get("dusk").color("accent") == 0x112233
            && Themes.load(dir.resolve("themes.yml")).get("dusk").color("text") == 0x404040
            && Themes.load(dir.resolve("missing.yml")).get(null).color("accent") == 0x4F8A2B,
            "themes start from the built-in vanilla colors and override only what they name");
        var listed = Themes.load(dir.resolve("themes.yml"));
        check(listed.names().equals(List.of("rift", "parchment", "dusk")) && listed.fallback().equals("rift"),
            "a themes.yml that lists themes offers only those, so the built-in vanilla is not added");
        var bundled = Themes.load(Path.of("src/main/resources/defaults/zh_CN/themes.yml"));
        check(bundled.names().equals(List.of("vanilla", "end")) && bundled.fallback().equals("vanilla")
            && bundled.get(null).equals(Themes.builtIn().get(null))
            && Themes.load(dir.resolve("missing.yml")).names().equals(List.of("vanilla")),
            "the bundled themes.yml spells out the built-in vanilla theme as default, plus the end theme");
        var end = bundled.get("end");
        check(end.label().equals("末地") && end.clickSound().equals("item.chorus_fruit.teleport-0.25-1.6")
            && end.color("panel") == 0x1B1526 && end.color("header-gem") == 0x3FBFA0 && end.has("panel-inset")
            && !end.has("panel-shade") && end.corner().isEmpty(), "the bundled end theme: void panel, ender-eye gem, chorus click");
        check(listed.get("rift").color("button-text") == listed.get("rift").color("text")
            && Themes.builtIn().get(null).color("button-text") == 0xFFFFFF,
            "button-text defaults to the theme's text color");
        Files.writeString(layouts.resolve("skin.yml"), """
            format: 4
            id: skin
            pages:
              skin:
                elements:
                  panel: {panel: theme, size: [300, 160], header: 24, at: [302, 80]}
                  card: {card: theme, size: [100, 30], at: [316, 50], click: 'callback: card', hint: 档案}
                  home: {tab: 主页, selected: true, at: [326, 10], click: 'callback: home'}
                  prefs: {tab: 设置, at: [406, 10], click: 'callback: prefs'}
                  shop: {button: 商店, look: theme, icon: 'minecraft:emerald', size: [74, 30], at: [326, -20], click: 'callback: shop'}
                  ok: {button: 关闭, look: theme, tone: primary, size: [80, 18], at: [426, -20], click: close}
                  off2: {button: 签到, look: theme, tone: disabled, size: [60, 18], at: [526, -20]}
                  dot: {badge: theme, at: [386, -10]}
                  hint: {text: hint, color: '@muted', at: [326, -60]}
                  live: {bar: '{p}', size: [100, 4], at: [346, -70]}
                  half: {bar: '1/2', size: [50, 4], at: [476, -70]}
            """);
        Files.writeString(layouts.resolve("dusk.yml"), """
            format: 4
            id: dusk
            theme: dusk
            pages:
              dusk:
                elements:
                  ok: {button: OK, look: theme, tone: primary, at: [326, 40], click: close}
            """);
        Files.writeString(layouts.resolve("parch.yml"), """
            format: 4
            id: parch
            theme: parchment
            pages:
              parch:
                elements:
                  panel: {panel: theme, size: [200, 100], header: 20, at: [452, 0]}
                  card: {card: theme, size: [80, 30], at: [426, -10], layer: 1}
            """);
        var catalog = ImageCatalog.scan(dir.resolve("images"));
        var pages = Layouts.load(layouts, catalog);
        var skin = pages.get("skin");
        java.util.function.Function<String, Layouts.Visual> v = id -> skin.visuals().stream()
            .filter(x -> x.id().equals(id)).findFirst().orElseThrow();
        check(v.apply("panel/glow").color() == 0xCDBEFF && v.apply("panel/fill").color() == 0xF8F6FD
            && v.apply("panel/edge-top").color() == 0x8C6CF0 && v.apply("panel/header").color() == 0xEEE8FC
            && v.apply("panel/header-line").color() == 0xC9B9F7, "panel draws glow, frost fill, violet edge and header");
        near(v.apply("panel/glow").width(), 302, "panel glow sits one unit outside the edge");
        check(skin.visuals().stream().filter(x -> x.id().startsWith("panel/corner-")).count() == 4
            && v.apply("panel/corner-tl").kind().equals("glyph")
            && v.apply("panel/corner-br").itemModel().equals("images/theme/rift/corner-br.png")
            && Math.abs(v.apply("panel/corner-tr").width() - 7) < 1e-9, "panel corners are the theme's four images");
        check(skin.lookDown(), "a themed page with an item icon looks down like any ItemDisplay page");
        check(v.apply("home/fill").color() == 0x8C6CF0 && v.apply("home/label").color() == 0xFFFFFF
            && v.apply("prefs/fill").color() == 0xFFFFFF && v.apply("prefs/label").color() == 0x33304A
            && skin.visuals().stream().noneMatch(x -> x.id().equals("home/edge-top")),
            "selected tabs are filled with the accent, the others outlined");
        check(v.apply("shop/icon").kind().equals("item") && v.apply("shop/icon").inventoryPose()
            && v.apply("shop/icon").source().equals("minecraft:emerald") && v.apply("shop/label").text().alignment().equals("left")
            && v.apply("shop/label").x() - v.apply("shop/label").width() / 2 > v.apply("shop/icon").x() + 8,
            "an icon button shows the item in the inventory pose and its label left-aligned after it");
        check(v.apply("ok/fill").color() == 0x8C6CF0 && v.apply("ok/label").color() == 0xFFFFFF
            && v.apply("off2/fill").color() == 0xEFEEF3 && v.apply("off2/label").color() == 0x8A86A0
            && v.apply("shop/shade").color() == 0xD9CEF6, "button variants take their theme colors");
        check(v.apply("dot/h").color() == 0x8C6CF0 && v.apply("dot/v").color() == 0x8C6CF0, "badge is two accent planes");
        check(v.apply("hint").color() == 0x8A86A0, "'@token' colors resolve from the theme");
        check(v.apply("live/track").color() == 0xE2DAF7 && v.apply("live/fill").fillSource().equals("{p}")
            && skin.variables().isEmpty(), "bars keep their value template on the fill plane");
        check(skin.controls().stream().map(Layouts.Control::id).toList().containsAll(List.of("home", "prefs", "shop", "ok", "card")),
            "tabs, themed buttons and cards are clickable");
        var parch = pages.get("parch");
        java.util.function.Function<String, Layouts.Visual> pv = id -> parch.visuals().stream()
            .filter(x -> x.id().equals(id)).findFirst().orElseThrow();
        check(pv.apply("panel/glow").color() == 0x7A5A34 && pv.apply("panel/fill").color() == 0xF4EAD3
            && pv.apply("panel/inset-top").color() == 0xE0CDA2 && Math.abs(pv.apply("panel/inset-top").width() - 194) < 1e-9
            && pv.apply("panel/header-gem").color() == 0x9B74F0 && pv.apply("card/stripe").color() == 0x9B74F0
            && pv.apply("panel/corner-tl").itemModel().equals("images/theme/parchment/corner-tl.png")
            && Math.abs(pv.apply("panel/corner-tl").width() - 8) < 1e-9,
            "parchment draws its inset frame, header gem, card stripe and brass corners");
        check(skin.visuals().stream().noneMatch(x -> x.id().endsWith("/inset-top") || x.id().endsWith("/header-gem")
            || x.id().endsWith("/stripe")), "optional decorations stay off in themes that do not set them");
        check(skin.visuals().stream().noneMatch(x -> x.id().contains("/light-") || x.id().contains("/shade-"))
            && v.apply("panel/light").color() == 0xFFFFFF, "themes without bevel colors keep the single highlight line");
        Path plainDir = root.resolve("vanilla-theme"), plainLayouts = plainDir.resolve("layouts");
        Files.createDirectories(plainLayouts);
        Files.createDirectories(plainDir.resolve("images"));
        Files.writeString(plainLayouts.resolve("plain.yml"), """
            format: 4
            id: plain
            pages:
              plain:
                elements:
                  panel: {panel: theme, size: [300, 160], header: 24, at: [452, 0]}
                  card: {card: theme, size: [100, 30], at: [376, 30]}
                  home: {tab: 主页, selected: true, at: [326, 10], click: 'callback: home'}
                  prefs: {tab: 设置, at: [406, 10], click: 'callback: prefs'}
                  shop: {button: 商店, look: theme, size: [74, 20], at: [326, -20], click: 'callback: shop'}
                  ok: {button: 好, look: theme, tone: primary, size: [60, 20], at: [426, -20], click: close}
            """);
        var plain = Layouts.load(plainLayouts).get("plain");
        java.util.function.Function<String, Layouts.Visual> nv = id -> plain.visuals().stream()
            .filter(x -> x.id().equals(id)).findFirst().orElseThrow();
        check(nv.apply("panel/glow").color() == 0x000000 && nv.apply("panel/fill").color() == 0xC6C6C6
            && nv.apply("panel/light-top").color() == 0xFFFFFF && nv.apply("panel/light-left").color() == 0xFFFFFF
            && nv.apply("panel/shade-bottom").color() == 0x555555 && nv.apply("panel/shade-right").color() == 0x555555
            && Math.abs(nv.apply("panel/light-left").width() - 2) < 1e-9
            && plain.visuals().stream().noneMatch(x -> x.id().equals("panel/light") || x.id().startsWith("panel/corner-")),
            "the built-in vanilla panel has a black outline, 2-unit light/shade bevel and no corners");
        check(plain.visuals().indexOf(nv.apply("panel/light-top")) > plain.visuals().indexOf(nv.apply("panel/header")),
            "the bevel sits over the header");
        check(nv.apply("shop/fill").color() == 0x6F6F6F && nv.apply("shop/edge-top").color() == 0x000000
            && nv.apply("shop/light-top").color() == 0xAAAAAA && nv.apply("shop/label").color() == 0xFFFFFF
            && nv.apply("prefs/label").color() == 0xFFFFFF && nv.apply("ok/label").color() == 0xFFFFFF,
            "vanilla buttons are gray with a light edge and white labels");
        check(nv.apply("card/fill").color() == 0xBDBDBD && nv.apply("card/edge-top").color() == 0x8B8B8B
            && nv.apply("card/light-bottom").color() == 0xFFFFFF && nv.apply("card/light-right").color() == 0xFFFFFF,
            "vanilla cards look sunken: dark top/left, white bottom/right");
        check(pages.get("dusk").visuals().stream().anyMatch(x -> x.id().equals("ok/fill") && x.color() == 0x112233),
            "a layout's theme: picks another theme");
        var dynamic = Layouts.parse("dyn", yamlOf("format: 4\nid: dyn\ndata: {m: {type: literal, source: 'minecraft:stone'}}\npages:\n  dyn:\n    elements: {i: {item: 'minecraft:paper', at: [226, 90], model: '{m}', size: [12, 12]}}")).get("dyn");
        check(dynamic.variables().containsKey("m") && dynamic.visuals().getFirst().itemModel().equals("{m}")
            && dynamic.visuals().getFirst().inventoryPose() && DisplayRenderer.dynamicItem(dynamic.visuals().getFirst()),
            "an item may name its model by variable: no bounds needed, variable kept for the page");
        near(Layouts.fraction("1/2"), .5, "a/b fraction");
        near(Layouts.fraction("40%"), .4, "percent fraction");
        near(Layouts.fraction("3"), 1, "fractions clamp to 1");
        near(Layouts.fraction("2/0"), 0, "a zero whole is empty");
        check(Double.isNaN(Layouts.fraction("abc")), "non-numbers are not fractions");
        java.util.function.Function<String, Map<String, Layouts.Page>> parseThemed = yaml -> {
            try { return Layouts.parse("bad", yamlOf(yaml), catalog); } catch (Exception e) { throw new IllegalArgumentException(e); }
        };
        rejects(() -> parseThemed.apply("format: 4\nid: bad\npages:\n  bad:\n    elements: {t: {text: x, at: [226, 90], color: '@nope'}}"), "unknown theme color");
        rejects(() -> parseThemed.apply("format: 4\nid: bad\ntheme: none\npages:\n  bad:\n    elements: {t: {text: x, at: [226, 90]}}"), "unknown theme");
        rejects(() -> parseThemed.apply("format: 4\nid: bad\npages:\n  bad:\n    elements: {c: {card: theme, at: [226, 90], header: 10}}"), "header only on panels");
        rejects(() -> parseThemed.apply("format: 4\nid: bad\npages:\n  bad:\n    elements: {b: {button: x, at: [226, 90], tone: primary}}"),
            "variant needs style: theme");
        rejects(() -> parseThemed.apply("format: 4\nid: bad\npages:\n  bad:\n    elements: {b: {bar: null, at: [226, 90]}}"), "bar needs a value");
        rejects(() -> parseThemed.apply("format: 4\nid: bad\npages:\n  bad:\n    elements: {b: {bar: half, at: [226, 90]}}"), "bar value must be a fraction");
        rejects(() -> parseThemed.apply("format: 4\nid: bad\npages:\n  bad:\n    elements: {b: {button: x, at: [226, 90], look: theme, icon: emerald}}"),
            "icons need a namespaced id");
        rejects(() -> parseThemed.apply("format: 4\nid: bad\npages:\n  bad:\n    elements: {p: {tab: '', at: [226, 90]}}"), "tabs need content");
        Files.writeString(dir.resolve("broken.yml"), "themes: {x: {colors: {accent: red}}}\n");
        rejects(() -> Themes.load(dir.resolve("broken.yml")), "theme colors must be #RRGGBB");
        check(Layouts.parse("plain", yamlOf("format: 4\nid: plain\npages:\n  plain:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}"))
            .get("plain").visuals().stream().noneMatch(x -> x.id().startsWith("p/corner")),
            "without themes.yml the built-in theme draws no corner images");
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var client = new Client();
        var renderer = displays((p, packet) -> { serialize(packet); sent.add(packet); });
        var bars = Layouts.parse("bars", yamlOf("""
            format: 4
            id: bars
            pages:
              bars:
                elements:
                  live: {bar: '{p}', size: [100, 4], at: [326, 40]}
            """)).get("bars");
        var prepared = DisplayRenderer.prepare(bars, MAPPING);
        int fillIndex = -1;
        for (int i = 0; i < prepared.size(); i++) if (prepared.get(i).visual().id().equals("live/fill")) fillIndex = i;
        renderer.show(client.player, prepared, Map.of("p", "100%"));
        var opened = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList().get(fillIndex).getEntityMetadata();
        var full = (com.github.retrooper.packetevents.util.Vector3f) value(opened, 12);
        var origin = (com.github.retrooper.packetevents.util.Vector3f) value(opened, 11);
        sent.clear();
        renderer.updateText(client.player, Map.of("p", "1/4"));
        check(sent.size() == 1, "a changed bar value updates only its fill");
        var quarterData = ((WrapperPlayServerEntityMetadata) sent.getFirst()).getEntityMetadata();
        var quarter = (com.github.retrooper.packetevents.util.Vector3f) value(quarterData, 12);
        near(quarter.getX(), full.getX() / 4, "a 1/4 bar fill is a quarter as wide");
        near(quarter.getY(), full.getY(), "bar fill keeps its height");
        check(quarterData.stream().noneMatch(d -> d.getIndex() == 11) && origin != null,
            "the fill keeps its origin, the plane's left edge: only the changed scale goes out");
        sent.clear();
        renderer.updateText(client.player, Map.of("p", "1/4"));
        check(sent.isEmpty(), "an unchanged bar value sends nothing");
        renderer.updateText(client.player, Map.of("p", "0"));
        check(sent.size() == 1 && value(((WrapperPlayServerEntityMetadata) sent.getFirst()).getEntityMetadata(), 25).equals(0),
            "an empty bar hides its fill in place");
        heads();
    }

    private static void heads() throws Exception {
        var page = Layouts.parse("heads", yamlOf("""
            format: 4
            id: heads
            pages:
              heads:
                elements:
                  who: {item: 'minecraft:player_head', size: [20, 20], profile: '{who}', at: [326, 40]}
                  fixed: {item: 'minecraft:player_head', size: [16, 16], profile: Notch, at: [366, 40]}
                  plain: {item: 'minecraft:player_head', size: [20, 20], at: [406, 40]}
            """)).get("heads");
        java.util.function.Function<String, Layouts.Visual> head = id -> page.visuals().stream()
            .filter(v -> v.id().equals(id)).findFirst().orElseThrow();
        check(head.apply("who").kind().equals("item") && head.apply("who").content().equals("{who}")
            && DisplayRenderer.dynamicHead(head.apply("who")) && !DisplayRenderer.dynamicHead(head.apply("fixed"))
            && head.apply("who").inventoryPose() && page.variables().isEmpty(),
            "a player head keeps its profile template; only variable owners change at runtime");
        for (String bad : List.of(
                "{h: {item: 'minecraft:stone', size: [20, 20], profile: Notch}}",
                "{h: {text: x, profile: Notch}}",
                "{h: {block: 'minecraft:player_head', size: [16, 16], profile: Notch}}"))
            rejects(() -> parse("format: 4\nid: t\npages: {t: {elements: " + bad + "}}"), "profile only on player head items: " + bad);
        var byName = DisplayRenderer.headProfile(" Steve_1 ");
        UUID id = UUID.randomUUID();
        var byId = DisplayRenderer.headProfile(id.toString());
        check(byName.getName().equals("Steve_1") && byName.getId() == null && byName.getProperties().isEmpty()
            && byId.getName() == null && id.equals(byId.getId()) && byId.getProperties().isEmpty(),
            "offline owners become partial profiles the client resolves itself");
        check(DisplayRenderer.headProfile("") == null && DisplayRenderer.headProfile("名字") == null
            && DisplayRenderer.headProfile("a_name_far_too_long") == null, "blank or invalid owners show the default head");
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var client = new Client();
        var renderer = displays((p, packet) -> { serialize(packet); sent.add(packet); });
        var prepared = DisplayRenderer.prepare(page, MAPPING);
        java.util.function.Function<String, Integer> index = vid -> {
            for (int i = 0; i < prepared.size(); i++) if (prepared.get(i).visual().id().equals(vid)) return i;
            throw new IllegalStateException(vid);
        };
        java.util.function.Function<List<EntityData<?>>, String> owner = data -> {
            var stack = (com.github.retrooper.packetevents.protocol.item.ItemStack) value(data, 23);
            return stack.getComponent(ComponentTypes.PROFILE).map(p -> p.getName()).orElse(null);
        };
        renderer.show(client.player, prepared, Map.of("who", "Alex_2"));
        var metadata = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList();
        check("Alex_2".equals(owner.apply(metadata.get(index.apply("who")).getEntityMetadata()))
            && "Notch".equals(owner.apply(metadata.get(index.apply("fixed")).getEntityMetadata()))
            && owner.apply(metadata.get(index.apply("plain")).getEntityMetadata()) == null,
            "shown heads carry the expanded owner; heads without profile stay default");
        sent.clear();
        renderer.updateText(client.player, Map.of("who", "Alex_2"));
        check(sent.isEmpty(), "an unchanged owner sends nothing");
        renderer.updateText(client.player, Map.of("who", "Kai"));
        check(sent.size() == 1 && "Kai".equals(owner.apply(((WrapperPlayServerEntityMetadata) sent.getFirst()).getEntityMetadata())),
            "a changed owner resends only that head");
        tints();
        fontText();
        dim();
    }

    /** {@code dim: true} items and blocks get no light (nearly black); other nodes reject it. */
    private static void dim() throws Exception {
        var page = Layouts.parse("dim", yamlOf("""
            format: 4
            id: dim
            pages:
              dim:
                elements:
                  dark: {item: 'minecraft:paper', dim: true, size: [20, 20], at: [326, 40]}
                  lit: {item: 'minecraft:paper', size: [20, 20], at: [366, 40]}
            """)).get("dim");
        var prepared = DisplayRenderer.prepare(page, MAPPING);
        for (var p : prepared) {
            int light = DisplayRenderer.brightness(p, RenderMode.COMPATIBLE);
            int enhanced = DisplayRenderer.brightness(p, RenderMode.ENHANCED);
            if (p.visual().id().equals("dark"))
                check(light == DisplayRenderer.DIM_LIGHT && enhanced == DisplayRenderer.DIM_LIGHT, "a dim item gets no light in every mode");
            else check(light == DisplayRenderer.FULL_LIGHT, "other items keep full light");
        }
        rejects(() -> parse("format: 4\nid: t\npages:\n  t:\n    elements: {t: {text: x, at: [226, 90], dim: true}}"), "dim only on items and blocks");
    }

    /** A text node in a resource-pack font: one line, declared box, glyph tops measured from the box top. */
    private static void fontText() throws Exception {
        var page = Layouts.parse("font", yamlOf("""
            format: 4
            id: font
            pages:
              font:
                elements:
                  pic: {text: '{pic}', font: 'ns:pixels', size: [84, 84], font-size: 8, at: [280, -18]}
                  half: {text: x, font: 'ns:pixels', size: [40, 20], font-size: 4, at: [280, 60]}
            """)).get("font");
        Layouts.Visual pic = page.visuals().stream().filter(v -> v.id().equals("pic")).findFirst().orElseThrow();
        Layouts.Visual half = page.visuals().stream().filter(v -> v.id().equals("half")).findFirst().orElseThrow();
        check(pic.kind().equals("text") && pic.source().equals("ns:pixels"), "a font text keeps its font");
        var component = TextLayout.component("&#123456\uE000", 0xFFFFFF, pic.text(), pic.source());
        check(component.font() != null && component.font().asString().equals("ns:pixels")
            && component.children().getFirst().color().value() == 0x123456, "the font goes on the root, colors on the runs");
        check(TextLayout.component("a", 0xFFFFFF, pic.text()).font() == null, "plain text keeps the default font");
        // Box top at entity-local y 2 pixels (where ascent 0 puts a glyph's top), the box hanging below it.
        var center = Transforms.center(pic);
        var size = Transforms.halfSize(pic);
        near(center.x, Transforms.TEXT_PIXEL, "a font text is centred like any TextDisplay block");
        near(Math.round((center.y + size.y) / Transforms.TEXT_PIXEL * 1e4) / 1e4, 2, "the box top is where ascent 0 puts a glyph's top");
        near(Math.round(size.y * 2 / Transforms.TEXT_PIXEL * 1e4) / 1e4, 84, "an 84-high box at size 8 is 84 font pixels");
        near(Math.round(Transforms.halfSize(half).y * 2 / Transforms.TEXT_PIXEL * 1e4) / 1e4, 40, "at size 4 a 20-high box is 40 font pixels");
        near(Math.round((Transforms.center(half).y + Transforms.halfSize(half).y) / Transforms.TEXT_PIXEL * 1e4) / 1e4, 2, "at any size");
        for (String bad : List.of(
                "{t: {text: x, font: 'ns:pixels', size: [10, auto]}}",
                "{t: {text: x, font: 'Bad Font', size: [10, 10]}}",
                "{t: {text: x, font: 'ns:pixels', size: [10, 10], wrap: 10, lines: 1}}",
                "{t: {button: x, font: 'ns:pixels'}}"))
            rejects(() -> parse("format: 4\nid: t\npages: {t: {elements: " + bad + "}}"), "font texts are one-line text elements with a box: " + bad);
    }

    private static void tints() throws Exception {
        var page = Layouts.parse("tints", yamlOf("""
            format: 4
            id: tints
            pages:
              tints:
                elements:
                  live: {item: 'minecraft:paper', model: '{model}', tints: '{colors}', size: [20, 20], at: [326, 40]}
                  fixed: {item: 'minecraft:paper', model: 'x:y', bounds: [1, 1, 1], tints: '#FF0000, 00ff00 #0000FF', size: [20, 20], at: [366, 40]}
                  plain: {item: 'minecraft:paper', model: 'x:y', bounds: [1, 1, 1], size: [20, 20], at: [406, 40]}
            """)).get("tints");
        check(DisplayRenderer.tints("#FF0000, 00ff00 #0000FF").stream().map(c -> c.asRGB()).toList()
                .equals(List.of(0xFF0000, 0x00FF00, 0x0000FF))
            && DisplayRenderer.tints("#FF0000,#GG0000") == null && DisplayRenderer.tints("  ").isEmpty()
            && DisplayRenderer.tints(String.join(",", java.util.Collections.nCopies(DisplayRenderer.MAX_TINTS + 1, "#000000"))) == null,
            "tints are #RRGGBB lists separated by commas or spaces, up to the limit");
        for (String bad : List.of(
                "{t: {text: x, tints: '#FF0000'}}",
                "{t: {image: 'minecraft:item/paper', tints: '#FF0000'}}",
                "{t: {item: 'minecraft:paper', tints: 'red'}}"))
            rejects(() -> parse("format: 4\nid: t\npages: {t: {elements: " + bad + "}}"), "tints only as valid lists on items: " + bad);
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var client = new Client();
        var renderer = displays((p, packet) -> { serialize(packet); sent.add(packet); });
        var prepared = DisplayRenderer.prepare(page, MAPPING);
        java.util.function.Function<String, Integer> index = vid -> {
            for (int i = 0; i < prepared.size(); i++) if (prepared.get(i).visual().id().equals(vid)) return i;
            throw new IllegalStateException(vid);
        };
        java.util.function.Function<List<EntityData<?>>, List<Integer>> colors = data -> {
            var stack = (com.github.retrooper.packetevents.protocol.item.ItemStack) value(data, 23);
            return stack.getComponent(ComponentTypes.CUSTOM_MODEL_DATA_LISTS)
                .map(c -> c.getColors().stream().map(color -> color.asRGB()).toList()).orElse(null);
        };
        renderer.show(client.player, prepared, Map.of("model", "a:bust", "colors", "#123456,#ABCDEF"));
        var metadata = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList();
        check(List.of(0x123456, 0xABCDEF).equals(colors.apply(metadata.get(index.apply("live")).getEntityMetadata()))
            && List.of(0xFF0000, 0x00FF00, 0x0000FF).equals(colors.apply(metadata.get(index.apply("fixed")).getEntityMetadata()))
            && colors.apply(metadata.get(index.apply("plain")).getEntityMetadata()) == null,
            "shown items carry their expanded tints as custom_model_data colors; items without tints carry none");
        sent.clear();
        renderer.updateText(client.player, Map.of("model", "a:bust", "colors", "#123456,#ABCDEF"));
        check(sent.isEmpty(), "unchanged tints send nothing");
        renderer.updateText(client.player, Map.of("model", "a:bust", "colors", "#000000"));
        check(sent.size() == 1 && List.of(0x000000).equals(colors.apply(((WrapperPlayServerEntityMetadata) sent.getFirst()).getEntityMetadata())),
            "changed tints resend only that item");
        sent.clear();
        renderer.updateText(client.player, Map.of("model", "a:bust", "colors", "oops"));
        check(sent.size() == 1 && colors.apply(((WrapperPlayServerEntityMetadata) sent.getFirst()).getEntityMetadata()) == null,
            "an invalid runtime list tints nothing instead of failing");
    }

    private static void playerThemes() throws Exception {
        Path dir = Files.createTempDirectory(root, "player-themes-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        for (String theme : List.of("rift", "parchment")) {
            Path folder = Files.createDirectories(dir.resolve("images/theme/" + theme));
            for (String corner : List.of("tl", "tr", "bl", "br"))
                Files.copy(Path.of("src/test/fixtures/images/theme/" + theme + "/corner-" + corner + ".png"),
                    folder.resolve("corner-" + corner + ".png"));
        }
        Files.copy(Path.of("src/test/fixtures/themes.yml"), dir.resolve("themes.yml"));
        Files.writeString(layouts.resolve("tm.yml"), """
            format: 4
            id: tm
            data:
              rift-on: {type: literal, source: '{theme}', values: {rift: 'true'}, fallback: 'false'}
            pages:
              main:
                elements:
                  panel: {panel: theme, size: [300, 150], header: 20, at: [226, 90], layer: -1}
                  name: {text: 'T={theme}', at: [226, 30]}
                  mark: {text: riftmark, show-if: '{rift-on}', at: [226, 50]}
                  paper: {button: P, look: theme, size: [60, 20], at: [150, 120], click: 'theme: parchment'}
                  frost: {button: R, look: theme, size: [60, 20], at: [300, 120], click: 'theme: rift'}
                  plain: {button: N, look: theme, size: [40, 20], at: [226, 70], click: 'say: n'}
                  loud: {button: L, look: theme, size: [40, 20], at: [300, 70], click: ['sound: entity.cat.ambient', 'say: l']}
            """);
        Files.writeString(layouts.resolve("fixed.yml"), "format: 4\nid: fixed\ntheme: rift\npages:\n  fixed:\n    elements: {t: {text: x, at: [226, 90]}}\n");
        Files.writeString(layouts.resolve("book.yml"), "format: 4\nid: book\ntheme: parchment\npages:\n  book:\n"
            + "    elements: {b: {button: B, size: [40, 20], at: [226, 70], click: 'say: b'}}\n");
        Files.writeString(layouts.resolve("loose.yml"), "format: 4\nid: loose\npages:\n  loose:\n"
            + "    elements: {b: {button: B, size: [40, 20], at: [226, 70], click: 'say: b'}}\n");
        var pages = Layouts.load(layouts);
        check(pages.containsKey("main~parchment") && !pages.containsKey("fixed~parchment") && !pages.containsKey("main~rift")
            && !pages.containsKey("loose~parchment"),
            "layouts that follow players get a copy per other theme; pinned layouts and theme-free pages do not");
        check(pages.get("main~parchment").theme().equals("parchment") && pages.get("main").theme().equals("rift")
            && pages.get("book").theme().equals("parchment") && pages.get("loose").theme().equals("rift"),
            "each page records the theme it was compiled in");
        check(pages.get("main~parchment").visuals().stream().anyMatch(v -> v.id().equals("panel/fill") && v.color() == 0xF4EAD3)
            && pages.get("main").visuals().stream().anyMatch(v -> v.id().equals("panel/fill") && v.color() == 0xF8F6FD),
            "each copy is compiled in its own theme");
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(pages, align.all(), 2));
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var renderer = displays((player, packet) -> { serialize(packet); sent.add(packet); });
        var engine = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        engine.themes(Themes.load(dir.resolve("themes.yml")), new ThemeChoices(dir.resolve("player-themes.properties")));
        java.util.function.IntPredicate background = argb -> sent.stream()
            .filter(WrapperPlayServerEntityMetadata.class::isInstance).map(WrapperPlayServerEntityMetadata.class::cast)
            .flatMap(m -> m.getEntityMetadata().stream()).anyMatch(d -> d.getIndex() == 25 && d.getValue().equals(argb));
        java.util.function.Function<String, Boolean> shown = marker -> sent.stream()
            .filter(WrapperPlayServerEntityMetadata.class::isInstance).map(WrapperPlayServerEntityMetadata.class::cast)
            .flatMap(m -> m.getEntityMetadata().stream()).filter(d -> d.getIndex() == 23 && d.getValue() instanceof Component)
            .anyMatch(d -> GsonComponentSerializer.gson().serialize((Component) d.getValue()).contains(marker));
        check(!engine.pages().contains("main~parchment") && engine.pages().contains("main")
            && engine.files().get("tm").equals(List.of("main")), "theme copies stay out of page lists");
        rejects(() -> engine.open(owner.plugin, client.player, "main~parchment", Map.of(), a -> {}, c -> {}),
            "theme copies cannot be opened by ID");
        engine.open(owner.plugin, client.player, "main", Map.of(), a -> {}, c -> {});
        check(engine.theme(client.player).equals("rift") && background.test(0xFFF8F6FD) && shown.apply("T=rift")
            && shown.apply("riftmark"), "players without a choice see the default theme and {theme}");
        engine.click(client.player, clickAt(host.body(client.id), 226, 70));
        check(host.sounds.getLast().equals("block.amethyst_block.step-0.8-1.2"), "a rift click sounds like stepping on amethyst");
        int sounds = host.sounds.size();
        engine.click(client.player, clickAt(host.body(client.id), 300, 70));
        check(host.sounds.size() == sounds + 1 && host.sounds.getLast().equals("entity.cat.ambient"),
            "a control with its own sound: action plays only that one");
        sent.clear();
        engine.click(client.player, clickAt(host.body(client.id), 150, 120));
        check(engine.theme(client.player).equals("parchment") && background.test(0xFFF4EAD3) && shown.apply("T=parchment")
            && sent.stream().anyMatch(WrapperPlayServerSpawnEntity.class::isInstance)
            && "main".equals(engine.page(client.player)), "theme: redraws the open page in the chosen theme, same page ID");
        check(Files.readString(dir.resolve("player-themes.properties")).contains(client.id + "=parchment"),
            "the choice is saved per player");
        engine.click(client.player, clickAt(host.body(client.id), 226, 70));
        check(host.sounds.getLast().equals("item.book.page_turn-0.8-1"), "a parchment click sounds like turning a page");
        java.util.function.UnaryOperator<String> constants = name -> Map.of("UI_BUTTON_CLICK", "minecraft:ui.button.click",
            "BLOCK_AMETHYST_BLOCK_STEP", "minecraft:block.amethyst_block.step").get(name);
        check(MenuEngine.soundKey("block.amethyst_block.step", constants).equals("minecraft:block.amethyst_block.step")
            && MenuEngine.soundKey("item.book.page_turn", constants).equals("minecraft:item.book.page_turn")
            && MenuEngine.soundKey("minecraft:ui.button.click", constants).equals("minecraft:ui.button.click")
            && MenuEngine.soundKey("UI_BUTTON_CLICK", constants).equals("minecraft:ui.button.click")
            && MenuEngine.soundKey("BLOCK_AMETHYST_BLOCK_STEP", constants).equals("minecraft:block.amethyst_block.step"),
            "sound keys keep their underscores; constant names resolve to their real key");
        var custom = new org.bukkit.configuration.file.YamlConfiguration();
        custom.loadFromString("themes:\n  quiet: {label: Q}\n  vanilla: {label: V2}\n");
        var parsed = Themes.parse(custom);
        check(parsed.get("quiet").clickSound().isEmpty() && parsed.get("vanilla").clickSound().equals(Themes.VANILLA_CLICK)
            && parsed.get("vanilla").label().equals("V2") && parsed.fallback().equals("quiet")
            && parsed.get("vanilla").colors().equals(Themes.builtIn().get(null).colors()),
            "a new theme is silent unless it names a sound; vanilla keeps its button click; default is the first listed");
        custom.loadFromString("themes:\n  bad: {click-sound: 'Not A Sound'}\n");
        rejects(() -> Themes.parse(custom), "an invalid click-sound is rejected");
        sent.clear();
        check(engine.refresh(client.player) && sent.stream().noneMatch(WrapperPlayServerSpawnEntity.class::isInstance),
            "refresh sends only changes and respawns nothing");
        engine.close(client.player);
        engine.open(owner.plugin, client.player, "loose", Map.of(), a -> {}, c -> {});
        engine.click(client.player, clickAt(host.body(client.id), 226, 70));
        check(host.sounds.getLast().equals("block.amethyst_block.step-0.8-1.2"),
            "a page that looks the same in every theme clicks in the default theme, not the player's");
        engine.close(client.player);
        engine.theme(client.player, "rift");
        engine.open(owner.plugin, client.player, "book", Map.of(), a -> {}, c -> {});
        engine.click(client.player, clickAt(host.body(client.id), 226, 70));
        check(host.sounds.getLast().equals("item.book.page_turn-0.8-1"),
            "a pinned layout clicks in its own theme, not the player's");
        engine.close(client.player);
        engine.theme(client.player, "parchment");
        var again = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        again.themes(Themes.load(dir.resolve("themes.yml")), new ThemeChoices(dir.resolve("player-themes.properties")));
        sent.clear();
        again.open(owner.plugin, client.player, "main", Map.of(), a -> {}, c -> {});
        check(background.test(0xFFF4EAD3) && !shown.apply("riftmark"), "a saved choice applies when the menu opens again");
        rejects(() -> again.theme(client.player, "nope"), "unknown themes are rejected");
        again.close(client.player);
    }

    private static void text() throws Exception {
        var cache = new TextLayout.Cache();
        var base = TextLayout.Format.DEFAULT;
        var title = cache.component("&lTitle", 0xFFAA00, base, "");
        check(title == cache.component("&lTitle", 0xFFAA00, base, ""), "identical titles reuse their layout");
        check(!title.equals(cache.component("&lTitle", 0xFFAA00, base, "example:alternate"))
            && !title.equals(cache.component("&lTitle", 0xAABBCC, base, "")), "font and color do not leak across variants");
        cache.component("Aa", 0, base, "");
        check(cache.component("BB", 0, base, "").equals(TextLayout.component("BB", 0, base)),
            "equal string hashes never return a different label");
        near(TextLayout.advance('i', false), 2, "26.3 ascii i advance");
        near(TextLayout.advance(' ', false), 4, "26.3 space advance");
        near(TextLayout.advance('a', true), 7, "bitmap bold adds one pixel");
        near(TextLayout.advance('中', false), 9, "unifont CJK advance");
        near(TextLayout.advance('中', true), 9.5, "unifont bold adds half a pixel");
        var parsed = TextLayout.parse("&cR&lB&rW§9X&#123456Y", 0x243247).getFirst();
        check(plain(parsed).equals("RBWXY"), "legacy codes are removed from visible text");
        check(parsed.get(0).style().color().value() == 0xFF5555 && !parsed.get(0).bold(), "&c sets red");
        check(parsed.get(1).bold() && parsed.get(1).style().color().value() == 0xFF5555, "&l adds bold after the color");
        check(parsed.get(2).style().color().value() == 0x243247 && !parsed.get(2).bold(), "&r resets to the node color");
        check(parsed.get(3).style().color().value() == 0x5555FF, "section sign codes work");
        check(parsed.get(4).style().color().value() == 0x123456, "&#RRGGBB hex color");
        var tip = TextLayout.tooltip("&f10级 / 方向A\n&7&8未选择");
        String tipPlain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(tip);
        check(tipPlain.equals("10级 / 方向A\n未选择"), "tooltips drop legacy codes from the hover text");
        check(GsonComponentSerializer.gson().serialize(tip).contains("dark_gray"), "tooltip codes become colors");
        var words = TextLayout.wrap(TextLayout.parse("aaaa aaaa aaaa", 0), 52);
        check(words.stream().map(MenuChecks::plain).toList().equals(List.of("aaaa aaaa", "aaaa")), "wraps at spaces");
        var cjk = TextLayout.wrap(TextLayout.parse("中文中文中文中", 0), 30);
        check(cjk.stream().map(MenuChecks::plain).toList().equals(List.of("中文中", "文中文", "中")), "CJK breaks between characters");
        var lone = TextLayout.wrap(TextLayout.parse("abcdefghij", 0), 20);
        check(lone.size() == 3 && lone.stream().allMatch(l -> TextLayout.width(l) <= 20), "an overlong word breaks between letters");
        var format = new TextLayout.Format("left", 40, 2, 255);
        var cut = TextLayout.lines("one two three four five six", 0, format);
        check(cut.size() == 2 && plain(cut.getLast()).endsWith("…") && TextLayout.width(cut.getLast()) <= 40,
            "dynamic overflow is truncated with an ellipsis inside the line width");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {text: 'one two three four five six', at: [226, 90], wrap: 40, lines: 1}}"),
            "static text exceeding max-lines is rejected");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {text: x, at: [226, 90], wrap: 40}}"), "line-width needs max-lines");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {rect: '#FFFFFF', at: [226, 90], alpha: 100}}"), "opacity is text-only for now");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {text: x, at: [226, 90], align: justify}}"), "unknown alignment");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {text: x, at: [226, 90], alpha: 2}}"),
            "opacity below the client's opaque threshold is rejected");
        var exact = parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {text: 'ai', at: [226, 90]}}").get("test").visuals().getFirst();
        near(exact.width(), 8, "default text width uses exact 26.3 advances");
        var wrapped = parse("format: 4\nid: test\npages:\n  test:\n    elements: {x: {text: 'x', at: [226, 90], font-size: 16, wrap: 100, lines: 3, align: right, alpha: 128}}")
            .get("test").visuals().getFirst();
        check(wrapped.text().lineWidth() == 50 && wrapped.text().maxLines() == 3 && wrapped.text().opacity() == 128,
            "line-width is stored in font pixels for the node size");
        near(wrapped.width(), 100, "wrapped text box uses the declared line width");
        near(wrapped.height(), 60, "wrapped text box always reserves max-lines");
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var client = new Client();
        var renderer = displays((p, packet) -> { serialize(packet); sent.add(packet); });
        renderer.show(client.player, DisplayRenderer.prepare(parse(
            "format: 4\nid: test\npages:\n  test:\n    elements: {a: {text: 'x', at: [226, 90], alpha: 128, align: left}, b: {text: '{v}', at: [226, 90], wrap: 60, lines: 2, align: right}}").get("test"), MAPPING),
            Map.of("v", "dynamic"));
        var metadata = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList();
        check(value(metadata.get(0).getEntityMetadata(), 26).equals((byte) 128)
            && value(metadata.get(0).getEntityMetadata(), 27).equals((byte) 8), "opacity and native left alignment metadata");
        check(value(metadata.get(1).getEntityMetadata(), 27).equals((byte) 0), "wrapped text is pre-padded, centred natively");
        renderer.close(client.player);
        JsonArray fixtures = new JsonArray();
        record Case(String name, String content, int color, TextLayout.Format format) {}
        for (var c : List.of(
                new Case("legacy-left", "&cRed &lBold&r plain\n第二行中文", 0x243247, new TextLayout.Format("left", 0, 0, 255)),
                new Case("wrap-left", "The quick brown fox jumps over the lazy dog 中文混排测试文本", 0xFFFFFF,
                    new TextLayout.Format("left", 80, 5, 255)),
                new Case("wrap-center", "The quick brown fox 中文混排", 0xFFFFFF, new TextLayout.Format("center", 70, 4, 255)),
                new Case("wrap-right-bold", "&l中文粗体测试 bold mix", 0xFFFFFF, new TextLayout.Format("right", 50, 4, 255)),
                new Case("truncate", "one two three four five six seven", 0xFFFFFF, new TextLayout.Format("left", 40, 2, 255)),
                new Case("empty", "", 0xFFFFFF, new TextLayout.Format("center", 30, 2, 255)))) {
            JsonObject json = new JsonObject();
            json.addProperty("name", c.name);
            json.add("component", net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                .serializeToTree(TextLayout.component(c.content, c.color, c.format)));
            json.addProperty("lineWidth", c.format.lineWidth());
            var lines = TextLayout.lines(c.content, c.color, c.format);
            JsonArray expected = new JsonArray(), widths = new JsonArray();
            int count = c.format.wraps() ? c.format.maxLines() : lines.size();
            for (int i = 0; i < count; i++) {
                expected.add(i < lines.size() ? plain(lines.get(i)) : "");
                widths.add(i < lines.size() ? TextLayout.width(lines.get(i)) : 0);
            }
            json.add("lines", expected);
            json.add("widths", widths);
            fixtures.add(json);
        }
        Files.createDirectories(Path.of("build/native-evidence"));
        Files.writeString(Path.of("build/native-evidence/text-layout.json"), fixtures.toString());
    }

    /** Templates: data, session actions and show-if with hit areas recomputed beneath. */
    /** Calibration presets: migration, the native list, use, delete, the limit, stale lists and the menu action. */
    private static void presets() throws Exception {
        Path dir = Files.createTempDirectory(root, "presets-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("p.yml"), """
            format: 4
            id: p
            pages:
              p:
                elements:
                  align: {button: a, size: [60, 20], at: [100, 50], click: calibrate}
            """);
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), align.all(), 2));
        var engine = new MenuEngine(owner.plugin, host, displays((player, packet) -> serialize(packet)), align, cache,
            cache.read(), new RenderPreferences(dir.resolve("render-modes.properties")));
        var store = align.presets();
        engine.calibrate(client.player);
        check(store.list(client.id).size() == 1 && store.active(client.id) == 1 && engine.activeCount() == 0
            && host.presetViews.getLast().equals(new MenuEngine.PresetView(List.of("▶ 预设 1 · 旧版定位"), true)),
            "a calibration from before presets becomes preset 1; the command opens the native preset list");
        host.choose(MenuEngine.PresetAction.ADD, -1);
        check(engine.busy(client.id) && engine.page(client.player) == null, "new preset starts a calibration");
        engine.click(client.player, identifier(host.exits.get(client.id)));
        check(!engine.busy(client.id) && store.list(client.id).size() == 1 && align.get(client.id).equals(MAPPING),
            "a cancelled new preset changes nothing");
        var other = new Calibration.Mapping(150, 160, 230, 95);
        store.save(client.id, 2, "预设 2", other, Calibration.Frame.of(330));
        engine.calibrate(client.player);
        var view = host.presetViews.getLast();
        check(view.labels().equals(List.of("预设 1 · 旧版定位", "▶ 预设 2 · 界面高 330")) && view.canAdd(),
            "presets list in slot order with the one in use marked and the measured GUI height");
        var stale = host.presetChoices.getLast();
        host.choose(MenuEngine.PresetAction.USE, 0);
        check(align.get(client.id).equals(MAPPING) && store.active(client.id) == 1
            && align.frame(client.id).equals(Calibration.Frame.LEGACY) && host.messages.getLast().contains("预设 1"),
            "using a preset writes it as the calibration in use");
        host.choose(MenuEngine.PresetAction.USE, 1);
        check(align.get(client.id).equals(other) && align.frame(client.id).equals(Calibration.Frame.of(330)),
            "switching back restores the other preset's mapping and frame");
        host.choose(MenuEngine.PresetAction.RENAME, 0);
        check(host.forms.getLast().inputs().getFirst().initial().equals("预设 1")
            && host.forms.getLast().inputs().getFirst().maxLength() == CalibrationPresets.NAME_LIMIT,
            "rename opens a native form holding the preset name");
        int beforeRename = host.presetViews.size();
        host.submit(Map.of("name", "  笔记本  "));
        check(store.list(client.id).getFirst().name().equals("笔记本") && store.active(client.id) == 2
            && align.get(client.id).equals(other) && host.presetViews.size() == beforeRename + 1
            && host.presetViews.getLast().labels().getFirst().equals("笔记本 · 旧版定位"),
            "renaming keeps the mapping and the preset in use, then shows the list with the new name");
        var renamedList = host.presetChoices.getLast();
        host.choose(MenuEngine.PresetAction.RENAME, 0);
        host.cancelForm();
        check(store.list(client.id).getFirst().name().equals("笔记本") && host.presetViews.size() == beforeRename + 2,
            "cancelling the rename form changes nothing and returns to the list");
        host.choose(MenuEngine.PresetAction.RENAME, 0);
        host.submit(Map.of("name", "一二三四五六七八九十一二三"));
        check(store.list(client.id).getFirst().name().equals("笔记本") && host.messages.getLast().contains("最多"),
            "an over-long name is refused");
        host.choose(MenuEngine.PresetAction.RENAME, 0);
        store.rename(client.id, 1, "笔记本", "台式机");
        host.submit(Map.of("name", "别的"));
        check(store.list(client.id).getFirst().name().equals("台式机") && host.messages.getLast().contains("已不存在"),
            "a rename form for a preset changed meanwhile does nothing");
        host.choose(MenuEngine.PresetAction.RENAME, 0);
        host.submit(Map.of("name", " "));
        check(store.list(client.id).getFirst().name().equals("预设 1"), "a blank name restores the default");
        renamedList.accept(new MenuEngine.PresetChoice(MenuEngine.PresetAction.USE, 0));
        check(store.active(client.id) == 2 && host.messages.getLast().contains("已不存在"),
            "a list shown before a rename cannot apply the renamed preset");
        int views = host.presetViews.size();
        host.choose(MenuEngine.PresetAction.DELETE, 1);
        check(store.list(client.id).size() == 1 && store.active(client.id) == 1 && align.get(client.id).equals(MAPPING)
            && host.presetViews.size() == views + 1 && host.presetViews.getLast().labels().size() == 1,
            "deleting the preset in use falls back to the remaining one and shows the list again");
        stale.accept(new MenuEngine.PresetChoice(MenuEngine.PresetAction.USE, 1));
        check(align.get(client.id).equals(MAPPING) && host.messages.getLast().contains("已不存在"),
            "an old list cannot apply a deleted preset");
        for (int slot = 2; slot <= CalibrationPresets.MAX; slot++)
            store.save(client.id, slot, "预设 " + slot, other, Calibration.Frame.of(300 + slot));
        store.activate(client.id, 1);
        engine.calibrate(client.player);
        check(!host.presetViews.getLast().canAdd() && host.presetViews.getLast().labels().size() == CalibrationPresets.MAX
            && store.free(client.id) == 0, "five presets at most: the new button goes");
        host.choose(MenuEngine.PresetAction.ADD, -1);
        check(!engine.busy(client.id) && host.messages.getLast().contains("最多"), "a full list refuses another preset");
        for (int slot = CalibrationPresets.MAX; slot >= 1; slot--) {
            engine.calibrate(client.player);
            host.choose(MenuEngine.PresetAction.DELETE, host.presetViews.getLast().labels().size() - 1);
        }
        check(store.list(client.id).isEmpty() && !engine.calibrated(client.player)
            && host.presetViews.getLast().equals(new MenuEngine.PresetView(List.of(), true)),
            "deleting every preset removes the calibration and leaves only the new button");
        int viewCount = host.presetViews.size();
        engine.calibrate(client.player);
        check(engine.busy(client.id) && host.presetViews.size() == viewCount,
            "a player without any calibration goes straight into calibrating");
        engine.close(client.player);
        store.save(client.id, 3, "预设 3", MAPPING, Calibration.Frame.LEGACY);
        align.save(client.id, MAPPING);
        var menu = engine.open(owner.plugin, client.player, "p", Map.of(), a -> {}, c -> {});
        engine.click(client.player, clickAt(host.body(client.id), 100, 50));
        check(!menu.active() && engine.activeCount() == 0 && host.presetViews.getLast().labels().size() == 1,
            "the calibrate action closes the menu and opens the preset list");
        host.choose(MenuEngine.PresetAction.CANCEL, -1);
        check("p".equals(engine.page(client.player)), "closing the list returns to the menu page it came from");
        check(host.errors.isEmpty(), "preset flow has no failures");
    }

    /** Client mod: reports, its fixed mapping and frame, scene packets around the displays, no rig and no calibration. */
    /**
     * screen-change-notice: the line atop a calibrated player's body carries the calibrated GUI height in its color,
     * nets no advance and takes no clicks; mod players, old calibrations and an empty setting get none.
     */
    private static void screenNotice() throws Exception {
        String text = LumaMenuPlugin.screenNotice();
        var notice = HitSurface.notice(text, Calibration.Frame.of(270));
        String json = GsonComponentSerializer.gson().serialize(notice);
        check(json.contains("\"color\":\"#07810E\"") && json.contains("\"shadow_color\":-16350962"),
            "a 270-high calibration is #07810E with shadow #06810E: G 1000_0001, B 0x0E, margin 2: " + json);
        int coarseScreen = java.util.stream.IntStream.rangeClosed(238, 720)
            .filter(s -> !Calibration.Frame.of(s, 5).equals(Calibration.Frame.of(s))).findFirst().orElseThrow();
        var coarse = Calibration.Frame.of(coarseScreen, 5);
        String coarseColor = String.format("#07%02X%02X", 0xC0 | coarseScreen >> 8, coarseScreen & 0xFF);
        check(GsonComponentSerializer.gson().serialize(HitSurface.notice(text, coarse)).contains(coarseColor),
            "a coarse large-GUI frame sets the margin bit (" + coarseColor + ")");
        check(GsonComponentSerializer.gson().serialize(HitSurface.notice(text, Calibration.Frame.of(3800)))
            .contains("#078ED8"), "a 3800-high frame still fits the 12 bits");
        rejects(() -> HitSurface.notice(text, Calibration.Frame.LEGACY), "an old fixed-body calibration has no height");
        List<Styled> flat = new ArrayList<>();
        flatten(notice, null, flat);
        int netAdvance = 0;
        for (var styled : flat)
            for (int code : styled.text().content().codePoints().toArray())
                netAdvance += "space".equals(styled.font()) ? code - 0xE000 - 1024
                    : "default".equals(styled.font()) ? Math.round(TextLayout.advance(code, false)) : 0;
        check(netAdvance == 0 && flat.stream().noneMatch(s -> s.text().clickEvent() != null || s.text().hoverEvent() != null),
            "the notice nets no advance and carries no click or hover");

        var defaults = LumaMenuPlugin.readSettings(new org.bukkit.configuration.file.YamlConfiguration());
        check(defaults.screenNotice().equals(text), "screen-change-notice is on by default");
        var config = new org.bukkit.configuration.file.YamlConfiguration();
        config.set("screen-change-notice", "");
        check(LumaMenuPlugin.readSettings(config).screenNotice().isEmpty(), "an empty screen-change-notice turns it off");
        for (Object bad : new Object[]{"&c红字", "§c红字", "两\n行", "长".repeat(60), true}) {
            config.set("screen-change-notice", bad);
            rejects(() -> LumaMenuPlugin.readSettings(config), "screen-change-notice refuses " + bad);
        }

        Path dir = Files.createTempDirectory(root, "screen-notice-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("p.yml"), """
            format: 4
            id: p
            reach-up: 27
            pages:
              p:
                elements:
                  top: {button: t, size: [300, 7], at: [76, -26], click: "say: top"}
                  ok: {button: a, size: [60, 20], at: [100, 50], click: "say: ok"}
            """);
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        host.notice = text;
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), List.of(), 2));
        var engine = new MenuEngine(owner.plugin, host, displays((player, packet) -> serialize(packet)),
            align, cache, cache.read(), new RenderPreferences(dir.resolve("render-modes.properties")), new ClientMods());
        var plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
        for (int screen : new int[]{270, 290, 330}) {
            var frame = Calibration.Frame.of(screen);
            align.save(client.id, MAPPING, frame);
            engine.open(owner.plugin, client.player, "p", Map.of(), a -> {}, c -> {});
            var body = host.body(client.id);
            check(plain.serialize(body).split("\n", -1)[0].contains(text)
                    && GsonComponentSerializer.gson().serialize(body).contains(String.format("#07%02X%02X", 0x80 | screen >> 8, screen & 0xFF))
                    && plain.serialize(body).split("\n", -1).length == frame.rows(),
                "a calibrated player's first body line carries the notice for height " + screen);
            engine.click(client.player, clickAt(body, 100, 50 + 9 * frame.extra()));
            check(host.messages.getLast().equals("ok"), "canvas clicks keep their place under the notice at " + screen);
            if (frame.extra() >= 3) {
                engine.click(client.player, clickAt(host.body(client.id), 200, 9 * (frame.extra() - 3) + 3));
                check(host.messages.getLast().equals("top"), "reach-up row 0 keeps its clicks at " + screen);
            }
            engine.close(client.player);
        }
        check(Calibration.Frame.of(290).extra() == 3, "the 290-high frame puts reach-up row 0 on the notice's line");
        engine.client(client.player, ClientMods.report(480, 330));
        engine.open(owner.plugin, client.player, "p", Map.of(), a -> {}, c -> {});
        check(!plain.serialize(host.body(client.id)).contains(text), "a client-mod player gets no notice");
        engine.close(client.player);
        Client legacy = new Client();
        align.save(legacy.id, MAPPING);
        engine.open(owner.plugin, legacy.player, "p", Map.of(), a -> {}, c -> {});
        check(!plain.serialize(host.body(legacy.id)).contains(text), "an old fixed-body calibration gets no notice");
        engine.close(legacy.player);
        host.notice = "";
        engine.open(owner.plugin, client.player, "p", Map.of(), a -> {}, c -> {});
        Client other = new Client();
        align.save(other.id, MAPPING, Calibration.Frame.of(270));
        engine.open(owner.plugin, other.player, "p", Map.of(), a -> {}, c -> {});
        check(!plain.serialize(host.body(other.id)).contains(text), "screen-change-notice \"\" sends no notice");
    }

    /**
     * Menus zoom by GUI height / 360 (MenuZoom): the body is wider, every control's zoomed place takes its click, the
     * displays are drawn k times larger about the camera axis, a page shrinks k to fit its frame, and nothing zooms
     * on a 360-high GUI, an unpadded client, an old calibration or with the setting off.
     */
    private static void zoom() throws Exception {
        check(MenuZoom.spread(360) == 0 && MenuZoom.spread(371) == 0 && MenuZoom.steps(540) == 48
                && MenuZoom.spread(540) == 119 && new MenuZoom(48, 119, 226, 90).bodyWidth() == 700,
            "the reference height is not zoomed; 540 zooms 1.5 in a 700-wide body (a 4:3 screen less margins)");
        for (int screen = 238; screen <= 4000; screen++) {
            int spread = MenuZoom.spread(screen), width = HitSurface.BODY_WIDTH + 2 * spread;
            check(width <= MenuZoom.BODY_LIMIT && (spread == 0 || width <= screen * 4 / 3 - 20)
                    && (spread == 0) == (MenuZoom.steps(screen) == MenuZoom.STEPS || screen * 4 / 3 - 20 - 462 < 2),
                "zoomed body width fits a 4:3 screen and the Dialog limit at " + screen);
            check(HitSurface.ADVANCE + 2 * spread <= MenuZoom.BODY_LIMIT, "zoomed lines stay within one space glyph");
        }
        Path dir = Files.createTempDirectory(root, "zoom-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        StringBuilder grid = new StringBuilder("format: 4\nid: z\npages:\n  z:\n    elements:\n");
        for (int column = 0; column < 6; column++) for (int row = 0; row < 4; row++)
            grid.append("      b").append(column).append(row).append(": {button: x, size: [60, 20], at: [")
                .append(40 + 74 * column).append(", ").append(25 + 40 * row).append("], click: \"say: b")
                .append(column).append(row).append("\"}\n");
        grid.append("      label: {text: hello, at: [226, 170]}\n");
        Files.writeString(layouts.resolve("z.yml"), grid.toString());
        Files.writeString(layouts.resolve("r.yml"), """
            format: 4
            id: r
            reach-up: 90
            pages:
              r:
                elements:
                  high: {button: h, size: [100, 20], at: [226, -60], click: "say: high"}
                  low: {button: l, size: [100, 20], at: [226, 150], click: "say: low"}
            """);
        Files.writeString(layouts.resolve("n.yml"), """
            format: 4
            id: n
            corner-close: false
            pages:
              n:
                elements:
                  low: {button: l, size: [100, 12], at: [226, 150], click: "say: native"}
            """);
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        host.zoom = true;
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), List.of(), 2));
        var clients = new ClientMods();
        var engine = new MenuEngine(owner.plugin, host, displays((player, packet) -> serialize(packet)),
            align, cache, cache.read(), new RenderPreferences(dir.resolve("render-modes.properties")), clients);
        var page = cache.read().pages().get("z");
        var plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
        // Bodies for NativeFrameChecks.zoom: the real 26.3 Dialog must place and click them where these checks do.
        JsonArray fixtures = new JsonArray();
        for (var mapping : List.of(MAPPING, new Calibration.Mapping(310, 310, 221, 93)))
            for (int screen : new int[]{300, 360, 420, 540, 720, 1080, 1440}) {
                var frame = Calibration.Frame.of(screen);
                align.save(client.id, mapping, frame);
                var zoom = MenuZoom.of(frame, mapping, page);
                engine.open(owner.plugin, client.player, "z", Map.of(), a -> {}, c -> {});
                var body = host.body(client.id);
                check(host.bodyWidths.get(client.id) == zoom.bodyWidth()
                        && plain.serialize(body).split("\n", -1).length == frame.rows(),
                    "the body is " + zoom.bodyWidth() + " wide and fills the frame at " + screen);
                check(zoom.zoomed() == screen >= 372 && (screen > 720 || zoom.steps() == MenuZoom.steps(screen)),
                    "a full canvas zooms by GUI height / 360 (up to the widest body) at " + screen);
                double k = zoom.scale();
                JsonArray clicks = new JsonArray();
                for (int column = 0; column < 6; column++) for (int row = 0; row < 4; row++) {
                    double cx = 40 + 74 * column, cy = 25 + 40 * row;
                    for (double[] at : new double[][]{{cx, cy}, {cx - 28, cy - 8}, {cx + 28, cy + 8}, {cx - 28, cy + 8}}) {
                        int bx = (int) Math.floor(mapping.ox() + k * (at[0] - mapping.ox())) + zoom.spread();
                        int by = (int) Math.floor(mapping.oy() + k * (at[1] - mapping.oy())) + 9 * frame.extra();
                        String hit = clickAt(host.body(client.id), bx, by);
                        var expected = new JsonObject();
                        expected.addProperty("x", bx); expected.addProperty("y", by);
                        expected.addProperty("id", clickAt(body, bx, by));
                        clicks.add(expected);
                        engine.click(client.player, hit);
                        check(host.messages.getLast().equals("b" + column + row),
                            "zoomed " + k + " click at canvas " + at[0] + "," + at[1] + " reaches b" + column + row
                                + " at " + screen);
                    }
                }
                if (mapping == MAPPING) {
                    var fixture = new JsonObject();
                    fixture.addProperty("screen", screen);
                    fixture.addProperty("rows", frame.rows());
                    fixture.addProperty("bodyWidth", zoom.bodyWidth());
                    fixture.addProperty("spread", zoom.spread());
                    fixture.add("clicks", clicks);
                    fixture.add("body", JsonParser.parseString(GsonComponentSerializer.gson().serialize(body)));
                    fixtures.add(fixture);
                }
                if (zoom.zoomed()) {
                    double gap = 40 + 74 * 0 + 37;
                    int bx = (int) Math.floor(mapping.ox() + k * (gap - mapping.ox())) + zoom.spread();
                    int by = (int) Math.floor(mapping.oy() + k * (25 - mapping.oy())) + 9 * frame.extra();
                    check(noClickAt(host.body(client.id), bx, by), "the gap between zoomed buttons stays unclickable");
                    int right = (int) Math.ceil(mapping.ox() + k * (452 - mapping.ox())) + zoom.spread();
                    double top = mapping.oy() + k * (0 - mapping.oy()) + 9 * frame.extra();
                    int chromeRow = (int) Math.ceil(top / 9 - 1e-9);
                    check(clickAt(host.body(client.id), right - 6, 9 * chromeRow + 4)
                            .equals(identifier(host.exits.get(client.id))),
                        "the corner × sits at the zoomed canvas's top right at " + screen);
                    var drawn = zoom.drawn(mapping);
                    for (var p : MenuCache.prepare(page, drawn, RenderMode.ENHANCED)) {
                        if (Set.of("item", "block").contains(p.visual().kind())) continue;
                        near(mapping.ox() + mapping.sx() * p.side(), mapping.ox() + k * (p.visual().x() - mapping.ox()),
                            "displays are drawn k times larger about the axis (X) at " + screen);
                        near(mapping.oy() - mapping.sy() * p.up(), mapping.oy() + k * (p.visual().y() - mapping.oy()),
                            "displays are drawn k times larger about the axis (Y) at " + screen);
                    }
                }
                engine.close(client.player);
            }

        var frame = Calibration.Frame.of(540);
        align.save(client.id, MAPPING, frame);
        var reach = MenuZoom.of(frame, MAPPING, cache.read().pages().get("r"));
        check(reach.zoomed() && reach.steps() < MenuZoom.steps(540) && reach.fits(frame, cache.read().pages().get("r"))
                && !new MenuZoom(reach.steps() + 1, reach.spread(), 226, 90).fits(frame, cache.read().pages().get("r")),
            "a page reaching 90 up shrinks its zoom until its top row fits the frame: " + reach.steps());
        engine.open(owner.plugin, client.player, "r", Map.of(), a -> {}, c -> {});
        for (var target : List.of(new double[]{226, -60, 0}, new double[]{226, 150, 1})) {
            double k = reach.scale();
            int bx = (int) Math.floor(226 + k * (target[0] - 226)) + reach.spread();
            int by = (int) Math.floor(90 + k * (target[1] - 90)) + 9 * frame.extra();
            engine.click(client.player, clickAt(host.body(client.id), bx, by));
            check(host.messages.getLast().equals(target[2] == 0 ? "high" : "low"), "reach-up and canvas clicks zoom alike");
        }
        engine.close(client.player);
        engine.open(owner.plugin, client.player, "n", Map.of(), a -> {}, c -> {});
        var native_ = MenuZoom.of(frame, MAPPING, cache.read().pages().get("n"));
        check(host.closes.getLast() == MenuEngine.Close.NATIVE && native_.zoomed()
                && plain.serialize(host.body(client.id)).split("\n", -1).length == frame.rows() - 2,
            "a native-close page zooms above its footer");
        engine.click(client.player, clickAt(host.body(client.id), 226 + native_.spread(),
            (int) Math.floor(90 + native_.scale() * (150 - 90)) + 9 * frame.extra()));
        check(host.messages.getLast().equals("native"), "a zoomed native-close page keeps its low click");
        engine.close(client.player);

        host.zoom = false;
        engine.open(owner.plugin, client.player, "z", Map.of(), a -> {}, c -> {});
        check(host.bodyWidths.get(client.id) == HitSurface.BODY_WIDTH, "zoom off keeps the 462 body");
        engine.click(client.player, clickAt(host.body(client.id), 40, 25 + 9 * frame.extra()));
        check(host.messages.getLast().equals("b00"), "zoom off keeps canvas clicks in place");
        engine.close(client.player);
        host.zoom = true;
        align.save(client.id, MAPPING, Calibration.Frame.of(540, Calibration.Frame.MARGIN, 0));
        host.pad = 0;
        engine.open(owner.plugin, client.player, "z", Map.of(), a -> {}, c -> {});
        check(host.bodyWidths.get(client.id) == HitSurface.BODY_WIDTH, "an unpadded client is not zoomed");
        engine.close(client.player);
        host.pad = Calibration.PAD;
        align.save(client.id, MAPPING);
        engine.open(owner.plugin, client.player, "z", Map.of(), a -> {}, c -> {});
        check(host.bodyWidths.get(client.id) == HitSurface.BODY_WIDTH, "an old fixed-body calibration is not zoomed");
        engine.close(client.player);

        Client modded = new Client();
        engine.client(modded.player, ClientMods.report(960, 540));
        engine.open(owner.plugin, modded.player, "z", Map.of(), a -> {}, c -> {});
        var modZoom = MenuZoom.of(Calibration.Frame.of(540), ClientMods.MAPPING, page);
        check(modZoom.zoomed() && host.bodyWidths.get(modded.id) == modZoom.bodyWidth(), "client-mod players zoom too");
        int bx = (int) Math.floor(226 + modZoom.scale() * (40 - 226)) + modZoom.spread();
        int by = (int) Math.floor(90 + modZoom.scale() * (25 - 90)) + 9 * Calibration.Frame.of(540).extra();
        engine.click(modded.player, clickAt(host.body(modded.id), bx, by));
        check(host.messages.getLast().equals("b00"), "a zoomed mod menu is clickable where the mod draws it");
        engine.close(modded.player);
        Files.createDirectories(Path.of("build/native-evidence"));
        JsonObject zoomJson = new JsonObject();
        zoomJson.add("bodies", fixtures);
        JsonObject spreads = new JsonObject();
        for (int screen = 238; screen <= 1500; screen++) spreads.addProperty(Integer.toString(screen), MenuZoom.spread(screen));
        zoomJson.add("spreads", spreads);
        Files.writeString(Path.of("build/native-evidence/zoom-bodies.json"), zoomJson.toString());
        System.out.println("Zoom: 540 high → x" + MenuZoom.of(frame, MAPPING, page).scale() + " in a "
            + MenuZoom.of(frame, MAPPING, page).bodyWidth() + "-wide body; reach-up 90 page x" + reach.scale());
    }

    private static void clientMods() throws Exception {
        check(new ClientMods.Screen(480, 252).equals(ClientMods.decode(ClientMods.report(480, 252))),
            "a client report carries the GUI width and height");
        byte[] otherProtocol = ClientMods.report(480, 252);
        otherProtocol[3] = (byte) (ClientMods.PROTOCOL + 1);
        check(ClientMods.decode(otherProtocol) == null && ClientMods.decode(ClientMods.report(480, 237)) == null
            && ClientMods.decode(ClientMods.report(480, 238)) != null,
            "another protocol or a GUI lower than a 20-row body needs counts as no mod");
        rejects(() -> ClientMods.decode(Arrays.copyOf(ClientMods.report(480, 252), 13)), "trailing bytes are rejected");
        rejects(() -> ClientMods.decode(new byte[5]), "short reports are rejected");

        // The mod draws camera-plane point v at GUI originX + ORIGIN_X + UNIT·v.x, top + ORIGIN_Y − UNIT·v.y: every
        // enhanced anchor must land on its canvas position, with the shared mapping and no rider offset.
        for (var page : demo().values()) {
            var prepared = MenuCache.prepare(page, ClientMods.MAPPING, RenderMode.ENHANCED);
            for (var p : prepared) {
                if (Set.of("item", "block").contains(p.visual().kind())) continue;
                near(ClientMods.ORIGIN_X + ClientMods.UNIT * p.side(), p.visual().x(), page.id() + " mod projection X");
                near(ClientMods.ORIGIN_Y - ClientMods.UNIT * p.up(), p.visual().y(), page.id() + " mod projection Y");
            }
        }

        Path dir = Files.createTempDirectory(root, "client-mod-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("p.yml"), """
            format: 4
            id: p
            pages:
              p:
                elements:
                  ok: {button: a, size: [60, 20], at: [100, 50], click: "say: ok"}
                  fix: {button: b, size: [60, 20], at: [200, 50], click: calibrate}
            """);
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), List.of(), 2));
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var preferences = new RenderPreferences(dir.resolve("render-modes.properties"));
        var engine = new MenuEngine(owner.plugin, host, displays((player, packet) -> { serialize(packet); sent.add(packet); }),
            align, cache, cache.read(), preferences, new ClientMods());
        check(!engine.calibrated(client.player) && !engine.modded(client.player), "without a report the player must calibrate");
        engine.calibrate(client.player);
        check(engine.busy(client.id), "an uncalibrated player without the mod starts calibrating");
        engine.client(client.player, ClientMods.report(480, 252));
        check(!engine.busy(client.id) && engine.calibrated(client.player) && engine.modded(client.player)
            && engine.mode(client.player) == RenderMode.ENHANCED && align.get(client.id) == null,
            "a mod report ends the calibration in progress; the player counts as placed and is drawn enhanced, nothing saved");
        sent.clear();
        int begins = host.begins;
        var menu = engine.open(owner.plugin, client.player, "p", Map.of(), a -> {}, c -> {});
        var spawns = sent.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance)
            .map(WrapperPlayServerSpawnEntity.class::cast).toList();
        var scene = sent.getFirst() instanceof WrapperPlayServerPluginMessage message ? message : null;
        check(scene != null && scene.getChannelName().equals(ClientMods.SCENE) && host.begins == begins + 1,
            "the scene announcement goes out before any display");
        var in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(scene.getData()));
        int protocol = in.readInt(), kind = in.readByte(), serial = in.readInt(), top = in.readInt();
        double unit = in.readDouble(), ox = in.readDouble(), oy = in.readDouble();
        float gain = in.readFloat(), lift = in.readFloat();
        int[] ids = new int[in.readInt()];
        for (int i = 0; i < ids.length; i++) ids[i] = in.readInt();
        check(protocol == ClientMods.PROTOCOL && kind == ClientMods.SHOW && top == Calibration.Frame.of(252).top()
            && unit == ClientMods.UNIT && ox == ClientMods.ORIGIN_X && oy == ClientMods.ORIGIN_Y
            && gain == DisplayRenderer.MENU_GAIN && lift == DisplayRenderer.MENU_LIFT
            && Arrays.equals(ids, spawns.stream().mapToInt(WrapperPlayServerSpawnEntity::getEntityId).toArray()),
            "the scene names exactly the displays, the frame top and the shared projection");
        check(spawns.stream().noneMatch(spawn -> spawn.getEntityType() == EntityTypes.INTERACTION)
            && sent.stream().noneMatch(WrapperPlayServerCamera.class::isInstance),
            "no camera rig: the client keeps its own camera");
        var prepared = MenuCache.prepare(cache.read().pages().get("p"), ClientMods.MAPPING, RenderMode.ENHANCED);
        var first = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).findFirst().orElseThrow();
        var t = (com.github.retrooper.packetevents.util.Vector3f) value(first.getEntityMetadata(), 11);
        near(t.getX(), DisplayRenderer.MENU_GAIN * (float) (prepared.getFirst().side() + prepared.getFirst().tx()),
            "enhanced translation without any rider offset");
        double carried = DisplayRenderer.MENU_GAIN * (prepared.getFirst().tz() - prepared.getFirst().depth())
            - DisplayRenderer.MENU_LIFT;
        check(Math.abs(t.getZ() - carried) <= Math.ulp((float) carried) && -t.getZ() >= DisplayRenderer.MENU_LIFT,
            "enhanced depth is carried ahead of the world, past the lift: " + t.getZ());
        var frame = Calibration.Frame.of(252);
        engine.click(client.player, clickAt(host.body(client.id), 100, 50 + 9 * frame.extra()));
        check(host.messages.getLast().equals("ok"), "the Dialog body is laid out in the frame of the reported GUI height");
        int messages = host.messages.size();
        engine.click(client.player, clickAt(host.body(client.id), 200, 50 + 9 * frame.extra()));
        check(menu.active() && host.presetViews.isEmpty() && host.messages.size() == messages + 1
            && host.messages.getLast().contains("无需定位"), "the calibrate action only explains that the mod places the menu");
        sent.clear();
        engine.client(client.player, ClientMods.report(640, 252));
        check(sent.isEmpty() && menu.active(), "a width change alone is the mod's business");
        engine.client(client.player, ClientMods.report(640, 330));
        check(menu.active() && sent.getFirst() instanceof WrapperPlayServerPluginMessage again
            && again.getChannelName().equals(ClientMods.SCENE)
            && java.nio.ByteBuffer.wrap(again.getData(), 9, 4).getInt() == Calibration.Frame.of(330).top()
            && sent.getLast() instanceof WrapperPlayServerPluginMessage previous
            && java.nio.ByteBuffer.wrap(previous.getData(), 5, 4).getInt() == serial,
            "a new GUI height shows the menu again in its frame; the old scene ends after its displays are gone");
        var nextScene = java.nio.ByteBuffer.wrap(((WrapperPlayServerPluginMessage) sent.getFirst()).getData());
        int reshown = nextScene.getInt(5);
        var nextIds = new int[nextScene.getInt(45)];
        for (int i = 0; i < nextIds.length; i++) nextIds[i] = nextScene.getInt(49 + 4 * i);
        check(reshown != serial && Arrays.equals(nextIds, ids) && sent.size() == 2,
            "the same page in a new frame keeps every display: only the new scene and the old scene's end go out");
        sent.clear();
        engine.close(client.player);
        check(sent.size() == 2 && sent.getFirst() instanceof WrapperPlayServerDestroyEntities
            && sent.getLast() instanceof WrapperPlayServerPluginMessage end && end.getData()[4] == ClientMods.END,
            "closing removes the displays, then ends the scene; no camera packet");
        preferences.save(client.id, RenderMode.COMPATIBLE);
        check(engine.mode(client.player) == RenderMode.ENHANCED, "with the mod the saved preference does not apply");
        engine.open(owner.plugin, client.player, "p", Map.of(), a -> {}, c -> {});
        engine.client(client.player, otherProtocol);
        check(!engine.busy(client.id) && !engine.modded(client.player) && !engine.calibrated(client.player)
            && engine.mode(client.player) == RenderMode.COMPATIBLE,
            "an unusable report closes the mod's menu and the player is back to calibrating with their preference");

        Client joined = new Client();
        align.save(joined.id, MAPPING);
        List<LumaMenuApi.Closed> joinedClosed = new ArrayList<>();
        var early = engine.open(owner.plugin, joined.player, "p", Map.of(), a -> {}, joinedClosed::add);
        sent.clear();
        int begins2 = host.begins, ends2 = host.ends;
        engine.client(joined.player, ClientMods.report(480, 252));
        check(early.active() && joinedClosed.isEmpty() && engine.mode(joined.player) == RenderMode.ENHANCED
                && host.ends == ends2 + 1 && host.begins == begins2
                && sent.stream().anyMatch(p -> p instanceof WrapperPlayServerPluginMessage m
                    && m.getChannelName().equals(ClientMods.SCENE) && m.getData()[4] == ClientMods.SHOW)
                && sent.stream().anyMatch(p -> p instanceof WrapperPlayServerCamera c
                    && c.getCameraId() == joined.player.getEntityId()),
            "the mod's first report after a menu opened on join hands the menu to the mod instead of closing it");
        engine.click(joined.player, clickAt(host.body(joined.id), 100, 50 + 9 * Calibration.Frame.of(252).extra()));
        check(host.messages.getLast().equals("ok"), "the handed-over menu is clickable in the mod's frame");
        sent.clear();
        engine.client(joined.player, otherProtocol);
        check(early.active() && joinedClosed.isEmpty() && host.begins == begins2 + 1
                && sent.stream().anyMatch(p -> p instanceof WrapperPlayServerPluginMessage m && m.getData()[4] == ClientMods.END)
                && sent.stream().anyMatch(WrapperPlayServerCamera.class::isInstance),
            "a calibrated player whose mod goes away keeps the menu, drawn by the camera rig again");
        engine.close(joined.player);
        check(host.errors.isEmpty(), "client mod flow has no failures");
    }

    /** Clicks this engine's calibration through, aiming like a client whose probe is {@link #MAPPING}. */
    private static void finishCalibration(MenuEngine engine, Host host, Client client) {
        var shadow = new Calibration.Attempt(host.clicks);
        for (int i = 0; i < 60 && !shadow.complete(); i++) {
            var box = cellAt(shadow, where(shadow, 327, MAPPING));
            shadow.choose(box);
            engine.click(client.player, clickAt(host.body(client.id), box.x() + box.width() / 2, box.y() + box.height() / 2));
        }
    }

    /** A calibration fits only clients with the same Dialog body padding; enhanced mode needs the 26.3 shaders. */
    private static void clientGenerations() throws Exception {
        Path dir = Files.createTempDirectory(root, "generations-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.copy(Path.of("src/main/resources/defaults/zh_CN/layouts/calibration-check.yml"), layouts.resolve("calibration-check.yml"));
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), align.all(), 2));
        var engine = new MenuEngine(owner.plugin, host, displays((player, packet) -> serialize(packet)), align, cache,
            cache.read(), new RenderPreferences(dir.resolve("render-modes.properties")));
        align.save(client.id, MAPPING, Calibration.Frame.of(300));
        check(engine.calibrated(client.player), "a padded calibration fits a padded client");
        host.pad = 0;
        check(!engine.calibrated(client.player), "a client before 1.21.11 must calibrate again over a padded calibration");
        align.save(client.id, MAPPING, Calibration.Frame.of(300, Calibration.Frame.MARGIN, 0));
        check(engine.calibrated(client.player), "an unpadded calibration fits the unpadded client");
        host.pad = Calibration.PAD;
        check(!engine.calibrated(client.player), "and not a padded one");
        engine.mode(client.player, RenderMode.ENHANCED);
        check(engine.mode(client.player) == RenderMode.ENHANCED, "26.3 clients may use enhanced mode");
        host.enhanced = false;
        check(engine.mode(client.player) == RenderMode.COMPATIBLE, "older clients are drawn compatibly whatever they chose");
        rejects(() -> engine.mode(client.player, RenderMode.ENHANCED), "older clients cannot choose enhanced mode");
    }
    /** One click on the shadow's cross, mirrored in the engine. */
    private static void clickCross(MenuEngine engine, Host host, Client client, Calibration.Attempt shadow) {
        var box = cellAt(shadow, where(shadow, 327, MAPPING));
        shadow.choose(box);
        engine.click(client.player, clickAt(host.body(client.id), box.x() + box.width() / 2, box.y() + box.height() / 2));
    }

    /** "‹ 上一步" takes one click back; a click that disagrees repeats the corner, a second one starts over. */
    private static void calibrationUndo() throws Exception {
        Path dir = Files.createTempDirectory(root, "calibration-undo-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("p.yml"), """
            format: 4
            id: p
            pages:
              p:
                elements:
                  t: {text: p, at: [100, 50]}
            """);
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        host.clicks = 3;
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), align.all(), 2));
        var engine = new MenuEngine(owner.plugin, host, displays((player, packet) -> serialize(packet)), align, cache,
            cache.read(), new RenderPreferences(dir.resolve("render-modes.properties")));
        engine.calibrate(client.player);
        String body = GsonComponentSerializer.gson().serialize(host.body(client.id));
        check(host.titles.get(client.id).contains("十字的正中心") && host.titles.get(client.id).contains("左上 · 1/4 · 1/3")
            && !body.contains("上一步"), "the calibration title says where to click; no undo before the first click");
        var shadow = new Calibration.Attempt(3);
        clickCross(engine, host, client, shadow);
        body = GsonComponentSerializer.gson().serialize(host.body(client.id));
        check(body.contains("上一步") && host.titles.get(client.id).contains("左上 · 1/4 · 2/3"), "after a click the undo button shows");
        // The top-left corner is being measured, so undo sits on the right of row 0.
        engine.click(client.player, clickAt(host.body(client.id), HitSurface.undoX(false) + 30, 4));
        shadow = shadow.undo();
        check(engine.busy(client.id) && host.titles.get(client.id).contains("左上 · 1/4 · 1/3"), "undo goes back one click");
        for (int i = 0; i < 3; i++) clickCross(engine, host, client, shadow);
        check(host.titles.get(client.id).contains("右上 · 2/4 · 1/3"), "the first corner is done");
        clickCross(engine, host, client, shadow);
        engine.click(client.player, clickAt(host.body(client.id), HitSurface.undoX(true) + 30, 4));
        shadow = shadow.undo();
        check(host.titles.get(client.id).contains("右上 · 2/4 · 1/3"), "undo on a right corner sits on the left of row 0");
        // Three clicks at the far left for the top-right corner: the corner fit rejects them.
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 3; i++) {
                var cell = shadow.cells().getFirst();
                engine.click(client.player, clickAt(host.body(client.id), cell.x() + cell.width() / 2, cell.y() + Math.max(cell.height() / 2, 9)));
                try { shadow.choose(shadow.cells().stream().filter(b -> b.contains(cell.x() + cell.width() / 2, cell.y() + Math.max(cell.height() / 2, 9))).findFirst().orElseThrow()); }
                catch (Calibration.Rejected rejected) { shadow = round == 0 ? shadow.restartCorner() : shadow.restart(); }
            }
            check(engine.busy(client.id) && host.titles.get(client.id).contains(round == 0 ? "重新点这个角" : "从第一个角重新开始")
                && host.titles.get(client.id).contains(round == 0 ? "右上 · 2/4 · 1/3" : "左上 · 1/4 · 1/3"),
                (round == 0 ? "a rejected corner is measured again" : "a second rejection starts over") + " title=" + host.titles.get(client.id) + " busy=" + engine.busy(client.id) + " msgs=" + host.messages.subList(Math.max(0, host.messages.size() - 3), host.messages.size()));
        }
        for (int i = 0; i < 60 && !shadow.complete(); i++) clickCross(engine, host, client, shadow);
        check(engine.calibrated(client.player) && !engine.busy(client.id) && host.errors.isEmpty(),
            "the calibration still completes after undo and rejections");
    }

    private static void calibrationCheck() throws Exception {
        Path dir = Files.createTempDirectory(root, "calibration-check-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.copy(Path.of("src/main/resources/defaults/zh_CN/layouts/calibration-check.yml"), layouts.resolve("calibration-check.yml"));
        Files.writeString(layouts.resolve("p.yml"), """
            format: 4
            id: p
            pages:
              p:
                elements:
                  align: {button: a, size: [60, 20], at: [100, 50], click: calibrate}
            """);
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), align.all(), 2));
        DisplayRenderer renderer = displays((player, packet) -> serialize(packet));
        var engine = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        var store = align.presets();
        for (int clicks : new int[]{2, 4}) {
            host.clicks = clicks;
            engine.calibrate(client.player);
            if (!engine.busy(client.id)) host.choose(MenuEngine.PresetAction.ADD, -1);
            check(engine.busy(client.id) && host.messages.getLast().contains("每处" + clicks + "次，共" + 4 * clicks + "次"),
                "the calibration prompt tells the configured click count");
            finishCalibration(engine, host, client);
            check(engine.calibrated(client.player) && MenuEngine.CHECK_PAGE.equals(engine.page(client.player))
                && GsonComponentSerializer.gson().serialize(host.body(client.id)).contains("lumamenu:hit_debug"),
                clicks + " clicks per corner finish into the check page with the hit areas tinted");
            check(!host.escapes.getLast() && !GsonComponentSerializer.gson().serialize(host.body(client.id)).contains("lumamenu:chrome"),
                "the check page has neither Esc nor a Dialog X");
            engine.close(client.player);
            check(engine.activeCount() == 0 && !renderer.active(client.id), "closing the check page cleans up");
        }
        host.clicks = 3;
        check(store.list(client.id).size() == 2, "each new calibration took a new preset");
        // The calibrated frame puts extra rows above the canvas.
        int below = 9 * align.frame(client.id).extra();
        var menu = engine.open(owner.plugin, client.player, "p", Map.of(), a -> {}, c -> {});
        engine.click(client.player, clickAt(host.body(client.id), 100, 50 + below));
        host.choose(MenuEngine.PresetAction.ADD, -1);
        check(!menu.active() && engine.busy(client.id), "a new preset from a menu starts calibrating");
        finishCalibration(engine, host, client);
        check(MenuEngine.CHECK_PAGE.equals(engine.page(client.player)) && store.list(client.id).size() == 3
            && store.active(client.id) == 3, "the menu's calibration is saved as preset 3 and shows the check page");
        engine.click(client.player, clickAt(host.body(client.id), 282, 170 + below));
        check(engine.busy(client.id) && engine.page(client.player) == null, "the check page's 重新定位 measures again");
        finishCalibration(engine, host, client);
        check(store.list(client.id).size() == 3 && store.active(client.id) == 3
            && MenuEngine.CHECK_PAGE.equals(engine.page(client.player)),
            "measuring again overwrites the same preset instead of adding one");
        int scheduled = host.scheduled.size();
        engine.click(client.player, clickAt(host.body(client.id), 170, 170 + below));
        check(engine.page(client.player) == null && host.scheduled.size() == scheduled + 1, "对齐了 closes the check page");
        host.runLater();
        check("p".equals(engine.page(client.player)), "closing the check page returns to the menu it came from");
        engine.close(client.player);
        check(host.errors.isEmpty() && host.begins == host.ends && engine.activeCount() == 0 && !renderer.active(client.id),
            "check-page flow has no failures and ends every camera");
    }

    private static void templates() throws Exception {
        Path dir = Files.createTempDirectory(root, "templates-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("tpl.yml"), """
            format: 4
            id: tpl
            session:
              editing: 'false'
              notice: ''
              selection: none
            data:
              level: {type: papi, source: '%mmocore_level%', fallback: '-', max-length: 6}
              pvp: {type: skript, source: 'pvp::{uuid}', fallback: nopvp, values: {'true': 开启, 'false': 关闭}}
              edit-label: {type: session, source: editing, values: {'true': 完成, 'false': 编辑}}
              name: {type: external, source: who, fallback: nobody}
              greeting: {type: literal, source: '你好 {name} {level}'}
              unused: {type: papi, source: '%never%'}
              edge: {type: session, source: editing, values: {'true': '#556677', 'false': '#A0A0A0'}}
            pages:
              main:
                elements:
                  edgebar: {rect: '{edge}', size: [20, 4], at: [20, 172]}
                  edgetext: {text: edgetext, color: '{edge}', at: [60, 172]}
                  title: {text: 'T {greeting} {pvp} {edit-label} {selection} [{notice}] {server}', at: [226, 20]}
                  edit: {button: e, size: [80, 20], at: [100, 60], click: ['toggle: editing', 'notice: 已切换']}
                  pick: {button: p, size: [80, 20], at: [300, 60], click: 'set: selection {name}', hint: '%rank% {level}'}
                  over: {button: overlabel, size: [120, 40], at: [226, 130], layer: 1, show-if: '{editing}', click: 'say: over'}
                  under: {button: u, size: [120, 40], at: [226, 130], click: 'say: under'}
                  box:
                    show-if: '{editing}'
                    group:
                      inner: {text: innerlabel, at: [40, 160]}
                  go: {button: g, size: [40, 20], at: [400, 160], click: 'page: second'}
              second:
                elements:
                  s: {text: 'S {selection}', at: [100, 20]}
                  back: {button: b, size: [40, 20], at: [100, 100], click: back}
            """);
        var pages = Layouts.load(layouts);
        var main = pages.get("main");
        check(main.variables().keySet().equals(new LinkedHashSet<>(List.of("level", "pvp", "edit-label", "name", "greeting", "edge")))
            && pages.get("second").variables().isEmpty()
            && main.state().equals(Map.of("editing", "false", "notice", "", "selection", "none")),
            "pages keep only the declared variables they reach (literal sources followed) and the file state");
        check(main.controls().stream().filter(c -> c.id().equals("over")).findFirst().orElseThrow().visibleIf().equals(List.of("{editing}"))
            && main.visuals().stream().filter(v -> v.id().equals("box/inner")).findFirst().orElseThrow().visibleIf().equals(List.of("{editing}")),
            "visible-if reaches the node's displays, its click area and group children");
        rejects(() -> parse("format: 4\nid: test\nsession: {a: x}\npages:\n  test:\n    elements: {b: {button: x, at: [226, 90], click: 'set: nope 1'}}"),
            "set/toggle of undeclared state is rejected at reload");
        rejects(() -> parse("format: 4\nid: test\ndata: {a: {type: bogus, source: x}}\npages:\n  test:\n    elements: {}"), "unknown variable types are rejected");
        rejects(() -> parse("format: 4\nid: test\ndata: {player: {type: literal, source: x}}\npages:\n  test:\n    elements: {}"), "built-in names cannot be redeclared");
        check(MenuVariables.shortNumber("1234567", 6).equals("MAX") && MenuVariables.shortNumber("12345", 6).equals("12345")
            && MenuVariables.shortNumber("abc", 6).equals("-"), "max-length shortens long numbers");
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        host.papi.put("mmocore_level", "1234567");
        host.papi.put("rank", "VIP");
        host.skript.put("pvp::" + client.id, true);
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(pages, align.all(), 2));
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var renderer = displays((player, packet) -> { serialize(packet); sent.add(packet); });
        var engine = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        java.util.function.Function<String, Boolean> shown = marker -> sent.stream()
            .filter(WrapperPlayServerEntityMetadata.class::isInstance).map(WrapperPlayServerEntityMetadata.class::cast)
            .flatMap(m -> m.getEntityMetadata().stream()).filter(d -> d.getIndex() == 23 && d.getValue() instanceof Component)
            .anyMatch(d -> GsonComponentSerializer.gson().serialize((Component) d.getValue()).contains(marker));
        java.util.function.BiConsumer<Integer, Integer> click = (x, y) ->
            engine.click(client.player, clickAt(host.body(client.id), x, y));
        var handle = engine.open(owner.plugin, client.player, "main", Map.of("who", "Alice"), a -> {}, c -> {});
        check(shown.apply("T 你好 Alice MAX 开启 编辑 none [] testserver"),
            "papi, skript with {uuid}, state, external and literal variables expand in declaration order");
        check(GsonComponentSerializer.gson().serialize(host.body(client.id)).contains("VIP MAX"),
            "tooltips expand variables, then inline %placeholders%");
        check(!shown.apply("overlabel") && !shown.apply("innerlabel"), "visible-if false hides the displays");
        java.util.function.IntPredicate background = argb -> sent.stream()
            .filter(WrapperPlayServerEntityMetadata.class::isInstance).map(WrapperPlayServerEntityMetadata.class::cast)
            .flatMap(m -> m.getEntityMetadata().stream()).anyMatch(d -> d.getIndex() == 25 && d.getValue().equals(argb));
        check(background.test(0xFFA0A0A0) && shown.apply("\"color\":\"#A0A0A0\",\"text\":\"edgetext\""),
            "rectangle and text colors expand variables when shown");
        var edgebar = main.visuals().stream().filter(v -> v.id().equals("edgebar")).findFirst().orElseThrow();
        check(edgebar.colorSource().equals("{edge}") && DisplayRenderer.color(edgebar, t -> t.replace("{edge}", "red")) == 0xFFFFFF,
            "a color that does not expand to #RRGGBB falls back to the default");
        click.accept(226, 130);
        check(host.messages.equals(List.of("under")), "a hidden control gives its area to the control beneath");
        sent.clear();
        click.accept(100, 60);
        check(shown.apply("T 你好 Alice MAX 开启 完成 none [已切换] testserver") && shown.apply("overlabel") && shown.apply("innerlabel"),
            "toggle and notice apply after the chain; text and visible-if update in place");
        check(sent.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance).count() >= 2
            && sent.stream().noneMatch(WrapperPlayServerDestroyEntities.class::isInstance),
            "newly visible nodes spawn; existing displays stay in place");
        check(background.test(0xFF556677) && shown.apply("\"color\":\"#556677\",\"text\":\"edgetext\""),
            "variable colors update in place when their value changes");
        click.accept(226, 130);
        check(host.messages.getLast().equals("over"), "a control shown by visible-if takes its area back");
        click.accept(300, 60);
        check(shown.apply("完成 Alice [已切换]"), "set expands its value before storing it");
        click.accept(400, 160);
        check("second".equals(handle.page()) && shown.apply("S Alice"), "state is shared by every page of one layout file");
        click.accept(100, 100);
        click.accept(226, 130);
        check("main".equals(handle.page()) && host.messages.getLast().equals("over"), "state survives navigating back");
        engine.open(owner.plugin, client.player, "main", Map.of(), a -> {}, c -> {});
        check(shown.apply("T 你好 nobody MAX 开启 编辑 none [] testserver"), "a new session starts from the declared state");
        host.skript.clear();
        host.papi.clear();
        sent.clear();
        engine.refresh(client.player);
        check(shown.apply("T 你好 nobody - nopvp 编辑"), "missing PAPI/Skript values fall back");
        check(host.errors.isEmpty(), "template sessions report no failures");
    }

    /** Offsets naming variables: placed per value at runtime, displays move in place, clicks follow. */
    private static void offsets() throws Exception {
        Path dir = Files.createTempDirectory(root, "offsets-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("moving.yml"), """
            format: 4
            id: moving
            data:
              row-y: {type: external, source: row-y, fallback: '40'}
            pages:
              moving:
                elements:
                  row:
                    at: [100, '{row-y}']
                    group:
                      base: {button: rowlabel, size: [80, 20], click: 'callback: row'}
                      inner:
                        at: [150, '{row-y}']
                        group:
                          deep: {button: deep, size: [40, 10], click: 'callback: deep'}
                  still: {button: s, size: [40, 20], at: [300, 160], click: 'callback: still'}
            """);
        var page = Layouts.load(layouts).get("moving");
        var bg = page.visuals().stream().filter(v -> v.id().equals("row/base/bg")).findFirst().orElseThrow();
        check(page.moves().size() == 2 && bg.x() == 100 && bg.y() == 0 && page.variables().containsKey("row-y"),
            "variable offsets compile at 0 and record their moves; their variables are evaluated");
        var placed = page.moved(page.shifts(t -> t.replace("{row-y}", "60")));
        var movedBg = placed.visuals().stream().filter(v -> v.id().equals("row/base/bg")).findFirst().orElseThrow();
        var deep = placed.visuals().stream().filter(v -> v.id().equals("row/inner/deep/bg")).findFirst().orElseThrow();
        var still = placed.visuals().stream().filter(v -> v.id().equals("still/bg")).findFirst().orElseThrow();
        check(movedBg.y() == 60 && deep.x() == 250 && deep.y() == 120 && still.y() == 160
                && placed.controls().stream().filter(c -> c.id().equals("row/base")).findFirst().orElseThrow().box().y()
                    == page.controls().stream().filter(c -> c.id().equals("row/base")).findFirst().orElseThrow().box().y() + 60,
            "nested moves add up; displays and click boxes shift, other nodes stay");
        check(page.shifts(t -> t.replace("{row-y}", "abc")) == null, "unparsable offsets count as 0");
        rejects(() -> parse("format: 4\nid: test\npages: {test: {elements: {g: {at: [0, '{v}'], turn: [0, 0, 10], group: {t: {text: x}}}}}}"),
            "variable positions reject turn on the moved element");
        rejects(() -> parse("format: 4\nid: test\npages:\n  test:\n    elements: {g: {at: [226, 90], turn: [0, 0, 10], group: {t: {text: x, at: [0, '{v}']}}}}"),
            "variable positions reject a turned parent");
        rejects(() -> parse("format: 4\nid: test\npages: {test: {elements: {t: {text: x, layer: '{v}'}}}}"),
            "layer cannot name variables");
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), align.all(), 2));
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var renderer = displays((player, packet) -> { serialize(packet); sent.add(packet); });
        var engine = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        List<String> callbacks = new ArrayList<>();
        java.util.function.BiFunction<Integer, Integer, Boolean> click = (x, y) -> {
            String id;
            try { id = clickAt(host.body(client.id), x, y); } catch (AssertionError none) { return false; }
            engine.click(client.player, id);
            return true;
        };
        var handle = engine.open(owner.plugin, client.player, "moving", Map.of("row-y", "60"), a -> callbacks.add(a.value()), c -> {});
        check(click.apply(100, 60) && callbacks.getLast().equals("row") && click.apply(250, 120)
                && callbacks.getLast().equals("deep") && !click.apply(100, 0),
            "the opening value places the rows and their click areas");
        sent.clear();
        handle.update(Map.of("row-y", "100"));
        check(sent.stream().noneMatch(WrapperPlayServerSpawnEntity.class::isInstance)
                && sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance).count() >= 4,
            "a new value moves the displays in place without respawning");
        check(click.apply(100, 100) && callbacks.getLast().equals("row") && !click.apply(100, 60)
                && click.apply(300, 160) && callbacks.getLast().equals("still"),
            "click areas follow the new value; fixed controls keep theirs");
        sent.clear();
        handle.update(Map.of("row-y", "100"));
        check(sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
                .map(m -> (WrapperPlayServerEntityMetadata) m).noneMatch(m -> m.getEntityMetadata().stream().anyMatch(d -> d.getIndex() == 11)),
            "an unchanged value resends no poses");
        handle.update(Map.of("details-full", "第一行\n第二行"));
        rejects(() -> handle.update(Map.of("bad", "a\rb")), "carriage returns in API values are rejected");
        check(host.errors.isEmpty(), "moving sessions report no failures; multi-line API values are accepted");
    }

    /** Forms asked in chat: the menu is put away, answers land in state or the API callback. */
    private static void forms() throws Exception {
        Set<String> names = new HashSet<>();
        for (int i = 0; i < 64; i++) {
            String name = MenuEngine.inputName(i);
            check(name.chars().allMatch(c -> Character.isLetterOrDigit(c) || c == '_') && names.add(name),
                "native input names are distinct and valid for vanilla (letters, digits, _), whatever the layout keys");
        }
        Path dir = Files.createTempDirectory(root, "forms-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("askme.yml"), """
            format: 4
            id: askme
            session: {name: 无, city: 无, notice: ''}
            forms:
              rename:
                title: 改名
                submit: 保存
                cancel: 返回
                fields:
                  name: {label: 名字, initial: '{name}', max-length: 4}
                  city: {label: 城市}
              api:
                title: API
                fields:
                  member: {label: 成员, max-length: 36}
                  note: {label: 备注, max-length: 100}
            pages:
              askme:
                elements:
                  ask: {button: ask, size: [80, 20], at: [100, 60], click: ['form: rename', 'notice: 已保存 {name}/{city}']}
                  show: {text: 'N={name} C={city} [{notice}]', at: [226, 20]}
            """);
        rejects(() -> parse("format: 4\nid: test\nsession: {a: x}\npages:\n  test:\n    elements: {b: {button: x, at: [226, 90], click: 'form: nope'}}"),
            "form actions must name a declared form");
        rejects(() -> parse("format: 4\nid: test\nsession: {a: x}\nforms: {f: {fields: {b: {label: B}}}}\npages:\n  test:\n    elements: {b: {button: x, at: [226, 90], click: 'form: f'}}"),
            "form fields asked from YAML must be declared state");
        rejects(() -> parse("format: 4\nid: test\nforms: {f: {fields: {}}}\npages:\n  test:\n    elements: {}"), "forms need fields");
        rejects(() -> parse("format: 4\nid: test\nsession: {name: x}\ndata: {name: {type: papi, source: '%player_name%'}}\npages:\n  test:\n    elements: {}"),
            "a state key shadowed by another variable is rejected");
        parse("format: 4\nid: test\nsession: {size: '1'}\ndata: {size: {type: session, source: size}}\npages:\n  test:\n    elements: {}");
        rejects(() -> parse("format: 4\nid: test\nforms: {f: {fields: {a: {label: A, max-length: 257}}}}\npages:\n  test:\n    elements: {}"),
            "form max-length is 1..256");
        parse("format: 4\nid: test\nforms: {f: {fields: {a: {label: A, max-length: 256}}}}\npages:\n  test:\n    elements: {}");
        int lastWidth = 0, lastLines = -1, lastHeight = 20;
        for (int limit = 1; limit <= MenuEngine.MAX_INPUT; limit++) {
            var box = new MenuEngine.Input("k", "K", "", limit);
            int height = box.multiline() ? box.height() : 20;
            check(box.width() >= lastWidth && box.width() >= 80 && box.width() <= MenuEngine.INPUT_WIDTH
                    && height >= lastHeight && height <= 512 && box.multiline() == (limit > MenuEngine.SINGLE_LINE_INPUT),
                "input boxes never shrink as the limit grows and stay inside the client's bounds: " + limit);
            check(box.lines() >= lastLines || lastLines <= 0, "rows only grow: " + limit);
            lastWidth = box.width(); lastLines = box.lines(); lastHeight = height;
        }
        check(new MenuEngine.Input("k", "K", "", 8).width() < new MenuEngine.Input("k", "K", "", 24).width()
                && new MenuEngine.Input("k", "K", "", 32).width() == 300 && !new MenuEngine.Input("k", "K", "", 48).multiline()
                && new MenuEngine.Input("k", "K", "", 49).lines() == 2
                && new MenuEngine.Input("k", "K", "", 64).lines() == 2 && new MenuEngine.Input("k", "K", "", 128).lines() == 4
                && new MenuEngine.Input("k", "K", "", 200).lines() == 7 && new MenuEngine.Input("k", "K", "", 256).lines() == 8
                && new MenuEngine.Input("k", "K", "", 256).height() == 80,
            "a larger limit gives a larger box: single lines widen to 300, then 2..8 rows");
        var formOnly = parse("""
            format: 4
            id: test
            session: {s: ''}
            data:
              raw: {type: skript, source: 'x::{uuid}', fallback: ''}
              head: {type: literal, source: 'H'}
            forms: {f: {title: '{head}', fields: {s: {label: S, initial: '{raw}', max-length: 200}}}}
            pages:
              test:
                elements: {b: {button: x, at: [226, 90], click: 'form: f'}}
            """).get("test");
        check(formOnly.variables().containsKey("raw") && formOnly.variables().containsKey("head"),
            "variables used only by a form's title or initial value are still evaluated");
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), align.all(), 2));
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var renderer = displays((player, packet) -> { serialize(packet); sent.add(packet); });
        var engine = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        java.util.function.Function<String, Boolean> shown = marker -> sent.stream()
            .filter(WrapperPlayServerEntityMetadata.class::isInstance).map(WrapperPlayServerEntityMetadata.class::cast)
            .flatMap(m -> m.getEntityMetadata().stream()).filter(d -> d.getIndex() == 23 && d.getValue() instanceof Component)
            .anyMatch(d -> GsonComponentSerializer.gson().serialize((Component) d.getValue()).contains(marker));
        var handle = engine.open(owner.plugin, client.player, "askme", Map.of(), a -> {}, c -> {});
        int ends = host.ends, hides = host.hides, shows = host.corners.size();
        var menuBody = host.body(client.id);
        sent.clear();
        engine.click(client.player, clickAt(menuBody, 100, 60));
        var first = host.forms.getLast();
        check(first.title().equals("改名") && first.submit().equals("保存") && first.cancel().equals("返回")
                && first.inputs().equals(List.of(new MenuEngine.Input("name", "名字", "无", 4),
                    new MenuEngine.Input("city", "城市", "", 64))),
            "a form shows every field with expanded label, initial value and limit");
        check(host.ends == ends && host.hides == hides && host.corners.size() == shows && engine.stamp(client.id) != null
                && sent.stream().noneMatch(WrapperPlayServerDestroyEntities.class::isInstance),
            "the form Dialog only replaces the menu's Dialog: displays, inventory mask and stamp stay");
        handle.update(Map.of("x", "1"));
        check(host.corners.size() == shows, "updates while the form is open wait for the menu's Dialog");
        host.submit(Map.of("name", "一二三四五", "city", "x"));
        check(host.messages.getLast().contains("内容无效") && host.corners.size() == shows + 1 && host.body(client.id) != null,
            "too long answers are refused and the menu comes back");
        engine.click(client.player, clickAt(host.body(client.id), 100, 60));
        sent.clear();
        host.submit(Map.of("name", "阿明", "city", "北京"));
        check(shown.apply("N=阿明 C=北京 [已保存 阿明/北京]") && sent.stream().noneMatch(WrapperPlayServerSpawnEntity.class::isInstance),
            "answers land in state, the menu's Dialog returns, displays update in place and the rest of the chain runs");
        engine.click(client.player, clickAt(host.body(client.id), 100, 60));
        host.papi.put("pa_b", "LEAK");
        sent.clear();
        host.submit(Map.of("name", "%{x}", "city", "%pa_b%{name}100%"));
        check(shown.apply("N=%{x} C=%pa_b%{name}100% [已保存 %{x}/%pa_b%{name}100%]") && !shown.apply("LEAK"),
            "typed % and {name} show as typed: values are never expanded as placeholders or tokens");
        engine.click(client.player, clickAt(host.body(client.id), 100, 60));
        check(host.forms.getLast().inputs().getFirst().initial().equals("%{x}"),
            "an initial value holding % and braces comes back unchanged");
        client.op = true;
        sent.clear();
        host.submit(Map.of("name", "无", "city", "%pa_b%"));
        check(shown.apply("C=LEAK"), "an operator's typed %placeholder% still expands");
        client.op = false;
        engine.click(client.player, clickAt(host.body(client.id), 100, 60));
        sent.clear();
        host.submit(Map.of("name", "无", "city", "%pa_b%"));
        check(shown.apply("C=%pa_b%") && !shown.apply("C=LEAK"),
            "the same text typed without operator rights stays literal, replacing the operator's trust");
        engine.click(client.player, clickAt(host.body(client.id), 100, 60));
        engine.click(client.player, clickAt(host.body(client.id), 100, 60));
        host.submit(Map.of("name", "阿明", "city", "北京"));
        engine.click(client.player, clickAt(host.body(client.id), 100, 60));
        check(host.forms.getLast().inputs().getFirst().initial().equals("阿明"), "initial values expand from state");
        var stale = host.submitted;
        int beforeCancel = host.corners.size();
        sent.clear();
        host.cancelForm();
        check(host.corners.size() == beforeCancel + 1 && !shown.apply("[已保存"),
            "cancel or Esc returns to the menu, state unchanged, rest of the chain skipped");
        stale.accept(Map.of("name", "晚到", "city", "x"));
        check(host.corners.size() == beforeCancel + 1 && !shown.apply("晚到"), "answers of a finished form are ignored");
        List<Map<String, String>> answers = new ArrayList<>();
        handle.openForm("api", answers::add);
        check(!host.forms.getLast().inputs().getFirst().multiline() && host.forms.getLast().inputs().getLast().lines() == 4,
            "long limits get a multi-line box sized by the limit");
        host.submit(Map.of("member", "Bob", "note", "第一行\n第二行"));
        check(answers.equals(List.of(Map.of("member", "Bob", "note", "第一行 第二行"))),
            "API forms hand every field to the callback; line breaks become spaces");
        handle.openForm("api", a -> handle.close());
        int beforeClose = host.corners.size();
        host.submit(Map.of("member", "Eve", "note", ""));
        check(!handle.active() && host.corners.size() == beforeClose && host.closedEvents.getLast().endsWith(":CLOSED"),
            "a callback that closes the menu keeps it closed");
        var again = engine.open(owner.plugin, client.player, "askme", Map.of(), a -> {}, c -> {});
        List<Map<String, String>> late = new ArrayList<>();
        again.openForm("api", late::add);
        engine.close(client.player);
        host.submit(Map.of("member", "Late", "note", ""));
        check(late.isEmpty() && !again.active(), "closing the menu drops a pending form");
        rejects(() -> engine.open(owner.plugin, client.player, "askme", Map.of(), a -> {}, c -> {}).openForm("nope", a -> {}),
            "unknown forms are rejected");
        check(host.errors.isEmpty(), "form sessions report no failures");
    }

    /** close-with-escape on corner-× pages: Esc closes the Dialog, the menu follows at the next newly pressed movement key. */
    private static void escapes() throws Exception {
        Path dir = Files.createTempDirectory(root, "escapes-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("esc.yml"), """
            format: 4
            id: esc
            close-with-escape: true
            area: [452, 180]
            pages:
              esc:
                elements:
                  t: {button: x, size: [40, 20], at: [100, 60], click: 'say: hi'}
              plain:
                close-with-escape: false
                elements:
                  t: {text: x, at: [100, 60]}
              native:
                corner-close: false
                elements:
                  t: {text: x, at: [100, 60]}
              low:
                elements:
                  t: {button: x, size: [40, 20], at: [100, 60], click: 'say: hi'}
                  b: {button: y, size: [40, 16], at: [100, 170], click: 'say: low'}
                  s: {button: z, size: [40, 16], at: [200, 170], permission: staff, click: 'say: s'}
              hover:
                elements:
                  t: {button: x, size: [40, 20], at: [100, 60], click: 'say: hi'}
                  h: {text: y, at: [100, 170], hint: only a hint}
            """);
        Files.writeString(layouts.resolve("unset.yml"), """
            format: 4
            id: unset
            pages:
              unset:
                elements:
                  t: {button: x, size: [40, 20], at: [100, 60], click: 'say: hi'}
            """);
        var pages = Layouts.load(layouts);
        check(pages.get("esc").closeWithEscape(false) && !pages.get("plain").closeWithEscape(true),
            "close-with-escape is read per page with the file default; display-width and scale-text-with-canvas are accepted");
        check(pages.get("unset").closeWithEscape(true) && !pages.get("unset").closeWithEscape(false),
            "a page and file without close-with-escape follow the server setting");
        check(LumaMenuPlugin.readSettings(new org.bukkit.configuration.file.YamlConfiguration()).closeWithEscape(),
            "the server setting close-with-escape defaults to true");
        var defaults = LumaMenuPlugin.readSettings(new org.bukkit.configuration.file.YamlConfiguration());
        check(defaults.hideExperienceBar() && !defaults.replaceCrosshair(),
            "the experience bar is hidden by default; the crosshair is only replaced on request");
        check(defaults.escapeFooter() && defaults.hideFocusOutline(), "escape-footer and hide-focus-outline default on");
        check(!defaults.backgroundBlur(), "background blur is opt-in");
        var blur = new org.bukkit.configuration.file.YamlConfiguration();
        blur.set("background-blur", true);
        check(LumaMenuPlugin.readSettings(blur).backgroundBlur(), "background blur can be enabled");
        blur.set("background-blur", "yes");
        rejects(() -> LumaMenuPlugin.readSettings(blur), "background-blur needs true/false");
        var footerOff = new org.bukkit.configuration.file.YamlConfiguration();
        footerOff.set("escape-footer", false);
        footerOff.set("hide-focus-outline", false);
        check(!LumaMenuPlugin.readSettings(footerOff).escapeFooter() && !LumaMenuPlugin.readSettings(footerOff).hideFocusOutline(),
            "escape-footer and hide-focus-outline can be turned off");
        footerOff.set("escape-footer", "yes");
        rejects(() -> LumaMenuPlugin.readSettings(footerOff), "escape-footer needs true/false");
        var hudOff = new org.bukkit.configuration.file.YamlConfiguration();
        hudOff.set("hide-experience-bar", "yes");
        rejects(() -> LumaMenuPlugin.readSettings(hudOff), "hide-experience-bar needs true/false");
        check(defaults.benchExclude().isEmpty(), "bench-exclude defaults to no layout files");
        var bench = new org.bukkit.configuration.file.YamlConfiguration();
        bench.set("bench-exclude", List.of("colonies", "shop.yml"));
        check(LumaMenuPlugin.readSettings(bench).benchExclude().equals(Set.of("colonies", "shop")),
            "bench-exclude lists layout files, with or without .yml");
        bench.set("bench-exclude", "colonies");
        rejects(() -> LumaMenuPlugin.readSettings(bench), "bench-exclude needs a list");
        bench.set("bench-exclude", List.of("../x"));
        rejects(() -> LumaMenuPlugin.readSettings(bench), "bench-exclude rejects invalid file names");
        rejects(() -> parse("format: 4\nid: test\nclose-with-escape: yes please\npages:\n  test:\n    elements: {}"), "close-with-escape needs true/false");
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(pages, align.all(), 2));
        var renderer = displays((player, packet) -> serialize(packet));
        var engine = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        var handle = engine.open(owner.plugin, client.player, "esc", Map.of(), a -> {}, c -> {});
        check(host.escapes.getLast(), "the Dialog of an Esc page may be closed with Esc");
        engine.input(client.player, keys("F"));
        engine.input(client.player, keys(""));
        for (int i = 0; i < MenuEngine.ESCAPE_GRACE_TICKS; i++) engine.tick();
        check(handle.active(), "keys pressed or released right after showing only move the baseline");
        client.eye.setYaw(client.eye.getYaw() + 40);
        engine.tick();
        check(handle.active(), "turning alone never closes (the camera rig stops rotation reports anyway)");
        engine.input(client.player, keys("P"));
        engine.input(client.player, keys(""));
        check(handle.active(), "sprint alone and released keys keep the menu");
        engine.input(client.player, keys("J"));
        check(!handle.active() && host.closedEvents.getLast().equals("esc:CLOSED"),
            "a newly pressed movement key after the grace means Esc closed the Dialog: the menu closes too");
        client.input = keys("S");
        var held = engine.open(owner.plugin, client.player, "esc", Map.of(), a -> {}, c -> {});
        for (int i = 0; i < MenuEngine.ESCAPE_GRACE_TICKS; i++) engine.tick();
        engine.input(client.player, keys("S"));
        check(held.active(), "a key already held (toggled sneak) when the menu opened is not a new press");
        engine.input(client.player, keys("SF"));
        check(!held.active(), "another key pressed on top of it closes");
        client.input = null;
        var plain = engine.open(owner.plugin, client.player, "plain", Map.of(), a -> {}, c -> {});
        check(!host.escapes.getLast(), "pages with close-with-escape: false keep Esc off");
        for (int i = 0; i < 10; i++) engine.tick();
        engine.input(client.player, keys("FJ"));
        check(plain.active(), "without close-with-escape keys never close the menu");
        engine.close(client.player);
        engine.open(owner.plugin, client.player, "unset", Map.of(), x -> {}, c -> {});
        check(host.escapes.getLast(), "by default (server setting true) an unset page allows Esc");
        engine.close(client.player);
        host.corner = true;
        var nativePage = engine.open(owner.plugin, client.player, "native", Map.of(), a -> {}, c -> {});
        for (int i = 0; i < 10; i++) engine.tick();
        engine.input(client.player, keys(""));
        engine.input(client.player, keys("F"));
        check(nativePage.active(), "native close pages report Esc themselves, keys do not close them");
        check(engine.openPage(client.player, "esc") && engine.session(client.player) != null
                && "esc".equals(engine.page(client.player)) && host.closedSessions.getLast().equals(nativePage.id()),
            "scripts open pages by ID and read the session token; closed events carry the ended session");
        int messages = host.messages.size();
        check(!engine.openPage(client.player, "nope") && host.messages.size() == messages + 1
                && "esc".equals(engine.page(client.player)), "an unknown page fails with a message and keeps the menu");
        engine.close(client.player);
        check(host.closes.getLast() == MenuEngine.Close.CORNER, "escape-footer off: Esc pages keep the footerless list");
        host.corner = true;
        host.escapeFooter = true;
        var footed = engine.open(owner.plugin, client.player, "esc", Map.of(), a -> {}, c -> {});
        check(host.closes.getLast() == MenuEngine.Close.HIDDEN && host.escapes.getLast()
                && net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(host.body(client.id)).split("\n", -1).length == align.frame(client.id).rows() - 2,
            "escape-footer: an Esc page with nothing clickable in its last two rows gets the hidden footer, two rows shorter");
        for (int i = 0; i < 10; i++) engine.tick();
        engine.input(client.player, keys(""));
        engine.input(client.player, keys("F"));
        check(footed.active(), "under the hidden footer keys no longer close: Esc reports itself");
        engine.click(client.player, identifier(host.exits.get(client.id)));
        check(!footed.active() && host.closedEvents.getLast().equals("esc:CLOSED"), "Esc (the footer action) closes at once");
        var low = engine.open(owner.plugin, client.player, "low", Map.of(), a -> {}, c -> {});
        check(host.closes.getLast() == MenuEngine.Close.CORNER && host.escapes.getLast(),
            "a page with a clickable control in its last two rows keeps the footerless list");
        for (int i = 0; i < MenuEngine.ESCAPE_GRACE_TICKS; i++) engine.tick();
        engine.input(client.player, keys("F"));
        check(!low.active(), "and keeps the movement-key Esc check");
        engine.open(owner.plugin, client.player, "hover", Map.of(), a -> {}, c -> {});
        check(host.closes.getLast() == MenuEngine.Close.HIDDEN
                && !GsonComponentSerializer.gson().serialize(host.body(client.id)).contains("only a hint"),
            "a hover-only area in the last two rows does not keep the footer away; it just loses its tooltip");
        engine.open(owner.plugin, client.player, "plain", Map.of(), a -> {}, c -> {});
        check(host.closes.getLast() == MenuEngine.Close.CORNER && !host.escapes.getLast(),
            "close-with-escape: false pages never get the footer (Esc would close them)");
        engine.close(client.player);
        engine.open(owner.plugin, client.player, "native", Map.of(), a -> {}, c -> {});
        check(host.closes.getLast() == MenuEngine.Close.NATIVE, "corner-close: false keeps the visible close button");
        engine.close(client.player);
        host.escapeFooter = false;
        var owned = engine.open(owner.plugin, client.player, "esc", Map.of(), a -> {}, c -> {});
        for (int i = 0; i < MenuEngine.ESCAPE_GRACE_TICKS; i++) engine.tick();
        int shows = host.corners.size();
        owned.suspend();
        check(engine.stamp(client.id) == null && owned.active(), "suspend keeps the session but drops the stamp and clicks");
        engine.input(client.player, keys(""));
        engine.input(client.player, keys("F"));
        engine.tick();
        owned.update(Map.of("x", "1"));
        check(owned.active() && host.corners.size() == shows, "while suspended keys do not close and updates wait");
        owned.resume();
        check(host.corners.size() == shows + 1 && engine.stamp(client.id) != null, "resume shows the menu's Dialog again");
        engine.close(client.player);
        client.input = keys("F");
        var walking = engine.open(owner.plugin, client.player, "plain", Map.of(), a -> {}, c -> {});
        check(walking.active() && !renderer.riding(client.id),
            "opened while a movement key is held: only the Dialog is out, the camera rig is not built yet");
        host.runLater();
        check(!renderer.riding(client.id), "the rig keeps waiting while the key is still held");
        engine.input(client.player, keys(""));
        host.runLater();
        check(!renderer.riding(client.id), "after the key is released the rig still waits for the camera eye-height easing to settle");
        for (int i = 0; i < MenuEngine.STAND_SETTLE; i++) host.runLater();
        check(renderer.riding(client.id), "once the key is released and the easing has settled the rig is built");
        engine.close(client.player);
        client.input = null;
        engine.open(owner.plugin, client.player, "plain", Map.of(), a -> {}, c -> {});
        check(renderer.riding(client.id), "no movement key held: the rig is built at once");
        engine.close(client.player);
        check(host.errors.isEmpty(), "Esc sessions report no failures");
    }

    /** Grids over a Skript collection: loading, entry actions, edit-mode saving and fixed item grids. */
    private static void grids() throws Exception {
        Path dir = Files.createTempDirectory(root, "grids-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("grid.yml"), """
            format: 4
            id: grid
            session: {editing: 'false', notice: ''}
            data:
              bal: {type: literal, source: '99'}
            collections:
              shortcuts:
                load: testLoad
                list: 'sc::{uuid}::list::*'
                status: 'sc::{uuid}::st'
                ready: 'sc::{uuid}::ready'
                write: testWrite
                token: 'sc::{uuid}::tk'
                result: 'sc::{uuid}::res'
                capacity: 2
                timeout: 5
                edit-session: editing
                saved: ['notice: 已保存']
              outside: {external: true}
            messages: {full: 满了, unknown: 未知}
            samples: [bal: '1']
            entries:
              a: {label: 甲, model: 'minecraft:diamond', click: 'notice: 余额 {bal}'}
              b: {label: 乙, image: 'minecraft:item/apple', hint: [乙一, 乙二]}
              c: {label: '丙{bal}'}
            pages:
              main:
                grids:
                  shortcuts: {collection: shortcuts, slots: 3, columns: 3, at: [126, 90], step: [100, 30], size: [90, 24], background: 'minecraft:item/paper', icon-at: [-30, 0], icon-size: 14, text-x: -18, empty-label: + 添加, empty-click: ['set: editing true']}
                  pick: {collection: shortcuts, items: [b, c], slots: 2, columns: 2, at: [176, 130], step: [100, 30], size: [90, 24], background: 'minecraft:item/paper', icon-at: [-30, 0], icon-size: 14, text-x: -18}
                elements:
                  t: {text: '[{notice}]', at: [226, 30]}
                  ext: {button: x, size: [40, 20], at: [376, 150], click: 'entry: outside q1'}
              side:
                elements:
                  pick: {button: 甲, size: [40, 20], at: [226, 90], click: 'entry: shortcuts a'}
              bare:
                elements:
                  t: {text: x, at: [226, 90]}
            """);
        var page = Layouts.load(layouts).get("main");
        var side = Layouts.load(layouts);
        check(side.get("side").entries().size() == 3 && side.get("side").variables().containsKey("bal")
                && side.get("bare").entries().isEmpty(),
            "a page without grids still reaches entries (and their variables) when a control runs entry: directly");
        Path bad = Files.createDirectories(dir.resolve("bad"));
        Files.writeString(bad.resolve("grid.yml"), Files.readString(layouts.resolve("grid.yml")).replace("'entry: shortcuts a'", "'entry: shortcuts nope'"));
        rejects(() -> Layouts.load(bad), "entry: actions must name an existing entry of a Skript collection");
        check(page.grids().size() == 2 && page.entries().size() == 3 && page.collections().get("outside").external()
            && page.variables().containsKey("bal") && page.lookDown(),
            "grids, entries, collections and messages compile; entry actions reach their variables; item icons look down");
        check(page.visuals().stream().filter(v -> v.id().startsWith("shortcuts/0/")).count() == 5
            && page.controls().stream().anyMatch(c -> c.id().equals("shortcuts/0") && c.actions().equals(List.of("slot: shortcuts 0"))),
            "each slot has background, two item-display icon kinds, two labels and one click area");
        var poses = parse("""
            format: 4
            id: test
            pages:
              test:
                elements:
                  plain: {item: chest, at: [226, 90], size: [16, auto]}
                  turned: {item: chest, size: [16, auto], at: [266, 90], turn: [0, 45, 0]}
                  flat: {image: 'minecraft:item/apple', size: [16, auto], at: [186, 90]}
            """).get("test").visuals();
        java.util.function.Function<String, Layouts.Visual> pose = id -> poses.stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow();
        check(pose.apply("plain").inventoryPose() && !pose.apply("turned").inventoryPose() && !pose.apply("flat").inventoryPose()
                && page.visuals().stream().filter(v -> v.id().endsWith("/item")).allMatch(Layouts.Visual::inventoryPose),
            "items without rotation and grid item icons use the inventory pose; rotated items and flat images do not");
        rejects(() -> parse("format: 4\nid: t\ncollections: {s: {external: true}}\npages:\n  t:\n    elements: {}\n    grids: {g: {at: [226, 90], collection: nope, size: [1, 1], step: [1, 1], icon-size: 1, background: 'minecraft:item/paper'}}"),
            "grids must name a declared collection");
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        String uuid = client.id.toString();
        host.skript.put("sc::" + uuid + "::st", "loading");
        host.onCall = arguments -> {
            if (arguments.length == 3) {
                host.skript.put("sc::" + uuid + "::tk", arguments[2]);
                host.skript.put("sc::" + uuid + "::res", true);
                host.lists.put("sc::" + uuid + "::list::*", List.of(((String) arguments[1]).split(",")));
            }
        };
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), align.all(), 2));
        List<PacketWrapper<?>> sent = new ArrayList<>(), everything = new ArrayList<>();
        var renderer = displays((player, packet) -> { serialize(packet); sent.add(packet); everything.add(packet); });
        renderer.images(ImageCatalog.scan(dir.resolve("images")));
        var engine = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        java.util.function.Function<String, Boolean> shown = marker -> sent.stream()
            .filter(WrapperPlayServerEntityMetadata.class::isInstance).map(WrapperPlayServerEntityMetadata.class::cast)
            .flatMap(m -> m.getEntityMetadata().stream()).filter(d -> d.getIndex() == 23)
            .anyMatch(d -> d.getValue() instanceof Component c ? GsonComponentSerializer.gson().serialize(c).contains(marker)
                : d.getValue() instanceof com.github.retrooper.packetevents.protocol.item.ItemStack stack
                    && stack.getComponent(ComponentTypes.ITEM_MODEL).map(m -> m.getModelLocation().toString().equals(marker)).orElse(false));
        java.util.function.BiConsumer<Integer, Integer> click = (x, y) ->
            engine.click(client.player, clickAt(host.body(client.id), x, y));
        List<String> callbacks = new ArrayList<>();
        var handle = engine.open(owner.plugin, client.player, "main", Map.of(), a -> callbacks.add(a.value()), c -> {});
        check(host.calls.equals(List.of("testLoad[]")) && shown.apply("+ 添加"), "opening calls the load function; slots start empty");
        check(shown.apply("lumamenu:image/vanilla/item/apple") && shown.apply("乙") && shown.apply("丙99") && !shown.apply("{bal}"),
            "fixed item grids show image icons and plain labels at once; variables in entry labels expand");
        check(engine.imageModels(ImageCatalog.scan(dir.resolve("images"))).contains("lumamenu:image/vanilla/item/apple"),
            "vanilla images used only by grid entries are exported to the pack");
        click.accept(126, 90);
        check(shown.apply("[]") && !shown.apply("[余额"), "clicks wait while the collection loads");
        host.runLater();
        host.skript.put("sc::" + uuid + "::st", "done");
        host.skript.put("sc::" + uuid + "::ready", true);
        host.lists.put("sc::" + uuid + "::list::*", List.of("a", "zzz", "a"));
        sent.clear();
        host.runLater();
        check(shown.apply("甲") && shown.apply("zzz") && shown.apply("minecraft:diamond"),
            "loaded entries show label and item icon; unknown IDs show the ID");
        check(live(everything).values().stream().map(entity -> List.copyOf(entity.data().values()))
                .filter(data -> data.stream().anyMatch(d -> d.getIndex() == 23
                    && d.getValue() instanceof com.github.retrooper.packetevents.protocol.item.ItemStack stack
                    && stack.getComponent(ComponentTypes.ITEM_MODEL).map(m -> m.getModelLocation().toString().equals("minecraft:diamond")).orElse(false)))
                .allMatch(data -> data.stream().anyMatch(d -> d.getIndex() == 24 && d.getValue().equals(DisplayRenderer.GUI_CONTEXT))
                    && data.stream().anyMatch(d -> d.getIndex() == 14 && d.getValue() instanceof com.github.retrooper.packetevents.util.Quaternion4f q
                        && Math.abs(Math.abs(q.getY()) - 1) < 1e-6 && Math.abs(q.getX()) + Math.abs(q.getZ()) + Math.abs(q.getW()) < 1e-6)),
            "grid item icons use the GUI display context with a right half-turn about Y undoing ItemDisplay's own turn");
        check(GsonComponentSerializer.gson().serialize(host.body(client.id)).contains("乙一\\n乙二"),
            "entry tooltips come from the catalog");
        click.accept(126, 90);
        check(shown.apply("[余额 99]"), "outside edit mode an entry runs its own actions with variables");
        click.accept(326, 90);
        click.accept(126, 90);
        check(host.calls.getLast().equals("testWrite[zzz, " + host.skript.get("sc::" + uuid + "::tk") + "]")
                || host.calls.getLast().startsWith("testWrite[zzz,"),
            "edit mode removes a clicked entry and saves through Skript with a token");
        check(shown.apply("[已保存]") && !host.skript.containsKey("sc::" + uuid + "::tk"),
            "a confirmed save reloads the list, clears token/result and runs saved actions");
        click.accept(176, 130);
        check(host.calls.getLast().startsWith("testWrite[zzz,b,"), "fixed grids add entries to the edited collection");
        click.accept(276, 130);
        check(shown.apply("[满了]"), "capacity is enforced with the file's message");
        click.accept(376, 150);
        check(callbacks.equals(List.of("q1")), "external collection entries call back with the ID");
        check(host.errors.isEmpty() && handle.active(), "grid sessions report no failures");
    }

    private static void effectSessions() throws Exception {
        Path dir = Files.createTempDirectory(root, "effects-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("stage.yml"), """
            format: 4
            id: stage
            pages:
              scene:
                elements:
                  card: {rect: '#336699', size: [100, 40], at: [226, 90], layer: -1}
                  go: {button: g, size: [60, 20], at: [100, 50], click: 'page: after'}
              after:
                elements:
                  t: {text: after, at: [100, 20]}
            """);
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        cache.save(MenuCache.compile(Layouts.load(layouts), align.all(), 2));
        var renderer = displays((player, packet) -> serialize(packet));
        renderer.animator().scheduler(task -> () -> {});
        var engine = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        engine.timelines(Timelines.validate(new Timelines.Registry(Map.of(
            "spin", Timelines.parse("spin", yamlOf("""
                format: 1
                page: scene
                ticks: 10
                repeat: true
                channels:
                  - {element: card, set: alpha, keys: {0: 0, 10: 255}}
                signals:
                  0: ['sound: minecraft:block.note-block.bell-0.5-1.5']
                  5: ['console: say {player}']
                """)),
            "once", Timelines.parse("once", yamlOf("""
                format: 1
                page: scene
                ticks: 10
                channels:
                  - {element: card, set: alpha, keys: {0: 0, 10: 255}}
                signals:
                  5: ['console: say once']
                """)))), engine.compiledPages()));
        String bell = "minecraft:block.note-block.bell@0.5@1.5";
        engine.timeline(client.player, "spin");
        check(host.sounds.isEmpty() && host.consoles.isEmpty(), "signals wait for their ticks");
        host.runLater();
        check(host.sounds.equals(List.of(bell, bell)) && host.consoles.size() == 1,
            "the first turn's signals fire and the next turn starts with its tick-0 signal; the sound keeps its name, volume and pitch");
        host.runLater();
        check(host.sounds.size() == 3 && host.consoles.size() == 2 && "scene".equals(engine.page(client.player)),
            "a repeating timeline sends its signals every turn and stays open");
        check(engine.stopTimeline(client.player) && engine.page(client.player) == null, "stop ends a repeating timeline");
        host.runLater();
        check(host.sounds.size() == 3 && host.consoles.size() == 2, "a stopped timeline sends nothing more");

        engine.timeline(client.player, "once");
        host.runLater();
        check(host.consoles.getLast().equals("say once") && engine.page(client.player) == null, "a plain timeline closes after its ticks");
        engine.timeline(client.player, "once");
        engine.click(client.player, clickAt(host.body(client.id), 100, 50));
        check("after".equals(engine.page(client.player)), "a control on the scene opens another page");
        int said = host.consoles.size();
        host.runLater();
        check("after".equals(engine.page(client.player)) && host.consoles.size() == said,
            "leaving the page ends the timeline: no more signals and the page it opened stays");
        check(!engine.stopTimeline(client.player), "no timeline plays after leaving its page");
        check(host.errors.isEmpty(), "timeline sessions report no failures: " + host.errors);
    }

    private static void interactions() throws Exception {
        Path dir = Files.createTempDirectory(root, "interactions-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("flow.yml"), """
            format: 4
            id: flow
            on-open: 'say: open {page}'
            on-close: 'say: close {page}'
            pages:
              a:
                elements:
                  g: {button: g, size: [60, 20], at: [100, 50], click: 'say: one', double-click: 'say: two'}
                  h: {button: h, size: [60, 20], at: [300, 50], click: 'say: h1', double-click: 'say: h2'}
                  cmd: {button: c, size: [60, 20], at: [100, 120], click: 'run: spawn'}
                  inplace: {button: i, size: [60, 20], at: [200, 120], click: 'run-here: balance'}
                  con: {button: s, size: [60, 20], at: [300, 120], click: 'console: say {player}'}
                  go: {button: b, size: [60, 20], at: [100, 155], click: 'page: b'}
              b:
                corner-close: false
                elements:
                  back: {button: back, size: [60, 20], at: [100, 50], click: back}
            """);
        Files.writeString(layouts.resolve("other.yml"), "format: 4\nid: other\ntitle: old\npages:\n  other:\n    elements: {}\n");
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        var state = MenuCache.compile(Layouts.load(layouts), align.all(), 2);
        cache.save(state);
        var renderer = displays((player, packet) -> serialize(packet));
        var engine = new MenuEngine(owner.plugin, host, renderer, align, cache, cache.read(),
            new RenderPreferences(dir.resolve("render-modes.properties")));
        List<LumaMenuApi.Closed> closed = new ArrayList<>();
        java.util.function.Supplier<LumaMenuApi.Handle> open = () ->
            engine.open(owner.plugin, client.player, "a", Map.of(), a -> {}, closed::add);
        java.util.function.BiConsumer<Integer, Integer> click = (x, y) ->
            engine.click(client.player, clickAt(host.body(client.id), x, y));
        var handle = open.get();
        check(host.messages.equals(List.of("open a")) && host.corners.getLast(), "page open event runs once; global corner close");
        check("a".equals(engine.page(client.player)), "API reports the current page");
        click.accept(100, 50);
        check(!host.messages.contains("one") && host.scheduled.size() == 1, "first click of a gesture waits for a double");
        click.accept(100, 50);
        host.runLater();
        check(host.messages.contains("two") && !host.messages.contains("one"), "second click inside the window runs double only");
        click.accept(100, 50);
        host.runLater();
        check(host.messages.stream().filter("one"::equals).count() == 1, "an expired window runs the single actions");
        click.accept(100, 50);
        click.accept(300, 50);
        check(host.messages.stream().filter("one"::equals).count() == 2 && !host.messages.contains("h1"),
            "clicking another control settles the earlier one as single");
        host.runLater();
        check(host.messages.contains("h1") && !host.messages.contains("h2"), "the new control keeps its own window");
        click.accept(200, 120);
        check(host.commands.equals(List.of("balance")) && handle.active(), "command-in-place keeps the menu open");
        String plainBody = GsonComponentSerializer.gson().serialize(host.body(client.id));
        engine.debug(client.player, true);
        check(host.titles.get(client.id).matches("TextDisplay: [0-9]+   ItemDisplay: [0-9]+"), "debug shows both page display counts");
        String debugBody = GsonComponentSerializer.gson().serialize(host.body(client.id));
        check(!plainBody.contains("lumamenu:hit_debug") && debugBody.contains("lumamenu:hit_debug")
            && debugBody.contains("[调试] g · X ") && handle.active() && "a".equals(handle.page()),
            "debug toggle re-presents the open page with the overlay and control tooltips");
        int commandsBefore = host.commands.size();
        click.accept(200, 120);
        check(host.commands.size() == commandsBefore + 1 && handle.active(), "clicks still work with the debug overlay");
        engine.debug(client.player, false);
        check(host.titles.get(client.id).isBlank(), "debug off removes both counts");
        check(!GsonComponentSerializer.gson().serialize(host.body(client.id)).contains("lumamenu:hit_debug"),
            "debug off restores the plain hit surface");
        click.accept(100, 155);
        check("b".equals(handle.page()) && host.messages.getLast().equals("open b") && !host.corners.getLast(),
            "navigation fires the target open event and honours page corner-close");
        int shows = host.corners.size();
        check(engine.refresh(client.player) && host.corners.size() == shows && "b".equals(handle.page())
            && host.messages.stream().filter("open b"::equals).count() == 1,
            "refresh with nothing changed keeps the shown Dialog and fires no open events");
        click.accept(100, 50);
        check("a".equals(handle.page()), "back returns to the previous page");
        int hidesBefore = host.hides, scheduledBefore = host.scheduled.size();
        boolean[] upDuringConsole = new boolean[1];
        host.onConsole = command -> upDuringConsole[0] = handle.active() && host.hides == hidesBefore;
        click.accept(300, 120);
        host.onConsole = command -> {};
        check(upDuringConsole[0] && host.consoles.equals(List.of("say Offline")), "console runs while the menu is still up");
        check(!handle.active() && host.messages.getLast().equals("close a") && host.hides == hidesBefore + 1
            && host.closedEvents.getLast().equals("a:CLOSED") && closed.getLast().reason() == LumaMenuApi.Reason.CLOSED
            && host.scheduled.size() == scheduledBefore,
            "console closes the menu right after it runs, nothing scheduled; close event and Bukkit event fire");
        check(engine.page(client.player) == null && !engine.refresh(client.player), "closed menus report no page");
        var second = open.get();
        boolean[] upDuringCommand = new boolean[1];
        host.onCommand = command -> upDuringCommand[0] = second.active();
        click.accept(100, 120);
        host.onCommand = command -> {};
        check(upDuringCommand[0] && host.commands.getLast().equals("spawn"), "command runs before the menu closes");
        check(!second.active() && closed.getLast().reason() == LumaMenuApi.Reason.CLOSED,
            "a command that opens no LumaMenu closes it at once");
        // A command opening another LumaMenu takes the session over: no close, no camera/HUD restart.
        int begins = host.begins, ends = host.ends, hides = host.hides;
        List<LumaMenuApi.Closed> later = new ArrayList<>();
        LumaMenuApi.Handle[] opened = new LumaMenuApi.Handle[1];
        host.onCommand = command -> opened[0] = engine.open(owner.plugin, client.player, "b", Map.of(), a -> {}, later::add);
        var fourth = open.get();
        fourth.open("b");
        fourth.back();
        click.accept(100, 120);
        host.onCommand = command -> {};
        check(!fourth.active() && opened[0].active() && "b".equals(opened[0].page()) && renderer.active(client.id)
            && host.begins == begins + 1 && host.ends == ends && host.hides == hides
            && closed.getLast().reason() == LumaMenuApi.Reason.REPLACED && host.closedEvents.getLast().equals("a:REPLACED"),
            "a command that opens a LumaMenu hands the open menu over without closing it");
        host.runLater();
        check(opened[0].active() && host.ends == ends, "the menu taken over by the command stays open");
        check(opened[0].back() && "a".equals(opened[0].page()) && opened[0].active(),
            "same owner and file: back returns to the page the command was clicked on");
        Owner stranger = new Owner();
        var foreign = engine.open(stranger.plugin, client.player, "a", Map.of(), a -> {}, c -> {});
        check(!opened[0].active() && later.getLast().reason() == LumaMenuApi.Reason.REPLACED
            && host.begins == begins + 1 && host.ends == ends && !foreign.back() && !foreign.active() && host.ends == ends + 1,
            "another owner takes over without the old history; its back closes the menu");
        var third = open.get();
        click.accept(100, 50);
        third.close();
        int before = host.messages.size();
        host.runLater();
        check(host.messages.size() == before, "closing cancels a pending single click");
        Files.writeString(layouts.resolve("other.yml"), "format: 4\nid: other\ntitle: new\npages:\n  other:\n    elements: {}\n");
        Files.writeString(layouts.resolve("flow.yml"), Files.readString(layouts.resolve("flow.yml"))
            .replace("  b:\n", "  extra:\n    elements: {}\n  b:\n"));
        engine.reloadFile(layouts, "other");
        check(engine.pages().contains("other") && !engine.pages().contains("extra")
            && cache.read().pages().get("other").title().equals("new"), "single-file reload rereads only that file");
        engine.reloadFile(layouts, "flow");
        check(engine.pages().contains("extra"), "reloading the family file picks up its pages");
        rejects(() -> engine.reloadFile(layouts, "missing"), "unknown layout file is rejected");
        check(engine.files().get("flow").containsAll(List.of("a", "b", "extra")), "list groups pages by file");
        check(host.errors.isEmpty(), "interaction flow has no failures");
    }

    private static void rotatedSessions() throws Exception {
        Path dir = Files.createTempDirectory(root, "rotated-session-"), layouts = dir.resolve("layouts");
        Files.createDirectories(layouts);
        Files.writeString(layouts.resolve("test.yml"), """
            format: 4
            id: test
            pages:
              test:
                elements:
                  model:
                    block: minecraft:stone
                    size: [80, 20]
                    bounds: [1, 1, 0.01]
                    turn: [0, 0, 45]
                    at: [226, 90]
                    click: 'callback: rotated'
            """);
        Client client = new Client();
        Owner owner = new Owner();
        Host host = new Host();
        var align = new Calibration.Store(dir.resolve("calibration.properties"));
        align.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        var state = MenuCache.compile(Layouts.load(layouts), align.all(), 8);
        cache.save(state);
        var restored = cache.read();
        byte[] before = Files.readAllBytes(dir.resolve("compiled.json.gz"));
        List<PacketWrapper<?>> packets = new ArrayList<>();
        var renderer = displays((player, packet) -> { serialize(packet); packets.add(packet); });
        var engine = new MenuEngine(owner.plugin, host, renderer, align, cache, restored,
            new RenderPreferences(dir.resolve("render-modes.properties")));
        List<LumaMenuApi.Action> callbacks = new ArrayList<>();
        // Missing source must not prevent using the persisted rotated footprint.
        Files.move(layouts.resolve("test.yml"), dir.resolve("source.yml"));
        var handle = engine.open(owner.plugin, client.player, "test", Map.of(), callbacks::add, closed -> {});
        var rectangle = state.pages().get("test").controls().getFirst().box();
        var hit = restored.hit(MAPPING, "test");
        Calibration.Point outside = hit.regions().stream().map(r -> r.box().center())
            .filter(p -> !rectangle.contains((int) p.x(), (int) p.y())).findFirst().orElseThrow();
        engine.click(client.player, clickAt(host.body(client.id), (int) outside.x(), (int) outside.y()));
        check(callbacks.size() == 1 && callbacks.getFirst().value().equals("rotated"),
            "restored rotated click outside original rectangle dispatches real action");
        Component body = host.body(client.id);
        int writes = packets.size();
        client.eye.setY(client.eye.getY() - 3);
        for (int i = 0; i < 3; i++) engine.tick();
        client.eye.setY(client.eye.getY() + 3);
        check(host.body(client.id) == body && packets.size() == writes,
            "tick sends nothing, even while the eye moves: riding displays follow on the client");
        Files.move(dir.resolve("source.yml"), layouts.resolve("test.yml"));
        rejects(() -> engine.reload(layouts, 3), "invalid precision rejects otherwise valid reload");
        check(handle.active() && engine.rotationHitStep() == 8 && host.body(client.id) == body
            && Arrays.equals(before, Files.readAllBytes(dir.resolve("compiled.json.gz"))),
            "invalid precision preserves live actions, active precision and disk cache");
        engine.reload(layouts, 16);
        check(!handle.active() && engine.rotationHitStep() == 16 && cache.read().rotationHitStep() == 16,
            "successful precision reload persists before closing old session");
        check(host.errors.isEmpty(), "restored rotated action flow has no failures");
    }

    private static void dialogInspection(Component body) throws Exception {
        var common = new com.github.retrooper.packetevents.protocol.dialog.CommonDialogData(
            Component.text(" "), null, true, false,
            com.github.retrooper.packetevents.protocol.dialog.DialogAction.NONE,
            List.of(new com.github.retrooper.packetevents.protocol.dialog.body.PlainMessageDialogBody(
                new com.github.retrooper.packetevents.protocol.dialog.body.PlainMessage(body, 462))), List.of());
        var exit = new com.github.retrooper.packetevents.protocol.dialog.button.ActionButton(
            new com.github.retrooper.packetevents.protocol.dialog.button.CommonButtonData(Component.empty(), null, 1),
            new com.github.retrooper.packetevents.protocol.dialog.action.StaticAction(
                new com.github.retrooper.packetevents.protocol.chat.clickevent.CustomClickEvent(
                    new com.github.retrooper.packetevents.resources.ResourceLocation("lumamenu", "exit"), null)));
        var dialog = new com.github.retrooper.packetevents.protocol.dialog.DialogListDialog(common,
            com.github.retrooper.packetevents.protocol.mapper.MappedEntitySet.createEmpty(), exit, 1, 1);
        var packet = new WrapperPlayServerShowDialog(dialog);
        Object buffer = PacketEvents.getAPI().getNettyManager().getByteBufAllocationOperator().buffer();
        try {
            packet.setBuffer(buffer);
            var nbt = new com.github.retrooper.packetevents.protocol.nbt.NBTCompound();
            com.github.retrooper.packetevents.protocol.dialog.CommonDialogData.encode(nbt, packet, common);
            nbt.setTag("type", new com.github.retrooper.packetevents.protocol.nbt.NBTString("minecraft:dialog_list"));
            nbt.setTag("dialogs", com.github.retrooper.packetevents.protocol.nbt.NBTList.createCompoundList());
            packet.writeVarInt(0);
            packet.writeNBT(nbt);
            int bytes = ByteBufHelper.readableBytes(buffer);
            var old = new WrapperPlayServerShowDialog((com.github.retrooper.packetevents.protocol.dialog.Dialog) null);
            old.setBuffer(buffer);
            rejects(old::read, "actual coordinate packet reproduces default 2 MiB inspection failure");
            ByteBufHelper.readerIndex(buffer, 0);
            var fixed = new MenuDialogPacket((com.github.retrooper.packetevents.protocol.dialog.Dialog) null);
            fixed.setBuffer(buffer);
            fixed.read();
            check(fixed.isMenu() && ByteBufHelper.readableBytes(buffer) == 0,
                "production inspector recognizes the full coordinate Dialog instead of destroying its entities");
            var foreignCommon = new com.github.retrooper.packetevents.protocol.dialog.CommonDialogData(
                Component.text("Foreign"), null, true, false,
                com.github.retrooper.packetevents.protocol.dialog.DialogAction.NONE,
                List.of(new com.github.retrooper.packetevents.protocol.dialog.body.PlainMessageDialogBody(
                    new com.github.retrooper.packetevents.protocol.dialog.body.PlainMessage(Component.text("Other menu"), 462))),
                List.of());
            var foreign = new MenuDialogPacket(new com.github.retrooper.packetevents.protocol.dialog.DialogListDialog(
                foreignCommon, com.github.retrooper.packetevents.protocol.mapper.MappedEntitySet.createEmpty(), null, 1, 1));
            check(!foreign.isMenu(), "foreign Dialog still triggers replacement cleanup");
            System.out.println("Coordinate inspection regression: default rejected; fixed accepted " + bytes + " wire bytes");
        } finally { ByteBufHelper.release(buffer); }
    }
    private static void renderer() throws Exception {
        var page = demo().get("demo");
        List<DisplayRenderer.Prepared> prepared = DisplayRenderer.prepare(page, MAPPING);
        double previousFront = Double.POSITIVE_INFINITY;
        for (var p : prepared) {
            double half = 0;
            if (Set.of("block", "item").contains(p.visual().kind())) {
                Quaternionf q = new Quaternionf(p.qx(), p.qy(), p.qz(), p.qw());
                for (int x : List.of(-1, 1)) for (int y : List.of(-1, 1)) for (int z : List.of(-1, 1)) {
                    Vector3f corner = q.transform(new Vector3f((float) (x * p.sx() * p.visual().bx() / 2),
                        (float) (y * p.sy() * p.visual().by() / 2), (float) (z * p.sz() * p.visual().bz() / 2)));
                    half = Math.max(half, Math.abs(corner.z));
                }
                if (p.visual().kind().equals("block")) {
                    near(new Vector3f(p.tx(), p.ty(), p.tz()).length(), 0,
                        "block alias uses centered item origin without hidden translation");
                }
            }
            check(p.depth() - half > .05, "entire rotated model clears real near plane, not just entity center");
            check(p.depth() + half < previousFront, "entire next layer is ahead of previous layer");
            previousFront = p.depth() - half;
            near(MAPPING.ox() + p.side() / p.depth() * MAPPING.sx(), p.visual().x(), "cached projection X");
            near(MAPPING.oy() - p.up() / p.depth() * MAPPING.sy(), p.visual().y(), "cached projection Y");
        }
        for (float pitch : new float[]{-90, -45, -12.3f, 0, 10.3f, 45, 90}) {
            var eye = new org.bukkit.Location(null, 4, 70, -10, 37, pitch);
            var rider = DisplayRenderer.Camera.of(eye, false).rider(2);
            // Billboard frame: right, up, toward the eye; the passenger point is straight above the eye.
            double radians = Math.toRadians(DisplayRenderer.sentPitch(pitch));
            near(rider.x, 0, "rider point has no sideways offset");
            near(rider.y, 2 * DisplayRenderer.RIDER_ABOVE_EYE * Math.cos(radians), "rider point projects onto view up");
            near(rider.z, 2 * DisplayRenderer.RIDER_ABOVE_EYE * Math.sin(radians), "rider point projects onto toward-eye axis");
            near(rider.length(), 2 * DisplayRenderer.RIDER_ABOVE_EYE, "rider offset scales with player SCALE");
        }
        JsonArray pitches = new JsonArray();
        for (float pitch = -90; pitch <= 90; pitch += .37f) {
            float sent = DisplayRenderer.sentPitch(pitch);
            check(sent <= pitch + 1e-4 && pitch - sent < 360f / 256 + 1e-4,
                "camera pitch is the 1/256-turn angle at or below " + pitch);
            // What PacketEvents' writeRotation puts on the wire.
            byte wire = (byte) com.github.retrooper.packetevents.util.MathUtil.floor(pitch * 256.0f / 360.0f);
            check(sent == wire * 360 / 256.0f, "the rig assumes the encoded pitch at " + pitch);
            JsonArray pair = new JsonArray();
            pair.add(pitch); pair.add(sent);
            pitches.add(pair);
        }
        Files.createDirectories(Path.of("build/native-evidence"));
        Files.writeString(Path.of("build/native-evidence/camera-pitch.json"), pitches.toString());
        var tilted = new org.bukkit.Location(null, 0, 0, 0, 0, 10.3f);
        check(DisplayRenderer.Camera.of(tilted, false).sp() == Math.sin(Math.toRadians(9.84375))
            && DisplayRenderer.Camera.of(tilted, false).sp() != Math.sin(Math.toRadians(10.3f)),
            "fault control: the raw server pitch 10.3 is not what the client camera uses (9.84375)");
        near(DisplayRenderer.Camera.of(new org.bukkit.Location(null, 0, 0, 0, 0, 0), true).rider(1).z,
            DisplayRenderer.RIDER_ABOVE_EYE, "looked-down pages use the client's 90 degree pitch, not the server pitch");
        World netherWorld = (World) Proxy.newProxyInstance(MenuChecks.class.getClassLoader(), new Class[]{World.class},
            (proxy, method, args) -> method.getName().equals("getEnvironment") ? World.Environment.NETHER : null);
        var netherLook = DisplayRenderer.Look.of(new org.bukkit.Location(netherWorld, 0, 0, 0, 123, -20), true);
        var downLook = DisplayRenderer.Look.of(new org.bukkit.Location(null, 0, 0, 0, 123, -20), true);
        check(netherLook.equals(DisplayRenderer.Look.NETHER) && downLook.equals(new DisplayRenderer.Look(123, 90))
            && DisplayRenderer.Look.of(new org.bukkit.Location(netherWorld, 0, 0, 0, 123, -20), false).pitch()
                == DisplayRenderer.sentPitch(-20),
            "looked-down pages face the Nether light in the Nether and straight down elsewhere, keeping the yaw there");
        var towardEye = SheetChecks.billboard(netherLook.yaw(), netherLook.pitch()).transform(new org.joml.Vector3f(0, 0, 1));
        check(SheetChecks.light(towardEye, true) > .9999 && SheetChecks.light(
                SheetChecks.billboard(37, 0).transform(new org.joml.Vector3f(0, 0, 1)), true) < .95,
            "a sheet facing the Nether rig is fully lit; a level Nether view is not");
        check(Arrays.equals(DisplayRenderer.compose(new int[]{7, -5, 9}, new int[]{-5, -6}), new int[]{7, 9, -5, -6}),
            "passenger merge keeps vanilla riders once and appends menu displays");
        Client first = new Client(), second = new Client();
        List<PacketWrapper<?>> sent = new ArrayList<>();
        DisplayRenderer renderer = displays((p, packet) -> { serialize(packet); sent.add(packet); });
        renderer.show(first.player, prepared, Map.of("status", "native"));
        var spawns = sent.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance)
            .map(WrapperPlayServerSpawnEntity.class::cast).toList();
        check(spawns.stream().map(WrapperPlayServerSpawnEntity::getEntityType).collect(java.util.stream.Collectors.toSet())
            .equals(Set.of(EntityTypes.TEXT_DISPLAY, EntityTypes.ITEM_DISPLAY, EntityTypes.INTERACTION)),
            "all nontext displays are items, never BlockDisplay; only the camera rig uses Interaction");
        Set<Integer> ids = new HashSet<>();
        for (var spawn : spawns)
            check(spawn.getEntityId() < 0 && ids.add(spawn.getEntityId()), "distinct private negative entity IDs");
        long textCount = spawns.stream().filter(spawn -> spawn.getEntityType() == EntityTypes.TEXT_DISPLAY).count();
        long itemCount = spawns.stream().filter(spawn -> spawn.getEntityType() == EntityTypes.ITEM_DISPLAY).count();
        check(renderer.debugCounts(prepared, s -> s.replace("{status}", "native")).equals(
            "TextDisplay: " + textCount + "   ItemDisplay: " + itemCount), "debug counts match page spawn packets");
        var rig = spawns.stream().filter(spawn -> spawn.getEntityType() == EntityTypes.INTERACTION).toList();
        check(rig.size() == 2 && spawns.size() == prepared.size() + 2
            && spawns.subList(0, prepared.size()).stream().noneMatch(rig::contains),
            "two rig entities follow the displays, keeping per-display packet order");
        int foot = rig.getFirst().getEntityId(), camera = rig.getLast().getEntityId();
        for (PacketWrapper<?> packet : sent) if (packet instanceof WrapperPlayServerEntityMetadata metadata) {
            var data = metadata.getEntityMetadata();
            if (metadata.getEntityId() == foot || metadata.getEntityId() == camera) {
                check(value(data, 8).equals(0f), "rig boxes have no width");
                float height = (Float) value(data, 9);
                check(metadata.getEntityId() == foot ? height == -1.8f
                        : Math.abs(height * DisplayRenderer.EYE_RATIO - 1.62f) < 1e-6,
                    "foot link reaches down to the feet; camera link's eye height equals the viewer's");
                continue;
            }
            int index = spawns.stream().map(WrapperPlayServerSpawnEntity::getEntityId).toList().indexOf(metadata.getEntityId());
            var shown = prepared.get(index);
            check(value(data, 16).equals((15 << 4) | (15 << 20)),
                "full sky/block brightness on every compatible display: no shader marker in compatible mode");
            check(value(data, 15).equals((byte) 3), "camera-centered billboard");
        }
        var cameraSpawn = rig.getLast();
        // Spawn rotations travel as byte angles.
        check(Math.abs(Math.floorMod((int) Math.round(cameraSpawn.getYaw() - first.eye.getYaw()), 360)) <= 1.41
                && Math.abs(cameraSpawn.getPitch() - first.eye.getPitch()) <= 1.41,
            "the camera starts with the viewer's own view direction");
        JsonArray backgrounds = backgroundFixtures(prepared, sent, first.eye.getPitch());
        var mount = sent.stream().filter(WrapperPlayServerSetPassengers.class::isInstance)
            .map(WrapperPlayServerSetPassengers.class::cast).filter(packet -> packet.getEntityId() == 4321)
            .findFirst().orElseThrow();
        int[] mounted = mount.getPassengers();
        check(mounted.length == prepared.size() + 1 && mounted[0] == foot
            && Arrays.stream(mounted).allMatch(ids::contains), "every display and the rig foot ride the viewer's own entity");
        check(sent.stream().anyMatch(packet -> packet instanceof WrapperPlayServerSetPassengers link
            && link.getEntityId() == foot && Arrays.equals(link.getPassengers(), new int[]{camera})),
            "the camera link rides the foot link");
        check(sent.getLast() instanceof WrapperPlayServerCamera view && view.getCameraId() == camera,
            "the client camera moves onto the rig only after it is mounted");
        check(spawns.subList(0, prepared.size()).stream().map(spawn -> spawn.getPosition().getY()).distinct().count() == 1,
            "all displays share one rider anchor");
        var mirror = new ViewerPassengers<UUID>();
        int[] menu = renderer.menuRiders(first.id, 4321), vanilla = {77}, none = {};
        int[] combined = DisplayRenderer.compose(vanilla, mounted);
        check(Arrays.equals(mirror.replace(first.id, vanilla, menu), combined), "external update preserves menu riders");
        check(mirror.replace(first.id, combined, menu) == null && Arrays.equals(mirror.mount(first.id, none, none), vanilla),
            "already merged update is not rewritten or remembered as external menu riders");
        check(renderer.menuRiders(first.id, 99).length == 0 && renderer.menuRiders(second.id, 4321).length == 0,
            "other vehicles and viewers stay untouched");
        renderer.show(second.player, prepared, Map.of());
        check(sent.stream().noneMatch(WrapperPlayServerEntityTeleport.class::isInstance), "no position packets at all");
        List<PacketWrapper<?>> scaledSent = new ArrayList<>();
        var tall = new Client();
        tall.eye.setPitch(30);
        var scaled = new DisplayRenderer((p, packet) -> scaledSent.add(packet), player -> DisplayRenderer.Body.standing(2));
        scaled.show(tall.player, prepared, Map.of());
        var scaledSpawn = (WrapperPlayServerSpawnEntity) scaledSent.getFirst();
        near(scaledSpawn.getPosition().getY() - tall.eye.getY(), 2 * DisplayRenderer.RIDER_ABOVE_EYE,
            "scaled players spawn displays at their scaled passenger point");
        var scaledMeta = (WrapperPlayServerEntityMetadata) scaledSent.get(1);
        var t = (com.github.retrooper.packetevents.util.Vector3f) value(scaledMeta.getEntityMetadata(), 11);
        var rider2 = DisplayRenderer.Camera.of(tall.eye, false).rider(2);
        near(new Vector3f((float) (t.getX() + rider2.x), (float) (t.getY() + rider2.y), (float) (t.getZ() + rider2.z))
            .distance(expectedOrigin(prepared.getFirst())), 0, "scaled rider offset is removed from the pose exactly");
        scaled.close(tall.player);
        List<PacketWrapper<?>> poseSent = new ArrayList<>();
        var pose = new java.util.concurrent.atomic.AtomicReference<>(new DisplayRenderer.Body(1.5f, 1.27f));
        var posed = new DisplayRenderer((p, packet) -> poseSent.add(packet), player -> pose.get());
        var crouched = new Client();
        posed.show(crouched.player, prepared, Map.of());
        pose.set(DisplayRenderer.Body.standing(1));
        poseSent.clear();
        posed.show(crouched.player, prepared, Map.of("status", "again"));
        check(rigHeights(poseSent).isEmpty() && poseSent.stream().noneMatch(WrapperPlayServerCamera.class::isInstance),
            "a page change in the same direction keeps the opening rig after the Dialog makes a crouching viewer stand up");
        poseSent.clear();
        posed.show(crouched.player, prepared, Map.of("status", "again"), RenderMode.COMPATIBLE, true);
        check(rigHeights(poseSent).equals(List.of(-1.5f, (float) ((double) 1.27f / DisplayRenderer.EYE_RATIO))),
            "a page needing another rig direction builds its rig with the opening pose");
        posed.close(crouched.player);
        poseSent.clear();
        posed.show(crouched.player, prepared, Map.of());
        check(rigHeights(poseSent).equals(List.of(-1.8f, (float) ((double) 1.62f / DisplayRenderer.EYE_RATIO))),
            "a menu opened again reads the current pose");
        posed.close(crouched.player);
        sent.clear();
        renderer.show(first.player, prepared, Map.of("status", "native"));
        check(sent.isEmpty(), "showing the same page again sends nothing");
        renderer.show(first.player, prepared, Map.of("status", "again"));
        long statusVisuals = prepared.stream().filter(p -> p.visual().content().contains("{status}")).count();
        check(statusVisuals > 0 && sent.size() == statusVisuals
            && sent.stream().allMatch(packet -> packet instanceof WrapperPlayServerEntityMetadata metadata
                && metadata.getEntityMetadata().size() == 1 && metadata.getEntityMetadata().getFirst().getIndex() == 23),
            "a page change that only changes a text sends just that text");
        passengerMirror(prepared);
        pageChanges();
        animations();
        sent.clear();
        renderer.show(first.player, prepared, Map.of("status", "again"), RenderMode.COMPATIBLE, true);
        check(sent.stream().noneMatch(packet -> packet instanceof WrapperPlayServerCamera view && view.getCameraId() == 4321),
            "a page change hands the camera straight to the new rig, never back to the player");
        check(sent.getLast() instanceof WrapperPlayServerDestroyEntities old
            && Arrays.stream(old.getEntityIds()).boxed().collect(java.util.stream.Collectors.toSet()).equals(ids)
            && sent.get(sent.size() - 2) instanceof WrapperPlayServerCamera,
            "the previous displays and rig go only after the new camera is set");
        sent.clear();
        renderer.close(first.player);
        check(sent.size() == 2 && sent.getFirst() instanceof WrapperPlayServerCamera back && back.getCameraId() == 4321
            && sent.getLast() instanceof WrapperPlayServerDestroyEntities gone && gone.getEntityIds().length == prepared.size() + 2,
            "closing returns the camera to the player before removing displays and rig");
        check(!renderer.active(first.id) && renderer.active(second.id), "close affects one UUID only");
        check(!renderer.riding(first.id) && renderer.menuRiders(first.id, 4321).length == 0 && renderer.riding(second.id),
            "closed menus stop rewriting the viewer's passenger packets");
        renderer.close(second.player);
        List<PacketWrapper<?>> failed = new ArrayList<>();
        var broken = displays((p, packet) -> {
            if (packet instanceof WrapperPlayServerEntityMetadata) throw new IllegalStateException("write failed");
            failed.add(packet);
        });
        rejects(() -> broken.show(first.player, prepared, Map.of()), "partial network write failure propagates");
        check(!broken.active(first.id) && failed.getLast() instanceof WrapperPlayServerDestroyEntities,
            "partial spawn cleanup destroys IDs and removes state");
        for (var other : demo().values()) {
            if (other.id().equals("demo")) continue;
            sent.clear();
            var transforms = DisplayRenderer.prepare(other, MAPPING);
            renderer.show(first.player, transforms, Map.of());
            backgrounds.addAll(backgroundFixtures(transforms, sent, first.eye.getPitch()));
            renderer.close(first.player);
        }
        Path path = Path.of("build/native-evidence/backgrounds.json");
        Files.createDirectories(path.getParent());
        Files.writeString(path, new Gson().toJson(backgrounds));
    }
    /** Production wire translation of every display for each camera pitch the native client checks replay. */
    static List<JsonObject> translationsByPitch(List<DisplayRenderer.Prepared> prepared, RenderMode mode, float[] pitches) {
        List<JsonObject> result = new ArrayList<>();
        for (int i = 0; i < prepared.size(); i++) result.add(new JsonObject());
        for (float pitch : pitches) {
            var client = new Client();
            client.eye.setPitch(pitch);
            List<PacketWrapper<?>> sent = new ArrayList<>();
            var renderer = displays((player, packet) -> sent.add(packet));
            renderer.show(client.player, prepared, Map.of(), mode);
            var metadata = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
                .map(WrapperPlayServerEntityMetadata.class::cast).toList();
            for (int i = 0; i < prepared.size(); i++) {
                var t = (com.github.retrooper.packetevents.util.Vector3f) value(metadata.get(i).getEntityMetadata(), 11);
                result.get(i).add(String.valueOf((int) pitch), new Gson().toJsonTree(new float[]{t.getX(), t.getY(), t.getZ()}));
            }
            renderer.close(client.player);
        }
        return result;
    }

    /** Interaction heights (metadata 9) of the foot then camera link, in send order. */
    static List<Float> rigHeights(List<PacketWrapper<?>> sent) {
        var rig = sent.stream().filter(packet -> packet instanceof WrapperPlayServerSpawnEntity spawn
            && spawn.getEntityType() == EntityTypes.INTERACTION)
            .map(packet -> ((WrapperPlayServerSpawnEntity) packet).getEntityId()).toList();
        return sent.stream().filter(packet -> packet instanceof WrapperPlayServerEntityMetadata metadata
            && rig.contains(metadata.getEntityId()))
            .map(packet -> (Float) value(((WrapperPlayServerEntityMetadata) packet).getEntityMetadata(), 9)).toList();
    }

    /**
     * Page changes reconcile the shown displays: whatever the switch sends, the client ends up holding exactly what a
     * fresh open of the target page would give it, with one rig and every display mounted, and far fewer packets.
     */
    private static void passengerMirror(List<DisplayRenderer.Prepared> page) {
        var viewer = new Client();
        var mirror = new ViewerPassengers<UUID>();
        int[] real = {71}, external = {71, -93, 84}, none = {};
        List<int[]> writes = new ArrayList<>();
        var renderer = displays((p, packet) -> {});
        renderer.selfMount((p, menu) -> writes.add(mirror.mount(p.getUniqueId(), real, menu)));
        mirror.replace(viewer.id, external, none);
        renderer.show(viewer.player, page, Map.of());
        check(Arrays.equals(writes.getLast(), DisplayRenderer.compose(external, renderer.menuRiders(viewer.id, 4321))),
            "first open preserves real and packet-only passengers in wire order");
        mirror.remove(viewer.id, new int[]{84}); // moved to another vehicle or destroyed
        renderer.show(viewer.player, page.subList(0, 1), Map.of());
        check(writes.size() == 2 && Arrays.equals(writes.getLast(), DisplayRenderer.compose(new int[]{71, -93},
            renderer.menuRiders(viewer.id, 4321))), "page replacement does not revive removed or old menu riders");
        renderer.close(viewer.player);
        mirror.replace(viewer.id, none, none);
        renderer.show(viewer.player, page, Map.of());
        check(Arrays.equals(writes.getLast(), renderer.menuRiders(viewer.id, 4321)), "an explicit empty list wins over Bukkit");
        renderer.close(viewer.player);
        mirror.forget(viewer.id);
        renderer.show(viewer.player, page, Map.of());
        check(Arrays.equals(writes.getLast(), DisplayRenderer.compose(real, renderer.menuRiders(viewer.id, 4321))),
            "a new connection or world falls back to real passengers until its first update");
        renderer.close(viewer.player);
    }

    private static void pageChanges() throws Exception {
        var pages = demo();
        var viewer = new Client();
        List<PacketWrapper<?>> log = new ArrayList<>();
        var switching = displays((p, packet) -> { serialize(packet); log.add(packet); });
        var route = List.of("demo", "detail", "showcase", "demo", "features", "features-native", "demo");
        Map<String, String> values = Map.of("status", "native");
        int fresh = 0, reconciled = 0;
        for (int step = 0; step < route.size(); step++) {
            var prepared = DisplayRenderer.prepare(pages.get(route.get(step)), MAPPING);
            int before = log.size();
            switching.show(viewer.player, prepared, values);
            var change = List.copyOf(log.subList(before, log.size()));
            List<PacketWrapper<?>> alone = new ArrayList<>();
            displays((p, packet) -> { serialize(packet); alone.add(packet); }).show(viewer.player, prepared, values);
            check(shownState(live(log)).equals(shownState(live(alone))),
                route.get(step) + ": after the switch the client holds exactly the displays a fresh open shows");
            var held = live(log);
            check(held.values().stream().filter(entity -> entity.type() == EntityTypes.INTERACTION).count() == 2,
                route.get(step) + ": one camera rig at a time");
            var mount = log.reversed().stream().filter(packet -> packet instanceof WrapperPlayServerSetPassengers link
                && link.getEntityId() == 4321).map(WrapperPlayServerSetPassengers.class::cast).findFirst().orElseThrow();
            Set<Integer> mounted = new HashSet<>();
            for (int id : mount.getPassengers()) mounted.add(id);
            Set<Integer> riders = new HashSet<>(held.keySet());
            held.forEach((id, entity) -> { if (entity.type() == EntityTypes.INTERACTION) riders.remove(id); });
            check(mounted.containsAll(riders) && mounted.size() == riders.size() + 1,
                route.get(step) + ": every display and the rig foot ride the viewer");
            if (step == 0) continue;
            check(change.stream().noneMatch(WrapperPlayServerCamera.class::isInstance)
                    && change.stream().noneMatch(packet -> packet instanceof WrapperPlayServerSpawnEntity spawn
                        && spawn.getEntityType() == EntityTypes.INTERACTION),
                route.get(step) + ": a page change keeps the camera on its rig");
            check(change.size() <= alone.size(), route.get(step) + ": a page change never sends more than a fresh open");
            fresh += alone.size();
            reconciled += change.size();
        }
        int before = log.size();
        switching.show(viewer.player, DisplayRenderer.prepare(pages.get("demo"), MAPPING), values);
        check(log.size() == before, "re-showing the shown page sends nothing");
        // Tabs over one shared frame, like a main menu: only the tab states and the body text differ.
        String tabbed = """
            format: 4
            id: tabs
            pages:
              one:
                elements:
                  frame: {panel: theme, size: [300, 160], header: 24, at: [452, 0], layer: -1}
                  a: {tab: 甲, selected: true, size: [70, auto], at: [346, 60], click: 'page: two'}
                  b: {tab: 乙, size: [70, auto], at: [426, 60], click: 'page: two'}
                  c: {tab: 丙, size: [70, auto], at: [506, 60], click: 'page: two'}
                  body: {text: 第一页, at: [452, 0]}
              two:
                elements:
                  frame: {panel: theme, size: [300, 160], header: 24, at: [452, 0], layer: -1}
                  a: {tab: 甲, size: [70, auto], at: [346, 60], click: 'page: one'}
                  b: {tab: 乙, selected: true, size: [70, auto], at: [426, 60], click: 'page: one'}
                  c: {tab: 丙, size: [70, auto], at: [506, 60], click: 'page: one'}
                  body: {text: 第二页, at: [452, 0]}
            """;
        var tabs = Layouts.parse("tabs", yamlOf(tabbed));
        var one = DisplayRenderer.prepare(tabs.get("one"), MAPPING);
        var two = DisplayRenderer.prepare(tabs.get("two"), MAPPING);
        switching.show(viewer.player, one, values);
        before = log.size();
        switching.show(viewer.player, two, values);
        var tabChange = List.copyOf(log.subList(before, log.size()));
        List<PacketWrapper<?>> alone = new ArrayList<>();
        displays((p, packet) -> { serialize(packet); alone.add(packet); }).show(viewer.player, two, values);
        check(shownState(live(log)).equals(shownState(live(alone))), "a tab switch ends on exactly the target page");
        check(tabChange.stream().allMatch(WrapperPlayServerEntityMetadata.class::isInstance)
                && tabChange.size() * 4 < alone.size(),
            "a tab switch over a shared frame only updates what differs: " + tabChange.size() + " vs " + alone.size());
        System.out.println("Page change packets: demo route " + reconciled + " vs fresh " + fresh
            + "; tab switch " + tabChange.size() + " vs fresh " + alone.size());
        var deferred = new Client();
        List<PacketWrapper<?>> lazy = new ArrayList<>();
        var renderer = displays((p, packet) -> lazy.add(packet));
        renderer.show(deferred.player, two.subList(0, 3), s -> s, RenderMode.COMPATIBLE, false, Set.of(0, 1, 2), null);
        check(live(lazy).size() == 2, "only the rig spawns for an initially hidden page");
        int initial = lazy.size();
        renderer.refresh(deferred.player, s -> s, Set.of(2));
        check(lazy.size() == initial + 5 && live(lazy).size() == 4 && lazy.getLast() instanceof WrapperPlayServerSetPassengers,
            "two reveals share a single mount packet");
        renderer.refresh(deferred.player, s -> s, Set.of(2));
        check(lazy.size() == initial + 5, "an unchanged refresh sends nothing");
        renderer.close(deferred.player);
        check(live(lazy).isEmpty(), "closing with a still-hidden slot removes all displays");
    }

    private static final String ANIM_PAGE = """
        format: 4
        id: anim
        pages:
          anim:
            motion:
              enter: {ticks: 8, curve: ease-out, from: {at: [0, 6], zoom: 0.9, alpha: 76.5}}
              leave: {ticks: 6, curve: ease-in, to: {zoom: 0.5}}
              loops:
                slide: {element: card, at: {0: [0, -10], 10: [0, 0]}}
                glow: {element: card, color: {0: '#336699', 4: '#FF0000'}, start: play}
                word: {element: label, text: {0: Hi, 3: Bye, 6: Bye}, curve: step, start: play}
                spin: {element: card, turn: {0: [0, 0, 0], 40: [0, 0, 360]}, repeat: forever, start: play}
            elements:
              card: {rect: '#336699', size: [100, 40], at: [452, 0], layer: -1}
              label: {text: Hi, at: [452, 0]}
        """;

    private static Map<String, Layouts.Page> animPages(String text) throws Exception { return Layouts.parse("anim", yamlOf(text)); }

    private static void animations() throws Exception {
        var pages = animPages(ANIM_PAGE);
        var page = pages.get("anim");
        var loops = page.motion().loops();
        var plan = Animations.plan(page);
        check(plan.transition() != null && plan.transition().enter().duration() == 8
                && plan.opening().size() == 1 && plan.opening().getFirst().track().id().equals("slide"),
            "the page's plan holds its transition and the open loops only");
        rejects(() -> animPages(ANIM_PAGE.replace("element: label", "element: missing")), "unknown loop element");
        rejects(() -> animPages(ANIM_PAGE.replace("text: {0: Hi, 3: Bye, 6: Bye}", "alpha: {0: Hi, 3: Bye, 6: Bye}")),
            "alpha keys must be numbers");
        rejects(() -> animPages(ANIM_PAGE.replace("color: {0: '#336699', 4: '#FF0000'}", "text: {0: a, 4: b}")),
            "text is for text elements");
        rejects(() -> animPages(ANIM_PAGE.replace("label: {text: Hi, at: [452, 0]}", "label: {text: Hi, at: [452, 0], click: 'play: nope'}")),
            "play: names a loop of its page");
        rejects(() -> animPages(ANIM_PAGE.replace("at: {0: [0, -10], 10: [0, 0]}}", "at: {0: [0, -10], 10: [0, 0]}, curve: wobble}")),
            "unknown curve");
        rejects(() -> animPages(ANIM_PAGE.replace("at: {0: [0, -10], 10: [0, 0]}", "at: {0: [0, -10]}")), "a loop needs two keys");
        rejects(() -> animPages(ANIM_PAGE.replace("10: [0, 0]}", "2.5: [0, 0]}")), "keys are whole ticks");
        rejects(() -> animPages(ANIM_PAGE.replace("    motion:\n", "    motion:\n      extra: 1\n")), "unknown motion key");
        rejects(() -> animPages(ANIM_PAGE.replace("turn: {0:", "turn: {0: [0, 0, 0], 40: [0, 0, 360]}, alpha: {0:")),
            "a loop sets one property");

        var ease = Animations.Easing.EASE_OUT;
        check(ease.apply(0) == 0 && ease.apply(1) == 1 && ease.apply(.5) > .6 && ease.apply(.5) < .95,
            "ease-out leads a linear curve");
        double last = -1;
        for (int i = 0; i <= 20; i++) { double v = Animations.Easing.EASE_IN_OUT.apply(i / 20.0); check(v >= last, "ease-in-out is monotone"); last = v; }
        var spin = loops.get("spin");
        check(Math.abs(spin.vector(10)[2] - 90) < 1e-9 && Math.abs(spin.vector(50)[2] - 90) < 1e-9 && spin.nextBreak(10) == 40,
            "a repeating track wraps and breaks at its end");
        var word = loops.get("word");
        check(word.text(2).equals("Hi") && word.text(3).equals("Bye") && word.text(6).equals("Bye"), "text keys hold");
        check(loops.get("slide").nextBreak(0) == 10, "a linear two-key loop breaks only at its end");

        // Scaling about the centre keeps the centre; the menu-wide scale shrinks screen positions toward the camera axis.
        var base = new Animator.Pose(new org.joml.Vector3f(.4f, .2f, -3), new org.joml.Vector3f(2, 3, 1),
            new org.joml.Quaternionf().rotateZ(.3f), new org.joml.Quaternionf());
        var centre = new org.joml.Vector3f(.1f, .2f, 0);
        var anchor = new org.joml.Vector3d(0, .5, 0);
        java.util.function.Function<Animator.Pose, org.joml.Vector3f> middle = pose ->
            pose.l().transform(pose.r().transform(new org.joml.Vector3f(centre)).mul(pose.s())).add(pose.t());
        var scaled = Animator.pose(base, centre, 0, 0, 2, 2, 1, 0, 0, 25, 1, 1, 0, 0, anchor);
        check(middle.apply(scaled).distance(middle.apply(base)) < 1e-5, "node scale and rotation keep the model centre");
        var shifted = Animator.pose(base, centre, .2f, -.1f, 1, 1, 1, 0, 0, 0, 1, 1, 0, 0, anchor);
        var moved = middle.apply(shifted).sub(middle.apply(base));
        check(Math.abs(moved.x - .2f) < 1e-5 && Math.abs(moved.y + .1f) < 1e-5 && Math.abs(moved.z) < 1e-5, "offset moves in the camera plane");
        var menu = Animator.pose(base, centre, 0, 0, 1, 1, 1, 0, 0, 0, .5, .5, 0, 0, anchor);
        var before = middle.apply(base).add((float) anchor.x, (float) anchor.y, (float) anchor.z);
        var after = middle.apply(menu).add((float) anchor.x, (float) anchor.y, (float) anchor.z);
        check(Math.abs(after.x - before.x / 2) < 1e-5 && Math.abs(after.y - before.y / 2) < 1e-5 && Math.abs(after.z - before.z) < 1e-5,
            "the menu scale halves camera-plane positions and keeps their depth");
        var tilted = new Animator.Pose(new org.joml.Vector3f(.4f, .2f, -3), new org.joml.Vector3f(2, 3, 1),
            new org.joml.Quaternionf().rotateY(.6f).rotateX(.2f), new org.joml.Quaternionf().rotateZ(.4f));
        var halved = Animator.pose(tilted, centre, 0, 0, 1, 1, 1, 0, 0, 0, .5, .5, 0, 0, anchor);
        var want = new org.joml.Matrix3f().scaling(.5f, .5f, 1)
            .mul(new org.joml.Matrix3f().rotation(tilted.l()).scale(tilted.s()).rotate(tilted.r()));
        var got = new org.joml.Matrix3f().rotation(halved.l()).scale(halved.s()).rotate(halved.r());
        check(want.sub(got, new org.joml.Matrix3f()).determinant() < 1 && matrixDistance(want, got) < 1e-4,
            "a menu scale over a rotated display recomposes exactly");

        // Playback on a client replay.
        var viewer = new Client();
        List<PacketWrapper<?>> log = new ArrayList<>();
        var renderer = displays((p, packet) -> { serialize(packet); log.add(packet); });
        var clock = renderer.animator();
        clock.scheduler(task -> () -> {});
        var prepared = DisplayRenderer.prepare(page, MAPPING);
        List<PacketWrapper<?>> plain = new ArrayList<>();
        displays((p, packet) -> { serialize(packet); plain.add(packet); }).show(viewer.player, prepared, Map.of());
        renderer.show(viewer.player, prepared, text -> text, RenderMode.COMPATIBLE, false, Set.of(), null, null, plan, MAPPING);
        check(!shownState(live(log)).equals(shownState(live(plain))), "an animated menu spawns in its start pose");
        List<Integer> ids = log.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance).map(WrapperPlayServerSpawnEntity.class::cast)
            .filter(spawn -> spawn.getEntityType() != EntityTypes.INTERACTION).map(WrapperPlayServerSpawnEntity::getEntityId).toList();
        int spawned = log.size();
        for (int i = 0; i < Animator.ENTER_DELAY - 1; i++) clock.tick();
        check(log.size() == spawned, "nothing moves before the enter delay has passed");
        for (int i = 0; i < 40; i++) clock.tick();
        var restA = shownState(live(log)); var restB = shownState(live(plain));
        if (!restA.equals(restB)) { restA.keySet().stream().filter(k -> !restB.containsKey(k)).forEach(k -> System.out.println("ANIM " + k)); restB.keySet().stream().filter(k -> !restA.containsKey(k)).forEach(k -> System.out.println("PLAIN " + k)); }
        check(restA.equals(restB), "after the enter motion and open tracks the menu rests in its authored state");
        long steps = log.subList(spawned, log.size()).stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).filter(packet -> packet.getEntityId() == ids.get(1)
                && packet.getEntityMetadata().stream().anyMatch(d -> d.getIndex() == 9)).count();
        check(steps >= 3 && steps <= 8, "a curved enter motion is sampled every few ticks, not every tick: " + steps);
        check(!clock.active(), "finished animations stop the tick task");

        // A linear track alone costs one native step and one settling packet.
        var solo = new Animations.Plan(null, plan.opening());
        List<PacketWrapper<?>> soloLog = new ArrayList<>();
        var soloRenderer = displays((p, packet) -> { serialize(packet); soloLog.add(packet); });
        soloRenderer.animator().scheduler(task -> () -> {});
        soloRenderer.show(viewer.player, prepared, text -> text, RenderMode.COMPATIBLE, false, Set.of(), null, null, solo, MAPPING);
        List<Integer> soloIds = soloLog.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance).map(WrapperPlayServerSpawnEntity.class::cast)
            .filter(spawn -> spawn.getEntityType() != EntityTypes.INTERACTION).map(WrapperPlayServerSpawnEntity::getEntityId).toList();
        int soloSpawned = soloLog.size();
        for (int i = 0; i < 30; i++) soloRenderer.animator().tick();
        var cardPackets = soloLog.subList(soloSpawned, soloLog.size()).stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList();
        check(cardPackets.size() == 2 && cardPackets.getFirst().getEntityMetadata().stream()
                .anyMatch(d -> d.getIndex() == 9 && Integer.valueOf(10).equals(d.getValue())),
            "a linear track is one interpolation over its whole duration, then the duration resets: " + cardPackets.size());
        check(shownState(live(soloLog)).equals(shownState(live(plain))), "a once-track ends on the authored pose");

        // API tracks: start, stepped colour, stop glides back.
        var glow = Animations.bind(page, loops.get("glow"));
        check(soloRenderer.animate(viewer.player, glow), "play starts a loop on the open menu");
        for (int i = 0; i < 12; i++) soloRenderer.animator().tick();
        var glowing = live(soloLog).get(soloIds.getFirst()).data().get(25);
        check(glowing != null && ((int) glowing.getValue() & 0xFFFFFF) == 0xFF0000, "the colour loop ends on its last key");
        check(soloRenderer.stopAnimation(viewer.player, "glow"), "stop stops a running loop");
        for (int i = 0; i < 12; i++) soloRenderer.animator().tick();
        check(shownState(live(soloLog)).equals(shownState(live(plain))), "a stopped track glides back to the authored values");
        var spinning = Animations.bind(page, loops.get("spin"));
        soloRenderer.animate(viewer.player, spinning);
        int turns = soloLog.size();
        for (int i = 0; i < 100; i++) soloRenderer.animator().tick();
        long spinSteps = soloLog.subList(turns, soloLog.size()).stream().filter(WrapperPlayServerEntityMetadata.class::isInstance).count();
        check(spinSteps >= 8 && spinSteps <= 16, "a looping rotation is a few steps per turn, each under 90 degrees: " + spinSteps);
        soloRenderer.stopAnimation(viewer.player, "spin");
        for (int i = 0; i < 6; i++) soloRenderer.animator().tick();

        // Exit motion: the close waits for it, then the camera returns and the displays go.
        boolean[] ended = {false};
        check(renderer.closeLater(viewer.player, () -> ended[0] = true), "a menu with an exit motion defers its close");
        int closing = log.size();
        clock.tick();
        check(!ended[0] && live(log).size() > 2, "the displays stay while the exit plays");
        for (int i = 0; i < 12; i++) clock.tick();
        check(ended[0] && live(log).isEmpty() && log.subList(closing, log.size()).stream().anyMatch(WrapperPlayServerCamera.class::isInstance),
            "the exit ends with the camera back and every display destroyed");
        renderer.show(viewer.player, prepared, text -> text, RenderMode.COMPATIBLE, false, Set.of(), null, null, plan, MAPPING);
        boolean[] again = {false};
        renderer.closeLater(viewer.player, () -> again[0] = true);
        renderer.settle(viewer.player);
        check(again[0] && live(log).isEmpty(), "settle ends a running exit at once");

        // An item and a text hidden while the menu entered still get their content the first time they are shown.
        var iconPages = animPages((ANIM_PAGE
            + "      icon: {item: 'minecraft:diamond', size: [16, 16], at: [526, 0]}\n"
            + "      name: {text: Named, at: [526, -30]}\n"));
        var iconPage = iconPages.get("anim");
        var iconPlan = Animations.plan(iconPage);
        var iconPrepared = DisplayRenderer.prepare(iconPage, MAPPING);
        Set<Integer> lateShown = new HashSet<>();
        for (int i = 0; i < iconPrepared.size(); i++)
            if (Set.of("icon", "name").contains(iconPrepared.get(i).visual().id())) lateShown.add(i);
        check(lateShown.size() == 2, "the late-shown item and text are on the page");
        List<PacketWrapper<?>> iconLog = new ArrayList<>();
        var iconRenderer = displays((p, packet) -> { serialize(packet); iconLog.add(packet); });
        iconRenderer.animator().scheduler(task -> () -> {});
        iconRenderer.show(viewer.player, iconPrepared, text -> text, RenderMode.COMPATIBLE, false, lateShown, null, null,
            iconPlan, MAPPING);
        for (int i = 0; i < 30; i++) iconRenderer.animator().tick();
        iconRenderer.refresh(viewer.player, text -> text, Set.of());
        for (int i = 0; i < 4; i++) iconRenderer.animator().tick();
        var iconLive = live(iconLog).values();
        boolean iconShown = iconLive.stream().filter(l -> l.type() == EntityTypes.ITEM_DISPLAY)
            .map(l -> l.data().get(23)).anyMatch(d -> d != null && d.getValue() instanceof com.github.retrooper.packetevents.protocol.item.ItemStack s && !s.isEmpty());
        check(iconShown, "an item hidden during the enter motion shows its stack when it first appears");
        List<Integer> iconIds = iconLog.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance).map(WrapperPlayServerSpawnEntity.class::cast)
            .filter(spawn -> spawn.getEntityType() != EntityTypes.INTERACTION).map(WrapperPlayServerSpawnEntity::getEntityId).toList();
        int nameIndex = 0;
        while (!iconPrepared.get(nameIndex).visual().id().equals("name")) nameIndex++;
        var nameText = live(iconLog).get(iconIds.get(nameIndex)).data().get(23);
        check(nameText != null && !Component.empty().equals(nameText.getValue()),
            "a text hidden during the enter motion shows its content when it first appears");

        // A cinematic menu waits wholly past the right edge of the screen, however wide.
        double iconLeft = iconPrepared.stream().mapToDouble(p -> p.visual().x() - p.visual().width() / 2).min().orElseThrow();
        for (double halfView : new double[]{.5, 1.6, DisplayRenderer.WIDEST_HALF_VIEW}) {
            double away = DisplayRenderer.away(iconPrepared, MAPPING, halfView, .1);
            check((iconLeft - MAPPING.ox()) / MAPPING.sx() + away > halfView,
                "a cinematic menu's left edge waits past a half view of " + halfView);
        }
        check(DisplayRenderer.away(iconPrepared, MAPPING, .1, 50) == 50, "slide stays the least a cinematic menu moves");

        // Named cinematic shots take what they leave out from the page's own framing.
        var shots = Layouts.parse("shots", yamlOf("""
            format: 4
            id: shots
            cinematic:
              distance: 2.8
              side: 1.1
              subject-height: 2.7
              clear-view: true
              hide-entities: true
              shots:
                far: {distance: 4.2, height: 0.7, subject-height: 4.4}
                behind: {orbit: 180}
            pages:
              shots:
                elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}
            """)).get("shots").cinematic();
        check(shots.clearView() && shots.hideEntities() && shots.framing(null).subjectHeight() == 2.7
            && shots.framing(null).subjectRadius() == .5, "a cinematic page reads its subject and clearing switches");
        check(shots.framing("far").equals(new Layouts.Framing(4.2, 1.1, .7, 4.4, .5, 0)), "a named shot inherits the page's framing");
        check(shots.framing("behind").equals(new Layouts.Framing(2.8, 1.1, .1, 2.7, .5, 180)), "a shot can go round behind the viewer");
        check(shots.framing("behind").from(shots.framing(null), .5).orbit() == 90, "a glide eases the orbit, so the camera arcs round");
        check(shots.framing("none") == null, "an unknown shot is null");
        var plainShot = Layouts.parse("plainshot", yamlOf("format: 4\nid: plainshot\ncinematic: true\npages:\n  plainshot:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}")).get("plainshot").cinematic();
        check(!plainShot.clearView() && !plainShot.hideEntities() && plainShot.shots().isEmpty(), "cinematic: true clears nothing");
        check(plainShot.light() == 0 && shots.light() == 0, "a cleared set is air unless the page asks for light");
        var lit = Layouts.parse("lit", yamlOf("format: 4\nid: lit\ncinematic: {clear-view: true, light: 15}\npages:\n  lit:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}")).get("lit").cinematic();
        check(lit.light() == 15, "a cleared set can be lit");
        rejects(() -> Layouts.parse("darklit", yamlOf("format: 4\nid: darklit\ncinematic: {light: 15}\npages:\n  darklit:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}")),
            "light needs clear-view");
        rejects(() -> Layouts.parse("toolit", yamlOf("format: 4\nid: toolit\ncinematic: {clear-view: true, light: 16}\npages:\n  toolit:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}")),
            "light stops at 15");
        var standing = DisplayRenderer.Body.standing(1);
        double reach = DisplayRenderer.reach(shots, standing);
        for (var framing : List.of(shots.framing(null), shots.framing("far"), shots.framing("behind"))) {
            double eye = Math.hypot(Math.hypot(framing.distance(), framing.side()), standing.eye() + framing.height());
            check(reach >= eye + DisplayRenderer.CLEAR_MARGIN - 1e-9, "the cleared reach takes in the camera eye of " + framing);
            check(reach >= Math.hypot(framing.subjectRadius(), framing.subjectHeight()) + DisplayRenderer.CLEAR_MARGIN - 1e-9,
                "the cleared reach takes in the subject of " + framing);
        }
        check(Math.abs(reach - (Math.hypot(Math.hypot(4.2, 1.1), standing.eye() + .7) + DisplayRenderer.CLEAR_MARGIN)) < 1e-9,
            "the farthest framing sets the cleared reach");
        check(plainShot.backdrop() == 0 && shots.backdrop() == 0, "a cinematic page has no backdrop unless it asks");
        var walled = Layouts.parse("walled", yamlOf("format: 4\nid: walled\ncinematic: {backdrop: '#4A4466'}\npages:\n  walled:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}")).get("walled").cinematic();
        check(walled.backdrop() == 0xFF4A4466, "a backdrop colour is kept opaque");
        rejects(() -> Layouts.parse("badwall", yamlOf("format: 4\nid: badwall\ncinematic: {backdrop: true}\npages:\n  badwall:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}")),
            "a backdrop needs a colour");
        double wall = DisplayRenderer.backdropDepth(shots);
        for (var framing : List.of(shots.framing(null), shots.framing("far"), shots.framing("behind")))
            check(wall > framing.distance() + framing.subjectRadius(), "the backdrop stands behind the subject of " + framing);
        var eyeAnchor = DisplayRenderer.Camera.of(new DisplayRenderer.Look(0, 4)).offset(DisplayRenderer.RIDER_ABOVE_EYE);
        var wallAt = DisplayRenderer.backdrop(wall, eyeAnchor);
        double wallLeft = wallAt[0].x + eyeAnchor.x, wallBottom = wallAt[0].y + eyeAnchor.y;
        double wallWidth = wallAt[1].x * Transforms.TEXT_PIXEL, wallHeight = wallAt[1].y * .25;
        check(Math.abs(wallAt[0].z + eyeAnchor.z + wall) < 1e-4 && Math.abs(wallLeft + wallWidth / 2) < 1e-3
            && Math.abs(wallBottom + wallHeight / 2) < 1e-3, "the backdrop is centred ahead of the camera eye");
        check(wallWidth / 2 >= wall * DisplayRenderer.WIDEST_HALF_VIEW && wallHeight / 2 >= wall * Math.tan(Math.toRadians(55)),
            "the backdrop fills the widest view at its depth");
        for (int[] at : new int[][]{{0, 0, 0}, {-30000000, -64, 29999999}, {123, 319, -456}, {-1, -1, -1}}) {
            long key = CinematicStage.key(at[0], at[1], at[2]);
            check(CinematicStage.x(key) == at[0] && CinematicStage.y(key) == at[1] && CinematicStage.z(key) == at[2],
                "a cleared block position packs and unpacks: " + Arrays.toString(at));
        }
        check(plainShot.set() == null && plainShot.fade() == 0, "a cinematic page has no set or blackout unless it asks");
        var studio = Layouts.parse("studio", yamlOf("format: 4\nid: studio\ncinematic: {clear-view: true, set: wardrobe_studio, fade: 6}\npages:\n  studio:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}")).get("studio").cinematic();
        check("wardrobe_studio".equals(studio.set()) && studio.fade() == 6, "a set and a blackout are read");
        rejects(() -> Layouts.parse("loose", yamlOf("format: 4\nid: loose\ncinematic: {set: wardrobe_studio}\npages:\n  loose:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}")),
            "a set builds in the cleared space only");
        rejects(() -> Layouts.parse("badset", yamlOf("format: 4\nid: badset\ncinematic: {clear-view: true, set: '../x'}\npages:\n  badset:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}")),
            "a set is named by an ID");
        rejects(() -> Layouts.parse("longfade", yamlOf("format: 4\nid: longfade\ncinematic: {fade: 41}\npages:\n  longfade:\n    elements: {p: {panel: theme, at: [226, 90], size: [40, 40]}}")),
            "a blackout lasts at most two seconds");
        // A set's north side lies the way the viewer faces (yaw 0 is south, 90 west, 180 north, -90 east).
        int[][] faces = {{0, 0, 1}, {90, -1, 0}, {180, 0, -1}, {-90, 1, 0}, {270, 1, 0}, {-180, 0, -1}, {44, 0, 1}, {46, -1, 0}};
        for (int[] face : faces) {
            int[] north = CinematicStage.turned(0, -1, CinematicStage.turn(face[0]));
            check(north[0] == face[1] && north[1] == face[2], "a set's north side turns to face yaw " + face[0]);
        }
        int[] east = CinematicStage.turned(1, 0, CinematicStage.turn(-90));
        check(east[0] == 0 && east[1] == 1, "a set turns clockwise as a whole");
        for (float yaw : new float[]{0, 44, -44, 46, 135.5f, -135.5f, 179, -179, 300})
            check(Math.abs(DisplayRenderer.square(yaw) - yaw) <= 45 && DisplayRenderer.square(yaw) % 90 == 0,
                "a set's camera faces the quarter turn nearest yaw " + yaw);
        check(DisplayRenderer.VEIL_DEPTH > .05 && DisplayRenderer.VEIL_DEPTH < .5, "the veil stands past the near plane, before the set");
        // A set's floor takes the block the feet stand on or in; the stand-in stands on top of it.
        double[][] lifts = {{65, 0}, {64.5, .5}, {64.0625, .9375}, {64.9375, .0625}, {65.5, .5}, {-0.5, .5}, {65.0000001, 0}};
        for (double[] lift : lifts) {
            near(DisplayRenderer.standLift(lift[0]), lift[1], "a set lifts the stand-in at feet " + lift[0]);
            near(lift[0] + DisplayRenderer.standLift(lift[0]), CinematicStage.floorY(lift[0]) + 1,
                "the lifted stand-in stands on the set's floor at feet " + lift[0]);
        }
        int[] external = {71, -93}, riders = {-5, -6};
        var unstood = DisplayRenderer.mounts(4321, 0, external, riders);
        check(unstood.size() == 1 && unstood.getFirst().getEntityId() == 4321
            && Arrays.equals(unstood.getFirst().getPassengers(), new int[]{71, -93, -5, -6}), "without a stand-in every rider rides the viewer");
        var stood = DisplayRenderer.mounts(4321, -77, new int[]{71, -5, -93}, riders);
        check(stood.size() == 2 && stood.get(0).getEntityId() == -77 && Arrays.equals(stood.get(0).getPassengers(), external)
            && stood.get(1).getEntityId() == 4321 && Arrays.equals(stood.get(1).getPassengers(), riders),
            "with a stand-in the viewer's own riders ride it and the menu's stay on the viewer");

        // Timelines: channels over a page.
        var fx = Timelines.parse("fx", yamlOf("""
            format: 1
            page: anim
            ticks: 40
            channels:
              - {element: card, set: alpha, keys: {0: 0, 20: 255}, curves: {20: [0.3, 0, 0.7, 1]}}
              - {element: card, set: size, keys: {0: [50, auto], 40: [100, auto]}}
              - {element: label, set: shown, keys: {0: false, 20: true}}
            signals:
              0: ['sound: minecraft:block.note_block.bell-0.5-1.5']
              20: ['console: say hi {player}']
            """));
        check(fx.ticks == 40 && fx.signals.size() == 2 && fx.signals.get(1).tick() == 20 && fx.signals.get(1).kind().equals("console"),
            "timeline keys and signals are ticks");
        Timelines.validate(new Timelines.Registry(Map.of("fx", fx)), pages);
        var effectPlan = fx.plan(page);
        check(effectPlan.opening().size() == 3 && effectPlan.opening().get(1).track().keys().getFirst().vector()[0] == .5,
            "a size channel becomes a zoom around the element's centre");
        rejects(() -> Timelines.parse("fx", yamlOf("format: 1\npage: anim\nticks: 10\nchannels:\n  - {element: card, set: spin, keys: {0: 1}}\n")),
            "unknown channel property");
        rejects(() -> Timelines.validate(new Timelines.Registry(Map.of("fx", Timelines.parse("fx",
            yamlOf("format: 1\npage: anim\nticks: 10\nchannels:\n  - {element: nothing, set: alpha, keys: {0: 1}}\n")))), pages),
            "a channel needs its element");
        rejects(() -> Timelines.parse("fx", yamlOf("page: anim\nticks: 10\n")), "a timeline names its format");
        var played = new ArrayList<PacketWrapper<?>>();
        var fxRenderer = displays((p, packet) -> { serialize(packet); played.add(packet); });
        fxRenderer.animator().scheduler(task -> () -> {});
        fxRenderer.show(viewer.player, prepared, text -> text, RenderMode.COMPATIBLE, false, Set.of(), null, null, effectPlan, MAPPING);
        var fxIds = played.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance).map(WrapperPlayServerSpawnEntity.class::cast)
            .filter(spawn -> spawn.getEntityType() != EntityTypes.INTERACTION).map(WrapperPlayServerSpawnEntity::getEntityId).toList();
        var start = live(played).get(fxIds.getFirst()).data();
        check(((int) start.get(25).getValue() >>> 24) == 0, "a timeline spawns its first key: the card is transparent");
        for (int i = 0; i < 60; i++) fxRenderer.animator().tick();
        var finish = live(played).get(fxIds.getFirst()).data();
        check(((int) finish.get(25).getValue() >>> 24) == 255, "the timeline ends on its last keys");

        // Steps and visibility leap at their keys instead of gliding through the segment before.
        var blink = Timelines.parse("blink", yamlOf("""
            format: 1
            page: anim
            ticks: 90
            channels:
              - {element: card, set: shown, keys: {0: false, 20: true, 90: false}}
              - {element: card, set: at, keys: {0: [0, 0], 30: [40, 0]}, curves: {0: step}}
            """));
        var blinkPlan = blink.plan(page);
        var visibility = blinkPlan.opening().getFirst().track();
        check(visibility.vector(20, true)[0] == 0 && visibility.vector(20)[0] == 1 && visibility.jumps(20)
                && visibility.vector(55)[0] == 1 && visibility.vector(90, true)[0] == 1 && visibility.jumps(90)
                && !visibility.jumps(55) && !visibility.jumps(91),
            "a step arrives at its own value and leaps at the next key");
        var bounce = new Animations.Track("bounce", "card", Animations.Property.OFFSET, 10, Animations.Easing.LINEAR,
            Animations.Repeat.FOREVER, Animations.Start.PLAY, List.of(new Animations.Key(0, new double[]{0, 0, 0}, 0, ""),
            new Animations.Key(1, new double[]{10, 0, 0}, 0, "")));
        check(bounce.vector(10, true)[0] == 10 && bounce.vector(10)[0] == 0 && bounce.jumps(10) && !bounce.jumps(5)
                && !loops.get("spin").jumps(40),
            "a repeat wrapping to another start leaps; a whole turn does not");
        check(word.text(3, true).equals("Hi") && word.jumps(3) && word.text(3).equals("Bye"), "text switches exactly at its key");
        var blinked = new ArrayList<PacketWrapper<?>>();
        var blinkRenderer = displays((p, packet) -> { serialize(packet); blinked.add(packet); });
        blinkRenderer.animator().scheduler(task -> () -> {});
        blinkRenderer.show(viewer.player, prepared, text -> text, RenderMode.COMPATIBLE, false, Set.of(), null, null, blinkPlan, MAPPING);
        int card = blinked.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance).map(WrapperPlayServerSpawnEntity.class::cast)
            .filter(spawn -> spawn.getEntityType() != EntityTypes.INTERACTION).map(WrapperPlayServerSpawnEntity::getEntityId).findFirst().orElseThrow();
        java.util.function.IntSupplier alpha = () -> (int) live(blinked).get(card).data().get(25).getValue() >>> 24;
        java.util.function.Supplier<Object> place = () -> live(blinked).get(card).data().get(11).getValue();
        Object rest = place.get();
        for (int i = 0; i < Animator.ENTER_DELAY + 19; i++) blinkRenderer.animator().tick();
        check(alpha.getAsInt() == 0, "hidden until its key");
        blinkRenderer.animator().tick();
        check(alpha.getAsInt() == 255, "shown at its key");
        for (int i = 0; i < 9; i++) blinkRenderer.animator().tick();
        check(place.get().equals(rest), "a stepped offset stays put until its key");
        blinkRenderer.animator().tick();
        check(!place.get().equals(rest), "a stepped offset moves at its key");
        for (int i = 0; i < 25; i++) blinkRenderer.animator().tick();
        check(alpha.getAsInt() == 255, "a shown element stays opaque between its keys");
        boolean interpolatedLeap = blinked.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).filter(packet -> packet.getEntityId() == card)
            .filter(packet -> packet.getEntityMetadata().stream().anyMatch(d -> d.getIndex() == 25 || d.getIndex() == 11))
            .anyMatch(packet -> packet.getEntityMetadata().stream().anyMatch(d -> d.getIndex() == 9 && !Integer.valueOf(0).equals(d.getValue())));
        check(!interpolatedLeap, "visibility and stepped offsets never reach the client as interpolations");
        for (int i = 0; i < 40; i++) blinkRenderer.animator().tick();
        check(alpha.getAsInt() == 0, "hidden again after its last key");

        rejects(() -> Timelines.parse("fx", yamlOf("format: 1\npage: anim\nticks: 10\nchannels:\n  - {element: card, set: alpha, keys: {11: 1}}\n")),
            "keys lie within the ticks");
        rejects(() -> Timelines.parse("fx", yamlOf("format: 1\npage: anim\nticks: 10\nsignals:\n  11: ['sound: x']\n")),
            "signals lie within the ticks");
        rejects(() -> Timelines.parse("fx", yamlOf("format: 1\npage: anim\nticks: 10\nrepeat: true\nsignals:\n  10: ['sound: x']\n")),
            "a repeating timeline's signal at its end would be the next turn's tick 0");
        rejects(() -> Timelines.parse("fx", yamlOf("format: 1\npage: anim\nticks: 10\nsignals:\n  1: ['run: x']\n")),
            "signals are sound, console or say");
        rejects(() -> Timelines.parse("fx", yamlOf("format: 1\npage: anim\nticks: 10\nmarkers: []\n")), "unknown timeline root key");
        var groupPages = Layouts.parse("grp", yamlOf("""
            format: 4
            id: grp
            pages:
              grp:
                elements:
                  box:
                    at: [226, 90]
                    group:
                      a: {rect: '#FFFFFF', size: [10, 10], at: [100, -90]}
                      b: {rect: '#FFFFFF', size: [30, 10], at: [200, -90]}
            """));
        rejects(() -> Timelines.validate(new Timelines.Registry(Map.of("fx", Timelines.parse("fx",
            yamlOf("format: 1\npage: grp\nticks: 10\nchannels:\n  - {element: box, set: size, keys: {0: [20, auto]}}\n")))), groupPages),
            "size names one element");

        var bundled = Layouts.load(Path.of("src/main/resources/defaults/zh_CN/layouts"));
        var motionTimelines = Timelines.load(Path.of("src/main/resources/timelines"), bundled);
        check(Animations.plan(bundled.get("motion")).opening().size() > 20 && motionTimelines.timelines.containsKey("motion-intro")
                && motionTimelines.timelines.get("motion-intro").plan(bundled.get("motion-intro")).opening().size() > 30,
            "the bundled motion demo compiles with its page motion and opening timeline");
        System.out.println("Timeline checks passed");
        System.out.println("Animation checks passed");
    }
    private static double matrixDistance(org.joml.Matrix3f a, org.joml.Matrix3f b) {
        double sum = 0;
        for (int c = 0; c < 3; c++) for (int r = 0; r < 3; r++) sum = Math.max(sum, Math.abs(a.get(c, r) - b.get(c, r)));
        return sum;
    }
    /** The displays a client holds, compared by type and metadata values (ids and order aside). */
    private static Map<List<Object>, Integer> shownState(Map<Integer, Live> held) {
        Map<List<Object>, Integer> result = new HashMap<>();
        for (var entity : held.values()) {
            if (entity.type() == EntityTypes.INTERACTION) continue;
            List<Object> key = new ArrayList<>(List.of(entity.type()));
            for (var data : entity.data().values()) {
                Object value = data.getValue();
                // The interpolation start and duration at their resting zero are the client's defaults.
                if ((data.getIndex() == 8 || data.getIndex() == 9) && Integer.valueOf(0).equals(value)) continue;
                if (value instanceof com.github.retrooper.packetevents.util.Quaternion4f q) value = List.of(q.getX(), q.getY(), q.getZ(), q.getW());
                else if (value instanceof Component component) value = GsonComponentSerializer.gson().serialize(component);
                else if (value instanceof com.github.retrooper.packetevents.protocol.item.ItemStack stack) value = stack.toString();
                key.add(data.getIndex());
                key.add(value);
            }
            result.merge(key, 1, Integer::sum);
        }
        return result;
    }

    /** A display as the client holds it after a packet sequence: its type and merged metadata. */
    record Live(EntityType type, Map<Integer, EntityData<?>> data) {
        WrapperPlayServerEntityMetadata metadata(int id) { return new WrapperPlayServerEntityMetadata(id, new ArrayList<>(data.values())); }
    }
    /** Replays spawns, metadata and destroys: the client's entities in spawn order. */
    static LinkedHashMap<Integer, Live> live(List<? extends PacketWrapper<?>> sent) {
        LinkedHashMap<Integer, Live> result = new LinkedHashMap<>();
        for (var packet : sent) {
            if (packet instanceof WrapperPlayServerSpawnEntity spawn)
                result.put(spawn.getEntityId(), new Live(spawn.getEntityType(), new TreeMap<>()));
            else if (packet instanceof WrapperPlayServerEntityMetadata metadata && result.containsKey(metadata.getEntityId()))
                for (var entry : metadata.getEntityMetadata()) result.get(metadata.getEntityId()).data().put(entry.getIndex(), entry);
            else if (packet instanceof WrapperPlayServerDestroyEntities destroy)
                for (int id : destroy.getEntityIds()) result.remove(id);
        }
        return result;
    }

    /** Mock players have no server attribute registry; production reads the SCALE attribute. */
    static DisplayRenderer displays(java.util.function.BiConsumer<org.bukkit.entity.Player, PacketWrapper<?>> sender) {
        return new DisplayRenderer(sender, player -> DisplayRenderer.Body.standing(1));
    }
    static Vector3f expectedOrigin(DisplayRenderer.Prepared p) {
        return new Vector3f((float) (p.side() + p.tx()), (float) (p.up() + p.ty()), (float) (p.tz() - p.depth()));
    }
    /** Untranslated model origin in the eye's billboard frame: encoded translation plus the shared rider point. */
    static Vector3f viewOrigin(WrapperPlayServerEntityMetadata metadata, org.bukkit.Location eye) {
        return viewOrigin(metadata, eye, false);
    }
    static Vector3f viewOrigin(WrapperPlayServerEntityMetadata metadata, org.bukkit.Location eye, boolean down) {
        var t = (com.github.retrooper.packetevents.util.Vector3f) value(metadata.getEntityMetadata(), 11);
        var rider = DisplayRenderer.Camera.of(eye, down).rider(1);
        return new Vector3f((float) (t.getX() + rider.x), (float) (t.getY() + rider.y), (float) (t.getZ() + rider.z));
    }
    private static JsonArray backgroundFixtures(List<DisplayRenderer.Prepared> prepared, List<PacketWrapper<?>> sent, float pitch) {
        var spawns = sent.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance)
            .map(WrapperPlayServerSpawnEntity.class::cast).toList();
        var metadata = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList();
        JsonArray backgrounds = new JsonArray();
        for (int i = 0; i < prepared.size(); i++) {
            var p = prepared.get(i);
            var v = p.visual();
            if (!v.kind().equals("plane") || !v.fillSource().isEmpty() || !v.colorSource().isEmpty()) continue;
            check(spawns.get(i).getEntityType() == EntityTypes.TEXT_DISPLAY,
                "planes are TextDisplay backgrounds, unaffected by view direction");
            var data = metadata.get(i).getEntityMetadata();
            check(value(data, 25).equals(0xFF000000 | v.color()), "plane background is the exact opaque RGB");
            JsonObject json = new JsonObject();
            json.addProperty("wire", wire(metadata.get(i)));
            json.addProperty("light", (int) value(data, 16));
            json.add("prepared", new Gson().toJsonTree(p));
            json.add("mapping", new Gson().toJsonTree(MAPPING));
            json.addProperty("pitch", pitch);
            backgrounds.add(json);
        }
        return backgrounds;
    }

    private static String wire(PacketWrapper<?> packet) {
        Object buffer = PacketEvents.getAPI().getNettyManager().getByteBufAllocationOperator().buffer();
        packet.setClientVersion(ServerVersion.V_26_3.toClientVersion());
        packet.setServerVersion(ServerVersion.V_26_3);
        packet.setBuffer(buffer);
        try {
            packet.write();
            byte[] bytes = new byte[ByteBufHelper.readableBytes(buffer)];
            ByteBufHelper.readBytes(buffer, bytes);
            return Base64.getEncoder().encodeToString(bytes);
        } finally { ByteBufHelper.release(buffer); packet.setBuffer(null); }
    }

    static void transformedNativeFixtures(Layouts.Page page) throws Exception {
        var prepared = DisplayRenderer.prepare(page, MAPPING);
        var client = new Client();
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var renderer = displays((p, packet) -> { serialize(packet); sent.add(packet); });
        renderer.show(client.player, prepared, Map.of());
        var metadata = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList();
        for (int i = 0; i < prepared.size(); i++) {
            var p = prepared.get(i);
            var data = metadata.get(i).getEntityMetadata();
            var q = data.stream().filter(d -> d.getIndex() == 14).findFirst();
            if (p.rqx() != 0 || p.rqy() != 0 || p.rqz() != 0 || p.rqw() != 1) {
                check(q.isPresent(), "affine display sends native right rotation metadata");
                var right = (com.github.retrooper.packetevents.util.Quaternion4f) q.orElseThrow().getValue();
                check(right.getX() == p.rqx() && right.getY() == p.rqy()
                    && right.getZ() == p.rqz() && right.getW() == p.rqw(), "serialized right rotation matches compiled geometry");
            }
        }
        Path path = Path.of("build/native-evidence/backgrounds.json");
        var backgrounds = JsonParser.parseString(Files.readString(path)).getAsJsonArray();
        backgrounds.addAll(backgroundFixtures(prepared, sent, client.eye.getPitch()));
        Files.writeString(path, new Gson().toJson(backgrounds));
        renderer.close(client.player);
    }
    private static Object value(List<EntityData<?>> data, int id) {
        return data.stream().filter(d -> d.getIndex() == id).findFirst().orElseThrow().getValue();
    }
    static void serialize(PacketWrapper<?> packet) {
        Object buffer = PacketEvents.getAPI().getNettyManager().getByteBufAllocationOperator().buffer();
        packet.setClientVersion(ServerVersion.V_26_3.toClientVersion());
        packet.setServerVersion(ServerVersion.V_26_3);
        packet.setBuffer(buffer);
        try {
            packet.write();
            if (ByteBufHelper.readableBytes(buffer) < 1) throw new AssertionError("empty wire packet");
            packet.read();
            if (ByteBufHelper.readableBytes(buffer) != 0) throw new AssertionError("unconsumed wire payload");
        } finally { ByteBufHelper.release(buffer); packet.setBuffer(null); }
    }

    /** Experience bar hidden by a creative-told client while the camera rig shows a menu. */
    private static void clientHud() throws Exception {
        Client client = new Client();
        List<PacketWrapper<?>> packets = new ArrayList<>();
        ClientHud hud = new ClientHud((p, packet) -> { serialize(packet); packets.add(packet); });
        check(!hud.creative(client.id), "players without a menu are not creative-told");
        hud.begin(client.player, true);
        check(hud.creative(client.id) && packets.size() == 1
            && packets.getFirst() instanceof WrapperPlayServerChangeGameState change
            && change.getReason() == WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE && change.getValue() == 1f,
            "a survival player's client alone is told creative, which draws no experience bar");
        hud.end(client.player);
        check(!hud.creative(client.id) && packets.size() == 2
            && ((WrapperPlayServerChangeGameState) packets.get(1)).getValue() == 0f && client.abilityUpdates == 1,
            "closing sends the real game mode and the server's abilities again");
        hud.end(client.player);
        check(packets.size() == 2 && client.abilityUpdates == 1, "a closed HUD is not restored twice");
        client.mode = org.bukkit.GameMode.ADVENTURE;
        hud.begin(client.player, true);
        hud.end(client.player);
        check(packets.size() == 4 && ((WrapperPlayServerChangeGameState) packets.get(3)).getValue() == 2f,
            "adventure players get adventure back");
        for (org.bukkit.GameMode mode : List.of(org.bukkit.GameMode.CREATIVE, org.bukkit.GameMode.SPECTATOR)) {
            client.mode = mode;
            hud.begin(client.player, true);
            check(!hud.creative(client.id) && packets.size() == 4,
                mode + " players already have no experience bar and are left alone");
            hud.end(client.player);
        }
        client.mode = org.bukkit.GameMode.SURVIVAL;
        hud.begin(client.player, false);
        check(!hud.creative(client.id) && packets.size() == 4, "hide-experience-bar: false sends no game mode");
        hud.begin(client.player, true);
        hud.forget(client.id);
        check(!hud.creative(client.id), "quitting forgets the HUD state");
        ClientHud broken = new ClientHud((p, packet) -> { throw new IllegalStateException("send failed"); });
        rejects(() -> broken.begin(client.player, true), "game mode send failures are visible");
        check(!broken.creative(client.id), "a failed open clears the experience mask");
        for (var mode : org.bukkit.GameMode.values())
            serialize(ClientHud.gameMode(mode));
        hud.begin(client.player, true);
        client.online = false;
        int sent = packets.size();
        hud.end(client.player);
        check(packets.size() == sent && !hud.creative(client.id), "disconnect discards the HUD without sending packets");
        client.online = true;

        Component cross = ClientHud.CROSSHAIR_TEXT;
        Component bar = Component.text("HUD ").append(cross).append(Component.text("100"));
        Component stripped = ClientHud.withoutCrosshair(bar);
        check(PlainTextComponentSerializer.plainText().serialize(stripped).equals("HUD 100")
            && stripped.children().getFirst().font().equals(ClientHud.CROSSHAIR_FONT),
            "the crosshair text goes, its style and the rest of the action bar stay");
        Component nested = Component.text().font(ClientHud.CROSSHAIR_FONT)
            .append(Component.text(ClientHud.CROSSHAIR)).append(Component.text("x").font(Key.key("minecraft", "default"))).build();
        check(PlainTextComponentSerializer.plainText().serialize(ClientHud.withoutCrosshair(nested)).equals("x"),
            "text inheriting the crosshair font goes too; a child with another font stays");
        Component plain = Component.text("a").append(Component.text("\uE000").font(Key.key("other", "font")));
        check(ClientHud.withoutCrosshair(plain) == plain, "action bars without the crosshair font are left as they are");
    }

    /** Boss bars, sidebar, title and action bar hidden while a menu is open and given back after it; chat is not touched. */
    private static void hudMask() throws Exception {
        Object user = new Object();
        List<PacketWrapper<?>> sent = new ArrayList<>();
        List<Runnable> later = new ArrayList<>();
        List<Long> delays = new ArrayList<>();
        var time = new java.util.concurrent.atomic.AtomicLong(1_000_000_000L);
        var pending = new ArrayDeque<Runnable>();
        Object delayedUser = new Object();
        HudMask mask = new HudMask(new HudMask.Wire() {
            public void send(Object u, PacketWrapper<?> packet) { check(u == user, "sends go to the masked user"); serialize(packet); sent.add(packet); }
            public void run(Object u, Runnable task) { if (u == delayedUser) pending.add(task); else task.run(); }
            public void later(Runnable task, long ticks) { later.add(task); delays.add(ticks); }
            public long nanoTime() { return time.get(); }
        });
        var original = new com.github.retrooper.packetevents.resources.ResourceLocation("example:first");
        var replacement = new com.github.retrooper.packetevents.resources.ResourceLocation("example:next");
        var marker = new com.github.retrooper.packetevents.resources.ResourceLocation(ResourceNamespace.id("menu_depth"));
        check(mask.effects(user, List.of(original)).equals(List.of(original)), "no effect outside menu");
        mask.markDepth(user, true);
        mask.markDepth(user, true);
        check(sent.size() == 1 && sent.getFirst() instanceof WrapperPlayServerPostEffects begin
            && begin.getPostEffects().equals(List.of(original, marker)), "opening appends one transient marker");
        check(mask.effects(user, List.of(marker)).equals(List.of(marker)), "a server marker is not duplicated");
        check(mask.effects(user, List.of()).equals(List.of(marker)), "clearing other effects keeps the menu marker");
        check(mask.effects(user, List.of(replacement)).equals(List.of(replacement, marker)),
            "other plugins can replace their effects while the menu is open");
        mask.markDepth(user, false);
        mask.markDepth(user, false);
        check(sent.size() == 2 && sent.getLast() instanceof WrapperPlayServerPostEffects end
            && end.getPostEffects().equals(List.of(replacement)), "closing restores the newest list exactly once");
        sent.clear();
        mask.markDepth(delayedUser, true);
        mask.markDepth(delayedUser, false);
        while (!pending.isEmpty()) pending.remove().run();
        check(sent.isEmpty(), "closing before the event loop runs sends no transient effect");
        mask.markDepth(delayedUser, true);
        mask.forget(delayedUser);
        while (!pending.isEmpty()) pending.remove().run();
        check(sent.isEmpty(), "a disconnected user receives no queued marker");
        java.util.function.LongConsumer ticks = n -> time.addAndGet(n * 50_000_000L);
        UUID barId = UUID.randomUUID();
        var add = new WrapperPlayServerBossBar(barId, WrapperPlayServerBossBar.Action.ADD);
        add.setTitle(Component.text("Boss"));
        add.setHealth(1f);
        add.setColor(net.kyori.adventure.bossbar.BossBar.Color.RED);
        add.setOverlay(net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS);
        add.setFlags(EnumSet.of(net.kyori.adventure.bossbar.BossBar.Flag.DARKEN_SCREEN));
        check(!mask.bossBar(user, add) && !mask.display(user, 1, "side") && !mask.display(user, 0, "list")
            && !mask.display(user, 2, "below") && mask.showsSidebar(user),
            "without a menu boss bars and display slots pass and are mirrored");
        var health = new WrapperPlayServerBossBar(barId, WrapperPlayServerBossBar.Action.UPDATE_HEALTH);
        health.setHealth(.25f);
        mask.bossBar(user, health);
        mask.times(user, 5, 40, 10);
        mask.subtitle(user, Component.text("sub"));
        check(!mask.title(user, Component.text("Big")), "titles pass without a menu");
        check(!mask.hidden(user), "nothing is hidden without a menu");

        mask.hide(user, true);
        check(mask.hidden(user), "a menu hides the HUD");
        check(sent.size() == 4 && sent.get(0) instanceof WrapperPlayServerBossBar remove
                && remove.getAction() == WrapperPlayServerBossBar.Action.REMOVE && remove.getUUID().equals(barId)
                && sent.get(1) instanceof WrapperPlayServerDisplayScoreboard clear && clear.getPosition() == 1
                && clear.getScoreName().isEmpty()
                && sent.get(2) instanceof WrapperPlayServerClearTitles titles && !titles.getReset()
                && sent.get(3) instanceof WrapperPlayServerActionBar empty
                && PlainTextComponentSerializer.plainText().serialize(empty.getActionBarText()).isEmpty(),
            "opening removes the boss bar, empties the sidebar only, clears the title keeping its times and the action bar");
        mask.hide(user, true);
        check(sent.size() == 4, "hiding twice sends nothing more");

        var restyle = new WrapperPlayServerBossBar(barId, WrapperPlayServerBossBar.Action.UPDATE_STYLE);
        restyle.setColor(net.kyori.adventure.bossbar.BossBar.Color.BLUE);
        restyle.setOverlay(net.kyori.adventure.bossbar.BossBar.Overlay.NOTCHED_10);
        UUID gone = UUID.randomUUID();
        var addGone = new WrapperPlayServerBossBar(gone, WrapperPlayServerBossBar.Action.ADD);
        addGone.setTitle(Component.text("gone"));
        addGone.setColor(net.kyori.adventure.bossbar.BossBar.Color.WHITE);
        addGone.setOverlay(net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS);
        addGone.setFlags(EnumSet.noneOf(net.kyori.adventure.bossbar.BossBar.Flag.class));
        check(mask.bossBar(user, restyle) && mask.bossBar(user, addGone)
                && mask.bossBar(user, new WrapperPlayServerBossBar(gone, WrapperPlayServerBossBar.Action.REMOVE))
                && mask.display(user, 7, "team") && !mask.display(user, 0, "list2") && mask.display(user, 1, ""),
            "while hidden boss bar and sidebar packets only update the mirror; other slots pass");
        mask.objectiveRemoved(user, "team");
        check(!mask.showsSidebar(user), "a removed objective leaves its display slots");
        mask.display(user, 1, "side2");
        ticks.accept(10);
        mask.actionBar(user, Component.text("old"));

        sent.clear();
        mask.show(user);
        check(!mask.hidden(user), "closing shows the HUD again");
        var restored = sent.stream().filter(WrapperPlayServerBossBar.class::isInstance).map(WrapperPlayServerBossBar.class::cast).toList();
        check(restored.size() == 1 && restored.getFirst().getAction() == WrapperPlayServerBossBar.Action.ADD
                && restored.getFirst().getUUID().equals(barId) && restored.getFirst().getHealth() == .25f
                && restored.getFirst().getColor() == net.kyori.adventure.bossbar.BossBar.Color.BLUE
                && restored.getFirst().getOverlay() == net.kyori.adventure.bossbar.BossBar.Overlay.NOTCHED_10
                && restored.getFirst().getFlags().equals(EnumSet.of(net.kyori.adventure.bossbar.BossBar.Flag.DARKEN_SCREEN))
                && PlainTextComponentSerializer.plainText().serialize(restored.getFirst().getTitle()).equals("Boss"),
            "the boss bar comes back as last updated; one added and removed meanwhile does not");
        check(sent.stream().filter(WrapperPlayServerDisplayScoreboard.class::isInstance).map(WrapperPlayServerDisplayScoreboard.class::cast)
                .map(d -> d.getPosition() + "=" + d.getScoreName()).toList().equals(List.of("1=side2")),
            "the sidebar comes back with the objective last shown in it");
        var times = sent.stream().filter(WrapperPlayServerSetTitleTimes.class::isInstance).map(WrapperPlayServerSetTitleTimes.class::cast).toList();
        int timesAt = sent.indexOf(times.getFirst()), subAt = -1, titleAt = -1;
        for (int i = 0; i < sent.size(); i++) {
            if (sent.get(i) instanceof WrapperPlayServerSetTitleSubtitle) subAt = i;
            if (sent.get(i) instanceof WrapperPlayServerSetTitleText) titleAt = i;
        }
        check(times.size() == 1 && times.getFirst().getFadeInTicks() == 0
                && times.getFirst().getStayTicks() + times.getFirst().getFadeOutTicks() == 45
                && times.getFirst().getFadeOutTicks() == 10 && timesAt < subAt && subAt < titleAt,
            "the running title comes back faded in, for the 45 of its 55 ticks still left, after its subtitle");
        check(later.size() == 1 && delays.getFirst() == 45 + HudMask.TIMES_MARGIN, "its real times are due once it has gone");
        var bar = sent.stream().filter(WrapperPlayServerActionBar.class::isInstance).map(WrapperPlayServerActionBar.class::cast).toList();
        check(bar.size() == 1 && PlainTextComponentSerializer.plainText().serialize(bar.getFirst().getActionBarText())
                .equals("old" + ClientHud.CROSSHAIR), "a fresh action bar comes back with the HUD crosshair");
        sent.clear();
        later.getFirst().run();
        check(sent.size() == 1 && sent.getFirst() instanceof WrapperPlayServerSetTitleTimes real
                && real.getFadeInTicks() == 5 && real.getStayTicks() == 40 && real.getFadeOutTicks() == 10,
            "the real fade times are sent back once the restored title has gone");
        mask.show(user);
        check(sent.size() == 1, "showing twice sends nothing");

        mask.hide(user, false);
        sent.clear();
        mask.title(user, Component.text("late"));
        mask.times(user, 1, 2, 3);
        ticks.accept(3 * 20 + 1);
        mask.actionBar(user, Component.text("stale"));
        ticks.accept(41);
        mask.show(user);
        check(sent.stream().noneMatch(p -> p instanceof WrapperPlayServerSetTitleText || p instanceof WrapperPlayServerActionBar),
            "a title over and an action bar gone stale while hidden do not come back; without the crosshair nothing is sent for it");
        sent.clear();
        later.clear();
        mask.hide(user, false);
        mask.title(user, Component.text("t2"));
        mask.show(user);
        check(later.size() == 1, "a title sent while hidden comes back too");
        mask.title(user, Component.text("newer"));
        sent.clear();
        later.getFirst().run();
        check(sent.isEmpty(), "a newer title keeps its own times");

        mask.hide(user, true);
        mask.show(user);
        mask.hide(user, true);
        check(mask.hidden(user), "reopening right after closing hides again");
        mask.forget(user);
        check(!mask.hidden(user) && !mask.showsSidebar(user), "a closed connection forgets the mirror");
        int before = sent.size();
        mask.show(user);
        check(sent.size() == before, "showing a forgotten connection sends nothing");
    }

    private static void clientInventory() throws Exception {
        Client client = new Client();
        List<PacketWrapper<?>> packets = new ArrayList<>();
        ClientInventory inventory = new ClientInventory((p, packet) -> { serialize(packet); packets.add(packet); });
        check(!inventory.masked(client.id), "players without a menu skip inventory decoding");
        inventory.begin(client.player);
        check(packets.size() == 1 && packets.getFirst() instanceof WrapperPlayServerWindowItems,
            "opening sends exactly one player-inventory packet and no game mode, rotation or ability packets");
        var items = (WrapperPlayServerWindowItems) packets.getFirst();
        check(items.getWindowId() == 0 && items.getItems().size() == ClientInventory.SLOTS
            && items.getCarriedItem().map(com.github.retrooper.packetevents.protocol.item.ItemStack::isEmpty).orElse(true),
            "the whole 46-slot player inventory is replaced and nothing is carried");
        for (int slot = 0; slot < ClientInventory.SLOTS; slot++) {
            var item = items.getItems().get(slot);
            boolean held = slot >= ClientInventory.HOTBAR && slot < ClientInventory.OFFHAND;
            check(held ? !item.isEmpty() && item.getComponent(ComponentTypes.ITEM_MODEL)
                    .map(model -> model.getModelLocation().toString().equals("minecraft:air")).orElse(false)
                    && item.getComponent(ComponentTypes.TOOLTIP_DISPLAY).map(t -> t.isHideTooltip()).orElse(false)
                : item.isEmpty(), "slot " + slot + (held ? " holds the invisible non-empty item, so no arm is drawn"
                    : " is empty, including armor and offhand"));
        }
        check(inventory.masked(client.id), "open menus mask later inventory updates");
        rejects(() -> inventory.begin(client.player), "a second mask before cleanup is refused");
        inventory.end(client.player);
        check(!inventory.masked(client.id) && client.inventoryUpdates == 1 && packets.size() == 1,
            "closing resyncs the real inventory once through the server, sending nothing itself");
        inventory.end(client.player);
        check(client.inventoryUpdates == 1, "a closed mask does not resync again");
        ClientInventory broken = new ClientInventory((p, packet) -> { throw new IllegalStateException("send failed"); });
        rejects(() -> broken.begin(client.player), "mask send failures are visible");
        check(!broken.masked(client.id), "a failed mask leaves no state");
        inventory.begin(client.player);
        client.online = false;
        inventory.end(client.player);
        check(client.inventoryUpdates == 1 && !inventory.masked(client.id),
            "disconnect cleanup forgets the mask without writing to the client");
        client.online = true;
        inventory.begin(client.player);
        inventory.forget(client.id);
        check(!inventory.masked(client.id), "quit forgets masks");
    }

    private static void lookDown() throws Exception {
        Client client = new Client();
        client.eye.setYaw(37);
        client.eye.setPitch(-20);
        Path dir = Files.createTempDirectory(root, "look-down-");
        var calibration = new Calibration.Store(dir.resolve("calibration.properties"));
        calibration.save(client.id, MAPPING);
        var cache = new MenuCache(dir.resolve("compiled.json.gz"));
        var downYaml = new YamlConfiguration();
        downYaml.loadFromString("""
            format: 4
            id: down
            look-down: true
            pages:
              down:
                elements:
                  gem: {item: 'minecraft:diamond', size: [30, 30], at: [100, 80]}
                  stone: {block: 'minecraft:stone', size: [30, 30], at: [200, 80], turn: [20, 30, 0]}
                  label: {text: down, at: [226, 150]}
            """);
        var downPages = new LinkedHashMap<>(demo());
        downPages.putAll(Layouts.parse("down", downYaml));
        cache.save(MenuCache.compile(downPages, calibration.all(), 2));
        var preferences = new RenderPreferences(dir.resolve("render-modes.properties"));
        Owner owner = new Owner();
        Host host = new Host();
        host.lookAllowed = true;
        List<PacketWrapper<?>> packets = new ArrayList<>();
        var renderer = displays((p, packet) -> { serialize(packet); packets.add(packet); });
        var engine = new MenuEngine(owner.plugin, host, renderer, calibration, cache, cache.read(), preferences);
        var handle = engine.open(owner.plugin, client.player, "down", Map.of(), a -> {}, c -> {});
        var prepared = cache.read().prepared(MAPPING, "down", RenderMode.COMPATIBLE, true);
        check(host.looks.equals(List.of(true)), "compatible look-down page requests the downward view");
        var plainDemo = cache.read().prepared(MAPPING, "down", RenderMode.COMPATIBLE, false);
        int model = 0;
        while (!Set.of("item", "block").contains(prepared.get(model).visual().kind())) model++;
        var sentScale = (com.github.retrooper.packetevents.util.Vector3f) packets.stream()
            .filter(WrapperPlayServerEntityMetadata.class::isInstance).map(WrapperPlayServerEntityMetadata.class::cast)
            .skip(model).findFirst().orElseThrow().getEntityMetadata().stream()
            .filter(d -> d.getIndex() == 12).findFirst().orElseThrow().getValue();
        check(sentScale.getZ() == prepared.get(model).sz() && prepared.equals(plainDemo),
            "looked-down models are the same flattened sheets as on level pages");
        var sentMetadata = packets.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList();
        for (int i = 0; i < prepared.size(); i++) {
            var p = prepared.get(i);
            var origin = viewOrigin(sentMetadata.get(i), client.eye, true);
            near(origin.distance(expectedOrigin(p)), 0,
                "looked-down layer keeps its camera-relative pose around the 90 degree rider point");
        }
        var downCamera = packets.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance)
            .map(WrapperPlayServerSpawnEntity.class::cast).filter(spawn -> spawn.getEntityType() == EntityTypes.INTERACTION)
            .reduce((x, y) -> y).orElseThrow();
        check(downCamera.getPitch() == 90 && Math.abs(downCamera.getYaw() - client.eye.getYaw()) <= 1.41,
            "look-down points the camera rig straight down, keeping the viewer's yaw and never rotating the player");
        check(packets.stream().noneMatch(packet -> packet instanceof WrapperPlayServerPlayerRotation
                || packet instanceof WrapperPlayServerChangeGameState),
            "no rotation or game-mode packets reach the client");
        packets.clear();
        engine.tick();
        client.eye.setY(client.eye.getY() + 1);
        engine.tick();
        check(packets.isEmpty(), "a moved looked-down camera sends nothing: the client carries its riders");
        handle.open("coordinates");
        check(host.looks.getLast() == false, "pages without look-down request the original view");
        var levelMetadata = packets.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).findFirst().orElseThrow();
        var levelFirst = cache.read().prepared(MAPPING, "coordinates", RenderMode.COMPATIBLE).getFirst();
        near(viewOrigin(levelMetadata, client.eye, false).distance(expectedOrigin(levelFirst)), 0,
            "level pages keep the real camera pitch for the rider point");
        handle.back();
        check(host.looks.getLast(), "returning to a look-down page looks down again");
        engine.mode(client.player, RenderMode.ENHANCED);
        check(host.looks.getLast() == false, "enhanced mode never looks down");
        engine.mode(client.player, RenderMode.COMPATIBLE);
        check(host.looks.getLast(), "switching back to compatible restores the look-down page view");
        host.lookAllowed = false;
        packets.clear();
        handle.open("detail");
        var refused = packets.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).findFirst().orElseThrow();
        var detailFirst = cache.read().prepared(MAPPING, "detail", RenderMode.COMPATIBLE).getFirst();
        near(viewOrigin(refused, client.eye, false).distance(expectedOrigin(detailFirst)), 0,
            "a refused look-down renders at the real pitch");
        int ends = host.ends;
        engine.close(client.player);
        check(host.ends == ends + 1, "closing always runs the host restore path");
    }

    private static java.awt.image.BufferedImage image(int width, int height, int argb) {
        var image = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) image.setRGB(x, y, argb);
        return image;
    }
    private static com.github.retrooper.packetevents.protocol.item.ItemStack stack(WrapperPlayServerEntityMetadata metadata) {
        return (com.github.retrooper.packetevents.protocol.item.ItemStack) value(metadata.getEntityMetadata(), 23);
    }
    private static String model(com.github.retrooper.packetevents.protocol.item.ItemStack stack) {
        return stack.getComponent(ComponentTypes.ITEM_MODEL).map(m -> m.getModelLocation().toString()).orElse("");
    }
    private static int tint(com.github.retrooper.packetevents.protocol.item.ItemStack stack) {
        return stack.getComponent(ComponentTypes.CUSTOM_MODEL_DATA_LISTS).orElseThrow().getColors().getFirst().asRGB();
    }

    private static void images() throws Exception {
        Path dir = Files.createTempDirectory(root, "images-");
        Path layouts = Files.createDirectories(dir.resolve("layouts"));
        Path folder = Files.createDirectories(dir.resolve("images/mainmenu"));
        // Asymmetric: only the top-left pixel is red, so any mirror or flip is visible.
        var wide = image(31, 14, 0xFF2040C0);
        wide.setRGB(0, 0, 0xFFFF0000);
        ImageIO.write(wide, "png", folder.resolve("Wide Tab.png").toFile());
        ImageIO.write(image(20, 20, 0x80FFFFFF), "png", folder.resolve("square.png").toFile());
        // 2 x 3 tiles of 151 x 200 pixels: wider and taller than one 256-pixel glyph.
        var big = image(301, 600, 0xFF808080);
        big.setRGB(300, 599, 0xFFFF0000);
        ImageIO.write(big, "png", folder.resolve("big.png").toFile());
        check(ImageCatalog.scan(dir.resolve("missing")).all().isEmpty(), "a missing images folder is an empty catalog");
        var catalog = ImageCatalog.scan(dir.resolve("images"));
        check(catalog.all().size() == 3, "every PNG under images/ is catalogued");
        var wideImage = catalog.resolve("mainmenu/Wide Tab.png");
        check(wideImage.width() == 31 && wideImage.height() == 14 && wideImage.glyph() && wideImage.centred()
            && wideImage.characters().codePointCount(0, wideImage.characters().length()) == 2
            && wideImage.reference().equals("images/mainmenu/Wide Tab.png") && wideImage.model().isEmpty(),
            "every catalog PNG is a font glyph: its character plus the space completing its line");
        check(ImageCatalog.path("mainmenu/Wide Tab.png").matches("mainmenu/wide_tab_[0-9a-f]{8}")
            && ImageCatalog.path("mainmenu/square.png").equals("mainmenu/square")
            && !ImageCatalog.path("a/B.png").equals(ImageCatalog.path("a/b_.png")),
            "names needing changes become valid resource paths with a stable hash; valid names are kept");
        var bigImage = catalog.resolve("mainmenu/big.png");
        int[] tiles = ImageCatalog.tiles(301, 600);
        check(tiles[0] == 2 && tiles[1] == 3 && tiles[2] == 151 && tiles[3] == 200
            && bigImage.characters().codePoints().filter(c -> c < 0xF6000).count() == 6,
            "a picture over 256 pixels is split into equal tiles of at most 256");
        check(wideImage.characters().codePointAt(0) == 0xF4000 && bigImage.characters().codePointAt(0) == 0xF4001
            && catalog.resolve("mainmenu/square.png").characters().codePointAt(0) == 0xF4007,
            "a new registry preserves the sorted path and tile order of an existing pack");
        Path earlier = folder.resolve("0.png");
        ImageIO.write(big, "png", earlier.toFile());
        var inserted = ImageCatalog.scan(dir.resolve("images"));
        for (var old : catalog.all()) check(inserted.resolve(old.source()).characters().equals(old.characters()),
            "adding an earlier image does not invalidate compiled glyphs: " + old.source());
        String added = inserted.resolve("mainmenu/0.png").characters();
        Files.delete(earlier);
        Path replacement = folder.resolve("1.png");
        ImageIO.write(wide, "png", replacement.toFile());
        var removed = ImageCatalog.scan(dir.resolve("images"));
        check(removed.resolve("mainmenu/1.png").characters().codePointAt(0) == 0xF400E
            && removed.resolve(bigImage.source()).characters().equals(bigImage.characters()),
            "removed tiles stay reserved and unrelated glyphs stay in place");
        Files.delete(replacement);
        ImageIO.write(big, "png", earlier.toFile());
        check(ImageCatalog.scan(dir.resolve("images")).resolve("mainmenu/0.png").characters().equals(added),
            "a returning image recovers all of its tiles");
        Files.delete(earlier);
        var shared = dir.resolve("shared.properties");
        var first = new ImageCatalog.Codes(shared, 1, 2);
        var second = new ImageCatalog.Codes(shared, 1, 2);
        first.assign(List.of("a"));
        second.assign(List.of("b", "a"));
        check(second.get("a").equals(first.get("a")) && second.get("b") == 2,
            "a stale writer merges a peer's allocation under lock");
        rejects(() -> first.assign(List.of("c")), "glyph exhaustion never spills into the spacing range");
        check(new ImageCatalog.Codes(shared, 1, 2).all().equals(second.all()), "failed allocation leaves the table intact");
        Files.writeString(shared, "a=1\nb=1\n");
        rejects(() -> new ImageCatalog.Codes(shared, 1, 2), "duplicate glyphs cannot silently alias images");
        var bigGlyph = ImageCatalog.glyph(bigImage);
        check(!bigImage.centred() && bigGlyph.top() == 402 && bigGlyph.bottom() == 402 - 1200
            && bigGlyph.left() == -301 && bigGlyph.right() == 301,
            "three tile rows sit as high as the top bitmap's ascent allows (ascent <= height)");
        var diamond = catalog.resolve("minecraft:item/diamond");
        check(diamond.model().equals("lumamenu:image/vanilla/item/diamond") && diamond.texture().equals("minecraft:item/diamond")
            && diamond.file() == null && !diamond.glyph(), "vanilla item textures stay flat item models, referenced not copied");
        check(catalog.resolve("minecraft:block/stone").texture().equals("minecraft:block/stone"), "vanilla block textures too");
        rejects(() -> catalog.resolve("mainmenu/nope.png"), "unknown PNG paths are rejected at reload");
        rejects(() -> catalog.resolve("minecraft:gui/sprites/container/slot/shield"),
            "GUI-atlas sprites cannot be item models and are rejected");
        Files.writeString(layouts.resolve("pics.yml"), """
            format: 4
            id: pics
            area: [452, 180]
            pages:
              pics:
                elements:
                  wide: {image: 'mainmenu/Wide Tab.png', size: [62, 62], at: [100, 50], hint: 宽图, click: 'callback: wide'}
                  square: {image: mainmenu/square.png, size: [40, 20], tintable: true, color: '#FF0000', at: [200, 50]}
                  plain: {image: mainmenu/square.png, color: '#00FF00', at: [230, 50]}
                  dynamic: {image: '{icon}', size: [40, 40], at: [320, 50], click: 'callback: icon'}
                  big: {image: mainmenu/big.png, size: [30, 60], at: [400, 90]}
              vanilla:
                elements:
                  diamond: {image: 'minecraft:item/diamond', size: [16, 16], at: [260, 50]}
            """);
        var pages = Layouts.load(layouts);
        var page = pages.get("pics");
        Map<String, Layouts.Visual> visuals = new HashMap<>();
        for (var v : page.visuals()) visuals.put(v.id(), v);
        var w = visuals.get("wide");
        check(w.kind().equals("glyph") && w.itemModel().equals(wideImage.reference()) && w.source().isEmpty()
            && w.glyph().font().equals(ImageCatalog.FONT.asString()) && w.content().equals(wideImage.characters())
            && w.glyph().left() == -31 && w.glyph().right() == 31 && w.glyph().bottom() == -14 && w.glyph().top() == 14
            && Math.abs(w.width() - 62) < 1e-9 && Math.abs(w.height() - 62 * 14 / 31.0) < 1e-9,
            "a catalog image is a glyph spanning [-w, w] x [-h, h] text pixels that keeps its aspect in the box");
        var center = Transforms.center(w);
        check(Math.abs(center.x) < 1e-9 && Math.abs(center.y) < 1e-9 && Math.abs(Transforms.center(visuals.get("big")).y) > 1,
            "a centred picture sits on the display origin; a taller one is offset by its rectangle");
        var wideControl = page.controls().stream().filter(c -> c.id().equals("wide")).findFirst().orElseThrow();
        check(wideControl.box().width() == 62 && wideControl.box().height() == 28 && wideControl.actions().equals(List.of("callback: wide")),
            "the click area is the fitted image, not the whole box");
        var square = visuals.get("square");
        check(Math.abs(square.width() - 20) < 1e-9 && Math.abs(square.height() - 20) < 1e-9 && square.color() == 0xFF0000,
            "a square image in a wide box keeps its aspect; tintable applies the color");
        check(visuals.get("plain").color() == 0xFFFFFF && visuals.get("plain").width() == 16,
            "untinted images ignore color and default to a 16 box");
        var vanilla = pages.get("vanilla").visuals().getFirst();
        check(vanilla.kind().equals("image") && vanilla.itemModel().equals("lumamenu:image/vanilla/item/diamond"),
            "vanilla textures keep their flat item model");
        check(!page.lookDown() && pages.get("vanilla").lookDown(),
            "a page of catalog glyphs is TextDisplays only and stays level; vanilla textures look down");
        var dynamic = visuals.get("dynamic");
        check(dynamic.kind().equals("glyph") && dynamic.source().equals("{icon}") && dynamic.glyph() == ImageCatalog.UNIT
            && dynamic.width() == 40 && Math.abs(Transforms.center(dynamic).x) < 1e-9,
            "a variable image keeps its expression and the unit rectangle until shown");
        rejects(() -> Layouts.parse("test", yaml("format: 4\nid: test\npages:\n  test:\n    elements: {i: {image: '', at: [226, 90]}}"), catalog), "image needs a source");
        rejects(() -> Layouts.parse("test", yaml("format: 4\nid: test\npages:\n  test:\n    elements: {i: {rect: '#FFFFFF', at: [226, 90], tintable: true}}"), catalog),
            "tintable only on images");
        rejects(() -> Layouts.parse("test", yaml("format: 4\nid: test\npages:\n  test:\n    elements: {i: {image: mainmenu/square.png, at: [226, 90], atlas: {x: 0, y: 0}}}"), catalog),
            "unknown keys such as atlas are refused instead of silently showing the whole sheet");
        rejects(() -> Layouts.parse("test", yaml("format: 4\nid: test\nimage-render: glyph\npages:\n  test:\n    elements: {}"), catalog),
            "image-render is gone: every non-vanilla picture is a glyph");

        Client client = new Client();
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var renderer = displays((p, packet) -> { serialize(packet); sent.add(packet); });
        renderer.images(catalog);
        var prepared = DisplayRenderer.prepare(page, MAPPING);
        renderer.show(client.player, prepared, Map.of("icon", "mainmenu/Wide Tab.png"));
        var spawns = sent.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance)
            .map(WrapperPlayServerSpawnEntity.class::cast).toList();
        var metadata = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList();
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < prepared.size(); i++) index.put(prepared.get(i).visual().id(), i);
        java.util.function.Function<List<EntityData<?>>, String> plain = data ->
            net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize((Component) value(data, 23));
        check(index.values().stream().allMatch(i -> spawns.get(i).getEntityType() == EntityTypes.TEXT_DISPLAY),
            "catalog pictures are TextDisplays");
        var wideText = (Component) value(metadata.get(index.get("wide")).getEntityMetadata(), 23);
        check(plain.apply(metadata.get(index.get("wide")).getEntityMetadata()).equals(wideImage.characters())
            && ImageCatalog.FONT.equals(wideText.font()) && wideText.color().value() == 0xFFFFFF,
            "a fixed picture sends its characters in the image font, untinted");
        check(((Component) value(metadata.get(index.get("square")).getEntityMetadata(), 23)).color().value() == 0xFF0000,
            "tinted pictures color their text");
        int dynamicIndex = index.get("dynamic");
        var p = prepared.get(dynamicIndex);
        var scale = (com.github.retrooper.packetevents.util.Vector3f) value(metadata.get(dynamicIndex).getEntityMetadata(), 12);
        check(Math.abs(scale.getX() - p.sx() / 62) < 1e-6 && Math.abs(scale.getY() - p.sy() * 14 / 31 / 28) < 1e-6
            && plain.apply(metadata.get(dynamicIndex).getEntityMetadata()).equals(wideImage.characters()),
            "a variable picture is scaled from the unit rectangle to its own size, fitted into the box");
        sent.clear();
        renderer.updateText(client.player, Map.of("icon", "mainmenu/square.png"));
        var squareImage = catalog.resolve("mainmenu/square.png");
        var swapped = ((WrapperPlayServerEntityMetadata) sent.getFirst()).getEntityMetadata();
        var squareScale = (com.github.retrooper.packetevents.util.Vector3f) value(swapped, 12);
        check(sent.size() == 1 && Math.abs(squareScale.getX() - p.sx() / 40) < 1e-6 && Math.abs(squareScale.getY() - p.sy() / 40) < 1e-6
            && plain.apply(swapped).equals(squareImage.characters()),
            "changing the variable swaps the characters and scale with one metadata packet");
        sent.clear();
        renderer.updateText(client.player, Map.of("icon", "mainmenu/square.png"));
        check(sent.isEmpty(), "an unchanged source sends nothing");
        for (String none : List.of("mainmenu/nope.png", "mainmenu/big.png", "minecraft:item/diamond")) {
            renderer.updateText(client.player, Map.of("icon", "mainmenu/square.png"));
            sent.clear();
            renderer.updateText(client.player, Map.of("icon", none));
            check(plain.apply(((WrapperPlayServerEntityMetadata) sent.getFirst()).getEntityMetadata()).isEmpty(),
                "a variable picture shows nothing for " + none + " (unknown, not centred, or a vanilla texture)");
        }
        renderer.close(client.player);

        // Native replay (NativePlaneChecks): the real bitmap provider and renderer draw this glyph on its rectangle.
        Path evidence = Files.createDirectories(Path.of("build/native-evidence/glyph/assets/lumamenu/textures/font/image"));
        String widePath = ImageCatalog.path("mainmenu/Wide Tab.png");
        Files.createDirectories(evidence.resolve(widePath + ".png").getParent());
        Files.copy(wideImage.file(), evidence.resolve(widePath + ".png"), StandardCopyOption.REPLACE_EXISTING);
        JsonObject fixture = new JsonObject();
        fixture.add("glyph", new Gson().toJsonTree(w.glyph()));
        fixture.addProperty("text", GsonComponentSerializer.gson().serialize(wideText));
        fixture.addProperty("height", 2 * wideImage.height());
        fixture.addProperty("ascent", wideImage.height() - 2);
        fixture.addProperty("file", "lumamenu:font/image/" + widePath + ".png");
        JsonObject space = new JsonObject();
        space.addProperty("code", w.content().codePointAt(2));
        space.addProperty("advance", 1);
        fixture.add("space", space);
        Files.writeString(Path.of("build/native-evidence/glyph/image-glyph.json"), fixture.toString());

        Path zip = MenuResources.export(dir.resolve("export"), true, catalog, Set.of("lumamenu:image/vanilla/item/diamond"));
        try (ZipFile archive = new ZipFile(zip.toFile())) {
            var texture = ImageIO.read(archive.getInputStream(archive.getEntry("assets/lumamenu/textures/font/image/" + widePath + ".png")));
            check(texture.getWidth() == 31 && texture.getHeight() == 14 && texture.getRGB(0, 0) == 0xFFFF0000,
                "a one-tile font texture is the unpadded original");
            var bigTexture = ImageIO.read(archive.getInputStream(archive.getEntry("assets/lumamenu/textures/font/image/mainmenu/big.png")));
            check(bigTexture.getWidth() == 302 && bigTexture.getHeight() == 600 && bigTexture.getRGB(300, 599) == 0xFFFF0000
                && (bigTexture.getRGB(301, 0) >>> 24) == 0, "a tiled texture keeps its pixels and pads to whole tiles");
            var font = JsonParser.parseString(new String(archive.getInputStream(
                archive.getEntry("assets/lumamenu/font/images.json")).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            var providers = font.getAsJsonArray("providers");
            check(providers.get(0).getAsJsonObject().get("type").getAsString().equals("space"), "the line-completing spaces come first");
            JsonObject wideProvider = null;
            List<JsonObject> bigProviders = new ArrayList<>();
            boolean valid = true;
            for (var element : providers) {
                var provider = element.getAsJsonObject();
                if (!provider.has("file")) continue;
                valid &= provider.get("ascent").getAsInt() <= provider.get("height").getAsInt();
                if (provider.get("file").getAsString().equals("lumamenu:font/image/" + widePath + ".png")) wideProvider = provider;
                if (provider.get("file").getAsString().equals("lumamenu:font/image/mainmenu/big.png")) bigProviders.add(provider);
            }
            check(valid, "no bitmap's ascent exceeds its height (26.3 rejects the font otherwise)");
            check(wideProvider != null && wideProvider.get("height").getAsInt() == 28 && wideProvider.get("ascent").getAsInt() == 12
                && wideProvider.getAsJsonArray("chars").get(0).getAsString().codePointAt(0) == wideImage.characters().codePointAt(0),
                "each image is a bitmap twice its height with ascent height-2 on its own character");
            check(bigProviders.size() == 3 && bigProviders.stream().allMatch(b -> b.get("height").getAsInt() == 400
                    && b.getAsJsonArray("chars").size() == 3)
                && bigProviders.get(0).get("ascent").getAsInt() == 400 && bigProviders.get(1).get("ascent").getAsInt() == 0
                && bigProviders.get(2).get("ascent").getAsInt() == -400,
                "a tiled picture has one bitmap per tile row, each row lower by twice the tile height");
            int completion = providers.get(0).getAsJsonObject().getAsJsonObject("advances")
                .get(Character.toString(wideImage.characters().codePointAt(2))).getAsInt();
            check(2 * 31 + 1 + completion == 2 * 31 + 2, "the bitmap advance plus its space is 2 * width + 2, centring the glyph");
            check(archive.getEntry("assets/lumamenu/models/image/vanilla/item/diamond.json") != null
                && archive.getEntry("assets/lumamenu/models/image/vanilla/block/stone.json") == null
                && archive.getEntry("assets/lumamenu/models/image/mainmenu/square.json") == null,
                "flat models only for the vanilla textures pages use; catalog images have none");
            var model = JsonParser.parseString(new String(archive.getInputStream(
                archive.getEntry("assets/lumamenu/models/image/vanilla/item/diamond.json")).readAllBytes())).getAsJsonObject();
            Files.writeString(Path.of("build/native-evidence/image-model.json"), model.toString());
        }
        craftEngineImages();
    }

    /**
     * A CraftEngine resources folder beside the plugin: font images, an atlas cell, flat and 3D items, templates and
     * PNG paths.
     */
    private static void craftEngineImages() throws Exception {
        Path plugins = Files.createTempDirectory(root, "ce-plugins-");
        Path layouts = Files.createDirectories(plugins.resolve("LumaMenu/layouts"));
        Path pack = plugins.resolve("CraftEngine/resources/testpack");
        Path textures = Files.createDirectories(pack.resolve("resourcepack/assets/testns/textures/font"));
        Path itemTextures = Files.createDirectories(pack.resolve("resourcepack/assets/testns/textures/item"));
        Path models = Files.createDirectories(pack.resolve("resourcepack/assets/testns/models/item"));
        // 12x8 cell whose last two columns are transparent: the advance follows the visible 10 columns.
        var logo = image(12, 8, 0);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 10; x++) logo.setRGB(x, y, 0xFFFFFFFF);
        ImageIO.write(logo, "png", textures.resolve("logo.png").toFile());
        ImageIO.write(image(32, 32, 0xFF00FF00), "png", textures.resolve("sheet.png").toFile());
        ImageIO.write(image(16, 32, 0xFF0000FF), "png", itemTextures.resolve("knife.png").toFile());
        var gemTexture = image(16, 16, 0);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 12; x++) gemTexture.setRGB(x, y, 0xFFFFFFFF);
        ImageIO.write(gemTexture, "png", itemTextures.resolve("gem.png").toFile());
        ImageIO.write(image(16, 48, 0xFFFFFF00), "png", itemTextures.resolve("spark.png").toFile());
        Files.writeString(itemTextures.resolve("spark.png.mcmeta"), "{\"animation\": {\"frametime\": 2}}");
        ImageIO.write(image(300, 300, 0xFFFFFFFF), "png", itemTextures.resolve("huge.png").toFile());
        Files.writeString(models.resolve("wand.json"), "{\"parent\": \"minecraft:item/handheld\", \"textures\": {\"layer0\": \"testns:item/gem\"}}");
        Files.writeString(models.resolve("cube.json"), "{\"parent\": \"minecraft:block/block\", \"textures\": {\"all\": \"testns:item/gem\"},"
            + " \"elements\": [{\"from\": [0, 0, 0], \"to\": [16, 16, 16], \"faces\": {}}]}");
        Files.createDirectories(pack.resolve("configuration"));
        String items = """
            templates:
              testns:flat:
                material: paper
                model:
                  type: minecraft:model
                  path: 'testns:item/${name}'
                  generation:
                    parent: 'minecraft:item/generated'
                    textures: {layer0: 'testns:item/${name}'}
            items:
              testns:knife:
                material: paper
              testns:gem:
                template: testns:flat
                arguments: {name: gem}
              testns:spark:
                template: testns:flat
                arguments: {name: spark}
              testns:ruby:
                material: paper
                item_model: testns:red_gem
                model: {type: minecraft:model, path: 'testns:item/wand', tints: [{type: minecraft:constant, value: 16711680}]}
              testns:cube:
                material: paper
                model: {type: minecraft:model, path: 'testns:item/cube'}
              testns:two:
                material: paper
                model: {path: 'testns:item/two', generation: {parent: 'minecraft:item/generated', textures: {layer0: 'testns:item/gem', layer1: 'testns:item/knife'}}}
              testns:moving:
                material: paper
                model: {type: minecraft:select, property: minecraft:main_hand, cases: []}
            """;
        Files.writeString(pack.resolve("configuration/items.yml"), items);
        Files.writeString(pack.resolve("configuration/images.yml"), """
            images:
              testns:logo:
                height: 10
                ascent: 8
                font: testns:icons
                file: 'testns:font/logo.png'
                char: '\\ue100'
              testns:sheet:
                height: 16
                ascent: 12
                font: testns:icons
                file: 'testns:font/sheet.png'
                chars:
                  - '\\ue110\\ue111'
                  - '\\ue112\\ue113'
              testns:cell:
                ref: 'testns:sheet:1:0'
            """);
        var catalog = ImageCatalog.scan(plugins.resolve("LumaMenu/images"));
        var ce = catalog.craftEngine();
        var index = ce.items();
        check(index.model("testns:knife").equals("testns:knife") && index.model("testns:ruby").equals("testns:red_gem")
            && catalog.model("testns:ruby").equals("testns:red_gem") && catalog.model("minecraft:stone").equals("minecraft:stone"),
            "CE items draw their item_model, else their ID; other values stay client models");
        var gemSprite = index.sprite("testns:gem");
        check(gemSprite != null && gemSprite.texture().equals("testns:item/gem") && gemSprite.actual() == 12
            && gemSprite.color() == 0xFFFFFF && gemSprite.columns() == 1 && gemSprite.rows() == 1,
            "a templated generated item is flat: its layer0 texture, advancing its visible width");
        var rubySprite = index.sprite("testns:ruby");
        check(rubySprite != null && rubySprite == index.sprite("testns:red_gem") && rubySprite.texture().equals("testns:item/gem")
            && rubySprite.color() == 0xFF0000, "a handheld model chain is flat too; a constant tint colors it");
        var sparkSprite = index.sprite("testns:spark");
        check(sparkSprite != null && sparkSprite.width() == 16 && sparkSprite.height() == 16 && sparkSprite.rows() == 3,
            "an animated texture draws its first frame");
        check(index.sprite("testns:knife") == null && index.sprite("testns:cube") == null && index.sprite("testns:two") == null
            && index.sprite("testns:moving") == null,
            "items without a model, with elements, with two layers or selected by property are not flat");
        Path codesFile = plugins.resolve("LumaMenu/" + ImageCatalog.CODES);
        var codes = new java.util.Properties();
        try (var reader = Files.newBufferedReader(codesFile)) { codes.load(reader); }
        check(codes.stringPropertyNames().equals(Set.of("testns:item/gem", "testns:item/spark")),
            "every flat item texture gets a font character, kept beside images/");
        String gemCode = codes.getProperty("testns:item/gem");
        var logoGlyph = ce.glyph("craftengine:image/testns:logo");
        // Scale 10/8: drawn width 15, advance round(10*1.25)+1 = 14, so the line starts 1-7 = -6; top is 2+ascent.
        check(logoGlyph.font().equals("testns:icons") && logoGlyph.character().equals("\ue100")
            && logoGlyph.left() == -6 && logoGlyph.right() == 9 && logoGlyph.top() == 10 && logoGlyph.bottom() == 0,
            "CE font image geometry follows the 26.3 bitmap glyph and TextDisplay line placement");
        var cell = ce.glyph("craftengine:icon/testns:cell");
        check(cell.character().equals("\ue112") && cell.right() - cell.left() == 16 && cell.top() - cell.bottom() == 16,
            "an atlas ref picks its row/column character and one cell's size");
        rejects(() -> ce.glyph("craftengine:image/testns:sheet"), "a whole atlas must be picked through ref");
        rejects(() -> ce.glyph("craftengine:image/testns:none"), "unknown CE images are rejected");
        check(ce.item("craftengine:item/testns:knife").equals("testns:knife"), "CE items use their ID as item model");
        rejects(() -> ce.item("craftengine:item/testns:none"), "unknown CE items are rejected");
        var knife = catalog.resolve("craftengine:testpack/item/knife.png");
        check(knife.glyph() && knife.model().isEmpty() && knife.texture().equals("testns:item/knife")
            && knife.reference().equals("ce/testns/item/knife") && knife.width() == 16 && knife.height() == 32 && knife.file() != null,
            "CE PNG paths are glyphs referencing the pack's texture in place");
        check(catalog.resolve("craftengine:testpack/font/logo.png").glyph(), "any CE PNG, not only the item atlas, is a glyph");
        rejects(() -> catalog.resolve("craftengine:testpack/item/huge.png"), "CE PNGs over 256 pixels are rejected");
        Files.writeString(layouts.resolve("ce.yml"), """
            format: 4
            id: ce
            pages:
              glyphs:
                elements:
                  logo: {image: 'craftengine:image/testns:logo', size: [30, 30], at: [100, 50], click: 'callback: logo'}
                  cell: {image: 'craftengine:icon/testns:cell', size: [20, 20], tintable: true, color: '#FF0000', at: [150, 50]}
              items:
                elements:
                  knife: {image: 'craftengine:item/testns:knife', size: [20, 20], at: [100, 50]}
                  path: {image: 'craftengine:testpack/item/knife.png', size: [20, 20], at: [150, 50]}
                  gem: {image: 'craftengine:item/testns:gem', size: [20, 20], at: [200, 50]}
              flats:
                elements:
                  gem: {item: 'testns:gem', at: [100, 50], click: 'callback: gem'}
                  red: {item: 'testns:ruby', size: [20, 10], dim: true, at: [150, 50]}
              models:
                elements:
                  shelf: {item: 'minecraft:bookshelf', size: [8, 8], at: [50, 50], click: 'callback: shelf', hint: 主菜单}
                  big: {item: 'minecraft:stone', at: [120, 50]}
                  blade: {item: 'testns:knife', size: [20, 20], zoom: 2, at: [200, 50]}
                  old: {item: minecraft:chest, size: [12, 12], at: [300, 50]}
                  held: {item: 'minecraft:paper', model: '{held}', size: [20, 20], at: [380, 50]}
            """);
        var pages = Layouts.load(layouts, catalog);
        var glyphs = pages.get("glyphs");
        var logoVisual = glyphs.visuals().stream().filter(v -> v.id().equals("logo")).findFirst().orElseThrow();
        check(logoVisual.kind().equals("glyph") && logoVisual.content().equals("\ue100") && logoVisual.glyph().equals(logoGlyph)
            && Math.abs(logoVisual.width() - 30) < 1e-9 && Math.abs(logoVisual.height() - 20) < 1e-9 && logoVisual.color() == 0xFFFFFF,
            "CE font images become glyph visuals fitted into their box");
        check(!glyphs.lookDown(), "glyph-only pages are TextDisplays and stay level");
        var itemPage = pages.get("items");
        java.util.function.BiFunction<Layouts.Page, String, Layouts.Visual> find = (pg, id) -> pg.visuals().stream()
            .filter(v -> v.id().equals(id)).findFirst().orElseThrow();
        check(itemPage.lookDown() && find.apply(itemPage, "knife").kind().equals("item")
                && find.apply(itemPage, "knife").itemModel().equals("testns:knife") && find.apply(itemPage, "knife").source().equals("minecraft:paper")
                && find.apply(itemPage, "path").kind().equals("glyph") && find.apply(itemPage, "path").itemModel().equals("ce/testns/item/knife")
                && Math.abs(find.apply(itemPage, "path").width() - 10) < 1e-9
                && find.apply(itemPage, "gem").kind().equals("glyph") && find.apply(itemPage, "gem").itemModel().equals("ce/testns/item/gem"),
            "CE PNG paths and flat CE items are glyphs; other CE items stay ItemDisplays, so that page looks down");
        var flats = pages.get("flats");
        var gemVisual = find.apply(flats, "gem");
        var redVisual = find.apply(flats, "red");
        check(gemVisual.kind().equals("glyph") && gemVisual.content().equals(catalog.sprite("testns:gem").characters())
                && gemVisual.width() == 32 && gemVisual.height() == 32 && gemVisual.color() == 0xFFFFFF
                && flats.controls().stream().anyMatch(c -> c.id().equals("gem") && c.box().width() == 32),
            "a flat CE item is drawn as its texture's glyph, `size` units square (default 32) with its click area");
        check(redVisual.kind().equals("glyph") && redVisual.color() == 0xFF0000 && redVisual.dim()
                && redVisual.width() == 10 && redVisual.height() == 10 && !flats.lookDown(),
            "a tinted flat item keeps its tint and dim, fits its box, and a page of them stays level");
        var modelPage = pages.get("models");
        java.util.function.Function<String, Layouts.Visual> model = id -> find.apply(modelPage, id);
        check(model.apply("shelf").kind().equals("item") && model.apply("shelf").source().equals("minecraft:bookshelf")
                && model.apply("shelf").width() == 8 && model.apply("shelf").height() == 8 && model.apply("shelf").inventoryPose()
                && modelPage.controls().stream().anyMatch(c -> c.id().equals("shelf") && c.box().width() == 8 && c.box().height() == 8)
                && model.apply("big").width() == 32,
            "vanilla items are inventory-pose items `size` units square (default 32) with their click area");
        check(model.apply("blade").source().equals("minecraft:paper") && model.apply("blade").itemModel().equals("testns:knife")
                && model.apply("blade").width() == 40 && model.apply("old").source().equals("minecraft:chest")
                && model.apply("old").width() == 12,
            "other namespaces are CraftEngine items; bare names are vanilla items");
        check(model.apply("held").kind().equals("item") && DisplayRenderer.twinned(model.apply("held")),
            "a variable item compiles as an item with a glyph twin for flat values");
        rejects(() -> Layouts.parse("bad", yamlOf("format: 4\nid: bad\npages:\n  bad:\n    elements: {m: {item: 'testns:knife', color: '#FF0000'}}"), catalog),
            "CraftEngine items take no color");
        rejects(() -> Layouts.parse("bad", yamlOf("format: 4\nid: bad\npages:\n  bad:\n    elements: {m: {item: 'testns:Bad Name'}}"), catalog),
            "CraftEngine items need a valid namespace:id");
        rejects(() -> Layouts.parse("bad", yamlOf("format: 4\nid: bad\npages:\n  bad:\n    elements: {m: {item: 'testns:none', at: [226, 90]}}"), catalog),
            "unknown CraftEngine items are rejected at reload");
        Client client = new Client();
        List<PacketWrapper<?>> sent = new ArrayList<>();
        var renderer = displays((p, packet) -> { serialize(packet); sent.add(packet); });
        renderer.images(catalog);
        var prepared = DisplayRenderer.prepare(glyphs, MAPPING);
        renderer.show(client.player, prepared, Map.of());
        var spawns = sent.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance)
            .map(WrapperPlayServerSpawnEntity.class::cast).toList();
        var metadata = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList();
        int logoIndex = 0;
        while (!prepared.get(logoIndex).visual().id().equals("logo")) logoIndex++;
        check(spawns.get(logoIndex).getEntityType() == EntityTypes.TEXT_DISPLAY, "CE glyphs are TextDisplays");
        var text = (Component) value(metadata.get(logoIndex).getEntityMetadata(), 23);
        check(text instanceof TextComponent t && t.content().equals("\ue100")
            && text.font().asString().equals("testns:icons") && value(metadata.get(logoIndex).getEntityMetadata(), 25).equals(0),
            "glyph text uses the CE font and no background");
        renderer.close(client.player);

        // A variable item switches entity type with its value: the same entity ID is respawned.
        sent.clear();
        var modelPrepared = DisplayRenderer.prepare(modelPage, MAPPING);
        int held = 0;
        while (!modelPrepared.get(held).visual().id().equals("held")) held++;
        check(modelPrepared.get(held).icon() != null && Math.abs(modelPrepared.get(held).icon().depth() - modelPrepared.get(held).depth()) < 1e-9,
            "the twin glyph shares the item's depth slot");
        renderer.show(client.player, modelPrepared, Map.of("held", "testns:gem"));
        var heldSpawn = sent.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance)
            .map(WrapperPlayServerSpawnEntity.class::cast).toList().get(held);
        int heldId = heldSpawn.getEntityId();
        var heldData = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).toList().get(held).getEntityMetadata();
        check(heldSpawn.getEntityType() == EntityTypes.TEXT_DISPLAY
                && PlainTextComponentSerializer.plainText().serialize((Component) value(heldData, 23))
                    .equals(catalog.sprite("testns:gem").characters()),
            "a variable item naming a flat CE item shows its glyph");
        sent.clear();
        renderer.updateText(client.player, Map.of("held", "minecraft:stone"));
        check(sent.size() == 4 && sent.get(0) instanceof WrapperPlayServerDestroyEntities destroy
                && Arrays.equals(destroy.getEntityIds(), new int[]{heldId})
                && sent.get(1) instanceof WrapperPlayServerSpawnEntity respawn && respawn.getEntityId() == heldId
                && respawn.getEntityType() == EntityTypes.ITEM_DISPLAY
                && model(stack((WrapperPlayServerEntityMetadata) sent.get(2))).equals("minecraft:stone")
                && sent.get(3) instanceof WrapperPlayServerSetPassengers mount
                && Arrays.stream(mount.getPassengers()).anyMatch(id -> id == heldId),
            "a value drawn as an item respawns the same ID as an ItemDisplay and mounts it again");
        sent.clear();
        renderer.updateText(client.player, Map.of("held", "testns:knife"));
        check(sent.size() == 1 && model(stack((WrapperPlayServerEntityMetadata) sent.getFirst())).equals("testns:knife"),
            "a CE item ID that is not flat stays an item, drawing its client model");
        sent.clear();
        renderer.updateText(client.player, Map.of("held", "testns:ruby"));
        var back = sent.stream().filter(WrapperPlayServerSpawnEntity.class::isInstance)
            .map(WrapperPlayServerSpawnEntity.class::cast).findFirst().orElseThrow();
        var backData = sent.stream().filter(WrapperPlayServerEntityMetadata.class::isInstance)
            .map(WrapperPlayServerEntityMetadata.class::cast).findFirst().orElseThrow().getEntityMetadata();
        check(back.getEntityId() == heldId && back.getEntityType() == EntityTypes.TEXT_DISPLAY
                && ((Component) value(backData, 23)).color().value() == 0xFF0000,
            "switching back to a flat item respawns a TextDisplay with the item's tint");
        renderer.close(client.player);

        // Grid entry pictures and backgrounds from CE textures are glyphs; a vanilla entry keeps an item display.
        Path gridLayouts = Files.createTempDirectory(root, "cegrid-");
        Files.writeString(gridLayouts.resolve("cegrid.yml"), """
            format: 4
            id: cegrid
            collections: {list: {external: true}}
            entries:
              logo: {label: L, image: 'craftengine:image/testns:logo'}
            pages:
              cegrid:
                elements: {}
                grids:
                  g: {collection: list, items: [logo], slots: 1, columns: 1, at: [226, 90], step: [1, 1], size: [60, 20], background: 'craftengine:testpack/item/knife.png', icon-at: [-20, 0], icon-size: 14, text-x: -10}
            """);
        rejects(() -> Layouts.load(gridLayouts, catalog), "grid entries reject CE font glyph icons");
        Files.writeString(gridLayouts.resolve("cegrid.yml"), Files.readString(gridLayouts.resolve("cegrid.yml"))
            .replace("image: 'craftengine:image/testns:logo'", "image: 'craftengine:testpack/item/knife.png'"));
        var gridPage = Layouts.load(gridLayouts, catalog).get("cegrid");
        check(find.apply(gridPage, "g/0/image").kind().equals("glyph") && find.apply(gridPage, "g/0/base").kind().equals("glyph")
                && find.apply(gridPage, "g/0/item").kind().equals("item"),
            "grid pictures and backgrounds from CE textures are glyphs; item icons stay items with a twin");
        Files.writeString(gridLayouts.resolve("cegrid.yml"), Files.readString(gridLayouts.resolve("cegrid.yml"))
            .replace("image: 'craftengine:testpack/item/knife.png'", "image: 'minecraft:item/apple'"));
        check(find.apply(Layouts.load(gridLayouts, catalog).get("cegrid"), "g/0/image").kind().equals("image"),
            "a grid naming a vanilla texture keeps an image display for its pictures");

        Path zip = MenuResources.export(plugins.resolve("export"), true, catalog, Set.of());
        try (ZipFile archive = new ZipFile(zip.toFile())) {
            var providers = JsonParser.parseString(new String(archive.getInputStream(archive.getEntry("assets/lumamenu/font/images.json"))
                .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("providers");
            Map<String, JsonObject> byFile = new HashMap<>();
            for (var element : providers) if (element.getAsJsonObject().has("file"))
                byFile.put(element.getAsJsonObject().get("file").getAsString(), element.getAsJsonObject());
            var gem = byFile.get("testns:item/gem.png");
            var spark = byFile.get("testns:item/spark.png");
            String gemChar = Character.toString(Integer.parseInt(gemCode, 16));
            check(gem != null && gem.get("height").getAsInt() == 32 && gem.get("ascent").getAsInt() == 14
                    && gem.getAsJsonArray("chars").get(0).getAsString().equals(gemChar)
                    && archive.getEntry("assets/testns/textures/item/gem.png") == null,
                "a flat item's texture is referenced in place, twice its size, on its listed character");
            check(spark != null && spark.getAsJsonArray("chars").size() == 3
                    && spark.getAsJsonArray("chars").get(1).getAsString().equals("\0"),
                "an animated texture is a grid of frames whose first one carries the character");
            int completion = providers.get(0).getAsJsonObject().getAsJsonObject("advances")
                .get(Character.toString(catalog.sprite("testns:gem").characters().codePointAt(2))).getAsInt();
            check(2 * 12 + 1 + completion == 2 * 16 + 2, "a flat texture's space completes its line to 2 * width + 2");
        }
        // Append-only: a new flat item gets a new character; listed textures keep theirs.
        Files.writeString(pack.resolve("configuration/items.yml"), items
            + "  testns:amber:\n    template: testns:flat\n    arguments: {name: amber}\n");
        ImageIO.write(image(16, 16, 0xFFFFA000), "png", itemTextures.resolve("amber.png").toFile());
        ImageCatalog.scan(plugins.resolve("LumaMenu/images"));
        var after = new java.util.Properties();
        try (var reader = Files.newBufferedReader(codesFile)) { after.load(reader); }
        check(after.getProperty("testns:item/gem").equals(gemCode) && after.getProperty("testns:item/amber") != null
                && !after.getProperty("testns:item/amber").equals(gemCode)
                && !after.getProperty("testns:item/amber").equals(after.getProperty("testns:item/spark")),
            "item-glyphs.properties is append-only: old textures keep their character, new ones take a free one");

        // Native replay: the real 26.3 bitmap provider and TextDisplay renderer must draw the glyph on its rectangle.
        Path evidence = Path.of("build/native-evidence/glyph");
        Files.createDirectories(evidence.resolve("assets/testns/textures/font"));
        Files.copy(textures.resolve("logo.png"), evidence.resolve("assets/testns/textures/font/logo.png"),
            StandardCopyOption.REPLACE_EXISTING);
        JsonObject fixture = new JsonObject();
        fixture.add("glyph", new Gson().toJsonTree(logoGlyph));
        fixture.addProperty("text", GsonComponentSerializer.gson().serialize(text));
        fixture.addProperty("height", 10);
        fixture.addProperty("ascent", 8);
        fixture.addProperty("file", "testns:font/logo.png");
        Files.writeString(evidence.resolve("glyph.json"), fixture.toString());
    }

    private static void resources() throws Exception {
        Path evidence = Path.of("build/native-evidence");
        MenuResources.write(evidence.resolve("pack"), true);
        MenuResources.write(evidence.resolve("crosshair-pack"), true, true, true, ImageCatalog.EMPTY, List.of());
        for (String ns : List.of("minecraft", "lumamenu")) {
            ResourceNamespace.configure(ns);
            Path scoped = MenuResources.export(evidence.resolve("blur-" + ns), true, false, true, true,
                ImageCatalog.EMPTY, List.of(), true);
            try (ZipFile archive = new ZipFile(scoped.toFile())) {
                String prefix = "assets/" + ns + "/";
                String path = ns.equals("minecraft") ? "lumamenu/" : "";
                check(archive.getEntry(prefix + "post_effect/" + path + "menu_depth.json") != null,
                    "the client can resolve the packet's depth effect in " + ns);
                for (String file : List.of("assets/minecraft/post_effect/blur.json", prefix + "post_effect/" + path + "menu_depth.json")) {
                    String json = new String(archive.getInputStream(archive.getEntry(file)).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    var passes = JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("passes");
                    check(passes.size() == (file.endsWith("blur.json") ? 7 : 2), "expected pass count for " + file);
                    for (var pass : passes) {
                        String id = pass.getAsJsonObject().get("fragment_shader").getAsString();
                        if (id.equals("minecraft:post/box_blur")) continue;
                        check(id.startsWith(ns + ":" + path) && archive.getEntry(prefix + "shaders/" + id.split(":")[1] + ".fsh") != null,
                            "all scoped shader references resolve: " + id);
                    }
                }
            }
        }
        Path zip = MenuResources.export(root.resolve("export"), true);
        try (ZipFile archive = new ZipFile(zip.toFile())) {
            check(archive.getEntry("pack.mcmeta") != null && archive.getEntry("assets/lumamenu/items/target.json") != null
                && archive.getEntry("assets/lumamenu/font/hit.json") != null, "export contains usable pack assets");
            var hitFont = JsonParser.parseString(new String(archive.getInputStream(
                archive.getEntry("assets/lumamenu/font/hit.json")).readAllBytes())).getAsJsonObject().getAsJsonArray("providers");
            var debugFont = JsonParser.parseString(new String(archive.getInputStream(
                archive.getEntry("assets/lumamenu/font/hit_debug.json")).readAllBytes())).getAsJsonObject().getAsJsonArray("providers");
            int baseCount = debugFont.size() - 1;
            check(hitFont.size() == baseCount + (HitSurface.HIT_WIDTHS.length - 1) * 81
                && debugFont.get(baseCount).getAsJsonObject().get("type").getAsString().equals("space"),
                "debug font covers every base hit glyph plus the step back");
            for (int i = 0; i < baseCount; i++) {
                var a = hitFont.get(i).getAsJsonObject().deepCopy(); var b = debugFont.get(i).getAsJsonObject().deepCopy();
                String debugTexture = b.remove("file").getAsString();
                a.remove("file");
                int hitCode = a.remove("chars").getAsJsonArray().get(0).getAsString().codePointAt(0);
                int debugCode = b.remove("chars").getAsJsonArray().get(0).getAsString().codePointAt(0);
                check(a.equals(b) && debugCode == hitCode + 0x1000, "debug glyph has identical height/ascent " + i);
                var image = ImageIO.read(archive.getInputStream(archive.getEntry("assets/lumamenu/textures/"
                    + debugTexture.substring("lumamenu:".length()))));
                check(image.getRGB(0, image.getHeight() - 1) == MenuResources.DEBUG_ARGB, "debug texture is tintable and visible");
            }
            String wideInk = HitSurface.ink(3, 5, 150);
            check(HitSurface.inkWidth(wideInk) == 150 && wideInk.codePointCount(0, wideInk.length()) == 5
                && HitSurface.decodeTop(wideInk.codePointAt(0)) == 3
                && HitSurface.decodeHeight(wideInk.codePointAt(0)) == 5, "wide hit ink decomposes 150px into 5 glyphs");
            var wideImg = ImageIO.read(archive.getInputStream(archive.getEntry("assets/lumamenu/textures/generated/hit_5_w64.png")));
            check(wideImg.getWidth() == 64 && wideImg.getHeight() == 5 && wideImg.getRGB(62, 0) == 0x01000000,
                "wide hit texture sets alpha=1 at w-2 for advance=64");
            check(archive.getEntry("assets/lumamenu/items/plane.json") == null
                && archive.getEntry("assets/lumamenu/models/item/plane.json") == null,
                "planes are TextDisplay backgrounds, so no plane item model is exported");
            for (var entry : archive.stream().toList()) archive.getInputStream(entry).readAllBytes();
            String background = "assets/minecraft/textures/gui/inworld_menu_background.png";
            var overlay = ImageIO.read(archive.getInputStream(archive.getEntry(background)));
            check(overlay.getWidth() == 16 && overlay.getHeight() == 16, "native dimming overlay dimensions");
            for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++)
                if (overlay.getRGB(x, y) != 0) throw new AssertionError("opaque dimming pixel");
            checks++;
            check(archive.stream().noneMatch(e -> e.getName().startsWith("assets/minecraft/textures/gui/")
                && !e.getName().equals(background)
                && !e.getName().matches("assets/minecraft/textures/gui/sprites/dialog/warning_button(_disabled|_highlighted)?\\.png")),
                "only dedicated warning icons and previously approved background are overridden");
            check(archive.getEntry("assets/minecraft/shaders/core/gui.vsh") != null
                    && archive.getEntry("assets/minecraft/shaders/core/gui.fsh") == null,
                "hide-focus-outline (default) exports only gui.vsh, whose filter matches menu body outlines alone");
            check(archive.getEntry("assets/minecraft/shaders/core/position_tex_color.vsh") != null
                    && archive.getEntry("assets/minecraft/shaders/core/position_tex_color.fsh") == null,
                "escape-footer (default) exports only position_tex_color.vsh, whose filter matches the hidden footer button alone");
            for (String shader : List.of("item", "entity", "text", "position_color", "glint"))
                check(archive.getEntry("assets/minecraft/shaders/core/" + shader + ".vsh") != null,
                    "enhanced menu exports matching shader pipeline " + shader);
            JsonObject meta = JsonParser.parseString(new String(archive.getInputStream(archive.getEntry("pack.mcmeta"))
                .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject info = meta.getAsJsonObject("pack");
            check(info.get("pack_format").getAsInt() == 63
                && info.getAsJsonObject("supported_formats").get("min_inclusive").getAsInt() == 63
                && info.getAsJsonObject("supported_formats").get("max_inclusive").getAsInt() == 97
                && info.get("min_format").toString().equals("[63,0]") && info.get("max_format").toString().equals("[97,1]"),
                "the pack is for formats 63 (1.21.6) to 97.1 (26.3), in both the old and the new fields: " + info);
            Set<Integer> formats = new TreeSet<>();
            for (var element : meta.getAsJsonObject("overlays").getAsJsonArray("entries")) {
                JsonObject entry = element.getAsJsonObject();
                String directory = entry.get("directory").getAsString();
                int min = entry.getAsJsonObject("formats").get("min_inclusive").getAsInt();
                int max = entry.getAsJsonObject("formats").get("max_inclusive").getAsInt();
                check(entry.getAsJsonArray("min_format").get(0).getAsInt() == min
                    && entry.getAsJsonArray("max_format").get(0).getAsInt() == max, "overlay ranges agree: " + entry);
                for (int format = min; format <= max; format++) check(formats.add(format), "overlays do not overlap at " + format);
                for (String shader : List.of("entity.vsh", "entity.fsh", "glint.vsh", "position_color.vsh", "gui.vsh",
                        "position_tex_color.vsh"))
                    check(archive.getEntry(directory + "/assets/minecraft/shaders/core/" + shader) != null,
                        directory + " puts back or ports " + shader);
                check(archive.getEntry(directory + "/assets/minecraft/shaders/core/rendertype_text.vsh") != null
                    ^ archive.getEntry(directory + "/assets/minecraft/shaders/core/text.vsh") != null,
                    directory + " ports the text shader of its generation");
                String blur = new String(archive.getInputStream(archive.getEntry(directory
                    + "/assets/minecraft/post_effect/blur.json")).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                check(blur.contains("\"fragment_shader\":\"minecraft:post/blit\"")
                    && blur.contains(min < 69 ? "minecraft:post/blit\",\"fragment" : "minecraft:core/screenquad"),
                    directory + " replaces the menu blur with that generation's vanilla blit");
            }
            check(formats.equals(new TreeSet<>(java.util.stream.IntStream.range(63, 97).boxed().toList())),
                "overlays cover every older format once; 97 is the base: " + formats);
            for (String suffix : List.of("", "_disabled", "_highlighted")) {
                var icon = ImageIO.read(archive.getInputStream(archive.getEntry(
                    "assets/minecraft/textures/gui/sprites/dialog/warning_button" + suffix + ".png")));
                check(icon.getRGB(10, 10) == 0, "warning states are transparent");
            }
            check(archive.stream().noneMatch(e -> e.getName().contains("rgba") || e.getName().contains("xy_canvas")),
                "old RGBA renderer and baked bitmap menus are absent");
            var providers = JsonParser.parseString(new String(archive.getInputStream(
                archive.getEntry("assets/lumamenu/font/hit.json")).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("providers");
            Set<Integer> codes = new HashSet<>();
            for (var value : providers)
                codes.add(value.getAsJsonObject().getAsJsonArray("chars").get(0).getAsString().codePointAt(0));
            for (int height = 1; height <= 9; height++) for (int top = 0; top <= 8; top++)
                check(codes.contains(HitSurface.glyph(top, height)), "normal hit font retains each sub-row glyph");
            for (int top = -HitSurface.LIFT; top < 0; top++)
                check(codes.contains(HitSurface.liftGlyph(top)), "hit font has each lift glyph");
            check(codes.size() == 81 + HitSurface.LIFT + (HitSurface.HIT_WIDTHS.length - 1) * 81 && archive.stream().noneMatch(e ->
                    e.getName().endsWith(".ttf") || e.getName().contains("up_probe") || e.getName().contains("direct_hit")),
                "offset font assets are absent");
            for (int height = 1; height <= 9; height++) {
                var image = ImageIO.read(archive.getInputStream(archive.getEntry(
                    "assets/lumamenu/textures/generated/hit_" + height + ".png")));
                for (int y = 0; y < height; y++) if (image.getRGB(0, y) != 0) throw new AssertionError("visible hit glyph");
            }
            checks++;
        }
        byte[] previous = Files.readAllBytes(zip);
        MenuResources.export(root.resolve("export"), true);
        check(Arrays.equals(previous, Files.readAllBytes(zip)), "resource export is deterministic");
        MenuResources.export(root.resolve("export"), false);
        try (ZipFile archive = new ZipFile(zip.toFile())) {
            check(archive.stream().noneMatch(e -> e.getName().contains("warning_button")),
                "disabling hide-warning removes overrides rather than leaving stale textures");
        }
        MenuResources.export(root.resolve("export"), true, false, true, false, ImageCatalog.EMPTY, List.of());
        try (ZipFile archive = new ZipFile(zip.toFile())) {
            check(archive.stream().noneMatch(e -> e.getName().endsWith("assets/minecraft/shaders/core/position_tex_color.vsh"))
                    && archive.getEntry("assets/minecraft/shaders/core/gui.vsh") != null,
                "without escape-footer there is no hidden button, so the sprite shader stays vanilla");
        }
        MenuResources.export(root.resolve("export"), true, false, false, ImageCatalog.EMPTY, List.of());
        try (ZipFile archive = new ZipFile(zip.toFile())) {
            check(archive.stream().noneMatch(e -> e.getName().contains("assets/minecraft/shaders/core/gui.")),
                "hide-focus-outline off leaves the vanilla GUI shader, also in the older clients' overlays");
        }
        try (ZipFile archive = new ZipFile(zip.toFile())) {
            check(archive.getEntry("assets/minecraft/textures/gui/sprites/hud/crosshair.png") == null,
                "the vanilla crosshair is kept unless replace-crosshair is on");
            JsonObject font = JsonParser.parseString(new String(archive.getInputStream(
                archive.getEntry("assets/lumamenu/font/crosshair.json")).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            var providers = font.getAsJsonArray("providers");
            check(providers.size() == 1 && providers.get(0).getAsJsonObject().get("type").getAsString().equals("space")
                && providers.get(0).getAsJsonObject().getAsJsonObject("advances").entrySet().stream()
                    .allMatch(e -> e.getValue().getAsInt() == 0)
                && providers.get(0).getAsJsonObject().getAsJsonObject("advances").size() == 2,
                "without replace-crosshair the HUD crosshair is invisible and zero-wide");
            String shader = new String(archive.getInputStream(archive.getEntry("assets/minecraft/shaders/core/text.vsh")).readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
            int color = ClientHud.CROSSHAIR_COLOR;
            check(shader.contains("ivec3(" + (color >> 16) + ", " + (color >> 8 & 255) + ", " + (color & 255) + ")")
                && shader.contains("ivec3(" + (color >> 16) / 4 + ", " + (color >> 8 & 255) / 4 + ", " + (color & 255) / 4 + ")"),
                "the GUI text shader recognises the crosshair colour and its shadow");
        }
        MenuResources.export(root.resolve("export"), true, true, true, ImageCatalog.EMPTY, List.of());
        try (ZipFile archive = new ZipFile(zip.toFile())) {
            var hidden = ImageIO.read(archive.getInputStream(archive.getEntry("assets/minecraft/textures/gui/sprites/hud/crosshair.png")));
            boolean clear = hidden.getWidth() == 15 && hidden.getHeight() == 15;
            for (int y = 0; y < 15; y++) for (int x = 0; x < 15; x++) clear &= hidden.getRGB(x, y) >>> 24 == 0;
            check(clear, "replace-crosshair makes the vanilla crosshair a transparent 15x15 sprite");
            String font = new String(archive.getInputStream(archive.getEntry("assets/lumamenu/font/crosshair.json")).readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
            check(font.contains("lumamenu:crosshair/glyph.png") && font.contains("-13"),
                "the replaced font has the 15x15 glyph and steps back its 13 advance (plus ends at column 11)");
            var glyph = ImageIO.read(archive.getInputStream(archive.getEntry("assets/lumamenu/textures/crosshair/glyph.png")));
            check(glyph.getWidth() == 15 && glyph.getHeight() == 15 && glyph.getRGB(7, 3) == 0xD9EBEBEB
                && glyph.getRGB(3, 7) == 0xD9EBEBEB && glyph.getRGB(11, 7) == 0xD9EBEBEB && glyph.getRGB(7, 2) == 0
                && glyph.getRGB(6, 6) == 0, "the glyph is the vanilla 9x9 plus at (3, 3), light grey at 85%, no rim");
        }
        MenuResources.export(root.resolve("export"), true);
    }

    private static String identifier(ClickEvent event) { return ((ClickEvent.Payload.Custom) event.payload()).key().value(); }
    private record Styled(TextComponent text, String font) {}
    private static void flatten(Component component, String inherited, List<Styled> result) {
        String font = component.font() != null ? component.font().value() : inherited;
        if (component instanceof TextComponent text) result.add(new Styled(text, font));
        component.children().forEach(c -> flatten(c, font, result));
    }
    private static String clickAt(Component body, int px, int py) {
        List<Styled> all = new ArrayList<>();
        flatten(body, null, all);
        int x = 0, y = 0;
        for (Styled styled : all) {
            var component = styled.text();
            for (int code : component.content().codePoints().toArray()) {
                if (code == '\n') { x = 0; y += 9; }
                else if ("space".equals(styled.font())) x += code - 0xE000 - 1024;
                else if ("hit_debug".equals(styled.font())) x += code == 0xF2FFF ? -1 : 2;
                else if ("hit".equals(styled.font())) {
                    int top = HitSurface.decodeTop(code), height = HitSurface.decodeHeight(code), w = HitSurface.glyphWidth(code);
                    if (px >= x && px < x + w && py >= y + top && py < y + top + height && component.clickEvent() != null)
                        return identifier(component.clickEvent());
                    x += w;
                } else if ("chrome".equals(styled.font())) {
                    if (px >= x && px < x + 9 && py >= y && py < y + 9 && component.clickEvent() != null)
                        return identifier(component.clickEvent());
                    x += 9;
                } else if (styled.font() == null || "default".equals(styled.font())) {
                    int width = Math.round(TextLayout.advance(code, false));
                    if (px >= x && px < x + width && py >= y && py < y + 9 && component.clickEvent() != null)
                        return identifier(component.clickEvent());
                    x += width;
                }
            }
        }
        throw new AssertionError("no encoded click at " + px + "," + py);
    }
    private static boolean noClickAt(Component body, int px, int py) {
        try { clickAt(body, px, py); return false; }
        catch (AssertionError expected) { return true; }
    }
    /** Glyph-by-glyph rendering input: effective font, codepoint, click and hover per character. */
    private static List<String> glyphs(Component body) {
        List<Styled> all = new ArrayList<>();
        flatten(body, null, all);
        List<String> result = new ArrayList<>();
        for (Styled styled : all)
            for (int code : styled.text().content().codePoints().toArray())
            {
                boolean wide = "hit".equals(styled.font()) && code >= 0xF1200;
                int unit = wide ? HitSurface.glyph(HitSurface.decodeTop(code), HitSurface.decodeHeight(code)) : code;
                for (int n = wide ? HitSurface.glyphWidth(code) : 1; n > 0; n--)
                    result.add(code == '\n' ? "newline" : styled.font() + ":" + unit + ":" + (styled.text().clickEvent() == null ? ""
                    : identifier(styled.text().clickEvent())) + ":" + (styled.text().hoverEvent() == null ? ""
                    : GsonComponentSerializer.gson().serialize((Component) styled.text().hoverEvent().value())));
            }
        return result;
    }
    private static int nodes(Component component) {
        int count = 1;
        for (var child : component.children()) count += nodes(child);
        return count;
    }
    /** The pre-compaction body layout, kept only to prove the compact form renders identical glyphs. */
    private static Component legacyBind(List<HitSurface.Patch> patches, Map<Integer, ClickEvent> clicks,
                                        Map<Integer, String> tips, Set<Integer> allowed, int rows, int advance,
                                        HitSurface.Chrome chrome, ClickEvent exit) {
        var space = net.kyori.adventure.key.Key.key("lumamenu", "space");
        var body = Component.text();
        for (int row = 0; row < rows; row++) {
            for (var patch : patches) {
                if (patch.row() != row || !allowed.contains(patch.control())) continue;
                int code = patch.ink().codePointAt(0);
                String narrow = Character.toString(HitSurface.glyph(HitSurface.decodeTop(code), HitSurface.decodeHeight(code)))
                    .repeat(HitSurface.inkWidth(patch.ink()));
                Component area = Component.text(narrow).font(net.kyori.adventure.key.Key.key("lumamenu", "hit"))
                    .clickEvent(clicks.get(patch.control()));
                String tooltip = tips.get(patch.control());
                if (tooltip != null && !tooltip.isEmpty())
                    area = area.hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(TextLayout.tooltip(tooltip)));
                body.append(Component.text(patch.before()).font(space)).append(area)
                    .append(Component.text(patch.after()).font(space));
            }
            if (chrome != null && row == chrome.row())
                body.append(Component.text(chrome.before()).font(space))
                    .append(Component.text(HitSurface.CROSS).font(HitSurface.CHROME_FONT).clickEvent(exit)
                        .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Component.text("关闭"))))
                    .append(Component.text(chrome.after()).font(space));
            body.append(HitSurface.space(advance));
            if (row + 1 < rows) body.append(Component.newline());
        }
        return body.build();
    }
    private static void bodyCompaction() throws Exception {
        JsonObject sizes = new JsonObject();
        for (var page : demo().values()) {
            var actions = new ActionTokens.Page();
            Map<Integer, ClickEvent> clicks = new HashMap<>();
            Map<Integer, String> tips = new HashMap<>();
            Set<Integer> allowed = new HashSet<>();
            for (int i = 0; i < page.controls().size(); i++) {
                allowed.add(i);
                clicks.put(i, actions.bind(() -> {}));
                tips.put(i, page.controls().get(i).tooltip());
            }
            allowed.remove(0);
            ClickEvent exit = actions.bind(() -> {});
            for (boolean corner : new boolean[]{true, false}) {
                var patches = corner ? page.chrome().surface() : page.surface();
                var chrome = corner ? page.chrome() : null;
                var compact = HitSurface.bind(patches, clicks, tips, allowed, page.surfaceRows(), page.surfaceAdvance(), chrome, exit);
                var legacy = legacyBind(patches, clicks, tips, allowed, page.surfaceRows(), page.surfaceAdvance(), chrome, exit);
                check(glyphs(compact).equals(glyphs(legacy)),
                    "compact Dialog body renders the identical glyph/click/hover sequence: " + page.id() + " corner=" + corner);
                int before = GsonComponentSerializer.gson().serialize(legacy).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                int after = GsonComponentSerializer.gson().serialize(compact).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                check(nodes(compact) < nodes(legacy) && after < before,
                    "compact Dialog body has fewer components and bytes: " + page.id());
                if (corner) {
                    var entry = new JsonObject();
                    entry.addProperty("legacy_nodes", nodes(legacy));
                    entry.addProperty("compact_nodes", nodes(compact));
                    entry.addProperty("legacy_json_bytes", before);
                    entry.addProperty("compact_json_bytes", after);
                    sizes.add(page.id(), entry);
                }
            }
        }
        Files.writeString(Path.of("build/native-evidence/body-compaction.json"), sizes.toString());
        System.out.println("Dialog body compaction: " + sizes);
    }
    private static void packetDialogs() throws Exception {
        List<com.github.retrooper.packetevents.wrapper.PacketWrapper<?>> sent = new ArrayList<>();
        var dialogs = new PacketDialogs((id, packet) -> sent.add(packet));
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        List<Map<String, String>> submitted = new ArrayList<>();
        int[] cancelled = {0};
        dialogs.form(a, new MenuEngine.FormView("T", "OK", "Back", List.of(new MenuEngine.Input("pet-name", "Name", "", 16),
            new MenuEngine.Input("note", "Note", "x", 16))), submitted::add, () -> cancelled[0]++);
        var form = (com.github.retrooper.packetevents.protocol.dialog.MultiActionDialog)
            ((MenuDialogPacket) sent.getLast()).getDialog();
        var submit = (com.github.retrooper.packetevents.protocol.dialog.action.DynamicCustomAction)
            form.getActions().getFirst().getAction();
        check(submit.getId().getNamespace().equals("lumamenu") && submit.getId().getKey().startsWith("dialog/")
            && submit.getId().getKey().endsWith("/submit"), "form submit is a lumamenu dynamic custom action: " + submit.getId());
        var values = new com.github.retrooper.packetevents.protocol.nbt.NBTCompound();
        values.setTag("f0", new com.github.retrooper.packetevents.protocol.nbt.NBTString("Rex"));
        values.setTag("f1", new com.github.retrooper.packetevents.protocol.nbt.NBTString("good"));
        String path = submit.getId().getKey(), cancel = path.substring(0, path.length() - "submit".length()) + "cancel";
        check(!dialogs.click(a, "action/x/0", values), "menu actions are left to the engine");
        check(dialogs.click(b, path, values) && submitted.isEmpty(), "another player's click does not submit the form");
        check(dialogs.click(a, "dialog/other/submit", values) && submitted.isEmpty(), "a stale Dialog id is ignored");
        check(dialogs.click(a, path, values) && submitted.equals(List.of(Map.of("pet-name", "Rex", "note", "good"))),
            "submit maps input names back to layout keys: " + submitted);
        check(dialogs.click(a, path, values) && dialogs.click(a, cancel, values) && submitted.size() == 1
            && cancelled[0] == 0, "a shown form answers its first click only");
        dialogs.form(a, new MenuEngine.FormView("T", "OK", "Back", List.of()), submitted::add, () -> cancelled[0]++);
        String next = ((com.github.retrooper.packetevents.protocol.dialog.action.DynamicCustomAction)
            ((com.github.retrooper.packetevents.protocol.dialog.MultiActionDialog) ((MenuDialogPacket) sent.getLast())
                .getDialog()).getActions().getFirst().getAction()).getId().getKey();
        dialogs.hide(a);
        check(sent.getLast() instanceof com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerClearDialog
            && dialogs.click(a, next, values) && submitted.size() == 1, "hiding drops the pending form");
        List<MenuEngine.PresetChoice> chosen = new ArrayList<>();
        dialogs.presets(a, new MenuEngine.PresetView(List.of("one", "two"), true), chosen::add);
        var list = (com.github.retrooper.packetevents.protocol.dialog.MultiActionDialog)
            ((MenuDialogPacket) sent.getLast()).getDialog();
        check(list.getActions().size() == 7 && list.getColumns() == 3, "two presets with use/rename/delete plus add");
        String delete = ((com.github.retrooper.packetevents.protocol.chat.clickevent.CustomClickEvent)
            ((com.github.retrooper.packetevents.protocol.dialog.action.StaticAction) list.getActions().get(5).getAction())
                .getClickEvent()).getId().getKey();
        check(dialogs.click(a, delete, null) && chosen.equals(List.of(new MenuEngine.PresetChoice(MenuEngine.PresetAction.DELETE, 1))),
            "preset buttons carry their action and index: " + chosen);
        var menu = PacketDialogs.menu(Component.text("x"), ClickEvent.custom(Key.key("lumamenu", "action/n/0"),
            net.kyori.adventure.nbt.api.BinaryTagHolder.binaryTagHolder("{}")), 462, MenuEngine.Close.HIDDEN, false);
        check(menu instanceof com.github.retrooper.packetevents.protocol.dialog.NoticeDialog notice
            && notice.getAction().getButton().getWidth() == 1 && notice.getCommon().isCanCloseWithEscape(),
            "a hidden-footer menu is a notice whose 1-wide button only carries Esc");
    }
    private static void fixture(String name, List<Layouts.Control> controls) throws Exception {
        fixture(name, controls, 452, 180, 0, 0, HitSurface.ROWS, HitSurface.ADVANCE, HitSurface.BODY_WIDTH,
            HitSurface.compile(Layouts.resolve(controls)));
    }
    private static void fixture(Layouts.Page page) throws Exception {
        fixture(page.id(), page.controls(), page.surfaceWidth(), page.surfaceHeight(),
            page.surfaceOriginX(), page.surfaceOriginY(), page.surfaceRows(),
            page.surfaceAdvance(), page.bodyWidth(), page.surface(), page.chrome());
    }
    private static void fixture(String name, List<Layouts.Control> controls, int width, int height,
                                int originX, int originY, int rows, int advance, int bodyWidth,
                                List<HitSurface.Patch> surface) throws Exception {
        fixture(name, controls, width, height, originX, originY, rows, advance, bodyWidth, surface, null);
    }
    private static void fixture(String name, List<Layouts.Control> controls, int width, int height,
                                int originX, int originY, int rows, int advance, int bodyWidth,
                                List<HitSurface.Patch> surface, HitSurface.Chrome chrome) throws Exception {
        fixture(name, controls, width, height, originX, originY, rows, advance, bodyWidth, surface, chrome,
            Layouts.resolve(controls, width, height, originX, originY));
    }
    static void rotatedFixture(String name, Layouts.Page page, HitGeometry.Surface hit) throws Exception {
        fixture(name, page.controls(), page.surfaceWidth(), page.surfaceHeight(),
            page.surfaceOriginX(), page.surfaceOriginY(), page.surfaceRows(), page.surfaceAdvance(),
            page.bodyWidth(), hit.surface(), hit.chrome(), hit.regions());
    }
    private static void fixture(String name, List<Layouts.Control> controls, int width, int height,
                                int originX, int originY, int rows, int advance, int bodyWidth,
                                List<HitSurface.Patch> surface, HitSurface.Chrome chrome,
                                List<Layouts.Region> regions) throws Exception {
        // Rows above the canvas (reach-up) reach only players whose frame has room for them; with the legacy frame
        // the engine starts at the canvas, exactly as sent.
        int from = name.equals("calibration-close") ? 0 : HitSurface.firstRow(originY, Calibration.Frame.LEGACY);
        int chromeTop = originY + 9 * (chrome == null ? 0 : chrome.row()), sentTop = originY + 9 * from;
        JsonArray boxes = new JsonArray();
        JsonObject json0 = new JsonObject();
        ActionTokens.Page actions = new ActionTokens.Page();
        List<ClickEvent> clicks = controls.stream().map(c -> actions.bind(() -> {})).toList();
        Map<Integer, ClickEvent> clickMap = new HashMap<>();
        for (int i = 0; i < clicks.size(); i++) clickMap.put(i, clicks.get(i));
        for (Layouts.Region region : regions) {
            var box = region.box();
            if (box.y() < sentTop) continue;
            if (chrome != null && box.y() >= chromeTop && box.y() < chromeTop + 9
                && box.x() + box.width() > originX + width - 10) {
                int clippedWidth = originX + width - 10 - box.x();
                if (clippedWidth <= 0) continue;
                box = new Calibration.Box(box.x(), box.y(), clippedWidth, box.height());
            }
            ClickEvent click = clicks.get(region.control());
            JsonObject value = new JsonObject();
            value.addProperty("x", box.x()); value.addProperty("y", box.y());
            value.addProperty("width", box.width()); value.addProperty("height", box.height());
            value.addProperty("id", "lumamenu:" + identifier(click));
            boxes.add(value);
        }
        ClickEvent exit = actions.bind(() -> {});
        if (chrome != null) {
            JsonObject value = new JsonObject();
            value.addProperty("x", originX + width - 10); value.addProperty("y", chromeTop);
            value.addProperty("width", 9); value.addProperty("height", 9);
            value.addProperty("id", "lumamenu:" + identifier(exit));
            boxes.add(value);
        }
        if (chrome != null || name.equals("calibration-close")) {
            json0.addProperty("close", "lumamenu:" + identifier(exit));
        }
        JsonObject json = json0;
        Component body = name.equals("calibration-close")
            ? HitSurface.body(java.util.stream.IntStream.range(0, controls.size())
                .mapToObj(i -> new HitSurface.Hit(controls.get(i).box(), clicks.get(i), "")).toList(), exit)
            : sent(chrome == null ? surface : chrome.surface(), clickMap, from, rows, advance, chrome, exit, false, originY);
        // A smaller canvas is padded to the full frame, so the native check sees frame-relative rows.
        boolean padded = !name.equals("calibration-close")
            && (from > 0 || originY % 9 == 0 && originY / 9 + rows <= HitSurface.ROWS && rows < HitSurface.ROWS);
        json.add("body", JsonParser.parseString(GsonComponentSerializer.gson().serialize(body)));
        json.add("boxes", boxes);
        json.addProperty("width", width);
        json.addProperty("height", padded ? HitSurface.ROWS * 9 : height);
        json.addProperty("originX", originX);
        json.addProperty("originY", padded ? 0 : originY);
        json.addProperty("rows", padded ? HitSurface.ROWS : rows);
        json.addProperty("advance", advance);
        json.addProperty("bodyWidth", bodyWidth);
        Path dir = Path.of("build/native-evidence/fixtures");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name + ".json"), new Gson().toJson(json));
        // Debug twin: same callbacks must land on exactly the same native pixels with the tinted font.
        Component debugBody = name.equals("calibration-close")
            ? HitSurface.body(java.util.stream.IntStream.range(0, controls.size())
                .mapToObj(i -> new HitSurface.Hit(controls.get(i).box(), clicks.get(i), "")).toList(), exit, true)
            : sent(chrome == null ? surface : chrome.surface(), clickMap, from, rows, advance, chrome, exit, true, originY);
        json.add("body", JsonParser.parseString(GsonComponentSerializer.gson().serialize(debugBody)));
        Files.writeString(dir.resolve(name + "-debug.json"), new Gson().toJson(json));
    }

    private static Component sent(List<HitSurface.Patch> surface, Map<Integer, ClickEvent> clicks, int from, int rows,
                                  int advance, HitSurface.Chrome chrome, ClickEvent exit, boolean debug, int originY) {
        if (from > 0) return HitSurface.frame(HitSurface.bind(surface, clicks, Map.of(), clicks.keySet(), from, rows,
            advance, chrome, exit, debug), originY, from, rows, advance, false, Calibration.Frame.LEGACY);
        return framed(HitSurface.bind(surface, clicks, Map.of(), clicks.keySet(), rows, advance, chrome, exit, debug),
            originY, rows, advance);
    }
    private static Component framed(Component body, int originY, int rows, int advance) {
        return originY % 9 == 0 && originY / 9 + rows <= HitSurface.ROWS && rows < HitSurface.ROWS
            ? HitSurface.frame(body, originY, rows, advance, false) : body;
    }

    private static final class Client {
        final UUID id = UUID.randomUUID();
        UUID worldId = UUID.randomUUID();
        boolean online = true, permitted = true, op;
        int inventoryUpdates, abilityUpdates;
        org.bukkit.GameMode mode = org.bukkit.GameMode.SURVIVAL;
        org.bukkit.Location eye = new org.bukkit.Location(null, 10, 64, 20);
        org.bukkit.Input input;
        final World world = (World) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{World.class},
            (proxy, method, args) -> method.getName().equals("getUID") ? worldId : defaults(method.getReturnType()));
        final Player player = (Player) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{Player.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getWorld" -> world;
                case "getEyeLocation" -> eye.clone();
                case "getLocation" -> eye.clone();
                case "isOnline" -> online;
                case "hasPermission" -> permitted;
                case "isOp" -> op;
                case "getName" -> "Offline";
                case "getEntityId" -> 4321;
                case "getGameMode" -> mode;
                case "isFlying", "getAllowFlight" -> mode == org.bukkit.GameMode.CREATIVE || mode == org.bukkit.GameMode.SPECTATOR;
                case "getFlySpeed" -> .1f;
                case "getWalkSpeed" -> .2f;
                case "updateInventory" -> { inventoryUpdates++; yield null; }
                case "setFlySpeed" -> { abilityUpdates++; yield null; }
                case "getCurrentInput" -> input;
                default -> defaults(method.getReturnType());
            });
    }
    /** Client key state; letters F B L R J S (sneak) and P (sprint) mark pressed keys. */
    private static org.bukkit.Input keys(String pressed) {
        return (org.bukkit.Input) Proxy.newProxyInstance(MenuChecks.class.getClassLoader(), new Class[]{org.bukkit.Input.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "isForward" -> pressed.contains("F");
                case "isBackward" -> pressed.contains("B");
                case "isLeft" -> pressed.contains("L");
                case "isRight" -> pressed.contains("R");
                case "isJump" -> pressed.contains("J");
                case "isSneak" -> pressed.contains("S");
                case "isSprint" -> pressed.contains("P");
                default -> defaults(method.getReturnType());
            });
    }
    private static Object defaults(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
    private static final class Owner {
        boolean enabled = true;
        final Plugin plugin = (Plugin) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{Plugin.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "isEnabled" -> enabled;
                case "getName" -> "OfflineOwner";
                default -> defaults(method.getReturnType());
            });
    }
    private static final class Host implements MenuEngine.Host {
        final Map<UUID, Component> bodies = new HashMap<>();
        final Map<UUID, ClickEvent> exits = new HashMap<>();
        final Map<UUID, Integer> bodyWidths = new HashMap<>();
        final List<Throwable> errors = new ArrayList<>();
        int hides, begins, ends, clicks = 3;
        boolean corner = true, failShow, lookAllowed, escapeFooter;
        String notice = "";
        boolean zoom;
        public boolean zoom() { return zoom; }
        int pad = Calibration.PAD;
        boolean enhanced = true;
        public int dialogPad(UUID player) { return pad; }
        public boolean enhanced(UUID player) { return enhanced; }
        public String screenNotice() { return notice; }
        public int calibrationClicks() { return clicks; }
        final List<Boolean> looks = new ArrayList<>();
        public boolean cornerClose() { return corner; }
        public boolean escapeFooter() { return escapeFooter; }
        public void begin(Player player) { begins++; }
        public void end(Player player) { ends++; }
        int masks, unmasks;
        public void mask(Player player) { masks++; }
        public void unmask(Player player) { unmasks++; }
        public boolean look(Player player, boolean down) { looks.add(down); return down && lookAllowed; }
        Component body(UUID player) { return bodies.get(player); }
        public void requireMain() {}
        public void checkClient(Player player) {}
        final List<Boolean> corners = new ArrayList<>();
        final List<String> messages = new ArrayList<>(), commands = new ArrayList<>(), consoles = new ArrayList<>(),
            sounds = new ArrayList<>(), closedEvents = new ArrayList<>();
        final List<Runnable> scheduled = new ArrayList<>();
        final List<Boolean> escapes = new ArrayList<>();
        final List<MenuEngine.Close> closes = new ArrayList<>();
        final Map<UUID, String> titles = new HashMap<>();
        @Override public void show(Player player, Component body, ClickEvent exit, int bodyWidth, MenuEngine.Close close,
                                   boolean escape, Component title) {
            show(player, body, exit, bodyWidth, close, escape);
            titles.put(player.getUniqueId(), net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(title));
        }
        public void show(Player player, Component body, ClickEvent exit, int bodyWidth, MenuEngine.Close close, boolean escape) {
            if (failShow) throw new IllegalStateException("presentation failed");
            escapes.add(escape);
            corners.add(close == MenuEngine.Close.CORNER);
            closes.add(close);
            bodies.put(player.getUniqueId(), body);
            exits.put(player.getUniqueId(), exit);
            bodyWidths.put(player.getUniqueId(), bodyWidth);
        }
        public void hide(Player player) { hides++; bodies.remove(player.getUniqueId()); }
        public void message(Player player, String text) { messages.add(text); }
        /** Runs inside {@link #command}, e.g. a script opening another menu. */
        java.util.function.Consumer<String> onCommand = command -> {};
        public void command(Player player, String command) { commands.add(command); onCommand.accept(command); }
        java.util.function.Consumer<String> onConsole = command -> {};
        public void console(String command) { consoles.add(command); onConsole.accept(command); }
        final List<MenuEngine.PresetView> presetViews = new ArrayList<>();
        final List<Consumer<MenuEngine.PresetChoice>> presetChoices = new ArrayList<>();
        public void presets(Player player, MenuEngine.PresetView view, Consumer<MenuEngine.PresetChoice> chosen) {
            presetViews.add(view);
            presetChoices.add(chosen);
        }
        void choose(MenuEngine.PresetAction action, int index) {
            presetChoices.getLast().accept(new MenuEngine.PresetChoice(action, index));
        }
        public void sound(Player player, String sound) { sounds.add(sound); }
        public void sound(Player player, String sound, float volume, float pitch) { sounds.add(sound + "@" + volume + "@" + pitch); }
        /** Deterministic scheduler: {@link #runLater} fires everything pending, cancelled tasks never fire. */
        public Runnable later(Runnable task, long ticks) {
            boolean[] cancelled = {false};
            scheduled.add(() -> { if (!cancelled[0]) task.run(); });
            return () -> cancelled[0] = true;
        }
        void runLater() { var pending = List.copyOf(scheduled); scheduled.clear(); pending.forEach(Runnable::run); }
        final List<UUID> closedSessions = new ArrayList<>();
        public void closed(Player player, UUID session, String page, Plugin owner, LumaMenuApi.Reason reason) {
            closedSessions.add(session);
            closedEvents.add(page + ":" + reason);
        }
        public void failure(Throwable error) { errors.add(error); }
        /**
         * PlaceholderAPI stand-in scanning left to right like its CharsReplacer: each %…% pair is one candidate, a
         * known key is replaced, anything else (including an empty %%) is kept; untouched text means no placeholder.
         */
        final Map<String, String> papi = new HashMap<>();
        final Map<String, Object> skript = new HashMap<>();
        public String placeholders(Player player, String text) {
            StringBuilder result = new StringBuilder();
            int i = 0;
            while (i < text.length()) {
                int open = text.indexOf('%', i), close = open < 0 ? -1 : text.indexOf('%', open + 1);
                if (close < 0) { result.append(text, i, text.length()); break; }
                String key = text.substring(open + 1, close);
                result.append(text, i, open).append(papi.containsKey(key) ? papi.get(key) : "%" + key + "%");
                i = close + 1;
            }
            return result.toString().equals(text) ? null : result.toString();
        }
        public Object skript(String name) { return skript.get(name); }
        final List<String> calls = new ArrayList<>();
        final Map<String, List<Object>> lists = new HashMap<>();
        java.util.function.Consumer<Object[]> onCall = arguments -> {};
        public void skriptCall(String function, Object... arguments) {
            calls.add(function + Arrays.toString(Arrays.copyOfRange(arguments, 1, arguments.length)));
            onCall.accept(arguments);
        }
        public List<Object> skriptList(String name) { return lists.getOrDefault(name, List.of()); }
        public void skriptSet(String name, Object value) { if (value == null) skript.remove(name); else skript.put(name, value); }
        public String server() { return "testserver"; }
        /** Form Dialogs: {@link #submit} answers the latest, {@link #cancelForm} cancels it. */
        final List<MenuEngine.FormView> forms = new ArrayList<>();
        java.util.function.Consumer<Map<String, String>> submitted;
        Runnable cancelled;
        public void form(Player player, MenuEngine.FormView form, java.util.function.Consumer<Map<String, String>> submitted,
                         Runnable cancelled) {
            forms.add(form);
            this.submitted = submitted;
            this.cancelled = cancelled;
        }
        void submit(Map<String, String> values) { submitted.accept(values); }
        void cancelForm() { cancelled.run(); }
    }
    private static final class OfflineApi extends PacketEventsAPI<Object> {
        public boolean isLoaded() { return true; }
        public void init() {}
        public boolean isInitialized() { return true; }
        public boolean isTerminated() { return false; }
        public Object getPlugin() { return null; }
        public ServerManager getServerManager() { return () -> ServerVersion.V_26_3; }
        public com.github.retrooper.packetevents.manager.protocol.ProtocolManager getProtocolManager() { return null; }
        public com.github.retrooper.packetevents.manager.player.PlayerManager getPlayerManager() { return null; }
        public com.github.retrooper.packetevents.netty.NettyManager getNettyManager() {
            return new io.github.retrooper.packetevents.impl.netty.NettyManagerImpl();
        }
        public com.github.retrooper.packetevents.injector.ChannelInjector getInjector() { return null; }
    }
}

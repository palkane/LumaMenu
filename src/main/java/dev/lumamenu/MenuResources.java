package dev.lumamenu;

import com.google.gson.Gson;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class MenuResources {
    /** Half-opaque white; the hit area's text color tints it, and menu visuals stay visible behind it. */
    static final int DEBUG_ARGB = 0x8CFFFFFF;
    static void write(Path pack, boolean hideWarning) throws IOException {
        write(pack, hideWarning, false, true, ImageCatalog.EMPTY, List.of());
    }
    /**
     * {@code usedModels}: item models the compiled pages reference, so vanilla image models are only written when used.
     * {@code replaceCrosshair}: see {@link #crosshairFont}. {@code hideFocusOutline}: the GUI color shader drops the
     * white focus outline of a menu Dialog body (see gui.vsh); other screens keep theirs. {@code hideFooterButton}
     * ({@code escape-footer}): the GUI sprite shader drops the hidden close footer's blank 1×20 button (see
     * position_tex_color.vsh); every other button keeps its sprite.
     */
    static void write(Path pack, boolean hideWarning, boolean replaceCrosshair, boolean hideFocusOutline,
                      ImageCatalog images, Collection<String> usedModels) throws IOException {
        write(pack, hideWarning, replaceCrosshair, hideFocusOutline, true, images, usedModels);
    }
    static void write(Path pack, boolean hideWarning, boolean replaceCrosshair, boolean hideFocusOutline,
                      boolean hideFooterButton, ImageCatalog images, Collection<String> usedModels) throws IOException {
        images.write(pack, usedModels);
        List<String> shaders = new ArrayList<>(List.of("minecraft/shaders/core/item.vsh", "minecraft/shaders/core/item.fsh",
                "minecraft/shaders/core/entity.vsh", "minecraft/shaders/core/entity.fsh",
                "minecraft/shaders/core/glint.vsh",
                "minecraft/shaders/core/text.vsh", "minecraft/shaders/core/position_color.vsh",
                "lumamenu/shaders/include/menu.glsl", "lumamenu/shaders/include/menu_light.glsl"));
        if (hideFocusOutline) shaders.add("minecraft/shaders/core/gui.vsh");
        if (hideFooterButton) shaders.add("minecraft/shaders/core/position_tex_color.vsh");
        copyShaders(pack, shaders);
        Map<String, Integer> advances = new LinkedHashMap<>();
        for (int delta = -1024; delta <= 1024; delta++) advances.put(HitSurface.move(delta), delta);
        json(pack, "assets/lumamenu/font/space.json", Map.of("providers",
            List.of(Map.of("type", "space", "advances", advances))));
        List<Object> providers = new ArrayList<>();
        for (int height = 1; height <= 9; height++) {
            String texture = "generated/hit_" + height + ".png";
            png(pack, "assets/lumamenu/textures/" + texture,
                new BufferedImage(1, height, BufferedImage.TYPE_INT_ARGB));
            for (int top = 0; top <= 8; top++)
                providers.add(Map.of("type", "bitmap", "file", "lumamenu:" + texture,
                    "height", height, "ascent", 1 - top,
                    "chars", List.of(Character.toString(HitSurface.glyph(top, height)))));
        }
        // Lift glyphs: from `top` (−10..−1) above a body's first hit row down to its first pixel; a bitmap's ascent may
        // not exceed its height, so they cannot stop higher (see HitSurface.lift).
        for (int top = -HitSurface.LIFT; top < 0; top++) {
            String texture = "generated/hit_lift_" + (1 - top) + ".png";
            png(pack, "assets/lumamenu/textures/" + texture, new BufferedImage(1, 1 - top, BufferedImage.TYPE_INT_ARGB));
            providers.add(Map.of("type", "bitmap", "file", "lumamenu:" + texture,
                "height", 1 - top, "ascent", 1 - top, "chars", List.of(Character.toString(HitSurface.liftGlyph(top)))));
        }
        // 二进制宽热区字形（2..64 px）：在 (w - 2, 0) 写入 alpha = 1 让原版 BitmapProvider 算出 advance = w，
        // 同时 text.fsh 在 color.a < 0.1 时丢弃像素，视觉零残留。
        for (int wi = 1; wi < HitSurface.HIT_WIDTHS.length; wi++) {
            int w = HitSurface.HIT_WIDTHS[wi];
            for (int height = 1; height <= 9; height++) {
                String texture = "generated/hit_" + height + "_w" + w + ".png";
                BufferedImage img = new BufferedImage(w, height, BufferedImage.TYPE_INT_ARGB);
                img.setRGB(w - 2, 0, 0x01000000);
                png(pack, "assets/lumamenu/textures/" + texture, img);
                for (int top = 0; top <= 8; top++)
                    providers.add(Map.of("type", "bitmap", "file", "lumamenu:" + texture,
                        "height", height, "ascent", 1 - top,
                        "chars", List.of(Character.toString(HitSurface.glyph(top, height, wi)))));
            }
        }
        json(pack, "assets/lumamenu/font/hit.json", Map.of("providers", providers));
        // Debug overlay: visible glyphs at the hit glyphs' heights and ascents, plus a -1 step (see HitSurface).
        List<Object> debugProviders = new ArrayList<>();
        for (int height = 1; height <= 9; height++) {
            String texture = "generated/hit_debug_" + height + ".png";
            BufferedImage visible = new BufferedImage(1, height, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < height; y++) visible.setRGB(0, y, DEBUG_ARGB);
            png(pack, "assets/lumamenu/textures/" + texture, visible);
            for (int top = 0; top <= 8; top++)
                debugProviders.add(Map.of("type", "bitmap", "file", "lumamenu:" + texture,
                    "height", height, "ascent", 1 - top,
                    "chars", List.of(Character.toString(HitSurface.debugGlyph(top, height)))));
        }
        for (int top = -HitSurface.LIFT; top < 0; top++) {
            String texture = "generated/hit_debug_lift_" + (1 - top) + ".png";
            BufferedImage visible = new BufferedImage(1, 1 - top, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < 1 - top; y++) visible.setRGB(0, y, DEBUG_ARGB);
            png(pack, "assets/lumamenu/textures/" + texture, visible);
            debugProviders.add(Map.of("type", "bitmap", "file", "lumamenu:" + texture,
                "height", 1 - top, "ascent", 1 - top,
                "chars", List.of(Character.toString(HitSurface.debugLiftGlyph(top)))));
        }
        debugProviders.add(Map.of("type", "space", "advances", Map.of(HitSurface.DEBUG_BACK, -1)));
        json(pack, "assets/lumamenu/font/hit_debug.json", Map.of("providers", debugProviders));
        BufferedImage cross = new BufferedImage(9, 9, BufferedImage.TYPE_INT_ARGB);
        for (int i = 1; i <= 7; i++) {
            cross.setRGB(i, i, 0xFFFFFFFF);
            cross.setRGB(8 - i, i, 0xFFFFFFFF);
        }
        png(pack, "assets/lumamenu/textures/generated/close.png", cross);
        json(pack, "assets/lumamenu/font/chrome.json", Map.of("providers",
            List.of(Map.of("type", "bitmap", "file", "lumamenu:generated/close.png",
                "height", 9, "ascent", 1, "chars", List.of(HitSurface.CROSS)))));
        crosshairFont(pack, replaceCrosshair);
        if (hideWarning)
            for (String state : List.of("", "_disabled", "_highlighted"))
                png(pack, "assets/minecraft/textures/gui/sprites/dialog/warning_button" + state + ".png",
                    new BufferedImage(20, 20, BufferedImage.TYPE_INT_ARGB));
        BufferedImage white = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) white.setRGB(x, y, 0xFFFFFFFF);
        png(pack, "assets/lumamenu/textures/white.png", white);
        write(pack, "assets/lumamenu/items/target.json", """
            {"model":{"type":"minecraft:model","model":"lumamenu:item/target"}}
            """);
        write(pack, "assets/lumamenu/models/item/target.json", """
            {"gui_light":"front","textures":{"white":"lumamenu:white"},
             "elements":[
              {"from":[7,0,8],"to":[9,16,8],"shade_direction_override":"up","light_emission":15,
               "faces":{"north":{"texture":"#white"},"south":{"texture":"#white"}}},
              {"from":[0,7,8],"to":[7,9,8],"shade_direction_override":"up","light_emission":15,
               "faces":{"north":{"texture":"#white"},"south":{"texture":"#white"}}},
              {"from":[9,7,8],"to":[16,9,8],"shade_direction_override":"up","light_emission":15,
               "faces":{"north":{"texture":"#white"},"south":{"texture":"#white"}}}]}
            """);
        overlays(pack, hideFocusOutline, hideFooterButton);
        write(pack, "assets/minecraft/post_effect/blur.json", """
            {"targets":{"swap":{}},"passes":[
              {"vertex_shader":"minecraft:core/screenquad","fragment_shader":"lumamenu:post/copy",
               "inputs":[{"sampler_name":"In","target":"minecraft:main","bilinear":false}],"output":"swap"},
              {"vertex_shader":"minecraft:core/screenquad","fragment_shader":"lumamenu:post/copy",
               "inputs":[{"sampler_name":"In","target":"swap","bilinear":false}],"output":"minecraft:main"}]}
            """);
        write(pack, "assets/lumamenu/shaders/post/copy.fsh", """
            #version 330
            #extension GL_ARB_separate_shader_objects : require
            uniform sampler2D InSampler;
            layout(location = 0) in vec2 texCoord;
            layout(location = 0) out vec4 fragColor;
            void main() { fragColor = texture(InSampler, texCoord); }
            """);
        png(pack, "assets/minecraft/textures/gui/inworld_menu_background.png",
            new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB));
    }

    /**
     * Older clients' part of the pack, one overlay per shader generation (resource-pack formats {@code min..max}). The
     * base directory is 26.3's, and an overlay can only add or replace files, so each overlay puts back that
     * generation's vanilla copy of every core shader the base replaces (its 26.3 version does not compile there) and
     * carries its own ports of the GUI-only effects: crosshair and screen-change notice in the text shader, the
     * Dialog body's focus outline (pad 0 before 1.21.11) and the hidden footer button. The enhanced-mode world
     * shaders stay 26.3-only ({@link ClientVersions}). {@code files}: core shader name → {@code /resourcepack/legacy}
     * path.
     */
    private record Overlay(String directory, int min, int max, Map<String, String> files, String gui,
                           String blurVertex) {}
    private static final List<Overlay> OVERLAYS = List.of(
        new Overlay("lumamenu_1_21_6", 63, 68, Map.of("entity.vsh", "1_21_6/entity.vsh", "entity.fsh", "1_21_6/entity.fsh",
            "glint.vsh", "1_21_6/glint.vsh", "position_color.vsh", "1_21_6/position_color.vsh",
            "rendertype_text.vsh", "1_21_6/rendertype_text.vsh"), "1_21_6", "minecraft:post/blit"),
        new Overlay("lumamenu_1_21_9", 69, 74, Map.of("entity.vsh", "1_21_9/entity.vsh", "entity.fsh", "1_21_9/entity.fsh",
            "glint.vsh", "1_21_9/glint.vsh", "position_color.vsh", "1_21_9/position_color.vsh",
            "rendertype_text.vsh", "1_21_9/rendertype_text.vsh"), "1_21_9", "minecraft:core/screenquad"),
        new Overlay("lumamenu_1_21_11", 75, 83, Map.of("entity.vsh", "1_21_9/entity.vsh", "entity.fsh", "1_21_9/entity.fsh",
            "glint.vsh", "1_21_9/glint.vsh", "position_color.vsh", "1_21_9/position_color.vsh",
            "rendertype_text.vsh", "1_21_9/rendertype_text.vsh"), "1_21_11", "minecraft:core/screenquad"),
        new Overlay("lumamenu_26_1", 84, 87, Map.of("entity.vsh", "26_1/entity.vsh", "entity.fsh", "26_1/entity.fsh",
            "item.vsh", "26_1/item.vsh", "item.fsh", "26_1/item.fsh", "glint.vsh", "1_21_9/glint.vsh",
            "position_color.vsh", "1_21_9/position_color.vsh", "rendertype_text.vsh", "26_1/rendertype_text.vsh"),
            "1_21_11", "minecraft:core/screenquad"),
        new Overlay("lumamenu_26_2", 88, 96, Map.of("entity.vsh", "26_2/entity.vsh", "entity.fsh", "26_1/entity.fsh",
            "item.vsh", "26_2/item.vsh", "item.fsh", "26_2/item.fsh", "glint.vsh", "1_21_9/glint.vsh",
            "position_color.vsh", "1_21_9/position_color.vsh", "text.vsh", "26_2/text.vsh"),
            "1_21_11", "minecraft:core/screenquad"));
    /** Oldest and newest resource-pack format this pack is for: 1.21.6 and 26.3. */
    static final int OLDEST_FORMAT = 63, NEWEST_FORMAT = 97;

    private static void overlays(Path pack, boolean hideFocusOutline, boolean hideFooterButton) throws IOException {
        List<Object> entries = new ArrayList<>();
        for (Overlay overlay : OVERLAYS) {
            Map<String, String> files = new LinkedHashMap<>(overlay.files());
            if (hideFocusOutline) files.put("gui.vsh", overlay.gui() + "/gui.vsh");
            if (hideFooterButton) files.put("position_tex_color.vsh", overlay.gui() + "/position_tex_color.vsh");
            for (var file : files.entrySet()) {
                String name = "/resourcepack/legacy/" + file.getValue();
                try (var input = MenuResources.class.getResourceAsStream(name)) {
                    if (input == null) throw new IOException(Messages.tr("menu-resources.001", name));
                    Path target = pack.resolve(overlay.directory() + "/assets/minecraft/shaders/core/" + file.getKey());
                    Files.createDirectories(target.getParent());
                    Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            // The menu's Dialog must not blur the world behind it: vanilla blit, a plain copy, instead of the blur.
            String pass = """
                {"vertex_shader":"%s","fragment_shader":"minecraft:post/blit",
                 "inputs":[{"sampler_name":"In","target":"%s","bilinear":false}],"output":"%s",
                 "uniforms":{"BlitConfig":[{"name":"ColorModulate","type":"vec4","value":[1.0,1.0,1.0,1.0]}]}}""";
            write(pack, overlay.directory() + "/assets/minecraft/post_effect/blur.json",
                "{\"targets\":{\"swap\":{}},\"passes\":[" + pass.formatted(overlay.blurVertex(), "minecraft:main", "swap")
                    + "," + pass.formatted(overlay.blurVertex(), "swap", "minecraft:main") + "]}");
            entries.add(Map.of("directory", overlay.directory(),
                "formats", Map.of("min_inclusive", overlay.min(), "max_inclusive", overlay.max()),
                "min_format", List.of(overlay.min(), 0), "max_format", List.of(overlay.max(), Integer.MAX_VALUE)));
        }
        // Clients before format 65 read pack_format/supported_formats, later ones min_format/max_format.
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("description", "LumaMenu - Dialog input and display entities");
        info.put("pack_format", OLDEST_FORMAT);
        info.put("supported_formats", Map.of("min_inclusive", OLDEST_FORMAT, "max_inclusive", NEWEST_FORMAT));
        info.put("min_format", List.of(OLDEST_FORMAT, 0));
        info.put("max_format", List.of(NEWEST_FORMAT, 1));
        json(pack, "pack.mcmeta", Map.of("pack", info, "overlays", Map.of("entries", entries)));
    }

    /** Crosshair glyph colour: light grey at 85% (text cannot invert the background like the vanilla sprite). */
    static final int CROSSHAIR_ARGB = 0xD9EBEBEB;
    /** The vanilla 9x9 plus at (3, 3) of a 15x15 sprite. */
    static BufferedImage crosshair() {
        BufferedImage image = new BufferedImage(15, 15, BufferedImage.TYPE_INT_ARGB);
        for (int i = 3; i <= 11; i++) {
            image.setRGB(i, 7, CROSSHAIR_ARGB);
            image.setRGB(7, i, CROSSHAIR_ARGB);
        }
        return image;
    }

    /**
     * {@code replace}: the vanilla crosshair sprite becomes transparent and {@code lumamenu:crosshair} is the visible
     * glyph, which a HUD plugin keeps in the action bar; the text shader centres it and the menu cuts it out while
     * open. Otherwise both characters are zero-width spaces and the vanilla crosshair is untouched.
     */
    private static void crosshairFont(Path pack, boolean replace) throws IOException {
        String glyphChar = ClientHud.CROSSHAIR.substring(0, 1), back = ClientHud.CROSSHAIR.substring(1);
        if (!replace) {
            json(pack, "assets/lumamenu/font/crosshair.json", Map.of("providers", List.of(Map.of("type", "space",
                "advances", Map.of(glyphChar, 0, back, 0)))));
            return;
        }
        BufferedImage glyph = crosshair();
        png(pack, "assets/lumamenu/textures/crosshair/glyph.png", glyph);
        json(pack, "assets/lumamenu/font/crosshair.json", Map.of("providers", List.of(
            Map.of("type", "bitmap", "file", "lumamenu:crosshair/glyph.png", "height", 15, "ascent", 11,
                "chars", List.of(glyphChar)),
            Map.of("type", "space", "advances", Map.of(back, -advance(glyph))))));
        png(pack, "assets/minecraft/textures/gui/sprites/hud/crosshair.png", new BufferedImage(15, 15, BufferedImage.TYPE_INT_ARGB));
    }

    /** A 26.3 bitmap glyph at scale 1 advances past its rightmost visible column plus one. */
    static int advance(BufferedImage glyph) {
        for (int x = glyph.getWidth() - 1; x >= 0; x--)
            for (int y = 0; y < glyph.getHeight(); y++)
                if (glyph.getRGB(x, y) >>> 24 != 0) return x + 2;
        return 1;
    }

    static Path export(Path directory, boolean hideWarning) throws IOException {
        return export(directory, hideWarning, false, true, ImageCatalog.EMPTY, List.of());
    }
    static Path export(Path directory, boolean hideWarning, ImageCatalog images, Collection<String> usedModels)
            throws IOException {
        return export(directory, hideWarning, false, true, images, usedModels);
    }
    static Path export(Path directory, boolean hideWarning, boolean replaceCrosshair, boolean hideFocusOutline,
                       ImageCatalog images, Collection<String> usedModels) throws IOException {
        return export(directory, hideWarning, replaceCrosshair, hideFocusOutline, true, images, usedModels);
    }
    static Path export(Path directory, boolean hideWarning, boolean replaceCrosshair, boolean hideFocusOutline,
                       boolean hideFooterButton, ImageCatalog images, Collection<String> usedModels) throws IOException {
        return export(directory, hideWarning, replaceCrosshair, hideFocusOutline, hideFooterButton, images, usedModels, false);
    }
    static Path export(Path directory, boolean hideWarning, boolean replaceCrosshair, boolean hideFocusOutline,
                       boolean hideFooterButton, ImageCatalog images, Collection<String> usedModels,
                       boolean backgroundBlur) throws IOException {
        return zip(directory, "lumamenu-26.3.zip", staging -> {
            write(staging, hideWarning, replaceCrosshair, hideFocusOutline, hideFooterButton, images, usedModels);
            // Only override the 26.3 base. Older overlays keep their own copy pass.
            if (backgroundBlur) copyShaders(staging, List.of("lumamenu/post_effect/menu_depth.json",
                "lumamenu/shaders/post/menu_depth.fsh", "lumamenu/shaders/post/menu_blur.fsh",
                "minecraft/post_effect/blur.json"));
        });
    }
    private static void copyShaders(Path pack, List<String> shaders) throws IOException {
        for (String shader : shaders) {
            String name = "assets/" + shader;
            try (var input = MenuResources.class.getResourceAsStream("/resourcepack/" + name)) {
                if (input == null) throw new IOException(Messages.tr("menu-resources.001", name));
                Path target = pack.resolve(name);
                Files.createDirectories(target.getParent());
                Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
    private interface Writer { void write(Path staging) throws IOException; }
    private static Path zip(Path directory, String name, Writer writer) throws IOException {
        Files.createDirectories(directory);
        Path staging = Files.createTempDirectory(directory, "pack-");
        Path temp = Files.createTempFile(directory, "pack-", ".tmp");
        Path result = directory.resolve(name);
        try {
            writer.write(staging);
            ResourceNamespace.relocate(staging);
            try (var zip = new ZipOutputStream(Files.newOutputStream(temp)); var paths = Files.walk(staging)) {
                for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                    ZipEntry entry = new ZipEntry(staging.relativize(path).toString().replace('\\', '/'));
                    entry.setTime(0);
                    zip.putNextEntry(entry);
                    Files.copy(path, zip);
                    zip.closeEntry();
                }
            }
            Calibration.atomicReplace(temp, result);
            return result;
        } finally {
            Files.deleteIfExists(temp);
            try (var paths = Files.walk(staging)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
    private static void png(Path root, String name, BufferedImage image) throws IOException {
        Path path = root.resolve(name);
        Files.createDirectories(path.getParent());
        if (!ImageIO.write(image, "png", path.toFile())) throw new IOException(Messages.tr("image-catalog.001"));
    }
    private static void json(Path root, String path, Object object) throws IOException {
        write(root, path, new Gson().toJson(object));
    }
    private static void write(Path root, String name, String text) throws IOException {
        Path path = root.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }
}

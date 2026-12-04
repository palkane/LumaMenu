package dev.lumamenu;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipFile;

/**
 * Builds item icons outside a server: {@code <plugin data folder> <client jar> [pack folder]}. Vanilla blocks are the
 * client's item models that have a blockstate of the same name; CraftEngine blocks come from the data folder's sibling
 * {@code CraftEngine/resources}. Writes the cache like the plugin and, optionally, the pack files ({@link BlockIcons#write}).
 */
public final class BlockIconsPreview {
    public static void main(String[] args) throws Exception {
        Path data = Path.of(args[0]), jar = Path.of(args[1]);
        List<String> vanilla = vanilla(jar);
        BlockIcons icons = new BlockIcons(data, "26.3", System.out::println);
        long start = System.nanoTime();
        BlockIcons.State state = icons.cached(jar, vanilla);
        System.out.println(state != null ? "cache hit in " + (System.nanoTime() - start) / 1_000_000 + " ms" : "cache miss");
        if (state == null) state = icons.generate(jar, vanilla);
        System.out.println(state.icons().size() + " icons, " + state.faces().size() + " faces, " + state.additions().size() + " atlas additions");
        if (args.length > 2) {
            Path pack = Path.of(args[2]);
            Files.createDirectories(pack);
            BlockIcons.write(pack, state);
        }
    }

    /** The client's item models, as {@code minecraft:<id>}. */
    static List<String> vanilla(Path jar) throws java.io.IOException {
        List<String> vanilla = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.startsWith("assets/minecraft/items/") && name.endsWith(".json")) {
                    String id = name.substring("assets/minecraft/items/".length(), name.length() - 5);
                    vanilla.add("minecraft:" + id);
                }
            }
        }
        return vanilla;
    }
}

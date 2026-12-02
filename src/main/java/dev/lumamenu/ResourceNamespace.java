package dev.lumamenu;

import net.kyori.adventure.key.Key;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Comparator;
import java.util.regex.Pattern;

/**
 * Where the exported pack puts this plugin's resources: {@code lumamenu:<path>} (default) or, with
 * {@code resource-namespace: minecraft}, {@code minecraft:lumamenu/<path>} so a merged pack needs no extra namespace.
 * Read once at enable; IDs held in static fields keep the mode the plugin started with.
 */
final class ResourceNamespace {
    static final String OWN = "lumamenu";
    private static final Pattern ID = Pattern.compile("(?<![a-z0-9_.-])" + OWN + ":(?=[a-z0-9_./-])");
    private static volatile boolean vanilla;

    private ResourceNamespace() {}

    static void configure(String namespace) {
        if (namespace == null || namespace.isBlank() || namespace.equals(OWN)) vanilla = false;
        else if (namespace.equals("minecraft")) vanilla = true;
        else throw new IllegalArgumentException(Messages.tr("resource-namespace.003", namespace));
    }

    static boolean vanilla() { return vanilla; }

    /** Resource ID string for {@code path} (as written below the type directory). */
    static String id(String path) { return vanilla ? "minecraft:" + OWN + "/" + path : OWN + ":" + path; }

    static Key key(String path) { return vanilla ? Key.key("minecraft", OWN + "/" + path) : Key.key(OWN, path); }

    /** Moves a staged pack's {@code assets/lumamenu} files into minecraft and rewrites their references. */
    static void relocate(Path staging) throws IOException {
        if (!vanilla) return;
        Path own = staging.resolve("assets/" + OWN);
        try (var paths = Files.walk(staging)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                String name = file.getFileName().toString();
                if (name.endsWith(".json") || name.endsWith(".mcmeta") || name.endsWith(".vsh")
                        || name.endsWith(".fsh") || name.endsWith(".glsl")) {
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    String moved = ID.matcher(text).replaceAll("minecraft:" + OWN + "/");
                    if (!moved.equals(text)) Files.writeString(file, moved, StandardCharsets.UTF_8);
                }
            }
        }
        if (!Files.isDirectory(own)) return;
        try (var paths = Files.walk(own)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                String relative = own.relativize(file).toString().replace('\\', '/');
                int slash = relative.indexOf('/');
                if (slash < 0) throw new IOException(Messages.tr("resource-namespace.002", relative));
                String type = relative.substring(0, slash), rest = relative.substring(slash + 1);
                String target = rest.startsWith("include/") && type.equals("shaders")
                    ? "shaders/include/" + OWN + "/" + rest.substring("include/".length())
                    : type + "/" + OWN + "/" + rest;
                Path destination = staging.resolve("assets/minecraft/" + target);
                if (Files.exists(destination)) throw new IOException(Messages.tr("resource-namespace.001", destination));
                Files.createDirectories(destination.getParent());
                Files.move(file, destination);
            }
        }
        try (var paths = Files.walk(own)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }
}

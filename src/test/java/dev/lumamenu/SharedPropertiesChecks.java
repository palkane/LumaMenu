package dev.lumamenu;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Several servers saving one shared properties file at the same moment must not lose each other's entries. */
final class SharedPropertiesChecks {
    private static final int WRITERS = 6;
    private static final int KEYS = 40;

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        String writer = args[1];
        Path start = Path.of(args[2]);
        while (!Files.exists(start)) Thread.onSpinWait();
        var shared = new SharedProperties(file, "checks", "shared-");
        for (int key = 0; key < KEYS; key++) shared.put(writer + "." + key, Integer.toString(key));
    }

    static void run(Path root) throws Exception {
        Path folder = root.resolve("shared-properties");
        Files.createDirectories(folder);
        Path file = folder.resolve("shared.properties");
        Path start = folder.resolve("start");
        Files.deleteIfExists(file);
        Files.deleteIfExists(start);
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<Process> processes = new ArrayList<>();
        for (int writer = 0; writer < WRITERS; writer++)
            processes.add(new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                SharedPropertiesChecks.class.getName(), file.toString(), "w" + writer, start.toString())
                .inheritIO().start());
        Thread.sleep(1500);
        Files.createFile(start);
        for (Process process : processes) {
            if (!process.waitFor(60, TimeUnit.SECONDS)) throw new AssertionError("shared properties writer hung");
            if (process.exitValue() != 0) throw new AssertionError("shared properties writer failed");
        }
        var saved = new SharedProperties(file, "checks", "shared-");
        saved.refresh();
        int count = saved.properties().size();
        if (count != WRITERS * KEYS)
            throw new AssertionError("concurrent saves lost entries: " + count + " of " + WRITERS * KEYS);
        System.out.println("SharedProperties: " + WRITERS + " processes kept all " + count + " entries");
        recheck(folder.resolve("recheck.properties"));
    }

    /** A reader trusts its last look for the recheck window; its own writes and a later look see everything. */
    private static void recheck(Path file) throws Exception {
        Files.deleteIfExists(file);
        var reader = new SharedProperties(file, "checks", "shared-", 300);
        var writer = new SharedProperties(file, "checks", "shared-", 300);
        reader.refresh();
        writer.put("a", "1");
        if (reader.refresh() || reader.properties().containsKey("a"))
            throw new AssertionError("a reader looked at the file again inside its recheck window");
        reader.put("b", "2");
        if (!"1".equals(reader.properties().getProperty("a")) || !"2".equals(reader.properties().getProperty("b")))
            throw new AssertionError("a write must merge the latest file contents at once");
        writer.put("c", "3");
        Thread.sleep(350);
        if (!reader.refresh() || !"3".equals(reader.properties().getProperty("c")))
            throw new AssertionError("a reader must see another server's write after the recheck window");
        System.out.println("SharedProperties: readers look at the file at most once per recheck window");
    }
}

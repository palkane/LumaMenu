package dev.lumamenu;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A per-player properties file that another server may write too (servers can share one data folder). It is read
 * again whenever its modification time changes. Every save holds an exclusive lock on a sibling {@code .lock} file
 * while it re-reads, merges and atomically replaces the file, so saves from other servers are never lost. A null path
 * keeps everything in memory.
 */
final class SharedProperties {
    /** File locks belong to the whole process, so threads of one server queue here before taking the file lock. */
    private static final Map<Path, Object> GUARDS = new ConcurrentHashMap<>();
    private final Path file;
    private final String comment;
    private final String tempPrefix;
    private Properties current = new Properties();
    /** Inode and modification time of the last read; atomic replacement always gives a new inode. */
    private List<Object> stamp;
    private boolean read;

    SharedProperties(Path file, String comment, String tempPrefix) {
        this.file = file;
        this.comment = comment;
        this.tempPrefix = tempPrefix;
    }

    /** Reads the file when it changed since the last read; true when the contents were (re)loaded. */
    boolean refresh() throws IOException {
        if (file == null) {
            boolean first = !read;
            read = true;
            return first;
        }
        List<Object> now = version();
        if (read && Objects.equals(now, stamp)) return false;
        Properties next = new Properties();
        if (now != null) try (var input = Files.newInputStream(file)) { next.load(input); }
        current = next;
        stamp = now;
        read = true;
        return true;
    }

    private List<Object> version() throws IOException {
        if (!Files.isRegularFile(file)) return null;
        var attributes = Files.readAttributes(file, BasicFileAttributes.class);
        return Arrays.asList(attributes.fileKey(), attributes.lastModifiedTime(), attributes.size());
    }

    Properties properties() { return current; }

    /** Writes one entry on top of the latest file contents; nothing changes in memory when writing fails. */
    void put(String key, String value) throws IOException {
        Map<String, String> change = new HashMap<>();
        change.put(key, value);
        putAll(change);
    }

    /** Writes several entries in one atomic replacement; a null value removes the key. */
    void putAll(Map<String, String> changes) throws IOException { update(latest -> changes); }

    /**
     * Writes the entries {@code changes} computes from the latest contents, which no other server can change before
     * they are written; nothing is written when it returns none.
     */
    void update(java.util.function.Function<Properties, Map<String, String>> changes) throws IOException {
        if (file == null) {
            current = merged(changes.apply(current));
            return;
        }
        Path target = file.toAbsolutePath().normalize();
        Path folder = target.getParent();
        Files.createDirectories(folder);
        synchronized (GUARDS.computeIfAbsent(target, key -> new Object())) {
            try (FileChannel channel = FileChannel.open(folder.resolve(target.getFileName() + ".lock"),
                     StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                refresh();
                Map<String, String> change = changes.apply(current);
                if (change.isEmpty()) return;
                Properties next = merged(change);
                Path temp = Files.createTempFile(folder, tempPrefix, ".tmp");
                try {
                    try (var output = Files.newOutputStream(temp)) { next.store(output, comment); }
                    Calibration.atomicReplace(temp, file);
                    stamp = version();
                } finally { Files.deleteIfExists(temp); }
                current = next;
            }
        }
    }

    private Properties merged(Map<String, String> changes) {
        Properties next = new Properties();
        next.putAll(current);
        changes.forEach((key, value) -> {
            if (value == null) next.remove(key);
            else next.setProperty(key, value);
        });
        return next;
    }
}

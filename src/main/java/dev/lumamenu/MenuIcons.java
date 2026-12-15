package dev.lumamenu;

import net.kyori.adventure.key.Key;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Optional, in-memory inventory icon service. An unavailable icon retains the original visual. */
public final class MenuIcons {
    private MenuIcons() {}

    /** A square bitmap with height 10, ascent 8, total advance 11 including any padding. */
    public record Icon(Key font, String characters) {
        public Icon {
            Objects.requireNonNull(font);
            if (characters.isEmpty()) throw new IllegalArgumentException("Empty icon");
        }
    }

    public interface Provider {
        /** Expanded model or item id, never the placeholder material. Null means use the model. */
        Icon item(String id);
        /** Path relative to images/. Null means use the authored picture. */
        default Icon picture(String path) { return null; }
    }

    private static final AtomicReference<Provider> ACTIVE = new AtomicReference<>();

    /** Register at enable, invoke the returned cleanup at disable. Lookups must not perform I/O. */
    public static Runnable install(Provider provider) {
        if (!ACTIVE.compareAndSet(null, Objects.requireNonNull(provider)))
            throw new IllegalStateException("An icon provider is already active");
        return () -> ACTIVE.compareAndSet(provider, null);
    }

    public static Provider provider() { return ACTIVE.get(); }
}

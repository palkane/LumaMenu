package dev.lumamenu;

import java.util.Locale;

public enum RenderMode {
    COMPATIBLE("compatible"), ENHANCED("enhanced");

    private final String key;
    RenderMode(String key) { this.key = key; }
    public String key() { return key; }
    public String label() { return Messages.tr("render-mode." + key); }
    public static RenderMode parse(String value) {
        for (var mode : values())
            if (mode.key.equals(value.toLowerCase(Locale.ROOT))) return mode;
        throw new IllegalArgumentException(Messages.tr("render-mode.001"));
    }
}

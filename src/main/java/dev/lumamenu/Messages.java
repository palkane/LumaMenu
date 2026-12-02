package dev.lumamenu;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Server-wide message language ({@code language} in config.yml). Texts come from the bundled
 * {@code lang/<language>.properties}, overridden key by key by {@code plugins/LumaMenu/lang/<language>.properties};
 * a key missing from both falls back to English. Placeholders are {@code {0}}, {@code {1}}… and nothing else, so
 * braces and apostrophes in texts need no escaping.
 */
public final class Messages {
    public static final String DEFAULT = "en";
    static final Set<String> BUNDLED = Set.of("en", "zh_CN");
    private static final Pattern ARGUMENT = Pattern.compile("\\{(\\d+)}");
    private static final Pattern LANGUAGE = Pattern.compile("[a-z]{2,3}(_[A-Z]{2})?");
    private static final Properties ENGLISH = bundled(DEFAULT);
    private static volatile String language = DEFAULT;
    private static volatile Properties active = ENGLISH;

    private Messages() {}

    /** Switches every message to {@code language}; {@code dataFolder} may hold overrides, or be null. */
    public static void use(String language, Path dataFolder) throws IOException {
        if (language == null || !LANGUAGE.matcher(language).matches())
            throw new IllegalArgumentException("language: en, zh_CN… (" + language + ")");
        Properties texts = new Properties();
        texts.putAll(ENGLISH);
        if (BUNDLED.contains(language)) texts.putAll(bundled(language));
        Path custom = dataFolder == null ? null : dataFolder.resolve("lang").resolve(language + ".properties");
        if (custom != null && Files.isRegularFile(custom))
            try (Reader reader = Files.newBufferedReader(custom, StandardCharsets.UTF_8)) { texts.load(reader); }
        else if (!BUNDLED.contains(language))
            throw new IllegalArgumentException("language " + language + ": missing lang/" + language + ".properties");
        active = texts;
        Messages.language = language;
    }

    public static String language() { return language; }

    /** The text for {@code key} in the active language with {@code {n}} replaced by {@code String.valueOf(args[n])}. */
    public static String tr(String key, Object... args) {
        String text = active.getProperty(key);
        if (text == null) text = ENGLISH.getProperty(key, key);
        if (args.length == 0) return text;
        Matcher matcher = ARGUMENT.matcher(text);
        StringBuilder out = new StringBuilder(text.length() + 16 * args.length);
        while (matcher.find()) {
            int index = Integer.parseInt(matcher.group(1));
            String value = index < args.length ? String.valueOf(args[index]) : matcher.group();
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        return matcher.appendTail(out).toString();
    }

    static Properties bundled(String language) {
        Properties texts = new Properties();
        try (InputStream input = Objects.requireNonNull(Messages.class.getResourceAsStream("/lang/" + language + ".properties"),
                "lang/" + language + ".properties");
             Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            texts.load(reader);
        } catch (IOException error) {
            throw new IllegalStateException("lang/" + language + ".properties", error);
        }
        return texts;
    }
}

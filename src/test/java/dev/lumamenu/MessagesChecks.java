package dev.lumamenu;

import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** Every bundled language has the same keys and placeholders, and fixed-width texts fit where they are drawn. */
final class MessagesChecks {
    private static final Pattern PLACEHOLDERS = Pattern.compile("(?<!\\{)\\{\\d+}|%[-\\d.]*[sdf]");
    private static final int CHANGE_RANGE_WIDTH = 442 - 322;

    static void run(Path root) throws Exception {
        String before = Messages.language();
        Properties english = Messages.bundled(Messages.DEFAULT);
        int checks = 0;
        for (String language : Messages.BUNDLED) {
            Properties texts = Messages.bundled(language);
            if (!texts.stringPropertyNames().equals(english.stringPropertyNames()))
                throw new AssertionError(language + " keys differ from en: "
                    + symmetric(texts.stringPropertyNames(), english.stringPropertyNames()));
            for (String key : english.stringPropertyNames())
                if (!placeholders(texts.getProperty(key)).equals(placeholders(english.getProperty(key))))
                    throw new AssertionError(language + " " + key + " placeholders differ from en");
            Messages.use(language, null);
            if (TextLayout.measure(HitSurface.changeRange()) > CHANGE_RANGE_WIDTH)
                throw new AssertionError(language + " calibration.change-range is wider than " + CHANGE_RANGE_WIDTH);
            var settings = LumaMenuPlugin.readSettings(new org.bukkit.configuration.file.YamlConfiguration());
            if (!settings.screenNotice().equals(LumaMenuPlugin.screenNotice()))
                throw new AssertionError(language + " default screen-change-notice is not the message");
            checks += english.size() + 2;
        }
        // An override file replaces single keys; the rest stay bundled.
        Path folder = root.resolve("messages");
        Files.createDirectories(folder.resolve("lang"));
        Files.writeString(folder.resolve("lang/en.properties"), "theme.vanilla=Plain\n");
        Messages.use("en", folder);
        if (!Messages.tr("theme.vanilla").equals("Plain") || !Messages.tr("render-mode.enhanced").equals("enhanced")
            || !Messages.tr("menu-engine.004", "x").equals("Page not found: x"))
            throw new AssertionError("override or English fallback failed");
        try { Messages.use("fr", folder); throw new AssertionError("a language without a file was accepted"); }
        catch (IllegalArgumentException expected) { checks++; }
        // Bundled defaults: every language ships the same files, pages and config keys, and they all compile.
        Path defaults = Path.of("src/main/resources/defaults");
        Set<String> pageIds = null, configKeys = null;
        for (String language : Messages.BUNDLED) {
            Messages.use(language, null);
            Path set = defaults.resolve(language);
            var pages = Layouts.load(set.resolve("layouts"));
            var timelines = Timelines.load(Path.of("src/main/resources/timelines"), pages);
            if (Animations.plan(pages.get("motion")).opening().isEmpty() || !timelines.timelines.containsKey("motion-intro"))
                throw new AssertionError(language + " motion demo does not compile");
            Themes.load(set.resolve("themes.yml"));
            var config = new org.bukkit.configuration.file.YamlConfiguration();
            config.load(set.resolve("config.yml").toFile());
            LumaMenuPlugin.readSettings(config);
            if (!language.equals(config.getString("language"))) throw new AssertionError(language + " config names another language");
            if (pageIds == null) { pageIds = pages.keySet(); configKeys = config.getKeys(false); }
            else if (!pageIds.equals(pages.keySet()) || !configKeys.equals(config.getKeys(false)))
                throw new AssertionError(language + " defaults differ from the others in pages or config keys");
            checks += 6;
        }
        // The examples in the layout reference compile.
        for (String language : Messages.BUNDLED) {
            Path doc = Path.of("docs", language, "layouts.md");
            List<String> blocks = new ArrayList<>();
            var matcher = Pattern.compile("```yaml\\n(.*?)```", Pattern.DOTALL).matcher(Files.readString(doc));
            while (matcher.find()) blocks.add(matcher.group(1));
            Path example = Files.createTempDirectory(root, "doc-" + language + "-");
            Files.createDirectories(example.resolve("layouts"));
            Files.createDirectories(example.resolve("timelines"));
            Files.writeString(example.resolve("layouts/shop.yml"), blocks.get(0));
            var pages = Layouts.load(example.resolve("layouts"));
            if (Animations.plan(pages.get("shop")).opening().isEmpty())
                throw new AssertionError(doc + " page motion example does not play");
            Files.writeString(example.resolve("timelines/shop-intro.yml"), blocks.get(2));
            if (!Timelines.load(example.resolve("timelines"), pages).timelines.containsKey("shop-intro"))
                throw new AssertionError(doc + " timeline example does not compile");
            Files.writeString(example.resolve("layouts/search.yml"), blocks.get(1));
            if (!Layouts.load(example.resolve("layouts")).containsKey("search"))
                throw new AssertionError(doc + " form example does not compile");
            checks += 4;
        }
        Messages.use(before, null);
        System.out.println("Message checks passed: " + (checks + 3) + "; languages " + Messages.BUNDLED);
    }

    private static List<String> placeholders(String text) {
        List<String> found = new ArrayList<>();
        var matcher = PLACEHOLDERS.matcher(text);
        while (matcher.find()) found.add(matcher.group());
        Collections.sort(found);
        return found;
    }

    private static Set<String> symmetric(Set<String> a, Set<String> b) {
        Set<String> out = new TreeSet<>(a);
        out.addAll(b);
        Set<String> both = new HashSet<>(a);
        both.retainAll(b);
        out.removeAll(both);
        return out;
    }
}

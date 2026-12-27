package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class LangTest {
    static final String[] LANGS = {"en", "de", "fr", "es", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el"};

    static YamlConfiguration load(String code) throws Exception {
        YamlConfiguration c = new YamlConfiguration();
        try (var in = LangTest.class.getResourceAsStream("/lang/" + code + ".yml")) { c.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8)); }
        return c;
    }

    @Test
    void everyLanguageHasExactlyTheEnglishKeysAndCommandNamesStayEnglish() throws Exception {
        YamlConfiguration en = load("en");
        Set<String> keys = new TreeSet<>(en.getKeys(true));
        for (String code : LANGS) {
            YamlConfiguration c = load(code);
            assertEquals(keys, new TreeSet<>(c.getKeys(true)), "keys of " + code);
            for (String k : keys) if (k.endsWith(".name") && k.startsWith("commands.")) assertEquals(en.getString(k), c.getString(k), code + " " + k);
        }
    }

    @Test
    void everyKeyTheCodeUsesExistsInEnglish() throws Exception {
        YamlConfiguration en = load("en");
        Pattern p = Pattern.compile("\"((?:status|menu|switches|switch-names)\\.[a-z-]+|see\\.(?!(?:max-minutes|reminder-seconds)\")[a-z-]+|hint-off|hint-broken|protection-on|protection-off|is-off|unknown-player|unknown-world|revealed-all|reset-done|world-on|world-off)\"");
        Set<String> used = new TreeSet<>();
        try (var files = Files.walk(Path.of("src/main/java"))) {
            for (Path f : files.filter(x -> x.toString().endsWith(".java")).toList()) {
                Matcher m = p.matcher(Files.readString(f));
                while (m.find()) used.add(m.group(1));
            }
        }
        for (Feature f : Feature.values()) { used.add(f.label()); used.add(f.description()); }
        assertTrue(used.size() > 20, "found " + used);
        assertTrue(used.contains("status.switched-off"));
        for (String k : used) assertTrue(en.contains(k), "missing in en.yml: " + k);
    }
}

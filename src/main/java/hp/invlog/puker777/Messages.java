package hp.invlog.puker777;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * User facing strings, loaded from {@code messages.yml} in the plugin folder.
 *
 * <p>The bundled file is Russian. An English translation ships as
 * {@code messages_en.yml}: copy it over {@code messages.yml} to switch.
 * Missing keys fall back to the bundled defaults, so a partial file is safe.
 */
public final class Messages {

    private final Plugin plugin;
    private YamlConfiguration file;
    private YamlConfiguration defaults;

    public Messages(Plugin plugin) {
        this.plugin = plugin;
        reload();
    }

    /** Re-reads messages.yml from disk, writing the default file if absent. */
    public void reload() {
        File target = new File(plugin.getDataFolder(), "messages.yml");
        if (!target.exists()) {
            plugin.saveResource("messages.yml", false);
        }
        this.file = YamlConfiguration.loadConfiguration(target);
        this.defaults = loadBundled();
    }

    private YamlConfiguration loadBundled() {
        InputStream stream = plugin.getResource("messages.yml");
        if (stream == null) {
            return new YamlConfiguration();
        }
        try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        } catch (Exception ex) {
            return new YamlConfiguration();
        }
    }

    /**
     * Returns the string for a key, with {@code {name}} placeholders replaced.
     *
     * @param replacements alternating placeholder name and value
     */
    public String get(String key, Object... replacements) {
        String value = file.getString(key, defaults.getString(key, key));
        return apply(value, replacements);
    }

    /** Returns a list value, used for multi line item lore. */
    public List<String> getList(String key, Object... replacements) {
        List<String> values = file.contains(key) ? file.getStringList(key) : defaults.getStringList(key);
        List<String> result = new java.util.ArrayList<>(values.size());
        for (String value : values) {
            result.add(apply(value, replacements));
        }
        return result;
    }

    private String apply(String value, Object... replacements) {
        if (value == null) {
            return "";
        }
        String result = value;
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            result = result.replace("{" + replacements[i] + "}", String.valueOf(replacements[i + 1]));
        }
        return result;
    }
}

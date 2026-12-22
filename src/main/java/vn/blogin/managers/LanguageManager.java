package vn.blogin.managers;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import vn.blogin.Blogin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Quản lý đa ngôn ngữ (10 ngôn ngữ), tự động bù key còn thiếu từ file trong JAR
 * mà KHÔNG ghi đè các dòng admin đã tuỳ chỉnh, và dọn RAM khi người chơi thoát.
 */
public class LanguageManager {
    private static final String FALLBACK_LANGUAGE = "en";
    private static final List<String> BUNDLED_CODES = List.of(
            "vi", "en", "zh", "es", "fr", "de", "ja", "ko", "ru", "pt"
    );

    private final Blogin plugin;
    private final Map<String, YamlConfiguration> languages = new ConcurrentHashMap<>();
    private final Map<String, String> displayNames = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<UUID, String> playerLanguages = new ConcurrentHashMap<>();
    private volatile String defaultLanguage = "vi";

    public LanguageManager(Blogin plugin) {
        this.plugin = plugin;
    }

    public void load() {
        this.defaultLanguage = normalizeCode(plugin.getAuthConfig().language());
        if (this.defaultLanguage == null) this.defaultLanguage = "vi";

        File dir = new File(plugin.getDataFolder(), "lang");
        if (!dir.exists() && !dir.mkdirs()) {
            plugin.getLog().warning("⚠ Không tạo được thư mục lang: " + dir.getPath());
        }

        for (String code : BUNDLED_CODES) {
            extractAndMergeBundled("lang/" + code + ".yml", new File(dir, code + ".yml"));
        }

        languages.clear();
        displayNames.clear();

        File[] files = dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".yml"));
        if (files == null || files.length == 0) {
            plugin.getLog().warning("⚠ Không tìm thấy tệp ngôn ngữ nào trong " + dir.getPath());
            return;
        }
        for (File file : files) {
            String code = file.getName().substring(0, file.getName().length() - 4).toLowerCase(Locale.ROOT);
            try {
                YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
                languages.put(code, yaml);
                displayNames.put(code, yaml.getString("language.display-name", code.toUpperCase(Locale.ROOT)));
            } catch (Exception e) {
                plugin.getLog().warning("⚠ Không đọc được " + file.getName() + ": " + e.getMessage());
            }
        }

        if (!languages.containsKey(defaultLanguage)) {
            if (languages.containsKey(FALLBACK_LANGUAGE)) {
                this.defaultLanguage = FALLBACK_LANGUAGE;
            } else if (!languages.isEmpty()) {
                this.defaultLanguage = languages.keySet().iterator().next();
            }
        }
        plugin.getLog().info("✔ Đã tải " + languages.size() + " ngôn ngữ (mặc định: " + defaultLanguage + ")");
    }

    private void extractAndMergeBundled(String resourcePath, File target) {
        try (InputStream in = plugin.getResource(resourcePath)) {
            if (in == null) return;
            if (!target.exists()) {
                Path parent = target.toPath().getParent();
                if (parent != null) Files.createDirectories(parent);
                try (OutputStream out = Files.newOutputStream(target.toPath())) {
                    in.transferTo(out);
                }
                return;
            }
            YamlConfiguration bundled = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            YamlConfiguration existing = YamlConfiguration.loadConfiguration(target);
            if (mergeMissingKeys(existing, bundled) > 0) {
                existing.save(target);
            }
        } catch (IOException e) {
            plugin.getLog().warning("⚠ Không đồng bộ được " + resourcePath + ": " + e.getMessage());
        }
    }

    /**
     * Bổ sung đệ quy các key có trong {@code defaults} nhưng thiếu trong {@code target}.
     * Trả về số lượng key mới được bù.
     */
    public static int mergeMissingKeys(ConfigurationSection target, ConfigurationSection defaults) {
        int added = 0;
        for (String key : defaults.getKeys(false)) {
            Object defVal = defaults.get(key);
            if (defVal instanceof ConfigurationSection defSection) {
                ConfigurationSection targetSection = target.getConfigurationSection(key);
                if (targetSection == null) {
                    if (!target.contains(key)) {
                        targetSection = target.createSection(key);
                        added += mergeMissingKeys(targetSection, defSection);
                    }
                } else {
                    added += mergeMissingKeys(targetSection, defSection);
                }
            } else if (!target.contains(key)) {
                target.set(key, defVal);
                added++;
            }
        }
        return added;
    }

    public String getRaw(String languageCode, String path) {
        if (path == null) return null;
        String norm = normalizeCode(languageCode);
        String val = lookupString(norm, path);
        if (val != null) return val;
        if (!defaultLanguage.equals(norm)) {
            val = lookupString(defaultLanguage, path);
            if (val != null) return val;
        }
        if (!FALLBACK_LANGUAGE.equals(norm) && !FALLBACK_LANGUAGE.equals(defaultLanguage)) {
            val = lookupString(FALLBACK_LANGUAGE, path);
            if (val != null) return val;
        }
        return null;
    }

    private String lookupString(String code, String path) {
        if (code == null) return null;
        YamlConfiguration yaml = languages.get(code);
        return yaml == null ? null : yaml.getString(path);
    }

    public String getLanguage(Player player) {
        if (player == null) return defaultLanguage;
        String chosen = playerLanguages.get(player.getUniqueId());
        if (chosen != null && languages.containsKey(chosen)) return chosen;
        String localeCode = fromClientLocale(player);
        return localeCode != null ? localeCode : defaultLanguage;
    }

    private String fromClientLocale(Player player) {
        try {
            String locale = player.getLocale();
            String code = extractLanguageCode(locale);
            return (code != null && languages.containsKey(code)) ? code : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public void setPlayerLanguage(UUID uuid, String code) {
        String normalized = normalizeCode(code);
        if (uuid != null && normalized != null && languages.containsKey(normalized)) {
            playerLanguages.put(uuid, normalized);
        }
    }

    public void clearPlayerLanguage(UUID uuid) {
        if (uuid != null) playerLanguages.remove(uuid);
    }

    public static String normalizeCode(String code) {
        if (code == null) return null;
        String trimmed = code.trim().toLowerCase(Locale.ROOT);
        return trimmed.isEmpty() ? null : trimmed;
    }

    public String extractLanguageCode(String value) {
        String norm = normalizeCode(value);
        if (norm == null) return null;
        int idx = norm.indexOf('_');
        return idx > 0 ? norm.substring(0, idx) : norm;
    }

    public String getDefaultLanguage() { return defaultLanguage; }
    public List<String> getAvailableLanguages() { return new ArrayList<>(languages.keySet()); }
    public Map<String, String> getDisplayNames() { return displayNames; }
    public String getDisplayName(String code) { return displayNames.getOrDefault(normalizeCode(code), code); }
    public boolean hasLanguage(String code) { return code != null && languages.containsKey(normalizeCode(code)); }
}

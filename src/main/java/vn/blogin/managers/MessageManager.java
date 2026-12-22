package vn.blogin.managers;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vn.blogin.Blogin;

/**
 * Truy xuất thông điệp đa ngôn ngữ gọn nhẹ, không mã thừa.
 */
public class MessageManager {
    private final Blogin plugin;

    public MessageManager(Blogin plugin) {
        this.plugin = plugin;
    }

    public String get(CommandSender target, String path, String defaultMsg, String... placeholders) {
        String code = target instanceof Player player
                ? plugin.getLanguageManager().getLanguage(player)
                : plugin.getLanguageManager().getDefaultLanguage();
        String raw = plugin.getLanguageManager().getRaw(code, path);
        String msg = raw != null ? raw : (defaultMsg != null ? defaultMsg : "");
        return applyPlaceholders(msg, placeholders);
    }

    public String get(String path, String defaultMsg, String... placeholders) {
        return get(null, path, defaultMsg, placeholders);
    }

    public String applyPlaceholders(String text, String... placeholders) {
        if (text == null || placeholders == null || placeholders.length == 0) return text;
        String out = text;
        for (int i = 0; i < placeholders.length - 1; i += 2) {
            String key = placeholders[i];
            String val = placeholders[i + 1];
            out = out.replace("{" + key + "}", val == null ? "" : val);
        }
        return out;
    }
}

package vn.blogin.commands;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import vn.blogin.Blogin;
import vn.blogin.managers.LanguageManager;
import vn.blogin.utils.ChatUtil;

import java.util.List;
import java.util.Locale;

/**
 * Đổi ngôn ngữ gọn nhẹ: /lang <code> (kèm tab-completion).
 */
public class LanguageCommand implements CommandExecutor, TabCompleter {
    private final Blogin plugin;

    public LanguageCommand(Blogin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            ChatUtil.send(sender, plugin.getMessageManager().get(sender, "error.player-only", "&cLệnh này chỉ dành cho người chơi."));
            return true;
        }
        LanguageManager lang = plugin.getLanguageManager();
        if (args.length == 0) {
            String available = String.join("&7, &f", lang.getAvailableLanguages());
            ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "lang.list", "&7Ngôn ngữ (&f{current}&7): &f{list} &8— &e/lang <mã>",
                    "current", lang.getLanguage(player), "list", available));
            return true;
        }
        String code = lang.extractLanguageCode(args[0]);
        if (code == null || !lang.hasLanguage(code)) {
            ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "lang.invalid", "&cMã không hợp lệ. Có sẵn: &f{list}",
                    "list", String.join(", ", lang.getAvailableLanguages())));
            return true;
        }
        lang.setPlayerLanguage(player.getUniqueId(), code);
        ChatUtil.send(player, plugin.getMessageManager().get(
                player, "lang.changed", "&a✔ Đã chuyển ngôn ngữ sang &f{lang}&a.",
                "lang", lang.getDisplayName(code)));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return plugin.getLanguageManager().getAvailableLanguages().stream()
                    .filter(c -> c.startsWith(prefix))
                    .toList();
        }
        return List.of();
    }
}

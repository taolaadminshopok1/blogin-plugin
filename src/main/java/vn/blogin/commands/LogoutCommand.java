package vn.blogin.commands;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vn.blogin.Blogin;
import vn.blogin.utils.ChatUtil;
import vn.blogin.utils.PlayerRestrictionUtil;

import java.util.UUID;

/**
 * Đăng xuất và huỷ phiên auto-login hiện tại (không làm phiền bằng captcha).
 */
public class LogoutCommand implements CommandExecutor {
    private final Blogin plugin;

    public LogoutCommand(Blogin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            ChatUtil.send(sender, plugin.getMessageManager().get(sender, "error.player-only", "&cLệnh này chỉ dành cho người chơi."));
            return true;
        }
        UUID uuid = player.getUniqueId();
        if (!plugin.getSessionManager().isAuthenticated(uuid)) {
            ChatUtil.send(player, plugin.getMessageManager().get(player, "auth.not-logged-in", "&7Bạn chưa đăng nhập."));
            return true;
        }

        String ip = player.getAddress() != null && player.getAddress().getAddress() != null
                ? player.getAddress().getAddress().getHostAddress() : "unknown";
        plugin.getSessionManager().createSession(uuid, ip);
        plugin.getSessionManager().setRegistered(uuid, true);
        plugin.getDatabaseManager().runAsync(() -> plugin.getAuthManager().endSession(uuid));

        PlayerRestrictionUtil.applyPreAuth(plugin, player);
        plugin.getInventoryVault().hideSafely(player);
        ChatUtil.send(player, plugin.getMessageManager().get(
                player, "auth.logout-ok", "&eĐã đăng xuất. Dùng &f/l <mật_khẩu>&e để vào lại."));
        return true;
    }
}

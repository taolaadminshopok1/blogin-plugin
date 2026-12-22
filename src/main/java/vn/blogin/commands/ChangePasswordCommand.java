package vn.blogin.commands;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vn.blogin.Blogin;
import vn.blogin.managers.AuthManager.AuthResult;
import vn.blogin.utils.ChatUtil;

import java.util.UUID;

/**
 * Lệnh đổi mật khẩu: /cpass <cũ> <mới> (100% async, tự huỷ phiên auto-login cũ).
 */
public class ChangePasswordCommand implements CommandExecutor {
    private final Blogin plugin;

    public ChangePasswordCommand(Blogin plugin) {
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
        if (args.length < 2) {
            ChatUtil.send(player, plugin.getMessageManager().get(player, "auth.usage-cpass", "&eDùng: &f/cpass <mật_khẩu_cũ> <mật_khẩu_mới>"));
            return true;
        }
        if (!plugin.getSessionManager().tryBeginAttempt(uuid, System.currentTimeMillis())) {
            ChatUtil.send(player, plugin.getMessageManager().get(player, "auth.too-fast", "&eThao tác quá nhanh, thử lại sau giây lát."));
            return true;
        }

        String oldPass = args[0];
        String newPass = args[1];
        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().changePassword(player.getName(), oldPass, newPass),
                result -> {
                    plugin.getSessionManager().endAttempt(uuid);
                    if (!player.isOnline()) return;
                    handleResult(player, result);
                },
                err -> {
                    plugin.getSessionManager().endAttempt(uuid);
                    if (player.isOnline()) {
                        ChatUtil.send(player, plugin.getMessageManager().get(player, "error.generic", "&cĐã xảy ra lỗi, vui lòng thử lại."));
                    }
                }
        );
        return true;
    }

    private void handleResult(Player player, AuthResult result) {
        var cfg = plugin.getAuthConfig();
        switch (result) {
            case SUCCESS -> ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "auth.password-changed", "&a✔ Đổi mật khẩu thành công!"));
            case WRONG_PASSWORD -> ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "auth.wrong-old-password", "&c✖ Mật khẩu cũ không đúng."));
            case PASSWORD_SAME_AS_OLD -> ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "auth.password-same", "&eMật khẩu mới phải khác mật khẩu cũ."));
            case PASSWORD_TOO_SHORT -> ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "auth.password-short", "&c✖ Mật khẩu cần ít nhất &f{min}&c ký tự.",
                    "min", String.valueOf(cfg.minPasswordLength())));
            case PASSWORD_TOO_LONG -> ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "auth.password-long", "&c✖ Mật khẩu tối đa &f{max}&c ký tự (≤72 byte).",
                    "max", String.valueOf(cfg.maxPasswordLength())));
            case PASSWORD_COMMON -> ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "auth.password-common", "&c✖ Mật khẩu quá dễ đoán, hãy chọn mật khẩu khác."));
            case PASSWORD_WEAK -> ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "auth.password-weak", "&c✖ Mật khẩu cần ít nhất 8 ký tự gồm cả chữ và số."));
            default -> ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "error.generic", "&cĐã xảy ra lỗi, vui lòng thử lại."));
        }
    }
}

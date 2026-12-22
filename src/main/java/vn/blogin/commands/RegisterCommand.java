package vn.blogin.commands;

import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vn.blogin.Blogin;
import vn.blogin.managers.AuthManager.AuthResult;
import vn.blogin.utils.ChatUtil;
import vn.blogin.utils.PlayerRestrictionUtil;
import vn.blogin.utils.SoundUtil;

import java.util.UUID;

/**
 * Lệnh đăng ký siêu gọn: hỗ trợ 1 mật khẩu (/reg <mk>) hoặc xác nhận 2 lần theo cấu hình.
 */
public class RegisterCommand implements CommandExecutor {
    private final Blogin plugin;

    public RegisterCommand(Blogin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            ChatUtil.send(sender, plugin.getMessageManager().get(sender, "error.player-only", "&cLệnh này chỉ dành cho người chơi."));
            return true;
        }
        UUID uuid = player.getUniqueId();
        if (plugin.getSessionManager().isAuthenticated(uuid)) {
            ChatUtil.send(player, plugin.getMessageManager().get(player, "auth.already-logged-in", "&7Bạn đã đăng nhập rồi."));
            return true;
        }

        boolean requireConfirm = plugin.getAuthConfig().requireConfirmPassword();
        if (requireConfirm ? args.length < 2 : args.length < 1) {
            String key = requireConfirm ? "auth.usage-register-confirm" : "auth.usage-register";
            String fallback = requireConfirm
                    ? "&eDùng: &f/reg <mật_khẩu> <nhập_lại>"
                    : "&eDùng: &f/reg <mật_khẩu>";
            ChatUtil.send(player, plugin.getMessageManager().get(player, key, fallback));
            return true;
        }

        String password = args[0];
        // Nếu có nhập tham số thứ 2 (dù confirm đang tắt), vẫn kiểm tra khớp để tránh gõ nhầm
        if (args.length >= 2 && !password.equals(args[1])) {
            ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "auth.password-mismatch", "&c✖ Hai mật khẩu không khớp."));
            return true;
        }

        if (!plugin.getSessionManager().tryBeginAttempt(uuid, System.currentTimeMillis())) {
            ChatUtil.send(player, plugin.getMessageManager().get(player, "auth.too-fast", "&eThao tác quá nhanh, thử lại sau giây lát."));
            return true;
        }

        String ip = player.getAddress() != null && player.getAddress().getAddress() != null
                ? player.getAddress().getAddress().getHostAddress() : "unknown";

        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().register(uuid, player.getName(), password, ip),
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
        UUID uuid = player.getUniqueId();
        var cfg = plugin.getAuthConfig();
        switch (result) {
            case SUCCESS -> {
                plugin.getSessionManager().markAuthenticated(uuid);
                plugin.getInventoryVault().restore(player, false);
                PlayerRestrictionUtil.release(plugin, player);
                ChatUtil.send(player, plugin.getMessageManager().get(
                        player, "auth.register-ok", "&a✔ Đăng ký xong — chúc bạn chơi vui!"));
                PlayerRestrictionUtil.sendActionBar(plugin, player, plugin.getMessageManager().get(
                        player, "ui.welcome-new", "&a✔ Chào mừng {player} gia nhập!", "player", player.getName()));
                SoundUtil.play(plugin, player, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.1f);
            }
            case ALREADY_REGISTERED -> {
                plugin.getSessionManager().setRegistered(uuid, true);
                ChatUtil.send(player, plugin.getMessageManager().get(
                        player, "auth.already-registered", "&eTài khoản đã tồn tại! Dùng: &f/l <mật_khẩu>"));
            }
            case USERNAME_CASE_MISMATCH -> ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "auth.case-mismatch", "&cTài khoản đã đăng ký với kiểu chữ hoa/thường khác."));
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

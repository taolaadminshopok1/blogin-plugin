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
 * Lệnh đăng nhập siêu gọn: /l <mật_khẩu> [mã_2fa] (100% async, có chống spam/race).
 */
public class LoginCommand implements CommandExecutor {
    private final Blogin plugin;

    public LoginCommand(Blogin plugin) {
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
        if (args.length < 1) {
            ChatUtil.send(player, plugin.getMessageManager().get(player, "auth.usage-login", "&eDùng: &f/l <mật_khẩu> [mã_2fa]"));
            return true;
        }
        if (!plugin.getSessionManager().tryBeginAttempt(uuid, System.currentTimeMillis())) {
            ChatUtil.send(player, plugin.getMessageManager().get(player, "auth.too-fast", "&eThao tác quá nhanh, thử lại sau giây lát."));
            return true;
        }

        String password = args[0];
        String totp = args.length >= 2 ? args[1] : null;
        String ip = player.getAddress() != null && player.getAddress().getAddress() != null
                ? player.getAddress().getAddress().getHostAddress() : "unknown";

        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().login(uuid, player.getName(), password, totp, ip),
                result -> {
                    plugin.getSessionManager().endAttempt(uuid);
                    if (!player.isOnline()) return;
                    handleResult(player, result, ip);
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

    private void handleResult(Player player, AuthResult result, String ip) {
        UUID uuid = player.getUniqueId();
        switch (result) {
            case SUCCESS -> {
                plugin.getSessionManager().markAuthenticated(uuid);
                plugin.getInventoryVault().restore(player, false);
                PlayerRestrictionUtil.release(plugin, player);
                ChatUtil.send(player, plugin.getMessageManager().get(
                        player, "auth.login-ok", "&a✔ Đăng nhập thành công!"));
                PlayerRestrictionUtil.sendActionBar(plugin, player, plugin.getMessageManager().get(
                        player, "ui.welcome-back", "&a✔ Chào mừng {player}!", "player", player.getName()));
                SoundUtil.play(plugin, player, Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.4f);
                remindStaff2FA(player);
            }
            case WRONG_PASSWORD -> {
                int remain = plugin.getAuthManager().getRemainingAttempts(player.getName(), ip);
                ChatUtil.send(player, plugin.getMessageManager().get(
                        player, "auth.wrong-password", "&c✖ Sai mật khẩu! Còn &f{remaining}&c lần thử.",
                        "remaining", String.valueOf(remain)));
                SoundUtil.play(plugin, player, Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
            }
            case ACCOUNT_LOCKED -> {
                long sec = plugin.getAuthManager().getLockRemainingSeconds(player.getName(), ip);
                ChatUtil.send(player, plugin.getMessageManager().get(
                        player, "auth.locked", "&c⛔ Tạm khoá do nhập sai nhiều lần. Thử lại sau &f{time}s&c.",
                        "time", String.valueOf(sec)));
                SoundUtil.play(plugin, player, Sound.ENTITY_VILLAGER_NO, 0.8f, 0.7f);
            }
            case NOT_REGISTERED -> {
                plugin.getSessionManager().setRegistered(uuid, false);
                String usage = plugin.getAuthConfig().requireConfirmPassword()
                        ? "/reg <mật_khẩu> <nhập_lại>" : "/reg <mật_khẩu>";
                ChatUtil.send(player, plugin.getMessageManager().get(
                        player, "auth.not-registered", "&eChưa có tài khoản! Dùng: &f{usage}", "usage", usage));
            }
            case TOTP_REQUIRED -> {
                plugin.getSessionManager().setAwaiting2FA(uuid, true);
                ChatUtil.send(player, plugin.getMessageManager().get(
                        player, "twofa.required", "&e🔐 Tài khoản bật 2FA. Nhập: &f/l <mật_khẩu> <mã_6_số>"));
            }
            case TOTP_INVALID -> {
                ChatUtil.send(player, plugin.getMessageManager().get(
                        player, "twofa.invalid", "&c✖ Mã 2FA không đúng."));
                SoundUtil.play(plugin, player, Sound.ENTITY_VILLAGER_NO, 0.8f, 0.9f);
            }
            case USERNAME_CASE_MISMATCH -> {
                ChatUtil.send(player, plugin.getMessageManager().get(
                        player, "auth.case-mismatch", "&cTài khoản đã đăng ký với kiểu chữ hoa/thường khác."));
            }
            default -> ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "error.generic", "&cĐã xảy ra lỗi, vui lòng thử lại."));
        }
    }

    private void remindStaff2FA(Player player) {
        if (!plugin.getAuthConfig().twoFactorEnabled() || !plugin.getAuthConfig().twoFactorRequireForStaff()) return;
        if (!player.hasPermission("blogin.staff") && !player.hasPermission("blogin.admin")) return;
        if (!plugin.getSessionManager().markReminded2FA(player.getUniqueId())) return;
        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().getPlayerDAO().getPlayerDataByUuid(player.getUniqueId()),
                data -> {
                    if (player.isOnline() && data != null && !data.totpEnabled()) {
                        ChatUtil.send(player, plugin.getMessageManager().get(
                                player, "twofa.staff-reminder",
                                "&e⚠ Bạn thuộc nhóm staff — hãy bật 2FA: &f/2fa on"));
                    }
                }
        );
    }
}

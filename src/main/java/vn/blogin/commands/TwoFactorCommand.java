package vn.blogin.commands;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import vn.blogin.Blogin;
import vn.blogin.managers.AuthManager.TwoFactorActionResult;
import vn.blogin.utils.ChatUtil;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 2FA tối giản 1–2 bước kèm click-to-copy secret và tab-completion:
 *   /2fa            -> xem trạng thái ngắn gọn
 *   /2fa on         -> nhận secret (click copy) + nhập mã 6 số
 *   /2fa <6_số>     -> xác nhận bật ngay (hoặc /2fa confirm <6_số>)
 *   /2fa off <6_số> -> tắt 2FA
 *   /2fa forget     -> xoá IP tin cậy hiện tại
 */
public class TwoFactorCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBCOMMANDS = List.of("on", "off", "status", "forget");

    private final Blogin plugin;

    public TwoFactorCommand(Blogin plugin) {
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
        if (!plugin.getAuthConfig().twoFactorEnabled()) {
            ChatUtil.send(player, plugin.getMessageManager().get(player, "twofa.disabled-global", "&72FA hiện đang tắt trên server."));
            return true;
        }

        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            showStatus(player);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        // Cho phép xác nhận nhanh bằng "/2fa 123456" không cần gõ "confirm"
        if (sub.matches("\\d{6}") && plugin.getSessionManager().hasPendingTotpSecret(uuid)) {
            confirmEnable(player, sub);
            return true;
        }

        switch (sub) {
            case "on", "enable", "bat" -> startEnable(player);
            case "confirm" -> {
                if (args.length < 2) {
                    ChatUtil.send(player, plugin.getMessageManager().get(player, "twofa.usage-confirm", "&eDùng: &f/2fa <mã_6_số>"));
                    return true;
                }
                confirmEnable(player, args[1]);
            }
            case "off", "disable", "tat" -> {
                if (args.length < 2) {
                    ChatUtil.send(player, plugin.getMessageManager().get(player, "twofa.usage-off", "&eDùng: &f/2fa off <mã_6_số>"));
                    return true;
                }
                disable(player, args[1]);
            }
            case "forget" -> {
                plugin.getDatabaseManager().runAsync(
                        () -> plugin.getAuthManager().getPlayerDAO().updateTrustedIp(uuid, null, 0L),
                        ok -> {
                            if (player.isOnline()) {
                                ChatUtil.send(player, plugin.getMessageManager().get(
                                        player, "twofa.trust-cleared", "&a✔ Đã xoá thiết bị/IP tin cậy 2FA."));
                            }
                        }
                );
            }
            default -> showStatus(player);
        }
        return true;
    }

    private void startEnable(Player player) {
        UUID uuid = player.getUniqueId();
        String secret = plugin.getAuthManager().generateTotpSecret();
        plugin.getSessionManager().setPendingTotpSecret(uuid, secret);
        String prefix = plugin.getMessageManager().get(
                player, "twofa.setup-secret", "&e① Thêm mã vào app 2FA &7(bấm để sao chép)&e: ");
        String hover = plugin.getMessageManager().get(player, "twofa.click-copy", "&aBấm để sao chép secret");
        ChatUtil.sendCopyable(player, prefix, secret, hover);
        ChatUtil.send(player, plugin.getMessageManager().get(
                player, "twofa.setup-step2", "&e② Xác nhận bằng lệnh: &f/2fa <mã_6_số>"));
    }

    private void confirmEnable(Player player, String code) {
        UUID uuid = player.getUniqueId();
        String pending = plugin.getSessionManager().getPendingTotpSecret(uuid);
        String ip = player.getAddress() != null && player.getAddress().getAddress() != null
                ? player.getAddress().getAddress().getHostAddress() : "unknown";
        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().confirmEnable2FA(uuid, pending, code, ip),
                res -> {
                    if (!player.isOnline()) return;
                    if (res == TwoFactorActionResult.ENABLED) {
                        plugin.getSessionManager().setPendingTotpSecret(uuid, null);
                        ChatUtil.send(player, plugin.getMessageManager().get(
                                player, "twofa.enabled", "&a✔ Đã bật 2FA! IP hiện tại sẽ được tin cậy tạm thời."));
                    } else if (res == TwoFactorActionResult.NO_PENDING_SETUP) {
                        ChatUtil.send(player, plugin.getMessageManager().get(
                                player, "twofa.no-pending", "&eHãy gõ &f/2fa on&e trước."));
                    } else if (res == TwoFactorActionResult.INVALID_CODE) {
                        ChatUtil.send(player, plugin.getMessageManager().get(
                                player, "twofa.invalid", "&c✖ Mã 2FA không đúng."));
                    } else {
                        ChatUtil.send(player, plugin.getMessageManager().get(
                                player, "error.generic", "&cĐã xảy ra lỗi, vui lòng thử lại."));
                    }
                }
        );
    }

    private void disable(Player player, String code) {
        UUID uuid = player.getUniqueId();
        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().disable2FA(uuid, code),
                res -> {
                    if (!player.isOnline()) return;
                    if (res == TwoFactorActionResult.DISABLED) {
                        ChatUtil.send(player, plugin.getMessageManager().get(
                                player, "twofa.disabled", "&a✔ Đã tắt 2FA."));
                    } else if (res == TwoFactorActionResult.INVALID_CODE) {
                        ChatUtil.send(player, plugin.getMessageManager().get(
                                player, "twofa.invalid", "&c✖ Mã 2FA không đúng."));
                    } else {
                        ChatUtil.send(player, plugin.getMessageManager().get(
                                player, "error.generic", "&cĐã xảy ra lỗi, vui lòng thử lại."));
                    }
                }
        );
    }

    private void showStatus(Player player) {
        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().getPlayerDAO().getPlayerDataByUuid(player.getUniqueId()),
                data -> {
                    if (!player.isOnline()) return;
                    boolean on = data != null && data.totpEnabled();
                    if (on) {
                        ChatUtil.send(player, plugin.getMessageManager().get(
                                player, "twofa.status-on", "&a2FA: Đang bật &8| &7Tắt: &f/2fa off <mã> &8| &f/2fa forget"));
                    } else {
                        ChatUtil.send(player, plugin.getMessageManager().get(
                                player, "twofa.status-off", "&72FA: Đang tắt &8| &7Bật nhanh: &f/2fa on"));
                    }
                }
        );
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return SUBCOMMANDS.stream().filter(s -> s.startsWith(prefix)).toList();
        }
        return List.of();
    }
}

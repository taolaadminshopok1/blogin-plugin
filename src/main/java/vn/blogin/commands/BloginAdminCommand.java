package vn.blogin.commands;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import vn.blogin.Blogin;
import vn.blogin.database.PlayerDAO.PlayerData;
import vn.blogin.managers.AuthManager.AuthResult;
import vn.blogin.managers.AuthManager.TwoFactorActionResult;
import vn.blogin.utils.ChatUtil;
import vn.blogin.utils.PlayerRestrictionUtil;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Lệnh quản trị /blogin gọn nhẹ, 100% async DB/BCrypt, đầy đủ Tab-Completion:
 * force, reset, unregister, 2fa, unlock, info, list, status, reload, lang.
 */
public class BloginAdminCommand implements CommandExecutor, TabCompleter {
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.systemDefault());
    private static final List<String> ADMIN_SUBS = List.of(
            "force", "reset", "unregister", "2fa", "unlock", "info", "list", "status", "reload", "lang"
    );
    private static final List<String> TWOFA_ACTIONS = List.of("toggle", "on", "off", "reset");

    private final Blogin plugin;
    private final LanguageCommand languageCommand;

    public BloginAdminCommand(Blogin plugin, LanguageCommand languageCommand) {
        this.plugin = plugin;
        this.languageCommand = languageCommand;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("lang") || sub.equals("language")) {
            // Sửa lỗi cũ: cắt bỏ args[0] trước khi chuyển sang LanguageCommand
            String[] langArgs = Arrays.copyOfRange(args, 1, args.length);
            return languageCommand.onCommand(sender, cmd, label, langArgs);
        }
        if (!sender.hasPermission("blogin.admin")) {
            ChatUtil.send(sender, plugin.getMessageManager().get(sender, "admin.no-perm", "&c✖ Bạn không có quyền dùng lệnh này."));
            return true;
        }

        switch (sub) {
            case "reload" -> {
                plugin.reloadPluginConfig();
                ChatUtil.send(sender, plugin.getMessageManager().get(sender, "admin.reloaded", "&a✔ Đã tải lại cấu hình & ngôn ngữ."));
            }
            case "force", "forcelogin" -> handleForce(sender, args);
            case "reset", "resetpassword" -> handleReset(sender, args);
            case "unregister", "delete" -> handleUnregister(sender, args);
            case "2fa" -> handle2FA(sender, args);
            case "unlock" -> handleUnlock(sender, args);
            case "info" -> handleInfo(sender, args);
            case "list" -> handleList(sender, args);
            case "status" -> handleStatus(sender);
            default -> sendHelp(sender);
        }
        return true;
    }

    private void handleForce(CommandSender sender, String[] args) {
        if (args.length < 2) {
            ChatUtil.send(sender, "&eDùng: &f/blogin force <player>");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            ChatUtil.send(sender, plugin.getMessageManager().get(
                    sender, "admin.not-online", "&cNgười chơi không online: &f{player}", "player", args[1]));
            return;
        }
        String ip = target.getAddress() != null && target.getAddress().getAddress() != null
                ? target.getAddress().getAddress().getHostAddress() : "unknown";
        plugin.getSessionManager().markAuthenticated(target.getUniqueId());
        plugin.getInventoryVault().restore(target, false);
        PlayerRestrictionUtil.release(plugin, target);
        plugin.getDatabaseManager().runAsync(() -> plugin.getAuthManager().touchSession(target.getUniqueId(), ip));

        ChatUtil.send(sender, plugin.getMessageManager().get(
                sender, "admin.force-ok", "&a✔ Đã cho phép &f{player}&a vào game.", "player", target.getName()));
        ChatUtil.send(target, plugin.getMessageManager().get(
                target, "auth.forced-login", "&a✔ Admin đã xác thực phiên cho bạn."));
    }

    private void handleReset(CommandSender sender, String[] args) {
        if (args.length < 3) {
            ChatUtil.send(sender, "&eDùng: &f/blogin reset <player> <mật_khẩu_mới>");
            return;
        }
        String targetName = args[1];
        String newPass = args[2];
        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().adminResetPassword(targetName, newPass),
                res -> {
                    if (res == AuthResult.SUCCESS) {
                        ChatUtil.send(sender, plugin.getMessageManager().get(
                                sender, "admin.reset-ok", "&a✔ Đã đổi mật khẩu cho &f{player}&a.", "player", targetName));
                        Player online = Bukkit.getPlayerExact(targetName);
                        if (online != null) {
                            String ip = online.getAddress() != null && online.getAddress().getAddress() != null
                                    ? online.getAddress().getAddress().getHostAddress() : "unknown";
                            plugin.getSessionManager().createSession(online.getUniqueId(), ip);
                            plugin.getSessionManager().setRegistered(online.getUniqueId(), true);
                            PlayerRestrictionUtil.applyPreAuth(plugin, online);
                            plugin.getInventoryVault().hideSafely(online);
                            ChatUtil.send(online, plugin.getMessageManager().get(
                                    online, "auth.admin-reset-notify", "&eMật khẩu đã được admin đặt lại. Hãy đăng nhập lại."));
                        }
                    } else if (res == AuthResult.PLAYER_NOT_FOUND) {
                        ChatUtil.send(sender, plugin.getMessageManager().get(
                                sender, "admin.not-found", "&cKhông tìm thấy tài khoản: &f{player}", "player", targetName));
                    } else {
                        ChatUtil.send(sender, plugin.getMessageManager().get(
                                sender, "admin.reset-invalid", "&cMật khẩu mới không hợp lệ theo chính sách hiện tại."));
                    }
                }
        );
    }

    private void handleUnregister(CommandSender sender, String[] args) {
        if (args.length < 2) {
            ChatUtil.send(sender, "&eDùng: &f/blogin unregister <player>");
            return;
        }
        String targetName = args[1];
        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().getPlayerDAO().deletePlayer(targetName),
                deleted -> {
                    if (!Boolean.TRUE.equals(deleted)) {
                        ChatUtil.send(sender, plugin.getMessageManager().get(
                                sender, "admin.not-found", "&cKhông tìm thấy tài khoản: &f{player}", "player", targetName));
                        return;
                    }
                    ChatUtil.send(sender, plugin.getMessageManager().get(
                            sender, "admin.unregister-ok", "&a✔ Đã xoá tài khoản &f{player}&a.", "player", targetName));
                    Player online = Bukkit.getPlayerExact(targetName);
                    if (online != null) {
                        plugin.getInventoryVault().restore(online, false);
                        plugin.getSessionManager().cleanup(online.getUniqueId());
                        online.kick(ChatUtil.parse(plugin.getMessageManager().get(
                                online, "auth.admin-deleted-kick", "&cTài khoản của bạn đã bị admin xoá.")));
                    }
                }
        );
    }

    private void handle2FA(CommandSender sender, String[] args) {
        if (args.length < 2) {
            ChatUtil.send(sender, "&eDùng: &f/blogin 2fa <player> [toggle|on|off|reset]");
            return;
        }
        String targetName = args[1];
        String action = args.length >= 3 ? args[2].toLowerCase(Locale.ROOT) : "toggle";
        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().adminSet2FA(targetName, action),
                res -> {
                    switch (res) {
                        case ENABLED -> ChatUtil.send(sender, plugin.getMessageManager().get(
                                sender, "admin.twofa-on", "&a✔ Đã bật 2FA cho &f{player}&a.", "player", targetName));
                        case DISABLED -> ChatUtil.send(sender, plugin.getMessageManager().get(
                                sender, "admin.twofa-off", "&a✔ Đã tắt/reset 2FA cho &f{player}&a.", "player", targetName));
                        case NO_SECRET -> ChatUtil.send(sender, plugin.getMessageManager().get(
                                sender, "admin.twofa-no-secret", "&eNgười chơi chưa thiết lập secret 2FA (hoặc không tồn tại)."));
                        default -> ChatUtil.send(sender, "&eDùng: &f/blogin 2fa <player> [toggle|on|off|reset]");
                    }
                }
        );
    }

    private void handleUnlock(CommandSender sender, String[] args) {
        if (args.length < 2) {
            ChatUtil.send(sender, "&eDùng: &f/blogin unlock <player>");
            return;
        }
        String targetName = args[1];
        Player online = Bukkit.getPlayerExact(targetName);
        String ip = online != null && online.getAddress() != null && online.getAddress().getAddress() != null
                ? online.getAddress().getAddress().getHostAddress() : "unknown";
        plugin.getDatabaseManager().runAsync(
                () -> {
                    plugin.getAuthManager().adminUnlock(targetName, ip);
                    return true;
                },
                ok -> ChatUtil.send(sender, plugin.getMessageManager().get(
                        sender, "admin.unlock-ok", "&a✔ Đã mở khoá brute-force cho &f{player}&a.", "player", targetName))
        );
    }

    private void handleInfo(CommandSender sender, String[] args) {
        if (args.length < 2) {
            ChatUtil.send(sender, "&eDùng: &f/blogin info <player>");
            return;
        }
        String targetName = args[1];
        plugin.getDatabaseManager().runAsync(
                () -> plugin.getAuthManager().getPlayerDAO().getPlayerData(targetName),
                data -> {
                    if (data == null) {
                        ChatUtil.send(sender, plugin.getMessageManager().get(
                                sender, "admin.not-found", "&cKhông tìm thấy tài khoản: &f{player}", "player", targetName));
                        return;
                    }
                    Player online = Bukkit.getPlayerExact(data.displayName());
                    boolean auth = online != null && plugin.getSessionManager().isAuthenticated(online.getUniqueId());
                    String lastLogin = data.lastLogin() == 0 ? "-" : TIME_FMT.format(Instant.ofEpochMilli(data.lastLogin()));
                    ChatUtil.send(sender, "&6Blogin &8| &f" + data.displayName()
                            + " &8| &7Online: " + (auth ? "&a✔" : "&c✘")
                            + " &8| &72FA: " + (data.totpEnabled() ? "&aBật" : "&7Tắt")
                            + " &8| &7IP: &f" + (data.lastIp() == null ? "-" : data.lastIp())
                            + " &8| &7Login: &f" + data.loginCount() + " &8(" + lastLogin + ")");
                }
        );
    }

    private void handleList(CommandSender sender, String[] args) {
        int page = args.length >= 2 ? parseInt(args[1], 1) : 1;
        int perPage = 10;
        plugin.getDatabaseManager().runAsync(
                () -> {
                    int total = plugin.getAuthManager().getPlayerDAO().countPlayers();
                    int maxPage = Math.max(1, (total + perPage - 1) / perPage);
                    int cur = Math.max(1, Math.min(page, maxPage));
                    List<PlayerData> rows = plugin.getAuthManager().getPlayerDAO()
                            .listPlayers(perPage, (cur - 1) * perPage);
                    return new PageResult(cur, maxPage, rows);
                },
                res -> {
                    ChatUtil.send(sender, "&6Tài khoản &7(" + res.current() + "/" + res.max() + ")");
                    for (PlayerData d : res.rows()) {
                        ChatUtil.send(sender, "&8• &f" + d.displayName()
                                + " &8| &72FA: " + (d.totpEnabled() ? "&a✔" : "&7✘")
                                + " &8| &7Lần: &f" + d.loginCount());
                    }
                }
        );
    }

    private void handleStatus(CommandSender sender) {
        var cfg = plugin.getAuthConfig();
        plugin.getDatabaseManager().runAsync(
                () -> new StatusSnapshot(
                        plugin.getAuthManager().getPlayerDAO().countPlayers(),
                        plugin.getAuthManager().getPlayerDAO().countTotpEnabled(),
                        plugin.getAuthManager().getPlayerDAO().countRecentLogins(24)
                ),
                snap -> {
                    long authOnline = Bukkit.getOnlinePlayers().stream()
                            .filter(p -> plugin.getSessionManager().isAuthenticated(p.getUniqueId()))
                            .count();
                    ChatUtil.send(sender, "&6Blogin v" + plugin.getDescription().getVersion()
                            + " &8| &7DB: &f" + plugin.getDatabaseManager().getType()
                            + " &8| &7TK: &f" + snap.total()
                            + " &8| &72FA: &f" + snap.totp()
                            + " &8| &724h: &f" + snap.recent24h()
                            + " &8| &7Online: &a" + authOnline + "&7/&f" + Bukkit.getOnlinePlayers().size()
                            + " &8| &7Session: &f" + (cfg.sessionEnabled() ? cfg.sessionDurationMinutes() + "m" : "off")
                            + " &8| &7BCrypt: &f" + cfg.bcryptCost());
                }
        );
    }

    private void sendHelp(CommandSender sender) {
        if (!sender.hasPermission("blogin.admin")) {
            ChatUtil.send(sender, "&eDùng: &f/lang <mã> &7hoặc &f/l <mật_khẩu>");
            return;
        }
        ChatUtil.send(sender, "&6Blogin Admin &8— &f/blogin <force|reset|unregister|2fa|unlock|info|list|status|reload|lang>");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            if (!sender.hasPermission("blogin.admin")) {
                return List.of("lang").stream().filter(s -> s.startsWith(prefix)).toList();
            }
            return ADMIN_SUBS.stream().filter(s -> s.startsWith(prefix)).toList();
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("lang") || sub.equals("language")) {
            return languageCommand.onTabComplete(sender, cmd, alias, Arrays.copyOfRange(args, 1, args.length));
        }
        if (!sender.hasPermission("blogin.admin")) return List.of();
        if (args.length == 2 && List.of("force", "forcelogin", "reset", "resetpassword",
                "unregister", "delete", "2fa", "unlock", "info").contains(sub)) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        if (args.length == 3 && sub.equals("2fa")) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return TWOFA_ACTIONS.stream().filter(s -> s.startsWith(prefix)).toList();
        }
        return List.of();
    }

    private int parseInt(String value, int def) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    private record PageResult(int current, int max, List<PlayerData> rows) { }
    private record StatusSnapshot(int total, int totp, int recent24h) { }
}

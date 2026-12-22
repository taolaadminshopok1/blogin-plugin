package vn.blogin.placeholder;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import vn.blogin.Blogin;
import vn.blogin.database.PlayerDAO.PlayerData;

/**
 * PlaceholderAPI expansion 100% non-blocking (chỉ đọc từ RAM/cache, không bao giờ query DB trên main thread).
 */
public class BloginPlaceholder extends PlaceholderExpansion {
    private final Blogin plugin;

    public BloginPlaceholder(Blogin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getIdentifier() {
        return "blogin";
    }

    @Override
    public String getAuthor() {
        return "BloginVN";
    }

    @Override
    public String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        if (params == null) return "";
        String key = params.toLowerCase();
        var dao = plugin.getAuthManager().getPlayerDAO();

        switch (key) {
            case "total_players" -> {
                Integer cached = dao.getCachedCount("total");
                return cached == null ? "0" : String.valueOf(cached);
            }
            case "totp_enabled_count" -> {
                Integer cached = dao.getCachedCount("totp");
                return cached == null ? "0" : String.valueOf(cached);
            }
            case "version" -> {
                return plugin.getDescription().getVersion();
            }
            default -> { }
        }

        if (player == null) return "";
        if (player.isOnline() && player.getPlayer() != null) {
            Player online = player.getPlayer();
            var sm = plugin.getSessionManager();
            String ip = online.getAddress() != null
                    ? online.getAddress().getAddress().getHostAddress() : "unknown";
            switch (key) {
                case "authenticated" -> {
                    return sm.isAuthenticated(online.getUniqueId()) ? "yes" : "no";
                }
                case "timeout" -> {
                    return String.valueOf(sm.getRemainingTime(online.getUniqueId()));
                }
                case "remaining_attempts" -> {
                    return String.valueOf(plugin.getAuthManager().getRemainingAttempts(online.getName(), ip));
                }
                case "lock_remaining" -> {
                    return String.valueOf(plugin.getAuthManager().getLockRemainingSeconds(online.getName(), ip));
                }
                case "ip_current" -> {
                    return ip;
                }
                default -> { }
            }
        }

        PlayerData data = dao.getCachedPlayerData(player.getName());
        if (data == null) return key.equals("registered") ? "no" : "";
        return switch (key) {
            case "registered" -> "yes";
            case "2fa" -> data.totpEnabled() ? "yes" : "no";
            case "ip" -> data.lastIp() == null ? "" : data.lastIp();
            case "logins" -> String.valueOf(data.loginCount());
            case "last_login" -> String.valueOf(data.lastLogin());
            case "registered_at" -> String.valueOf(data.registrationDate());
            default -> null;
        };
    }
}

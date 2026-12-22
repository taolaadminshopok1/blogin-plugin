package vn.blogin.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * DAO tài khoản người chơi: kiểm tra tên không phân biệt hoa/thường, lưu phiên tự động
 * và IP tin cậy cho 2FA, kèm bộ đệm RAM chỉ-đọc cho PlaceholderAPI (không block TPS).
 */
public class PlayerDAO {
    private static final long CACHE_TTL_MS = 30_000L;

    private final DatabaseManager db;
    private final Logger log;
    private final Map<String, CachedEntry<PlayerData>> dataCache = new ConcurrentHashMap<>();
    private final Map<String, CachedEntry<Integer>> countCache = new ConcurrentHashMap<>();

    public PlayerDAO(DatabaseManager db, Logger log) {
        this.db = db;
        this.log = log != null ? log : Logger.getLogger("Blogin");
    }

    public boolean createPlayer(UUID uuid, String name, String passwordHash, String ip, long sessionUntil) {
        if (uuid == null || name == null || passwordHash == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        String sql = "INSERT INTO blogin_players "
                + "(uuid, name, display_name, password_hash, last_ip, session_until, registration_date, last_login, login_count) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1)";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setString(2, lower);
            ps.setString(3, name);
            ps.setString(4, passwordHash);
            ps.setString(5, ip);
            ps.setLong(6, sessionUntil);
            ps.setLong(7, now);
            ps.setLong(8, now);
            boolean created = ps.executeUpdate() > 0;
            if (created) {
                invalidateCountCache();
                invalidateCache(lower);
            }
            return created;
        } catch (SQLException e) {
            log.warning("✖ Lỗi tạo tài khoản " + name + ": " + e.getMessage());
            return false;
        }
    }

    public boolean updatePassword(UUID uuid, String name, String newHash) {
        String sql = "UPDATE blogin_players SET password_hash = ?, session_until = 0, "
                + "trusted_ip = NULL, trusted_until = 0 WHERE uuid = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newHash);
            ps.setString(2, uuid.toString());
            boolean updated = ps.executeUpdate() > 0;
            if (updated) invalidateCache(name);
            return updated;
        } catch (SQLException e) {
            log.warning("✖ Lỗi cập nhật mật khẩu: " + e.getMessage());
            return false;
        }
    }

    /** Chỉ nâng cấp hash BCrypt, giữ nguyên session, IP tin cậy và login_count. */
    public boolean rehashPasswordOnly(UUID uuid, String name, String newHash) {
        String sql = "UPDATE blogin_players SET password_hash = ? WHERE uuid = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newHash);
            ps.setString(2, uuid.toString());
            boolean updated = ps.executeUpdate() > 0;
            if (updated) invalidateCache(name);
            return updated;
        } catch (SQLException e) {
            log.warning("✖ Lỗi re-hash mật khẩu: " + e.getMessage());
            return false;
        }
    }

    public boolean updateTotp(UUID uuid, String encryptedSecret, boolean enabled) {
        String sql = "UPDATE blogin_players SET totp_secret = ?, totp_enabled = ?, "
                + "trusted_ip = NULL, trusted_until = 0 WHERE uuid = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (encryptedSecret == null) {
                ps.setNull(1, Types.VARCHAR);
            } else {
                ps.setString(1, encryptedSecret);
            }
            ps.setBoolean(2, enabled);
            ps.setString(3, uuid.toString());
            boolean updated = ps.executeUpdate() > 0;
            if (updated) {
                invalidateCacheByUuid(uuid);
                invalidateCountCache();
            }
            return updated;
        } catch (SQLException e) {
            log.warning("✖ Lỗi cập nhật 2FA: " + e.getMessage());
            return false;
        }
    }

    public boolean setTotpEnabled(UUID uuid, boolean enabled) {
        String sql = "UPDATE blogin_players SET totp_enabled = ?, trusted_ip = NULL, trusted_until = 0 WHERE uuid = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBoolean(1, enabled);
            ps.setString(2, uuid.toString());
            boolean updated = ps.executeUpdate() > 0;
            if (updated) {
                invalidateCacheByUuid(uuid);
                invalidateCountCache();
            }
            return updated;
        } catch (SQLException e) {
            log.warning("✖ Lỗi cập nhật trạng thái 2FA: " + e.getMessage());
            return false;
        }
    }

    public boolean updateLoginInfo(UUID uuid, String ip, long sessionUntil) {
        String sql = "UPDATE blogin_players SET last_login = ?, last_ip = ?, session_until = ?, "
                + "login_count = login_count + 1 WHERE uuid = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setString(2, ip);
            ps.setLong(3, sessionUntil);
            ps.setString(4, uuid.toString());
            boolean updated = ps.executeUpdate() > 0;
            if (updated) invalidateCacheByUuid(uuid);
            return updated;
        } catch (SQLException e) {
            log.warning("✖ Lỗi cập nhật đăng nhập: " + e.getMessage());
            return false;
        }
    }

    public boolean updateTrustedIp(UUID uuid, String ip, long trustedUntil) {
        String sql = "UPDATE blogin_players SET trusted_ip = ?, trusted_until = ? WHERE uuid = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (ip == null) {
                ps.setNull(1, Types.VARCHAR);
            } else {
                ps.setString(1, ip);
            }
            ps.setLong(2, trustedUntil);
            ps.setString(3, uuid.toString());
            boolean updated = ps.executeUpdate() > 0;
            if (updated) invalidateCacheByUuid(uuid);
            return updated;
        } catch (SQLException e) {
            log.warning("✖ Lỗi cập nhật IP tin cậy 2FA: " + e.getMessage());
            return false;
        }
    }

    public boolean clearSession(UUID uuid) {
        String sql = "UPDATE blogin_players SET session_until = 0 WHERE uuid = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            boolean updated = ps.executeUpdate() > 0;
            if (updated) invalidateCacheByUuid(uuid);
            return updated;
        } catch (SQLException e) {
            log.warning("✖ Lỗi xoá phiên đăng nhập: " + e.getMessage());
            return false;
        }
    }

    public boolean isRegistered(String name) {
        return getPlayerData(name) != null;
    }

    public PlayerData getPlayerData(String name) {
        if (name == null || name.isBlank()) return null;
        String key = name.toLowerCase(Locale.ROOT);
        String sql = "SELECT * FROM blogin_players WHERE LOWER(name) = ? LIMIT 1";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    PlayerData data = readPlayerData(rs);
                    dataCache.put(key, new CachedEntry<>(data, System.currentTimeMillis()));
                    return data;
                }
            }
        } catch (SQLException e) {
            log.warning("✖ Lỗi đọc tài khoản " + name + ": " + e.getMessage());
        }
        return null;
    }

    public PlayerData getPlayerDataByUuid(UUID uuid) {
        if (uuid == null) return null;
        String sql = "SELECT * FROM blogin_players WHERE uuid = ? LIMIT 1";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    PlayerData data = readPlayerData(rs);
                    dataCache.put(data.name().toLowerCase(Locale.ROOT),
                            new CachedEntry<>(data, System.currentTimeMillis()));
                    return data;
                }
            }
        } catch (SQLException e) {
            log.warning("✖ Lỗi đọc tài khoản theo UUID: " + e.getMessage());
        }
        return null;
    }

    /** Đọc cache không bao giờ chạm database (an toàn cho Main Thread / PlaceholderAPI). */
    public PlayerData getCachedPlayerData(String name) {
        if (name == null || name.isBlank()) return null;
        String key = name.toLowerCase(Locale.ROOT);
        CachedEntry<PlayerData> entry = dataCache.get(key);
        if (entry == null) return null;
        if (System.currentTimeMillis() - entry.cachedAt() > CACHE_TTL_MS) {
            dataCache.remove(key, entry);
            return null;
        }
        return entry.value();
    }

    public Integer getCachedCount(String key) {
        CachedEntry<Integer> entry = countCache.get(key);
        if (entry == null) return null;
        if (System.currentTimeMillis() - entry.cachedAt() > CACHE_TTL_MS) {
            countCache.remove(key, entry);
            return null;
        }
        return entry.value();
    }

    public boolean deletePlayer(String name) {
        if (name == null || name.isBlank()) return false;
        String key = name.toLowerCase(Locale.ROOT);
        String sql = "DELETE FROM blogin_players WHERE LOWER(name) = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, key);
            boolean deleted = ps.executeUpdate() > 0;
            if (deleted) {
                invalidateCountCache();
                invalidateCache(key);
            }
            return deleted;
        } catch (SQLException e) {
            log.warning("✖ Lỗi xoá tài khoản " + name + ": " + e.getMessage());
            return false;
        }
    }

    public List<PlayerData> listPlayers(int limit, int offset) {
        String sql = "SELECT * FROM blogin_players ORDER BY last_login DESC LIMIT ? OFFSET ?";
        List<PlayerData> list = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, limit));
            ps.setInt(2, Math.max(0, offset));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(readPlayerData(rs));
                }
            }
        } catch (SQLException e) {
            log.warning("✖ Lỗi lấy danh sách tài khoản: " + e.getMessage());
        }
        return list;
    }

    public int countPlayers() {
        int count = countScalar("SELECT COUNT(*) FROM blogin_players", null);
        countCache.put("total", new CachedEntry<>(count, System.currentTimeMillis()));
        return count;
    }

    public int countTotpEnabled() {
        int count = countScalar("SELECT COUNT(*) FROM blogin_players WHERE totp_enabled = 1", null);
        countCache.put("totp", new CachedEntry<>(count, System.currentTimeMillis()));
        return count;
    }

    public int countRecentLogins(int hours) {
        long since = System.currentTimeMillis() - (hours * 3600_000L);
        return countScalar("SELECT COUNT(*) FROM blogin_players WHERE last_login >= ?", since);
    }

    public void invalidateCache(String name) {
        if (name != null) dataCache.remove(name.toLowerCase(Locale.ROOT));
    }

    public void invalidateCacheByUuid(UUID uuid) {
        if (uuid == null) return;
        dataCache.entrySet().removeIf(entry -> uuid.equals(entry.getValue().value().uuid()));
    }

    public void invalidateCountCache() {
        countCache.clear();
    }

    public void cleanupExpiredCache() {
        long now = System.currentTimeMillis();
        dataCache.entrySet().removeIf(e -> now - e.getValue().cachedAt() > CACHE_TTL_MS);
        countCache.entrySet().removeIf(e -> now - e.getValue().cachedAt() > CACHE_TTL_MS);
    }

    private int countScalar(String sql, Long param) {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (param != null) ps.setLong(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return rs.getInt(1);
            }
        } catch (SQLException e) {
            log.warning("✖ Lỗi truy vấn thống kê: " + e.getMessage());
        }
        return 0;
    }

    private PlayerData readPlayerData(ResultSet rs) throws SQLException {
        String storedName = rs.getString("name");
        String displayName = safeString(rs, "display_name");
        if (displayName == null || displayName.isBlank()) {
            displayName = storedName;
        }
        return new PlayerData(
                UUID.fromString(rs.getString("uuid")),
                storedName,
                displayName,
                rs.getString("password_hash"),
                rs.getString("totp_secret"),
                rs.getBoolean("totp_enabled"),
                rs.getString("last_ip"),
                safeLong(rs, "session_until"),
                safeString(rs, "trusted_ip"),
                safeLong(rs, "trusted_until"),
                rs.getLong("registration_date"),
                rs.getLong("last_login"),
                rs.getLong("login_count")
        );
    }

    private String safeString(ResultSet rs, String col) {
        try {
            return rs.getString(col);
        } catch (SQLException ignored) {
            return null;
        }
    }

    private long safeLong(ResultSet rs, String col) {
        try {
            return rs.getLong(col);
        } catch (SQLException ignored) {
            return 0L;
        }
    }

    private record CachedEntry<T>(T value, long cachedAt) { }

    public record PlayerData(
            UUID uuid,
            String name,
            String displayName,
            String passwordHash,
            String totpSecret,
            boolean totpEnabled,
            String lastIp,
            long sessionUntil,
            String trustedIp,
            long trustedUntil,
            long registrationDate,
            long lastLogin,
            long loginCount
    ) { }
}

package vn.blogin.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.logging.Logger;

/**
 * Truy vấn lưu lịch sử đăng nhập sai để chống brute-force bền vững qua restart.
 */
public class AttemptDAO {
    private final DatabaseManager db;
    private final Logger log;

    public AttemptDAO(DatabaseManager db, Logger log) {
        this.db = db;
        this.log = log != null ? log : Logger.getLogger("Blogin");
    }

    public void recordFailure(String identifier, String type, String ip) {
        String sql = "INSERT INTO blogin_attempts (identifier, attempt_type, attempt_time, ip_address) VALUES (?, ?, ?, ?)";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, identifier);
            ps.setString(2, type);
            ps.setLong(3, System.currentTimeMillis());
            ps.setString(4, ip);
            ps.executeUpdate();
        } catch (SQLException e) {
            log.warning("✖ Lỗi ghi attempt: " + e.getMessage());
        }
    }

    public int countRecentFailures(String identifier, long sinceMs) {
        String sql = "SELECT COUNT(*) AS cnt FROM blogin_attempts WHERE identifier = ? AND attempt_time >= ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, identifier);
            ps.setLong(2, sinceMs);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return rs.getInt("cnt");
            }
        } catch (SQLException e) {
            log.warning("✖ Lỗi đếm attempt: " + e.getMessage());
        }
        return 0;
    }

    public int cleanupOldAttempts(long olderThanMs) {
        String sql = "DELETE FROM blogin_attempts WHERE attempt_time < ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, olderThanMs);
            return ps.executeUpdate();
        } catch (SQLException e) {
            log.warning("✖ Lỗi cleanup attempts: " + e.getMessage());
        }
        return 0;
    }

    public void clearAttempts(String identifier) {
        String sql = "DELETE FROM blogin_attempts WHERE identifier = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, identifier);
            ps.executeUpdate();
        } catch (SQLException e) {
            log.warning("✖ Lỗi xóa attempts: " + e.getMessage());
        }
    }
}

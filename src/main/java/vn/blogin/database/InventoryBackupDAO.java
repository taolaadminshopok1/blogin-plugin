package vn.blogin.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Lưu bản sao dự phòng túi đồ trước khi ẩn inventory để chống mất đồ khi server crash.
 */
public class InventoryBackupDAO {
    private final DatabaseManager db;
    private final Logger log;

    public InventoryBackupDAO(DatabaseManager db, Logger log) {
        this.db = db;
        this.log = log != null ? log : Logger.getLogger("Blogin");
    }

    public boolean saveBackup(UUID uuid, String payload) {
        if (uuid == null || payload == null) return false;
        String sql = db.getType() == DatabaseManager.DatabaseType.MYSQL
                ? "REPLACE INTO blogin_inventory_backup (uuid, payload, saved_at) VALUES (?, ?, ?)"
                : "INSERT OR REPLACE INTO blogin_inventory_backup (uuid, payload, saved_at) VALUES (?, ?, ?)";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setString(2, payload);
            ps.setLong(3, System.currentTimeMillis());
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            log.warning("✖ Lỗi lưu backup inventory cho " + uuid + ": " + e.getMessage());
            return false;
        }
    }

    public String loadBackup(UUID uuid) {
        if (uuid == null) return null;
        String sql = "SELECT payload FROM blogin_inventory_backup WHERE uuid = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return rs.getString("payload");
            }
        } catch (SQLException e) {
            log.warning("✖ Lỗi đọc backup inventory cho " + uuid + ": " + e.getMessage());
        }
        return null;
    }

    public boolean deleteBackup(UUID uuid) {
        if (uuid == null) return false;
        String sql = "DELETE FROM blogin_inventory_backup WHERE uuid = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            log.warning("✖ Lỗi xoá backup inventory cho " + uuid + ": " + e.getMessage());
            return false;
        }
    }
}

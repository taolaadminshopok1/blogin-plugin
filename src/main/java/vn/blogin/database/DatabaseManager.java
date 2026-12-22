package vn.blogin.database;

import org.bukkit.plugin.IllegalPluginAccessException;
import vn.blogin.Blogin;

import java.io.File;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Quản lý kết nối SQLite/MySQL, migration schema an toàn và executor bất đồng bộ.
 * Có constructor độc lập (không cần Bukkit plugin) để phục vụ Unit/Integration Test.
 */
public class DatabaseManager {
    private final Blogin plugin;
    private final Logger log;
    private final DatabaseType type;
    private final String jdbcUrl;
    private final String username;
    private final String password;
    private final int poolSize;
    private final int asyncThreads;
    private ConnectionPool connectionPool;
    private ExecutorService asyncExecutor;

    public enum DatabaseType {
        SQLITE, MYSQL
    }

    public DatabaseManager(Blogin plugin) {
        this.plugin = plugin;
        this.log = plugin.getLog();
        String typeStr = plugin.getConfig().getString("database.type", "SQLITE").toUpperCase(Locale.ROOT);
        DatabaseType parsed;
        try {
            parsed = DatabaseType.valueOf(typeStr);
        } catch (IllegalArgumentException e) {
            log.warning("Loại database không hợp lệ (" + typeStr + "), tự động dùng SQLITE.");
            parsed = DatabaseType.SQLITE;
        }
        this.type = parsed;
        this.asyncThreads = Math.max(1, Math.min(8, plugin.getConfig().getInt("database.async-threads", 2)));
        if (type == DatabaseType.SQLITE) {
            File dataFolder = plugin.getDataFolder();
            if (!dataFolder.exists()) dataFolder.mkdirs();
            File dbFile = new File(dataFolder, "blogin.db");
            this.jdbcUrl = "jdbc:sqlite:" + dbFile.getAbsolutePath();
            this.username = null;
            this.password = null;
            this.poolSize = 1;
        } else {
            String host = plugin.getConfig().getString("database.mysql.host", "localhost");
            int port = plugin.getConfig().getInt("database.mysql.port", 3306);
            String database = plugin.getConfig().getString("database.mysql.database", "blogin");
            boolean useSsl = plugin.getConfig().getBoolean("database.mysql.use-ssl", false);
            this.username = plugin.getConfig().getString("database.mysql.username", "root");
            this.password = plugin.getConfig().getString("database.mysql.password", "");
            this.poolSize = Math.max(1, plugin.getConfig().getInt("database.mysql.pool-size", 8));
            this.jdbcUrl = "jdbc:mysql://" + host + ":" + port + "/" + database
                    + "?useSSL=" + useSsl
                    + "&allowPublicKeyRetrieval=true&serverTimezone=UTC"
                    + "&cachePrepStmts=true&prepStmtCacheSize=250&prepStmtCacheSqlLimit=2048"
                    + "&useServerPrepStmts=true&rewriteBatchedStatements=true";
        }
    }

    /** Constructor dùng cho test hoặc khởi tạo độc lập với SQLite/JDBC URL bất kỳ. */
    public DatabaseManager(DatabaseType type, String jdbcUrl, String username, String password,
                           int poolSize, int asyncThreads, Logger log) {
        this.plugin = null;
        this.log = log != null ? log : Logger.getLogger("Blogin");
        this.type = type;
        this.jdbcUrl = jdbcUrl;
        this.username = username;
        this.password = password;
        this.poolSize = Math.max(1, poolSize);
        this.asyncThreads = Math.max(1, asyncThreads);
    }

    public boolean init() {
        try {
            this.connectionPool = new ConnectionPool(
                    jdbcUrl, username, password, poolSize, type == DatabaseType.SQLITE);
            createTables();
            migrateSchema();
            initExecutor();
            log.info("✔ Database sẵn sàng (" + type + ")");
            return true;
        } catch (Exception e) {
            log.severe("✖ Lỗi kết nối Database: " + e.getMessage());
            return false;
        }
    }

    private void initExecutor() {
        AtomicInteger counter = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread t = new Thread(runnable, "Blogin-Async-" + counter.incrementAndGet());
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        };
        this.asyncExecutor = Executors.newFixedThreadPool(asyncThreads, factory);
    }

    public void runAsync(Runnable task) {
        runAsync(() -> {
            task.run();
            return null;
        }, ignored -> { }, null);
    }

    public <T> void runAsync(Supplier<T> supplier, Consumer<T> callback) {
        runAsync(supplier, callback, null);
    }

    public <T> void runAsync(Supplier<T> supplier, Consumer<T> callback, Consumer<Throwable> onError) {
        if (asyncExecutor == null || asyncExecutor.isShutdown() || (plugin != null && !plugin.isEnabled())) {
            runDirect(supplier, callback, onError);
            return;
        }
        asyncExecutor.submit(() -> {
            T result;
            try {
                result = supplier.get();
            } catch (Throwable t) {
                log.warning("✖ Lỗi tác vụ async DB: " + t.getMessage());
                if (onError != null) {
                    scheduleCallback(() -> onError.accept(t));
                }
                return;
            }
            if (callback != null) {
                scheduleCallback(() -> callback.accept(result));
            }
        });
    }

    private void scheduleCallback(Runnable task) {
        if (plugin == null) {
            task.run();
            return;
        }
        try {
            if (!plugin.isEnabled()) {
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, task);
        } catch (IllegalPluginAccessException | IllegalStateException ignored) {
            // Plugin đang tắt - bỏ qua callback Bukkit để tránh lỗi scheduler
        }
    }

    private <T> void runDirect(Supplier<T> supplier, Consumer<T> callback, Consumer<Throwable> onError) {
        try {
            T result = supplier.get();
            if (callback != null) callback.accept(result);
        } catch (Throwable t) {
            log.warning("✖ Lỗi tác vụ DB: " + t.getMessage());
            if (onError != null) onError.accept(t);
        }
    }

    private void createTables() throws SQLException {
        String autoInc = type == DatabaseType.MYSQL ? "AUTO_INCREMENT" : "AUTOINCREMENT";
        String blobType = type == DatabaseType.MYSQL ? "MEDIUMTEXT" : "TEXT";
        try (Connection conn = getConnection(); Statement st = conn.createStatement()) {
            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS blogin_players (
                    id INTEGER PRIMARY KEY %s,
                    uuid VARCHAR(36) UNIQUE NOT NULL,
                    name VARCHAR(32) UNIQUE NOT NULL,
                    display_name VARCHAR(32),
                    password_hash VARCHAR(255) NOT NULL,
                    totp_secret VARCHAR(255),
                    totp_enabled BOOLEAN DEFAULT 0,
                    last_ip VARCHAR(45),
                    session_until BIGINT DEFAULT 0,
                    trusted_ip VARCHAR(45),
                    trusted_until BIGINT DEFAULT 0,
                    registration_date BIGINT NOT NULL,
                    last_login BIGINT DEFAULT 0,
                    login_count BIGINT DEFAULT 0
                )""".formatted(autoInc));

            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS blogin_attempts (
                    id INTEGER PRIMARY KEY %s,
                    identifier VARCHAR(255) NOT NULL,
                    attempt_type VARCHAR(16) NOT NULL,
                    attempt_time BIGINT NOT NULL,
                    ip_address VARCHAR(45)
                )""".formatted(autoInc));

            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS blogin_inventory_backup (
                    uuid VARCHAR(36) PRIMARY KEY,
                    payload %s NOT NULL,
                    saved_at BIGINT NOT NULL
                )""".formatted(blobType));

            createIndexIfMissing(st, "idx_uuid", "blogin_players(uuid)");
            createIndexIfMissing(st, "idx_name", "blogin_players(name)");
            createIndexIfMissing(st, "idx_attempts", "blogin_attempts(identifier, attempt_time)");
        }
    }

    private void migrateSchema() throws SQLException {
        try (Connection conn = getConnection()) {
            addColumnIfMissing(conn, "blogin_players", "display_name", "VARCHAR(32)");
            addColumnIfMissing(conn, "blogin_players", "session_until", "BIGINT DEFAULT 0");
            addColumnIfMissing(conn, "blogin_players", "trusted_ip", "VARCHAR(45)");
            addColumnIfMissing(conn, "blogin_players", "trusted_until", "BIGINT DEFAULT 0");
        }
    }

    private void addColumnIfMissing(Connection conn, String table, String column, String definition) {
        if (hasColumn(conn, table, column)) return;
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        } catch (SQLException e) {
            log.fine("Bỏ qua migration cột " + table + "." + column + ": " + e.getMessage());
        }
    }

    private boolean hasColumn(Connection conn, String table, String column) {
        try {
            DatabaseMetaData meta = conn.getMetaData();
            try (ResultSet rs = meta.getColumns(null, null, table, column)) {
                if (rs.next()) return true;
            }
            try (ResultSet rs = meta.getColumns(null, null, table.toUpperCase(Locale.ROOT), column.toUpperCase(Locale.ROOT))) {
                return rs.next();
            }
        } catch (SQLException e) {
            return false;
        }
    }

    private void createIndexIfMissing(Statement st, String indexName, String target) {
        try {
            if (type == DatabaseType.SQLITE) {
                st.executeUpdate("CREATE INDEX IF NOT EXISTS " + indexName + " ON " + target);
            } else {
                st.executeUpdate("CREATE INDEX " + indexName + " ON " + target);
            }
        } catch (SQLException ignored) {
            // Index đã tồn tại (MySQL)
        }
    }

    public Connection getConnection() throws SQLException {
        if (connectionPool == null) {
            throw new SQLException("Connection pool chưa được khởi tạo!");
        }
        return connectionPool.getConnection();
    }

    public void close() {
        if (asyncExecutor != null) {
            asyncExecutor.shutdown();
            try {
                if (!asyncExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                    asyncExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                asyncExecutor.shutdownNow();
            }
            asyncExecutor = null;
        }
        if (connectionPool != null) {
            connectionPool.close();
            connectionPool = null;
            log.info("✔ Đã đóng kết nối Database");
        }
    }

    public DatabaseType getType() { return type; }
    public int getPoolSize() { return connectionPool == null ? 0 : connectionPool.getMaxSize(); }
    public int getIdleConnections() { return connectionPool == null ? 0 : connectionPool.getIdleCount(); }
}

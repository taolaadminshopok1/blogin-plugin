package vn.blogin.database;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Connection pool gọn nhẹ cho SQLite (1 kết nối WAL) và MySQL (pool động có giới hạn).
 * Đã sửa lỗi chờ kết nối quá ngắn (200ms) và bỏ đệ quy vô hạn khi kết nối mất hiệu lực.
 */
public class ConnectionPool {
    private static final long WAIT_TIMEOUT_MS = 5000L;
    private static final int MAX_RETRIES = 3;

    private final BlockingQueue<Connection> idle;
    private final String jdbcUrl;
    private final String user;
    private final String pass;
    private final int maxSize;
    private final boolean sqlite;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicInteger created = new AtomicInteger(0);

    public ConnectionPool(String jdbcUrl, String user, String pass, int maxSize, boolean sqlite) {
        this.jdbcUrl = jdbcUrl;
        this.user = user;
        this.pass = pass;
        this.sqlite = sqlite;
        this.maxSize = sqlite ? 1 : Math.max(1, maxSize);
        this.idle = new ArrayBlockingQueue<>(this.maxSize);
        try {
            Connection initial = createConnection();
            created.incrementAndGet();
            idle.offer(initial);
        } catch (SQLException e) {
            throw new RuntimeException("Không thể tạo kết nối DB ban đầu: " + e.getMessage(), e);
        }
    }

    private Connection createConnection() throws SQLException {
        Connection conn = user == null
                ? DriverManager.getConnection(jdbcUrl)
                : DriverManager.getConnection(jdbcUrl, user, pass);
        conn.setAutoCommit(true);
        if (sqlite) {
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("PRAGMA busy_timeout=5000");
                st.execute("PRAGMA foreign_keys=ON");
            } catch (SQLException ignored) {
                // Một số bản SQLite memory/read-only không đổi journal_mode
            }
        }
        return conn;
    }

    public Connection getConnection() throws SQLException {
        for (int attempt = 0; attempt < MAX_RETRIES; attempt++) {
            if (closed.get()) {
                throw new SQLException("Connection pool đã đóng!");
            }
            Connection conn = acquireConnection();
            if (isValid(conn)) {
                return wrap(conn);
            }
            closeQuietly(conn);
            created.decrementAndGet();
        }
        throw new SQLException("Không thể lấy kết nối DB hợp lệ sau " + MAX_RETRIES + " lần thử!");
    }

    private Connection acquireConnection() throws SQLException {
        long deadline = System.currentTimeMillis() + WAIT_TIMEOUT_MS;
        Connection conn = idle.poll();
        while (conn == null) {
            if (closed.get()) {
                throw new SQLException("Connection pool đã đóng!");
            }
            synchronized (this) {
                if (created.get() < maxSize) {
                    created.incrementAndGet();
                    try {
                        return createConnection();
                    } catch (SQLException e) {
                        created.decrementAndGet();
                        throw e;
                    }
                }
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                throw new SQLException("Hết thời gian chờ kết nối DB (" + WAIT_TIMEOUT_MS + "ms)!");
            }
            try {
                conn = idle.poll(Math.min(250L, remaining), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SQLException("Bị gián đoạn khi chờ kết nối DB", e);
            }
        }
        return conn;
    }

    private boolean isValid(Connection conn) {
        if (conn == null) return false;
        try {
            return !conn.isClosed() && conn.isValid(3);
        } catch (SQLException e) {
            return false;
        }
    }

    private Connection wrap(Connection real) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    try {
                        return switch (method.getName()) {
                            case "close" -> {
                                returnConnection(real);
                                yield null;
                            }
                            case "isClosed" -> real.isClosed();
                            case "unwrap" -> {
                                if (args != null && args.length == 1 && args[0] == Connection.class) {
                                    yield real;
                                }
                                yield method.invoke(real, args);
                            }
                            case "isWrapperFor" -> {
                                if (args != null && args.length == 1 && args[0] == Connection.class) {
                                    yield true;
                                }
                                yield method.invoke(real, args);
                            }
                            default -> method.invoke(real, args);
                        };
                    } catch (InvocationTargetException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof Exception ex) throw ex;
                        if (cause instanceof Error err) throw err;
                        throw new SQLException(cause);
                    }
                });
    }

    public void returnConnection(Connection conn) {
        if (conn == null) return;
        if (closed.get()) {
            closeQuietly(conn);
            return;
        }
        try {
            if (conn.isClosed()) {
                created.decrementAndGet();
                return;
            }
            if (!conn.getAutoCommit()) conn.setAutoCommit(true);
            if (!idle.offer(conn)) {
                closeQuietly(conn);
                created.decrementAndGet();
            }
        } catch (SQLException e) {
            closeQuietly(conn);
            created.decrementAndGet();
        }
    }

    private void closeQuietly(Connection conn) {
        if (conn == null) return;
        try {
            conn.close();
        } catch (SQLException ignored) { }
    }

    public void close() {
        if (closed.compareAndSet(false, true)) {
            Connection conn;
            while ((conn = idle.poll()) != null) {
                closeQuietly(conn);
            }
            created.set(0);
        }
    }

    public int getMaxSize() { return maxSize; }
    public int getCreatedCount() { return created.get(); }
    public int getIdleCount() { return idle.size(); }
    public boolean isClosed() { return closed.get(); }
}

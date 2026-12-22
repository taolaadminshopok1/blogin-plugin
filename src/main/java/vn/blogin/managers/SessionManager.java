package vn.blogin.managers;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Quản lý phiên tạm trong RAM (thread-safe, không giữ mật khẩu plaintext, dọn sạch khi quit).
 */
public class SessionManager {
    private static final long PENDING_2FA_TTL_MS = 5 * 60_000L;

    private final IntSupplier timeoutSecondsSupplier;
    private final LongSupplier cooldownMsSupplier;
    private final Map<UUID, SessionData> sessions = new ConcurrentHashMap<>();

    public static final class SessionData {
        private volatile boolean authenticated;
        private volatile boolean registered;
        private volatile boolean awaiting2FA;
        private volatile boolean reminded2FA;
        private volatile boolean inFlight;
        private volatile String ip;
        private volatile String pendingTotpSecret;
        private volatile long pendingTotpExpiry;
        private volatile int remainingTime;
        private volatile long lastAttemptAt;

        public boolean isAuthenticated() { return authenticated; }
        public boolean isRegistered() { return registered; }
        public boolean isAwaiting2FA() { return awaiting2FA; }
        public boolean isReminded2FA() { return reminded2FA; }
        public boolean isInFlight() { return inFlight; }
        public String getIp() { return ip; }
        public int getRemainingTime() { return remainingTime; }
    }

    public SessionManager(IntSupplier timeoutSecondsSupplier, LongSupplier cooldownMsSupplier) {
        this.timeoutSecondsSupplier = timeoutSecondsSupplier;
        this.cooldownMsSupplier = cooldownMsSupplier;
    }

    public SessionData createSession(UUID uuid, String ip) {
        SessionData data = new SessionData();
        data.ip = ip;
        data.remainingTime = Math.max(0, timeoutSecondsSupplier.getAsInt());
        sessions.put(uuid, data);
        return data;
    }

    public SessionData get(UUID uuid) {
        return sessions.get(uuid);
    }

    public SessionData getOrCreate(UUID uuid, String ip) {
        return sessions.computeIfAbsent(uuid, k -> {
            SessionData d = new SessionData();
            d.ip = ip;
            d.remainingTime = Math.max(0, timeoutSecondsSupplier.getAsInt());
            return d;
        });
    }

    public boolean isAuthenticated(UUID uuid) {
        SessionData d = sessions.get(uuid);
        return d != null && d.authenticated;
    }

    public void setRegistered(UUID uuid, boolean registered) {
        SessionData d = sessions.get(uuid);
        if (d != null) d.registered = registered;
    }

    public boolean isRegistered(UUID uuid) {
        SessionData d = sessions.get(uuid);
        return d != null && d.registered;
    }

    public void markAuthenticated(UUID uuid) {
        SessionData d = sessions.computeIfAbsent(uuid, k -> new SessionData());
        d.authenticated = true;
        d.registered = true;
        d.awaiting2FA = false;
        d.inFlight = false;
        d.pendingTotpSecret = null;
        d.pendingTotpExpiry = 0L;
    }

    public void setAwaiting2FA(UUID uuid, boolean awaiting) {
        SessionData d = sessions.get(uuid);
        if (d != null) d.awaiting2FA = awaiting;
    }

    public boolean isAwaiting2FA(UUID uuid) {
        SessionData d = sessions.get(uuid);
        return d != null && d.awaiting2FA;
    }

    public boolean markReminded2FA(UUID uuid) {
        SessionData d = sessions.get(uuid);
        if (d == null || d.reminded2FA) return false;
        d.reminded2FA = true;
        return true;
    }

    /** Chặn gửi đồng thời nhiều tác vụ BCrypt/DB từ cùng 1 UUID và áp cooldown chống spam. */
    public boolean tryBeginAttempt(UUID uuid, long nowMs) {
        SessionData d = sessions.computeIfAbsent(uuid, k -> new SessionData());
        synchronized (d) {
            if (d.inFlight) return false;
            long cooldown = Math.max(0L, cooldownMsSupplier.getAsLong());
            if (cooldown > 0 && nowMs - d.lastAttemptAt < cooldown) {
                return false;
            }
            d.inFlight = true;
            d.lastAttemptAt = nowMs;
            return true;
        }
    }

    public void endAttempt(UUID uuid) {
        SessionData d = sessions.get(uuid);
        if (d != null) {
            synchronized (d) {
                d.inFlight = false;
            }
        }
    }

    public void setPendingTotpSecret(UUID uuid, String secret) {
        SessionData d = sessions.get(uuid);
        if (d == null) return;
        d.pendingTotpSecret = secret;
        d.pendingTotpExpiry = secret == null ? 0L : System.currentTimeMillis() + PENDING_2FA_TTL_MS;
    }

    public String getPendingTotpSecret(UUID uuid) {
        SessionData d = sessions.get(uuid);
        if (d == null || d.pendingTotpSecret == null) return null;
        if (System.currentTimeMillis() > d.pendingTotpExpiry) {
            d.pendingTotpSecret = null;
            d.pendingTotpExpiry = 0L;
            return null;
        }
        return d.pendingTotpSecret;
    }

    public boolean hasPendingTotpSecret(UUID uuid) {
        return getPendingTotpSecret(uuid) != null;
    }

    public void tickTimeout(UUID uuid) {
        SessionData d = sessions.get(uuid);
        if (d != null && !d.authenticated && d.remainingTime > 0) {
            d.remainingTime--;
        }
    }

    public int getRemainingTime(UUID uuid) {
        SessionData d = sessions.get(uuid);
        return d == null ? 0 : d.remainingTime;
    }

    public void resetTimeout(UUID uuid) {
        SessionData d = sessions.get(uuid);
        if (d != null) {
            d.remainingTime = Math.max(0, timeoutSecondsSupplier.getAsInt());
        }
    }

    public int countActiveByIp(String ip) {
        if (ip == null || ip.isEmpty()) return 0;
        int count = 0;
        for (SessionData d : sessions.values()) {
            if (ip.equals(d.ip)) count++;
        }
        return count;
    }

    public void cleanup(UUID uuid) {
        if (uuid != null) sessions.remove(uuid);
    }

    public int cleanupOrphanSessions(Predicate<UUID> isOnline) {
        int removed = 0;
        for (UUID uuid : new ArrayList<>(sessions.keySet())) {
            if (!isOnline.test(uuid)) {
                sessions.remove(uuid);
                removed++;
            }
        }
        return removed;
    }

    public int size() {
        return sessions.size();
    }
}

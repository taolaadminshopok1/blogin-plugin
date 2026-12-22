package vn.blogin.managers;

import vn.blogin.config.AuthConfig;
import vn.blogin.config.AuthConfig.LockMode;
import vn.blogin.database.AttemptDAO;
import vn.blogin.database.PlayerDAO;
import vn.blogin.database.PlayerDAO.PlayerData;
import vn.blogin.utils.EncryptionUtil;
import vn.blogin.utils.HashingUtil;
import vn.blogin.utils.TOTPGenerator;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Lõi xử lý xác thực thuần Java (không phụ thuộc Bukkit API), dễ kiểm thử bằng JUnit.
 * Đảm nhiệm: đăng ký, đăng nhập, session auto-login theo IP, 2FA TOTP + nhớ IP tin cậy,
 * chống brute-force âm thầm và kiểm tra trùng tên không phân biệt hoa/thường.
 */
public class AuthManager {
    private static final Set<String> COMMON_PASSWORDS = Set.of(
            "123456", "1234567", "12345678", "123456789", "1234567890",
            "111111", "000000", "123123", "password", "password1",
            "password123", "qwerty", "qwerty123", "abc123", "admin",
            "admin123", "letmein", "welcome", "minecraft", "iloveyou"
    );

    public enum AuthResult {
        SUCCESS,
        ALREADY_REGISTERED,
        NOT_REGISTERED,
        USERNAME_CASE_MISMATCH,
        WRONG_PASSWORD,
        ACCOUNT_LOCKED,
        PASSWORD_TOO_SHORT,
        PASSWORD_TOO_LONG,
        PASSWORD_COMMON,
        PASSWORD_WEAK,
        PASSWORD_SAME_AS_OLD,
        TOTP_REQUIRED,
        TOTP_INVALID,
        PLAYER_NOT_FOUND
    }

    public enum TwoFactorActionResult {
        ENABLED,
        DISABLED,
        INVALID_CODE,
        NO_PENDING_SETUP,
        NO_SECRET,
        ERROR
    }

    private volatile AuthConfig config;
    private final PlayerDAO playerDAO;
    private final AttemptDAO attemptDAO;
    private final HashingUtil hashingUtil;
    private final TOTPGenerator totpGenerator;
    private final EncryptionUtil encryptionUtil;
    private final Logger log;

    private final Map<String, Long> lockUntilMap = new ConcurrentHashMap<>();
    private final Map<String, Integer> failureCountMap = new ConcurrentHashMap<>();

    public AuthManager(AuthConfig config,
                       PlayerDAO playerDAO,
                       AttemptDAO attemptDAO,
                       HashingUtil hashingUtil,
                       TOTPGenerator totpGenerator,
                       EncryptionUtil encryptionUtil,
                       Logger log) {
        this.config = config;
        this.playerDAO = playerDAO;
        this.attemptDAO = attemptDAO;
        this.hashingUtil = hashingUtil;
        this.totpGenerator = totpGenerator;
        this.encryptionUtil = encryptionUtil;
        this.log = log != null ? log : Logger.getLogger("Blogin");
    }

    public void updateConfig(AuthConfig config) {
        this.config = config;
        this.hashingUtil.setCostFactor(config.bcryptCost());
    }

    public AuthConfig getConfig() {
        return config;
    }

    public AuthResult register(UUID uuid, String name, String password, String ip) {
        PlayerData existing = playerDAO.getPlayerData(name);
        if (existing != null) {
            if (!existing.uuid().equals(uuid) && !existing.displayName().equals(name)) {
                return AuthResult.USERNAME_CASE_MISMATCH;
            }
            return AuthResult.ALREADY_REGISTERED;
        }
        AuthResult validation = validatePassword(password);
        if (validation != AuthResult.SUCCESS) {
            return validation;
        }
        String hash = hashingUtil.hash(password);
        long sessionUntil = computeSessionUntil(System.currentTimeMillis());
        if (!playerDAO.createPlayer(uuid, name, hash, normalizeIp(ip), sessionUntil)) {
            return AuthResult.ALREADY_REGISTERED;
        }
        if (config.logEvents()) {
            log.info("[Đăng ký] " + name + " (" + uuid + ") IP " + normalizeIp(ip));
        }
        return AuthResult.SUCCESS;
    }

    public AuthResult login(UUID uuid, String name, String password, String totpCode, String ip) {
        String safeIp = normalizeIp(ip);
        PlayerData data = playerDAO.getPlayerData(name);
        if (data == null) {
            return AuthResult.NOT_REGISTERED;
        }
        if (!data.uuid().equals(uuid)) {
            return AuthResult.USERNAME_CASE_MISMATCH;
        }
        if (isLocked(name, safeIp)) {
            return AuthResult.ACCOUNT_LOCKED;
        }
        if (!hashingUtil.verify(password, data.passwordHash())) {
            recordFailure(name, safeIp);
            return AuthResult.WRONG_PASSWORD;
        }

        long now = System.currentTimeMillis();
        boolean verifiedTotpThisLogin = false;
        if (config.twoFactorEnabled() && data.totpEnabled()) {
            boolean trusted = isTrusted2FAIp(data, safeIp, now);
            if (!trusted) {
                String secret = encryptionUtil.decrypt(data.totpSecret());
                if (secret == null || secret.isBlank()) {
                    recordFailure(name, safeIp);
                    return AuthResult.TOTP_INVALID;
                }
                if (totpCode == null || totpCode.isBlank()) {
                    return AuthResult.TOTP_REQUIRED;
                }
                if (!totpGenerator.verifyCode(secret, totpCode.trim(), 6, 30, 1)) {
                    recordFailure(name, safeIp);
                    return AuthResult.TOTP_INVALID;
                }
                verifiedTotpThisLogin = true;
            }
        }

        long sessionUntil = computeSessionUntil(now);
        playerDAO.updateLoginInfo(data.uuid(), safeIp, sessionUntil);
        if (verifiedTotpThisLogin && config.twoFactorTrustDurationMinutes() > 0 && isUsableIp(safeIp)) {
            playerDAO.updateTrustedIp(data.uuid(), safeIp, now + config.twoFactorTrustDurationMs());
        }
        clearFailures(name, safeIp);
        if (hashingUtil.needsRehash(data.passwordHash()) && !HashingUtil.exceedsByteLimit(password)) {
            playerDAO.rehashPasswordOnly(data.uuid(), name, hashingUtil.hash(password));
        }
        if (config.logEvents()) {
            log.info("[Đăng nhập] " + name + " (" + uuid + ") IP " + safeIp);
        }
        return AuthResult.SUCCESS;
    }

    /** Kiểm tra người chơi có đủ điều kiện tự động đăng nhập theo phiên IP hay không. */
    public boolean canAutoLogin(PlayerData data, UUID uuid, String ip, long nowMs) {
        if (!config.sessionEnabled() || config.sessionDurationMinutes() <= 0) return false;
        if (data == null || uuid == null || !isUsableIp(ip)) return false;
        if (!data.uuid().equals(uuid)) return false;
        if (data.lastIp() == null || !data.lastIp().equals(ip)) return false;
        if (nowMs >= data.sessionUntil()) return false;
        if (config.twoFactorEnabled() && data.totpEnabled()) {
            return isTrusted2FAIp(data, ip, nowMs);
        }
        return true;
    }

    public boolean isTrusted2FAIp(PlayerData data, String ip, long nowMs) {
        if (data == null || config.twoFactorTrustDurationMinutes() <= 0 || !isUsableIp(ip)) {
            return false;
        }
        return data.trustedIp() != null
                && data.trustedIp().equals(ip)
                && nowMs < data.trustedUntil();
    }

    public void touchSession(UUID uuid, String ip) {
        if (!isUsableIp(ip)) return;
        playerDAO.updateLoginInfo(uuid, ip, computeSessionUntil(System.currentTimeMillis()));
    }

    public void endSession(UUID uuid) {
        if (uuid != null) {
            playerDAO.clearSession(uuid);
        }
    }

    public AuthResult changePassword(String name, String oldPassword, String newPassword) {
        PlayerData data = playerDAO.getPlayerData(name);
        if (data == null) return AuthResult.PLAYER_NOT_FOUND;
        if (!hashingUtil.verify(oldPassword, data.passwordHash())) {
            return AuthResult.WRONG_PASSWORD;
        }
        if (oldPassword.equals(newPassword)) {
            return AuthResult.PASSWORD_SAME_AS_OLD;
        }
        AuthResult validation = validatePassword(newPassword);
        if (validation != AuthResult.SUCCESS) return validation;
        String newHash = hashingUtil.hash(newPassword);
        return playerDAO.updatePassword(data.uuid(), data.name(), newHash)
                ? AuthResult.SUCCESS
                : AuthResult.PLAYER_NOT_FOUND;
    }

    public AuthResult adminResetPassword(String name, String newPassword) {
        PlayerData data = playerDAO.getPlayerData(name);
        if (data == null) return AuthResult.PLAYER_NOT_FOUND;
        AuthResult validation = validatePassword(newPassword);
        if (validation != AuthResult.SUCCESS) return validation;
        String newHash = hashingUtil.hash(newPassword);
        return playerDAO.updatePassword(data.uuid(), data.name(), newHash)
                ? AuthResult.SUCCESS
                : AuthResult.PLAYER_NOT_FOUND;
    }

    public String generateTotpSecret() {
        return totpGenerator.generateSecret();
    }

    public TwoFactorActionResult confirmEnable2FA(UUID uuid, String pendingSecret, String code, String ip) {
        if (pendingSecret == null || pendingSecret.isBlank()) {
            return TwoFactorActionResult.NO_PENDING_SETUP;
        }
        if (code == null || !totpGenerator.verifyCode(pendingSecret, code.trim(), 6, 30, 1)) {
            return TwoFactorActionResult.INVALID_CODE;
        }
        String encrypted = encryptionUtil.encrypt(pendingSecret);
        if (encrypted == null) {
            log.severe("✖ Không thể mã hoá secret 2FA cho " + uuid);
            return TwoFactorActionResult.ERROR;
        }
        if (!playerDAO.updateTotp(uuid, encrypted, true)) {
            return TwoFactorActionResult.ERROR;
        }
        if (config.twoFactorTrustDurationMinutes() > 0 && isUsableIp(ip)) {
            playerDAO.updateTrustedIp(uuid, ip, System.currentTimeMillis() + config.twoFactorTrustDurationMs());
        }
        return TwoFactorActionResult.ENABLED;
    }

    public TwoFactorActionResult disable2FA(UUID uuid, String code) {
        PlayerData data = playerDAO.getPlayerDataByUuid(uuid);
        if (data == null || !data.totpEnabled()) {
            return TwoFactorActionResult.DISABLED;
        }
        String secret = encryptionUtil.decrypt(data.totpSecret());
        if (secret == null || secret.isBlank()) {
            return TwoFactorActionResult.ERROR;
        }
        if (code == null || !totpGenerator.verifyCode(secret, code.trim(), 6, 30, 1)) {
            return TwoFactorActionResult.INVALID_CODE;
        }
        return playerDAO.updateTotp(uuid, null, false)
                ? TwoFactorActionResult.DISABLED
                : TwoFactorActionResult.ERROR;
    }

    public TwoFactorActionResult adminSet2FA(String name, String action) {
        PlayerData data = playerDAO.getPlayerData(name);
        if (data == null) return TwoFactorActionResult.NO_SECRET;
        String act = action.toLowerCase(Locale.ROOT);
        return switch (act) {
            case "on", "enable" -> {
                if (data.totpSecret() == null || data.totpSecret().isBlank()) {
                    yield TwoFactorActionResult.NO_SECRET;
                }
                yield playerDAO.setTotpEnabled(data.uuid(), true)
                        ? TwoFactorActionResult.ENABLED : TwoFactorActionResult.ERROR;
            }
            case "off", "disable", "reset" -> {
                boolean clearSecret = act.equals("reset");
                boolean ok = clearSecret
                        ? playerDAO.updateTotp(data.uuid(), null, false)
                        : playerDAO.setTotpEnabled(data.uuid(), false);
                yield ok ? TwoFactorActionResult.DISABLED : TwoFactorActionResult.ERROR;
            }
            case "toggle" -> {
                if (data.totpEnabled()) {
                    yield playerDAO.setTotpEnabled(data.uuid(), false)
                            ? TwoFactorActionResult.DISABLED : TwoFactorActionResult.ERROR;
                }
                if (data.totpSecret() == null || data.totpSecret().isBlank()) {
                    yield TwoFactorActionResult.NO_SECRET;
                }
                yield playerDAO.setTotpEnabled(data.uuid(), true)
                        ? TwoFactorActionResult.ENABLED : TwoFactorActionResult.ERROR;
            }
            default -> TwoFactorActionResult.ERROR;
        };
    }

    public AuthResult validatePassword(String password) {
        if (password == null || password.isEmpty()) {
            return AuthResult.PASSWORD_TOO_SHORT;
        }
        if (password.length() < config.minPasswordLength()) {
            return AuthResult.PASSWORD_TOO_SHORT;
        }
        if (password.length() > config.maxPasswordLength() || HashingUtil.exceedsByteLimit(password)) {
            return AuthResult.PASSWORD_TOO_LONG;
        }
        if (config.blockCommonPasswords()) {
            String lower = password.toLowerCase(Locale.ROOT);
            if (COMMON_PASSWORDS.contains(lower) || isAllSameChar(password)) {
                return AuthResult.PASSWORD_COMMON;
            }
        }
        if (config.requireStrongPassword()) {
            boolean hasLetter = password.chars().anyMatch(Character::isLetter);
            boolean hasDigit = password.chars().anyMatch(Character::isDigit);
            if (!hasLetter || !hasDigit || password.length() < Math.max(8, config.minPasswordLength())) {
                return AuthResult.PASSWORD_WEAK;
            }
        }
        return AuthResult.SUCCESS;
    }

    private boolean isAllSameChar(String s) {
        if (s.length() < 2) return false;
        char first = s.charAt(0);
        for (int i = 1; i < s.length(); i++) {
            if (s.charAt(i) != first) return false;
        }
        return true;
    }

    public boolean isLocked(String name, String ip) {
        long now = System.currentTimeMillis();
        long sinceMs = now - config.lockoutMs();
        for (String id : identifiers(name, ip)) {
            Long until = lockUntilMap.get(id);
            if (until != null) {
                if (now < until) return true;
                lockUntilMap.remove(id, until);
            }
            int failures = attemptDAO.countRecentFailures(id, sinceMs);
            failureCountMap.put(id, failures);
            if (failures >= config.maxAttempts()) {
                lockUntilMap.put(id, now + config.lockoutMs());
                return true;
            }
        }
        return false;
    }

    /** Kiểm tra nhanh trong RAM không chạm DB (dùng trong PlayerLoginEvent). */
    public boolean isIpLockedCached(String ip) {
        if (!isUsableIp(ip)) return false;
        String id = "ip:" + ip;
        Long until = lockUntilMap.get(id);
        if (until == null) return false;
        if (System.currentTimeMillis() < until) return true;
        lockUntilMap.remove(id, until);
        return false;
    }

    public int getRemainingAttempts(String name, String ip) {
        int worst = 0;
        for (String id : identifiers(name, ip)) {
            worst = Math.max(worst, failureCountMap.getOrDefault(id, 0));
        }
        return Math.max(0, config.maxAttempts() - worst);
    }

    public long getLockRemainingSeconds(String name, String ip) {
        long now = System.currentTimeMillis();
        long maxRemain = 0L;
        for (String id : identifiers(name, ip)) {
            Long until = lockUntilMap.get(id);
            if (until != null && until > now) {
                maxRemain = Math.max(maxRemain, (until - now + 999L) / 1000L);
            }
        }
        return maxRemain;
    }

    public void adminUnlock(String name, String ip) {
        for (String id : new String[]{"acc:" + name.toLowerCase(Locale.ROOT), "ip:" + normalizeIp(ip)}) {
            lockUntilMap.remove(id);
            failureCountMap.remove(id);
            attemptDAO.clearAttempts(id);
        }
    }

    public void cleanupExpired() {
        long now = System.currentTimeMillis();
        lockUntilMap.entrySet().removeIf(e -> e.getValue() <= now);
        failureCountMap.keySet().removeIf(id -> !lockUntilMap.containsKey(id));
        playerDAO.cleanupExpiredCache();
    }

    private void recordFailure(String name, String ip) {
        String mode = config.lockMode().name();
        for (String id : identifiers(name, ip)) {
            attemptDAO.recordFailure(id, mode, ip);
            int count = failureCountMap.merge(id, 1, Integer::sum);
            if (count >= config.maxAttempts()) {
                lockUntilMap.put(id, System.currentTimeMillis() + config.lockoutMs());
            }
        }
    }

    private void clearFailures(String name, String ip) {
        for (String id : identifiers(name, ip)) {
            attemptDAO.clearAttempts(id);
            lockUntilMap.remove(id);
            failureCountMap.remove(id);
        }
    }

    private String[] identifiers(String name, String ip) {
        String acc = "acc:" + (name == null ? "" : name.toLowerCase(Locale.ROOT));
        String ipKey = "ip:" + normalizeIp(ip);
        LockMode mode = config.lockMode();
        if (mode == LockMode.ACCOUNT) return new String[]{acc};
        if (mode == LockMode.IP) return isUsableIp(ip) ? new String[]{ipKey} : new String[]{acc};
        return isUsableIp(ip) ? new String[]{acc, ipKey} : new String[]{acc};
    }

    private long computeSessionUntil(long nowMs) {
        return config.sessionEnabled() && config.sessionDurationMinutes() > 0
                ? nowMs + config.sessionDurationMs()
                : 0L;
    }

    private String normalizeIp(String ip) {
        return (ip == null || ip.isBlank()) ? "unknown" : ip.trim();
    }

    private boolean isUsableIp(String ip) {
        return ip != null && !ip.isBlank() && !"unknown".equals(ip);
    }

    public PlayerDAO getPlayerDAO() { return playerDAO; }
    public AttemptDAO getAttemptDAO() { return attemptDAO; }
}

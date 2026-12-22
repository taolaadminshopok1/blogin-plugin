package vn.blogin.config;

import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;
import java.util.Locale;

/**
 * Cấu hình bất biến của Blogin theo triết lý Zero-Config.
 * Gom toàn bộ thiết lập về một nơi để core logic tách biệt khỏi Bukkit và dễ kiểm thử.
 */
public record AuthConfig(
        String language,
        int loginTimeoutSeconds,
        boolean sessionEnabled,
        int sessionDurationMinutes,
        boolean requireConfirmPassword,
        int minPasswordLength,
        int maxPasswordLength,
        boolean blockCommonPasswords,
        boolean requireStrongPassword,
        boolean twoFactorEnabled,
        String twoFactorIssuer,
        boolean twoFactorRequireForStaff,
        int twoFactorTrustDurationMinutes,
        int maxAttempts,
        int lockoutSeconds,
        LockMode lockMode,
        int maxAccountsPerIp,
        int bcryptCost,
        long attemptCooldownMs,
        int cleanupIntervalSeconds,
        boolean hideInventory,
        boolean blindnessEffect,
        List<String> allowedCommands,
        boolean logEvents,
        boolean uiTitle,
        boolean uiActionBar,
        boolean uiSound,
        boolean broadcastJoin,
        boolean placeholderApiEnabled
) {
    public enum LockMode {
        ACCOUNT, IP, BOTH;

        public static LockMode parse(String value) {
            if (value == null || value.isBlank()) return BOTH;
            try {
                return valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return BOTH;
            }
        }
    }

    public static AuthConfig defaults() {
        return new AuthConfig(
                "vi",
                60,
                true,
                30,
                false,
                6,
                64,
                true,
                false,
                true,
                "Blogin",
                false,
                10080,
                5,
                60,
                LockMode.BOTH,
                3,
                10,
                500L,
                300,
                true,
                false,
                List.of("help"),
                true,
                true,
                true,
                true,
                false,
                true
        );
    }

    public static AuthConfig from(FileConfiguration cfg) {
        if (cfg == null) return defaults();
        int minLen = Math.max(4, Math.min(32, cfg.getInt("auth.min-password-length", 6)));
        int maxLen = Math.max(minLen, Math.min(72, cfg.getInt("auth.max-password-length", 64)));
        List<String> allowed = cfg.getStringList("security.allowed-commands");
        return new AuthConfig(
                cfg.getString("language", "vi"),
                Math.max(0, cfg.getInt("login-timeout", 60)),
                cfg.getBoolean("session.enabled", true),
                Math.max(0, cfg.getInt("session.duration-minutes", 30)),
                cfg.getBoolean("auth.require-confirm-password", false),
                minLen,
                maxLen,
                cfg.getBoolean("auth.block-common-passwords", true),
                cfg.getBoolean("auth.require-strong-password", false),
                cfg.getBoolean("two-factor.enabled", true),
                cfg.getString("two-factor.issuer", "Blogin"),
                cfg.getBoolean("two-factor.require-for-staff", false),
                Math.max(0, cfg.getInt("two-factor.trust-duration-minutes", 10080)),
                Math.max(1, cfg.getInt("security.max-attempts", 5)),
                Math.max(5, cfg.getInt("security.lockout-seconds", 60)),
                LockMode.parse(cfg.getString("security.lock-mode", "BOTH")),
                Math.max(0, cfg.getInt("security.max-accounts-per-ip", 3)),
                Math.max(4, Math.min(16, cfg.getInt("security.bcrypt-cost", 10))),
                Math.max(0L, cfg.getLong("security.attempt-cooldown-ms", 500L)),
                Math.max(30, cfg.getInt("security.cleanup-interval-seconds", 300)),
                cfg.getBoolean("security.hide-inventory", true),
                cfg.getBoolean("security.blindness-effect", false),
                allowed == null ? List.of("help") : List.copyOf(allowed),
                cfg.getBoolean("security.log-events", true),
                cfg.getBoolean("ui.title", true),
                cfg.getBoolean("ui.actionbar", true),
                cfg.getBoolean("ui.sound", true),
                cfg.getBoolean("ui.broadcast-join", false),
                cfg.getBoolean("placeholderapi", true)
        );
    }

    public long sessionDurationMs() {
        return sessionDurationMinutes * 60_000L;
    }

    public long twoFactorTrustDurationMs() {
        return twoFactorTrustDurationMinutes * 60_000L;
    }

    public long lockoutMs() {
        return lockoutSeconds * 1000L;
    }
}

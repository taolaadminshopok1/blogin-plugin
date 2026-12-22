package vn.blogin;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.blogin.config.AuthConfig;
import vn.blogin.config.AuthConfig.LockMode;
import vn.blogin.database.AttemptDAO;
import vn.blogin.database.DatabaseManager;
import vn.blogin.database.DatabaseManager.DatabaseType;
import vn.blogin.database.InventoryBackupDAO;
import vn.blogin.database.PlayerDAO;
import vn.blogin.database.PlayerDAO.PlayerData;
import vn.blogin.managers.AuthManager;
import vn.blogin.managers.AuthManager.AuthResult;
import vn.blogin.managers.AuthManager.TwoFactorActionResult;
import vn.blogin.managers.LanguageManager;
import vn.blogin.utils.EncryptionUtil;
import vn.blogin.utils.HashingUtil;
import vn.blogin.utils.TOTPGenerator;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class AuthManagerIntegrationTest {

    @TempDir
    Path tempDir;

    private DatabaseManager db;
    private PlayerDAO playerDAO;
    private AttemptDAO attemptDAO;
    private InventoryBackupDAO backupDAO;
    private AuthManager auth;
    private TOTPGenerator totp;
    private HashingUtil hashing;

    @BeforeEach
    void setUp() throws Exception {
        Logger quiet = Logger.getLogger("BloginTest");
        Path dbFile = tempDir.resolve("test.db");
        db = new DatabaseManager(DatabaseType.SQLITE, "jdbc:sqlite:" + dbFile.toAbsolutePath(),
                null, null, 1, 2, quiet);
        assertTrue(db.init());

        playerDAO = new PlayerDAO(db, quiet);
        attemptDAO = new AttemptDAO(db, quiet);
        backupDAO = new InventoryBackupDAO(db, quiet);
        hashing = new HashingUtil(4);
        totp = new TOTPGenerator();
        EncryptionUtil enc = new EncryptionUtil(tempDir.resolve("secret.key"));

        AuthConfig cfg = new AuthConfig(
                "vi", 60,
                true, 30,
                false, 6, 64, true, false,
                true, "Blogin", false, 60,
                3, 60, LockMode.BOTH, 3, 4, 0L, 300,
                true, false, List.of("help"), false,
                true, true, true, false, true
        );
        auth = new AuthManager(cfg, playerDAO, attemptDAO, hashing, totp, enc, quiet);
    }

    @AfterEach
    void tearDown() {
        if (db != null) db.close();
    }

    @Test
    void registerLoginCaseInsensitiveAndAntiSpoof() {
        UUID realUuid = UUID.randomUUID();
        UUID spoofUuid = UUID.randomUUID();

        assertEquals(AuthResult.PASSWORD_TOO_SHORT, auth.register(realUuid, "Steve", "123", "1.1.1.1"));
        assertEquals(AuthResult.PASSWORD_COMMON, auth.register(realUuid, "Steve", "123456", "1.1.1.1"));
        assertEquals(AuthResult.SUCCESS, auth.register(realUuid, "Steve", "matkhau99", "1.1.1.1"));
        assertEquals(AuthResult.ALREADY_REGISTERED, auth.register(realUuid, "Steve", "matkhau99", "1.1.1.1"));
        // Different casing + different UUID (offline-mode collision attack) MUST be blocked
        assertEquals(AuthResult.USERNAME_CASE_MISMATCH, auth.register(spoofUuid, "steve", "hackpass1", "2.2.2.2"));
        assertEquals(AuthResult.USERNAME_CASE_MISMATCH, auth.login(spoofUuid, "steve", "matkhau99", null, "2.2.2.2"));

        assertEquals(AuthResult.SUCCESS, auth.login(realUuid, "Steve", "matkhau99", null, "1.1.1.1"));
        PlayerData data = playerDAO.getPlayerData("STEVE");
        assertNotNull(data);
        assertEquals("Steve", data.displayName());
        assertEquals(2L, data.loginCount());
    }

    @Test
    void sessionAutoLoginAndLogoutRevocation() {
        UUID uuid = UUID.randomUUID();
        assertEquals(AuthResult.SUCCESS, auth.register(uuid, "An", "bongda2026", "10.10.10.1"));
        PlayerData data = playerDAO.getPlayerData("An");
        long now = System.currentTimeMillis();

        assertTrue(auth.canAutoLogin(data, uuid, "10.10.10.1", now));
        assertFalse(auth.canAutoLogin(data, uuid, "10.10.10.2", now)); // Wrong IP
        assertFalse(auth.canAutoLogin(data, uuid, "10.10.10.1", now + 31 * 60_000L)); // Expired

        auth.endSession(uuid);
        PlayerData afterLogout = playerDAO.getPlayerData("An");
        assertFalse(auth.canAutoLogin(afterLogout, uuid, "10.10.10.1", now));
    }

    @Test
    void bruteForceLockoutAndAdminUnlock() {
        UUID uuid = UUID.randomUUID();
        assertEquals(AuthResult.SUCCESS, auth.register(uuid, "Minh", "mysecret9", "5.5.5.5"));

        assertEquals(AuthResult.WRONG_PASSWORD, auth.login(uuid, "Minh", "wrong1", null, "5.5.5.5"));
        assertEquals(2, auth.getRemainingAttempts("Minh", "5.5.5.5"));
        assertEquals(AuthResult.WRONG_PASSWORD, auth.login(uuid, "Minh", "wrong2", null, "5.5.5.5"));
        assertEquals(1, auth.getRemainingAttempts("Minh", "5.5.5.5"));
        assertEquals(AuthResult.WRONG_PASSWORD, auth.login(uuid, "Minh", "wrong3", null, "5.5.5.5"));

        assertEquals(AuthResult.ACCOUNT_LOCKED, auth.login(uuid, "Minh", "mysecret9", null, "5.5.5.5"));
        assertTrue(auth.isIpLockedCached("5.5.5.5"));
        assertTrue(auth.getLockRemainingSeconds("Minh", "5.5.5.5") > 0);

        auth.adminUnlock("Minh", "5.5.5.5");
        assertFalse(auth.isIpLockedCached("5.5.5.5"));
        assertEquals(AuthResult.SUCCESS, auth.login(uuid, "Minh", "mysecret9", null, "5.5.5.5"));
    }

    @Test
    void twoFactorSetupTrustedIpAndDisable() {
        UUID uuid = UUID.randomUUID();
        assertEquals(AuthResult.SUCCESS, auth.register(uuid, "AdminPro", "strongpass1", "9.9.9.9"));
        String secret = auth.generateTotpSecret();
        String code = totp.generateCode(secret, 6, 30);

        assertEquals(TwoFactorActionResult.INVALID_CODE, auth.confirmEnable2FA(uuid, secret, "000000", "9.9.9.9"));
        assertEquals(TwoFactorActionResult.ENABLED, auth.confirmEnable2FA(uuid, secret, code, "9.9.9.9"));

        // Same trusted IP -> no TOTP prompt & auto-login allowed
        PlayerData data = playerDAO.getPlayerData("AdminPro");
        long now = System.currentTimeMillis();
        assertTrue(auth.isTrusted2FAIp(data, "9.9.9.9", now));
        assertTrue(auth.canAutoLogin(data, uuid, "9.9.9.9", now));
        assertEquals(AuthResult.SUCCESS, auth.login(uuid, "AdminPro", "strongpass1", null, "9.9.9.9"));

        // Different IP -> MUST ask for TOTP code
        assertFalse(auth.isTrusted2FAIp(data, "8.8.8.8", now));
        assertFalse(auth.canAutoLogin(data, uuid, "8.8.8.8", now));
        assertEquals(AuthResult.TOTP_REQUIRED, auth.login(uuid, "AdminPro", "strongpass1", null, "8.8.8.8"));
        assertEquals(AuthResult.TOTP_INVALID, auth.login(uuid, "AdminPro", "strongpass1", "111111", "8.8.8.8"));
        assertEquals(AuthResult.SUCCESS, auth.login(uuid, "AdminPro", "strongpass1", code, "8.8.8.8"));

        // Admin toggle off/on + user disable
        assertEquals(TwoFactorActionResult.DISABLED, auth.adminSet2FA("AdminPro", "toggle"));
        assertEquals(TwoFactorActionResult.ENABLED, auth.adminSet2FA("AdminPro", "toggle"));
        assertEquals(TwoFactorActionResult.DISABLED, auth.disable2FA(uuid, code));
        assertFalse(playerDAO.getPlayerData("AdminPro").totpEnabled());
    }

    @Test
    void changePasswordResetRehashAndAsyncExecution() throws Exception {
        UUID uuid = UUID.randomUUID();
        assertEquals(AuthResult.SUCCESS, auth.register(uuid, "Hoa", "oldpass123", "7.7.7.7"));
        assertEquals(AuthResult.PASSWORD_SAME_AS_OLD, auth.changePassword("Hoa", "oldpass123", "oldpass123"));
        assertEquals(AuthResult.SUCCESS, auth.changePassword("Hoa", "oldpass123", "newpass456"));
        assertEquals(AuthResult.WRONG_PASSWORD, auth.login(uuid, "Hoa", "oldpass123", null, "7.7.7.7"));

        // Upgrade BCrypt cost -> verify automatic rehash preserves login_count
        hashing.setCostFactor(5);
        long beforeLogins = playerDAO.getPlayerData("Hoa").loginCount();
        assertEquals(AuthResult.SUCCESS, auth.login(uuid, "Hoa", "newpass456", null, "7.7.7.7"));
        PlayerData afterRehash = playerDAO.getPlayerData("Hoa");
        assertTrue(afterRehash.passwordHash().startsWith("$2a$05$"));
        assertEquals(beforeLogins + 1, afterRehash.loginCount());

        // Admin reset wipes session
        assertEquals(AuthResult.SUCCESS, auth.adminResetPassword("Hoa", "resetpass789"));
        assertEquals(0L, playerDAO.getPlayerData("Hoa").sessionUntil());

        // Verify DatabaseManager.runAsync executes off caller thread
        String callerThread = Thread.currentThread().getName();
        CompletableFuture<String> workerThread = new CompletableFuture<>();
        db.runAsync(() -> Thread.currentThread().getName(), workerThread::complete);
        assertNotEquals(callerThread, workerThread.get(5, TimeUnit.SECONDS));

        // Verify inventory backup round-trip
        assertTrue(backupDAO.saveBackup(uuid, "BASE64_DATA"));
        assertEquals("BASE64_DATA", backupDAO.loadBackup(uuid));
        assertTrue(backupDAO.deleteBackup(uuid));
        assertNull(backupDAO.loadBackup(uuid));
    }

    @Test
    void languageMissingKeyMergePreservesAdminEdits() {
        YamlConfiguration existing = new YamlConfiguration();
        existing.set("auth.login-ok", "&aCustom message!");
        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("auth.login-ok", "&aDefault message");
        defaults.set("auth.register-ok", "&aNew key added");
        defaults.set("twofa.enabled", "&aNested new key");

        int added = LanguageManager.mergeMissingKeys(existing, defaults);
        assertEquals(2, added);
        assertEquals("&aCustom message!", existing.getString("auth.login-ok"));
        assertEquals("&aNew key added", existing.getString("auth.register-ok"));
        assertEquals("&aNested new key", existing.getString("twofa.enabled"));
    }
}

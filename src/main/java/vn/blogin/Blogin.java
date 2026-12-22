package vn.blogin;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import vn.blogin.commands.BloginAdminCommand;
import vn.blogin.commands.ChangePasswordCommand;
import vn.blogin.commands.LanguageCommand;
import vn.blogin.commands.LoginCommand;
import vn.blogin.commands.LogoutCommand;
import vn.blogin.commands.RegisterCommand;
import vn.blogin.commands.TwoFactorCommand;
import vn.blogin.config.AuthConfig;
import vn.blogin.database.AttemptDAO;
import vn.blogin.database.DatabaseManager;
import vn.blogin.database.InventoryBackupDAO;
import vn.blogin.database.PlayerDAO;
import vn.blogin.listeners.AuthProtectionListener;
import vn.blogin.managers.AuthManager;
import vn.blogin.managers.InventoryVaultManager;
import vn.blogin.managers.LanguageManager;
import vn.blogin.managers.MessageManager;
import vn.blogin.managers.SessionManager;
import vn.blogin.placeholder.BloginPlaceholder;
import vn.blogin.utils.ChatUtil;
import vn.blogin.utils.EncryptionUtil;
import vn.blogin.utils.HashingUtil;
import vn.blogin.utils.PlayerRestrictionUtil;
import vn.blogin.utils.TOTPGenerator;

import java.io.IOException;
import java.nio.file.Path;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Blogin - Plugin xác thực tối giản cho Paper/Purpur/Spigot:
 * Cài là chạy – Vào là chơi – Bảo mật chạy ngầm.
 */
public class Blogin extends JavaPlugin {
    private static Blogin instance;
    private final Logger log = getLogger();

    private AuthConfig authConfig;
    private DatabaseManager databaseManager;
    private AuthManager authManager;
    private SessionManager sessionManager;
    private InventoryVaultManager inventoryVault;
    private LanguageManager languageManager;
    private MessageManager messageManager;
    private HashingUtil hashingUtil;
    private TOTPGenerator totpGenerator;
    private EncryptionUtil encryptionUtil;
    private BukkitTask timeoutTask;
    private BukkitTask cleanupTask;

    @Override
    public void onEnable() {
        instance = this;
        long start = System.currentTimeMillis();

        saveDefaultConfig();
        this.authConfig = AuthConfig.from(getConfig());

        this.totpGenerator = new TOTPGenerator();
        if (!initEncryption()) {
            log.severe("✖ Không khởi tạo được secret.key! Tắt plugin để bảo vệ dữ liệu 2FA.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        this.hashingUtil = new HashingUtil(authConfig.bcryptCost());
        this.languageManager = new LanguageManager(this);
        this.languageManager.load();
        this.messageManager = new MessageManager(this);

        this.databaseManager = new DatabaseManager(this);
        if (!databaseManager.init()) {
            log.severe("✖ Không kết nối được Database! Tắt plugin.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        PlayerDAO playerDAO = new PlayerDAO(databaseManager, log);
        AttemptDAO attemptDAO = new AttemptDAO(databaseManager, log);
        InventoryBackupDAO backupDAO = new InventoryBackupDAO(databaseManager, log);

        this.sessionManager = new SessionManager(
                () -> authConfig.loginTimeoutSeconds(),
                () -> authConfig.attemptCooldownMs()
        );
        this.authManager = new AuthManager(
                authConfig, playerDAO, attemptDAO, hashingUtil, totpGenerator, encryptionUtil, log
        );
        this.inventoryVault = new InventoryVaultManager(this, backupDAO);

        registerCommands();
        Bukkit.getPluginManager().registerEvents(new AuthProtectionListener(this), this);

        if (authConfig.placeholderApiEnabled()
                && Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            try {
                new BloginPlaceholder(this).register();
                log.info("✔ Đã kết nối PlaceholderAPI");
            } catch (Exception e) {
                log.warning("⚠ Không đăng ký được PlaceholderAPI: " + e.getMessage());
            }
        }

        startTimeoutTask();
        startCleanupTask();

        // Nạp trước cache thống kê async để PlaceholderAPI có số liệu ngay
        databaseManager.runAsync(() -> {
            playerDAO.countPlayers();
            playerDAO.countTotpEnabled();
        });

        log.info("✔ Blogin v" + getDescription().getVersion() + " sẵn sàng ("
                + (System.currentTimeMillis() - start) + "ms, " + databaseManager.getType() + ")");
    }

    @Override
    public void onDisable() {
        if (timeoutTask != null) timeoutTask.cancel();
        if (cleanupTask != null) cleanupTask.cancel();

        // Luôn khôi phục túi đồ và hiệu ứng trước khi server tắt để không bao giờ mất đồ
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (inventoryVault != null) {
                inventoryVault.restore(p, true);
            }
            PlayerRestrictionUtil.clearEffects(p);
            PlayerRestrictionUtil.showToOthers(this, p);
            if (sessionManager != null) {
                sessionManager.cleanup(p.getUniqueId());
            }
            if (languageManager != null) {
                languageManager.clearPlayerLanguage(p.getUniqueId());
            }
        }
        if (databaseManager != null) {
            databaseManager.close();
        }
        log.info("✔ Blogin đã tắt an toàn");
    }

    private boolean initEncryption() {
        Path keyFile = getDataFolder().toPath().resolve("secret.key");
        try {
            this.encryptionUtil = new EncryptionUtil(keyFile);
            return true;
        } catch (IOException e) {
            log.log(Level.SEVERE, "✖ Lỗi đọc/tạo secret.key: " + e.getMessage(), e);
            return false;
        }
    }

    private void registerCommands() {
        register("login", new LoginCommand(this), null);
        register("register", new RegisterCommand(this), null);
        register("logout", new LogoutCommand(this), null);
        register("changepassword", new ChangePasswordCommand(this), null);

        TwoFactorCommand twoFactor = new TwoFactorCommand(this);
        register("2fa", twoFactor, twoFactor);

        LanguageCommand langCmd = new LanguageCommand(this);
        register("language", langCmd, langCmd);

        BloginAdminCommand adminCmd = new BloginAdminCommand(this, langCmd);
        register("blogin", adminCmd, adminCmd);
    }

    private void register(String name, CommandExecutor executor, TabCompleter completer) {
        var cmd = getCommand(name);
        if (cmd == null) {
            log.warning("⚠ Không tìm thấy command trong plugin.yml: " + name);
            return;
        }
        cmd.setExecutor(executor);
        if (completer != null) {
            cmd.setTabCompleter(completer);
        }
    }

    private void startTimeoutTask() {
        timeoutTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            int timeout = authConfig.loginTimeoutSeconds();
            if (timeout <= 0) return;
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (sessionManager.isAuthenticated(p.getUniqueId())) continue;
                if (p.hasPermission("blogin.bypass.timeout")) continue;

                sessionManager.tickTimeout(p.getUniqueId());
                int remain = sessionManager.getRemainingTime(p.getUniqueId());
                if (remain <= 0) {
                    String kickMsg = messageManager.get(
                            p, "auth.timeout-kick", "&cHết thời gian đăng nhập, vui lòng vào lại.");
                    p.kick(ChatUtil.parse(kickMsg));
                    continue;
                }
                // Nhắc nhẹ trên ActionBar thay vì spam kín khung chat
                if (remain % 5 == 0 || remain <= 5) {
                    boolean registered = sessionManager.isRegistered(p.getUniqueId());
                    String cmd = registered ? "/l <mk>" : "/reg <mk>";
                    PlayerRestrictionUtil.sendActionBar(this, p, messageManager.get(
                            p, "ui.timeout-bar", "&e⏳ Nhập &f{cmd} &7({time}s)",
                            "cmd", cmd, "time", String.valueOf(remain)));
                }
            }
        }, 20L, 20L);
    }

    private void startCleanupTask() {
        long intervalTicks = Math.max(600L, authConfig.cleanupIntervalSeconds() * 20L);
        cleanupTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            authManager.cleanupExpired();
            sessionManager.cleanupOrphanSessions(uuid -> Bukkit.getPlayer(uuid) != null);
            long olderThan = System.currentTimeMillis() - 86_400_000L;
            databaseManager.runAsync(() -> {
                authManager.getAttemptDAO().cleanupOldAttempts(olderThan);
                authManager.getPlayerDAO().countPlayers();
                authManager.getPlayerDAO().countTotpEnabled();
            });
        }, intervalTicks, intervalTicks);
    }

    public void reloadPluginConfig() {
        reloadConfig();
        this.authConfig = AuthConfig.from(getConfig());
        if (authManager != null) authManager.updateConfig(authConfig);
        if (languageManager != null) languageManager.load();
    }

    public static Blogin getInstance() { return instance; }
    public AuthConfig getAuthConfig() { return authConfig; }
    public DatabaseManager getDatabaseManager() { return databaseManager; }
    public AuthManager getAuthManager() { return authManager; }
    public SessionManager getSessionManager() { return sessionManager; }
    public InventoryVaultManager getInventoryVault() { return inventoryVault; }
    public LanguageManager getLanguageManager() { return languageManager; }
    public MessageManager getMessageManager() { return messageManager; }
    public HashingUtil getHashingUtil() { return hashingUtil; }
    public TOTPGenerator getTotpGenerator() { return totpGenerator; }
    public EncryptionUtil getEncryptionUtil() { return encryptionUtil; }
    public Logger getLog() { return log; }
}

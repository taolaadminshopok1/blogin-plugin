package vn.blogin.listeners;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityAirChangeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import vn.blogin.Blogin;
import vn.blogin.database.PlayerDAO.PlayerData;
import vn.blogin.utils.ChatUtil;
import vn.blogin.utils.PlayerRestrictionUtil;
import vn.blogin.utils.SoundUtil;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Listener hợp nhất toàn bộ bảo mật trước khi đăng nhập (không trùng lặp handler, không leak RAM).
 * Chặn triệt để di chuyển, dịch chuyển, chat, lệnh ngoài whitelist, đánh/nhận sát thương,
 * đói/ngạt, quái target, phá/đặt khối, tương tác block/entity/armor-stand, mở rương, ném/nhặt/đổi tay.
 */
public class AuthProtectionListener implements Listener {
    private static final long WARN_COOLDOWN_MS = 1500L;
    private static final Set<String> ALLOWED_COMMANDS = Set.of(
            "login", "l", "dangnhap",
            "register", "reg", "dangky",
            "lang", "language", "ngonngu"
    );

    private final Blogin plugin;
    private final Map<UUID, Long> lastActionBarWarn = new ConcurrentHashMap<>();

    public AuthProtectionListener(Blogin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(PlayerLoginEvent event) {
        if (event.getResult() != PlayerLoginEvent.Result.ALLOWED) return;
        Player joining = event.getPlayer();
        String ip = event.getAddress() != null ? event.getAddress().getHostAddress() : "unknown";

        // Chống giả mạo / đá người chơi đang online bằng đổi chữ hoa/thường (offline-mode)
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getName().equalsIgnoreCase(joining.getName())
                    && !online.getUniqueId().equals(joining.getUniqueId())) {
                String msg = plugin.getMessageManager().get(
                        "auth.name-online", "&cTên tài khoản này đang online trên server!");
                event.disallow(PlayerLoginEvent.Result.KICK_OTHER, ChatUtil.parse(msg));
                return;
            }
        }

        // Chặn IP đang bị khoá tạm do brute-force (đọc RAM, 0 query DB)
        if (plugin.getAuthManager().isIpLockedCached(ip)) {
            String msg = plugin.getMessageManager().get(
                    "auth.ip-locked", "&cIP của bạn đang bị tạm khóa do nhập sai nhiều lần.");
            event.disallow(PlayerLoginEvent.Result.KICK_OTHER, ChatUtil.parse(msg));
            return;
        }

        // Giới hạn số phiên đồng thời trên cùng 1 IP
        int maxPerIp = plugin.getAuthConfig().maxAccountsPerIp();
        if (maxPerIp > 0 && plugin.getSessionManager().countActiveByIp(ip) >= maxPerIp) {
            String msg = plugin.getMessageManager().get(
                    "auth.ip-limit", "&cIP của bạn đã đạt giới hạn {max} phiên đồng thời!",
                    "max", String.valueOf(maxPerIp));
            event.disallow(PlayerLoginEvent.Result.KICK_OTHER, ChatUtil.parse(msg));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        String ip = getIp(player);

        // Chặn join message mặc định nếu admin tắt broadcast, để tránh lộ/spam
        if (!plugin.getAuthConfig().broadcastJoin()) {
            event.joinMessage(null);
        }

        plugin.getSessionManager().createSession(uuid, ip);
        PlayerRestrictionUtil.applyPreAuth(plugin, player);

        // Chạy toàn bộ tra cứu DB ở luồng async
        plugin.getDatabaseManager().runAsync(
                () -> new JoinLookup(
                        plugin.getAuthManager().getPlayerDAO().getPlayerData(player.getName()),
                        plugin.getInventoryVault().getBackupDAO().loadBackup(uuid)
                ),
                lookup -> handleJoinLookup(player, ip, lookup)
        );
    }

    private void handleJoinLookup(Player player, String ip, JoinLookup lookup) {
        if (!player.isOnline()) return;
        UUID uuid = player.getUniqueId();
        PlayerData data = lookup.playerData();

        // Chống xung đột tên khác kiểu chữ hoa/thường trên offline-mode
        if (data != null && !data.uuid().equals(uuid)) {
            String msg = plugin.getMessageManager().get(
                    player, "auth.case-mismatch",
                    "&cTài khoản đã đăng ký với tên &f{name}&c. Vui lòng dùng đúng chữ hoa/thường!",
                    "name", data.displayName());
            player.kick(ChatUtil.parse(msg));
            return;
        }

        boolean registered = data != null;
        plugin.getSessionManager().setRegistered(uuid, registered);

        // Khôi phục túi đồ nếu lần trước server crash khi chưa kịp đăng nhập (chống mất & dupe)
        if (lookup.inventoryBackup() != null) {
            plugin.getInventoryVault().recoverIfNeeded(player, lookup.inventoryBackup());
        }

        // Tự động đăng nhập thông minh nếu còn phiên hợp lệ theo IP
        if (registered && plugin.getAuthManager().canAutoLogin(data, uuid, ip, System.currentTimeMillis())) {
            plugin.getSessionManager().markAuthenticated(uuid);
            PlayerRestrictionUtil.release(plugin, player);
            plugin.getDatabaseManager().runAsync(() -> plugin.getAuthManager().touchSession(uuid, ip));
            ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "auth.auto-login", "&a✔ Chào mừng {player} quay lại! (Tự động đăng nhập)",
                    "player", player.getName()));
            PlayerRestrictionUtil.sendActionBar(plugin, player, plugin.getMessageManager().get(
                    player, "ui.auto-login-bar", "&a✔ Phiên hợp lệ — vào chơi ngay!"));
            SoundUtil.play(plugin, player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.3f);
            remindStaff2FAIfNeeded(player, data);
            return;
        }

        // Chưa đăng nhập: ẩn túi đồ an toàn + gửi đúng 1 dòng chat + Title/ActionBar gọn
        plugin.getInventoryVault().hideSafely(player);
        boolean confirm = plugin.getAuthConfig().requireConfirmPassword();
        String promptChat = registered
                ? plugin.getMessageManager().get(player, "auth.prompt-login",
                        "&e» Đăng nhập: &f/l <mật_khẩu>")
                : plugin.getMessageManager().get(player,
                        confirm ? "auth.prompt-register-confirm" : "auth.prompt-register",
                        confirm ? "&e» Đăng ký: &f/reg <mật_khẩu> <nhập_lại>" : "&e» Đăng ký: &f/reg <mật_khẩu>");
        ChatUtil.send(player, promptChat);

        String titleTop = plugin.getMessageManager().get(player, "ui.title-top", "&6&lBLOGIN");
        String titleSub = registered
                ? plugin.getMessageManager().get(player, "ui.title-login", "&fNhập &a/l <mật_khẩu>")
                : plugin.getMessageManager().get(player,
                        confirm ? "ui.title-register-confirm" : "ui.title-register",
                        confirm ? "&fNhập &a/reg <mk> <mk>" : "&fNhập &a/reg <mật_khẩu>");
        PlayerRestrictionUtil.showTitle(plugin, player, titleTop, titleSub, 5, 60, 15);
        PlayerRestrictionUtil.sendActionBar(plugin, player, titleSub);
        SoundUtil.play(plugin, player, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.5f, 1.2f);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        // Khôi phục túi đồ, hiệu ứng và độ hiển thị TRƯỚC khi Paper lưu player.dat
        plugin.getInventoryVault().restore(player, false);
        PlayerRestrictionUtil.clearEffects(player);
        PlayerRestrictionUtil.showToOthers(plugin, player);
        plugin.getSessionManager().cleanup(uuid);
        plugin.getLanguageManager().clearPlayerLanguage(uuid);
        lastActionBarWarn.remove(uuid);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        if (isAuth(player)) return;
        var from = event.getFrom();
        var to = event.getTo();
        if (to == null) return;
        // Giữ nguyên yaw/pitch để người chơi xoay góc nhìn tự nhiên, chỉ khoá toạ độ XYZ
        if (from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ()) {
            var locked = from.clone();
            locked.setYaw(to.getYaw());
            locked.setPitch(to.getPitch());
            event.setTo(locked);
            warnActionBar(player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (!isAuth(event.getPlayer()) && event.getCause() != PlayerTeleportEvent.TeleportCause.PLUGIN) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        if (isAuth(player)) return;
        event.setCancelled(true);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) warnActionBar(player);
        });
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (isAuth(player)) return;
        String raw = event.getMessage();
        if (raw == null || raw.length() < 2) return;
        String token = raw.substring(1).trim().split("\\s+")[0].toLowerCase(Locale.ROOT);
        // Cắt bỏ namespace dạng "blogin:login" để tránh bypass hoặc lỗi alias
        int colon = token.indexOf(':');
        String cmd = colon >= 0 ? token.substring(colon + 1) : token;
        // Chỉ cho phép whitelist lệnh an toàn; không dùng startsWith("blogin") để tránh lộ /bloginadmin!
        if (ALLOWED_COMMANDS.contains(cmd)) return;
        for (String allowed : plugin.getAuthConfig().allowedCommands()) {
            if (allowed != null && allowed.equalsIgnoreCase(cmd)) return;
        }
        event.setCancelled(true);
        warnActionBar(player);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!isAuth(event.getPlayer())) {
            event.setCancelled(true);
            warnActionBar(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!isAuth(event.getPlayer())) {
            event.setCancelled(true);
            warnActionBar(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (!isAuth(event.getPlayer())) {
            event.setCancelled(true);
            warnActionBar(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (!isAuth(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteractAtEntity(PlayerInteractAtEntityEvent event) {
        if (!isAuth(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        if (!isAuth(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player && !isAuth(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && !isAuth(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && !isAuth(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (!isAuth(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && !isAuth(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSwapHand(PlayerSwapHandItemsEvent event) {
        if (!isAuth(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (!isAuth(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEditBook(PlayerEditBookEvent event) {
        if (!isAuth(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && !isAuth(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player damager && !isAuth(damager)) {
            event.setCancelled(true);
            warnActionBar(damager);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFood(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player && !isAuth(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onAir(EntityAirChangeEvent event) {
        if (event.getEntity() instanceof Player player && !isAuth(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTarget(EntityTargetLivingEntityEvent event) {
        if (event.getTarget() instanceof Player player && !isAuth(player)) {
            event.setCancelled(true);
        }
    }

    private boolean isAuth(Player player) {
        return plugin.getSessionManager().isAuthenticated(player.getUniqueId());
    }

    private void warnActionBar(Player player) {
        long now = System.currentTimeMillis();
        Long last = lastActionBarWarn.get(player.getUniqueId());
        if (last != null && now - last < WARN_COOLDOWN_MS) return;
        lastActionBarWarn.put(player.getUniqueId(), now);
        boolean registered = plugin.getSessionManager().isRegistered(player.getUniqueId());
        String key = registered ? "ui.title-login" : "ui.title-register";
        String fallback = registered ? "&eNhập &f/l <mật_khẩu>" : "&eNhập &f/reg <mật_khẩu>";
        PlayerRestrictionUtil.sendActionBar(plugin, player,
                plugin.getMessageManager().get(player, key, fallback));
    }

    private void remindStaff2FAIfNeeded(Player player, PlayerData data) {
        if (!plugin.getAuthConfig().twoFactorEnabled() || !plugin.getAuthConfig().twoFactorRequireForStaff()) return;
        if (!player.hasPermission("blogin.staff") && !player.hasPermission("blogin.admin")) return;
        if (data != null && data.totpEnabled()) return;
        if (plugin.getSessionManager().markReminded2FA(player.getUniqueId())) {
            ChatUtil.send(player, plugin.getMessageManager().get(
                    player, "twofa.staff-reminder",
                    "&e⚠ Bạn thuộc nhóm staff — hãy bật 2FA: &f/2fa on"));
        }
    }

    private String getIp(Player player) {
        return player.getAddress() != null && player.getAddress().getAddress() != null
                ? player.getAddress().getAddress().getHostAddress() : "unknown";
    }

    private record JoinLookup(PlayerData playerData, String inventoryBackup) { }
}

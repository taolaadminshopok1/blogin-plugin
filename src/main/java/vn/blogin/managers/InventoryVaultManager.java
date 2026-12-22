package vn.blogin.managers;

import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;
import vn.blogin.Blogin;
import vn.blogin.database.InventoryBackupDAO;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Ẩn túi đồ an toàn trước khi đăng nhập mà KHÔNG BAO GIỜ mất hoặc dupe đồ khi crash/thoát:
 * <ul>
 *   <li>Trong phiên bình thường: khôi phục trực tiếp từ bản clone trong RAM (100% không mất DataComponent).</li>
 *   <li>Trước khi xoá túi đồ: lưu bản sao dự phòng xuống SQLite/MySQL bất đồng bộ rồi mới ẩn.</li>
 *   <li>Khi server crash và khởi động lại: chỉ khôi phục backup DB nếu túi đồ hiện tại trống rỗng (chống dupe).</li>
 * </ul>
 */
public class InventoryVaultManager {
    private final Blogin plugin;
    private final InventoryBackupDAO backupDAO;
    private final Map<UUID, VaultEntry> activeVaults = new ConcurrentHashMap<>();
    private final AtomicLong tokenSeq = new AtomicLong();

    private record VaultEntry(long token, ItemStack[] snapshot, boolean hidden) { }

    public InventoryVaultManager(Blogin plugin, InventoryBackupDAO backupDAO) {
        this.plugin = plugin;
        this.backupDAO = backupDAO;
    }

    /** Ẩn túi đồ nếu được bật và người chơi thực sự có vật phẩm. */
    public void hideSafely(Player player) {
        if (player == null || !plugin.getAuthConfig().hideInventory()) return;
        UUID uuid = player.getUniqueId();
        if (activeVaults.containsKey(uuid)) return;
        if (plugin.getSessionManager().isAuthenticated(uuid)) return;

        ItemStack[] contents = player.getInventory().getContents();
        if (isInventoryEmpty(contents)) return;

        ItemStack[] clone = cloneItems(contents);
        long token = tokenSeq.incrementAndGet();
        activeVaults.put(uuid, new VaultEntry(token, clone, false));

        // Encode trên main thread (ItemStack API không thread-safe), ghi DB bất đồng bộ.
        String payload = encodeItems(clone);
        if (payload == null) {
            // Không encode được -> không xoá túi đồ để đảm bảo tuyệt đối không mất đồ.
            activeVaults.remove(uuid);
            return;
        }

        plugin.getDatabaseManager().runAsync(
                () -> backupDAO.saveBackup(uuid, payload),
                saved -> {
                    if (!Boolean.TRUE.equals(saved)) {
                        activeVaults.computeIfPresent(uuid, (id, entry) -> entry.token() == token ? null : entry);
                        return;
                    }
                    if (!player.isOnline() || plugin.getSessionManager().isAuthenticated(uuid)) {
                        plugin.getDatabaseManager().runAsync(() -> backupDAO.deleteBackup(uuid));
                        activeVaults.computeIfPresent(uuid, (id, entry) -> entry.token() == token ? null : entry);
                        return;
                    }
                    VaultEntry current = activeVaults.get(uuid);
                    if (current == null || current.token() != token) return;
                    activeVaults.put(uuid, new VaultEntry(token, clone, true));
                    player.getInventory().clear();
                    player.updateInventory();
                }
        );
    }

    /** Khôi phục túi đồ khi đăng nhập, thoát game hoặc tắt server. */
    public void restore(Player player, boolean synchronousCleanup) {
        if (player == null) return;
        UUID uuid = player.getUniqueId();
        VaultEntry entry = activeVaults.remove(uuid);
        if (entry == null) return;

        if (entry.hidden()) {
            player.getInventory().setContents(cloneItems(entry.snapshot()));
            player.updateInventory();
        }
        if (synchronousCleanup) {
            backupDAO.deleteBackup(uuid);
        } else {
            plugin.getDatabaseManager().runAsync(() -> backupDAO.deleteBackup(uuid));
        }
    }

    /** Khôi phục túi đồ từ bản sao DB nếu server bị crash lúc người chơi chưa đăng nhập. */
    public void recoverIfNeeded(Player player, String dbPayload) {
        if (player == null || dbPayload == null || dbPayload.isBlank()) return;
        UUID uuid = player.getUniqueId();
        if (activeVaults.containsKey(uuid)) return;

        ItemStack[] live = player.getInventory().getContents();
        if (isInventoryEmpty(live)) {
            ItemStack[] restored = decodeItems(dbPayload);
            if (restored != null) {
                player.getInventory().setContents(restored);
                player.updateInventory();
                plugin.getLog().info("✔ Đã khôi phục túi đồ sau sự cố cho " + player.getName());
            }
        }
        // Dù khôi phục hay player.dat vẫn còn nguyên đồ, xoá backup cũ để không dupe lần sau.
        plugin.getDatabaseManager().runAsync(() -> backupDAO.deleteBackup(uuid));
    }

    public void discardStaleBackupAsync(UUID uuid) {
        if (uuid != null && !activeVaults.containsKey(uuid)) {
            plugin.getDatabaseManager().runAsync(() -> backupDAO.deleteBackup(uuid));
        }
    }

    public InventoryBackupDAO getBackupDAO() {
        return backupDAO;
    }

    public void clearCache(UUID uuid) {
        if (uuid != null) activeVaults.remove(uuid);
    }

    private boolean isInventoryEmpty(ItemStack[] items) {
        if (items == null) return true;
        for (ItemStack item : items) {
            if (item != null && !item.getType().isAir()) {
                return false;
            }
        }
        return true;
    }

    private ItemStack[] cloneItems(ItemStack[] source) {
        ItemStack[] copy = new ItemStack[source.length];
        for (int i = 0; i < source.length; i++) {
            copy[i] = source[i] == null ? null : source[i].clone();
        }
        return copy;
    }

    @SuppressWarnings("deprecation")
    private String encodeItems(ItemStack[] items) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             BukkitObjectOutputStream dataOut = new BukkitObjectOutputStream(out)) {
            dataOut.writeInt(items.length);
            for (ItemStack item : items) {
                dataOut.writeObject(item);
            }
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Throwable t) {
            plugin.getLog().warning("⚠ Không thể snapshot túi đồ (giữ nguyên đồ người chơi): " + t.getMessage());
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private ItemStack[] decodeItems(String base64) {
        try (ByteArrayInputStream in = new ByteArrayInputStream(Base64.getDecoder().decode(base64));
             BukkitObjectInputStream dataIn = new BukkitObjectInputStream(in)) {
            int length = dataIn.readInt();
            ItemStack[] items = new ItemStack[length];
            for (int i = 0; i < length; i++) {
                items[i] = (ItemStack) dataIn.readObject();
            }
            return items;
        } catch (Throwable t) {
            plugin.getLog().warning("✖ Không thể giải mã backup túi đồ: " + t.getMessage());
            return null;
        }
    }
}

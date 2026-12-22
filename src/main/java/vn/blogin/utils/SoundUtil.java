package vn.blogin.utils;

import org.bukkit.Sound;
import org.bukkit.entity.Player;
import vn.blogin.Blogin;

/**
 * Phát âm thanh phản hồi nhẹ nhàng khi bật ui.sound.
 */
public final class SoundUtil {
    private SoundUtil() { }

    public static void play(Blogin plugin, Player player, Sound sound, float volume, float pitch) {
        if (plugin == null || player == null || sound == null) return;
        if (!plugin.getAuthConfig().uiSound()) return;
        try {
            player.playSound(player.getLocation(), sound, volume, pitch);
        } catch (RuntimeException | LinkageError ignored) {
            // Tránh lỗi tương thích âm thanh giữa các bản Paper/Spigot
        }
    }
}

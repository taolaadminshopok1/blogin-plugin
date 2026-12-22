package vn.blogin.utils;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import vn.blogin.Blogin;

import java.time.Duration;

/**
 * Áp dụng/gỡ bỏ trạng thái khoá tạm trước đăng nhập và gửi Title/ActionBar nhẹ nhàng.
 */
public final class PlayerRestrictionUtil {
    private PlayerRestrictionUtil() { }

    public static void applyPreAuth(Blogin plugin, Player player) {
        if (player == null) return;
        if (plugin.getAuthConfig().blindnessEffect()) {
            player.addPotionEffect(new PotionEffect(
                    PotionEffectType.BLINDNESS, Integer.MAX_VALUE, 0, false, false, false));
        }
        hideFromOthers(plugin, player);
    }

    public static void release(Blogin plugin, Player player) {
        if (player == null) return;
        clearEffects(player);
        showToOthers(plugin, player);
        clearTitle(plugin, player);
    }

    public static void clearEffects(Player player) {
        if (player == null) return;
        try {
            player.removePotionEffect(PotionEffectType.BLINDNESS);
            PotionEffectType slow = Compat.effectType("SLOWNESS", "SLOW");
            if (slow != null) player.removePotionEffect(slow);
            PotionEffectType jump = Compat.effectType("JUMP_BOOST", "JUMP");
            if (jump != null) player.removePotionEffect(jump);
        } catch (RuntimeException | LinkageError ignored) { }
    }

    public static void hideFromOthers(Blogin plugin, Player player) {
        if (player == null) return;
        for (Player other : player.getServer().getOnlinePlayers()) {
            if (other.getUniqueId().equals(player.getUniqueId())) continue;
            if (other.canSee(player)) {
                other.hidePlayer(plugin, player);
            }
        }
    }

    public static void showToOthers(Blogin plugin, Player player) {
        if (player == null) return;
        for (Player other : player.getServer().getOnlinePlayers()) {
            if (other.getUniqueId().equals(player.getUniqueId())) continue;
            if (!other.canSee(player)) {
                other.showPlayer(plugin, player);
            }
        }
    }

    public static void showTitle(Blogin plugin, Player player, String title, String subtitle,
                                 int fadeInTicks, int stayTicks, int fadeOutTicks) {
        if (player == null || !plugin.getAuthConfig().uiTitle()) return;
        Title.Times times = Title.Times.times(
                Duration.ofMillis(fadeInTicks * 50L),
                Duration.ofMillis(stayTicks * 50L),
                Duration.ofMillis(fadeOutTicks * 50L)
        );
        player.showTitle(Title.title(ChatUtil.parse(title), ChatUtil.parse(subtitle), times));
    }

    public static void clearTitle(Blogin plugin, Player player) {
        if (player == null || !plugin.getAuthConfig().uiTitle()) return;
        try {
            player.clearTitle();
        } catch (RuntimeException ignored) { }
    }

    public static void sendActionBar(Blogin plugin, Player player, String text) {
        if (player == null || text == null || !plugin.getAuthConfig().uiActionBar()) return;
        Component comp = ChatUtil.parse(text);
        player.sendActionBar(comp);
    }
}

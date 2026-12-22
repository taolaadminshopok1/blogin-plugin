package vn.blogin.utils;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;

/**
 * Tiện ích xử lý màu sắc Adventure/Hex/Legacy gọn nhẹ, không bloat.
 */
public final class ChatUtil {
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.builder()
                    .character('&')
                    .hexColors()
                    .useUnusualXRepeatedCharacterHexFormat()
                    .build();

    private static final String COLOR_CHARS = "0123456789abcdefklmnorABCDEFKLMNOR";

    private ChatUtil() { }

    public static Component parse(String text) {
        if (text == null || text.isEmpty()) return Component.empty();
        return LEGACY.deserialize(normalizeHex(text));
    }

    private static String normalizeHex(String text) {
        if (text.indexOf('#') < 0 && text.indexOf('§') < 0) return text;
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '§') c = '&';
            if (c == '&' && i + 7 < text.length() && text.charAt(i + 1) == '#') {
                String hex = text.substring(i + 2, i + 8);
                if (isHexString(hex)) {
                    sb.append(c).append('x');
                    for (int k = 0; k < 6; k++) {
                        sb.append(c).append(hex.charAt(k));
                    }
                    i += 7;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    public static String translate(String text) {
        if (text == null || text.isEmpty()) return "";
        String normalized = normalizeHex(text);
        StringBuilder out = new StringBuilder(normalized.length());
        int i = 0;
        while (i < normalized.length()) {
            char c = normalized.charAt(i);
            if (c == '&' && i + 13 < normalized.length()
                    && (normalized.charAt(i + 1) == 'x' || normalized.charAt(i + 1) == 'X')
                    && isExpandedHex(normalized, i)) {
                out.append('§').append('x');
                for (int k = 0; k < 6; k++) {
                    out.append('§').append(Character.toUpperCase(normalized.charAt(i + 3 + k * 2)));
                }
                i += 14;
                continue;
            }
            if (c == '&' && i + 1 < normalized.length() && COLOR_CHARS.indexOf(normalized.charAt(i + 1)) >= 0) {
                out.append('§').append(Character.toLowerCase(normalized.charAt(i + 1)));
                i += 2;
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    public static void send(CommandSender target, String text) {
        if (target == null || text == null || text.isEmpty()) return;
        target.sendMessage(parse(text));
    }

    public static void sendCopyable(CommandSender target, String prefix, String copyValue, String hoverText) {
        if (target == null || copyValue == null) return;
        Component msg = parse(prefix)
                .append(parse("&f&l" + copyValue)
                        .clickEvent(ClickEvent.copyToClipboard(copyValue))
                        .hoverEvent(HoverEvent.showText(parse(hoverText))));
        target.sendMessage(msg);
    }

    private static boolean isHexString(String s) {
        if (s.length() != 6) return false;
        for (int i = 0; i < 6; i++) {
            if (!isHexDigit(s.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isExpandedHex(String s, int i) {
        for (int k = 0; k < 6; k++) {
            int p = i + 2 + k * 2;
            if (p + 1 >= s.length() || s.charAt(p) != '&' || !isHexDigit(s.charAt(p + 1))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }
}

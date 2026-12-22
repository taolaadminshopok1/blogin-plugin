package vn.blogin.utils;

import org.mindrot.jbcrypt.BCrypt;

import java.nio.charset.StandardCharsets;

/**
 * Băm và kiểm tra mật khẩu bằng BCrypt, có kiểm soát giới hạn 72 byte UTF-8 và tự động re-hash.
 */
public class HashingUtil {
    public static final int DEFAULT_COST = 10;
    public static final int MIN_COST = 4;
    public static final int MAX_COST = 16;
    public static final int MAX_BCRYPT_BYTES = 72;

    private volatile int costFactor;

    public HashingUtil() {
        this(DEFAULT_COST);
    }

    public HashingUtil(int costFactor) {
        this.costFactor = clampCost(costFactor);
    }

    public void setCostFactor(int costFactor) {
        this.costFactor = clampCost(costFactor);
    }

    public int getCostFactor() {
        return costFactor;
    }

    public static boolean exceedsByteLimit(String plainPassword) {
        return plainPassword != null
                && plainPassword.getBytes(StandardCharsets.UTF_8).length > MAX_BCRYPT_BYTES;
    }

    public String hash(String plainPassword) {
        if (plainPassword == null || plainPassword.isEmpty()) {
            throw new IllegalArgumentException("Mật khẩu không được rỗng!");
        }
        if (exceedsByteLimit(plainPassword)) {
            throw new IllegalArgumentException("Mật khẩu vượt quá giới hạn " + MAX_BCRYPT_BYTES + " byte UTF-8 của BCrypt!");
        }
        return BCrypt.hashpw(plainPassword, BCrypt.gensalt(costFactor));
    }

    public boolean verify(String plainPassword, String hashedPassword) {
        if (plainPassword == null || plainPassword.isEmpty() || hashedPassword == null || hashedPassword.isEmpty()) {
            return false;
        }
        if (exceedsByteLimit(plainPassword)) {
            return false;
        }
        try {
            return BCrypt.checkpw(plainPassword, hashedPassword);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public boolean needsRehash(String hashedPassword) {
        if (hashedPassword == null || hashedPassword.length() < 7 || !hashedPassword.startsWith("$2")) {
            return false;
        }
        try {
            int currentCost = Integer.parseInt(hashedPassword.substring(4, 6));
            return currentCost < costFactor;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static int clampCost(int cost) {
        return Math.max(MIN_COST, Math.min(MAX_COST, cost));
    }
}

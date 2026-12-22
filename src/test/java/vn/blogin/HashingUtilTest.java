package vn.blogin;

import org.junit.jupiter.api.Test;
import vn.blogin.utils.HashingUtil;

import static org.junit.jupiter.api.Assertions.*;

class HashingUtilTest {

    @Test
    void hashAndVerifyRoundTrip() {
        HashingUtil util = new HashingUtil(4);
        String hash = util.hash("MatKhauAnToan123");
        assertTrue(hash.startsWith("$2a$04$"));
        assertTrue(util.verify("MatKhauAnToan123", hash));
        assertFalse(util.verify("SaiMatKhau", hash));
        assertFalse(util.verify("", hash));
        assertFalse(util.verify(null, hash));
        assertFalse(util.verify("abc", null));
        assertFalse(util.verify("abc", "not-a-bcrypt-hash"));
    }

    @Test
    void rejectsPasswordsOver72Utf8Bytes() {
        HashingUtil util = new HashingUtil(4);
        String tooLongAscii = "a".repeat(73);
        String tooLongUtf8 = "é".repeat(37); // 74 bytes in UTF-8
        assertTrue(HashingUtil.exceedsByteLimit(tooLongAscii));
        assertTrue(HashingUtil.exceedsByteLimit(tooLongUtf8));
        assertThrows(IllegalArgumentException.class, () -> util.hash(tooLongAscii));
        assertThrows(IllegalArgumentException.class, () -> util.hash(tooLongUtf8));
        assertFalse(util.verify(tooLongAscii, util.hash("valid123")));
    }

    @Test
    void costClampingAndNeedsRehash() {
        HashingUtil low = new HashingUtil(1);
        assertEquals(HashingUtil.MIN_COST, low.getCostFactor());
        String lowHash = low.hash("secret123");

        HashingUtil high = new HashingUtil(99);
        assertEquals(HashingUtil.MAX_COST, high.getCostFactor());

        low.setCostFactor(6);
        assertTrue(low.needsRehash(lowHash));
        assertFalse(low.needsRehash("invalid"));
        assertFalse(low.needsRehash(null));

        HashingUtil six = new HashingUtil(6);
        assertFalse(six.needsRehash(six.hash("secret123")));
    }
}

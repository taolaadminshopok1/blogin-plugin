package vn.blogin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.blogin.utils.EncryptionUtil;
import vn.blogin.utils.TOTPGenerator;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CryptoAndTotpTest {

    @Test
    void base32RfcVectorsAndRoundTrip() {
        TOTPGenerator gen = new TOTPGenerator();
        assertEquals("", gen.base32Encode(new byte[0]));
        assertEquals("MY", gen.base32Encode("f".getBytes(StandardCharsets.UTF_8)));
        assertEquals("MZXQ", gen.base32Encode("fo".getBytes(StandardCharsets.UTF_8)));
        assertEquals("MZXW6", gen.base32Encode("foo".getBytes(StandardCharsets.UTF_8)));
        assertEquals("MZXW6YTBOI", gen.base32Encode("foobar".getBytes(StandardCharsets.UTF_8)));

        byte[] sample = new byte[20];
        for (int i = 0; i < sample.length; i++) sample[i] = (byte) (i * 11 + 3);
        assertArrayEquals(sample, gen.base32Decode(gen.base32Encode(sample)));
    }

    @Test
    void totpRfc6238Vectors() {
        TOTPGenerator gen = new TOTPGenerator();
        String secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
        assertEquals("94287082", gen.generateCode(secret, 8, 30, 59L));
        assertEquals("07081804", gen.generateCode(secret, 8, 30, 1111111109L));
        assertEquals("14050471", gen.generateCode(secret, 8, 30, 1111111111L));
        assertEquals("89005924", gen.generateCode(secret, 8, 30, 1234567890L));
        assertEquals("69279037", gen.generateCode(secret, 8, 30, 2000000000L));

        String nowCode = gen.generateCode(secret, 6, 30);
        assertTrue(gen.verifyCode(secret, nowCode, 6, 30, 1));
        assertFalse(gen.verifyCode(secret, "abcdef", 6, 30, 1));
        assertFalse(gen.verifyCode(secret, null, 6, 30, 1));
    }

    @Test
    void aesGcmEncryptDecryptAndPersistence(@TempDir Path tempDir) throws Exception {
        Path keyFile = tempDir.resolve("secret.key");
        EncryptionUtil enc1 = new EncryptionUtil(keyFile);
        String plain = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP";
        String c1 = enc1.encrypt(plain);
        String c2 = enc1.encrypt(plain);

        assertNotNull(c1);
        assertTrue(enc1.isEncrypted(c1));
        assertNotEquals(c1, c2); // Random IV
        assertEquals(plain, enc1.decrypt(c1));
        assertEquals(plain, enc1.decrypt(c2));
        assertEquals(plain, enc1.decrypt(plain)); // Legacy plaintext passthrough

        EncryptionUtil enc2 = new EncryptionUtil(keyFile);
        assertEquals(plain, enc2.decrypt(c1));

        Path emptyKey = tempDir.resolve("empty.key");
        Files.writeString(emptyKey, "");
        EncryptionUtil enc3 = new EncryptionUtil(emptyKey);
        assertNotNull(enc3.encrypt(plain));

        Path badKey = tempDir.resolve("bad.key");
        Files.writeString(badKey, "not-valid-base64!!!");
        assertThrows(Exception.class, () -> new EncryptionUtil(badKey));
    }
}

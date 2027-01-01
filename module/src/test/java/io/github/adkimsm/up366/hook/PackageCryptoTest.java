package io.github.adkimsm.up366.hook;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class PackageCryptoTest {
    private static final byte[] TEST_IV = new byte[] {
            0x10, 0x21, 0x32, 0x43, 0x54, 0x65, 0x76, (byte) 0x87,
            (byte) 0x98, (byte) 0xa9, (byte) 0xba, (byte) 0xcb, (byte) 0xdc, (byte) 0xed, (byte) 0xfe, 0x0f
    };

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void detectsU3encExtensionCaseInsensitively() {
        assertTrue(PackageCrypto.isU3encFile(new File("paper.xml.u3enc")));
        assertTrue(PackageCrypto.isU3encFile(new File("QUESTION.JSON.U3ENC")));
        assertFalse(PackageCrypto.isU3encFile(new File("paper.xml")));
        assertFalse(PackageCrypto.isU3encFile(new File("u3enc")));
        assertFalse(PackageCrypto.isU3encFile(null));
    }

    @Test
    public void u3encRoundTripSupportsUtf8ChineseAndJson() {
        String payload = "{\"title\":\"听力理解第一部分\",\"items\":[{\"id\":\"q1\",\"answer\":\"选A：早上好\"}]}";
        byte[] plainBytes = payload.getBytes(StandardCharsets.UTF_8);

        byte[] encrypted = PackageCrypto.encryptU3enc(plainBytes, TEST_IV);
        assertTrue(encrypted.length >= 32);
        assertEquals(0, (encrypted.length - 16) % 16);
        assertArrayEquals(TEST_IV, Arrays.copyOf(encrypted, 16));

        byte[] decrypted = PackageCrypto.decryptU3enc(encrypted);
        assertNotNull(decrypted);
        assertEquals(payload, new String(decrypted, StandardCharsets.UTF_8));

        byte[] emptyEncrypted = PackageCrypto.encryptU3enc(new byte[0], TEST_IV);
        assertEquals(32, emptyEncrypted.length);
        assertArrayEquals(new byte[0], PackageCrypto.decryptU3enc(emptyEncrypted));
    }

    @Test
    public void u3encRejectsTruncatedUnalignedAndCorruptedCiphertext() {
        assertNull(PackageCrypto.decryptU3enc(null));
        assertNull(PackageCrypto.decryptU3enc(new byte[0]));
        assertNull(PackageCrypto.decryptU3enc(new byte[16]));
        assertNull(PackageCrypto.decryptU3enc(new byte[31]));

        byte[] valid = PackageCrypto.encryptU3enc("{\"ok\":true}".getBytes(StandardCharsets.UTF_8), TEST_IV);

        // Truncated / unaligned length
        assertNull(PackageCrypto.decryptU3enc(Arrays.copyOf(valid, valid.length - 1)));
        assertNull(PackageCrypto.decryptU3enc(new byte[33]));
        assertNull(PackageCrypto.decryptU3enc(new byte[47]));

        // Corrupted padding (XORing IV last byte flips final padding byte to > 16)
        byte[] corrupted = Arrays.copyOf(valid, valid.length);
        corrupted[15] ^= (byte) 0xff;
        assertNull(PackageCrypto.decryptU3enc(corrupted));
    }

    @Test
    public void encrRoundTripSupportsJsonObjectAndArray() {
        String objectJson = "  {\"question\":\"请选择正确答案\",\"score\":10}  ";
        byte[] encryptedObj = PackageCrypto.encryptEncr(objectJson, new byte[] {0x01, 0x00, 0x02, 0x03});
        assertEquals('e', encryptedObj[0]);
        assertEquals('n', encryptedObj[1]);
        assertEquals('c', encryptedObj[2]);
        assertEquals('r', encryptedObj[3]);
        assertEquals(objectJson, PackageCrypto.decryptEncr(encryptedObj));

        String arrayJson = "[{\"id\":1,\"text\":\"中文数组\"}]";
        byte[] encryptedArr = PackageCrypto.encryptEncr(arrayJson, new byte[] {0x0a, 0x0b, 0x0c, 0x0d});
        assertEquals(arrayJson, PackageCrypto.decryptEncr(encryptedArr));
    }

    @Test
    public void encrRejectsInvalidMagicShortInputAndNonJsonPayload() {
        assertNull(PackageCrypto.decryptEncr(null));
        assertNull(PackageCrypto.decryptEncr(new byte[0]));
        assertNull(PackageCrypto.decryptEncr("encr123".getBytes(StandardCharsets.UTF_8)));
        assertNull(PackageCrypto.decryptEncr("encr1234".getBytes(StandardCharsets.UTF_8)));

        byte[] badMagic = PackageCrypto.encryptEncr("{\"a\":1}", new byte[] {1, 2, 3, 4});
        badMagic[0] = 'E';
        assertNull(PackageCrypto.decryptEncr(badMagic));

        byte[] nonJsonXml = PackageCrypto.encryptEncr("<elements><element/></elements>", new byte[] {0, 0, 0, 0});
        assertNull(PackageCrypto.decryptEncr(nonJsonXml));

        byte[] nonJsonPlain = PackageCrypto.encryptEncr("hello world", new byte[] {0, 0, 0, 0});
        assertNull(PackageCrypto.decryptEncr(nonJsonPlain));
    }

    @Test
    public void readUtf8WithDecryptReadsPlaintextU3encAndEncrFiles() throws Exception {
        File dir = temp.newFolder();

        String plainText = "<elements><element>中文明文</element></elements>";
        File plainFile = new File(dir, "paper.xml");
        Files.write(plainFile.toPath(), plainText.getBytes(StandardCharsets.UTF_8));
        assertEquals(plainText, PackageCrypto.readUtf8WithDecrypt(plainFile, 4096));

        // Plaintext starting with "encr" whose XOR output is not JSON falls back to UTF-8 text.
        String encrPrefixPlain = "encrypted-note-not-json";
        File encrPrefixFile = new File(dir, "note.txt");
        Files.write(encrPrefixFile.toPath(), encrPrefixPlain.getBytes(StandardCharsets.UTF_8));
        assertEquals(encrPrefixPlain, PackageCrypto.readUtf8WithDecrypt(encrPrefixFile, 4096));

        String u3encPayload = "{\"id\":\"pkg-1\",\"name\":\"加密题包\"}";
        File u3encFile = new File(dir, "question.json.u3enc");
        Files.write(u3encFile.toPath(),
                PackageCrypto.encryptU3enc(u3encPayload.getBytes(StandardCharsets.UTF_8), TEST_IV));
        assertEquals(u3encPayload, PackageCrypto.readUtf8WithDecrypt(u3encFile, 4096));

        String encrPayload = "{\"questions\":[{\"id\":\"q1\",\"stem\":\"阅读理解\"}]}";
        File encrFile = new File(dir, "question.json");
        Files.write(encrFile.toPath(),
                PackageCrypto.encryptEncr(encrPayload, new byte[] {0x11, 0x22, 0x33, 0x44}));
        assertEquals(encrPayload, PackageCrypto.readUtf8WithDecrypt(encrFile, 4096));
    }

    @Test
    public void readUtf8WithDecryptRejectsOversizedCorruptedAndInvalidFiles() throws Exception {
        File dir = temp.newFolder();

        File oversized = new File(dir, "big.json");
        Files.write(oversized.toPath(), "{\"data\":\"0123456789abcdef\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> PackageCrypto.readUtf8WithDecrypt(oversized, 10));

        File corruptedU3enc = new File(dir, "broken.xml.u3enc");
        byte[] valid = PackageCrypto.encryptU3enc("<root/>".getBytes(StandardCharsets.UTF_8), TEST_IV);
        valid[15] ^= (byte) 0xff;
        Files.write(corruptedU3enc.toPath(), valid);
        IOException error = assertThrows(IOException.class,
                () -> PackageCrypto.readUtf8WithDecrypt(corruptedU3enc, 4096));
        assertEquals("u3enc_decrypt_failed", error.getMessage());

        File symlink = new File(dir, "link.json");
        Files.createSymbolicLink(symlink.toPath(), oversized.toPath());
        assertThrows(IOException.class, () -> PackageCrypto.readUtf8WithDecrypt(symlink, 4096));

        assertThrows(IOException.class, () -> PackageCrypto.readUtf8WithDecrypt(dir, 4096));
        assertThrows(IOException.class, () -> PackageCrypto.readUtf8WithDecrypt(null, 4096));
    }
}

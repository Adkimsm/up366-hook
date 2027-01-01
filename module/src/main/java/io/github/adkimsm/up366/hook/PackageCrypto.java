package io.github.adkimsm.up366.hook;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Pure-Java decryption utility for `.u3enc` (AES-128-CBC) and `encr` (XOR) package files. */
final class PackageCrypto {
    private static final String U3ENC_KEY_BASE64 = "QJBNiBmV55PDrewyne3GsA==";
    private static final SecretKeySpec U3ENC_KEY_SPEC =
            new SecretKeySpec(Base64.getDecoder().decode(U3ENC_KEY_BASE64), "AES");
    private static final String AES_CBC_PKCS5 = "AES/CBC/PKCS5Padding";
    private static final int AES_BLOCK_SIZE = 16;

    private static final int ENCR_HEADER_LENGTH = 8;
    private static final byte[] ENCR_XOR_KEY = {1, 2, 3, 4, 5, 6, 7, 8};

    private PackageCrypto() {}

    static boolean isU3encFile(File file) {
        return file != null && file.getName().toLowerCase(Locale.ROOT).endsWith(".u3enc");
    }

    static byte[] decryptU3enc(byte[] encrypted) {
        if (encrypted == null
                || encrypted.length < AES_BLOCK_SIZE * 2
                || (encrypted.length - AES_BLOCK_SIZE) % AES_BLOCK_SIZE != 0) {
            return null;
        }
        try {
            Cipher cipher = Cipher.getInstance(AES_CBC_PKCS5);
            IvParameterSpec ivSpec = new IvParameterSpec(encrypted, 0, AES_BLOCK_SIZE);
            cipher.init(Cipher.DECRYPT_MODE, U3ENC_KEY_SPEC, ivSpec);
            return cipher.doFinal(encrypted, AES_BLOCK_SIZE, encrypted.length - AES_BLOCK_SIZE);
        } catch (Exception ignored) {
            return null;
        }
    }

    static byte[] encryptU3enc(byte[] plaintext, byte[] iv) {
        if (plaintext == null) {
            throw new IllegalArgumentException("plaintext must not be null");
        }
        if (iv == null || iv.length != AES_BLOCK_SIZE) {
            throw new IllegalArgumentException("iv must be 16 bytes");
        }
        try {
            Cipher cipher = Cipher.getInstance(AES_CBC_PKCS5);
            cipher.init(Cipher.ENCRYPT_MODE, U3ENC_KEY_SPEC, new IvParameterSpec(iv));
            byte[] ciphertext = cipher.doFinal(plaintext);
            byte[] output = new byte[AES_BLOCK_SIZE + ciphertext.length];
            System.arraycopy(iv, 0, output, 0, AES_BLOCK_SIZE);
            System.arraycopy(ciphertext, 0, output, AES_BLOCK_SIZE, ciphertext.length);
            return output;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("u3enc encryption failed", e);
        }
    }

    static String decryptEncr(byte[] encrypted) {
        if (!hasEncrMagic(encrypted)) {
            return null;
        }
        int payloadLength = encrypted.length - ENCR_HEADER_LENGTH;
        byte[] plain = new byte[payloadLength];
        for (int i = 0; i < payloadLength; i++) {
            plain[i] = (byte) (encrypted[ENCR_HEADER_LENGTH + i] ^ ENCR_XOR_KEY[i % ENCR_XOR_KEY.length]);
        }
        String decoded = new String(plain, StandardCharsets.UTF_8);
        String trimmed = decoded.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        char first = trimmed.charAt(0);
        if (first != '{' && first != '[') {
            return null;
        }
        return decoded;
    }

    static byte[] encryptEncr(String jsonText, byte[] header4) {
        if (jsonText == null) {
            throw new IllegalArgumentException("jsonText must not be null");
        }
        byte[] header = header4 != null ? header4 : new byte[4];
        if (header.length != 4) {
            throw new IllegalArgumentException("header4 must be 4 bytes");
        }
        byte[] plain = jsonText.getBytes(StandardCharsets.UTF_8);
        byte[] output = new byte[ENCR_HEADER_LENGTH + plain.length];
        output[0] = 'e';
        output[1] = 'n';
        output[2] = 'c';
        output[3] = 'r';
        System.arraycopy(header, 0, output, 4, 4);
        for (int i = 0; i < plain.length; i++) {
            output[ENCR_HEADER_LENGTH + i] = (byte) (plain[i] ^ ENCR_XOR_KEY[i % ENCR_XOR_KEY.length]);
        }
        return output;
    }

    static String readUtf8WithDecrypt(File file, int maxBytes) throws IOException {
        if (file == null) {
            throw new IOException("file_null");
        }
        if (maxBytes < 0) {
            throw new IOException("invalid_max_bytes");
        }
        Path path = file.toPath();
        if (Files.isSymbolicLink(path)) {
            throw new IOException("symlink_rejected");
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("not_regular_file");
        }
        long size = Files.size(path);
        if (size > maxBytes) {
            throw new IOException("file_too_large");
        }
        byte[] bytes = readBoundedBytes(path, (int) size, maxBytes);
        if (isU3encFile(file)) {
            byte[] plain = decryptU3enc(bytes);
            if (plain == null) {
                throw new IOException("u3enc_decrypt_failed");
            }
            return new String(plain, StandardCharsets.UTF_8);
        }
        if (hasEncrMagic(bytes)) {
            String decrypted = decryptEncr(bytes);
            if (decrypted != null) {
                return decrypted;
            }
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static boolean hasEncrMagic(byte[] bytes) {
        return bytes != null
                && bytes.length >= ENCR_HEADER_LENGTH
                && bytes[0] == 'e'
                && bytes[1] == 'n'
                && bytes[2] == 'c'
                && bytes[3] == 'r';
    }

    private static byte[] readBoundedBytes(Path path, int initialCapacity, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(0, initialCapacity));
        byte[] buffer = new byte[8192];
        int total = 0;
        try (InputStream in = Files.newInputStream(path)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (read > maxBytes - total) {
                    throw new IOException("file_too_large");
                }
                out.write(buffer, 0, read);
                total += read;
            }
        }
        return out.toByteArray();
    }
}

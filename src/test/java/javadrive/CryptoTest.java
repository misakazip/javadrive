package javadrive;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class CryptoTest {
    private static final int CHUNK = 64 * 1024;

    private final Crypto crypto = new Crypto("secret".toCharArray());

    @Test
    void decryptRestoresContentOfAnySize() throws IOException {
        // Around the chunk boundaries, where the "last chunk" handling could go wrong.
        for (int size : new int[] {0, 1, CHUNK - 1, CHUNK, CHUNK + 1, 2 * CHUNK}) {
            byte[] content = new byte[size];
            Arrays.fill(content, (byte) 7);
            byte[] encrypted = encrypt(content);
            assertEquals(Crypto.encryptedSize(size), encrypted.length, "size " + size);
            assertArrayEquals(content, decrypt(crypto, encrypted), "size " + size);
        }
    }

    @Test
    void anotherRunDecryptsWithTheSamePassphraseOnly() throws IOException {
        byte[] encrypted = encrypt("content".getBytes());
        assertArrayEquals("content".getBytes(), decrypt(new Crypto("secret".toCharArray()), encrypted));
        assertThrows(CliException.class, () -> decrypt(new Crypto("other".toCharArray()), encrypted));
    }

    @Test
    void everyFileGetsItsOwnKey() throws IOException {
        // Equal content, same run: with a shared key and nonce the encrypted chunks would be equal too.
        byte[] first = encrypt("content".getBytes());
        byte[] second = encrypt("content".getBytes());
        assertFalse(Arrays.equals(first, 36, first.length, second, 36, second.length));
    }

    @Test
    void rejectsModifiedOrCutOffFiles() throws IOException {
        byte[] encrypted = encrypt(new byte[2 * CHUNK + 5]);

        byte[] flipped = encrypted.clone();
        flipped[encrypted.length - 1] ^= 1;
        assertThrows(CliException.class, () -> decrypt(crypto, flipped));

        // Cut exactly after the first chunk, so that what is left looks like a complete shorter file.
        byte[] cutOff = Arrays.copyOf(encrypted, 4 + 16 + 16 + CHUNK + 16);
        assertThrows(CliException.class, () -> decrypt(crypto, cutOff));

        assertThrows(CliException.class, () -> decrypt(crypto, "plain text".getBytes()), "not encrypted at all");
    }

    private byte[] encrypt(byte[] content) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        crypto.encrypt(new ByteArrayInputStream(content), out);
        return out.toByteArray();
    }

    private static byte[] decrypt(Crypto crypto, byte[] encrypted) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        crypto.decrypt(new ByteArrayInputStream(encrypted), out);
        return out.toByteArray();
    }
}

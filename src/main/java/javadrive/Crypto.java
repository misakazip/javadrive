package javadrive;

import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts and decrypts file contents with a passphrase, so that Drive only ever stores ciphertext.
 *
 * <p>An encrypted file is self-contained; the passphrase is all it takes to decrypt it:
 * <pre>
 * magic "JDE2" | salt (16 bytes) | file ID (16 bytes) | chunk | chunk | ...
 * </pre>
 * A master key is derived from the passphrase and the salt with PBKDF2, and from it and the random
 * file ID a key of the file's own. Each chunk is up to 64 KiB of content encrypted with AES-256-GCM,
 * which also detects any modification. Chunking keeps the memory use constant for files of any size.
 */
final class Crypto {
    /** Name suffix that marks a file on Drive as encrypted. */
    static final String SUFFIX = ".enc";

    /** Environment variable that supplies the passphrase, for use without a terminal. */
    static final String PASSPHRASE_VARIABLE = "JAVADRIVE_PASSPHRASE";

    private static final byte[] MAGIC = "JDE2".getBytes(StandardCharsets.US_ASCII);
    private static final int SALT_BYTES = 16;
    private static final int FILE_ID_BYTES = 16;
    private static final int CHUNK_BYTES = 64 * 1024;
    private static final int TAG_BYTES = 16;
    private static final int NONCE_BYTES = 12;
    private static final int ITERATIONS = 600_000;

    private final char[] passphrase;
    private final SecureRandom random = new SecureRandom();

    /** One salt for everything this run encrypts, so that the slow key derivation happens only once. */
    private final byte[] salt = randomBytes(SALT_BYTES);

    /** Master keys by salt: files encrypted in the same run share one, so each is derived only once. */
    private final Map<ByteBuffer, SecretKey> masterKeys = new HashMap<>();

    Crypto(char[] passphrase) {
        this.passphrase = passphrase;
    }

    /**
     * Takes the passphrase from the environment, or else asks for it on the terminal.
     *
     * @param confirm ask twice; a typo while encrypting would make the files unreadable
     */
    static Crypto fromUser(boolean confirm) {
        String fromEnvironment = System.getenv(PASSPHRASE_VARIABLE);
        if (fromEnvironment != null && !fromEnvironment.isEmpty()) return new Crypto(fromEnvironment.toCharArray());

        Console console = System.console();
        if (console == null) throw new CliException("no terminal to ask for the passphrase; set " + PASSPHRASE_VARIABLE);
        char[] passphrase = console.readPassword("Passphrase: ");
        if (passphrase == null || passphrase.length == 0) throw new CliException("the passphrase must not be empty");
        if (confirm && !Arrays.equals(passphrase, console.readPassword("Repeat passphrase: "))) {
            throw new CliException("the passphrases do not match");
        }
        return new Crypto(passphrase);
    }

    /** The size of the encrypted form of a file: the header, the content, and one tag per chunk. */
    static long encryptedSize(long size) {
        long chunks = Math.max(1, (size + CHUNK_BYTES - 1) / CHUNK_BYTES);
        return MAGIC.length + SALT_BYTES + FILE_ID_BYTES + size + chunks * TAG_BYTES;
    }

    void encrypt(InputStream in, OutputStream out) throws IOException {
        byte[] fileId = randomBytes(FILE_ID_BYTES);
        out.write(MAGIC);
        out.write(salt);
        out.write(fileId);
        try {
            transform(Cipher.ENCRYPT_MODE, fileKey(salt, fileId), in, out, CHUNK_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    void decrypt(InputStream in, OutputStream out) throws IOException {
        byte[] header = in.readNBytes(MAGIC.length + SALT_BYTES + FILE_ID_BYTES);
        int saltEnd = MAGIC.length + SALT_BYTES;
        if (header.length < saltEnd + FILE_ID_BYTES || !Arrays.equals(header, 0, MAGIC.length, MAGIC, 0, MAGIC.length)) {
            throw new CliException("not a file encrypted by javadrive");
        }
        byte[] fileId = Arrays.copyOfRange(header, saltEnd, header.length);
        try {
            SecretKey key = fileKey(Arrays.copyOfRange(header, MAGIC.length, saltEnd), fileId);
            transform(Cipher.DECRYPT_MODE, key, in, out, CHUNK_BYTES + TAG_BYTES);
        } catch (GeneralSecurityException e) {
            throw new CliException("cannot decrypt: wrong passphrase, or the file is damaged");
        }
    }

    /** Encrypts or decrypts chunk by chunk; {@code size} is the length of a full chunk of the input. */
    private static void transform(int mode, SecretKey key, InputStream in, OutputStream out, int size)
            throws IOException, GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] chunk = in.readNBytes(size);
        for (int counter = 0; ; counter++) {
            // Read ahead to learn whether this chunk is the last one.
            byte[] next = chunk.length == size ? in.readNBytes(size) : new byte[0];
            boolean last = next.length == 0;
            // The key belongs to this file alone, so a nonce only has to be unique within the file.
            // Made of the position and the "last" flag, it also makes reordered, dropped or
            // cut-off chunks fail to decrypt.
            byte[] nonce = ByteBuffer.allocate(NONCE_BYTES).putInt(counter).put((byte) (last ? 1 : 0)).array();
            cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * Byte.SIZE, nonce));
            out.write(cipher.doFinal(chunk));
            if (last) return;
            chunk = next;
        }
    }

    /**
     * The key for one file. Giving every file a key of its own means that no two files can ever
     * end up encrypting with the same key and nonce, however many files one run encrypts.
     */
    private SecretKey fileKey(byte[] salt, byte[] fileId) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(masterKey(salt));
        return new SecretKeySpec(mac.doFinal(fileId), "AES");
    }

    private SecretKey masterKey(byte[] salt) throws GeneralSecurityException {
        ByteBuffer id = ByteBuffer.wrap(salt);
        SecretKey key = masterKeys.get(id);
        if (key == null) {
            PBEKeySpec spec = new PBEKeySpec(passphrase, salt, ITERATIONS, 256);
            byte[] derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            key = new SecretKeySpec(derived, "HmacSHA256");
            masterKeys.put(id, key);
        }
        return key;
    }

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }
}

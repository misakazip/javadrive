package javadrive;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Properties;

/**
 * The settings in {@code ~/.javadrive/config}: the OAuth client ID and secret.
 *
 * <p>{@link Auth} keeps the tokens obtained by {@code javadrive auth} in {@code tokens/} next to it.
 */
record Config(String clientId, String clientSecret) {
    private static final Path DIR = Path.of(System.getProperty("user.home"), ".javadrive");
    static final Path FILE = DIR.resolve("config");
    static final Path TOKEN_DIR = DIR.resolve("tokens");

    private static final String TEMPLATE = """
            # javadrive configuration
            #
            # Create an OAuth client of type "Desktop app" in the Google Cloud Console
            # (https://console.cloud.google.com/apis/credentials), then fill in the
            # client ID and client secret it gives you.
            client_id=
            client_secret=
            """;

    /**
     * Creates the config file from a template.
     *
     * @return true if the file was created, false if it already existed and was left untouched
     */
    static boolean init() throws IOException {
        if (Files.exists(FILE)) return false;
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            // Create with 700/600 from the start rather than tightening afterwards,
            // so the secret is never readable by other users, not even briefly.
            Files.createDirectories(DIR, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            Files.createFile(FILE, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else {
            // Windows has no POSIX permissions; there the home directory's ACL already keeps other users out.
            Files.createDirectories(DIR);
        }
        Files.writeString(FILE, TEMPLATE);
        return true;
    }

    /** Loads the config. If it is missing or incomplete, the error says what to do next. */
    static Config load() throws IOException {
        if (Files.notExists(FILE)) {
            throw new CliException("no config file; run `javadrive init` first");
        }
        Properties props = new Properties();
        try (Reader in = Files.newBufferedReader(FILE)) {
            props.load(in);
        }
        String id = props.getProperty("client_id", "").strip();
        String secret = props.getProperty("client_secret", "").strip();
        if (id.isEmpty() || secret.isEmpty()) {
            throw new CliException("fill in client_id and client_secret in " + FILE);
        }
        return new Config(id, secret);
    }
}

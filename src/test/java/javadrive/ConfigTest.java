package javadrive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigTest {
    @Test
    void warnsAboutCredentialsOpenToOtherUsers(@TempDir Path tmp) throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path file = Files.createFile(tmp.resolve("config"));

        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));
        assertTrue(Config.tooOpen(file).orElseThrow().endsWith("(rw-r-----); run `chmod 600 " + file + "`"));
        Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rwx-----x"));
        assertTrue(Config.tooOpen(tmp).orElseThrow().endsWith("run `chmod 700 " + tmp + "`"));

        Config.protect(file);
        assertEquals(Optional.empty(), Config.tooOpen(file));
        Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rwx------"));
        assertEquals(Optional.empty(), Config.tooOpen(tmp));
        assertEquals(Optional.empty(), Config.tooOpen(tmp.resolve("missing")), "nothing to warn about yet");
    }
}

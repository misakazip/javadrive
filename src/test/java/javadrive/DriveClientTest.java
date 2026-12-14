package javadrive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.model.File;
import com.google.api.services.drive.model.FileList;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks that path resolution leads to the right Drive API requests.
 *
 * <p>Nothing goes over the network: a fake HTTP layer poses as a My Drive with this layout:
 * <pre>
 * /            (id: ROOT)
 * ├── docs/    (id: DOCS)
 * │   └── b.txt (id: B)
 * └── a.txt    (id: A)
 * </pre>
 */
class DriveClientTest {
    private static final String FOLDER = "application/vnd.google-apps.folder";
    private static final Pattern QUERY = Pattern.compile("(?:name = '(.*)' and )?'(.*)' in parents and trashed = false");

    private final List<File> entries = new ArrayList<>(List.of(
            entry("DOCS", "docs", FOLDER, "ROOT"),
            entry("B", "b.txt", "text/plain", "DOCS"),
            entry("A", "a.txt", "text/plain", "ROOT")));

    /** Every modifying request (POST / PATCH / DELETE) that was sent, as "METHOD path". */
    private final List<String> writes = new ArrayList<>();

    /** How many entries the fake has created; their IDs are NEW1, NEW2, ... */
    private int createdCount;

    /** URL and body of the last of them. */
    private GenericUrl writeUrl;
    private File writeBody;

    /** The content of every file: what downloads return, replaced by the content of the last upload. */
    private byte[] media = "content".getBytes();

    /** The lines that the client reports, as printed with -v. */
    private final List<String> log = new ArrayList<>();

    private final DriveClient drive = new DriveClient(
            new Drive.Builder(new FakeDrive(), Auth.JSON, null).setApplicationName("test").build(), log::add);

    @Test
    void listReturnsDirectChildren() throws IOException {
        assertEquals(List.of("docs", "a.txt"), drive.list("/").stream().map(File::getName).toList());
        assertEquals(List.of("b.txt"), drive.list("drive:/docs/").stream().map(File::getName).toList());
        assertEquals(List.of("a.txt"), drive.list("/a.txt").stream().map(File::getName).toList());
        assertThrows(CliException.class, () -> drive.list("/docs/none"));
    }

    @Test
    void mkdirCreatesInsideParentFolder() throws IOException {
        drive.mkdir("/docs/new");
        assertEquals("new", writeBody.getName());
        assertEquals(List.of("DOCS"), writeBody.getParents());
        assertEquals(FOLDER, writeBody.getMimeType());

        assertThrows(CliException.class, () -> drive.mkdir("/docs"), "existing path");
        assertThrows(CliException.class, () -> drive.mkdir("/none/new"), "missing parent");
    }

    @Test
    void moveIntoExistingFolderKeepsName() throws IOException {
        drive.move("/a.txt", "/docs/");
        assertEquals("/drive/v3/files/A", writeUrl.getRawPath());
        assertEquals("DOCS", writeUrl.getFirst("addParents"));
        assertEquals("ROOT", writeUrl.getFirst("removeParents"));
        assertEquals("a.txt", writeBody.getName());
    }

    @Test
    void moveToNewPathRenames() throws IOException {
        drive.move("/a.txt", "/renamed.txt");
        assertNull(writeUrl.getFirst("addParents"), "no parent swap within the same folder");
        assertEquals("renamed.txt", writeBody.getName());

        drive.move("/a.txt", "/docs/renamed.txt");
        assertEquals("DOCS", writeUrl.getFirst("addParents"));
        assertEquals("renamed.txt", writeBody.getName());
    }

    @Test
    void rejectsConflictingDestinations() {
        assertThrows(CliException.class, () -> drive.move("/a.txt", "/docs/b.txt"), "existing file");
        assertThrows(CliException.class, () -> drive.move("/docs/b.txt", "/docs"), "same name inside the folder");
        assertThrows(CliException.class, () -> drive.move("/a.txt", "/none/"), "missing folder");
        assertThrows(CliException.class, () -> drive.copy("/docs", "/copy", false), "copying a folder without -r");
    }

    @Test
    void recursiveCopyRecreatesFolderAndCopiesItsEntries() throws IOException {
        drive.copy("/docs", "/copy", true);
        assertEquals(List.of("POST /drive/v3/files", "POST /drive/v3/files/B/copy"), writes);
        assertEquals("b.txt", writeBody.getName());
        assertEquals(List.of("NEW1"), writeBody.getParents(), "copied into the newly created folder");
    }

    @Test
    void recursiveCopyIntoItselfDoesNotCopyTheCopy() throws IOException {
        drive.mkdir("/docs/sub");
        writes.clear();

        // The copy lands in /docs/sub/docs, which the walk over /docs reaches again through sub.
        drive.copy("/docs", "/docs/sub/", true);
        assertEquals(
                List.of("POST /drive/v3/files", "POST /drive/v3/files/B/copy", "POST /drive/v3/files"),
                writes,
                "docs, b.txt and sub are each copied once, and the new copy inside sub is left alone");
    }

    @Test
    void recursiveUploadRecreatesDirectories(@TempDir Path tmp) throws IOException {
        Files.createDirectories(tmp.resolve("top/sub"));
        assertThrows(CliException.class, () -> drive.upload(tmp.resolve("top"), "drive:/docs/", false, null));

        drive.upload(tmp.resolve("top"), "drive:/docs/", true, null);
        assertEquals(List.of("POST /drive/v3/files", "POST /drive/v3/files"), writes);
        assertEquals("sub", writeBody.getName());
        assertEquals(List.of("NEW1"), writeBody.getParents(), "created inside the uploaded top folder");
    }

    @Test
    void recursiveDownloadRecreatesFolders(@TempDir Path tmp) throws IOException {
        assertThrows(CliException.class, () -> drive.download("drive:/docs", tmp, false, null));

        drive.download("drive:/docs", tmp, true, null);
        assertEquals("content", Files.readString(tmp.resolve("docs/b.txt")));
        assertThrows(FileAlreadyExistsException.class, () -> drive.download("drive:/docs", tmp, true, null), "never merges");
    }

    @Test
    void encryptedUploadIsMarkedAndDecryptedOnDownload(@TempDir Path tmp) throws IOException {
        Crypto crypto = new Crypto("secret".toCharArray());
        Path plain = Files.writeString(tmp.resolve("plain.txt"), "plain");
        assertThrows(CliException.class, () -> drive.upload(plain, "drive:/docs/other.txt", false, crypto),
                "a name in DEST without the suffix");

        drive.upload(plain, "drive:/docs/", false, crypto);
        assertEquals("plain.txt.enc", writeBody.getName());
        assertFalse(new String(media).contains("plain"), "only ciphertext is sent");

        entries.add(entry("E", "plain.txt.enc", "application/octet-stream", "DOCS"));
        Path out = Files.createDirectory(tmp.resolve("out"));
        drive.download("drive:/docs/plain.txt.enc", out, false, crypto);
        assertEquals("plain", Files.readString(out.resolve("plain.txt")), "decrypted, under the name without the suffix");

        Path failed = tmp.resolve("failed");
        Crypto wrong = new Crypto("other".toCharArray());
        assertThrows(CliException.class, () -> drive.download("drive:/docs/plain.txt.enc", failed, false, wrong));
        assertFalse(Files.exists(failed), "no partial file is left behind");
    }

    @Test
    void reportsEachCompletedStep(@TempDir Path tmp) throws IOException {
        drive.copy("drive:/docs", "/copy", true);
        drive.mkdir("/docs/new/");
        drive.move("/a.txt", "drive:/docs/");
        drive.remove("/a.txt", false, false);
        drive.remove("/a.txt", false, true);
        drive.download("drive:/docs/b.txt", tmp, false, null);
        drive.upload(tmp.resolve("b.txt"), "drive:/", false, null);
        assertEquals(
                List.of(
                        "drive:/docs -> drive:/copy",
                        "drive:/docs/b.txt -> drive:/copy/b.txt",
                        "created folder /docs/new",
                        "/a.txt -> /docs/a.txt",
                        "trashed /a.txt",
                        "deleted /a.txt",
                        "drive:/docs/b.txt -> " + tmp.resolve("b.txt"),
                        tmp.resolve("b.txt") + " -> drive:/b.txt"),
                log);
    }

    @Test
    void namesFromDriveCannotLeaveTheDestinationOrControlTheTerminal(@TempDir Path tmp) throws IOException {
        entries.add(entry("ESC", "red\u001b[31m", FOLDER, "ROOT"));
        drive.download("drive:/red\u001b[31m", tmp, true, null);
        assertEquals(List.of("drive:/red?[31m -> " + tmp.resolve("red?[31m")), log, "control characters are not printed");

        entries.add(entry("UP", "..", "text/plain", "DOCS"));
        assertThrows(CliException.class, () -> drive.download("drive:/docs", tmp, true, null));
        entries.add(entry("UPENC", "...enc", "text/plain", "ROOT"));
        Crypto crypto = new Crypto("secret".toCharArray());
        assertThrows(CliException.class, () -> drive.download("drive:/...enc", tmp, false, crypto), "\"..\" once decrypted");
    }

    @Test
    void removeTrashesAndRequiresRecursiveFlagForFolders() throws IOException {
        drive.remove("/a.txt", false, false);
        assertEquals("/drive/v3/files/A", writeUrl.getRawPath());
        assertEquals(true, writeBody.getTrashed());

        assertThrows(CliException.class, () -> drive.remove("/docs", false, false));
        drive.remove("/docs", true, false);
        assertEquals("/drive/v3/files/DOCS", writeUrl.getRawPath());
    }

    @Test
    void permanentRemoveDeletesInsteadOfTrashing() throws IOException {
        drive.remove("/a.txt", false, true);
        assertThrows(CliException.class, () -> drive.remove("/docs", false, true));
        assertEquals(List.of("DELETE /drive/v3/files/A"), writes);
    }

    private static File entry(String id, String name, String mimeType, String parent) {
        return new File().setId(id).setName(name).setMimeType(mimeType).setParents(List.of(parent));
    }

    /** An HTTP layer that mimics just the part of the Drive API that DriveClient uses. */
    private final class FakeDrive extends MockHttpTransport {
        @Override
        public LowLevelHttpRequest buildRequest(String method, String url) {
            return new MockLowLevelHttpRequest(url) {
                @Override
                public LowLevelHttpResponse execute() throws IOException {
                    MockLowLevelHttpResponse response = new MockLowLevelHttpResponse().setContentType("application/json");
                    GenericUrl parsed = new GenericUrl(url);
                    if ("media".equals(parsed.getFirst("alt"))) return response.setContent(media);
                    // A file is uploaded in two steps: a POST with its metadata, answered with the
                    // address to PUT the content to.
                    if (method.equals("PUT")) {
                        ByteArrayOutputStream content = new ByteArrayOutputStream();
                        getStreamingContent().writeTo(content);
                        media = content.toByteArray();
                        return response.setContent("{}");
                    }
                    if (parsed.getRawPath().startsWith("/upload/")) response.addHeader("Location", "https://fake.invalid/content");
                    return response.setContent(respond(method, parsed, getContentAsString()));
                }
            };
        }

        private String respond(String method, GenericUrl url, String body) throws IOException {
            if (!method.equals("GET")) {
                writes.add(method + " " + url.getRawPath());
                if (method.equals("DELETE")) return "";
                writeUrl = url;
                writeBody = Auth.JSON.fromString(body, File.class);
                File created = new File().setId("NEW" + ++createdCount);
                // Newly created folders show up in later listings, as they do on the real Drive.
                if (FOLDER.equals(writeBody.getMimeType())) {
                    entries.add(entry(created.getId(), writeBody.getName(), FOLDER, writeBody.getParents().get(0)));
                }
                return Auth.JSON.toString(created);
            }
            if (url.getRawPath().endsWith("/files/root")) {
                return Auth.JSON.toString(new File().setId("ROOT").setMimeType(FOLDER));
            }
            Matcher q = QUERY.matcher((String) url.getFirst("q"));
            if (!q.matches()) throw new AssertionError("unexpected query: " + url.getFirst("q"));
            return Auth.JSON.toString(new FileList().setFiles(entries.stream()
                    .filter(e -> e.getParents().contains(q.group(2)))
                    .filter(e -> q.group(1) == null || e.getName().equals(q.group(1)))
                    .toList()));
        }
    }
}

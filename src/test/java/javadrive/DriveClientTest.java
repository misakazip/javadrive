package javadrive;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private final DriveClient drive = new DriveClient(
            new Drive.Builder(new FakeDrive(), Auth.JSON, null).setApplicationName("test").build());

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
        assertThrows(CliException.class, () -> drive.upload(tmp.resolve("top"), "drive:/docs/", false));

        drive.upload(tmp.resolve("top"), "drive:/docs/", true);
        assertEquals(List.of("POST /drive/v3/files", "POST /drive/v3/files"), writes);
        assertEquals("sub", writeBody.getName());
        assertEquals(List.of("NEW1"), writeBody.getParents(), "created inside the uploaded top folder");
    }

    @Test
    void recursiveDownloadRecreatesFolders(@TempDir Path tmp) throws IOException {
        assertThrows(CliException.class, () -> drive.download("drive:/docs", tmp, false));

        drive.download("drive:/docs", tmp, true);
        assertEquals("content", Files.readString(tmp.resolve("docs/b.txt")));
        assertThrows(FileAlreadyExistsException.class, () -> drive.download("drive:/docs", tmp, true), "never merges");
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
                    return new MockLowLevelHttpResponse()
                            .setContentType("application/json")
                            .setContent(respond(method, new GenericUrl(url), getContentAsString()));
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
            if ("media".equals(url.getFirst("alt"))) return "content";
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

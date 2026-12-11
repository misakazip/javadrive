package javadrive;

import com.google.api.client.http.FileContent;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.model.File;
import com.google.api.services.drive.model.FileList;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * A client that operates on Google Drive by path.
 *
 * <p>Drive identifies files by ID and has no notion of a path. This class resolves paths, with My Drive
 * as {@code /}, to IDs, so that its operations resemble file handling on Linux.
 */
final class DriveClient {
    /** Prefix that marks a path as being on Drive rather than local ({@code drive:/Documents}). */
    static final String PREFIX = "drive:";

    private static final String FOLDER_TYPE = "application/vnd.google-apps.folder";

    /** The metadata fields this class needs. */
    private static final String FIELDS = "id, name, mimeType, size, modifiedTime, parents";

    /** Where an entry is about to be created: the parent folder's ID and the name inside it. */
    private record Target(String parentId, String name) {
        File metadata() {
            return new File().setName(name).setParents(List.of(parentId));
        }
    }

    private final Drive service;

    DriveClient(Drive service) {
        this.service = service;
    }

    static boolean isFolder(File file) {
        return FOLDER_TYPE.equals(file.getMimeType());
    }

    // ---- Operations ----

    /** Returns the entries directly inside a folder, or the entry itself for a file (like {@code ls}). */
    List<File> list(String path) throws IOException {
        File entry = resolve(path);
        return isFolder(entry) ? children(entry.getId()) : List.of(entry);
    }

    void mkdir(String path) throws IOException {
        Target target = destination(path, null);
        service.files().create(target.metadata().setMimeType(FOLDER_TYPE)).execute();
    }

    /** Moves or renames: into {@code dst} if it is an existing folder, otherwise to the name {@code dst}. */
    void move(String src, String dst) throws IOException {
        File file = resolve(src);
        Target target = destination(dst, file.getName());

        Drive.Files.Update update = service.files().update(file.getId(), new File().setName(target.name()));
        // Moving on Drive means swapping parent folders; a rename within the same folder needs no swap.
        List<String> parents = file.getParents() == null ? List.of() : file.getParents();
        if (!parents.contains(target.parentId())) {
            update.setAddParents(target.parentId());
            if (!parents.isEmpty()) update.setRemoveParents(String.join(",", parents));
        }
        update.execute();
    }

    /** Moves to the trash. Not a permanent deletion: it can be restored from the Drive UI within 30 days. */
    void trash(String path, boolean recursive) throws IOException {
        File entry = resolve(path);
        if (isFolder(entry) && !recursive) {
            throw new CliException("is a folder (use -r to trash it with its contents): " + path);
        }
        service.files().update(entry.getId(), new File().setTrashed(true)).execute();
    }

    /** Uploads a local file. */
    void upload(Path local, String dst) throws IOException {
        if (!Files.isRegularFile(local)) throw new CliException("not a regular file: " + local);
        Target target = destination(dst, local.getFileName().toString());
        // When the type cannot be determined (null), Drive detects it on its side.
        FileContent content = new FileContent(Files.probeContentType(local), local.toFile());
        service.files().create(target.metadata(), content).execute();
    }

    /** Downloads a file. If {@code dst} is a directory, the file is saved in it under its Drive name. */
    void download(String src, Path dst) throws IOException {
        File file = requireFile(src);
        // Drive names may contain '/', which would otherwise let the file land outside the destination directory.
        Path target = Files.isDirectory(dst) ? dst.resolve(file.getName().replace('/', '_')) : dst;
        // CREATE_NEW: never overwrite an existing file (fails with FileAlreadyExistsException instead).
        OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW);
        try (out) {
            service.files().get(file.getId()).executeMediaAndDownloadTo(out);
        } catch (IOException e) {
            // Remove the leftovers of a failed download, so they are not mistaken for a complete file.
            Files.deleteIfExists(target);
            throw e;
        }
    }

    /** Duplicates a file within Drive. */
    void copy(String src, String dst) throws IOException {
        File file = requireFile(src);
        Target target = destination(dst, file.getName());
        service.files().copy(file.getId(), target.metadata()).execute();
    }

    // ---- Path resolution ----

    /** Returns the existing entry a path points to, or fails if there is none. */
    private File resolve(String path) throws IOException {
        return walk(segments(path));
    }

    private File requireFile(String path) throws IOException {
        File entry = resolve(path);
        if (isFolder(entry)) throw new CliException("cannot copy a folder: " + path);
        return entry;
    }

    /**
     * Resolves the destination path of {@code cp} or {@code mv} to "parent folder + name",
     * following the same rules as Linux:
     *
     * <ul>
     *   <li>the path does not exist: create it in its parent folder, under the path's last name</li>
     *   <li>the path is an existing folder: create inside it, under {@code fallbackName}</li>
     * </ul>
     *
     * <p>Drive would happily put several entries with the same name into one folder, so a name clash is an error.
     *
     * @param fallbackName the name to use inside an existing folder; {@code null} treats an existing
     *     folder as a clash too (for mkdir)
     */
    private Target destination(String path, String fallbackName) throws IOException {
        List<String> segments = segments(path);
        File folder = walk(segments.subList(0, Math.max(0, segments.size() - 1)));
        if (!segments.isEmpty()) {
            Optional<File> existing = find(folder.getId(), segments.getLast());
            if (existing.isEmpty()) {
                // A trailing '/' means a folder was intended, so do not take it as a new name.
                if (path.endsWith("/") && fallbackName != null) throw notFound(segments);
                return new Target(folder.getId(), segments.getLast());
            }
            folder = existing.get();
        }
        // Reaching this point means the path itself already exists.
        if (fallbackName == null || !isFolder(folder)) throw new CliException("already exists: " + path);
        if (find(folder.getId(), fallbackName).isPresent()) {
            throw new CliException("already exists: " + fallbackName + " in " + path);
        }
        return new Target(folder.getId(), fallbackName);
    }

    /** Follows the names one by one, starting from the top of My Drive. */
    private File walk(List<String> segments) throws IOException {
        // Turn the alias "root" into the real ID, so that parent folder IDs can be compared with each other.
        File current = service.files().get("root").setFields(FIELDS).execute();
        for (String name : segments) {
            current = find(current.getId(), name).orElseThrow(() -> notFound(segments));
        }
        return current;
    }

    /** Looks up an entry by name directly inside a folder. */
    private Optional<File> find(String folderId, String name) throws IOException {
        // shortcut: with several entries of the same name only the first is used; add addressing by ID if they must be told apart.
        return query("name = '%s' and '%s' in parents and trashed = false".formatted(quote(name), quote(folderId)))
                .stream().findFirst();
    }

    /** Returns all entries directly inside a folder, folders first, then by name (trashed ones excluded). */
    private List<File> children(String folderId) throws IOException {
        return query("'%s' in parents and trashed = false".formatted(quote(folderId)));
    }

    /** Fetches every entry matching a search query, across all result pages. */
    private List<File> query(String q) throws IOException {
        Drive.Files.List request = service.files().list()
                .setQ(q)
                .setFields("nextPageToken, files(" + FIELDS + ")")
                .setOrderBy("folder, name")
                .setPageSize(1000);
        List<File> files = new ArrayList<>();
        do {
            FileList page = request.execute();
            files.addAll(page.getFiles());
            request.setPageToken(page.getNextPageToken());
        } while (request.getPageToken() != null);
        return files;
    }

    /** Splits a path into names, ignoring a leading {@code drive:} and redundant {@code /}. */
    private static List<String> segments(String path) {
        String bare = path.startsWith(PREFIX) ? path.substring(PREFIX.length()) : path;
        return Arrays.stream(bare.split("/")).filter(name -> !name.isEmpty()).toList();
    }

    /** Search queries delimit string literals with ', so \ and ' inside a value must be escaped. */
    private static String quote(String value) {
        return value.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static CliException notFound(List<String> segments) {
        return new CliException("no such file or folder: /" + String.join("/", segments));
    }
}

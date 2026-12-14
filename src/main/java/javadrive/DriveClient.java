package javadrive;

import com.google.api.client.http.InputStreamContent;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.model.File;
import com.google.api.services.drive.model.FileList;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;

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

    /** MIME type prefix shared by folders and Google's own document formats (Docs, Sheets, ...). */
    private static final String GOOGLE_TYPE_PREFIX = "application/vnd.google-apps.";

    /** The metadata fields this class needs. */
    private static final String FIELDS = "id, name, mimeType, size, modifiedTime, parents";

    /**
     * Where an entry is about to be created: the parent folder's ID and the name inside it.
     *
     * @param path the full path of the new entry, for messages
     */
    private record Target(String parentId, String name, String path) {
        File metadata() {
            return new File().setName(name).setParents(List.of(parentId));
        }

        /** The target for an entry inside the folder that was created at this target. */
        Target child(String folderId, String childName) {
            return new Target(folderId, childName, path + "/" + childName);
        }
    }

    private final Drive service;

    /** Receives one line per completed step (for {@code -v}); {@code null} to report nothing. */
    private final Consumer<String> log;

    DriveClient(Drive service, Consumer<String> log) {
        this.service = service;
        this.log = log;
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
        createFolder(target);
        report("created folder " + target.path(), null);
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
        report(display(src) + " -> " + target.path(), null);
    }

    /**
     * Moves to the trash, from where it can be restored in the Drive UI within 30 days. With
     * {@code permanent} it is deleted right away instead and cannot be restored.
     */
    void remove(String path, boolean recursive, boolean permanent) throws IOException {
        File entry = resolve(path);
        if (isFolder(entry) && !recursive) {
            throw new CliException("is a folder (use -r to remove it with its contents): " + path);
        }
        if (permanent) service.files().delete(entry.getId()).execute();
        else service.files().update(entry.getId(), new File().setTrashed(true)).execute();
        report((permanent ? "deleted " : "trashed ") + display(path), null);
    }

    /**
     * Uploads a local file, or with {@code recursive} a directory and everything below it.
     *
     * @param crypto encrypts every file and marks it with {@link Crypto#SUFFIX}; {@code null} uploads as is
     */
    void upload(Path local, String dst, boolean recursive, Crypto crypto) throws IOException {
        if (!Files.isDirectory(local) && !Files.isRegularFile(local)) {
            throw new CliException("no such file or directory: " + local);
        }
        requireRecursive(Files.isDirectory(local), recursive, local);
        // Normalize first, so that "." and "dir/" yield the directory's actual name.
        String name = local.toAbsolutePath().normalize().getFileName().toString();
        boolean encrypt = crypto != null && !Files.isDirectory(local);
        Target target = destination(dst, encrypt ? name + Crypto.SUFFIX : name);
        // Downloads recognize encrypted files by their name, so a name given in DEST must carry the suffix too.
        if (encrypt && !target.name().endsWith(Crypto.SUFFIX)) {
            throw new CliException("the name of an encrypted file must end in " + Crypto.SUFFIX + ": " + dst);
        }
        try (Progress progress = uploadProgress(local, crypto)) {
            uploadTree(local, target, crypto, progress);
        }
    }

    /** Measures what an upload is going to transfer: the same files that {@link #uploadTree} picks. */
    private static Progress uploadProgress(Path local, Crypto crypto) throws IOException {
        List<Path> files = List.of(local);
        if (Files.isDirectory(local)) {
            // toRealPath: the walk would not enter a starting directory that is a symbolic link.
            try (Stream<Path> tree = Files.walk(local.toRealPath())) {
                files = tree.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList();
            }
        }
        long total = 0;
        for (Path file : files) total += crypto == null ? Files.size(file) : Crypto.encryptedSize(Files.size(file));
        return new Progress(files.size(), total);
    }

    private void uploadTree(Path local, Target target, Crypto crypto, Progress progress) throws IOException {
        if (!Files.isDirectory(local)) {
            if (crypto == null) {
                // When the type cannot be determined (null), Drive detects it on its side.
                send(local, Files.probeContentType(local), target, progress);
                report(local + " -> " + PREFIX + target.path(), progress);
                return;
            }
            // shortcut: the ciphertext is staged in a temporary file, which needs as much free space as the file itself; encrypt while uploading if that becomes a problem.
            Path staged = Files.createTempFile("javadrive", Crypto.SUFFIX);
            try {
                try (InputStream in = Files.newInputStream(local); OutputStream out = Files.newOutputStream(staged)) {
                    crypto.encrypt(in, out);
                }
                send(staged, "application/octet-stream", target, progress);
            } finally {
                Files.delete(staged);
            }
            report(local + " -> " + PREFIX + target.path(), progress);
            return;
        }
        String folderId = createFolder(target);
        report(local + " -> " + PREFIX + target.path(), progress);
        try (DirectoryStream<Path> children = Files.newDirectoryStream(local)) {
            for (Path child : children) {
                // Drive has no symbolic links, and following them could recurse forever on a cycle.
                if (Files.isSymbolicLink(child) || !(Files.isDirectory(child) || Files.isRegularFile(child))) {
                    progress.erase();
                    System.err.println(Terminal.printable("javadrive: skipping (not a regular file or directory): " + child));
                    continue;
                }
                String name = child.getFileName().toString();
                boolean encrypt = crypto != null && !Files.isDirectory(child);
                uploadTree(child, target.child(folderId, encrypt ? name + Crypto.SUFFIX : name), crypto, progress);
            }
        }
    }

    /** Creates a file on Drive with the content of a local file. */
    private void send(Path file, String type, Target target, Progress progress) throws IOException {
        long size = Files.size(file);
        // Buffered, so that the stream can go back for a retry. Otherwise the uploader would read
        // ahead through a buffer of its own, and the progress would advance in a few large steps.
        InputStream content = new BufferedInputStream(Files.newInputStream(file));
        try (InputStream in = progress.wrap(content, target.name())) {
            service.files().create(target.metadata(), new InputStreamContent(type, in).setLength(size)).execute();
        }
    }

    /**
     * Downloads a file, or with {@code recursive} a folder and everything below it.
     * If {@code dst} is a directory, the copy is placed in it under its Drive name.
     *
     * @param crypto decrypts the files marked with {@link Crypto#SUFFIX} and drops the suffix from
     *     their names; {@code null} downloads everything as is
     */
    void download(String src, Path dst, boolean recursive, Crypto crypto) throws IOException {
        File entry = resolve(src);
        requireRecursive(isFolder(entry), recursive, src);
        // Create the directories first and collect the files, so that the total is known before the first transfer.
        List<Download> files = new ArrayList<>();
        Path target = Files.isDirectory(dst) ? dst.resolve(localName(entry, crypto)) : dst;
        downloadTree(new Download(entry, display(src), target), crypto, files);
        long total = 0;
        for (Download file : files) total += file.entry().getSize() == null ? 0 : file.entry().getSize();
        try (Progress progress = new Progress(files.size(), total)) {
            for (Download file : files) {
                fetch(file.entry(), file.target(), crypto, progress);
                report(PREFIX + file.path() + " -> " + file.target(), progress);
            }
        }
    }

    /** An entry to download: its path on Drive (for messages) and the local path to create. */
    private record Download(File entry, String path, Path target) {}

    /** Recreates the folders at and below {@code download} locally, and adds the files to download to {@code files}. */
    private void downloadTree(Download download, Crypto crypto, List<Download> files) throws IOException {
        if (!isFolder(download.entry())) {
            files.add(download);
            return;
        }
        // Like CREATE_NEW in fetch, this fails on an existing path: downloads never merge into or overwrite anything.
        Files.createDirectory(download.target());
        report(PREFIX + download.path() + " -> " + download.target(), null);
        for (File child : children(download.entry().getId())) {
            // Google Docs, Sheets etc. have no binary content to download; one of them should not abort the whole tree.
            if (!isFolder(child) && child.getMimeType().startsWith(GOOGLE_TYPE_PREFIX)) {
                System.err.println(
                        Terminal.printable("javadrive: skipping (Google document, cannot be downloaded): " + child.getName()));
                continue;
            }
            String path = download.path() + "/" + child.getName();
            downloadTree(new Download(child, path, download.target().resolve(localName(child, crypto))), crypto, files);
        }
    }

    /** Downloads the content of one file. */
    private void fetch(File entry, Path target, Crypto crypto, Progress progress) throws IOException {
        // CREATE_NEW: never overwrite an existing file (fails with FileAlreadyExistsException instead).
        OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW);
        try (out) {
            InputStream content = service.files().get(entry.getId()).executeMediaAsInputStream();
            try (InputStream in = progress.wrap(content, entry.getName())) {
                if (isEncrypted(entry, crypto)) crypto.decrypt(in, out);
                else in.transferTo(out);
            }
        } catch (IOException | RuntimeException e) {
            // Remove the leftovers of a failed download, so they are not mistaken for a complete file.
            Files.deleteIfExists(target);
            throw e;
        }
    }

    /** Duplicates a file within Drive, or with {@code recursive} a folder and everything below it. */
    void copy(String src, String dst, boolean recursive) throws IOException {
        File entry = resolve(src);
        requireRecursive(isFolder(entry), recursive, src);
        copyTree(entry, display(src), destination(dst, entry.getName()), null);
    }

    /** @param copyRootId the ID of the topmost folder created by this copy, or {@code null} before it exists */
    private void copyTree(File entry, String path, Target target, String copyRootId) throws IOException {
        if (!isFolder(entry)) {
            service.files().copy(entry.getId(), target.metadata()).execute();
            report(PREFIX + path + " -> " + PREFIX + target.path(), null);
            return;
        }
        // Drive cannot copy folders, so recreate the folder and copy its entries one by one.
        String folderId = createFolder(target);
        report(PREFIX + path + " -> " + PREFIX + target.path(), null);
        if (copyRootId == null) copyRootId = folderId;
        for (File child : children(entry.getId())) {
            // When a folder is copied into itself, the copy shows up among the entries to copy;
            // copying it too would never end.
            if (child.getId().equals(copyRootId)) continue;
            copyTree(child, path + "/" + child.getName(), target.child(folderId, child.getName()), copyRootId);
        }
    }

    /** Creates a folder and returns its ID. */
    private String createFolder(Target target) throws IOException {
        return service.files().create(target.metadata().setMimeType(FOLDER_TYPE)).setFields("id").execute().getId();
    }

    /** Reports a completed step when running verbosely. */
    private void report(String message, Progress progress) {
        if (log == null) return;
        // The progress line would otherwise run into the message.
        if (progress != null) progress.erase();
        log.accept(Terminal.printable(message));
    }

    private static void requireRecursive(boolean isFolder, boolean recursive, Object path) {
        if (isFolder && !recursive) {
            throw new CliException("is a folder (use -r to copy it with its contents): " + path);
        }
    }

    /**
     * The local file name for a Drive entry. Drive names may contain path separators,
     * which would otherwise let the download land outside the destination directory.
     */
    private static String localName(File entry, Crypto crypto) {
        String name = entry.getName().replace('/', '_').replace('\\', '_');
        if (isEncrypted(entry, crypto)) name = name.substring(0, name.length() - Crypto.SUFFIX.length());
        // What is left must be one plain name to the local file system as well. On Windows, for
        // example, "D:x" addresses another drive and "x:y" a hidden stream of the file x.
        boolean plain;
        try {
            Path path = Path.of(name);
            plain = path.getRoot() == null && path.getNameCount() == 1 && !name.equals(".") && !name.equals("..");
        } catch (InvalidPathException e) {
            plain = false;
        }
        if (!plain) throw new CliException("cannot be used as a file name on this system; rename it on Drive: " + entry.getName());
        return name;
    }

    /** Whether a download decrypts this entry: only when asked to, and only files marked as encrypted. */
    private static boolean isEncrypted(File entry, Crypto crypto) {
        String name = entry.getName();
        return crypto != null && !isFolder(entry) && name.endsWith(Crypto.SUFFIX) && name.length() > Crypto.SUFFIX.length();
    }

    // ---- Path resolution ----

    /** Returns the existing entry a path points to, or fails if there is none. */
    private File resolve(String path) throws IOException {
        return walk(segments(path));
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
                return new Target(folder.getId(), segments.getLast(), display(path));
            }
            folder = existing.get();
        }
        // Reaching this point means the path itself already exists.
        if (fallbackName == null || !isFolder(folder)) throw new CliException("already exists: " + path);
        if (find(folder.getId(), fallbackName).isPresent()) {
            throw new CliException("already exists: " + fallbackName + " in " + path);
        }
        return new Target(folder.getId(), fallbackName, display(path + "/" + fallbackName));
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

    /** The path in its plain form, as shown in messages: {@code drive:Documents//a.txt} is {@code /Documents/a.txt}. */
    private static String display(String path) {
        return "/" + String.join("/", segments(path));
    }

    /** Search queries delimit string literals with ', so \ and ' inside a value must be escaped. */
    private static String quote(String value) {
        return value.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static CliException notFound(List<String> segments) {
        return new CliException("no such file or folder: /" + String.join("/", segments));
    }
}

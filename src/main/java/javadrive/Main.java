package javadrive;

import com.google.api.client.auth.oauth2.TokenResponseException;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.model.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.List;
import picocli.AutoComplete;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ScopeType;
import picocli.CommandLine.Spec;

/**
 * Entry point of the {@code javadrive} command, with one method per subcommand.
 *
 * <p>Like Linux commands, the subcommands that operate on Drive print nothing on success.
 */
@Command(
        name = "javadrive",
        version = "javadrive 1.0.0",
        mixinStandardHelpOptions = true,
        // Let the subcommands inherit the settings above, so that --help works on them too.
        scope = ScopeType.INHERIT,
        synopsisSubcommandLabel = "COMMAND",
        description = "Manage your personal Google Drive.",
        footer = {
            "",
            "Paths are absolute, with My Drive as /. Existing files are never overwritten.",
            "For cp, prefix paths on Drive with drive: to tell them from local paths:",
            "  javadrive cp report.pdf drive:/Documents/     upload",
            "  javadrive cp drive:/Documents/report.pdf .    download",
            "  javadrive cp drive:/a.txt drive:/backup/      copy within Drive",
            "With cp -e the passphrase is read from $" + Crypto.PASSPHRASE_VARIABLE + ", or asked for on the terminal."
        })
public final class Main {
    private final HttpTransport transport = new NetHttpTransport();

    /** The command line as picocli sees it, to generate the completion script from. */
    @Spec
    private CommandSpec spec;

    private Main() {}

    public static void main(String[] args) {
        System.exit(new CommandLine(new Main())
                .setExecutionExceptionHandler((e, commandLine, parseResult) -> {
                    commandLine.getErr().println("javadrive: " + describe(e));
                    return 1;
                })
                .execute(args));
    }

    @Command(description = "Create a template ~/.javadrive/config.")
    void init() throws IOException {
        boolean created = Config.init();
        System.out.println(created
                ? "Created " + Config.FILE + ". Fill in client_id and client_secret, then run `javadrive auth`."
                : Config.FILE + " already exists.");
    }

    @Command(description = "Print a login URL and authenticate with your Google account.")
    void auth() throws IOException {
        Auth.login(Config.load(), transport);
        System.out.println("Authentication succeeded.");
    }

    @Command(name = "generate-completion", description = "Print a tab completion script for zsh and bash.")
    void generateCompletion() throws IOException {
        // picocli knows the commands and options; our own part adds the paths on Drive.
        System.out.print(AutoComplete.bash("javadrive", spec.commandLine()));
        try (InputStream drivePaths = Main.class.getResourceAsStream("completion.sh")) {
            drivePaths.transferTo(System.out);
        }
    }

    @Command(description = "List a folder.")
    void ls(
            @Option(names = {"-l", "--long"}, description = "Also show size and modification time (UTC).") boolean longFormat,
            @Parameters(paramLabel = "PATH", arity = "0..1", defaultValue = "/") String path)
            throws IOException {
        for (File file : drive().list(path)) {
            String name = file.getName() + (DriveClient.isFolder(file) ? "/" : "");
            if (longFormat) {
                System.out.printf("%12s  %s  %s%n",
                        file.getSize() == null ? "-" : file.getSize(), // folders and Google Docs have no size
                        file.getModifiedTime().toStringRfc3339().substring(0, 16).replace('T', ' '),
                        name);
            } else {
                System.out.println(name);
            }
        }
    }

    @Command(description = "Create folders.")
    void mkdir(@Parameters(paramLabel = "PATH", arity = "1..*") List<String> paths) throws IOException {
        DriveClient drive = drive();
        for (String path : paths) drive.mkdir(path);
    }

    @Command(description = "Move or rename.")
    void mv(@Parameters(paramLabel = "SOURCE") String src, @Parameters(paramLabel = "DEST") String dst)
            throws IOException {
        drive().move(src, dst);
    }

    @Command(description = "Move to the trash, or delete permanently with -f.")
    void rm(
            @Option(names = {"-r", "--recursive"}, description = "Also remove folders, with their contents.") boolean recursive,
            @Option(names = {"-f", "--force"}, description = "Delete permanently instead of moving to the trash.") boolean force,
            @Parameters(paramLabel = "PATH", arity = "1..*") List<String> paths)
            throws IOException {
        DriveClient drive = drive();
        for (String path : paths) drive.remove(path, recursive, force);
    }

    @Command(description = "Copy: upload, download, or within Drive.")
    void cp(
            @Option(names = {"-r", "--recursive"}, description = "Also copy folders, with their contents.") boolean recursive,
            @Option(
                            names = {"-e", "--encrypt"},
                            description = "Encrypt uploads with a passphrase (adds .enc to file names); decrypt .enc files on download.")
                    boolean encrypt,
            @Parameters(paramLabel = "SOURCE") String src,
            @Parameters(paramLabel = "DEST") String dst)
            throws IOException {
        boolean fromDrive = src.startsWith(DriveClient.PREFIX);
        boolean toDrive = dst.startsWith(DriveClient.PREFIX);
        if (!fromDrive && !toDrive) {
            throw new CliException("at least one of SOURCE and DEST must be a path on Drive, starting with drive:");
        }
        if (fromDrive && toDrive) {
            if (encrypt) throw new CliException("-e only applies to uploads and downloads; a copy within Drive stays as it is");
            drive().copy(src, dst, recursive);
            return;
        }
        // Ask for the passphrase twice when encrypting: a typo would make the upload unreadable.
        Crypto crypto = encrypt ? Crypto.fromUser(toDrive) : null;
        if (toDrive) drive().upload(Path.of(src), dst, recursive, crypto);
        else drive().download(src, Path.of(dst), recursive, crypto);
    }

    /** Builds an authenticated Drive client from the config and the stored token. */
    private DriveClient drive() throws IOException {
        Drive service = new Drive.Builder(transport, Auth.JSON, Auth.credential(Config.load(), transport))
                .setApplicationName("javadrive")
                .build();
        return new DriveClient(service);
    }

    /** Turns an exception into one line that tells the user what to do next. */
    private static String describe(Exception e) {
        return switch (e) {
            case CliException cli -> cli.getMessage();
            case GoogleJsonResponseException api when api.getDetails() != null ->
                    "Drive API error (HTTP %d): %s".formatted(api.getStatusCode(), api.getDetails().getMessage());
            case TokenResponseException token ->
                    "could not obtain a token; run `javadrive auth` again: " + token.getMessage();
            case FileAlreadyExistsException exists -> "already exists: " + exists.getFile();
            // For unexpected failures, include the exception type so the cause can be identified.
            default -> e.toString();
        };
    }
}

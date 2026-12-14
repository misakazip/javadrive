package javadrive;

import com.google.api.client.auth.oauth2.TokenResponseException;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.FileAlreadyExistsException;

/** An error meant for the user: its message says what went wrong, and is all that is normally printed. */
final class CliException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    CliException(String message) {
        super(message);
    }

    /**
     * Prints any failure of a command as one line.
     *
     * @param verbose also print the stack trace, which helps to find the cause
     */
    static void print(Exception e, PrintWriter err, boolean verbose) {
        err.println(Terminal.printable("javadrive: " + describe(e)));
        if (verbose) {
            StringWriter trace = new StringWriter();
            e.printStackTrace(new PrintWriter(trace));
            // Messages inside the trace can contain names from Drive as well.
            trace.toString().lines().forEach(line -> err.println(Terminal.printable(line.replace("\t", "    "))));
        }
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

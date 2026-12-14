package javadrive;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Shows how far the transfers of one command have come, counted over all of its files.
 *
 * <p>The progress is a single line on the terminal that is updated in place and erased by
 * {@link #close()}, so that a finished command still leaves no output behind.
 */
final class Progress implements AutoCloseable {
    /** Transfers that finish within this time show nothing at all. */
    private static final long INTERVAL_NANOS = 200_000_000;

    private final int files;
    private final long total;
    private int file;
    private long done;
    private long lastShown = System.nanoTime();
    private int shownLength;

    /** @param files how many files will be transferred, and {@code total} how many bytes they have together */
    Progress(int files, long total) {
        this.files = files;
        this.total = total;
    }

    /** Wraps the content of the next file, so that reading it advances the progress. */
    InputStream wrap(InputStream content, String name) {
        // Without a terminal there is nowhere to update a line in place.
        if (System.console() == null) return content;
        file++;
        show(name);
        return new FilterInputStream(content) {
            private long marked;

            @Override
            public int read() throws IOException {
                int value = in.read();
                if (value >= 0) advance(1);
                return value;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int count = in.read(buffer, offset, length);
                if (count > 0) advance(count);
                return count;
            }

            // An upload that is retried goes back to an earlier position; the count has to follow.
            @Override
            public void mark(int readLimit) {
                in.mark(readLimit);
                marked = done;
            }

            @Override
            public void reset() throws IOException {
                in.reset();
                done = marked;
            }

            private void advance(long count) {
                done += count;
                show(name);
            }
        };
    }

    @Override
    public void close() {
        erase();
    }

    /** Erases the line, to make room for other output; the next update draws it again. */
    void erase() {
        if (shownLength > 0) System.err.print("\r" + " ".repeat(shownLength) + "\r");
        shownLength = 0;
    }

    private void show(String name) {
        long now = System.nanoTime();
        if (now - lastShown < INTERVAL_NANOS) return;
        lastShown = now;
        String line = line(file, files, Terminal.printable(name), done, total);
        // Pad with spaces to erase what is left of a longer previous line.
        System.err.print("\r" + line + " ".repeat(Math.max(0, shownLength - line.length())));
        shownLength = Math.max(shownLength, line.length());
    }

    /** The sizes and the percentage cover all files; the name is that of the file in transfer. */
    static String line(int file, int files, String name, long done, long total) {
        String position = files > 1 ? "[%d/%d] ".formatted(file, files) : "";
        return "%s%s  %.1f / %.1f MB  %d%%".formatted(position, name, done / 1e6, total / 1e6, total == 0 ? 100 : done * 100 / total);
    }
}

package javadrive;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Shows how far a transfer has come while its content is read through this stream.
 *
 * <p>The progress is a single line on the terminal that is updated in place and erased when the
 * transfer ends, so that a finished command still leaves no output behind.
 */
final class Progress extends FilterInputStream {
    /** Short transfers finish within this time and show nothing at all. */
    private static final long INTERVAL_NANOS = 200_000_000;

    private final String name;
    private final long total;
    private long done;
    private long marked;
    private long lastShown = System.nanoTime();
    private int shownLength;

    private Progress(InputStream in, String name, long total) {
        super(in);
        this.name = name;
        this.total = total;
    }

    /** Wraps a stream so that reading it shows progress. Without a terminal, the stream is returned as is. */
    static InputStream of(InputStream in, String name, long total) {
        return System.console() == null ? in : new Progress(in, name, total);
    }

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

    @Override
    public void close() throws IOException {
        if (shownLength > 0) System.err.print("\r" + " ".repeat(shownLength) + "\r");
        shownLength = 0;
        super.close();
    }

    private void advance(long count) {
        done += count;
        long now = System.nanoTime();
        if (now - lastShown < INTERVAL_NANOS) return;
        lastShown = now;
        String line = line(name, done, total);
        // Pad with spaces to erase what is left of a longer previous line.
        System.err.print("\r" + line + " ".repeat(Math.max(0, shownLength - line.length())));
        shownLength = Math.max(shownLength, line.length());
    }

    static String line(String name, long done, long total) {
        return "%s  %.1f / %.1f MB  %d%%".formatted(name, done / 1e6, total / 1e6, total == 0 ? 100 : done * 100 / total);
    }
}

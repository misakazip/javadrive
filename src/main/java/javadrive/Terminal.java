package javadrive;

/** Output that is safe to show on a terminal. */
final class Terminal {
    private Terminal() {}

    /**
     * Replaces control characters by {@code ?}.
     *
     * <p>Names on Drive are chosen by whoever created the entry, possibly someone else. Printed as
     * they are, escape sequences in them could erase or rewrite what the terminal shows.
     */
    static String printable(String text) {
        StringBuilder result = new StringBuilder(text);
        for (int i = 0; i < result.length(); i++) {
            if (Character.isISOControl(result.charAt(i))) result.setCharAt(i, '?');
        }
        return result.toString();
    }
}

package javadrive;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ProgressTest {
    @Test
    void lineShowsSizesAndPercentage() {
        assertEquals("a.bin  2.5 / 10.0 MB  25%", Progress.line(1, 1, "a.bin", 2_500_000, 10_000_000));
        assertEquals("[2/3] a.bin  2.5 / 10.0 MB  25%", Progress.line(2, 3, "a.bin", 2_500_000, 10_000_000), "several files");
        assertEquals("empty  0.0 / 0.0 MB  100%", Progress.line(1, 1, "empty", 0, 0));
    }
}

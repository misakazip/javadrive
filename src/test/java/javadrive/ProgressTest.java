package javadrive;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ProgressTest {
    @Test
    void lineShowsSizesAndPercentage() {
        assertEquals("a.bin  2.5 / 10.0 MB  25%", Progress.line("a.bin", 2_500_000, 10_000_000));
        assertEquals("empty  0.0 / 0.0 MB  100%", Progress.line("empty", 0, 0));
    }
}

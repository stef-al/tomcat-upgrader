package io.github.tomcatupgrader.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SinceTest {

    private static TomcatVersion v(String s) {
        return TomcatVersion.parse(s);
    }

    @Test
    void perLineVersionsAndLaterLines() {
        Since s = Since.of("9.0.106", "10.1.42", "11.0.8");
        assertFalse(s.in(v("9.0.105")));
        assertTrue(s.in(v("9.0.106")));
        assertTrue(s.in(v("10.1.42")));
        assertFalse(s.in(v("10.1.41")));
        assertTrue(s.crossed(v("9.0.85"), v("9.0.124")));
        assertFalse(s.crossed(v("9.0.110"), v("9.0.124")));
        assertTrue(s.crossed(v("9.0.85"), v("11.0.29")));
        assertEquals("11.0.8", s.versionFor(v("11.0.29")));
    }

    @Test
    void neverLinesAndInheritanceFromOlderLines() {
        Since s = Since.of("9.0.74", "10.0:never", "10.1.8");
        assertFalse(s.in(v("10.0.27")));
        assertTrue(s.in(v("10.1.8")));
        Since newLine = Since.of("10.0.0-M1");
        assertTrue(newLine.in(v("11.0.0")), "a later line inherits a change made in an older line");
        assertFalse(newLine.in(v("9.0.124")));
    }
}

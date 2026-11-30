package io.github.tomcatupgrader.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class Diff3Test {

    private static List<String> l(String... s) {
        return Arrays.asList(s);
    }

    @Test
    void mergesIndependentChanges() {
        Diff3.Result r = Diff3.merge(l("a", "b", "c", "d"), l("a", "B", "c", "d"), l("a", "b", "c", "D"), "//");
        assertEquals(0, r.conflicts);
        assertEquals(l("a", "B", "c", "D"), r.lines);
    }

    @Test
    void conflictKeepsMineAndShowsTheNewDefaultAsComment() {
        Diff3.Result r = Diff3.merge(l("a", "b", "c"), l("a", "mine", "c"), l("a", "theirs", "c"), "//");
        assertEquals(1, r.conflicts);
        assertTrue(r.lines.contains("mine"));
        assertTrue(r.lines.stream().anyMatch(x -> x.startsWith("//") && x.contains("theirs")), r.lines.toString());
    }
}

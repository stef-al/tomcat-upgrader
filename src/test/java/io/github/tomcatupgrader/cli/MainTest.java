package io.github.tomcatupgrader.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.tomcatupgrader.core.Options;
import org.junit.jupiter.api.Test;

class MainTest {

    @Test
    void parsesOptionValuesCaseInsensitively() {
        Options o = Main.parse(new String[] {"upgrade", "--apps", "Legacy", "--profile=ee", "--layout", "DEBIAN",
                "--target", "patch"});
        assertEquals("migrate", o.command);
        assertEquals(Options.AppsMode.LEGACY, o.appsMode);
        assertEquals("EE", o.profile);
        assertEquals("debian", o.layout);
        assertEquals("patch", o.targetVersion);
    }

    @Test
    void rejectsUnknownValuesWithTheAllowedOnes() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Main.parse(new String[] {"migrate", "--profile", "servlet"}));
        assertTrue(e.getMessage().contains("tomcat, ee"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Main.parse(new String[] {"migrate", "--apps", "move"}));
        assertThrows(IllegalArgumentException.class, () -> Main.parse(new String[] {"migrate", "--bogus"}));
    }

    @Test
    void reportsAMissingValueAsUsageError() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Main.parse(new String[] {"migrate", "--source"}));
        assertTrue(e.getMessage().contains("--source"), e.getMessage());
        assertEquals(64, Main.run(new String[] {"migrate", "--output"}));
    }
}

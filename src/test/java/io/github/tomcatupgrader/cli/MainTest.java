package io.github.tomcatupgrader.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.Arrays;

import io.github.tomcatupgrader.apps.AppConverter;
import io.github.tomcatupgrader.core.Options;
import io.github.tomcatupgrader.util.Log;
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
        // JEE8 converts jakarta back to javax, so it is not offered
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Main.parse(new String[] {"migrate", "--profile", "jee8"}));
        assertTrue(e.getMessage().contains("tomcat, ee"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Main.parse(new String[] {"migrate", "--apps", "move"}));
        assertThrows(IllegalArgumentException.class, () -> Main.parse(new String[] {"migrate", "--bogus"}));
    }

    @Test
    void offersTheServletProfileWhenTheMigrationToolHasIt() {
        assumeTrue(Arrays.asList(AppConverter.profiles()).contains("servlet"), "migration tool without SERVLET");
        assertEquals("SERVLET", Main.parse(new String[] {"migrate", "--profile", "servlet"}).profile);
    }

    @Test
    void reportsAMissingValueAsUsageError() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Main.parse(new String[] {"migrate", "--source"}));
        assertTrue(e.getMessage().contains("--source"), e.getMessage());
        PrintStream err = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true));
        Log.redirect(System.out, System.err);
        try {
            assertEquals(64, Main.run(new String[] {"migrate", "--output"}));
        } finally {
            System.setErr(err);
            Log.redirect(System.out, err);
        }
        assertTrue(captured.toString().contains("--output needs a value"), captured.toString());
    }
}

package io.github.tomcatupgrader.apps;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LibMigratorTest {

    @Test
    void stableApiIsTheTopLevelCatalinaPackageAndJuliLogging() {
        assertTrue(LibMigrator.isStableApi("org.apache.catalina.LifecycleListener"));
        assertTrue(LibMigrator.isStableApi("org.apache.juli.logging.Log"));
        assertFalse(LibMigrator.isStableApi("org.apache.catalina.core.StandardContext"));
        assertFalse(LibMigrator.isStableApi("org.apache.tomcat.util.buf.MessageBytes"));
    }
}

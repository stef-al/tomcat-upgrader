package io.github.tomcatupgrader.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TomcatVersionTest {

    @Test
    void parsesReleasesMilestonesAndServerNumbers() {
        assertEquals("9.0.124", TomcatVersion.parse("9.0.124").toString());
        assertEquals("11.0", TomcatVersion.parse("11.0.0-M5").line());
        assertTrue(TomcatVersion.parse("11.0.0-M5").isMilestone());
        assertTrue(TomcatVersion.parse("9.0.0.M1").isMilestone());
        assertEquals(118, TomcatVersion.parse("9.0.118.0").patch());
        assertEquals(124, TomcatVersion.parse("v9.0.124").patch());
        assertThrows(IllegalArgumentException.class, () -> TomcatVersion.parse("nine"));
    }

    @Test
    void ordersMilestonesBeforeFinalReleases() {
        assertTrue(TomcatVersion.parse("10.1.0-M17").compareTo(TomcatVersion.parse("10.1.0")) < 0);
        assertTrue(TomcatVersion.parse("9.0.99").compareTo(TomcatVersion.parse("9.0.100")) < 0);
        assertTrue(TomcatVersion.parse("10.1.62").compareTo(TomcatVersion.parse("11.0.0-M1")) < 0);
    }

    @Test
    void knowsNamespaceAndJavaRequirements() {
        assertFalse(TomcatVersion.parse("9.0.124").isJakarta());
        assertTrue(TomcatVersion.parse("10.1.62").isJakarta());
        assertEquals(8, TomcatVersion.parse("9.0.1").minimumJava());
        assertEquals(11, TomcatVersion.parse("10.1.62").minimumJava());
        assertEquals(17, TomcatVersion.parse("11.0.29").minimumJava());
    }
}

package io.github.tomcatupgrader.container;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import io.github.tomcatupgrader.core.TomcatVersion;

class DockerTagsTest {

    @Test
    void majorUpgradeRaisesTooOldJava() {
        DockerTags.Mapping m = DockerTags.map("tomcat:9.0.85-jdk11-temurin-jammy", TomcatVersion.parse("11.0.29"), 0);
        assertEquals("tomcat:11.0.29-jdk21-temurin-jammy", m.newImage);
    }

    @Test
    void minorUpgradeKeepsJavaAndVariant() {
        DockerTags.Mapping m = DockerTags.map("tomcat:9.0.85-jdk11-temurin-jammy", TomcatVersion.parse("9.0.124"), 0);
        assertEquals("tomcat:9.0.124-jdk11-temurin-jammy", m.newImage);
        assertEquals(8, DockerTags.javaOf("docker.io/library/tomcat:9.0-jre8"));
        assertEquals(0, DockerTags.javaOf("tomcat:9.0"));
    }

    @Test
    void lineTagsStayLineTagsAndForeignImagesAreIgnored() {
        assertEquals("tomcat:11.0-jre21", DockerTags.map("tomcat:9.0-jre8", TomcatVersion.parse("11.0.29"), 21).newImage);
        assertNull(DockerTags.map("eclipse-temurin:17", TomcatVersion.parse("11.0.29"), 0));
        assertTrue(DockerTags.isOfficialTomcat("registry.example.com/library/tomcat:9.0"));
    }
}

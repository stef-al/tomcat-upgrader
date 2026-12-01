package io.github.tomcatupgrader.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;

import io.github.tomcatupgrader.core.TomcatVersion;
import org.junit.jupiter.api.Test;

class OpenRewriteTest {

    @Test
    void releaseVersionsFromMetadataInVersionOrder() {
        String meta = "<metadata><versioning><latest>7.41.0</latest><versions><version>7.9.0</version>"
                + "<version>7.10.0</version><version>7.41.0-rc.1</version><version>7.39.0</version>"
                + "<version>7.40.0</version></versions></versioning></metadata>";
        assertEquals(List.of("7.9.0", "7.10.0", "7.39.0", "7.40.0"), OpenRewrite.versionsIn(meta));
        assertTrue(OpenRewrite.compareVersions("6.46.1", "6.9.9") > 0);
    }

    @Test
    void pomWithoutBomImportIsUsable() throws IOException {
        assertTrue(OpenRewrite.bomPublished("<project><artifactId>x</artifactId></project>"));
    }

    @Test
    void gradleInitScriptFindsThePluginsDependenciesOnMavenCentral() {
        String script = OpenRewrite.gradleInitScript(OpenRewrite.Versions.known(), TomcatVersion.parse("11.0.29"),
                false);
        assertTrue(script.contains("mavenCentral()\n    }\n    dependencies {\n        classpath(\"org.openrewrite:plugin:"
                + OpenRewrite.GRADLE_PLUGIN_VERSION + "\")"), script);
        assertTrue(script.contains("activeRecipe(\"org.openrewrite.java.migrate.jakarta.JakartaEE11\")"), script);
    }
}

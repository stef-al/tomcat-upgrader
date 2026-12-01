package io.github.tomcatupgrader.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.tomcatupgrader.TestSupport;
import io.github.tomcatupgrader.core.MigrationContext;
import org.junit.jupiter.api.Test;

class BuildFileMigratorTest {

    private static MigrationContext ctx() {
        return TestSupport.ctx("9.0.85", "11.0.29");
    }

    @Test
    void gradleMapNotationGetsTheWebSocketClientApi() {
        String in = "dependencies {\n"
                + "    providedCompile group: 'javax.websocket', name: 'javax.websocket-api', version: '1.1'\n"
                + "    implementation 'x:y:1'\n}\n";
        String out = new GradleMigrator(ctx()).migrate(in, "build.gradle");
        assertTrue(out.contains("    providedCompile group: 'jakarta.websocket', name: 'jakarta.websocket-api', "
                + "version: '2.2.0'\n    providedCompile 'jakarta.websocket:jakarta.websocket-client-api:2.2.0'\n"
                + "    implementation 'x:y:1'\n"), out);
    }

    @Test
    void gradleStringNotationGetsTheWebSocketClientApi() {
        String in = "dependencies {\r\n    compileOnly(\"javax.websocket:javax.websocket-api:1.1\")\r\n}\r\n";
        String out = new GradleMigrator(ctx()).migrate(in, "build.gradle.kts");
        assertTrue(out.contains("    compileOnly(\"jakarta.websocket:jakarta.websocket-api:2.2.0\")\r\n"
                + "    compileOnly(\"jakarta.websocket:jakarta.websocket-client-api:2.2.0\")\r\n"), out);
    }

    @Test
    void companionsAreAddedOnlyOnce() {
        String in = "dependencies {\n    compileOnly 'jakarta.websocket:jakarta.websocket-api:2.2.0'\n}\n";
        String once = new GradleMigrator(ctx()).addCompanions(in, "build.gradle");
        assertTrue(once.contains("compileOnly 'jakarta.websocket:jakarta.websocket-client-api:2.2.0'"), once);
        assertEquals(once, new GradleMigrator(ctx()).addCompanions(once, "build.gradle"));
        String pom = "<project><dependencies><dependency><groupId>jakarta.websocket</groupId>"
                + "<artifactId>jakarta.websocket-api</artifactId><version>2.2.0</version><scope>provided</scope>"
                + "</dependency></dependencies></project>";
        String p1 = new PomMigrator(ctx()).addCompanions(pom, "pom.xml");
        assertTrue(p1.contains("jakarta.websocket-client-api"), p1);
        assertEquals(p1, new PomMigrator(ctx()).addCompanions(p1, "pom.xml"));
    }

    @Test
    void pomGetsTheWebSocketClientApiInTheSameScope() {
        String in = "<project>\n  <modelVersion>4.0.0</modelVersion>\n  <dependencies>\n    <dependency>\n"
                + "      <groupId>javax.websocket</groupId>\n      <artifactId>javax.websocket-api</artifactId>\n"
                + "      <version>1.1</version>\n      <scope>provided</scope>\n    </dependency>\n  </dependencies>\n"
                + "</project>\n";
        String out = new PomMigrator(ctx()).migrate(in, "pom.xml").replaceAll("\\s+", " ");
        assertTrue(out.contains("<groupId>jakarta.websocket</groupId> <artifactId>jakarta.websocket-api</artifactId> "
                + "<version>2.2.0</version> <scope>provided</scope> </dependency> <dependency> "
                + "<groupId>jakarta.websocket</groupId> <artifactId>jakarta.websocket-client-api</artifactId> "
                + "<version>2.2.0</version> <scope>provided</scope> </dependency>"), out);
    }
}

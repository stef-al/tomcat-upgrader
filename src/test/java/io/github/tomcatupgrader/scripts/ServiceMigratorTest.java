package io.github.tomcatupgrader.scripts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.tomcatupgrader.TestSupport;
import io.github.tomcatupgrader.core.MigrationContext;

class ServiceMigratorTest {

    private static String multiSz(String... values) {
        byte[] b = (String.join("\0", values) + "\0\0").getBytes(StandardCharsets.UTF_16LE);
        StringBuilder sb = new StringBuilder("hex(7):");
        for (int i = 0; i < b.length; i++) {
            sb.append(i > 0 ? "," : "").append(String.format("%02x", b[i] & 0xff));
        }
        return sb.toString();
    }

    @Test
    void readsProcrunRegistryExport() {
        String reg = "Windows Registry Editor Version 5.00\r\n\r\n"
                + "[HKEY_LOCAL_MACHINE\\SOFTWARE\\Apache Software Foundation\\Procrun 2.0\\Tomcat9\\Parameters\\Java]\r\n"
                + "\"Options\"=" + multiSz("-Dcatalina.home=C:\\tc", "-XX:MaxPermSize=256m") + "\r\n"
                + "\"JvmMs\"=dword:00000100\r\n\"JvmMx\"=dword:00000400\r\n";
        ServiceMigrator.ProcrunService s = ServiceMigrator.parseRegExport(reg);
        assertEquals("Tomcat9", s.name);
        assertEquals(256, s.jvmMs.intValue());
        assertEquals(1024, s.jvmMx.intValue());
        assertTrue(s.options.contains("-XX:MaxPermSize=256m"), s.options.toString());
    }

    @Test
    void systemdUnitDropsSecurityAndUpdatesJava() {
        MigrationContext ctx = TestSupport.ctx("10.1.20", "11.0.29");
        ctx.options.javaHome = java.nio.file.Paths.get("/opt/jdk21");
        String unit = "[Unit]\nDescription=Apache Tomcat 10.1\n[Service]\nEnvironment=JAVA_HOME=/opt/jdk11\n"
                + "Environment=\"CATALINA_OPTS=-XX:+UseBiasedLocking -Xmx1g\"\n"
                + "ExecStart=/opt/tomcat/bin/startup.sh -security\n";
        String out = new ServiceMigrator(ctx, Map.of("/opt/tomcat", "/opt/tomcat11")).migrateSystemdUnit(unit, "unit");
        assertFalse(out.contains("-security"), out);
        assertTrue(out.contains("JAVA_HOME=/opt/jdk21"), out);
        assertTrue(out.contains("CATALINA_OPTS=-Xmx1g"), out);
        assertTrue(out.contains("ExecStart=/opt/tomcat11/bin/startup.sh"), out);
        assertTrue(out.contains("Description=Apache Tomcat 11.0"), out);
    }
}

package io.github.tomcatupgrader.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomcatupgrader.TestSupport;
import io.github.tomcatupgrader.core.MigrationContext;

class JvmOptionMigratorTest {

    private static String migrate(MigrationContext ctx, int java, String opts) {
        List<String> out = new JvmOptionMigrator(ctx, java).migrate(JvmOptionMigrator.tokenize(opts), "test", 1);
        return String.join(" ", out);
    }

    @Test
    void java21DropsCmsAndPermGenAndConvertsGcLogging() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "11.0.29");
        String out = migrate(ctx, 21, "-Xmx1g -XX:MaxPermSize=256m -XX:+UseConcMarkSweepGC -verbose:gc "
                + "-XX:+PrintGCDetails -XX:+PrintGCDateStamps -Xloggc:/var/log/gc.log -XX:+UseGCLogFileRotation "
                + "-XX:NumberOfGCLogFiles=5 -XX:GCLogFileSize=10M");
        assertEquals("-Xmx1g -Xlog:gc*:file=/var/log/gc.log:time,uptime,level,tags:filecount=5,filesize=10M", out);
    }

    @Test
    void java8KeepsLegacyGcFlags() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "9.0.124");
        String out = migrate(ctx, 8, "-XX:+UseConcMarkSweepGC -XX:+PrintGCDetails -Xloggc:gc.log");
        assertEquals("-XX:+UseConcMarkSweepGC -XX:+PrintGCDetails -Xloggc:gc.log", out);
    }

    @Test
    void replacementsAndRemovedFlags() {
        MigrationContext ctx = TestSupport.ctx("10.1.20", "11.0.29");
        String out = migrate(ctx, 21, "-XX:+UseParallelOldGC -XX:+UseBiasedLocking --illegal-access=permit "
                + "-XX:MaxRAMFraction=2");
        assertTrue(out.contains("-XX:+UseParallelGC"), out);
        assertFalse(out.contains("BiasedLocking"), out);
        assertFalse(out.contains("illegal-access"), out);
        assertTrue(out.contains("-XX:MaxRAMPercentage=50"), out);
    }

    @Test
    void tomcatSystemPropertiesBecomeConfiguration() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "10.1.62");
        String out = migrate(ctx, 21, "-Dorg.apache.catalina.connector.CoyoteAdapter.ALLOW_BACKSLASH=true -Dfoo=bar");
        assertEquals("-Dfoo=bar", out);
        assertTrue(ctx.pendingAttributes.stream().anyMatch(p -> p.attribute.equals("allowBackslash")));
    }

    @Test
    void keepJvmOptionsLeavesFlagsAlone() {
        MigrationContext ctx = TestSupport.ctx("9.0.85", "9.0.124");
        ctx.keepJvmOptions = true;
        String opts = "-XX:+UseConcMarkSweepGC -XX:MaxPermSize=256m -Xloggc:gc.log";
        assertEquals(opts, migrate(ctx, 0, opts));
    }
}

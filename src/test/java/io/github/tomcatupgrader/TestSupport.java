package io.github.tomcatupgrader;

import java.util.stream.Collectors;

import io.github.tomcatupgrader.core.Finding;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.Options;
import io.github.tomcatupgrader.core.Report;
import io.github.tomcatupgrader.core.TomcatVersion;

/** Builds migration contexts for unit tests. */
public final class TestSupport {

    private TestSupport() {
    }

    public static MigrationContext ctx(String source, String target) {
        Options o = new Options();
        o.probeJvm = false;
        MigrationContext ctx = new MigrationContext(o, new Report("test"));
        ctx.sourceVersion = TomcatVersion.parse(source);
        ctx.targetVersion = TomcatVersion.parse(target);
        return ctx;
    }

    /** Rule ids of all findings, for assertions. */
    public static String rules(MigrationContext ctx) {
        return ctx.report.findings().stream().map(Finding::ruleId).collect(Collectors.joining(","));
    }

    public static boolean hasFinding(MigrationContext ctx, String ruleId, String messagePart) {
        return ctx.report.findings().stream().anyMatch(f -> f.ruleId().equals(ruleId)
                && (messagePart == null || f.message().contains(messagePart)));
    }
}

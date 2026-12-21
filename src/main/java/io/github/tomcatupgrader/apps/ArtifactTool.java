package io.github.tomcatupgrader.apps;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import io.github.tomcatupgrader.bytecode.ArchiveScanner;
import io.github.tomcatupgrader.bytecode.Namespaces;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.Report;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;
import io.github.tomcatupgrader.util.StagedFile;

/** The {@code scan} and {@code convert} commands for a single WAR, JAR or exploded application. */
public final class ArtifactTool {

    private final MigrationContext ctx;

    public ArtifactTool(MigrationContext ctx) {
        this.ctx = ctx;
    }

    public Report.AppSummary scan(Path artifact) throws IOException {
        Log.step("Scanning %s for Tomcat %s", artifact, ctx.targetVersion);
        ArchiveScanner.Result r = new ArchiveScanner(Namespaces.profile(ctx.options.profile)).scan(artifact);
        Report.AppSummary s = new Report.AppSummary();
        s.name = FileUtil.fileName(artifact);
        s.path = artifact.toString();
        s.kind = Files.isDirectory(artifact) ? "dir" : isJar(artifact) ? "jar" : "war";
        new AppAnalyzer(ctx).analyze(r, s.name, false, s);
        AppAnalyzer.Namespace ns = AppAnalyzer.namespace(r);
        s.action = ns == AppAnalyzer.Namespace.JAVAX || ns == AppAnalyzer.Namespace.MIXED
                ? (ctx.targetVersion.isJakarta() ? "needs javax -> jakarta conversion" : "ok for Tomcat 9")
                : "no namespace conversion needed";
        ctx.add(Rules.APP_SUMMARY.finding(Severity.INFO).file(s.name).message(r.classCount + " classes, "
                + r.jars.size() + " jars, " + r.jspCount + " JSPs; namespace " + ns.name().toLowerCase()
                + (r.maxJava > 0 ? "; compiled for Java " + r.maxJava : "")).build());
        ctx.report.addApp(s);
        return s;
    }

    /** The scan command: the analysis, with the descriptor edits {@code convert} would make. */
    public void scanAndPlan(Path in) throws IOException {
        scan(in);
        planDescriptors(new AppConverter(ctx), in, FileUtil.fileName(in));
    }

    private static boolean isJar(Path file) {
        return !Files.isDirectory(file) && FileUtil.fileName(file).toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    private int planDescriptors(AppConverter c, Path in, String label) throws IOException {
        return isJar(in) ? 0 : c.planDescriptors(in, label, ctx.toJakarta());
    }

    /** Converts {@code in} to {@code out}; in a dry run, reports what the conversion would do and writes nothing. */
    public void convert(Path in, Path out) throws IOException {
        try (StagedFile output = new StagedFile(out)) {
            stageConversion(in, output);
            output.publish();
        }
    }

    /** The CLI publishes a converted archive after writing its report. Exploded applications use their directory. */
    public void stageConversion(Path in, StagedFile output) throws IOException {
        Path out = output.output();
        boolean directory = Files.isDirectory(in);
        if (out != null) {
            FileUtil.requireSeparatePaths(in, out);
            if (directory) {
                FileUtil.requireDirectory(out, "Output");
                FileUtil.requireNoLinksInto(out, List.of(in));
            } else {
                output.check();
            }
        }
        Report.AppSummary s = scan(in);
        AppConverter c = new AppConverter(ctx);
        if (ctx.options.dryRun) {
            int descriptors = planDescriptors(c, in, FileUtil.fileName(out != null ? out : in));
            boolean converts = false;
            if (ctx.toJakarta()) {
                try {
                    // the migration tool's own verdict: it also converts text files such as properties
                    converts = c.wouldConvert(in);
                } catch (IOException | java.io.UncheckedIOException e) {
                    Log.debug("Predicting the conversion of %s from the scan: %s", in, e.getMessage());
                    converts = "javax".equals(s.namespace) || "mixed".equals(s.namespace);
                }
            }
            s.action = (converts ? "would be converted to jakarta" : ctx.toJakarta()
                    ? "would be copied (nothing to convert)"
                    : "would be copied (no conversion for Tomcat " + ctx.targetVersion.line() + ")")
                    + (descriptors > 0 ? ", " + descriptors + " descriptor(s) migrated" : "");
            ctx.add(Rules.APP_CONVERTED.finding(Severity.INFO).file(s.name).fixed(true)
                    .message(s.action + (out != null ? " -> " + out : "")).build());
            return;
        }
        Path dest = directory ? out : output.stage();
        boolean changed = false;
        if (ctx.toJakarta()) {
            changed = c.convert(in, dest);
        } else if (directory) {
            FileUtil.copyTree(in, dest);
        } else {
            FileUtil.copyFile(in, dest);
        }
        int descriptors = 0;
        if (!isJar(in)) {
            descriptors = c.migrateDescriptors(dest, FileUtil.fileName(out));
        }
        s.output = out.toString();
        s.action = (changed ? "converted to jakarta" : ctx.toJakarta() ? "copied (nothing to convert)"
                : "copied (no conversion for Tomcat " + ctx.targetVersion.line() + ")")
                + (descriptors > 0 ? ", " + descriptors + " descriptor(s) migrated" : "");
        ctx.add(Rules.APP_CONVERTED.finding(Severity.INFO).file(s.name).fixed(true).message(s.action + " -> " + out)
                .build());
    }
}

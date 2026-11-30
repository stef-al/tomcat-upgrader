package io.github.tomcatupgrader.config;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.jvm.SystemProperties;
import io.github.tomcatupgrader.props.PropertiesFile;
import io.github.tomcatupgrader.rules.Rules;

/**
 * Three-way merge of {@code .properties} files: the user's changes relative to the stock file of the old version are
 * re-applied to the stock file of the new version. List-valued keys (class loader paths, JAR scan lists, handlers)
 * are merged item by item.
 */
public final class PropertiesMerger {

    private static final Set<String> LIST_KEYS = Set.of("common.loader", "server.loader", "shared.loader",
            "package.access", "package.definition", "tomcat.util.scan.StandardJarScanFilter.jarsToSkip",
            "tomcat.util.scan.StandardJarScanFilter.jarsToScan", "handlers", ".handlers");

    private final MigrationContext ctx;

    public PropertiesMerger(MigrationContext ctx) {
        this.ctx = ctx;
    }

    private static boolean isList(String key) {
        return LIST_KEYS.contains(key) || key.endsWith(".handlers");
    }

    /**
     * @param base   stock file of the source version (may be null when unknown)
     * @param mine   the user's file
     * @param theirs stock file of the target version
     */
    public String merge(String base, String mine, String theirs, String fileLabel) {
        PropertiesFile b = base == null ? null : PropertiesFile.parse(base);
        PropertiesFile m = PropertiesFile.parse(mine);
        PropertiesFile t = PropertiesFile.parse(theirs);
        PropertiesFile out = PropertiesFile.parse(theirs);
        if (b == null) {
            ctx.add(Rules.CONF_MERGE.finding(Severity.WARNING).file(fileLabel).message("Stock " + fileLabel
                    + " of the source version is unknown; every value that differs from the new default is treated as "
                    + "your customization").build());
            b = t;
        }
        Set<String> keys = new LinkedHashSet<>(b.keys());
        keys.addAll(m.keys());
        keys.addAll(t.keys());
        int carried = 0;
        List<String> conflicts = new ArrayList<>();
        List<String> added = new ArrayList<>();
        for (String k : keys) {
            String bv = b.get(k);
            String mv = m.get(k);
            String tv = t.get(k);
            if (Objects.equals(bv, mv)) {
                continue;
            }
            if (mv == null) {
                if (tv != null) {
                    out.commentOut(k, "removed in your previous configuration");
                    carried++;
                }
                continue;
            }
            if (Objects.equals(bv, tv) || Objects.equals(mv, tv)) {
                if (!Objects.equals(mv, tv)) {
                    if (tv == null && bv == null) {
                        added.add(k);
                    } else {
                        out.set(k, mv);
                    }
                    carried++;
                }
                continue;
            }
            if (isList(k) && bv != null && tv != null) {
                List<String> bi = PropertiesFile.listItems(bv);
                List<String> mi = PropertiesFile.listItems(mv);
                List<String> merged = new ArrayList<>(PropertiesFile.listItems(tv));
                for (String x : mi) {
                    if (!bi.contains(x) && !merged.contains(x)) {
                        merged.add(x);
                    }
                }
                for (String x : bi) {
                    if (!mi.contains(x)) {
                        merged.remove(x);
                    }
                }
                out.set(k, String.join(",", merged));
                carried++;
                continue;
            }
            out.set(k, mv);
            carried++;
            conflicts.add(k + " (new default: " + tv + ")");
        }
        // Properties the user added keep their place relative to each other, their comments and their formatting.
        List<String> order = m.keyOrder();
        added.sort((x, y) -> Integer.compare(order.indexOf(x), order.indexOf(y)));
        String previous = null;
        for (String k : added) {
            int pos = order.indexOf(k);
            boolean adjacent = previous != null && order.indexOf(previous) == pos - 1;
            out.appendFrom(m, k, !adjacent);
            previous = k;
        }
        if (carried > 0 || !conflicts.isEmpty()) {
            ctx.add(Rules.CONF_MERGE.finding(conflicts.isEmpty() ? Severity.INFO : Severity.WARNING).file(fileLabel)
                    .fixed(true).message("Carried " + carried + " customized propert" + (carried == 1 ? "y" : "ies")
                            + " onto the " + ctx.targetVersion + " stock " + fileLabel
                            + (conflicts.isEmpty() ? "" : "; your value replaced a changed default for: "
                                    + String.join(", ", conflicts)))
                    .build());
        }
        return out.render();
    }

    /** Version-specific clean-up of catalina.properties after merging. */
    public String postProcessCatalinaProperties(String text, String fileLabel) {
        PropertiesFile p = PropertiesFile.parse(text);
        for (String k : new ArrayList<>(p.keys())) {
            String v = p.get(k);
            if ((k.equals("package.access") || k.equals("package.definition"))
                    && ctx.inTarget(Rules.SECURITY_MANAGER.since())) {
                p.commentOut(k, "only used by the SecurityManager, which Tomcat " + ctx.targetVersion.line()
                        + " no longer supports");
                ctx.add(Rules.SECURITY_MANAGER.finding(Severity.INFO).file(fileLabel).fixed(true)
                        .message("Commented out " + k + " (SecurityManager support removed)").build());
                continue;
            }
            String renamed = SystemProperties.renamed(ctx, k);
            if (renamed != null) {
                p.remove(k);
                p.set(renamed, v);
                ctx.add(Rules.SYSPROP_REMOVED.finding(Severity.INFO).file(fileLabel).fixed(true)
                        .message("Renamed " + k + " to " + renamed).build());
                continue;
            }
            String rewritten = SystemProperties.rewriteValue(k, v);
            if (!Objects.equals(rewritten, v)) {
                p.set(k, rewritten);
                ctx.add(Rules.SYSPROP_ATTRIBUTE.finding(Severity.INFO).file(fileLabel).fixed(true)
                        .message("Updated " + k + " to the class name used by Tomcat " + ctx.targetVersion.line())
                        .build());
                continue;
            }
            if (SystemProperties.apply(ctx, k, v, fileLabel, 0)) {
                p.commentOut(k, "replaced during migration, see report");
            }
        }
        return p.render();
    }
}

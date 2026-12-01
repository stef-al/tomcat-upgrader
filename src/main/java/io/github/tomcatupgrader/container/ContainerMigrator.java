package io.github.tomcatupgrader.container;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.apps.AppConverter;
import io.github.tomcatupgrader.apps.ArtifactTool;
import io.github.tomcatupgrader.config.PropertiesMerger;
import io.github.tomcatupgrader.config.ServerXmlMigrator;
import io.github.tomcatupgrader.config.WebXmlMigrator;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.jvm.JvmOptionMigrator;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.scripts.EnvScriptMigrator;
import io.github.tomcatupgrader.stock.StockConfig;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;

/**
 * The {@code container} command: migrates Dockerfiles (base image, JVM options, configuration files and applications
 * copied into the image) and Kubernetes / Compose manifests (image tags, JVM option variables, configuration embedded
 * in ConfigMaps).
 */
public final class ContainerMigrator {

    private static final Pattern FROM = Pattern.compile("^(\\s*FROM\\s+(?:--platform=\\S+\\s+)?)(\\S+)(.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ARG = Pattern.compile("^\\s*ARG\\s+(\\w+)=(\\S+)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENV = Pattern.compile("^(\\s*ENV\\s+)(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern COPY = Pattern.compile("^\\s*(?:COPY|ADD)\\s+((?:--\\S+\\s+)*)(.+)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TOMCAT_HOME = Pattern.compile("^(?:/usr/local/tomcat|\\$\\{?CATALINA_HOME\\}?)/?(.*)$");
    private static final Pattern YAML_IMAGE = Pattern.compile("^(\\s*-?\\s*image:\\s*[\"']?)([^\\s\"']+)([\"']?.*)$");
    private static final Pattern YAML_ENV_NAME = Pattern.compile("^\\s*-\\s*name:\\s*[\"']?(\\w+)[\"']?\\s*$");
    private static final Pattern YAML_REPOSITORY = Pattern.compile("^\\s*repository:\\s*[\"']?([^\\s\"']+)[\"']?\\s*$");
    private static final Pattern YAML_TAG = Pattern.compile("^(\\s*tag:\\s*)([\"']?)([\\w.-]+)\\2(\\s*(?:#.*)?)$");
    private static final Pattern HELM_DEFAULT = Pattern.compile("default\\s+\"(\\d+(?:\\.\\d+)*(?:-[\\w.-]+)?)\"");
    private static final Pattern YAML_VALUE = Pattern.compile("^(\\s*value:\\s*)([\"']?)(.*?)(\\2)\\s*$");
    private static final Pattern YAML_KV_ENV = Pattern.compile("^(\\s*-?\\s*)(JAVA_OPTS|CATALINA_OPTS|JDK_JAVA_OPTIONS)"
            + "([:=]\\s*)([\"']?)(.*?)(\\4)\\s*$");
    private static final Pattern YAML_BLOCK_KEY = Pattern.compile("^(\\s*)([\\w.\\-]+\\.(?:xml|properties|sh))"
            + ":\\s*[|>][-+]?\\s*$");

    private final MigrationContext ctx;
    private final TomcatVersion latest9 = StockConfig.bundled().latest("9.0");

    public ContainerMigrator(MigrationContext ctx) {
        this.ctx = ctx;
    }

    // ------------------------------------------------------------------ Dockerfile

    /** Migrates a Dockerfile and the files of its build context into {@code out}. */
    public void dockerfile(Path dockerfile, Path context, Path out) throws IOException {
        Path ctxDir = context != null ? context : dockerfile.toAbsolutePath().getParent();
        if (!ctx.options.dryRun) {
            FileUtil.requireSeparatePaths(dockerfile, out);
            FileUtil.copyTree(ctxDir, out);
        }
        String rel = FileUtil.rel(ctxDir, dockerfile);
        FileUtil.Text t = FileUtil.readText(dockerfile);
        List<String> lines = logicalLines(t.content);
        Map<String, String> args = new LinkedHashMap<>();
        List<String> outLines = new ArrayList<>();
        TomcatVersion sourceVersion = null;
        boolean official = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            Matcher am = ARG.matcher(line);
            if (am.matches()) {
                args.put(am.group(1), am.group(2));
            }
            Matcher fm = FROM.matcher(line);
            if (fm.matches()) {
                String image = fm.group(2);
                String resolved = substitute(image, args);
                DockerTags.Mapping map = DockerTags.map(resolved, ctx.targetVersion, dockerJava());
                imageJava = map != null && map.newJava > 0 ? map.newJava : DockerTags.javaOf(resolved);
                if (map != null) {
                    official = true;
                    sourceVersion = DockerTags.versionOf(resolved, latest9);
                    if (sourceVersion != null && resolved.matches(".*:\\d+\\.\\d+\\.\\d+.*")
                            && sourceVersion.compareTo(ctx.targetVersion) < 0) {
                        io.github.tomcatupgrader.security.SecurityFindings.report(ctx, sourceVersion,
                                ctx.targetVersion, rel);
                    }
                    if (!image.contains("$")) {
                        line = fm.group(1) + map.newImage + fm.group(3);
                    } else {
                        line = rewriteArgDefault(outLines, image, map, args);
                    }
                    ctx.add(Rules.DOCKER_IMAGE.finding(Severity.INFO).file(rel).line(i + 1).fixed(true)
                            .message("FROM " + resolved + " -> " + map.newImage + (map.note != null ? " (" + map.note
                                    + ")" : "")).build());
                } else if (resolved.matches(".*(eclipse-temurin|openjdk|amazoncorretto|ibm-semeru|azul/zulu).*")) {
                    ctx.add(Rules.DOCKER_CUSTOM.finding(Severity.WARNING).file(rel).line(i + 1).message("Base image "
                            + resolved + " installs Tomcat itself: change the Tomcat download to "
                            + ctx.targetVersion + " and make sure the image provides Java "
                            + ctx.targetVersion.minimumJava() + "+").build());
                } else {
                    ctx.add(Rules.DOCKER_CUSTOM.finding(Severity.WARNING).file(rel).line(i + 1).message("Base image "
                            + resolved + " is not the official tomcat image; rebuild it on Tomcat "
                            + ctx.targetVersion).build());
                }
            }
            if (line.matches("(?is).*apache-tomcat-9\\.\\d+\\.\\d+.*|.*tomcat-9/v9\\..*")) {
                ctx.add(Rules.DOCKER_CUSTOM.finding(Severity.WARNING).file(rel).line(i + 1).message("Downloads a "
                        + "Tomcat 9 distribution; change it to " + ctx.targetVersion + " (and verify its SHA-512)")
                        .build());
            }
            Matcher em = ENV.matcher(line);
            if (em.matches()) {
                line = em.group(1) + envInstruction(em.group(2), rel, i + 1);
            }
            Matcher cm = COPY.matcher(line);
            if (cm.matches() && !cm.group(1).contains("--from=")) {
                // a dry run analyzes the copied files too, with writes disabled
                copied(cm.group(2), ctxDir, out, rel, i + 1, sourceVersion);
            }
            if (line.matches("(?is)\\s*RUN\\s.*(sed|xmlstarlet|xsltproc).*(server\\.xml|context\\.xml|web\\.xml).*")) {
                ctx.add(Rules.DOCKER_CUSTOM.finding(Severity.WARNING).file(rel).line(i + 1).message("A RUN step edits "
                        + "Tomcat configuration with shell tools; check it still matches the " + ctx.targetVersion.line()
                        + " files").build());
            }
            outLines.add(line);
        }
        if (!ctx.options.dryRun) {
            Path dfOut = dockerfile.toAbsolutePath().normalize().startsWith(ctxDir.toAbsolutePath().normalize())
                    ? out.resolve(rel) : out.resolve(FileUtil.fileName(dockerfile));
            FileUtil.write(dfOut, t, String.join(FileUtil.lineSeparator(t.content), outLines)
                    + (t.content.endsWith("\n") ? FileUtil.lineSeparator(t.content) : ""));
            ctx.report.fileWritten(dfOut.toString());
        }
        if (!official) {
            ctx.report.meta("Base image", "not the official tomcat image");
        }
    }

    /** Java of the image whose instructions or manifest are being processed (0 = unknown). */
    private int imageJava;

    private int dockerJava() {
        return ctx.options.dockerJava == null ? 0 : ctx.options.dockerJava;
    }

    private static String substitute(String s, Map<String, String> args) {
        String r = s;
        for (Map.Entry<String, String> a : args.entrySet()) {
            r = r.replace("${" + a.getKey() + "}", a.getValue()).replace("$" + a.getKey(), a.getValue());
        }
        return r;
    }

    private String rewriteArgDefault(List<String> outLines, String image, DockerTags.Mapping map,
            Map<String, String> args) {
        String newTag = map.newImage.substring(map.newImage.lastIndexOf(':') + 1);
        for (Map.Entry<String, String> a : args.entrySet()) {
            if (image.contains("${" + a.getKey() + "}") || image.contains("$" + a.getKey())) {
                for (int k = 0; k < outLines.size(); k++) {
                    Matcher am = ARG.matcher(outLines.get(k));
                    if (am.matches() && am.group(1).equals(a.getKey())) {
                        outLines.set(k, outLines.get(k).replace("=" + a.getValue(), "=" + newTag));
                    }
                }
            }
        }
        return "FROM " + image;
    }

    /** Joins backslash-continued lines so each element is one instruction (comments stay separate lines). */
    static List<String> logicalLines(String text) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = null;
        for (String l : text.replace("\r\n", "\n").split("\n", -1)) {
            if (cur != null) {
                cur.append('\n').append(l);
                if (!l.endsWith("\\")) {
                    out.add(cur.toString());
                    cur = null;
                }
                continue;
            }
            if (l.endsWith("\\") && !l.trim().startsWith("#")) {
                cur = new StringBuilder(l);
            } else {
                out.add(l);
            }
        }
        if (cur != null) {
            out.add(cur.toString());
        }
        if (!out.isEmpty() && out.get(out.size() - 1).isEmpty() && text.endsWith("\n")) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private String envInstruction(String rest, String file, int line) {
        // ENV KEY=value KEY2="v v" | ENV KEY value
        Matcher kv = Pattern.compile("(\\w+)=(\"(?:[^\"\\\\]|\\\\.)*\"|'[^']*'|\\S+)").matcher(rest);
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        while (kv.find()) {
            any = true;
            String key = kv.group(1);
            String val = kv.group(2);
            if (isOptions(key)) {
                String q = val.startsWith("\"") || val.startsWith("'") ? val.substring(0, 1) : "";
                String inner = q.isEmpty() ? val : val.substring(1, val.length() - 1);
                String migrated = migrateOptions(inner.replace("\\\n", " "), file, line);
                kv.appendReplacement(sb, Matcher.quoteReplacement(key + "=" + (q.isEmpty() && migrated.contains(" ")
                        ? "\"" + migrated + "\"" : q + migrated + q)));
            } else {
                kv.appendReplacement(sb, Matcher.quoteReplacement(kv.group(0)));
            }
        }
        if (any) {
            kv.appendTail(sb);
            return sb.toString();
        }
        String[] legacy = rest.split("\\s+", 2);
        if (legacy.length == 2 && isOptions(legacy[0])) {
            return legacy[0] + " " + migrateOptions(legacy[1], file, line);
        }
        return rest;
    }

    private static boolean isOptions(String key) {
        return key.equals("JAVA_OPTS") || key.equals("CATALINA_OPTS") || key.equals("JDK_JAVA_OPTIONS")
                || key.equals("JAVA_TOOL_OPTIONS");
    }

    private String migrateOptions(String opts, String file, int line) {
        List<String> tokens = JvmOptionMigrator.tokenize(opts);
        List<String> out = new JvmOptionMigrator(ctx, imageJava).migrate(tokens, file, line);
        if (!out.equals(tokens)) {
            ctx.add(Rules.DOCKER_ENV.finding(Severity.INFO).file(file).line(line).fixed(true)
                    .message("JVM options updated").detail(String.join(" ", tokens) + "\n-> " + String.join(" ", out))
                    .build());
        }
        return String.join(" ", out);
    }

    private void copied(String args, Path ctxDir, Path out, String file, int line, TomcatVersion sourceVersion)
            throws IOException {
        if (args.trim().startsWith("[")) {
            return;
        }
        List<String> parts = new ArrayList<>(List.of(args.replace("\\\n", " ").trim().split("\\s+")));
        if (parts.size() < 2) {
            return;
        }
        String dest = parts.remove(parts.size() - 1);
        Matcher h = TOMCAT_HOME.matcher(dest);
        if (!h.matches()) {
            return;
        }
        String sub = h.group(1);
        Path root = ctxDir.toAbsolutePath().getRoot();
        for (String src : parts) {
            if (src.startsWith("--") || src.contains("*") || src.startsWith("http")) {
                continue;
            }
            // Docker interprets even a leading slash relative to the build context.
            Path rooted = root.resolve(src).normalize();
            if (!rooted.startsWith(root)) {
                continue;
            }
            Path relative = root.relativize(rooted);
            Path in = ctxDir.resolve(relative);
            Path o = out == null ? null : out.resolve(relative);
            if (!Files.exists(in)) {
                continue;
            }
            String name = FileUtil.fileName(in);
            String target = sub.endsWith("/") || sub.isEmpty() ? sub + name : sub;
            migrateCopiedFile(in, o, target, file + " (" + src + ")", sourceVersion);
        }
    }

    private void migrateCopiedFile(Path in, Path out, String tomcatPath, String label, TomcatVersion sourceVersion)
            throws IOException {
        TomcatVersion previous = ctx.sourceVersion;
        if (sourceVersion != null) {
            ctx.sourceVersion = sourceVersion;
        }
        try {
            if (Files.isDirectory(in)) {
                if (tomcatPath.startsWith("webapps/") || tomcatPath.startsWith("webapps")) {
                    migrateApp(in, out, label);
                }
                return;
            }
            String n = tomcatPath.substring(tomcatPath.lastIndexOf('/') + 1);
            String text;
            switch (n) {
                case "server.xml":
                    text = FileUtil.read(in);
                    write(out, new ServerXmlMigrator(ctx).migrate(text, label, ServerXmlMigrator.Kind.SERVER));
                    break;
                case "context.xml":
                    text = FileUtil.read(in);
                    write(out, new ServerXmlMigrator(ctx).migrate(text, label, tomcatPath.startsWith("conf/")
                            ? ServerXmlMigrator.Kind.GLOBAL_CONTEXT : ServerXmlMigrator.Kind.CONTEXT));
                    break;
                case "web.xml": {
                    text = FileUtil.read(in);
                    WebXmlMigrator w = new WebXmlMigrator(ctx);
                    String base = ctx.stock.get(ctx.sourceVersion, "web.xml");
                    String theirs = ctx.stock.get(ctx.targetVersion, "web.xml");
                    String merged = theirs != null && tomcatPath.startsWith("conf/")
                            ? w.mergeConfWebXml(base, text, theirs, label) : text;
                    write(out, w.applyRules(merged, label, tomcatPath.startsWith("conf/")));
                    break;
                }
                case "catalina.properties":
                case "logging.properties": {
                    text = FileUtil.read(in);
                    PropertiesMerger pm = new PropertiesMerger(ctx);
                    String merged = pm.merge(ctx.stock.get(ctx.sourceVersion, n), text,
                            ctx.stock.get(ctx.targetVersion, n) != null ? ctx.stock.get(ctx.targetVersion, n) : text,
                            label);
                    write(out, n.equals("catalina.properties") ? pm.postProcessCatalinaProperties(merged, label)
                            : merged);
                    break;
                }
                case "setenv.sh":
                    write(out, new EnvScriptMigrator(ctx, null).migrateShell(FileUtil.read(in), label));
                    break;
                default:
                    if (n.endsWith(".war") || (tomcatPath.startsWith("lib/") && n.endsWith(".jar"))) {
                        migrateApp(in, out, label);
                    } else if (tomcatPath.matches("conf/[^/]+/[^/]+/[^/]+\\.xml")) {
                        write(out, new ServerXmlMigrator(ctx).migrate(FileUtil.read(in), label,
                                ServerXmlMigrator.Kind.CONTEXT));
                    }
            }
            ctx.add(Rules.DOCKER_FILE.finding(Severity.INFO).file(label).fixed(true).message("Migrated " + tomcatPath
                    + " copied into the image").build());
        } finally {
            ctx.sourceVersion = previous;
        }
    }

    /** Writes a migrated copy; a dry run only reports what it would write. */
    private void write(Path out, String text) throws IOException {
        if (!ctx.options.dryRun) {
            FileUtil.write(out, text);
        }
    }

    private void migrateApp(Path in, Path out, String label) throws IOException {
        if (!ctx.options.dryRun) {
            FileUtil.requireSeparatePaths(in, out);
            FileUtil.deleteTree(out);
        }
        new ArtifactTool(ctx).convert(in, out);
        Log.debug("Converted %s", label);
    }

    // ------------------------------------------------------------------ Kubernetes / Compose

    public void manifest(Path file, Path out) throws IOException {
        FileUtil.Text t = FileUtil.readText(file);
        String label = file.toString();
        String[] lines = t.content.replace("\r\n", "\n").split("\n", -1);
        List<String> res = new ArrayList<>();
        String pendingEnv = null;
        int tomcatRepoLine = -1;
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            // Helm values: "repository: tomcat" followed by "tag: 9.0-jdk17"
            Matcher repo = YAML_REPOSITORY.matcher(l);
            if (repo.matches()) {
                tomcatRepoLine = repo.group(1).matches("(?:docker\\.io/)?(?:library/)?tomcat") ? i : -1;
            }
            Matcher tag = YAML_TAG.matcher(l);
            if (tag.matches() && tomcatRepoLine >= 0 && i - tomcatRepoLine <= 6) {
                DockerTags.Mapping map = DockerTags.map("tomcat:" + tag.group(3), ctx.targetVersion, dockerJava());
                if (map != null) {
                    String newTag = map.newImage.substring(map.newImage.indexOf(':') + 1);
                    l = tag.group(1) + tag.group(2) + newTag + tag.group(2) + tag.group(4);
                    ctx.add(Rules.K8S.finding(Severity.INFO).file(label).line(i + 1).fixed(true).message("tomcat image "
                            + "tag " + tag.group(3) + " -> " + newTag).build());
                }
                tomcatRepoLine = -1;
            }
            if (l.contains("image:") && l.contains("{{")) {
                Matcher d = HELM_DEFAULT.matcher(l);
                String hint = "";
                if (d.find()) {
                    DockerTags.Mapping map = DockerTags.map("tomcat:" + d.group(1), ctx.targetVersion, dockerJava());
                    if (map != null) {
                        hint = "; for example change the default tag " + d.group(1) + " to "
                                + map.newImage.substring(map.newImage.indexOf(':') + 1);
                    }
                }
                ctx.add(Rules.K8S.finding(Severity.WARNING).file(label).line(i + 1).message("Templated image reference; "
                        + "set the tomcat tag in the chart values" + hint).build());
            }
            if (l.trim().equals("---")) {
                imageJava = 0;
            }
            Matcher im = YAML_IMAGE.matcher(l);
            if (im.matches() && !l.contains("{{")) {
                DockerTags.Mapping map = DockerTags.map(im.group(2), ctx.targetVersion, dockerJava());
                imageJava = map != null && map.newJava > 0 ? map.newJava : DockerTags.javaOf(im.group(2));
                if (map != null) {
                    l = im.group(1) + map.newImage + im.group(3);
                    ctx.add(Rules.K8S.finding(Severity.INFO).file(label).line(i + 1).fixed(true).message("image "
                            + im.group(2) + " -> " + map.newImage + (map.note != null ? " (" + map.note + ")" : ""))
                            .build());
                }
            }
            Matcher en = YAML_ENV_NAME.matcher(l);
            if (en.matches()) {
                pendingEnv = isOptions(en.group(1)) ? en.group(1) : null;
                res.add(l);
                continue;
            }
            if (pendingEnv != null) {
                Matcher vm = YAML_VALUE.matcher(l);
                if (vm.matches()) {
                    l = vm.group(1) + vm.group(2) + migrateOptions(vm.group(3), label, i + 1) + vm.group(4);
                    pendingEnv = null;
                }
            }
            Matcher kv = YAML_KV_ENV.matcher(l);
            if (kv.matches()) {
                l = kv.group(1) + kv.group(2) + kv.group(3) + kv.group(4) + migrateOptions(kv.group(5), label, i + 1)
                        + kv.group(6);
            }
            Matcher bk = YAML_BLOCK_KEY.matcher(l);
            if (bk.matches()) {
                res.add(l);
                int keyIndent = bk.group(1).length();
                List<String> block = new ArrayList<>();
                int j = i + 1;
                while (j < lines.length && (lines[j].trim().isEmpty() || indent(lines[j]) > keyIndent)) {
                    block.add(lines[j]);
                    j++;
                }
                while (!block.isEmpty() && block.get(block.size() - 1).trim().isEmpty()) {
                    block.remove(block.size() - 1);
                    j--;
                }
                res.addAll(migrateBlock(bk.group(2), block, label, i + 2));
                i = j - 1;
                continue;
            }
            res.add(l);
        }
        if (!ctx.options.dryRun) {
            FileUtil.write(out, t, String.join(FileUtil.lineSeparator(t.content), res));
        }
    }

    private static int indent(String l) {
        int n = 0;
        while (n < l.length() && l.charAt(n) == ' ') {
            n++;
        }
        return n;
    }

    private List<String> migrateBlock(String name, List<String> block, String label, int firstLine) {
        int ind = Integer.MAX_VALUE;
        for (String b : block) {
            if (!b.trim().isEmpty()) {
                ind = Math.min(ind, indent(b));
            }
        }
        if (block.isEmpty() || ind == Integer.MAX_VALUE) {
            return block;
        }
        StringBuilder sb = new StringBuilder();
        for (String b : block) {
            sb.append(b.length() >= ind ? b.substring(ind) : b.trim()).append('\n');
        }
        String text = sb.toString();
        if (text.contains("{{")) {
            ctx.add(Rules.K8S.finding(Severity.WARNING).file(label).line(firstLine).message(name + " is a Helm template;"
                    + " migrate it manually (or render it and run tomcat-upgrader on the result)").build());
            return block;
        }
        String where = label + " (" + name + ")";
        String out;
        try {
            switch (name) {
                case "server.xml":
                    out = new ServerXmlMigrator(ctx).migrate(text, where, ServerXmlMigrator.Kind.SERVER);
                    break;
                case "context.xml":
                    out = new ServerXmlMigrator(ctx).migrate(text, where, ServerXmlMigrator.Kind.GLOBAL_CONTEXT);
                    break;
                case "web.xml":
                    out = new WebXmlMigrator(ctx).applyRules(text, where, true);
                    break;
                case "catalina.properties":
                    out = new PropertiesMerger(ctx).postProcessCatalinaProperties(text, where);
                    break;
                case "setenv.sh":
                    out = new EnvScriptMigrator(ctx, null).migrateShell(text, where);
                    break;
                default:
                    return block;
            }
        } catch (RuntimeException e) {
            ctx.add(Rules.K8S.finding(Severity.WARNING).file(label).line(firstLine).message("Could not migrate " + name
                    + ": " + e.getMessage()).build());
            return block;
        }
        if (out.equals(text)) {
            return block;
        }
        ctx.add(Rules.K8S.finding(Severity.INFO).file(label).line(firstLine).fixed(true).message("Migrated embedded "
                + name).build());
        List<String> res = new ArrayList<>();
        String pad = " ".repeat(ind);
        String[] ls = out.split("\n", -1);
        int n = ls.length;
        if (n > 0 && ls[n - 1].isEmpty()) {
            n--;
        }
        for (int k = 0; k < n; k++) {
            res.add(ls[k].isEmpty() ? "" : pad + ls[k]);
        }
        return res;
    }

    /** Whether a YAML/YML file looks like a Kubernetes or Compose manifest worth scanning. */
    public static boolean isManifest(Path p) {
        String n = FileUtil.fileName(p).toLowerCase();
        return n.endsWith(".yaml") || n.endsWith(".yml");
    }

    /** Converts a WAR or jar copied into an image (exposed for tests). */
    public static AppConverter converter(MigrationContext ctx) {
        return new AppConverter(ctx);
    }
}

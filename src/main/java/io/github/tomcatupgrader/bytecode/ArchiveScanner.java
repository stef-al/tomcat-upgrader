package io.github.tomcatupgrader.bytecode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Log;

/**
 * Reads a web application (WAR, exploded directory) or a plain jar and collects everything the migration needs to
 * know: which namespaces it uses, which container APIs and Tomcat classes it references, bundled libraries,
 * descriptors and JSPs.
 */
public final class ArchiveScanner {

    /** A jar found inside the scanned archive (or the archive itself for plain jars). */
    public static final class JarInfo {
        public String path;
        public String groupId;
        public String artifactId;
        public String version;
        public boolean signed;
        public int classes;
        public final Set<String> javaxPackages = new TreeSet<>();
        public final Set<String> jakartaPackages = new TreeSet<>();
        public String implementationTitle;

        public String coordinates() {
            return groupId == null ? null : groupId + ":" + artifactId + ":" + version;
        }

        public String fileName() {
            int i = path.lastIndexOf('/');
            return i < 0 ? path : path.substring(i + 1);
        }
    }

    /** A reference from application code to something outside it. */
    public static final class Use {
        public final String what;
        public final String from;

        Use(String what, String from) {
            this.what = what;
            this.from = from;
        }
    }

    public static final class Result {
        public final List<JarInfo> jars = new ArrayList<>();
        public final Set<String> definedClasses = new HashSet<>();
        public final Set<String> javaxPackages = new TreeSet<>();
        public final Set<String> jakartaPackages = new TreeSet<>();
        public final List<ClassFile.MemberRef> memberRefs = new ArrayList<>();
        public final List<String> memberRefOrigins = new ArrayList<>();
        public final Map<String, String> classRefs = new LinkedHashMap<>();
        public int classCount;
        public int maxJava;
        public String maxJavaWhere;
        public int jspCount;
        public final List<String> jspJavax = new ArrayList<>();
        public final List<String> jspPlugin = new ArrayList<>();
        public final Set<String> taglibUris = new TreeSet<>();
        public String webXml;
        public String contextXml;
        public Manifest manifest;
        public boolean springBootLayout;
        public boolean precompiledJsp;
        public final Set<String> textFilesWithJavax = new TreeSet<>();

        /** For messages: the javax packages used, or else the JSPs and configuration files that refer to javax. */
        public String javaxEvidence(int max) {
            if (!javaxPackages.isEmpty()) {
                return "javax packages: " + summarize(javaxPackages, max);
            }
            Set<String> files = new TreeSet<>(jspJavax);
            files.addAll(textFilesWithJavax);
            return "javax in " + summarize(files, max);
        }
        public final List<String> errors = new ArrayList<>();
    }

    private static final Pattern JAVAX_PKG = Pattern.compile("javax[/.]([a-z]+(?:[/.](?:auth[/.]message|jsp|http|"
            + "annotation|descriptor|el|jstl|tagext|xml|bind|ws|soap|rs))?)");
    private static final Pattern TAGLIB = Pattern.compile("taglib\\s+[^>]*uri\\s*=\\s*\"([^\"]+)\"");

    private final Pattern profile;
    private final int maxClassesPerJar;

    public ArchiveScanner(Pattern profile) {
        this(profile, Integer.MAX_VALUE);
    }

    public ArchiveScanner(Pattern profile, int maxClassesPerJar) {
        this.profile = profile;
        this.maxClassesPerJar = maxClassesPerJar;
    }

    public Result scan(Path p) throws IOException {
        Result r = new Result();
        if (Files.isDirectory(p)) {
            for (Path f : FileUtil.walkFiles(p)) {
                String rel = FileUtil.rel(p, f);
                if (rel.startsWith("META-INF/maven/") && !rel.endsWith(".properties")) {
                    continue;
                }
                byte[] data = null;
                if (wanted(rel)) {
                    data = Files.readAllBytes(f);
                }
                entry(r, null, rel, data);
            }
        } else {
            String n = p.getFileName().toString().toLowerCase();
            try (InputStream in = Files.newInputStream(p)) {
                if (n.endsWith(".jar")) {
                    JarInfo self = new JarInfo();
                    self.path = p.getFileName().toString();
                    r.jars.add(self);
                    zip(r, self, in, "");
                } else {
                    zip(r, null, in, "");
                }
            }
        }
        return r;
    }

    private static boolean wanted(String rel) {
        String l = rel.toLowerCase();
        return l.endsWith(".class") || l.endsWith(".jar") || l.endsWith(".jsp") || l.endsWith(".jspx")
                || l.endsWith(".jspf") || l.endsWith(".tag") || l.endsWith(".tagx") || l.endsWith(".tld")
                || l.endsWith(".xml") || l.endsWith("manifest.mf") || l.endsWith("pom.properties")
                || l.endsWith(".sf") || l.endsWith(".properties");
    }

    private void zip(Result r, JarInfo jar, InputStream in, String prefix) throws IOException {
        ZipInputStream z = new ZipInputStream(in);
        ZipEntry e;
        while ((e = z.getNextEntry()) != null) {
            if (e.isDirectory()) {
                continue;
            }
            String name = e.getName();
            if (!wanted(name)) {
                continue;
            }
            if (jar != null && name.endsWith(".class") && jar.classes >= maxClassesPerJar) {
                continue;
            }
            byte[] data = z.readAllBytes();
            entry(r, jar, prefix + name, data);
        }
    }

    private void entry(Result r, JarInfo jar, String path, byte[] data) {
        if (data == null) {
            return;
        }
        String lower = path.toLowerCase();
        try {
            if (lower.endsWith(".jar") && jar == null) {
                JarInfo ji = new JarInfo();
                ji.path = path;
                r.jars.add(ji);
                if (path.startsWith("BOOT-INF/lib/") || path.startsWith("WEB-INF/lib-provided/")) {
                    r.springBootLayout = true;
                }
                zip(r, ji, new ByteArrayInputStream(data), "");
                return;
            }
            if (lower.endsWith(".class")) {
                if (!ClassFile.isClassFile(data)) {
                    return;
                }
                ClassFile cf = ClassFile.parse(data);
                if (cf.name().startsWith("META-INF/versions/") || path.contains("META-INF/versions/")) {
                    return;
                }
                r.classCount++;
                if (jar != null) {
                    jar.classes++;
                }
                r.definedClasses.add(cf.name());
                String origin = (jar != null ? jar.path + "!" : "") + cf.name().replace('/', '.');
                if (cf.javaVersion() > r.maxJava) {
                    r.maxJava = cf.javaVersion();
                    r.maxJavaWhere = origin;
                }
                if (cf.name().startsWith("org/apache/jsp/") || "org/apache/jasper/runtime/HttpJspBase"
                        .equals(cf.superName())) {
                    r.precompiledJsp = true;
                }
                for (String c : cf.classRefs()) {
                    if (c.startsWith("javax/")) {
                        String pkg = pkgOf(c);
                        if (Namespaces.usesJavax(c, profile)) {
                            r.javaxPackages.add(pkg);
                            if (jar != null) {
                                jar.javaxPackages.add(pkg);
                            }
                        }
                    } else if (c.startsWith("jakarta/")) {
                        String pkg = pkgOf(c);
                        r.jakartaPackages.add(pkg);
                        if (jar != null) {
                            jar.jakartaPackages.add(pkg);
                        }
                    }
                    if (!r.classRefs.containsKey(c)) {
                        r.classRefs.put(c, origin);
                    }
                }
                for (String s : cf.strings()) {
                    if (s.startsWith("javax.") && Namespaces.usesJavax(s, profile)) {
                        String pkg = pkgOf(s.replace('.', '/'));
                        r.javaxPackages.add(pkg);
                        if (jar != null) {
                            jar.javaxPackages.add(pkg);
                        }
                    }
                }
                for (ClassFile.MemberRef m : cf.memberRefs()) {
                    if (m.owner.startsWith("jakarta/") || m.owner.startsWith("javax/") || m.owner.startsWith("org/apache/")) {
                        r.memberRefs.add(m);
                        r.memberRefOrigins.add(origin);
                    }
                }
                return;
            }
            String text = null;
            if (lower.endsWith("pom.properties") && jar != null && path.startsWith("META-INF/maven/")) {
                Properties p = new Properties();
                p.load(new ByteArrayInputStream(data));
                if (jar.groupId == null) {
                    jar.groupId = p.getProperty("groupId");
                    jar.artifactId = p.getProperty("artifactId");
                    jar.version = p.getProperty("version");
                }
                return;
            }
            if (lower.endsWith(".sf") && path.startsWith("META-INF/") && jar != null) {
                jar.signed = true;
                return;
            }
            if (lower.equals("meta-inf/manifest.mf")) {
                Manifest mf = new Manifest(new ByteArrayInputStream(data));
                if (jar == null) {
                    r.manifest = mf;
                    if (mf.getMainAttributes().getValue("Spring-Boot-Version") != null) {
                        r.springBootLayout = true;
                    }
                } else {
                    jar.implementationTitle = mf.getMainAttributes().getValue("Implementation-Title");
                    if (jar.version == null) {
                        jar.version = mf.getMainAttributes().getValue("Implementation-Version");
                    }
                }
                return;
            }
            if (jar == null && (lower.endsWith(".jsp") || lower.endsWith(".jspx") || lower.endsWith(".jspf")
                    || lower.endsWith(".tag") || lower.endsWith(".tagx"))) {
                r.jspCount++;
                text = new String(data, StandardCharsets.UTF_8);
                if (Namespaces.usesJavax(text, profile)) {
                    r.jspJavax.add(path);
                }
                if (text.contains("<jsp:plugin")) {
                    r.jspPlugin.add(path);
                }
                Matcher m = TAGLIB.matcher(text);
                while (m.find()) {
                    r.taglibUris.add(m.group(1));
                }
                return;
            }
            if (jar == null && path.equals("WEB-INF/web.xml")) {
                r.webXml = new String(data, StandardCharsets.UTF_8);
            } else if (jar == null && path.equals("META-INF/context.xml")) {
                r.contextXml = new String(data, StandardCharsets.UTF_8);
            }
            if (jar == null && (lower.endsWith(".xml") || lower.endsWith(".tld") || lower.endsWith(".properties"))) {
                if (text == null) {
                    text = new String(data, StandardCharsets.ISO_8859_1);
                }
                if (Namespaces.usesJavax(text, profile)) {
                    r.textFilesWithJavax.add(path);
                }
            }
        } catch (IOException | RuntimeException ex) {
            r.errors.add(path + ": " + ex.getMessage());
            Log.debug("Cannot read %s: %s", path, ex);
        }
    }

    static String pkgOf(String internalName) {
        Matcher m = JAVAX_PKG.matcher(internalName);
        if (m.find()) {
            return "javax." + m.group(1).replace('/', '.');
        }
        int i = internalName.lastIndexOf('/');
        String pkg = i < 0 ? internalName : internalName.substring(0, i);
        String[] parts = pkg.split("/");
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < Math.min(parts.length, 3); k++) {
            if (k > 0) {
                sb.append('.');
            }
            sb.append(parts[k]);
        }
        return sb.toString();
    }

    /** Distinct packages, for messages. */
    public static Set<String> summarize(Set<String> pkgs, int max) {
        Set<String> out = new LinkedHashSet<>();
        for (String p : pkgs) {
            if (out.size() >= max) {
                out.add("...");
                break;
            }
            out.add(p);
        }
        return out;
    }
}

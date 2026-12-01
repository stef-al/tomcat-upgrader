package io.github.tomcatupgrader.source;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.core.Options;
import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.util.Http;
import io.github.tomcatupgrader.util.Log;

/**
 * Builds OpenRewrite invocations that run without changing the build files (Maven plugin goal on the command line,
 * Gradle init script). The recipe names exist in rewrite-migrate-java 3.42.1 and rewrite-spring 6.37.1.
 */
public final class OpenRewrite {

    /**
     * Newest usable releases when this version of the tool was made; used offline or when the metadata is
     * unreachable. (Gradle plugin 7.40.0 and 7.41.0 import a rewrite-bom 8.91.0 that Maven Central does not have.)
     */
    public static final String MAVEN_PLUGIN_VERSION = "6.46.1";
    public static final String GRADLE_PLUGIN_VERSION = "7.39.0";
    public static final String MIGRATE_JAVA_VERSION = "3.42.1";
    public static final String SPRING_VERSION = "6.37.1";

    private static final String CENTRAL = "https://repo.maven.apache.org/maven2/";
    private static final String GRADLE_PLUGINS = "https://plugins.gradle.org/m2/";

    /** The plugin and recipe module versions one run uses. */
    public static final class Versions {
        public final String mavenPlugin;
        public final String gradlePlugin;
        public final String migrateJava;
        public final String spring;

        public Versions(String mavenPlugin, String gradlePlugin, String migrateJava, String spring) {
            this.mavenPlugin = mavenPlugin;
            this.gradlePlugin = gradlePlugin;
            this.migrateJava = migrateJava;
            this.spring = spring;
        }

        /** The known versions, without looking anything up. */
        public static Versions known() {
            return new Versions(MAVEN_PLUGIN_VERSION, GRADLE_PLUGIN_VERSION, MIGRATE_JAVA_VERSION, SPRING_VERSION);
        }
    }

    private OpenRewrite() {
    }

    /**
     * Versions for a run: those given on the command line, else the newest releases in Maven Central and the Gradle
     * plugin portal (as OpenRewrite's own documentation recommends), else the known ones.
     */
    public static Versions resolve(Options o) {
        return new Versions(
                pick(o.openRewritePluginVersion, CENTRAL + "org/openrewrite/maven/rewrite-maven-plugin/",
                        "rewrite-maven-plugin", MAVEN_PLUGIN_VERSION, o.offline),
                pick(o.openRewriteGradlePluginVersion, GRADLE_PLUGINS + "org/openrewrite/plugin/", "plugin",
                        GRADLE_PLUGIN_VERSION, o.offline),
                pick(o.rewriteMigrateJavaVersion, CENTRAL + "org/openrewrite/recipe/rewrite-migrate-java/",
                        "rewrite-migrate-java", MIGRATE_JAVA_VERSION, o.offline),
                pick(o.rewriteSpringVersion, CENTRAL + "org/openrewrite/recipe/rewrite-spring/", "rewrite-spring",
                        SPRING_VERSION, o.offline));
    }

    /**
     * The newest of the last few releases that can be resolved: some OpenRewrite releases import a rewrite-bom that
     * was never published to Maven Central.
     */
    private static String pick(String option, String base, String artifact, String known, boolean offline) {
        if (option != null) {
            return option;
        }
        if (offline) {
            return known;
        }
        try {
            List<String> versions = versionsIn(Http.getString(base + "maven-metadata.xml", Duration.ofSeconds(30)));
            for (int i = versions.size() - 1, tried = 0; i >= 0 && tried < 6; i--, tried++) {
                String v = versions.get(i);
                if (bomPublished(Http.getString(base + v + "/" + artifact + "-" + v + ".pom",
                        Duration.ofSeconds(30)))) {
                    return v;
                }
                Log.debug("%s %s imports a rewrite-bom that Maven Central does not have; trying an older release",
                        artifact, v);
            }
        } catch (IOException e) {
            Log.debug("Cannot look up %s releases (%s); using %s", artifact, e.getMessage(), known);
        }
        return known;
    }

    /** True unless the pom imports a rewrite-bom version that Maven Central does not have. */
    static boolean bomPublished(String pom) throws IOException {
        Matcher m = Pattern.compile("<artifactId>rewrite-bom</artifactId>\\s*<version>\\s*([^<\\s]+)\\s*</version>")
                .matcher(pom);
        if (!m.find()) {
            return true;
        }
        String v = m.group(1);
        if (v.startsWith("${") && v.endsWith("}")) {
            String prop = v.substring(2, v.length() - 1);
            Matcher p = Pattern.compile("<" + Pattern.quote(prop) + ">\\s*([^<\\s]+)\\s*</" + Pattern.quote(prop) + ">")
                    .matcher(pom);
            if (!p.find()) {
                return true;
            }
            v = p.group(1);
        }
        try {
            Http.getString(CENTRAL + "org/openrewrite/rewrite-bom/" + v + "/rewrite-bom-" + v + ".pom",
                    Duration.ofSeconds(30));
            return true;
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("HTTP 404")) {
                return false;
            }
            throw e;
        }
    }

    /** The release versions of a maven-metadata.xml document, oldest first (snapshots and milestones left out). */
    static List<String> versionsIn(String metadata) {
        List<String> versions = new ArrayList<>();
        Matcher m = Pattern.compile("<version>\\s*([^<\\s]+)\\s*</version>").matcher(metadata);
        while (m.find()) {
            String v = m.group(1);
            if (v.matches("\\d+(\\.\\d+)*")) {
                versions.add(v);
            }
        }
        versions.sort(OpenRewrite::compareVersions);
        return versions;
    }

    static int compareVersions(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? Long.parseLong(x[i]) : 0;
            long q = i < y.length ? Long.parseLong(y[i]) : 0;
            if (p != q) {
                return Long.compare(p, q);
            }
        }
        return 0;
    }

    public static String jakartaRecipe(TomcatVersion target) {
        return target.major() >= 11 ? "org.openrewrite.java.migrate.jakarta.JakartaEE11"
                : "org.openrewrite.java.migrate.jakarta.JakartaEE10";
    }

    public static String springBootRecipe(TomcatVersion target) {
        return target.major() >= 11 ? "org.openrewrite.java.spring.boot4.UpgradeSpringBoot_4_0"
                : "org.openrewrite.java.spring.boot3.UpgradeSpringBoot_3_5";
    }

    public static String javaRecipe(int javaVersion) {
        if (javaVersion >= 25) {
            return "org.openrewrite.java.migrate.UpgradeToJava25";
        }
        if (javaVersion >= 21) {
            return "org.openrewrite.java.migrate.UpgradeToJava21";
        }
        return "org.openrewrite.java.migrate.UpgradeToJava17";
    }

    /** Recipes for a project: Spring Boot upgrade (which includes Jakarta) or Jakarta EE plus Java upgrade. */
    public static List<String> recipes(TomcatVersion target, boolean springBoot) {
        List<String> r = new ArrayList<>();
        if (springBoot) {
            r.add(springBootRecipe(target));
        } else {
            r.add(jakartaRecipe(target));
            if (target.minimumJava() >= 17) {
                r.add(javaRecipe(17));
            }
        }
        return r;
    }

    public static List<String> mavenCommand(Versions v, String mvn, TomcatVersion target, boolean springBoot) {
        List<String> cmd = new ArrayList<>();
        cmd.add(mvn);
        cmd.add("-B");
        cmd.add("-U");
        cmd.add("org.openrewrite.maven:rewrite-maven-plugin:" + v.mavenPlugin + ":run");
        String coords = "org.openrewrite.recipe:rewrite-migrate-java:" + v.migrateJava;
        if (springBoot) {
            coords += ",org.openrewrite.recipe:rewrite-spring:" + v.spring;
        }
        cmd.add("-Drewrite.recipeArtifactCoordinates=" + coords);
        cmd.add("-Drewrite.activeRecipes=" + String.join(",", recipes(target, springBoot)));
        cmd.add("-Drewrite.exportDatatables=false");
        return cmd;
    }

    public static String gradleInitScript(Versions v, TomcatVersion target, boolean springBoot) {
        StringBuilder sb = new StringBuilder();
        sb.append("// Generated by tomcat-upgrader: runs OpenRewrite without changing the build\n");
        // the plugin is on the Gradle plugin portal, the OpenRewrite modules it needs are on Maven Central
        sb.append("initscript {\n    repositories {\n        maven { url = uri(\"https://plugins.gradle.org/m2\") }\n")
                .append("        mavenCentral()\n    }\n    dependencies {\n        classpath(\"org.openrewrite:plugin:")
                .append(v.gradlePlugin).append("\")\n    }\n}\n");
        sb.append("rootProject {\n    plugins.apply(org.openrewrite.gradle.RewritePlugin)\n")
                .append("    dependencies {\n        rewrite(\"org.openrewrite.recipe:rewrite-migrate-java:")
                .append(v.migrateJava).append("\")\n");
        if (springBoot) {
            sb.append("        rewrite(\"org.openrewrite.recipe:rewrite-spring:")
                    .append(v.spring).append("\")\n");
        }
        sb.append("    }\n    rewrite {\n");
        for (String r : recipes(target, springBoot)) {
            sb.append("        activeRecipe(\"").append(r).append("\")\n");
        }
        sb.append("        setExportDatatables(false)\n    }\n")
                .append("    afterEvaluate {\n        if (repositories.isEmpty()) {\n")
                .append("            repositories { mavenCentral() }\n        }\n    }\n}\n");
        return sb.toString();
    }
}

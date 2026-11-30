package io.github.tomcatupgrader.container;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.core.TomcatVersion;

/**
 * Maps official {@code tomcat} image tags to the target version. Tag scheme (docker-library/tomcat):
 * {@code <version>[-<jdk|jre><java>[-temurin[-<ubuntu codename>]]]}, with version aliases {@code 9}, {@code 9.0},
 * {@code 9.0.124}, {@code 10}, {@code 10.1}, {@code 11}, {@code 11.0} and {@code latest}.
 */
public final class DockerTags {

    private static final Pattern IMAGE = Pattern.compile("^(?<repo>(?:[\\w.\\-]+(?::\\d+)?/)*?(?:library/)?tomcat)"
            + "(?::(?<tag>[\\w.\\-${}]+))?(?<digest>@sha256:[0-9a-f]+)?$");
    private static final Pattern TAG = Pattern.compile("^(?<ver>\\d+(?:\\.\\d+){0,2})?(?:-?(?<jvm>jdk|jre)(?<jv>\\d+))?"
            + "(?:-(?<vendor>temurin|openjdk|corretto|adoptopenjdk|openj9|semeru|zulu))?(?:-(?<os>[a-z][\\w-]*))?$");

    /** Ubuntu codenames for which official images are currently built. */
    static final Set<String> CURRENT_OS = Set.of("jammy", "noble", "resolute");

    private DockerTags() {
    }

    /** Result of mapping an image reference. */
    public static final class Mapping {
        public String oldImage;
        public String newImage;
        public String sourceVersion;
        public int oldJava;
        public int newJava;
        public String note;
    }

    /** Java feature version of an official tomcat image tag (jdk21, jre8 ...), or 0 when the tag does not say. */
    public static int javaOf(String image) {
        Matcher m = IMAGE.matcher(image);
        if (!m.matches() || m.group("tag") == null) {
            return 0;
        }
        Matcher t = TAG.matcher(m.group("tag"));
        return t.matches() && t.group("jv") != null ? Integer.parseInt(t.group("jv")) : 0;
    }

    public static boolean isOfficialTomcat(String image) {
        Matcher m = IMAGE.matcher(image);
        if (!m.matches()) {
            return false;
        }
        String repo = m.group("repo");
        return repo.equals("tomcat") || repo.endsWith("/library/tomcat") || repo.equals("library/tomcat")
                || repo.endsWith("docker.io/tomcat");
    }

    /** Java versions published for a Tomcat line. */
    static List<Integer> javaVersions(TomcatVersion target) {
        if (target.major() >= 11) {
            return List.of(17, 21, 25);
        }
        if (target.major() == 10) {
            return List.of(11, 17, 21, 25);
        }
        return List.of(8, 11, 17, 21, 25);
    }

    /**
     * Maps an image reference. Returns null when it is not an official tomcat image or the tag is not understood.
     *
     * @param preferredJava Java version to use when the current one is too old (or forced), 0 for the default (21)
     */
    public static Mapping map(String image, TomcatVersion target, int preferredJava) {
        Matcher m = IMAGE.matcher(image);
        if (!m.matches() || !isOfficialTomcat(image)) {
            return null;
        }
        String tag = m.group("tag") == null ? "latest" : m.group("tag");
        if (tag.contains("$")) {
            return null;
        }
        Mapping r = new Mapping();
        r.oldImage = image;
        if (tag.equals("latest")) {
            r.newImage = m.group("repo") + ":" + target.line() + "-jdk21";
            r.note = "pinned 'latest' to the target line";
            return r;
        }
        Matcher t = TAG.matcher(tag);
        if (!t.matches()) {
            return null;
        }
        String ver = t.group("ver");
        r.sourceVersion = ver;
        String newVer;
        if (ver == null) {
            newVer = null;
        } else if (ver.split("\\.").length == 3) {
            newVer = target.toString();
        } else if (ver.contains(".")) {
            newVer = target.line();
        } else {
            newVer = String.valueOf(target.major());
        }
        String jvm = t.group("jvm");
        int jv = t.group("jv") == null ? 0 : Integer.parseInt(t.group("jv"));
        r.oldJava = jv;
        List<Integer> available = javaVersions(target);
        int njv = jv;
        StringBuilder note = new StringBuilder();
        if (preferredJava > 0 && available.contains(preferredJava)) {
            njv = jvm == null ? 0 : preferredJava;
        } else if (jvm != null && (jv < target.minimumJava() || !available.contains(jv))) {
            njv = 21;
            note.append("Java ").append(jv).append(" -> ").append(njv).append(" (Tomcat ").append(target.line())
                    .append(" needs ").append(target.minimumJava()).append("+); ");
        }
        if (jvm == null && preferredJava > 0 && available.contains(preferredJava)) {
            jvm = "jdk";
            njv = preferredJava;
        }
        r.newJava = njv;
        String vendor = t.group("vendor");
        if (vendor != null && !vendor.equals("temurin")) {
            note.append(vendor).append(" variants are no longer published; using temurin; ");
            vendor = "temurin";
        }
        String os = t.group("os");
        if (os != null && !CURRENT_OS.contains(os)) {
            note.append("OS variant '").append(os).append("' is not published for the target; using the default; ");
            os = null;
        }
        StringBuilder nt = new StringBuilder();
        if (newVer != null) {
            nt.append(newVer);
        }
        if (jvm != null) {
            nt.append(nt.length() > 0 ? "-" : "").append(jvm).append(njv);
            if (vendor != null) {
                nt.append('-').append(vendor);
                if (os != null) {
                    nt.append('-').append(os);
                }
            } else if (os != null) {
                nt.append("-temurin-").append(os);
            }
        }
        if (nt.length() == 0) {
            nt.append(target.line());
        }
        r.newImage = m.group("repo") + ":" + nt + (m.group("digest") != null ? "" : "");
        if (m.group("digest") != null) {
            note.append("digest pin removed; pin the new image by digest after testing; ");
        }
        r.note = note.length() == 0 ? null : note.toString().replaceAll("; $", "");
        return r;
    }

    /** Version of the Tomcat in an official image tag, or null. */
    public static TomcatVersion versionOf(String image, TomcatVersion fallbackLatest9) {
        Matcher m = IMAGE.matcher(image);
        if (!m.matches() || m.group("tag") == null) {
            return null;
        }
        Matcher t = TAG.matcher(m.group("tag"));
        if (!t.matches() || t.group("ver") == null) {
            return null;
        }
        String v = t.group("ver");
        if (v.split("\\.").length == 3) {
            return TomcatVersion.parse(v);
        }
        if (v.startsWith("9")) {
            return fallbackLatest9;
        }
        return TomcatVersion.parse((v.contains(".") ? v : v.equals("10") ? "10.1" : v + ".0") + ".0");
    }
}

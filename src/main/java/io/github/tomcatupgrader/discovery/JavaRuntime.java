package io.github.tomcatupgrader.discovery;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.util.Proc;

/** A Java installation and its feature version. */
public final class JavaRuntime {

    private static final Pattern RELEASE = Pattern.compile("JAVA_VERSION=\"?([0-9._]+)");
    private static final Pattern VERSION_OUTPUT = Pattern.compile("version \"([0-9._]+)");

    private final Path home;
    private final String version;
    private final int feature;

    private JavaRuntime(Path home, String version) {
        this.home = home;
        this.version = version;
        this.feature = featureOf(version);
    }

    /** The JVM running this tool. */
    public static JavaRuntime current() {
        Path h = Paths.get(System.getProperty("java.home"));
        return new JavaRuntime(h, System.getProperty("java.version"));
    }

    /** Detects the version of the Java installation at {@code home}; returns null if it is not one. */
    public static JavaRuntime at(Path home) {
        if (home == null) {
            return null;
        }
        Path release = home.resolve("release");
        if (Files.isRegularFile(release)) {
            try {
                Matcher m = RELEASE.matcher(FileUtil.read(release));
                if (m.find()) {
                    return new JavaRuntime(home, m.group(1));
                }
            } catch (IOException e) {
                // try running java
            }
        }
        Path java = javaExecutable(home);
        if (java == null) {
            return null;
        }
        try {
            Proc.Result r = Proc.run(List.of(java.toString(), "-version"), null, null, 30);
            Matcher m = VERSION_OUTPUT.matcher(r.output);
            if (m.find()) {
                return new JavaRuntime(home, m.group(1));
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    public static Path javaExecutable(Path home) {
        for (String n : new String[] {"bin/java", "bin/java.exe"}) {
            Path p = home.resolve(n);
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    static int featureOf(String v) {
        String s = v;
        if (s.startsWith("1.")) {
            s = s.substring(2);
        }
        int end = 0;
        while (end < s.length() && Character.isDigit(s.charAt(end))) {
            end++;
        }
        return end == 0 ? 0 : Integer.parseInt(s.substring(0, end));
    }

    public Path home() {
        return home;
    }

    public String version() {
        return version;
    }

    /** Feature version: 8, 11, 17, 21, ... */
    public int feature() {
        return feature;
    }

    public Path executable() {
        return javaExecutable(home);
    }

    @Override
    public String toString() {
        return "Java " + version + " (" + home + ")";
    }
}

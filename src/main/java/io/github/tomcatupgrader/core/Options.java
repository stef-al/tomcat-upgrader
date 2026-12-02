package io.github.tomcatupgrader.core;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** All command line options. Plain fields keep the CLI parser and the tests simple. */
public final class Options {

    /**
     * How OpenText (vendor) applications are handled: AUTO like the other applications (--apps), with a warning where
     * OpenText does not support the result; SKIP leaves them out.
     */
    public enum VendorMode {
        AUTO, CONVERT, LEGACY, COPY, SKIP
    }

    public VendorMode vendorApps = VendorMode.AUTO;
    /** Whether --vendor-apps was given. */
    public boolean vendorAppsSet;
    /** Recognize OpenText applications and libraries and run the OpenText checks (off with --no-vendor-checks). */
    public boolean vendorChecks = true;

    public enum AppsMode {
        /** Convert javax applications to jakarta ahead of time (default). */
        CONVERT,
        /** Put javax applications into the Host's legacyAppBase so Tomcat converts them at deployment. */
        LEGACY,
        /** Copy applications unchanged. */
        COPY,
        /** Do not touch applications. */
        SKIP
    }

    public enum Engine {
        BUILTIN, OPENREWRITE
    }

    public String command;

    // --- installation migration
    public Path sourceHome;
    public Path sourceBase;
    public String sourceVersion;
    public String targetVersion;
    public Path targetHome;
    public Path targetDist;
    public Path output;
    public Path reportDir;
    public Path javaHome;
    public String layout = "auto";
    public AppsMode appsMode = AppsMode.CONVERT;
    /** Whether --apps was given (applications in a legacy app base stay there otherwise). */
    public boolean appsModeSet;
    public String profile = "TOMCAT";
    /** Whether --profile was given (source projects default to EE otherwise). */
    public boolean profileSet;
    public boolean preserveBehavior;
    public boolean dryRun;
    public boolean force;
    public boolean probeJvm = true;
    public boolean keepRemovedAsComments = true;
    public boolean includeStockApps;
    public Path externalAppsDir;

    // --- distribution download
    public boolean offline;
    public Path cacheDir;
    public String mirror;
    public boolean allowUnverified;

    // --- verification
    public boolean verify;
    public int portOffset = 10000;
    public int verifyTimeoutSeconds = 180;
    public final List<String> probePaths = new ArrayList<>();

    // --- services
    public Path windowsServiceExport;
    public String serviceName;
    public Path systemdUnit;

    // --- source / spring boot / container
    public Path project;
    public Engine engine = Engine.BUILTIN;
    public boolean runBuild;
    public boolean updateTaglibUris;
    public String springBootVersion;
    public boolean inPlace;
    public String openRewritePluginVersion;
    public String openRewriteGradlePluginVersion;
    public String rewriteMigrateJavaVersion;
    public String rewriteSpringVersion;
    public Path dockerContext;
    public Path dockerfile;
    public final List<Path> kubernetesPaths = new ArrayList<>();
    public Integer dockerJava;
    public Path jar;
    public Path embedJarsDir;

    // --- output
    public final List<String> formats = new ArrayList<>(List.of("md", "json", "html"));
    public boolean quiet;
    public boolean verbose;
}

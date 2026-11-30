package io.github.tomcatupgrader.jvm;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Lifecycle of HotSpot options that commonly appear in Tomcat start scripts. The JDK versions were verified by
 * starting OpenJDK 8, 11, 17, 21 and 25 with each option ({@code java <option> -version}).
 */
public final class JvmFlags {

    public enum Action {
        /** Drop the option. */
        DROP,
        /** Replace with {@link Flag#replacement}. */
        REPLACE,
        /** Part of legacy GC logging; translated into one -Xlog option. */
        GC_LOG
    }

    public static final class Flag {
        public final Pattern pattern;
        public final String display;
        /** JDK feature version that prints a deprecation warning, 0 if never. */
        public final int deprecatedIn;
        /** JDK version that ignores the option with a warning, 0 if never. */
        public final int ignoredIn;
        /** JDK version that refuses to start with the option, 0 if never. */
        public final int failsIn;
        public final Action action;
        public final String replacement;
        public final String note;

        Flag(String regex, String display, int dep, int ign, int fail, Action action, String replacement,
                String note) {
            this.pattern = Pattern.compile(regex);
            this.display = display;
            this.deprecatedIn = dep;
            this.ignoredIn = ign;
            this.failsIn = fail;
            this.action = action;
            this.replacement = replacement;
            this.note = note;
        }

        /**
         * Whether dropping the option leaves the JVM's behaviour unchanged (it was a no-op, or a sub-option of a
         * collector whose own removal is reported).
         */
        public boolean harmlessToDrop() {
            return HARMLESS.contains(display);
        }

        /** Whether the option needs attention on the given JDK. */
        public boolean affects(int jdk) {
            return (failsIn > 0 && jdk >= failsIn) || (ignoredIn > 0 && jdk >= ignoredIn)
                    || (deprecatedIn > 0 && jdk >= deprecatedIn);
        }

        public String status(int jdk) {
            if (failsIn > 0 && jdk >= failsIn) {
                return "Java " + jdk + " refuses to start with it";
            }
            if (ignoredIn > 0 && jdk >= ignoredIn) {
                return "ignored by Java " + jdk;
            }
            return "deprecated in Java " + deprecatedIn;
        }
    }

    private static final List<Flag> FLAGS = new ArrayList<>();

    private static final java.util.Set<String> HARMLESS = new java.util.HashSet<>(java.util.Arrays.asList(
            "-XX:PermSize", "-XX:MaxPermSize", "-XX:+UseParNewGC", "-XX:CMS*", "-XX:+UseCMS*", "-XX:+AggressiveOpts",
            "-XX:+UseFastAccessorMethods", "-XX:+UnlockCommercialFeatures", "-XX:+UseSplitVerifier",
            "-XX:+UseVMInterruptibleIO", "-XX:+UseStringCache", "-XX:+UseAppCDS", "-XX:+UseCGroupMemoryLimitForHeap",
            "-XX:+UseMembar", "-XX:+UseLargePagesInMetaspace", "-XX:+ZGenerational", "-XX:+UseOptoBiasInlining",
            "-XX:+UseLWPSynchronization", "-XX:BiasedLockingStartupDelay"));

    private static void drop(String regex, String display, int dep, int ign, int fail, String note) {
        FLAGS.add(new Flag(regex, display, dep, ign, fail, Action.DROP, null, note));
    }

    private static void replace(String regex, String display, int dep, int ign, int fail, String repl, String note) {
        FLAGS.add(new Flag(regex, display, dep, ign, fail, Action.REPLACE, repl, note));
    }

    private static void gc(String regex, String display, int dep, int fail) {
        FLAGS.add(new Flag(regex, display, dep, 0, fail, Action.GC_LOG, null, "translated to -Xlog"));
    }

    static {
        drop("-XX:PermSize=.*", "-XX:PermSize", 0, 8, 17, "PermGen no longer exists (Metaspace since Java 8)");
        drop("-XX:MaxPermSize=.*", "-XX:MaxPermSize", 0, 8, 17,
                "PermGen no longer exists; consider -XX:MaxMetaspaceSize only if you need a cap");
        drop("-XX:[+-]UseConcMarkSweepGC", "-XX:+UseConcMarkSweepGC", 9, 14, 17,
                "CMS was removed; G1 is the default collector");
        drop("-XX:[+-]UseParNewGC", "-XX:+UseParNewGC", 8, 0, 10, "ParNew was removed with CMS");
        drop("-XX:[+-]?CMS\\w*(=.*)?", "-XX:CMS*", 9, 14, 17, "CMS was removed");
        drop("-XX:[+-]UseCMS\\w*", "-XX:+UseCMS*", 9, 14, 17, "CMS was removed");
        gc("-XX:[+-]PrintGCDetails", "-XX:+PrintGCDetails", 9, 0);
        gc("-XX:[+-]PrintGC", "-XX:+PrintGC", 9, 0);
        gc("-Xloggc:.*", "-Xloggc", 9, 0);
        gc("-XX:[+-]PrintGCDateStamps", "-XX:+PrintGCDateStamps", 0, 9);
        gc("-XX:[+-]PrintGCTimeStamps", "-XX:+PrintGCTimeStamps", 0, 9);
        gc("-XX:[+-]UseGCLogFileRotation", "-XX:+UseGCLogFileRotation", 0, 9);
        gc("-XX:NumberOfGCLogFiles=.*", "-XX:NumberOfGCLogFiles", 0, 9);
        gc("-XX:GCLogFileSize=.*", "-XX:GCLogFileSize", 0, 9);
        gc("-XX:[+-]PrintTenuringDistribution", "-XX:+PrintTenuringDistribution", 0, 9);
        gc("-XX:[+-]PrintHeapAtGC", "-XX:+PrintHeapAtGC", 0, 9);
        gc("-XX:[+-]PrintGCApplicationStoppedTime", "-XX:+PrintGCApplicationStoppedTime", 0, 9);
        gc("-XX:[+-]PrintGCApplicationConcurrentTime", "-XX:+PrintGCApplicationConcurrentTime", 0, 9);
        gc("-XX:[+-]PrintAdaptiveSizePolicy", "-XX:+PrintAdaptiveSizePolicy", 0, 9);
        gc("-XX:[+-]PrintReferenceGC", "-XX:+PrintReferenceGC", 0, 9);
        gc("-XX:[+-]PrintGCCause", "-XX:+PrintGCCause", 0, 9);
        gc("-XX:[+-]PrintGCID", "-XX:+PrintGCID", 0, 9);
        gc("-XX:[+-]PrintStringDeduplicationStatistics", "-XX:+PrintStringDeduplicationStatistics", 0, 9);
        drop("-XX:[+-]AggressiveOpts", "-XX:+AggressiveOpts", 11, 0, 12, "removed in Java 12");
        drop("-XX:[+-]UseBiasedLocking", "-XX:+UseBiasedLocking", 15, 18, 21, "biased locking was removed");
        drop("-XX:BiasedLockingStartupDelay=.*", "-XX:BiasedLockingStartupDelay", 15, 18, 21,
                "biased locking was removed");
        drop("-XX:[+-]UseFastAccessorMethods", "-XX:+UseFastAccessorMethods", 0, 0, 9, "removed in Java 9");
        drop("-XX:[+-]UnlockCommercialFeatures", "-XX:+UnlockCommercialFeatures", 0, 0, 11,
                "JFR is free and built in since Java 11");
        drop("-XX:[+-]FlightRecorder", "-XX:+FlightRecorder", 13, 0, 0,
                "JFR is always available; use -XX:StartFlightRecording to start a recording");
        drop("-Djava\\.endorsed\\.dirs=.*", "-Djava.endorsed.dirs", 0, 0, 9, "endorsed standards override removed");
        drop("-Djava\\.ext\\.dirs=.*", "-Djava.ext.dirs", 0, 0, 9, "extension mechanism removed");
        drop("-Xbootclasspath/p:.*", "-Xbootclasspath/p", 0, 0, 9, "use --patch-module instead");
        drop("-Xincgc", "-Xincgc", 8, 0, 9, "incremental CMS was removed");
        drop("--illegal-access=.*", "--illegal-access", 16, 17, 0, "strong encapsulation is always on");
        replace("-XX:[+]UseParallelOldGC", "-XX:+UseParallelOldGC", 14, 0, 17, "-XX:+UseParallelGC",
                "UseParallelOldGC was folded into UseParallelGC");
        drop("-XX:[+-]ZGenerational", "-XX:+ZGenerational", 23, 24, 0, "ZGC is always generational since Java 24");
        replace("-XX:MaxRAMFraction=.*", "-XX:MaxRAMFraction", 10, 0, 25, "-XX:MaxRAMPercentage=",
                "use MaxRAMPercentage");
        replace("-XX:InitialRAMFraction=.*", "-XX:InitialRAMFraction", 10, 0, 25, "-XX:InitialRAMPercentage=",
                "use InitialRAMPercentage");
        replace("-XX:MinRAMFraction=.*", "-XX:MinRAMFraction", 10, 0, 25, "-XX:MinRAMPercentage=",
                "use MinRAMPercentage");
        drop("-XX:[+-]UseCGroupMemoryLimitForHeap", "-XX:+UseCGroupMemoryLimitForHeap", 0, 0, 11,
                "container memory limits are detected automatically (UseContainerSupport)");
        drop("-Xverify:none", "-Xverify:none", 13, 0, 0, "bytecode verification can no longer be disabled safely");
        drop("-noverify", "-noverify", 13, 0, 0, "bytecode verification can no longer be disabled safely");
        drop("-XX:[+-]UseSplitVerifier", "-XX:+UseSplitVerifier", 0, 8, 9, "removed");
        drop("-XX:[+-]UseMembar", "-XX:+UseMembar", 10, 0, 17, "removed");
        drop("-XX:[+-]UseLargePagesInMetaspace", "-XX:+UseLargePagesInMetaspace", 15, 0, 17, "removed");
        drop("-XX:[+-]UseAppCDS", "-XX:+UseAppCDS", 0, 11, 17, "application CDS is always available");
        drop("-XX:[+-]UseOptoBiasInlining", "-XX:+UseOptoBiasInlining", 15, 0, 21, "removed with biased locking");
        drop("-XX:[+-]UseRTMLocking", "-XX:+UseRTMLocking", 23, 0, 25, "RTM locking was removed");
        drop("-XX:[+-]UseLWPSynchronization", "-XX:+UseLWPSynchronization", 0, 0, 17, "removed");
        drop("-XX:[+-]UseVMInterruptibleIO", "-XX:+UseVMInterruptibleIO", 0, 8, 9, "removed");
        drop("-XX:[+-]UseStringCache", "-XX:+UseStringCache", 0, 8, 9, "removed");
        drop("-XX:[+-]ScavengeBeforeFullGC", "-XX:+ScavengeBeforeFullGC", 0, 0, 25, "removed");
        drop("-XX:[+-]UseAdaptiveGCBoundary", "-XX:+UseAdaptiveGCBoundary", 15, 0, 17, "removed");
        replace("-XX:[+]TraceClassLoading", "-XX:+TraceClassLoading", 9, 0, 17, "-Xlog:class+load=info",
                "unified logging");
        replace("-XX:[+]TraceClassUnloading", "-XX:+TraceClassUnloading", 9, 0, 17, "-Xlog:class+unload=info",
                "unified logging");
        replace("-XX:[+]PrintSafepointStatistics", "-XX:+PrintSafepointStatistics", 11, 0, 17,
                "-Xlog:safepoint+stats", "unified logging");
        drop("-XX:PrintSafepointStatisticsCount=.*", "-XX:PrintSafepointStatisticsCount", 11, 0, 17, "removed");
        drop("-XX:ThreadPriorityPolicy=[2-9]\\d*", "-XX:ThreadPriorityPolicy", 0, 0, 11, "only 0 or 1 is valid");
        drop("-d64", "-d64", 9, 0, 10, "removed; the JVM is always 64-bit");
        drop("-d32", "-d32", 9, 0, 10, "removed");
        drop("-Djava\\.security\\.manager(=.*)?", "-Djava.security.manager", 17, 0, 24,
                "the SecurityManager is deprecated for removal and permanently disabled in Java 24");
    }

    private JvmFlags() {
    }

    /** The flag definition matching an option, or null. */
    public static Flag match(String option) {
        for (Flag f : FLAGS) {
            if (f.pattern.matcher(option).matches()) {
                return f;
            }
        }
        return null;
    }

    public static List<Flag> all() {
        return FLAGS;
    }
}

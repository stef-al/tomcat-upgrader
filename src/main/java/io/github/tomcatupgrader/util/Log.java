package io.github.tomcatupgrader.util;

import java.io.PrintStream;

/** Minimal console logger. */
public final class Log {

    private static boolean quiet;
    private static boolean verbose;
    /** Strong reference so the level set below is not lost when the logger is garbage collected. */
    private static final java.util.logging.Logger MIGRATION_TOOL_LOG =
            java.util.logging.Logger.getLogger("org.apache.tomcat.jakartaee");
    private static PrintStream out = System.out;
    private static PrintStream err = System.err;

    private Log() {
    }

    public static void configure(boolean q, boolean v) {
        quiet = q;
        verbose = v;
        // The bundled migration tool logs every conversion through java.util.logging; keep that for --verbose.
        MIGRATION_TOOL_LOG.setLevel(v ? java.util.logging.Level.INFO : java.util.logging.Level.WARNING);
    }

    public static void redirect(PrintStream o, PrintStream e) {
        out = o;
        err = e;
    }

    public static boolean isVerbose() {
        return verbose;
    }

    public static void info(String fmt, Object... args) {
        if (!quiet) {
            out.println(args.length == 0 ? fmt : String.format(fmt, args));
        }
    }

    public static void step(String fmt, Object... args) {
        if (!quiet) {
            out.println("==> " + (args.length == 0 ? fmt : String.format(fmt, args)));
        }
    }

    public static void debug(String fmt, Object... args) {
        if (verbose && !quiet) {
            out.println("    " + (args.length == 0 ? fmt : String.format(fmt, args)));
        }
    }

    public static void warn(String fmt, Object... args) {
        err.println("WARN: " + (args.length == 0 ? fmt : String.format(fmt, args)));
    }

    public static void error(String fmt, Object... args) {
        err.println("ERROR: " + (args.length == 0 ? fmt : String.format(fmt, args)));
    }
}

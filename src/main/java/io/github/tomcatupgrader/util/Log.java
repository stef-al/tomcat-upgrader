package io.github.tomcatupgrader.util;

import java.io.PrintStream;

/** Minimal console logger. */
public final class Log {

    private static boolean quiet;
    private static boolean verbose;
    private static PrintStream out = System.out;
    private static PrintStream err = System.err;

    private Log() {
    }

    public static void configure(boolean q, boolean v) {
        quiet = q;
        verbose = v;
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

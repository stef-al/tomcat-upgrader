package io.github.tomcatupgrader.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Runs external processes with a timeout and captures their combined output. */
public final class Proc {

    private Proc() {
    }

    public static final class Result {
        public final int exitCode;
        public final String output;
        public final boolean timedOut;

        Result(int exitCode, String output, boolean timedOut) {
            this.exitCode = exitCode;
            this.output = output;
            this.timedOut = timedOut;
        }

        public boolean ok() {
            return exitCode == 0 && !timedOut;
        }
    }

    /** Variables inherited from this tool's environment that would distort probes of another JVM. */
    private static final String[] JVM_ENV_NOISE = {"_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS"};

    public static Result run(List<String> cmd, Path dir, Map<String, String> env, int timeoutSeconds)
            throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        if (dir != null) {
            pb.directory(dir.toFile());
        }
        for (String n : JVM_ENV_NOISE) {
            pb.environment().remove(n);
        }
        if (env != null) {
            for (Map.Entry<String, String> e : env.entrySet()) {
                if (e.getValue() == null) {
                    pb.environment().remove(e.getKey());
                } else {
                    pb.environment().put(e.getKey(), e.getValue());
                }
            }
        }
        Process p = pb.start();
        p.getOutputStream().close();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        Thread pump = new Thread(() -> copy(p.getInputStream(), buf), "proc-output");
        pump.setDaemon(true);
        pump.start();
        boolean done;
        try {
            done = p.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!done) {
                p.destroy();
                if (!p.waitFor(5, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            }
            pump.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
            done = false;
        }
        String out;
        synchronized (buf) {
            out = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
        return new Result(done ? p.exitValue() : -1, out, !done);
    }

    private static void copy(InputStream in, ByteArrayOutputStream out) {
        byte[] b = new byte[8192];
        try {
            int n;
            while ((n = in.read(b)) > 0) {
                synchronized (out) {
                    out.write(b, 0, n);
                }
            }
        } catch (IOException e) {
            // process ended
        }
    }
}

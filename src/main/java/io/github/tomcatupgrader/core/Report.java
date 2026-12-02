package io.github.tomcatupgrader.core;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Everything a run produces that ends up in the migration report. */
public final class Report {

    /** Summary of one deployed web application. */
    public static final class AppSummary {
        public String name;
        public String path;
        public String contextPath;
        public String kind;
        public String namespace;
        public String action;
        public String output;
        public String springBootVersion;
        public String embeddedTomcatVersion;
        public final List<String> frameworks = new ArrayList<>();
        public int removedApiUses;
        public int internalApiUses;
        public String risk;
        /** The vendor product, when the application is a recognized OpenText product. */
        public String product;
    }

    private final String command;
    private final boolean dryRun;
    private final ZonedDateTime started = ZonedDateTime.now();
    private final Map<String, String> metadata = new LinkedHashMap<>();
    private final List<Finding> findings = new ArrayList<>();
    private final List<AppSummary> apps = new ArrayList<>();
    private final List<String> filesWritten = new ArrayList<>();
    private final List<String> steps = new ArrayList<>();
    private final List<String> nextSteps = new ArrayList<>();

    public Report(String command) {
        this(command, false);
    }

    public Report(String command, boolean dryRun) {
        this.command = command;
        this.dryRun = dryRun;
    }

    public boolean dryRun() {
        return dryRun;
    }

    public String command() {
        return command;
    }

    public ZonedDateTime started() {
        return started;
    }

    public void meta(String key, Object value) {
        if (value != null) {
            metadata.put(key, String.valueOf(value));
        }
    }

    public Map<String, String> metadata() {
        return Collections.unmodifiableMap(metadata);
    }

    public void add(Finding f) {
        findings.add(f);
    }

    public List<Finding> findings() {
        return Collections.unmodifiableList(findings);
    }

    public void addApp(AppSummary a) {
        apps.add(a);
    }

    public List<AppSummary> apps() {
        return Collections.unmodifiableList(apps);
    }

    public void fileWritten(String path) {
        if (!filesWritten.contains(path)) {
            filesWritten.add(path);
        }
    }

    public List<String> filesWritten() {
        return Collections.unmodifiableList(filesWritten);
    }

    public void step(String s) {
        steps.add(s);
    }

    public List<String> steps() {
        return Collections.unmodifiableList(steps);
    }

    public void nextStep(String s) {
        if (!nextSteps.contains(s)) {
            nextSteps.add(s);
        }
    }

    public List<String> nextSteps() {
        return Collections.unmodifiableList(nextSteps);
    }

    public long count(Finding.Severity s, boolean fixed) {
        return findings.stream().filter(f -> f.severity() == s && f.fixed() == fixed).count();
    }

    public long countFixed() {
        return findings.stream().filter(Finding::fixed).count();
    }

    /** Errors that were not fixed automatically. */
    public long openErrors() {
        return findings.stream().filter(f -> f.severity() == Finding.Severity.ERROR && !f.fixed()).count();
    }

    public long openWarnings() {
        return findings.stream().filter(f -> f.severity() == Finding.Severity.WARNING && !f.fixed()).count();
    }

    /** Warnings, whether the tool already changed something or not: each needs a person to look at it. */
    public long toReview() {
        return findings.stream().filter(f -> f.severity() == Finding.Severity.WARNING).count();
    }
}

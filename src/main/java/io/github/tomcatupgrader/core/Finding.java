package io.github.tomcatupgrader.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A single observation made during analysis or migration. */
public final class Finding {

    public enum Severity {
        /** Breaks startup or the application unless resolved. */
        ERROR,
        /** Behaviour change or something a human should review. */
        WARNING,
        /** Informational. */
        INFO
    }

    public enum Category {
        SECURITY, JAVA, CONFIG, SCRIPT, JVM, LIBRARY, APPLICATION, VENDOR, SOURCE, SPRING_BOOT, CONTAINER, SERVICE,
        VERIFY, GENERAL
    }

    private final String ruleId;
    private final Severity severity;
    private final Category category;
    private final String file;
    private final int line;
    private final String location;
    private final String message;
    private final String detail;
    private final boolean fixed;
    private final List<String> references;

    private Finding(Builder b) {
        this.ruleId = b.ruleId;
        this.severity = b.severity;
        this.category = b.category;
        this.file = b.file;
        this.line = b.line;
        this.location = b.location;
        this.message = b.message;
        this.detail = b.detail;
        this.fixed = b.fixed;
        this.references = Collections.unmodifiableList(new ArrayList<>(b.references));
    }

    public static Builder builder(String ruleId, Severity severity, Category category) {
        return new Builder(ruleId, severity, category);
    }

    public String ruleId() {
        return ruleId;
    }

    public Severity severity() {
        return severity;
    }

    public Category category() {
        return category;
    }

    public String file() {
        return file;
    }

    public int line() {
        return line;
    }

    public String location() {
        return location;
    }

    public String message() {
        return message;
    }

    public String detail() {
        return detail;
    }

    /** Whether the tool applied a change that resolves the finding. */
    public boolean fixed() {
        return fixed;
    }

    public List<String> references() {
        return references;
    }

    /** Whether a person still has to act on this finding. */
    public boolean needsAction() {
        return !fixed && severity != Severity.INFO;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(severity).append(fixed ? "/FIXED" : "").append("] ").append(ruleId).append(": ")
                .append(message);
        if (file != null) {
            sb.append(" (").append(file);
            if (line > 0) {
                sb.append(':').append(line);
            }
            sb.append(')');
        }
        return sb.toString();
    }

    public static final class Builder {
        private final String ruleId;
        private final Severity severity;
        private final Category category;
        private String file;
        private int line;
        private String location;
        private String message = "";
        private String detail;
        private boolean fixed;
        private final List<String> references = new ArrayList<>();

        private Builder(String ruleId, Severity severity, Category category) {
            this.ruleId = ruleId;
            this.severity = severity;
            this.category = category;
        }

        public Builder file(String f) {
            this.file = f;
            return this;
        }

        public Builder line(int l) {
            this.line = l;
            return this;
        }

        public Builder location(String l) {
            this.location = l;
            return this;
        }

        public Builder message(String m) {
            this.message = m;
            return this;
        }

        public Builder detail(String d) {
            this.detail = d;
            return this;
        }

        public Builder fixed(boolean f) {
            this.fixed = f;
            return this;
        }

        public Builder reference(String url) {
            if (url != null && !url.isEmpty() && !references.contains(url)) {
                references.add(url);
            }
            return this;
        }

        public Builder references(List<String> urls) {
            for (String u : urls) {
                reference(u);
            }
            return this;
        }

        public Finding build() {
            return new Finding(this);
        }
    }
}

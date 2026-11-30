package io.github.tomcatupgrader.rules;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.github.tomcatupgrader.core.Finding;
import io.github.tomcatupgrader.core.Since;

/** Metadata of one migration rule: what changed, when, and where it is documented. */
public final class Rule {

    private final String id;
    private final String title;
    private final Finding.Category category;
    private final Since since;
    private final String description;
    private final List<String> references;

    Rule(String id, String title, Finding.Category category, Since since, String description, String... refs) {
        this.id = id;
        this.title = title;
        this.category = category;
        this.since = since;
        this.description = description;
        this.references = Collections.unmodifiableList(Arrays.asList(refs));
    }

    public String id() {
        return id;
    }

    public String title() {
        return title;
    }

    public Finding.Category category() {
        return category;
    }

    /** Versions from which the underlying change is in effect, or null when it depends on the input. */
    public Since since() {
        return since;
    }

    public String description() {
        return description;
    }

    public List<String> references() {
        return references;
    }

    /** Starts a finding for this rule with its category and references filled in. */
    public Finding.Builder finding(Finding.Severity severity) {
        return Finding.builder(id, severity, category).references(references);
    }
}

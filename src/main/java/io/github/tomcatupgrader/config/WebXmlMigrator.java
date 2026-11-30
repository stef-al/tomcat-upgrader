package io.github.tomcatupgrader.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import io.github.tomcatupgrader.bytecode.Namespaces;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.xml.XmlDocument;
import io.github.tomcatupgrader.xml.XmlElement;

/**
 * Handles deployment descriptors: a keyed three-way merge for {@code conf/web.xml} (servlets, init-params, MIME
 * mappings, welcome files, session settings...) and version rules for any web.xml.
 */
public final class WebXmlMigrator {

    private final MigrationContext ctx;
    private String file;

    public WebXmlMigrator(MigrationContext ctx) {
        this.ctx = ctx;
    }

    // ------------------------------------------------------------------ keys

    static String key(XmlElement e) {
        switch (e.localName()) {
            case "servlet":
                return "servlet:" + e.childText("servlet-name");
            case "servlet-mapping":
                return "servlet-mapping:" + e.childText("servlet-name") + ":" + texts(e, "url-pattern");
            case "filter":
                return "filter:" + e.childText("filter-name");
            case "filter-mapping":
                return "filter-mapping:" + e.childText("filter-name") + ":" + texts(e, "url-pattern") + ":"
                        + texts(e, "servlet-name") + ":" + texts(e, "dispatcher");
            case "mime-mapping":
                return "mime-mapping:" + String.valueOf(e.childText("extension")).toLowerCase();
            case "listener":
                return "listener:" + e.childText("listener-class");
            case "context-param":
                return "context-param:" + e.childText("param-name");
            case "error-page": {
                String c = e.childText("error-code");
                String t = e.childText("exception-type");
                return "error-page:" + (c != null ? c : t != null ? t : "default");
            }
            case "welcome-file-list":
            case "session-config":
            case "request-character-encoding":
            case "response-character-encoding":
            case "jsp-config":
            case "login-config":
            case "locale-encoding-mapping-list":
            case "deny-uncovered-http-methods":
            case "display-name":
            case "description":
            case "absolute-ordering":
            case "distributable":
                return e.localName();
            default:
                return e.localName() + ":" + normalized(e).hashCode();
        }
    }

    private static String texts(XmlElement e, String child) {
        Set<String> s = new TreeSet<>();
        for (XmlElement c : e.children(child)) {
            s.add(c.text().trim());
        }
        return String.join(",", s);
    }

    /** Whitespace-insensitive content used to compare elements. */
    static String normalized(XmlElement e) {
        return e.sourceText().replaceAll("<!--.*?-->", "").replaceAll("\\s+", " ").replaceAll("> <", "><").trim();
    }

    private static Map<String, XmlElement> index(XmlDocument d) {
        Map<String, XmlElement> m = new LinkedHashMap<>();
        for (XmlElement e : d.root().children()) {
            m.putIfAbsent(key(e), e);
        }
        return m;
    }

    private static Map<String, XmlElement> params(XmlElement servletOrFilter) {
        Map<String, XmlElement> m = new LinkedHashMap<>();
        for (XmlElement p : servletOrFilter.children("init-param")) {
            m.put(p.childText("param-name"), p);
        }
        return m;
    }

    private static String paramValue(XmlElement p) {
        return p == null ? null : p.childText("param-value");
    }

    private String convert(String text) {
        return ctx.toJakarta() ? Namespaces.toJakarta(text) : text;
    }

    // ------------------------------------------------------------------ conf/web.xml merge

    public String mergeConfWebXml(String base, String mine, String theirs, String fileLabel) {
        this.file = fileLabel;
        XmlDocument b = XmlDocument.parse(base != null ? base : theirs);
        XmlDocument m = XmlDocument.parse(mine);
        XmlDocument t = XmlDocument.parse(theirs).keepRemovedAsComments(ctx.options.keepRemovedAsComments);
        if (base == null) {
            ctx.add(Rules.CONF_MERGE.finding(Severity.WARNING).file(fileLabel).message("Stock web.xml of the source "
                    + "version is unknown; elements that differ from the new default are treated as your changes")
                    .build());
        }
        Map<String, XmlElement> bi = index(b);
        Map<String, XmlElement> mi = index(m);
        Map<String, XmlElement> ti = index(t);
        Set<String> keys = new LinkedHashSet<>(bi.keySet());
        keys.addAll(mi.keySet());
        List<String> changes = new ArrayList<>();
        for (String k : keys) {
            XmlElement be = bi.get(k);
            XmlElement me = mi.get(k);
            XmlElement te = ti.get(k);
            if (be != null && me != null && normalized(be).equals(normalized(me))) {
                continue;
            }
            if (me == null) {
                if (te != null && be != null) {
                    t.remove(te, "removed in your previous conf/web.xml");
                    changes.add("removed " + k);
                }
                continue;
            }
            if (te != null && normalized(te).equals(normalized(me))) {
                continue;
            }
            if (be != null && te != null && (k.startsWith("servlet:") || k.startsWith("filter:"))) {
                mergeComponent(t, be, me, te, changes);
                continue;
            }
            String xml = convert(XmlDocument.dedentedSource(me));
            if (te != null) {
                t.replace(te, xml);
                changes.add("kept your " + k);
            } else {
                insert(t, me.localName(), xml);
                changes.add("added " + k);
            }
        }
        if (!changes.isEmpty()) {
            ctx.add(Rules.CONF_MERGE.finding(Severity.INFO).file(fileLabel).fixed(true)
                    .message("Re-applied " + changes.size() + " customization(s) of conf/web.xml to the "
                            + ctx.targetVersion + " default").detail(String.join("\n", changes)).build());
        }
        return t.render();
    }

    private void mergeComponent(XmlDocument t, XmlElement be, XmlElement me, XmlElement te, List<String> changes) {
        String name = key(me);
        Map<String, XmlElement> bp = params(be);
        Map<String, XmlElement> mp = params(me);
        Map<String, XmlElement> tp = params(te);
        Set<String> names = new LinkedHashSet<>(bp.keySet());
        names.addAll(mp.keySet());
        for (String n : names) {
            String bv = paramValue(bp.get(n));
            String mv = paramValue(mp.get(n));
            if (Objects.equals(bv, mv)) {
                continue;
            }
            XmlElement tParam = tp.get(n);
            if (mv == null) {
                if (tParam != null) {
                    t.remove(tParam, "init-param removed in your previous conf/web.xml");
                    changes.add(name + ": removed init-param " + n);
                }
            } else if (tParam != null) {
                XmlElement pv = tParam.child("param-value");
                if (pv != null && !mv.equals(paramValue(tParam))) {
                    t.setText(pv, mv);
                }
                changes.add(name + ": " + n + "=" + mv);
            } else {
                addInitParam(t, te, n, mv);
                changes.add(name + ": " + n + "=" + mv);
            }
        }
        for (String child : new String[] {"servlet-class", "filter-class", "jsp-file", "load-on-startup",
            "async-supported", "enabled"}) {
            String bv = be.childText(child);
            String mv = me.childText(child);
            if (Objects.equals(bv, mv) || mv == null) {
                continue;
            }
            XmlElement tc = te.child(child);
            if (tc != null) {
                t.setText(tc, convert(mv));
            } else {
                List<XmlElement> ps = te.children("init-param");
                String xml = "<" + child + ">" + XmlDocument.escapeText(convert(mv)) + "</" + child + ">";
                if (!ps.isEmpty()) {
                    t.insertAfter(ps.get(ps.size() - 1), xml);
                } else {
                    t.appendChild(te, xml);
                }
            }
            changes.add(name + ": " + child + "=" + mv);
        }
        for (String child : new String[] {"multipart-config", "run-as", "security-role-ref"}) {
            XmlElement bc = be.child(child);
            XmlElement mc = me.child(child);
            String bn = bc == null ? "" : normalized(bc);
            String mn = mc == null ? "" : normalized(mc);
            if (bn.equals(mn)) {
                continue;
            }
            XmlElement tc = te.child(child);
            if (mc == null) {
                if (tc != null) {
                    t.remove(tc, child + " removed in your previous configuration");
                }
            } else if (tc != null) {
                t.replace(tc, convert(XmlDocument.dedentedSource(mc)));
            } else {
                t.appendChild(te, convert(XmlDocument.dedentedSource(mc)));
            }
            changes.add(name + ": " + child);
        }
    }

    private void addInitParam(XmlDocument t, XmlElement component, String n, String v) {
        String xml = "<init-param>\n\t<param-name>" + XmlDocument.escapeText(n) + "</param-name>\n\t<param-value>"
                + XmlDocument.escapeText(v) + "</param-value>\n</init-param>";
        List<XmlElement> ps = component.children("init-param");
        if (!ps.isEmpty()) {
            t.insertAfter(ps.get(ps.size() - 1), xml);
            return;
        }
        XmlElement cls = component.child("servlet-class");
        if (cls == null) {
            cls = component.child("filter-class");
        }
        if (cls == null) {
            cls = component.child("jsp-file");
        }
        if (cls != null) {
            t.insertAfter(cls, xml);
        } else {
            t.appendChild(component, xml);
        }
    }

    private static void insert(XmlDocument t, String localName, String xml) {
        List<XmlElement> same = t.root().children(localName);
        if (!same.isEmpty()) {
            t.insertAfter(same.get(same.size() - 1), xml);
            return;
        }
        XmlElement welcome = t.root().child("welcome-file-list");
        if (welcome != null) {
            t.insertBefore(welcome, xml);
        } else {
            t.appendChild(t.root(), xml);
        }
    }

    // ------------------------------------------------------------------ rules for any web.xml

    /** Applies version rules to a web.xml. {@code confWebXml} enables the server-wide settings (Jasper options). */
    public String applyRules(String text, String fileLabel, boolean confWebXml) {
        this.file = fileLabel;
        XmlDocument d;
        try {
            d = XmlDocument.parse(text).keepRemovedAsComments(ctx.options.keepRemovedAsComments);
        } catch (RuntimeException e) {
            ctx.add(Rules.CONF_MERGE.finding(Severity.ERROR).file(fileLabel)
                    .message("Cannot parse " + fileLabel + ": " + e.getMessage()).build());
            return text;
        }
        XmlElement root = d.root();
        Set<String> removedFilters = new LinkedHashSet<>();
        for (XmlElement f : root.children("filter")) {
            String cls = f.childText("filter-class");
            if (cls == null) {
                continue;
            }
            if (cls.equals("org.apache.catalina.filters.FailedRequestFilter")
                    && ctx.inTarget(Rules.FAILED_REQUEST_FILTER.since())) {
                d.remove(f, "FailedRequestFilter was removed in Tomcat 11; parameter errors now raise exceptions");
                removedFilters.add(f.childText("filter-name"));
                finding(Rules.FAILED_REQUEST_FILTER, f, "Removed FailedRequestFilter and its mappings", true);
            } else if (cls.equals("org.apache.catalina.filters.WebdavFixFilter")
                    && ctx.inTarget(Rules.WEBDAV_FIX_FILTER.since())) {
                d.remove(f, "WebdavFixFilter was removed in Tomcat 11");
                removedFilters.add(f.childText("filter-name"));
                finding(Rules.WEBDAV_FIX_FILTER, f, "Removed WebdavFixFilter and its mappings", true);
            } else if (cls.equals("org.apache.catalina.filters.HttpHeaderSecurityFilter")
                    && ctx.inTarget(Rules.XSS_PROTECTION.since())) {
                XmlElement p = params(f).get("xssProtectionEnabled");
                if (p != null) {
                    d.remove(p, "xssProtectionEnabled was removed in Tomcat 11");
                    finding(Rules.XSS_PROTECTION, p, "Removed init-param xssProtectionEnabled", true);
                }
            }
        }
        for (XmlElement fm : root.children("filter-mapping")) {
            if (removedFilters.contains(fm.childText("filter-name"))) {
                d.remove(fm, "mapping of a removed filter");
            }
        }
        for (XmlElement s : root.children("servlet")) {
            String cls = s.childText("servlet-class");
            if ("org.apache.jasper.servlet.JspServlet".equals(cls)) {
                jspServlet(d, s, confWebXml);
            }
        }
        if (confWebXml) {
            for (MigrationContext.PendingAttribute p : ctx.pendingAttributes) {
                if (!p.element.equals("ContextParam")) {
                    continue;
                }
                boolean exists = false;
                for (XmlElement cp : root.children("context-param")) {
                    if (p.attribute.equals(cp.childText("param-name"))) {
                        exists = true;
                    }
                }
                if (!exists) {
                    String xml = "<context-param>\n\t<param-name>" + p.attribute + "</param-name>\n\t<param-value>"
                            + XmlDocument.escapeText(p.value) + "</param-value>\n</context-param>";
                    List<XmlElement> servlets = root.children("servlet");
                    if (!servlets.isEmpty()) {
                        d.insertBefore(servlets.get(0), xml);
                    } else {
                        d.prependChild(root, xml);
                    }
                }
            }
        }
        for (XmlElement sr : root.descendants("service-ref")) {
            if (ctx.inTarget(Rules.JAXRPC.since())) {
                finding(Rules.JAXRPC, sr, "service-ref " + sr.childText("service-ref-name") + " relies on JAX-RPC "
                        + "support, which Tomcat 11 removed", false);
            }
        }
        if (ctx.toJakarta()) {
            for (XmlElement e : root.descendants(null)) {
                if (e.children().isEmpty() && (e.localName().endsWith("-class") || e.is("type")
                        || e.localName().endsWith("-type") || e.is("res-type") || e.is("service-interface"))) {
                    String v = e.text().trim();
                    if (Namespaces.usesJavax(v, Namespaces.TOMCAT)) {
                        d.setText(e, Namespaces.toJakarta(v));
                        finding(Rules.JAKARTA_IN_CONFIG, e, e.localName() + " " + v + " changed to "
                                + Namespaces.toJakarta(v), true);
                    }
                }
            }
        }
        String out = d.render();
        String wf = XmlDocument.checkWellFormed(out);
        if (wf != null) {
            ctx.add(Rules.CONF_MERGE.finding(Severity.ERROR).file(fileLabel).message("Internal error: migrated "
                    + fileLabel + " is not well-formed (" + wf + "); the original was kept").build());
            return text;
        }
        return out;
    }

    private void jspServlet(XmlDocument d, XmlElement s, boolean confWebXml) {
        Map<String, XmlElement> ps = params(s);
        XmlElement ie = ps.get("ieClassId");
        if (ie != null && ctx.inTarget(io.github.tomcatupgrader.core.Since.of("10.1.0-M1"))) {
            d.remove(ie, "ieClassId was removed with jsp:plugin support");
            finding(Rules.JASPER_OPTIONS, ie, "Removed JspServlet init-param ieClassId (jsp:plugin is a no-op)", true);
        }
        if (!confWebXml) {
            return;
        }
        for (MigrationContext.PendingAttribute p : ctx.pendingAttributes) {
            if (p.element.equals("JspServlet") && !ps.containsKey(p.attribute)) {
                addInitParam(d, s, p.attribute, p.value);
            }
        }
    }

    private void finding(io.github.tomcatupgrader.rules.Rule r, XmlElement e, String msg, boolean fixed) {
        ctx.add(r.finding(fixed ? Severity.WARNING : Severity.ERROR).file(file).line(e.line()).message(msg)
                .fixed(fixed).build());
    }
}

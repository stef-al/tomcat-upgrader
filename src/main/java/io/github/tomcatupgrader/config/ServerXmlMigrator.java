package io.github.tomcatupgrader.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.tomcatupgrader.bytecode.Namespaces;
import io.github.tomcatupgrader.core.Finding;
import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.Since;
import io.github.tomcatupgrader.rules.KnowledgeBase;
import io.github.tomcatupgrader.rules.Rule;
import io.github.tomcatupgrader.rules.Rules;
import io.github.tomcatupgrader.xml.XmlDocument;
import io.github.tomcatupgrader.xml.XmlElement;

/**
 * Migrates server.xml, conf/context.xml, context descriptors (conf/[engine]/[host]/*.xml) and application
 * META-INF/context.xml files. Edits are made in place on the user's file so comments and layout survive.
 */
public final class ServerXmlMigrator {

    public enum Kind {
        /** conf/server.xml */
        SERVER,
        /** conf/context.xml - the global default context */
        GLOBAL_CONTEXT,
        /** conf/[engine]/[host]/app.xml or META-INF/context.xml */
        CONTEXT
    }

    static final String HTTP_APR = "org.apache.coyote.http11.Http11AprProtocol";
    static final String AJP_APR = "org.apache.coyote.ajp.AjpAprProtocol";
    static final String HTTP_NIO = "org.apache.coyote.http11.Http11NioProtocol";
    static final String AJP_NIO = "org.apache.coyote.ajp.AjpNioProtocol";

    /** Legacy Connector attribute -> SSLHostConfig attribute. */
    static final Map<String, String> SSL_HOST_MAP = new LinkedHashMap<>();
    /** Legacy Connector (or SSLHostConfig) attribute -> Certificate attribute. */
    static final Map<String, String> SSL_CERT_MAP = new LinkedHashMap<>();
    /** certificate* attributes that 9.0 accepted directly on SSLHostConfig. */
    static final String[] HOSTCONFIG_CERT_ATTRS = {"certificateKeyPassword", "certificateKeyPasswordFile",
        "certificateKeyAlias", "certificateKeystoreFile", "certificateKeystorePassword",
        "certificateKeystorePasswordFile", "certificateKeystoreProvider", "certificateKeystoreType",
        "certificateChainFile", "certificateFile", "certificateKeyFile"};

    static {
        String[][] host = {{"sslEnabledProtocols", "protocols"}, {"SSLProtocol", "protocols"},
            {"algorithm", "keyManagerAlgorithm"}, {"clientAuth", "certificateVerification"},
            {"SSLVerifyClient", "certificateVerification"}, {"trustMaxCertLength", "certificateVerificationDepth"},
            {"SSLVerifyDepth", "certificateVerificationDepth"}, {"useServerCipherSuitesOrder", "honorCipherOrder"},
            {"SSLHonorCipherOrder", "honorCipherOrder"}, {"ciphers", "ciphers"}, {"SSLCipherSuite", "ciphers"},
            {"crlFile", "certificateRevocationListFile"}, {"SSLCARevocationFile", "certificateRevocationListFile"},
            {"SSLCARevocationPath", "certificateRevocationListPath"}, {"truststoreAlgorithm", "truststoreAlgorithm"},
            {"truststoreFile", "truststoreFile"}, {"truststorePass", "truststorePassword"},
            {"truststoreType", "truststoreType"}, {"truststoreProvider", "truststoreProvider"},
            {"sslProtocol", "sslProtocol"}, {"sessionCacheSize", "sessionCacheSize"},
            {"sessionTimeout", "sessionTimeout"}, {"SSLCACertificatePath", "caCertificatePath"},
            {"SSLCACertificateFile", "caCertificateFile"}, {"SSLDisableCompression", "disableCompression"},
            {"SSLDisableSessionTickets", "disableSessionTickets"}, {"trustManagerClassName", "trustManagerClassName"}};
        for (String[] p : host) {
            SSL_HOST_MAP.put(p[0], p[1]);
        }
        String[][] cert = {{"keystoreFile", "certificateKeystoreFile"}, {"keystorePass", "certificateKeystorePassword"},
            {"keystorePassFile", "certificateKeystorePasswordFile"}, {"keyPass", "certificateKeyPassword"},
            {"keyPassFile", "certificateKeyPasswordFile"}, {"keystoreType", "certificateKeystoreType"},
            {"keystoreProvider", "certificateKeystoreProvider"}, {"keyAlias", "certificateKeyAlias"},
            {"SSLCertificateFile", "certificateFile"}, {"SSLCertificateKeyFile", "certificateKeyFile"},
            {"SSLCertificateChainFile", "certificateChainFile"}, {"SSLPassword", "certificateKeyPassword"},
            {"SSLPasswordFile", "certificateKeyPasswordFile"}};
        for (String[] p : cert) {
            SSL_CERT_MAP.put(p[0], p[1]);
        }
    }

    /** HTTP/2 attributes that moved to the parent Connector (target name). */
    static final Map<String, String> HTTP2_MOVED = new LinkedHashMap<>();

    static {
        HTTP2_MOVED.put("allowedTrailerHeaders", "allowedTrailerHeaders");
        HTTP2_MOVED.put("compressibleMimeType", "compressibleMimeType");
        HTTP2_MOVED.put("compression", "compression");
        HTTP2_MOVED.put("compressionMinSize", "compressionMinSize");
        HTTP2_MOVED.put("maxHeaderSize", "maxHttpRequestHeaderSize");
        HTTP2_MOVED.put("maxTrailerSize", "maxTrailerSize");
        HTTP2_MOVED.put("noCompressionUserAgents", "noCompressionUserAgents");
        HTTP2_MOVED.put("noCompressionStrongETag", null);
    }

    /** Explanations for attributes the generic check removes. Key: element local name + '#' + attribute. */
    static final Map<String, String[]> REMOVAL_REASONS = new LinkedHashMap<>();

    static {
        reason("Connector#pollerThreadCount", "C110", "The NIO connector uses a single poller thread (removed in 10.1).");
        reason("Connector#acceptorThreadCount", "C110", "A single acceptor thread is always used.");
        reason("Connector#socket.keyCache", "C110", "Removed in 10.1.");
        reason("Connector#noCompressionStrongETag", "C110", "Removed in 10.0.");
        reason("Connector#rejectIllegalHeaderName", "C110",
                "Removed in 10.0; requests with illegal header names are always rejected.");
        for (String a : new String[] {"pollTime", "deferAccept", "sendfileSize", "threadPriority", "ipv6v6only",
            "unixDomainSocketParentOwner", "unixDomainSocketParentPermissions"}) {
            harmless("Connector#" + a, "C101", "Setting of the removed APR/native connector; not used by NIO.");
        }
        for (String a : new String[] {"AWTThreadProtection", "forkJoinCommonPoolProtection", "gcDaemonProtection",
            "ldapPoolProtection", "tokenPollerProtection", "xmlParsingProtection", "appContextProtection",
            "java2DDisposerProtection", "securityPolicyProtection", "securityLoginConfigurationProtection",
            "urlCacheProtection"}) {
            harmless("Listener#" + a, "C116",
                    "JreMemoryLeakPreventionListener protection for a leak that no longer exists on Java 11+.");
        }
        harmless("Listener#useAprConnector", "C102", "Removed in 10.0; the protocol must be named explicitly.");
        reason("Manager#persistAuthenticationNotes", "C118", "Not available in Tomcat 10.1 and later.");
        harmless("Executor#prestartminSpareThreads", "C110", "Removed: all core threads are always started.");
        reason("Context#clearReferencesObjectStreamClassCaches", "C110", "Removed in Tomcat 11.");
        reason("Valve#trimCredentials", "C122", "Removed in 11 (RFC 7617); credentials are never trimmed.");
        for (String a : new String[] {"antiJARLocking", "allowLinking", "cachingAllowed", "cacheMaxSize", "cacheTTL",
            "cacheObjectMaxSize", "aliases", "resourceOnlyServlets"}) {
            if (!a.equals("resourceOnlyServlets")) {
                harmless("Context#" + a, "C110", "Not supported on Context since Tomcat 8.0 (already ignored by "
                        + "Tomcat 9); resource settings belong on a nested Resources element.");
            }
        }
        harmless("Loader#searchExternalFirst", "C110", "Removed in Tomcat 8.0 (already ignored by Tomcat 9).");
        harmless("Realm#digest", "C110", "Not supported since Tomcat 8.5 (already ignored); configure a nested "
                + "CredentialHandler if passwords are stored hashed.");
        harmless("Realm#digestEncoding", "C110", "Not supported since Tomcat 8.5 (already ignored); configure a nested "
                + "CredentialHandler.");
    }

    private static void reason(String key, String ruleId, String text) {
        REMOVAL_REASONS.put(key, new String[] {ruleId, text, ""});
    }

    /** A removal that cannot change behaviour (the attribute was already ignored or its feature is gone). */
    private static void harmless(String key, String ruleId, String text) {
        REMOVAL_REASONS.put(key, new String[] {ruleId, text, "harmless"});
    }

    private final MigrationContext ctx;
    private String file;
    private Kind kind;
    private int realmDsCounter;

    public ServerXmlMigrator(MigrationContext ctx) {
        this.ctx = ctx;
    }

    /** Migrates one file. Returns the new text, or the original text if the result would not be well-formed. */
    public String migrate(String text, String fileLabel, Kind fileKind) {
        this.file = fileLabel;
        this.kind = fileKind;
        XmlDocument doc;
        try {
            doc = XmlDocument.parse(text).keepRemovedAsComments(ctx.options.keepRemovedAsComments);
        } catch (RuntimeException e) {
            ctx.add(Rules.REMOVED_ATTRIBUTE.finding(Severity.ERROR).file(file)
                    .message("Cannot parse " + fileLabel + ": " + e.getMessage() + " - file copied unchanged").build());
            return text;
        }
        // Pass A: certificate attributes on SSLHostConfig, so later passes see Certificate elements.
        sslHostConfigCertificates(doc);
        doc = doc.reparse();
        // Pass B: structural changes.
        for (XmlElement e : doc.allElements()) {
            if (doc.isRemoved(e)) {
                continue;
            }
            switch (e.localName()) {
                case "Connector":
                    connector(doc, e);
                    break;
                case "Listener":
                    listener(doc, e);
                    break;
                case "Realm":
                    realm(doc, e);
                    break;
                case "Store":
                    store(doc, e);
                    break;
                case "Manager":
                    manager(doc, e);
                    break;
                case "CookieProcessor":
                    cookieProcessor(doc, e);
                    break;
                case "Valve":
                    valve(doc, e);
                    break;
                case "Loader":
                    loader(doc, e);
                    break;
                case "Context":
                    context(doc, e);
                    break;
                case "Engine":
                    engine(doc, e);
                    break;
                case "Cluster":
                    cluster(e);
                    break;
                case "Receiver":
                case "Sender":
                case "Transport":
                case "Interceptor":
                    tribes(doc, e);
                    break;
                case "Resource":
                case "ResourceLink":
                case "Environment":
                    resource(doc, e);
                    break;
                default:
                    break;
            }
            jakartaClassNames(doc, e);
            propertyDefaultSeparator(doc, e);
        }
        if (kind == Kind.GLOBAL_CONTEXT) {
            globalContextDefaults(doc);
        }
        doc = doc.reparse();
        // Pass C: generic checks against the target's documented attributes and classes.
        for (XmlElement e : doc.allElements()) {
            if (!doc.isRemoved(e)) {
                genericChecks(doc, e);
            }
        }
        String out = doc.render();
        String wf = XmlDocument.checkWellFormed(out);
        if (wf != null) {
            ctx.add(Rules.REMOVED_ATTRIBUTE.finding(Severity.ERROR).file(file)
                    .message("Internal error: migrated " + fileLabel + " is not well-formed (" + wf
                            + "); the original was kept. Please report this.").build());
            return text;
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private void finding(Rule rule, Severity sev, XmlElement e, String msg, boolean fixed, String detail) {
        Finding.Builder b = rule.finding(sev).file(file).message(msg).fixed(fixed).detail(detail);
        if (e != null) {
            b.line(e.line()).location(e.path());
        }
        ctx.add(b.build());
    }

    private String attr(XmlElement e, String name) {
        return ctx.resolve(e.attr(name));
    }

    private static String q(String v) {
        return XmlDocument.escapeAttr(v, '"');
    }

    private boolean isAjp(XmlElement connector) {
        String p = attr(connector, "protocol");
        return p != null && p.toUpperCase().contains("AJP");
    }

    // ------------------------------------------------------------------ SSL

    private void sslHostConfigCertificates(XmlDocument doc) {
        if (!ctx.inTarget(Rules.SSL_CERT_ON_HOSTCONFIG.since())) {
            return;
        }
        for (XmlElement h : doc.root().descendants("SSLHostConfig")) {
            Map<String, String> moved = new LinkedHashMap<>();
            for (String a : HOSTCONFIG_CERT_ATTRS) {
                if (h.hasAttr(a)) {
                    moved.put(a, h.attr(a));
                }
            }
            if (moved.isEmpty()) {
                continue;
            }
            List<XmlElement> certs = h.children("Certificate");
            XmlElement target = null;
            if (certs.size() == 1) {
                target = certs.get(0);
            } else if (certs.size() > 1) {
                for (XmlElement c : certs) {
                    String type = c.attr("type", "UNDEFINED");
                    if (type.equals("UNDEFINED")) {
                        target = c;
                    }
                }
                if (target == null) {
                    finding(Rules.SSL_CERT_ON_HOSTCONFIG, Severity.ERROR, h, "SSLHostConfig has certificate "
                            + "attributes " + moved.keySet() + " and several Certificate elements; move them to the "
                            + "right Certificate manually", false, null);
                    continue;
                }
            }
            for (String a : moved.keySet()) {
                doc.removeAttr(h, a);
            }
            if (target != null) {
                for (Map.Entry<String, String> m : moved.entrySet()) {
                    if (!target.hasAttr(m.getKey())) {
                        doc.setAttr(target, m.getKey(), m.getValue());
                    }
                }
            } else {
                doc.appendChild(h, openTag("Certificate", moved, 0) + " />");
            }
            finding(Rules.SSL_CERT_ON_HOSTCONFIG, Severity.WARNING, h, "Moved " + moved.keySet()
                    + " from SSLHostConfig to a nested Certificate element", true, null);
        }
    }

    /**
     * Start tag without its closing bracket. More than three attributes are put one per line, aligned under the first
     * one; {@code depth} is the nesting level inside the generated snippet (tabs become the document's indentation).
     */
    private static String openTag(String name, Map<String, String> m, int depth) {
        StringBuilder sb = new StringBuilder("<").append(name);
        boolean wrap = m.size() > 3;
        String cont = "\n" + "\t".repeat(depth) + " ".repeat(name.length() + 2);
        int i = 0;
        for (Map.Entry<String, String> e : m.entrySet()) {
            sb.append(wrap && i++ > 0 ? cont : " ").append(e.getKey()).append("=\"").append(q(e.getValue())).append('"');
        }
        return sb.toString();
    }

    private void legacySsl(XmlDocument doc, XmlElement c) {
        if (!ctx.inTarget(Rules.SSL_LEGACY.since())) {
            return;
        }
        Map<String, String> host = new LinkedHashMap<>();
        Map<String, String> cert = new LinkedHashMap<>();
        List<String> found = new ArrayList<>();
        for (String a : c.attributeNames()) {
            if (SSL_HOST_MAP.containsKey(a)) {
                String v = c.attr(a);
                if (a.equals("clientAuth") || a.equals("SSLVerifyClient")) {
                    v = normalizeVerification(v);
                }
                if (host.containsKey(SSL_HOST_MAP.get(a)) && !host.get(SSL_HOST_MAP.get(a)).equals(v)) {
                    finding(Rules.SSL_LEGACY, Severity.WARNING, c, "Both " + a + " and another attribute map to "
                            + SSL_HOST_MAP.get(a) + "; kept the first value", false, null);
                } else {
                    host.put(SSL_HOST_MAP.get(a), v);
                }
                found.add(a);
            } else if (SSL_CERT_MAP.containsKey(a)) {
                cert.putIfAbsent(SSL_CERT_MAP.get(a), c.attr(a));
                found.add(a);
            }
        }
        if (found.isEmpty()) {
            return;
        }
        String hostName = c.attr("defaultSSLHostConfigName", "_default_");
        XmlElement existing = null;
        for (XmlElement h : c.children("SSLHostConfig")) {
            if (h.attr("hostName", "_default_").equals(hostName)) {
                existing = h;
            }
        }
        for (String a : found) {
            doc.removeAttr(c, a);
        }
        StringBuilder detail = new StringBuilder();
        for (String a : found) {
            String to = SSL_HOST_MAP.containsKey(a) ? "SSLHostConfig@" + SSL_HOST_MAP.get(a)
                    : "Certificate@" + SSL_CERT_MAP.get(a);
            detail.append(a).append(" -> ").append(to).append('\n');
        }
        if (existing != null) {
            for (Map.Entry<String, String> m : host.entrySet()) {
                if (!existing.hasAttr(m.getKey())) {
                    doc.setAttr(existing, m.getKey(), m.getValue());
                }
            }
            List<XmlElement> certs = existing.children("Certificate");
            if (!cert.isEmpty()) {
                if (certs.size() == 1) {
                    for (Map.Entry<String, String> m : cert.entrySet()) {
                        if (!certs.get(0).hasAttr(m.getKey())) {
                            doc.setAttr(certs.get(0), m.getKey(), m.getValue());
                        }
                    }
                } else if (certs.isEmpty()) {
                    doc.appendChild(existing, openTag("Certificate", cert, 0) + " />");
                } else {
                    finding(Rules.SSL_LEGACY, Severity.ERROR, c, "Connector certificate attributes could not be "
                            + "assigned to one of several Certificate elements: " + cert.keySet(), false, null);
                }
            }
        } else {
            Map<String, String> hostAttrs = new LinkedHashMap<>();
            if (!hostName.equals("_default_")) {
                hostAttrs.put("hostName", hostName);
            }
            hostAttrs.putAll(host);
            String xml = openTag("SSLHostConfig", hostAttrs, 0) + ">\n\t" + openTag("Certificate", cert, 1) + " />\n"
                    + "</SSLHostConfig>";
            doc.appendChild(c, xml);
        }
        finding(Rules.SSL_LEGACY, Severity.WARNING, c, "Converted " + found.size()
                + " Connector-level SSL attribute(s) to SSLHostConfig/Certificate", true, detail.toString().trim());
    }

    private static String normalizeVerification(String v) {
        if (v == null) {
            return null;
        }
        switch (v.trim().toLowerCase()) {
            case "true":
            case "yes":
            case "require":
                return "required";
            case "false":
            case "no":
                return "none";
            case "want":
            case "optional":
                return "optional";
            default:
                return v;
        }
    }

    // ------------------------------------------------------------------ Connector

    private void connector(XmlDocument doc, XmlElement c) {
        String protocol = attr(c, "protocol");
        if (protocol != null && ctx.inTarget(Rules.APR_CONNECTOR.since())
                && (protocol.equals(HTTP_APR) || protocol.equals(AJP_APR))) {
            String nio = protocol.equals(HTTP_APR) ? HTTP_NIO : AJP_NIO;
            doc.setAttr(c, "protocol", nio);
            finding(Rules.APR_CONNECTOR, Severity.WARNING, c, "Replaced " + protocol + " with " + nio
                    + "; TLS is provided by JSSE, or by OpenSSL when the AprLifecycleListener loads Tomcat Native",
                    true, null);
        }
        legacySsl(doc, c);
        upgradeProtocols(doc, c);
        boolean ajp = isAjp(c);
        if (ajp) {
            ajp(doc, c);
        } else {
            headerValidation(doc, c);
        }
        if (!c.hasAttr("maxParameterCount") && ctx.crossed(Rules.MAX_PARAMETER_COUNT.since())) {
            if (ctx.options.preserveBehavior) {
                doc.setAttr(c, "maxParameterCount", "10000");
                finding(Rules.MAX_PARAMETER_COUNT, Severity.WARNING, c, "Pinned maxParameterCount=\"10000\" to keep "
                        + "the old limit (--preserve-behavior)", true, null);
            } else {
                finding(Rules.MAX_PARAMETER_COUNT, Severity.WARNING, c, "maxParameterCount now defaults to 1000 "
                        + "(was 10000); requests with more parameters or multipart parts are rejected. Set "
                        + "maxParameterCount on this Connector if forms need more", false, null);
            }
        }
        for (MigrationContext.PendingAttribute p : ctx.pendingAttributes) {
            if (p.element.equals("Connector") && kind == Kind.SERVER) {
                applyPending(doc, c, p);
            }
        }
        patchReleaseChanges(doc, c);
    }

    /** Behaviour changes made within release lines (they matter for minor and major upgrades alike). */
    private void patchReleaseChanges(XmlDocument doc, XmlElement c) {
        if (ctx.crossed(Rules.PART_LIMITS.since()) && !c.hasAttr("maxPartCount")) {
            boolean fifty = Since.of("9.0.107", "10.1.43", "11.0.9").in(ctx.targetVersion);
            finding(Rules.PART_LIMITS, Severity.WARNING, c, "Multipart requests are now limited to "
                    + (fifty ? 50 : 10) + " parts (maxPartCount)" + (c.hasAttr("maxPartHeaderSize") ? ""
                            : " and 512-byte part headers (maxPartHeaderSize)") + "; larger uploads are rejected. Set "
                    + "these attributes on this Connector if your applications need more", false, null);
        }
        if (ctx.crossed(Rules.STRICT_SNI.since()) && !c.hasAttr("strictSni")) {
            int hosts = c.children("SSLHostConfig").size();
            if (hosts > 1) {
                finding(Rules.STRICT_SNI, Severity.WARNING, c, "This connector has " + hosts + " SSLHostConfig "
                        + "elements: requests whose SNI and Host header select different ones are now rejected "
                        + "(strictSni=\"true\"). Set strictSni=\"false\" if clients rely on that", false, null);
            }
        }
        if (ctx.inTarget(Rules.CIPHER_ALIASES.since())) {
            List<XmlElement> targets = new ArrayList<>(c.children("SSLHostConfig"));
            targets.add(c);
            for (XmlElement t : targets) {
                for (String a : new String[] {"ciphers", "SSLCipherSuite"}) {
                    String v = t.attr(a);
                    if (v == null) {
                        continue;
                    }
                    String cleaned = withoutObsoleteCipherAliases(v);
                    if (!cleaned.equals(v)) {
                        doc.setAttr(t, a, cleaned);
                        finding(Rules.CIPHER_ALIASES, Severity.WARNING, t, "Removed obsolete cipher aliases from " + a
                                + ": \"" + v + "\" -> \"" + cleaned + "\"", true, null);
                    }
                }
            }
        }
        if (ctx.inTarget(Rules.TRAILER_UNLIMITED.since()) && "-1".equals(c.attr("maxTrailerSize", "").trim())) {
            finding(Rules.TRAILER_UNLIMITED, Severity.WARNING, c, "maxTrailerSize=\"-1\" (unlimited) is no longer "
                    + "accepted; set a positive limit in bytes", false, null);
        }
        if (ctx.crossed(Rules.UDS_CHECKS.since()) && c.hasAttr("unixDomainSocketPath")) {
            finding(Rules.UDS_CHECKS, Severity.INFO, c, "Tomcat now checks the permissions of the directory holding "
                    + c.attr("unixDomainSocketPath") + "; see unixDomainSocketParentPermissions", false, null);
        }
    }

    private static final java.util.regex.Pattern OBSOLETE_ALIAS = java.util.regex.Pattern.compile(
            "^[!+-]?(SSLv3|EXPORT|EXPORT40|EXPORT56|KRB5|kFZA|aFZA|eFZA|FZA)$");

    static String withoutObsoleteCipherAliases(String ciphers) {
        String sep = ciphers.contains(":") ? ":" : ",";
        List<String> keep = new ArrayList<>();
        for (String t : ciphers.split("[:,]")) {
            if (!OBSOLETE_ALIAS.matcher(t.trim()).matches()) {
                keep.add(t.trim());
            }
        }
        return String.join(sep, keep);
    }

    private void applyPending(XmlDocument doc, XmlElement e, MigrationContext.PendingAttribute p) {
        if (e.hasAttr(p.attribute)) {
            if (!e.attr(p.attribute).equals(p.value)) {
                finding(Rules.SYSPROP_ATTRIBUTE, Severity.WARNING, e, p.origin + " was set, but " + p.attribute + "=\""
                        + e.attr(p.attribute) + "\" is already configured; kept the attribute", false, null);
            }
            return;
        }
        doc.setAttr(e, p.attribute, p.value);
        finding(Rules.SYSPROP_ATTRIBUTE, Severity.INFO, e, "Set " + p.attribute + "=\"" + p.value + "\" (replaces "
                + p.origin + ")", true, null);
    }

    private void upgradeProtocols(XmlDocument doc, XmlElement c) {
        if (!ctx.crossed(Rules.HTTP2_INHERIT.since())) {
            return;
        }
        for (XmlElement u : c.children("UpgradeProtocol")) {
            String cn = u.attr("className", "");
            if (!cn.endsWith("Http2Protocol")) {
                continue;
            }
            List<String> moved = new ArrayList<>();
            for (Map.Entry<String, String> m : HTTP2_MOVED.entrySet()) {
                String v = u.attr(m.getKey());
                if (v == null) {
                    continue;
                }
                doc.removeAttr(u, m.getKey());
                String to = m.getValue();
                if (to == null) {
                    moved.add(m.getKey() + " (dropped)");
                    continue;
                }
                String existing = c.attr(to);
                if (existing == null) {
                    doc.setAttr(c, to, v);
                    moved.add(m.getKey() + " -> Connector@" + to);
                } else if (!existing.equals(v)) {
                    moved.add(m.getKey() + "=\"" + v + "\" dropped; Connector@" + to + "=\"" + existing + "\" applies");
                } else {
                    moved.add(m.getKey() + " (same as Connector)");
                }
            }
            if (!moved.isEmpty()) {
                finding(Rules.HTTP2_INHERIT, Severity.WARNING, u, "HTTP/2 now inherits these settings from the "
                        + "Connector, so they also apply to HTTP/1.1: " + String.join("; ", moved), true, null);
            }
        }
    }

    private void ajp(XmlDocument doc, XmlElement c) {
        if (ctx.crossed(Since.of("9.0.31", "10.0.0-M1")) && !c.hasAttr("allowedRequestAttributesPattern")) {
            finding(Rules.BEHAVIOUR, Severity.INFO, c, "AJP requests carrying request attributes that Tomcat does not "
                    + "recognize are now rejected with 403; list custom attributes your proxy sends in "
                    + "allowedRequestAttributesPattern", false, null);
        }
        if (c.hasAttr("requiredSecret")) {
            boolean removedInTarget = ctx.inTarget(Rules.AJP_REQUIRED_SECRET.since());
            if (c.hasAttr("secret")) {
                doc.removeAttr(c, "requiredSecret");
            } else {
                doc.renameAttr(c, "requiredSecret", "secret");
            }
            finding(Rules.AJP_REQUIRED_SECRET, Severity.INFO, c, "Renamed requiredSecret to secret"
                    + (removedInTarget ? " (requiredSecret no longer exists)" : ""), true, null);
        }
        if (ctx.crossed(Rules.AJP_SECRET_REQUIRED.since()) && !c.hasAttr("secret")
                && !c.hasAttr("secretRequired")) {
            if (ctx.options.preserveBehavior) {
                doc.setAttr(c, "secretRequired", "false");
                finding(Rules.AJP_SECRET_REQUIRED, Severity.WARNING, c, "Set secretRequired=\"false\" so the AJP "
                        + "connector starts as before. This keeps the Ghostcat exposure (CVE-2020-1938); configure a "
                        + "shared secret in Tomcat and the proxy as soon as possible", true, null);
            } else {
                finding(Rules.AJP_SECRET_REQUIRED, Severity.ERROR, c, "This AJP connector has no secret and will "
                        + "not start. Configure secret=\"...\" here and the same secret in mod_jk/mod_proxy_ajp, or "
                        + "set secretRequired=\"false\" if the port is otherwise protected", false, null);
            }
        }
        if (ctx.crossed(Rules.AJP_ADDRESS.since()) && !c.hasAttr("address")) {
            if (ctx.options.preserveBehavior) {
                doc.setAttr(c, "address", "0.0.0.0");
                finding(Rules.AJP_ADDRESS, Severity.WARNING, c, "Set address=\"0.0.0.0\" to keep listening on all "
                        + "interfaces (--preserve-behavior)", true, null);
            } else {
                finding(Rules.AJP_ADDRESS, Severity.WARNING, c, "The AJP connector now listens on the loopback "
                        + "address only; set address if the web server runs on another host", false, null);
            }
            finding(Rules.AJP_ADDRESS, Severity.INFO, c, "Requests carrying unrecognised AJP attributes are now "
                    + "rejected with 403; use allowedRequestAttributesPattern if the proxy forwards custom ones",
                    false, null);
        }
    }

    private void headerValidation(XmlDocument doc, XmlElement c) {
        if (!ctx.inTarget(Rules.HEADER_VALIDATION.since())) {
            return;
        }
        String rih = c.attr("rejectIllegalHeader");
        if (rih != null) {
            doc.removeAttr(c, "rejectIllegalHeader");
            boolean change = rih.trim().equalsIgnoreCase("false");
            finding(Rules.HEADER_VALIDATION, change ? Severity.WARNING : Severity.INFO, c, change
                    ? "Removed rejectIllegalHeader=\"false\": requests with illegal headers are now always rejected"
                    : "Removed rejectIllegalHeader (now always on)", true, null);
        }
        String ahm = c.attr("allowHostHeaderMismatch");
        if (ahm != null) {
            doc.removeAttr(c, "allowHostHeaderMismatch");
            boolean change = ahm.trim().equalsIgnoreCase("true");
            finding(Rules.HEADER_VALIDATION, change ? Severity.WARNING : Severity.INFO, c, change
                    ? "Removed allowHostHeaderMismatch=\"true\": requests whose Host header differs from the request "
                            + "line are now always rejected"
                    : "Removed allowHostHeaderMismatch (now always false)", true, null);
        }
    }

    // ------------------------------------------------------------------ other elements

    private void listener(XmlDocument doc, XmlElement l) {
        String cn = l.attr("className", "");
        if (cn.equals("org.apache.catalina.core.AprLifecycleListener")) {
            if (ctx.crossed(Rules.TCNATIVE.since())) {
                finding(Rules.TCNATIVE, Severity.INFO, l, "If Tomcat Native is installed it must be 1.3.4+ or 2.0.12+",
                        false, null);
            }
            if ("true".equalsIgnoreCase(l.attr("useAprConnector")) && ctx.inTarget(Rules.APR_CONNECTOR.since())) {
                finding(Rules.APR_CONNECTOR, Severity.WARNING, l, "useAprConnector=\"true\" made HTTP/1.1 and AJP/1.3 "
                        + "connectors use APR; they now use NIO (with OpenSSL if Tomcat Native is available)", true,
                        null);
            }
        }
        if (cn.equals("org.apache.catalina.security.SecurityListener") && ctx.inTarget(Rules.SECURITY_MANAGER.since())) {
            // SecurityListener checks the OS user; unrelated to the SecurityManager and still supported.
            return;
        }
    }

    private void realm(XmlDocument doc, XmlElement r) {
        String cn = r.attr("className", "");
        if (!cn.equals("org.apache.catalina.realm.JDBCRealm") || !ctx.inTarget(Rules.JDBC_REALM.since())) {
            return;
        }
        String dsName = "jdbc/TomcatRealm" + (realmDsCounter++ == 0 ? "" : String.valueOf(realmDsCounter));
        Map<String, String> res = new LinkedHashMap<>();
        res.put("name", dsName);
        res.put("auth", "Container");
        res.put("type", "javax.sql.DataSource");
        putIf(res, "driverClassName", r.attr("driverName"));
        putIf(res, "url", r.attr("connectionURL"));
        putIf(res, "username", r.attr("connectionName"));
        putIf(res, "password", r.attr("connectionPassword"));
        res.put("maxTotal", "8");
        res.put("maxIdle", "4");
        for (String a : new String[] {"driverName", "connectionURL", "connectionName", "connectionPassword"}) {
            doc.removeAttr(r, a);
        }
        doc.setAttr(r, "className", "org.apache.catalina.realm.DataSourceRealm");
        doc.setAttr(r, "dataSourceName", dsName);
        String where;
        if (kind == Kind.SERVER) {
            XmlElement gnr = doc.root().child("GlobalNamingResources");
            if (gnr != null) {
                doc.appendChild(gnr, openTag("Resource", res, 0) + " />");
            } else {
                List<XmlElement> listeners = doc.root().children("Listener");
                String xml = "<GlobalNamingResources>\n\t" + openTag("Resource", res, 1) + " />\n</GlobalNamingResources>";
                if (!listeners.isEmpty()) {
                    doc.insertAfter(listeners.get(listeners.size() - 1), xml);
                } else {
                    doc.prependChild(doc.root(), xml);
                }
            }
            where = "GlobalNamingResources";
        } else {
            XmlElement contextEl = r.parent();
            while (contextEl != null && !contextEl.is("Context")) {
                contextEl = contextEl.parent();
            }
            if (contextEl == null) {
                contextEl = doc.root();
            }
            doc.appendChild(contextEl, openTag("Resource", res, 0) + " />");
            doc.setAttr(r, "localDataSource", "true");
            where = "the Context";
        }
        finding(Rules.JDBC_REALM, Severity.WARNING, r, "Replaced JDBCRealm with DataSourceRealm backed by a new "
                + "pooled DataSource '" + dsName + "' in " + where + ". The JDBC driver jar must stay in lib/; review "
                + "pool sizes", true, null);
    }

    private static void putIf(Map<String, String> m, String k, String v) {
        if (v != null) {
            m.put(k, v);
        }
    }

    private void store(XmlDocument doc, XmlElement s) {
        String cn = s.attr("className", "");
        if (!cn.equals("org.apache.catalina.session.JDBCStore") || !ctx.inTarget(Rules.JDBC_STORE.since())) {
            return;
        }
        String ds = s.attr("dataSourceName");
        Map<String, String> res = new LinkedHashMap<>();
        if (ds == null) {
            ds = "jdbc/TomcatSessionStore";
            res.put("name", ds);
            res.put("auth", "Container");
            res.put("type", "javax.sql.DataSource");
            putIf(res, "driverClassName", s.attr("driverName"));
            putIf(res, "url", s.attr("connectionURL"));
            putIf(res, "username", s.attr("connectionName"));
            putIf(res, "password", s.attr("connectionPassword"));
        }
        for (String a : new String[] {"driverName", "connectionURL", "connectionName", "connectionPassword"}) {
            doc.removeAttr(s, a);
        }
        doc.setAttr(s, "className", "org.apache.catalina.session.DataSourceStore");
        doc.setAttr(s, "dataSourceName", ds);
        if (!res.isEmpty()) {
            XmlElement contextEl = s.parent();
            while (contextEl != null && !contextEl.is("Context")) {
                contextEl = contextEl.parent();
            }
            if (contextEl != null) {
                doc.appendChild(contextEl, openTag("Resource", res, 0) + " />");
                doc.setAttr(s, "localDataSource", "true");
            } else {
                finding(Rules.JDBC_STORE, Severity.ERROR, s, "Define a DataSource named '" + ds + "' for the session "
                        + "store", false, null);
            }
        }
        finding(Rules.JDBC_STORE, Severity.WARNING, s, "Replaced JDBCStore with DataSourceStore using DataSource '"
                + ds + "'", true, null);
    }

    private void manager(XmlDocument doc, XmlElement m) {
        // pending Manager attributes are applied in globalContextDefaults
    }

    private void cookieProcessor(XmlDocument doc, XmlElement cp) {
        String cn = cp.attr("className", "");
        if (!cn.equals("org.apache.tomcat.util.http.LegacyCookieProcessor")
                || !ctx.inTarget(Rules.LEGACY_COOKIE.since())) {
            return;
        }
        doc.setAttr(cp, "className", "org.apache.tomcat.util.http.Rfc6265CookieProcessor");
        List<String> dropped = new ArrayList<>();
        for (String a : new String[] {"allowEqualsInValue", "allowHttpSepsInV0", "allowNameOnly", "alwaysAddExpires",
            "forwardSlashIsSeparator"}) {
            if (doc.removeAttr(cp, a) != null) {
                dropped.add(a);
            }
        }
        finding(Rules.LEGACY_COOKIE, Severity.WARNING, cp, "Replaced LegacyCookieProcessor with "
                + "Rfc6265CookieProcessor" + (dropped.isEmpty() ? "" : "; dropped " + dropped)
                + ". Cookies that only the legacy parser accepted are now handled per RFC 6265", true, null);
    }

    private void valve(XmlDocument doc, XmlElement v) {
        String cn = v.attr("className", "");
        if (cn.endsWith(".ProxyErrorReportValve") && ctx.crossed(Rules.PROXY_ERROR_REDIRECT.since())
                && !v.hasAttr("useRedirect")) {
            if (ctx.options.preserveBehavior) {
                doc.setAttr(v, "useRedirect", "true");
                finding(Rules.PROXY_ERROR_REDIRECT, Severity.INFO, v, "Pinned useRedirect=\"true\" to keep "
                        + "redirecting to error pages (--preserve-behavior)", true, null);
            } else {
                finding(Rules.PROXY_ERROR_REDIRECT, Severity.WARNING, v, "Error pages are now fetched and proxied "
                        + "instead of redirected to (useRedirect defaults to false); set useRedirect=\"true\" for the "
                        + "old behaviour", false, null);
            }
        }
        if (cn.endsWith("AccessLogValve")) {
            String pattern = v.attr("pattern");
            if (pattern != null && ctx.crossed(Rules.ACCESSLOG_D.since()) && pattern.matches(".*(?<!\\})%D.*")) {
                doc.setAttr(v, "pattern", pattern.replaceAll("(?<!\\})%D", "%{ms}T"));
                finding(Rules.ACCESSLOG_D, Severity.INFO, v, "Replaced %D with %{ms}T so the request time stays in "
                        + "milliseconds (%D now logs microseconds)", true, null);
            }
            if (!v.hasAttr("encoding") && ctx.crossed(Rules.ACCESSLOG_ENCODING.since())) {
                finding(Rules.ACCESSLOG_ENCODING, Severity.INFO, v, "Access log files are now written in UTF-8 (was "
                        + "the platform default)", false, null);
            }
        } else if (cn.equals("org.apache.catalina.authenticator.BasicAuthenticator")
                && ctx.crossed(Rules.BASIC_AUTH.since())) {
            finding(Rules.BASIC_AUTH, Severity.INFO, v, "BASIC authentication now decodes credentials as UTF-8 by "
                    + "default and never trims them", false, null);
        } else if (cn.equals("org.apache.catalina.authenticator.DigestAuthenticator")
                && ctx.crossed(Rules.DIGEST_AUTH.since())) {
            finding(Rules.DIGEST_AUTH, Severity.INFO, v, "DIGEST authentication now offers SHA-256 and MD5 "
                    + "(attribute algorithms)", false, null);
        } else if (cn.equals("org.apache.catalina.authenticator.SingleSignOn")) {
            for (MigrationContext.PendingAttribute p : ctx.pendingAttributes) {
                if (p.element.equals("SingleSignOn")) {
                    applyPending(doc, v, p);
                }
            }
        }
    }

    private void loader(XmlDocument doc, XmlElement l) {
        String r = l.attr("reloadable");
        if (r == null || !ctx.inTarget(Rules.LOADER_RELOADABLE.since())) {
            return;
        }
        // WebappLoader.setContext() always copied the Context's reloadable flag over the Loader's own value, so the
        // attribute never had an effect. Moving it to the Context would switch reloading on where it was off.
        XmlElement c = l.parent();
        doc.removeAttr(l, "reloadable");
        String effective = c != null && c.is("Context") ? c.attr("reloadable", "false") : "false";
        boolean differs = !r.trim().equalsIgnoreCase(effective.trim());
        finding(Rules.LOADER_RELOADABLE, differs ? Severity.WARNING : Severity.INFO, l, "Removed reloadable=\"" + r
                + "\" from Loader (no longer supported). It never took effect: the Context's reloadable value ("
                + effective + ") always overrode it" + (differs ? ". Set reloadable=\"" + r.trim()
                        + "\" on the Context if you really want that behaviour" : ""), true, null);
    }

    private void context(XmlDocument doc, XmlElement c) {
        String bloom = c.attr("useBloomFilterForArchives");
        if (bloom != null && ctx.inTarget(Rules.BLOOM_FILTER.since())) {
            doc.removeAttr(c, "useBloomFilterForArchives");
            if (bloom.trim().equalsIgnoreCase("true")) {
                XmlElement res = c.child("Resources");
                if (res != null) {
                    if (!res.hasAttr("archiveIndexStrategy")) {
                        doc.setAttr(res, "archiveIndexStrategy", "bloom");
                    }
                } else {
                    doc.appendChild(c, "<Resources archiveIndexStrategy=\"bloom\" />");
                }
                finding(Rules.BLOOM_FILTER, Severity.INFO, c, "Replaced useBloomFilterForArchives=\"true\" with "
                        + "Resources archiveIndexStrategy=\"bloom\"", true, null);
            } else {
                finding(Rules.BLOOM_FILTER, Severity.INFO, c, "Removed useBloomFilterForArchives", true, null);
            }
        }
    }

    private void engine(XmlDocument doc, XmlElement e) {
        for (MigrationContext.PendingAttribute p : ctx.pendingAttributes) {
            if (p.element.equals("Engine") && kind == Kind.SERVER) {
                applyPending(doc, e, p);
            }
        }
    }

    private void cluster(XmlElement c) {
        if (ctx.crossed(Rules.CLUSTER.since())) {
            finding(Rules.CLUSTER, Severity.WARNING, c, "Clustered sessions cannot be shared between Tomcat 9 and "
                    + ctx.targetVersion.line() + " nodes; upgrade all nodes of the cluster together", false, null);
        }
    }

    private void tribes(XmlDocument doc, XmlElement e) {
        String cn = e.attr("className", "");
        if (cn.equals("org.apache.catalina.tribes.group.interceptors.EncryptInterceptor")
                && ctx.crossed(Rules.ENCRYPT_INTERCEPTOR.since())) {
            finding(Rules.ENCRYPT_INTERCEPTOR, Severity.WARNING, e, "EncryptInterceptor wire format changed: stop all "
                    + "cluster nodes and start them on the new version together", false, null);
        }
        if (cn.equals("org.apache.catalina.tribes.group.interceptors.EncryptInterceptor")
                && ctx.crossed(Rules.ENCRYPT_ALGORITHM.since()) && !e.hasAttr("encryptionAlgorithm")) {
            finding(Rules.ENCRYPT_ALGORITHM, Severity.WARNING, e, "The default encryptionAlgorithm is now "
                    + "AES/GCM/NoPadding (was AES/CBC/PKCS5Padding): every node must run a release with the same "
                    + "default, or set encryptionAlgorithm explicitly on all nodes", false, null);
        }
        if (!ctx.inTarget(Rules.TRIBES_BIO.since()) || !cn.startsWith("org.apache.catalina.tribes.transport.bio.")) {
            return;
        }
        String replacement = null;
        if (cn.endsWith(".BioReceiver")) {
            replacement = "org.apache.catalina.tribes.transport.nio.NioReceiver";
        } else if (cn.endsWith(".PooledMultiSender") || cn.endsWith(".MultipointBioSender")) {
            replacement = "org.apache.catalina.tribes.transport.nio.PooledParallelSender";
        }
        if (replacement != null) {
            doc.setAttr(e, "className", replacement);
            finding(Rules.TRIBES_BIO, Severity.WARNING, e, "Replaced " + cn + " with " + replacement, true, null);
        }
    }

    private void resource(XmlDocument doc, XmlElement r) {
        String factory = r.attr("factory", "");
        if (factory.equals("org.apache.naming.factory.BeanFactory") && r.hasAttr("forceString")
                && ctx.inTarget(Rules.BEAN_FACTORY_FORCESTRING.since())) {
            doc.removeAttr(r, "forceString");
            finding(Rules.BEAN_FACTORY_FORCESTRING, Severity.INFO, r, "Removed forceString; BeanFactory now finds "
                    + "String setters automatically", true, null);
        }
        String type = r.attr("type", "");
        if (type.equals("javax.mail.Session") && ctx.toJakarta()) {
            finding(Rules.MAIL_SESSION, Severity.INFO, r, "Mail session \"" + r.attr("name", "?") + "\": Tomcat "
                    + ctx.targetVersion.line() + " creates jakarta.mail.Session objects. lib/ needs Jakarta Mail "
                    + "classes (a JavaMail jar converted by this tool, or jakarta.mail-api with angus-mail) and "
                    + "applications must use jakarta.mail", false, null);
        }
        if (isDbcpPool(r)) {
            dbcp1Names(doc, r);
        }
    }

    /** Whether a Resource is served by Tomcat's default DBCP 2 factory. */
    private boolean isDbcpPool(XmlElement r) {
        String type = r.attr("type", "");
        if (!type.equals("javax.sql.DataSource") && !type.equals("javax.sql.XADataSource")) {
            return false;
        }
        String factory = r.attr("factory");
        if (factory == null) {
            factory = ctx.properties.getOrDefault("javax.sql.DataSource.Factory",
                    "org.apache.tomcat.dbcp.dbcp2.BasicDataSourceFactory");
        }
        return factory.trim().equals("org.apache.tomcat.dbcp.dbcp2.BasicDataSourceFactory");
    }

    private static final String[][] DBCP1_RENAMES = {{"maxActive", "maxTotal"}, {"maxWait", "maxWaitMillis"},
            {"removeAbandoned", "removeAbandonedOnBorrow", "removeAbandonedOnMaintenance"}};

    private void dbcp1Names(XmlDocument doc, XmlElement r) {
        String name = r.attr("name", "?");
        for (String[] rename : DBCP1_RENAMES) {
            String old = rename[0];
            String v = r.attr(old);
            if (v == null) {
                continue;
            }
            StringBuilder targets = new StringBuilder();
            boolean present = false;
            for (int i = 1; i < rename.length; i++) {
                targets.append(i > 1 ? " and " : "").append(rename[i]);
                present |= r.hasAttr(rename[i]);
            }
            if (present) {
                doc.removeAttr(r, old);
                finding(Rules.DBCP1_NAMES, Severity.INFO, r, "DataSource \"" + name + "\": removed " + old + "=\"" + v
                        + "\", which DBCP 2 ignores; " + targets + " is already set", true, null);
            } else if (ctx.options.preserveBehavior) {
                finding(Rules.DBCP1_NAMES, Severity.WARNING, r, "DataSource \"" + name + "\": " + old + "=\"" + v
                        + "\" is ignored by DBCP 2 (kept because of --preserve-behavior); use " + targets
                        + " to apply it", false, null);
            } else {
                doc.removeAttr(r, old);
                for (int i = 1; i < rename.length; i++) {
                    doc.setAttr(r, rename[i], v);
                }
                finding(Rules.DBCP1_NAMES, Severity.WARNING, r, "DataSource \"" + name + "\": renamed " + old + "=\""
                        + v + "\" to " + targets + ". Tomcat had been ignoring it, so the pool now really uses this "
                        + "value instead of the DBCP 2 default; review it", true, null);
            }
        }
    }

    private void jakartaClassNames(XmlDocument doc, XmlElement e) {
        if (!ctx.toJakarta()) {
            return;
        }
        for (String a : new String[] {"type", "factory", "className", "classname", "beanClass"}) {
            String v = e.attr(a);
            if (v != null && Namespaces.usesJavax(v, Namespaces.TOMCAT)) {
                String n = Namespaces.toJakarta(v);
                doc.setAttr(e, a, n);
                finding(Rules.JAKARTA_IN_CONFIG, Severity.INFO, e, a + "=\"" + v + "\" changed to \"" + n + "\"", true,
                        null);
            }
        }
    }

    private void propertyDefaultSeparator(XmlDocument doc, XmlElement e) {
        if (!ctx.sourceVersion.equals(io.github.tomcatupgrader.core.TomcatVersion.parse("9.0.34"))) {
            return;
        }
        for (Map.Entry<String, String> a : e.attributes().entrySet()) {
            String v = a.getValue();
            if (v.matches(".*\\$\\{[^}:]+:(?!-)[^}]*\\}.*")) {
                doc.setAttr(e, a.getKey(), v.replaceAll("\\$\\{([^}:]+):(?!-)", "\\${$1:-"));
                finding(Rules.PROPERTY_DEFAULT_SEPARATOR, Severity.WARNING, e, "Changed ${name:default} to "
                        + "${name:-default} in " + a.getKey(), true, null);
            }
        }
    }

    // ------------------------------------------------------------------ conf/context.xml

    private void globalContextDefaults(XmlDocument doc) {
        XmlElement c = doc.root();
        if (!c.is("Context")) {
            return;
        }
        for (MigrationContext.PendingAttribute p : ctx.pendingAttributes) {
            if (p.element.equals("Context")) {
                applyPending(doc, c, p);
            }
        }
        List<MigrationContext.PendingAttribute> managerAttrs = new ArrayList<>();
        for (MigrationContext.PendingAttribute p : ctx.pendingAttributes) {
            if (p.element.equals("Manager")) {
                managerAttrs.add(p);
            }
        }
        XmlElement manager = c.child("Manager");
        if (!managerAttrs.isEmpty()) {
            if (manager != null) {
                for (MigrationContext.PendingAttribute p : managerAttrs) {
                    applyPending(doc, manager, p);
                }
            } else {
                Map<String, String> m = new LinkedHashMap<>();
                for (MigrationContext.PendingAttribute p : managerAttrs) {
                    m.put(p.attribute, p.value);
                    finding(Rules.SYSPROP_ATTRIBUTE, Severity.INFO, c, "Set Manager " + p.attribute + "=\"" + p.value
                            + "\" (replaces " + p.origin + ")", true, null);
                }
                doc.appendChild(c, openTag("Manager", m, 0) + " />");
            }
        }
        if (ctx.crossed(Rules.SESSION_PERSISTENCE.since())) {
            boolean explicit = manager != null && manager.hasAttr("pathname");
            if (!explicit) {
                if (ctx.options.preserveBehavior) {
                    if (manager != null) {
                        doc.setAttr(manager, "pathname", "SESSIONS.ser");
                    } else if (managerAttrs.isEmpty()) {
                        doc.appendChild(c, "<Manager pathname=\"SESSIONS.ser\" />");
                    }
                    finding(Rules.SESSION_PERSISTENCE, Severity.INFO, c, "Kept session persistence across restarts "
                            + "(pathname=\"SESSIONS.ser\", --preserve-behavior)", true, null);
                } else {
                    finding(Rules.SESSION_PERSISTENCE, Severity.INFO, c, "Sessions are no longer persisted across "
                            + "restarts by default; add <Manager pathname=\"SESSIONS.ser\"/> to keep the old "
                            + "behaviour", false, null);
                }
            }
        }
    }

    // ------------------------------------------------------------------ generic checks

    private void genericChecks(XmlDocument doc, XmlElement e) {
        String cn = ctx.resolve(e.attr("className"));
        if (cn != null && !cn.contains("${")) {
            checkClass(e, "className", cn);
        }
        String factory = e.attr("factory");
        if (factory != null && (e.is("Resource") || e.is("ResourceLink"))) {
            checkClass(e, "factory", ctx.resolve(factory));
        }
        if (cn != null && !KnowledgeBase.isTomcatPackage(cn)) {
            return;
        }
        if (!KnowledgeBase.knows(e, ctx.targetVersion)) {
            return;
        }
        for (String a : e.attributeNames()) {
            if (KnowledgeBase.documented(e, a, ctx.targetVersion)) {
                continue;
            }
            String[] why = REMOVAL_REASONS.get(e.localName() + "#" + a);
            if (KnowledgeBase.everDocumented(e, a) || why != null) {
                String value = e.attr(a);
                doc.removeAttr(e, a);
                Rule rule = why != null ? ruleById(why[0]) : Rules.REMOVED_ATTRIBUTE;
                finding(rule, why != null && why[2].equals("harmless") ? Severity.INFO : Severity.WARNING, e,
                        "Removed " + a + "=\"" + value + "\": " + (why != null ? why[1]
                        : "not supported by Tomcat " + ctx.targetVersion.line()), true, null);
            } else {
                finding(Rules.UNKNOWN_ATTRIBUTE, Severity.INFO, e, "Attribute " + a + " is not documented for "
                        + e.localName() + " in Tomcat " + ctx.targetVersion.line() + "; Tomcat will warn and ignore "
                        + "it if no such property exists", false, null);
            }
        }
    }

    private void checkClass(XmlElement e, String attrName, String cn) {
        if (cn == null || cn.isEmpty()) {
            return;
        }
        if (KnowledgeBase.isTomcatPackage(cn)) {
            if (!KnowledgeBase.tomcatClassExists(cn, ctx.targetVersion)) {
                finding(Rules.REMOVED_CLASS, Severity.ERROR, e, attrName + " " + cn + " does not exist in Tomcat "
                        + ctx.targetVersion.line() + (KnowledgeBase.knownTomcatClass(cn) ? " (removed)" : "")
                        + "; Tomcat will fail to create this component", false, null);
            }
        } else if (!cn.startsWith("java.") && !cn.startsWith("javax.sql") && attrName.equals("className")) {
            finding(Rules.CUSTOM_COMPONENT, Severity.INFO, e, "Custom component " + cn + ": make sure its jar in lib/ "
                    + "is built for Tomcat " + ctx.targetVersion.line() + " (see the library section)", false, null);
        }
    }

    private static Rule ruleById(String id) {
        for (Rule r : Rules.all()) {
            if (r.id().equals(id)) {
                return r;
            }
        }
        return Rules.REMOVED_ATTRIBUTE;
    }
}

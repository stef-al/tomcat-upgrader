package io.github.tomcatupgrader.jvm;

import java.util.LinkedHashMap;
import java.util.Map;

import io.github.tomcatupgrader.core.Finding.Severity;
import io.github.tomcatupgrader.core.MigrationContext;
import io.github.tomcatupgrader.core.Since;
import io.github.tomcatupgrader.rules.Rules;

/**
 * Tomcat system properties that were removed, renamed or replaced by configuration attributes. Applies equally to
 * {@code -D} options in scripts and to entries in catalina.properties (which Tomcat turns into system properties).
 */
public final class SystemProperties {

    /** What happens to a property. */
    public enum Kind {
        ATTRIBUTE, JSP_INIT_PARAM, CONTEXT_PARAM, RENAME, REMOVE
    }

    public static final class Change {
        public final String property;
        public final Kind kind;
        public final Since since;
        /** Element for ATTRIBUTE, new name for RENAME/params. */
        public final String target;
        public final String attribute;
        public final String note;

        Change(String property, Kind kind, Since since, String target, String attribute, String note) {
            this.property = property;
            this.kind = kind;
            this.since = since;
            this.target = target;
            this.attribute = attribute;
            this.note = note;
        }
    }

    private static final Map<String, Change> CHANGES = new LinkedHashMap<>();

    private static void attr(String p, String since, String element, String attribute) {
        CHANGES.put(p, new Change(p, Kind.ATTRIBUTE, Since.of(since), element, attribute, null));
    }

    private static void remove(String p, Since since, String note) {
        CHANGES.put(p, new Change(p, Kind.REMOVE, since, null, null, note));
    }

    static {
        attr("org.apache.catalina.connector.CoyoteAdapter.ALLOW_BACKSLASH", "10.0.0-M4", "Connector", "allowBackslash");
        attr("org.apache.catalina.connector.Response.ENFORCE_ENCODING_IN_GET_WRITER", "10.0.0-M4", "Connector",
                "enforceEncodingInGetWriter");
        attr("org.apache.catalina.connector.RECYCLE_FACADES", "10.0.0-M1", "Connector", "discardFacades");
        attr("org.apache.tomcat.util.buf.UDecoder.ALLOW_ENCODED_SLASH", "10.0.0-M4", "Connector",
                "encodedSolidusHandling");
        attr("org.apache.catalina.core.ApplicationContext.GET_RESOURCE_REQUIRE_SLASH", "10.0.0-M4", "Context",
                "contextGetResourceRequiresSlash");
        attr("org.apache.catalina.core.ApplicationDispatcher.WRAP_SAME_OBJECT", "10.0.0-M4", "Context",
                "dispatcherWrapsSameObject");
        attr("org.apache.catalina.core.StandardHostValve.ACCESS_SESSION", "10.0.0-M4", "Context", "alwaysAccessSession");
        attr("org.apache.catalina.session.StandardSession.ACTIVITY_CHECK", "10.0.0-M4", "Manager",
                "sessionActivityCheck");
        attr("org.apache.catalina.session.StandardSession.LAST_ACCESS_AT_START", "10.0.0-M4", "Manager",
                "sessionLastAccessAtStart");
        attr("org.apache.catalina.authenticator.Constants.SSO_SESSION_COOKIE_NAME", "10.0.0-M4", "SingleSignOn",
                "cookieName");
        attr("jvmRoute", "10.1.0-M17", "Engine", "jvmRoute");

        String[][] jasper = {
            {"org.apache.jasper.compiler.Generator.VAR_EXPRESSIONFACTORY", "variableForExpressionFactory"},
            {"org.apache.jasper.compiler.Generator.VAR_INSTANCEMANAGER", "variableForInstanceManager"},
            {"org.apache.jasper.compiler.Generator.POOL_TAGS_WITH_EXTENDS", "poolTagsWithExtends"},
            {"org.apache.jasper.compiler.Generator.STRICT_GET_PROPERTY", "strictGetProperty"},
            {"org.apache.jasper.compiler.Parser.STRICT_WHITESPACE", "strictWhitespace"},
            {"org.apache.jasper.Constants.JSP_SERVLET_BASE", "jspServletBase"},
            {"org.apache.jasper.Constants.SERVICE_METHOD_NAME", "serviceMethodName"},
            {"org.apache.jasper.Constants.SERVLET_CLASSPATH", "servletClasspathAttribute"},
            {"org.apache.jasper.Constants.PRECOMPILE", "jspPrecompilationQueryParameter"},
            {"org.apache.jasper.Constants.JSP_PACKAGE_NAME", "generatedJspPackageName"},
            {"org.apache.jasper.Constants.TAG_FILE_PACKAGE_NAME", "generatedTagFilePackageName"},
            {"org.apache.jasper.Constants.TEMP_VARIABLE_NAME_PREFIX", "tempVariableNamePrefix"},
            {"org.apache.jasper.Constants.USE_INSTANCE_MANAGER_FOR_TAGS", "useInstanceManagerForTags"},
            {"org.apache.jasper.runtime.BodyContentImpl.LIMIT_BUFFER", "limitBodyContentBuffer"},
            {"org.apache.jasper.runtime.BodyContentImpl.BUFFER_SIZE", "bodyContentTagBufferSize"}};
        for (String[] j : jasper) {
            CHANGES.put(j[0], new Change(j[0], Kind.JSP_INIT_PARAM, Since.of("10.0.0-M4"), j[1], null, null));
        }
        CHANGES.put("org.apache.jasper.runtime.JspFactoryImpl.POOL_SIZE", new Change(
                "org.apache.jasper.runtime.JspFactoryImpl.POOL_SIZE", Kind.CONTEXT_PARAM, Since.of("10.0.0-M4"),
                "org.apache.jasper.runtime.JspFactoryImpl.POOL_SIZE", null, null));
        CHANGES.put("org.apache.jasper.runtime.JspFactoryImpl.USE_POOL", new Change(
                "org.apache.jasper.runtime.JspFactoryImpl.USE_POOL", Kind.CONTEXT_PARAM, Since.of("10.0.0-M4"),
                "org.apache.jasper.runtime.JspFactoryImpl.POOL_SIZE", null, "USE_POOL=false becomes POOL_SIZE=0"));
        remove("org.apache.jasper.Constants.JSP_FILE", Since.of("10.0.0-M4"), "no replacement");
        remove("org.apache.jasper.Constants.ALT_DD_ATTR", Since.of("10.0.0-M4"), "no replacement");
        CHANGES.put("javax.mail.Session.Factory", new Change("javax.mail.Session.Factory", Kind.RENAME,
                Since.of("10.0.0-M1"), "jakarta.mail.Session.Factory", null, null));
        remove("org.apache.catalina.tribes.dns_lookups", Since.of("10.0.0-M4"), "DNS lookups are always disabled");
        remove("org.apache.tomcat.util.http.ServerCookie.STRICT_NAMING", Since.of("10.1.0-M1"),
                "only applied to the removed LegacyCookieProcessor");
        remove("org.apache.tomcat.util.net.NioSelectorShared", Since.of("9.0.48", "10.0.7", "10.1.0-M1"),
                "the NIO blocking selector was removed");
        remove("org.apache.tomcat.websocket.ALLOW_UNSUPPORTED_EXTENSIONS", Since.of("10.1.0-M9"),
                "unsupported extensions are simply not negotiated");
        remove("org.apache.tomcat.websocket.DISABLE_BUILTIN_EXTENSIONS", Since.of("10.1.0-M9"), "no longer needed");
        remove("org.apache.tomcat.websocket.STRICT_SPEC_COMPLIANCE", Since.of("10.1.0-M17"),
                "the endpoint deployment restriction was removed from WebSocket 2.1");
        remove("org.apache.el.GET_CLASSLOADER_USE_PRIVILEGED", Since.of("11.0.0-M3"),
                "SecurityManager support was removed");
        remove("org.apache.juli.AsyncLoggerPollInterval", Since.of("9.0.56", "10.0.14", "10.1.0-M8"),
                "AsyncFileHandler no longer polls");
    }

    private SystemProperties() {
    }

    public static Change lookup(String property) {
        return CHANGES.get(property);
    }

    /** Value rewrites for properties that keep their name, e.g. renamed classes in PROPERTY_SOURCE. */
    public static String rewriteValue(String property, String value) {
        if (property.equals("org.apache.tomcat.util.digester.PROPERTY_SOURCE") && value != null) {
            return value.replace("org.apache.tomcat.util.digester.Digester$EnvironmentPropertySource",
                    "org.apache.tomcat.util.digester.EnvironmentPropertySource");
        }
        return value;
    }

    /**
     * Handles one property found in {@code origin} (a script or catalina.properties). Returns true if the property
     * must be removed from that origin. Conversions to attributes are queued on the context.
     */
    public static boolean apply(MigrationContext ctx, String property, String value, String origin, int line) {
        Change c = CHANGES.get(property);
        if (c == null || !ctx.inTarget(c.since)) {
            return false;
        }
        String label = "-D" + property + "=" + value;
        switch (c.kind) {
            case ATTRIBUTE: {
                String v = value;
                if (property.endsWith("ALLOW_ENCODED_SLASH")) {
                    if (!"true".equalsIgnoreCase(value)) {
                        note(ctx, origin, line, "Removed " + label + " (the default, reject, applies)");
                        return true;
                    }
                    v = "decode";
                }
                ctx.pendingAttributes.add(new MigrationContext.PendingAttribute(c.target, c.attribute, v, label));
                ctx.add(Rules.SYSPROP_ATTRIBUTE.finding(Severity.INFO).file(origin).line(line).fixed(true)
                        .message("Replaced " + label + " with " + c.target + " " + c.attribute + "=\"" + v + "\"")
                        .build());
                return true;
            }
            case JSP_INIT_PARAM:
                ctx.pendingAttributes.add(new MigrationContext.PendingAttribute("JspServlet", c.target, value, label));
                ctx.add(Rules.JASPER_OPTIONS.finding(Severity.INFO).file(origin).line(line).fixed(true)
                        .message("Replaced " + label + " with JspServlet init-param " + c.target + " in conf/web.xml")
                        .build());
                return true;
            case CONTEXT_PARAM: {
                String v = value;
                if (property.endsWith("USE_POOL")) {
                    if (!"false".equalsIgnoreCase(value)) {
                        note(ctx, origin, line, "Removed " + label + " (pooling is enabled by default)");
                        return true;
                    }
                    v = "0";
                }
                ctx.pendingAttributes.add(new MigrationContext.PendingAttribute("ContextParam", c.target, v, label));
                ctx.add(Rules.JASPER_OPTIONS.finding(Severity.INFO).file(origin).line(line).fixed(true)
                        .message("Replaced " + label + " with context-param " + c.target + "=" + v
                                + " in conf/web.xml" + (c.note != null ? " (" + c.note + ")" : "")).build());
                return true;
            }
            case RENAME:
                return false;
            default:
                ctx.add(Rules.SYSPROP_REMOVED.finding(Severity.WARNING).file(origin).line(line).fixed(true)
                        .message("Removed " + label + ": no longer used by Tomcat " + ctx.targetVersion.line()
                                + (c.note != null ? " (" + c.note + ")" : "")).build());
                return true;
        }
    }

    /** New name for renamed properties, or null. */
    public static String renamed(MigrationContext ctx, String property) {
        Change c = CHANGES.get(property);
        if (c != null && c.kind == Kind.RENAME && ctx.inTarget(c.since)) {
            return c.target;
        }
        return null;
    }

    private static void note(MigrationContext ctx, String origin, int line, String msg) {
        ctx.add(Rules.SYSPROP_REMOVED.finding(Severity.INFO).file(origin).line(line).fixed(true).message(msg).build());
    }
}

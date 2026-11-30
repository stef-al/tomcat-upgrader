package io.github.tomcatupgrader.bytecode;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The javax to jakarta package mapping. The patterns mirror the profiles of the Apache Tomcat migration tool for
 * Jakarta EE so that analysis and conversion agree on what counts as a Java EE reference.
 */
public final class Namespaces {

    private Namespaces() {
    }

    static final String ANNOTATION_CLASSES = "Generated|ManagedBean|PostConstruct|PreDestroy|Priority|Resource|Resources"
            + "|security[/\\.]DeclareRoles|security[/\\.]DenyAll|security[/\\.]PermitAll|security[/\\.]RolesAllowed"
            + "|security[/\\.]RunAs|sql[/\\.]DataSourceDefinition";

    /** Packages provided by Tomcat itself (migration tool profile TOMCAT, the default). */
    public static final Pattern TOMCAT = Pattern.compile("javax([/\\.](annotation[/\\.](" + ANNOTATION_CLASSES + ")"
            + "|ejb|el|mail|persistence|security[/\\.]auth[/\\.]message|servlet|transaction(?![/\\.]xa)|websocket))");

    /** Only the Servlet API (migration tool profile SERVLET). */
    public static final Pattern SERVLET = Pattern.compile("javax([/\\.](servlet))");

    /** Every Java EE package (migration tool profile EE). */
    public static final Pattern EE = Pattern.compile("javax([/\\.](activation|annotation[/\\.](" + ANNOTATION_CLASSES
            + ")|batch|decorator|ejb|el|enterprise|faces|jms|json|jws|interceptor|inject|mail|management[/\\.]j2ee"
            + "|persistence|resource|security[/\\.](auth[/\\.]message|enterprise|jacc)|servlet|transaction(?![/\\.]xa)"
            + "|validation|websocket|ws[/\\.]rs|xml[/\\.](bind|soap|ws)))");

    /** Jakarta packages that only exist from Jakarta EE 9 onwards. */
    public static final Pattern JAKARTA = Pattern.compile("jakarta[/\\.](annotation|ejb|el|mail|persistence|security"
            + "|servlet|transaction|websocket|activation|batch|decorator|enterprise|faces|jms|json|jws|interceptor"
            + "|inject|resource|validation|ws|xml)\\b");

    public static Pattern profile(String name) {
        switch (name.toUpperCase(Locale.ROOT)) {
            case "EE":
                return EE;
            case "SERVLET":
                return SERVLET;
            default:
                return TOMCAT;
        }
    }

    /** Converts javax names to jakarta names using the TOMCAT profile. */
    public static String toJakarta(String s) {
        return convert(s, TOMCAT);
    }

    public static String convert(String s, Pattern profile) {
        if (s == null || s.indexOf("javax") < 0) {
            return s;
        }
        Matcher m = profile.matcher(s);
        return m.replaceAll("jakarta$1");
    }

    public static boolean usesJavax(String s, Pattern profile) {
        return s != null && s.indexOf("javax") >= 0 && profile.matcher(s).find();
    }

    public static boolean usesJakarta(String s) {
        return s != null && s.indexOf("jakarta") >= 0 && JAKARTA.matcher(s).find();
    }

    /** Whether an internal class name belongs to the Servlet, JSP, EL, WebSocket or Authentication API. */
    public static boolean isContainerApi(String internalName) {
        return internalName.startsWith("jakarta/servlet/") || internalName.startsWith("jakarta/el/")
                || internalName.startsWith("jakarta/websocket/") || internalName.startsWith("jakarta/security/auth/message/")
                || internalName.startsWith("jakarta/annotation/");
    }

    /** Whether an internal class name is a Tomcat implementation class. */
    public static boolean isTomcatInternal(String internalName) {
        return internalName.startsWith("org/apache/catalina/") || internalName.startsWith("org/apache/coyote/")
                || internalName.startsWith("org/apache/tomcat/") || internalName.startsWith("org/apache/jasper/")
                || internalName.startsWith("org/apache/naming/") || internalName.startsWith("org/apache/juli/")
                || internalName.startsWith("org/apache/el/");
    }
}

package io.github.tomcatupgrader.source;

import java.util.ArrayList;
import java.util.List;

import io.github.tomcatupgrader.core.TomcatVersion;

/**
 * Java EE to Jakarta EE dependency replacements for Maven and Gradle builds. Versions are known-good releases for
 * Jakarta EE 10 (Tomcat 10.1) and Jakarta EE 11 (Tomcat 11); later patch releases can be picked up with a
 * dependency updater.
 */
public final class DependencyMap {

    /** One replacement. {@code extra} adds a second artifact (e.g. an implementation next to an API). */
    public static final class Mapping {
        public final String oldGroup;
        public final String oldArtifact;
        public final String newGroup;
        public final String newArtifact;
        public final String ee10;
        public final String ee11;
        public final Mapping extra;
        public final String note;

        Mapping(String og, String oa, String ng, String na, String ee10, String ee11, Mapping extra, String note) {
            this.oldGroup = og;
            this.oldArtifact = oa;
            this.newGroup = ng;
            this.newArtifact = na;
            this.ee10 = ee10;
            this.ee11 = ee11;
            this.extra = extra;
            this.note = note;
        }

        public String version(TomcatVersion target) {
            return target.major() >= 11 ? ee11 : ee10;
        }

        public boolean matches(String g, String a) {
            return oldGroup.equals(g) && (oldArtifact.equals("*") || oldArtifact.equals(a));
        }
    }

    private static final List<Mapping> MAPPINGS = new ArrayList<>();

    private static Mapping m(String og, String oa, String ng, String na, String v10, String v11) {
        Mapping x = new Mapping(og, oa, ng, na, v10, v11, null, null);
        MAPPINGS.add(x);
        return x;
    }

    private static void m(String og, String oa, String ng, String na, String v10, String v11, Mapping extra,
            String note) {
        MAPPINGS.add(new Mapping(og, oa, ng, na, v10, v11, extra, note));
    }

    static {
        m("javax.servlet", "javax.servlet-api", "jakarta.servlet", "jakarta.servlet-api", "6.0.0", "6.1.0");
        m("javax.servlet", "servlet-api", "jakarta.servlet", "jakarta.servlet-api", "6.0.0", "6.1.0");
        m("jakarta.servlet", "jakarta.servlet-api", "jakarta.servlet", "jakarta.servlet-api", "6.0.0", "6.1.0");
        m("javax.servlet.jsp", "javax.servlet.jsp-api", "jakarta.servlet.jsp", "jakarta.servlet.jsp-api", "3.1.1",
                "4.0.0");
        m("javax.servlet.jsp", "jsp-api", "jakarta.servlet.jsp", "jakarta.servlet.jsp-api", "3.1.1", "4.0.0");
        m("javax.el", "javax.el-api", "jakarta.el", "jakarta.el-api", "5.0.1", "6.0.0");
        m("javax.el", "el-api", "jakarta.el", "jakarta.el-api", "5.0.1", "6.0.0");
        // since WebSocket 2.1 the API artifact holds only jakarta.websocket.server; jakarta.websocket is in the client
        // API, which the API's pom declares as provided (so it is not inherited)
        Mapping wsClient = new Mapping("", "", "jakarta.websocket", "jakarta.websocket-client-api", "2.1.1", "2.2.0",
                null, null);
        m("javax.websocket", "javax.websocket-api", "jakarta.websocket", "jakarta.websocket-api", "2.1.1", "2.2.0",
                wsClient, "WebSocket 2.1 moved jakarta.websocket to jakarta.websocket-client-api");
        m("jakarta.websocket", "jakarta.websocket-api", "jakarta.websocket", "jakarta.websocket-api", "2.1.1", "2.2.0",
                wsClient, "WebSocket 2.1 moved jakarta.websocket to jakarta.websocket-client-api");
        m("javax.websocket", "javax.websocket-client-api", "jakarta.websocket", "jakarta.websocket-client-api",
                "2.1.1", "2.2.0");
        m("javax.annotation", "javax.annotation-api", "jakarta.annotation", "jakarta.annotation-api", "2.1.1", "3.0.0");
        Mapping jstlImpl = new Mapping("", "", "org.glassfish.web", "jakarta.servlet.jsp.jstl", "3.0.1", "3.0.1",
                null, null);
        m("javax.servlet", "jstl", "jakarta.servlet.jsp.jstl", "jakarta.servlet.jsp.jstl-api", "3.0.0", "3.0.0",
                jstlImpl, "JSTL 3.0 accepts the old taglib URIs; the new ones are jakarta.tags.*");
        m("jstl", "jstl", "jakarta.servlet.jsp.jstl", "jakarta.servlet.jsp.jstl-api", "3.0.0", "3.0.0", jstlImpl, null);
        m("org.apache.taglibs", "taglibs-standard-impl", "org.glassfish.web", "jakarta.servlet.jsp.jstl", "3.0.1",
                "3.0.1");
        m("org.apache.taglibs", "taglibs-standard-spec", "jakarta.servlet.jsp.jstl", "jakarta.servlet.jsp.jstl-api",
                "3.0.0", "3.0.0");
        m("org.apache.taglibs", "taglibs-standard-jstlel", "org.glassfish.web", "jakarta.servlet.jsp.jstl", "3.0.1",
                "3.0.1");
        m("javax.mail", "mail", "org.eclipse.angus", "angus-mail", "2.0.2", "2.0.2");
        m("javax.mail", "javax.mail-api", "jakarta.mail", "jakarta.mail-api", "2.1.2", "2.1.2");
        m("com.sun.mail", "javax.mail", "org.eclipse.angus", "angus-mail", "2.0.2", "2.0.2");
        m("javax.activation", "activation", "jakarta.activation", "jakarta.activation-api", "2.1.2", "2.1.2");
        m("javax.activation", "javax.activation-api", "jakarta.activation", "jakarta.activation-api", "2.1.2", "2.1.2");
        m("javax.xml.bind", "jaxb-api", "jakarta.xml.bind", "jakarta.xml.bind-api", "4.0.1", "4.0.1");
        m("com.sun.xml.bind", "jaxb-impl", "org.glassfish.jaxb", "jaxb-runtime", "4.0.4", "4.0.4");
        m("org.glassfish.jaxb", "jaxb-runtime", "org.glassfish.jaxb", "jaxb-runtime", "4.0.4", "4.0.4");
        m("javax.ws.rs", "javax.ws.rs-api", "jakarta.ws.rs", "jakarta.ws.rs-api", "3.1.0", "4.0.0");
        m("javax.validation", "validation-api", "jakarta.validation", "jakarta.validation-api", "3.0.2", "3.1.0");
        m("javax.persistence", "javax.persistence-api", "jakarta.persistence", "jakarta.persistence-api", "3.1.0",
                "3.2.0");
        m("javax.inject", "javax.inject", "jakarta.inject", "jakarta.inject-api", "2.0.1", "2.0.1");
        m("javax.enterprise", "cdi-api", "jakarta.enterprise", "jakarta.enterprise.cdi-api", "4.0.1", "4.1.0");
        m("javax.transaction", "javax.transaction-api", "jakarta.transaction", "jakarta.transaction-api", "2.0.1",
                "2.0.1");
        m("javax.json", "javax.json-api", "jakarta.json", "jakarta.json-api", "2.1.2", "2.1.2");
        m("javax.faces", "javax.faces-api", "jakarta.faces", "jakarta.faces-api", "4.0.1", "4.1.0");
        m("org.glassfish", "javax.faces", "org.glassfish", "jakarta.faces", "4.0.5", "4.1.0");
        m("javax", "javaee-api", "jakarta.platform", "jakarta.jakartaee-api", "10.0.0", "11.0.0");
        m("javax", "javaee-web-api", "jakarta.platform", "jakarta.jakartaee-web-api", "10.0.0", "11.0.0");
        m("org.hibernate", "hibernate-validator", "org.hibernate.validator", "hibernate-validator", "8.0.1.Final",
                "9.0.0.Final");
        m("org.hibernate.validator", "hibernate-validator", "org.hibernate.validator", "hibernate-validator",
                "8.0.1.Final", "9.0.0.Final");
    }

    private DependencyMap() {
    }

    public static Mapping find(String group, String artifact) {
        for (Mapping m : MAPPINGS) {
            if (m.matches(group, artifact)) {
                return m;
            }
        }
        return null;
    }

    /** Tomcat's own artifacts follow the target version. */
    public static boolean isTomcatArtifact(String group) {
        return "org.apache.tomcat".equals(group) || "org.apache.tomcat.embed".equals(group);
    }

    /** Families that need a major upgrade in source (recommendation only). */
    public static String familyAdvice(String group, String artifact, String version, TomcatVersion target) {
        String v = version == null ? "" : version;
        boolean ee11 = target.major() >= 11;
        if (group.equals("org.springframework") && v.matches("^[1-5]\\..*")) {
            return "Spring Framework " + v + " is javax-based; use " + (ee11 ? "7.0" : "6.2") + ".x";
        }
        if (group.equals("org.springframework.security") && v.matches("^[1-5]\\..*")) {
            return "Spring Security " + v + " is javax-based; use " + (ee11 ? "7.0" : "6.x");
        }
        if (group.startsWith("org.glassfish.jersey") && v.matches("^[12]\\..*")) {
            return "Jersey " + v + " is javax-based; use " + (ee11 ? "4.0" : "3.1") + ".x";
        }
        if (group.equals("org.apache.cxf") && v.matches("^3\\..*")) {
            return "Apache CXF 3 is javax-based; use 4.x";
        }
        if (group.equals("org.hibernate") && artifact.startsWith("hibernate-core") && v.matches("^[3-5]\\..*")) {
            return "Hibernate ORM 5 is javax-based; use 6.x or 7.x";
        }
        if (group.equals("org.jboss.resteasy") && v.matches("^[2-5]\\..*")) {
            return "RESTEasy " + v + " is javax-based; use 6.x";
        }
        if (group.equals("org.apache.struts") && v.matches("^2\\..*|^6\\..*")) {
            return "Struts " + v + " is javax-based; use Struts 7";
        }
        if (group.equals("org.apache.tomcat.maven")) {
            return artifact + " is unmaintained" + (target.isJakarta() ? " and does not support Jakarta EE"
                    : " and runs an old Tomcat") + "; run the WAR on a real Tomcat (e.g. cargo-maven3-plugin or a "
                    + "container)";
        }
        return null;
    }
}

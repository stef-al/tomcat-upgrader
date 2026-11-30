package io.github.tomcatupgrader.apps;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import io.github.tomcatupgrader.bytecode.ArchiveScanner;

/** Knowledge about common libraries: which ones are container APIs, and which have native Jakarta EE releases. */
public final class Libraries {

    private Libraries() {
    }

    /** A library family with a native Jakarta version. */
    public static final class Advice {
        final Pattern match;
        public final String name;
        public final String jakartaRelease;

        Advice(String regex, String name, String jakartaRelease) {
            this.match = Pattern.compile(regex);
            this.name = name;
            this.jakartaRelease = jakartaRelease;
        }
    }

    private static final List<Advice> ADVICE = new ArrayList<>();

    private static void add(String regex, String name, String release) {
        ADVICE.add(new Advice(regex, name, release));
    }

    static {
        add("^org\\.springframework:spring-(core|web|webmvc|context|beans):[1-5]\\..*|^spring-(core|web|webmvc)-[1-5]\\.",
                "Spring Framework 5 (javax)", "Spring Framework 6.2 (Tomcat 10.1) or 7.0 (Tomcat 11)");
        add("^org\\.springframework\\.boot:spring-boot:[12]\\..*|^spring-boot-[12]\\.", "Spring Boot 1.x/2.x",
                "Spring Boot 3.5 (Tomcat 10.1) or 4.0 (Tomcat 11)");
        add("^org\\.springframework\\.security:spring-security-core:[1-5]\\..*|^spring-security-core-[1-5]\\.",
                "Spring Security 5", "Spring Security 6.x/7.x");
        add("^org\\.glassfish\\.jersey\\..*:[12]\\..*|^jersey-(server|common|container-servlet)-2\\.", "Jersey 2.x",
                "Jersey 3.1 (Jakarta EE 10) or 4.0 (Jakarta EE 11)");
        add("^com\\.sun\\.jersey:.*|^jersey-(server|core|servlet)-1\\.", "Jersey 1.x", "Jersey 3.1/4.0 (rewrite needed)");
        add("^org\\.apache\\.cxf:.*:3\\..*|^cxf-.*-3\\.", "Apache CXF 3.x", "Apache CXF 4.x");
        add("^org\\.jboss\\.resteasy:.*:[2-5]\\..*", "RESTEasy 2-5", "RESTEasy 6.x");
        add("^org\\.hibernate(\\.validator)?:hibernate-validator:[4-6]\\..*|^hibernate-validator-[4-6]\\.",
                "Hibernate Validator 6 (javax)", "Hibernate Validator 8.0 (EE 10) or 9.0 (EE 11)");
        add("^org\\.hibernate:hibernate-core:[3-5]\\..*|^hibernate-core-[3-5]\\.", "Hibernate ORM 5 (javax)",
                "Hibernate ORM 6.x/7.x");
        add("^org\\.glassfish:javax\\.faces:.*|^com\\.sun\\.faces:.*|^javax\\.faces-|^jsf-(api|impl)-",
                "Mojarra / JSF 2.x", "Jakarta Faces 4.0 (EE 10) or 4.1 (EE 11)");
        add("^org\\.apache\\.myfaces\\.core:.*:2\\..*", "MyFaces 2.x", "MyFaces 4.x");
        add("^org\\.primefaces:primefaces:.*", "PrimeFaces", "the 'jakarta' classifier of PrimeFaces 10+");
        add("^org\\.apache\\.struts:struts2-core:2\\..*|^struts2-core-2\\.", "Struts 2.5/6", "Struts 7 (Jakarta)");
        add("^org\\.apache\\.wicket:wicket-core:[1-9]\\..*|^wicket-core-[1-9]\\.", "Wicket 9 or older", "Wicket 10");
        add("^com\\.vaadin:vaadin-server:.*|^com\\.vaadin:flow-server:(1|2[0-3])\\..*", "Vaadin 8/14/23", "Vaadin 24");
        add("^org\\.jboss\\.weld\\.servlet:.*:[1-4]\\..*|^weld-servlet.*-[1-4]\\.", "Weld 1-4 (CDI javax)",
                "Weld 5.x (CDI 4.0) or 6.x (CDI 4.1)");
        add("^org\\.apache\\.shiro:shiro-web:1\\..*|^shiro-web-1\\.", "Apache Shiro 1.x", "Shiro 2.x (jakarta classifier)");
        add("^javax\\.servlet:jstl:.*|^jstl-1\\.|^org\\.apache\\.taglibs:taglibs-standard-.*|^taglibs-standard-",
                "JSTL 1.2", "org.glassfish.web:jakarta.servlet.jsp.jstl 3.0 (+ jakarta.servlet.jsp.jstl-api)");
        add("^javax\\.mail:.*|^com\\.sun\\.mail:javax\\.mail:.*|^(javax\\.)?mail-1\\.", "JavaMail 1.x",
                "Jakarta Mail 2.1 (org.eclipse.angus:angus-mail)");
        add("^javax\\.activation:.*|^activation-1\\.|^com\\.sun\\.activation:javax\\.activation:.*",
                "JavaBeans Activation", "jakarta.activation-api 2.1 (+ angus-activation)");
        add("^javax\\.xml\\.bind:jaxb-api:.*|^jaxb-api-2\\.|^com\\.sun\\.xml\\.bind:jaxb-impl:2\\..*", "JAXB 2.x",
                "jakarta.xml.bind-api 4.0 + org.glassfish.jaxb:jaxb-runtime 4.0");
        add("^javax\\.annotation:javax\\.annotation-api:.*|^javax\\.annotation-api-", "javax.annotation-api",
                "jakarta.annotation-api (provided by Tomcat; remove from WEB-INF/lib)");
        add("^ch\\.qos\\.logback:logback-access:1\\..*", "logback-access 1.x", "logback-access-tomcat 2.x");
        add("^org\\.apache\\.logging\\.log4j:log4j-web:.*|^log4j-web-", "log4j-web (javax)", "log4j-jakarta-web");
        add("^org\\.tuckey:urlrewritefilter:4\\..*|^urlrewritefilter-4\\.", "UrlRewriteFilter 4", "UrlRewriteFilter 5");
        add("^io\\.springfox:.*", "Springfox", "springdoc-openapi 2.x (Springfox has no Jakarta release)");
        add("^net\\.bull\\.javamelody:javamelody-core:1\\..*", "JavaMelody 1.x", "JavaMelody 2.x");
        add("^org\\.apache\\.tiles:.*", "Apache Tiles", "no Jakarta release (retired); consider Thymeleaf layouts");
        add("^org\\.sitemesh:.*:3\\.0\\..*|^opensymphony:sitemesh:.*", "SiteMesh 2/3.0", "SiteMesh 3.2");
    }

    /** Advice for a jar, or null when nothing is known. */
    public static Advice adviceFor(ArchiveScanner.JarInfo j) {
        String coords = j.coordinates();
        String name = j.fileName();
        for (Advice a : ADVICE) {
            if ((coords != null && a.match.matcher(coords).find()) || a.match.matcher(name).find()) {
                return a;
            }
        }
        return null;
    }

    private static final Pattern CONTAINER_API = Pattern.compile("^(javax\\.servlet-api|servlet-api|jsp-api|"
            + "javax\\.servlet\\.jsp-api|el-api|javax\\.el-api|jakarta\\.servlet-api|jakarta\\.servlet\\.jsp-api|"
            + "jakarta\\.el-api|websocket-api|javax\\.websocket-api|jakarta\\.websocket-api|tomcat-servlet-api|"
            + "tomcat-jsp-api|tomcat-el-api|tomcat-embed-core|tomcat-embed-el|tomcat-embed-websocket|tomcat-catalina|"
            + "tomcat-coyote|tomcat-juli|tomcat-util|tomcat-api|tomcat-jasper|tomcat-jasper-el)$");

    /** Container API or Tomcat implementation jars that do not belong in WEB-INF/lib of a WAR. */
    public static boolean isContainerJar(ArchiveScanner.JarInfo j) {
        String a = j.artifactId;
        if (a == null) {
            String n = j.fileName().replaceAll("\\.jar$", "");
            a = n.replaceAll("-\\d.*$", "");
        }
        return CONTAINER_API.matcher(a).matches();
    }

    private static final Pattern STOCK_LIB = Pattern.compile("^(annotations-api|catalina|catalina-ant|catalina-ha|"
            + "catalina-ssi|catalina-storeconfig|catalina-tribes|ecj-[\\d.]+|el-api|jasper|jasper-el|jaspic-api|jsp-api|"
            + "servlet-api|tomcat-api|tomcat-coyote|tomcat-coyote-ffm|tomcat-dbcp|tomcat-i18n-[a-zA-Z_-]+|tomcat-jdbc|"
            + "tomcat-jni|tomcat-util|tomcat-util-scan|tomcat-websocket|websocket-api|websocket-client-api|"
            + "jakartaee-migration(-[\\d.]+)?(-shaded)?)\\.jar$");

    /** Jars shipped with Tomcat itself in lib/. */
    public static boolean isStockLib(String fileName) {
        return STOCK_LIB.matcher(fileName).matches();
    }

    private static final Pattern VERSION_SPECIFIC = Pattern.compile("^(catalina-jmx-remote|tomcat-juli-adapters|"
            + "catalina-ws|tomcat-extras-juli|tomcat-juli-log4j|log4j-juli)[\\w.-]*\\.jar$");

    /** Extra jars that exist for one specific Tomcat version and must be replaced, not copied. */
    public static boolean isVersionSpecificExtra(String fileName) {
        return VERSION_SPECIFIC.matcher(fileName).matches();
    }

    /** Embedded Tomcat line used by a Spring Boot version (major.minor). */
    public static String tomcatLineForSpringBoot(String sbVersion) {
        if (sbVersion == null) {
            return null;
        }
        String[] p = sbVersion.split("\\.");
        int major = Integer.parseInt(p[0].replaceAll("\\D.*", ""));
        int minor = p.length > 1 ? Integer.parseInt(p[1].replaceAll("\\D.*", "")) : 0;
        if (major >= 4) {
            return "11.0";
        }
        if (major == 3) {
            return "10.1";
        }
        if (major == 2 && minor >= 2) {
            return "9.0";
        }
        return "8.5";
    }

    /** Spring Boot line to use for a target Tomcat line. */
    public static String springBootForTomcat(String tomcatLine) {
        switch (tomcatLine) {
            case "11.0":
                return "4.0";
            case "10.1":
                return "3.5";
            default:
                return "2.7";
        }
    }
}

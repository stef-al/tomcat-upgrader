package io.github.tomcatupgrader.rules;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.util.FileUtil;
import io.github.tomcatupgrader.xml.XmlElement;

/**
 * Version data generated from the Tomcat sources: documented attributes per configuration element (from
 * webapps/docs/config) and the Tomcat classes that exist in each release line.
 */
public final class KnowledgeBase {

    private static final Map<String, Map<String, Set<String>>> ATTRS = new HashMap<>();
    private static final Map<String, Set<String>> CLASSES = new HashMap<>();

    private KnowledgeBase() {
    }

    private static synchronized Map<String, Set<String>> attrs(String name) {
        return ATTRS.computeIfAbsent(name, n -> {
            Map<String, Set<String>> m = new HashMap<>();
            String text = FileUtil.readResource("attrs/" + n + ".tsv");
            if (text != null) {
                for (String line : text.split("\n")) {
                    String[] p = line.trim().split("\t");
                    if (p.length == 2) {
                        m.put(p[0], new HashSet<>(List.of(p[1].split(","))));
                    }
                }
            }
            return m;
        });
    }

    private static String modelLine(TomcatVersion v) {
        if (v.major() >= 11) {
            return "11.0";
        }
        if (v.major() == 10) {
            return "10.1";
        }
        return "9.0";
    }

    /** Model keys that describe the attributes of an element, most specific first. */
    public static List<String> keysFor(XmlElement e) {
        List<String> keys = new ArrayList<>();
        String n = e.localName();
        String cn = e.attr("className");
        switch (n) {
            case "Connector": {
                String p = e.attr("protocol", "HTTP/1.1");
                keys.add(p.toUpperCase().contains("AJP") ? "Connector#ajp" : "Connector#http");
                break;
            }
            case "UpgradeProtocol":
                keys.add("UpgradeProtocol#" + cn);
                break;
            case "Valve":
                keys.add("Valve#" + cn);
                break;
            case "Realm":
                keys.add("Realm#" + cn);
                keys.add("Realm#org.apache.catalina.Realm");
                break;
            case "Listener":
                keys.add("Listener#" + cn);
                keys.add("Listener#org.apache.catalina.LifecycleListener");
                break;
            case "Manager":
                keys.add("Manager#" + (cn == null ? "org.apache.catalina.session.StandardManager" : cn));
                keys.add("Manager");
                keys.add("Manager#*common*");
                keys.add("Manager#org.apache.catalina.Manager");
                break;
            case "Store":
                keys.add("Manager#" + cn);
                keys.add("Manager#org.apache.catalina.Store");
                break;
            case "CookieProcessor":
                if (cn != null) {
                    keys.add("CookieProcessor#" + cn);
                }
                keys.add("CookieProcessor");
                keys.add("CookieProcessor#org.apache.tomcat.util.http.CookieProcessor");
                break;
            case "CredentialHandler":
                if (cn != null) {
                    keys.add("CredentialHandler#" + cn);
                }
                keys.add("CredentialHandler");
                keys.add("CredentialHandler#org.apache.catalina.CredentialHandler");
                break;
            case "PreResources":
            case "JarResources":
            case "PostResources":
                keys.add("Resources");
                break;
            default:
                keys.add(n);
        }
        return keys;
    }

    /** True if the primary model key of the element is described for the given version. */
    public static boolean knows(XmlElement e, TomcatVersion v) {
        Map<String, Set<String>> m = attrs(modelLine(v));
        for (String k : keysFor(e)) {
            if (m.containsKey(k)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the attribute is documented for this element in the given version. */
    public static boolean documented(XmlElement e, String attr, TomcatVersion v) {
        return documentedIn(attrs(modelLine(v)), e, attr);
    }

    /** Whether the attribute was documented for this element in any Tomcat 9.0 - 11.0 release. */
    public static boolean everDocumented(XmlElement e, String attr) {
        return documentedIn(attrs("history"), e, attr);
    }

    private static boolean documentedIn(Map<String, Set<String>> model, XmlElement e, String attr) {
        if (attr.equals("className") || attr.contains(":") || attr.startsWith("xmlns")) {
            return true;
        }
        for (String k : keysFor(e)) {
            Set<String> s = model.get(k);
            if (s != null && s.contains(attr)) {
                return true;
            }
        }
        return false;
    }

    private static synchronized Set<String> classes(String line) {
        return CLASSES.computeIfAbsent(line, l -> {
            Set<String> s = new HashSet<>();
            String text = FileUtil.readResource("classes/" + l + ".txt");
            if (text != null) {
                for (String c : text.split("\n")) {
                    if (!c.isBlank()) {
                        s.add(c.trim().replace('/', '.'));
                    }
                }
            }
            return s;
        });
    }

    /** Whether a Tomcat class (binary or dotted name) exists in the given version's sources. */
    public static boolean tomcatClassExists(String className, TomcatVersion v) {
        String c = className.replace('/', '.');
        int dollar = c.indexOf('$');
        if (dollar > 0) {
            c = c.substring(0, dollar);
        }
        return classes(modelLine(v)).contains(c);
    }

    /** Whether the class name belongs to a Tomcat-owned package. */
    public static boolean isTomcatPackage(String className) {
        String c = className.replace('/', '.');
        return c.startsWith("org.apache.catalina.") || c.startsWith("org.apache.coyote.")
                || c.startsWith("org.apache.tomcat.") || c.startsWith("org.apache.jasper.")
                || c.startsWith("org.apache.naming.") || c.startsWith("org.apache.juli.")
                || c.startsWith("org.apache.el.");
    }

    /** Whether the class existed in any line known to this tool (i.e. it is a real Tomcat class). */
    public static boolean knownTomcatClass(String className) {
        String c = className.replace('/', '.');
        int dollar = c.indexOf('$');
        if (dollar > 0) {
            c = c.substring(0, dollar);
        }
        return classes("9.0").contains(c) || classes("10.1").contains(c) || classes("11.0").contains(c);
    }
}

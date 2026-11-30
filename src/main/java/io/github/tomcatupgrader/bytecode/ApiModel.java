package io.github.tomcatupgrader.bytecode;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import io.github.tomcatupgrader.util.FileUtil;

/**
 * The public Servlet / Pages / EL / WebSocket / Authentication / Annotations API of one Tomcat release line,
 * generated from the Tomcat sources. Used to find references an application makes to API classes or members that
 * no longer exist in the target version (they fail at runtime with NoClassDefFoundError / NoSuchMethodError).
 */
public final class ApiModel {

    public enum Status {
        OK, MISSING_CLASS, MISSING_MEMBER, NOT_API
    }

    private static final Set<String> OBJECT_METHODS = Set.of("equals", "hashCode", "toString", "getClass", "notify",
            "notifyAll", "wait", "clone", "finalize");

    private static final Map<String, ApiModel> CACHE = new HashMap<>();

    private final String line;
    private final Map<String, String[]> supertypes = new HashMap<>();
    private final Set<String> members = new HashSet<>();
    private final Set<String> deprecated = new HashSet<>();

    private ApiModel(String line) {
        this.line = line;
    }

    /** Loads the model for a release line ({@code 9.0}, {@code 10.1}, {@code 11.0}); null if not bundled. */
    public static synchronized ApiModel forLine(String line) {
        if (CACHE.containsKey(line)) {
            return CACHE.get(line);
        }
        String text = FileUtil.readResource("api/" + line + ".txt");
        ApiModel m = null;
        if (text != null) {
            m = new ApiModel(line);
            for (String l : text.split("\n")) {
                String[] p = l.trim().split(" ");
                if (p.length < 4) {
                    continue;
                }
                boolean dep = p[p.length - 1].equals("D");
                if (p[0].equals("C")) {
                    java.util.List<String> sts = new java.util.ArrayList<>();
                    if (!p[3].equals("-")) {
                        sts.add(p[3]);
                    }
                    if (p.length > 4 && !p[4].equals("D") && !p[4].equals("-")) {
                        sts.addAll(java.util.Arrays.asList(p[4].split(",")));
                    }
                    String[] st = sts.toArray(new String[0]);
                    m.supertypes.put(p[1], st);
                    if (dep) {
                        m.deprecated.add(p[1]);
                    }
                } else {
                    String key = p[1] + "#" + p[2] + "#" + p[3];
                    m.members.add(key);
                    if (dep) {
                        m.deprecated.add(key);
                    }
                }
            }
        }
        CACHE.put(line, m);
        return m;
    }

    public String line() {
        return line;
    }

    /**
     * Whether the internal class name falls within the packages covered by this model: container API packages that
     * Tomcat 9.0, 10.1 or 11.0 ship. Packages such as jakarta.servlet.jsp.jstl live in the same namespace but come
     * from the application's own jars, so they are not judged.
     */
    public boolean covers(String internalName) {
        String n = line.equals("9.0") ? internalName.replace("javax/", "jakarta/") : internalName;
        if (!Namespaces.isContainerApi(n) || n.startsWith("jakarta/annotation/processing")) {
            return false;
        }
        int slash = n.lastIndexOf('/');
        return slash > 0 && knownPackages().contains(n.substring(0, slash));
    }

    private static Set<String> knownPackages;

    /** Packages (jakarta form) of every bundled model. */
    private static synchronized Set<String> knownPackages() {
        if (knownPackages == null) {
            Set<String> s = new HashSet<>();
            for (String l : new String[] {"9.0", "10.1", "11.0"}) {
                ApiModel m = forLine(l);
                if (m == null) {
                    continue;
                }
                for (String c : m.supertypes.keySet()) {
                    int slash = c.lastIndexOf('/');
                    if (slash > 0) {
                        s.add(l.equals("9.0") ? c.substring(0, slash).replace("javax/", "jakarta/")
                                : c.substring(0, slash));
                    }
                }
            }
            knownPackages = s;
        }
        return knownPackages;
    }

    public boolean hasClass(String internalName) {
        return supertypes.containsKey(outer(internalName)) || supertypes.containsKey(internalName);
    }

    public Status checkClass(String internalName) {
        if (!covers(internalName)) {
            return Status.NOT_API;
        }
        return hasClass(internalName) ? Status.OK : Status.MISSING_CLASS;
    }

    public Status check(ClassFile.MemberRef ref) {
        if (!covers(ref.owner)) {
            return Status.NOT_API;
        }
        if (!supertypes.containsKey(ref.owner)) {
            return hasClass(ref.owner) ? Status.OK : Status.MISSING_CLASS;
        }
        if (ref.method && ref.name.equals("<init>")) {
            return members.contains(ref.owner + "#<init>#" + ref.descriptor) ? Status.OK : Status.MISSING_MEMBER;
        }
        Deque<String> todo = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        todo.add(ref.owner);
        boolean reachedOther = false;
        while (!todo.isEmpty()) {
            String c = todo.poll();
            if (!seen.add(c)) {
                continue;
            }
            String[] st = supertypes.get(c);
            if (st == null) {
                if (!c.equals("java/lang/Object")) {
                    reachedOther = true;
                }
                continue;
            }
            if (members.contains(c + "#" + ref.name + "#" + ref.descriptor)) {
                return Status.OK;
            }
            for (String s : st) {
                if (!s.isEmpty()) {
                    todo.add(s);
                }
            }
        }
        if (ref.method && OBJECT_METHODS.contains(ref.name)) {
            return Status.OK;
        }
        return reachedOther ? Status.OK : Status.MISSING_MEMBER;
    }

    public boolean isDeprecated(ClassFile.MemberRef ref) {
        return deprecated.contains(ref.owner + "#" + ref.name + "#" + ref.descriptor) || deprecated.contains(ref.owner);
    }

    private static String outer(String internalName) {
        int i = internalName.indexOf('$');
        return i < 0 ? internalName : internalName.substring(0, i);
    }
}

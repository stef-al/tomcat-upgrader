import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** Dumps the public/protected API of compiled classes: java ApiDump.java <classesDir> <out> */
public class ApiDump {
    static String desc(Class<?> c) {
        if (c.isPrimitive()) {
            if (c == void.class) return "V"; if (c == int.class) return "I"; if (c == long.class) return "J";
            if (c == boolean.class) return "Z"; if (c == byte.class) return "B"; if (c == char.class) return "C";
            if (c == short.class) return "S"; if (c == float.class) return "F"; if (c == double.class) return "D";
        }
        if (c.isArray()) return "[" + desc(c.getComponentType());
        return "L" + c.getName().replace('.', '/') + ";";
    }
    static String mdesc(Class<?>[] p, Class<?> r) {
        return "(" + Arrays.stream(p).map(ApiDump::desc).collect(Collectors.joining()) + ")" + desc(r);
    }
    public static void main(String[] a) throws Exception {
        Path root = Paths.get(a[0]);
        List<String> names;
        try (Stream<Path> s = Files.walk(root)) {
            names = s.filter(p -> p.toString().endsWith(".class"))
                .map(p -> root.relativize(p).toString().replace(File.separatorChar, '/'))
                .map(n -> n.substring(0, n.length() - 6)).sorted().collect(Collectors.toList());
        }
        URLClassLoader cl = new URLClassLoader(new URL[] { Paths.get(a[2]).toUri().toURL() }, ApiDump.class.getClassLoader());
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(Paths.get(a[1])))) {
            for (String n : names) {
                Class<?> c;
                try { c = Class.forName(n.replace('/', '.'), false, cl); } catch (Throwable t) { System.err.println("skip " + n + " " + t); continue; }
                int cm = c.getModifiers();
                boolean visible = Modifier.isPublic(cm) || (c.getDeclaringClass() != null && Modifier.isProtected(cm));
                if (!visible || c.isAnonymousClass() || c.isSynthetic()) continue;
                String kind = c.isAnnotation() ? "annotation" : c.isInterface() ? "interface" : c.isEnum() ? "enum" : "class";
                String sup = c.getSuperclass() == null ? "-" : c.getSuperclass().getName().replace('.', '/');
                String ifs = Arrays.stream(c.getInterfaces()).map(i -> i.getName().replace('.', '/')).collect(Collectors.joining(","));
                w.println("C " + n + " " + kind + " " + sup + " " + (ifs.isEmpty() ? "-" : ifs) + (c.isAnnotationPresent(Deprecated.class) ? " D" : ""));
                for (Field f : c.getDeclaredFields()) {
                    int m = f.getModifiers(); if (!(Modifier.isPublic(m) || Modifier.isProtected(m)) || f.isSynthetic()) continue;
                    w.println("F " + n + " " + f.getName() + " " + desc(f.getType()) + (f.isAnnotationPresent(Deprecated.class) ? " D" : ""));
                }
                for (Constructor<?> k : c.getDeclaredConstructors()) {
                    int m = k.getModifiers(); if (!(Modifier.isPublic(m) || Modifier.isProtected(m)) || k.isSynthetic()) continue;
                    w.println("M " + n + " <init> " + mdesc(k.getParameterTypes(), void.class) + (k.isAnnotationPresent(Deprecated.class) ? " D" : ""));
                }
                for (Method k : c.getDeclaredMethods()) {
                    int m = k.getModifiers(); if (!(Modifier.isPublic(m) || Modifier.isProtected(m)) || k.isSynthetic() || k.isBridge()) continue;
                    w.println("M " + n + " " + k.getName() + " " + mdesc(k.getParameterTypes(), k.getReturnType()) + (k.isAnnotationPresent(Deprecated.class) ? " D" : ""));
                }
            }
        }
    }
}

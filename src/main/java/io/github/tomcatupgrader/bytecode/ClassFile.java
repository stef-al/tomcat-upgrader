package io.github.tomcatupgrader.bytecode;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Just enough of a class file reader to find what a class refers to: classes, fields, methods and string constants.
 */
public final class ClassFile {

    /** A field or method reference from the constant pool. */
    public static final class MemberRef {
        public final String owner;
        public final String name;
        public final String descriptor;
        public final boolean method;

        MemberRef(String owner, String name, String descriptor, boolean method) {
            this.owner = owner;
            this.name = name;
            this.descriptor = descriptor;
            this.method = method;
        }

        public static MemberRef of(String owner, String name, String descriptor, boolean method) {
            return new MemberRef(owner, name, descriptor, method);
        }

        @Override
        public String toString() {
            return owner.replace('/', '.') + (method ? "." + name + descriptor : "#" + name);
        }
    }

    private static final Pattern DESC_CLASS = Pattern.compile("L([^;<>]+);");

    private String name;
    private String superName;
    private final List<String> interfaces = new ArrayList<>();
    private int majorVersion;
    private final Set<String> classRefs = new LinkedHashSet<>();
    private final List<MemberRef> memberRefs = new ArrayList<>();
    private final List<String> strings = new ArrayList<>();
    private final List<String> utf8 = new ArrayList<>();

    private ClassFile() {
    }

    public static boolean isClassFile(byte[] b) {
        return b.length > 10 && (b[0] & 0xff) == 0xCA && (b[1] & 0xff) == 0xFE && (b[2] & 0xff) == 0xBA
                && (b[3] & 0xff) == 0xBE;
    }

    public static ClassFile parse(byte[] bytes) throws IOException {
        ClassFile cf = new ClassFile();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != 0xCAFEBABE) {
                throw new IOException("Not a class file");
            }
            in.readUnsignedShort();
            cf.majorVersion = in.readUnsignedShort();
            int count = in.readUnsignedShort();
            Object[] pool = new Object[count];
            int[] tags = new int[count];
            for (int i = 1; i < count; i++) {
                int tag = in.readUnsignedByte();
                tags[i] = tag;
                switch (tag) {
                    case 1:
                        pool[i] = in.readUTF();
                        break;
                    case 3:
                    case 4:
                        in.readInt();
                        break;
                    case 5:
                    case 6:
                        in.readLong();
                        i++;
                        break;
                    case 7:
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        pool[i] = in.readUnsignedShort();
                        break;
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        pool[i] = new int[] {in.readUnsignedShort(), in.readUnsignedShort()};
                        break;
                    case 15:
                        in.readUnsignedByte();
                        in.readUnsignedShort();
                        break;
                    default:
                        throw new IOException("Unknown constant pool tag " + tag);
                }
            }
            in.readUnsignedShort();
            int thisIdx = in.readUnsignedShort();
            int superIdx = in.readUnsignedShort();
            cf.name = className(pool, thisIdx);
            cf.superName = superIdx == 0 ? null : className(pool, superIdx);
            int ic = in.readUnsignedShort();
            for (int i = 0; i < ic; i++) {
                cf.interfaces.add(className(pool, in.readUnsignedShort()));
            }
            for (int i = 1; i < count; i++) {
                switch (tags[i]) {
                    case 1:
                        cf.utf8.add((String) pool[i]);
                        break;
                    case 7: {
                        String n = (String) pool[(Integer) pool[i]];
                        if (n.startsWith("[")) {
                            addDescriptorClasses(cf.classRefs, n);
                        } else {
                            cf.classRefs.add(n);
                        }
                        break;
                    }
                    case 8:
                        cf.strings.add((String) pool[(Integer) pool[i]]);
                        break;
                    case 9:
                    case 10:
                    case 11: {
                        int[] ref = (int[]) pool[i];
                        String owner = className(pool, ref[0]);
                        int[] nat = (int[]) pool[ref[1]];
                        String n = (String) pool[nat[0]];
                        String d = (String) pool[nat[1]];
                        if (owner.startsWith("[")) {
                            break;
                        }
                        cf.memberRefs.add(new MemberRef(owner, n, d, tags[i] != 9));
                        addDescriptorClasses(cf.classRefs, d);
                        break;
                    }
                    case 12: {
                        int[] nat = (int[]) pool[i];
                        addDescriptorClasses(cf.classRefs, (String) pool[nat[1]]);
                        break;
                    }
                    case 16:
                        addDescriptorClasses(cf.classRefs, (String) pool[(Integer) pool[i]]);
                        break;
                    default:
                        break;
                }
            }
            // descriptors and signatures of declared fields/methods are plain UTF8 entries
            for (String u : cf.utf8) {
                if ((u.startsWith("(") || u.startsWith("L") || u.startsWith("[") || u.startsWith("<"))
                        && u.indexOf(';') > 0) {
                    addDescriptorClasses(cf.classRefs, u);
                }
            }
        }
        return cf;
    }

    private static String className(Object[] pool, int classIdx) {
        return (String) pool[(Integer) pool[classIdx]];
    }

    private static void addDescriptorClasses(Set<String> out, String desc) {
        Matcher m = DESC_CLASS.matcher(desc);
        while (m.find()) {
            out.add(m.group(1));
        }
    }

    public String name() {
        return name;
    }

    public String superName() {
        return superName;
    }

    public List<String> interfaces() {
        return interfaces;
    }

    /** Class file major version (52 = Java 8, 55 = 11, 61 = 17, 65 = 21). */
    public int majorVersion() {
        return majorVersion;
    }

    public int javaVersion() {
        return majorVersion - 44;
    }

    public Set<String> classRefs() {
        return classRefs;
    }

    public List<MemberRef> memberRefs() {
        return memberRefs;
    }

    public List<String> strings() {
        return strings;
    }

    /** All UTF8 constants (names, descriptors, strings). */
    public List<String> utf8() {
        return utf8;
    }
}

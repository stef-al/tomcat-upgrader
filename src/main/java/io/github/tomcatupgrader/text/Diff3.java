package io.github.tomcatupgrader.text;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Line based diff (Myers) and three-way merge. Used to carry customizations of text files (for example
 * {@code catalina.policy}) from the stock file of the old version onto the stock file of the new version.
 */
public final class Diff3 {

    private Diff3() {
    }

    /** A change replacing lines [baseStart, baseEnd) of the base with {@code lines}. */
    public static final class Hunk {
        public final int baseStart;
        public final int baseEnd;
        public final List<String> lines;

        Hunk(int baseStart, int baseEnd, List<String> lines) {
            this.baseStart = baseStart;
            this.baseEnd = baseEnd;
            this.lines = lines;
        }

        @Override
        public String toString() {
            return "[" + baseStart + "," + baseEnd + ")->" + lines;
        }
    }

    /** Result of a merge: the merged lines and the number of conflicting regions. */
    public static final class Result {
        public final List<String> lines;
        public final int conflicts;

        Result(List<String> lines, int conflicts) {
            this.lines = lines;
            this.conflicts = conflicts;
        }
    }

    public static List<String> lines(String text) {
        String t = text.replace("\r\n", "\n");
        if (t.endsWith("\n")) {
            t = t.substring(0, t.length() - 1);
        }
        return t.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(t.split("\n", -1)));
    }

    /** Computes the hunks that turn {@code a} into {@code b} using Myers' O(ND) algorithm. */
    public static List<Hunk> diff(List<String> a, List<String> b) {
        int n = a.size();
        int m = b.size();
        int max = n + m;
        int offset = max + 1;
        int[] v = new int[2 * max + 3];
        List<int[]> trace = new ArrayList<>();
        int dFinal = -1;
        outer:
        for (int d = 0; d <= max; d++) {
            trace.add(v.clone());
            for (int k = -d; k <= d; k += 2) {
                int x;
                if (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) {
                    x = v[offset + k + 1];
                } else {
                    x = v[offset + k - 1] + 1;
                }
                int y = x - k;
                while (x < n && y < m && a.get(x).equals(b.get(y))) {
                    x++;
                    y++;
                }
                v[offset + k] = x;
                if (x >= n && y >= m) {
                    dFinal = d;
                    break outer;
                }
            }
        }
        // backtrack into a list of edit operations
        List<int[]> ops = new ArrayList<>(); // {type, aIndex, bIndex} type 0 = equal, 1 = delete a, 2 = insert b
        int x = n;
        int y = m;
        for (int d = dFinal; d > 0; d--) {
            int[] vd = trace.get(d);
            int k = x - y;
            int prevK;
            if (k == -d || (k != d && vd[offset + k - 1] < vd[offset + k + 1])) {
                prevK = k + 1;
            } else {
                prevK = k - 1;
            }
            int prevX = vd[offset + prevK];
            int prevY = prevX - prevK;
            while (x > prevX && y > prevY) {
                ops.add(new int[] {0, x - 1, y - 1});
                x--;
                y--;
            }
            if (x == prevX) {
                ops.add(new int[] {2, x, y - 1});
            } else {
                ops.add(new int[] {1, x - 1, y});
            }
            x = prevX;
            y = prevY;
        }
        while (x > 0 && y > 0) {
            ops.add(new int[] {0, x - 1, y - 1});
            x--;
            y--;
        }
        java.util.Collections.reverse(ops);
        List<Hunk> hunks = new ArrayList<>();
        int i = 0;
        while (i < ops.size()) {
            if (ops.get(i)[0] == 0) {
                i++;
                continue;
            }
            int baseStart = -1;
            List<String> added = new ArrayList<>();
            int baseEnd = -1;
            int insertPos = -1;
            while (i < ops.size() && ops.get(i)[0] != 0) {
                int[] op = ops.get(i);
                if (op[0] == 1) {
                    if (baseStart < 0) {
                        baseStart = op[1];
                    }
                    baseEnd = op[1] + 1;
                } else {
                    if (insertPos < 0) {
                        insertPos = op[1];
                    }
                    added.add(b.get(op[2]));
                }
                i++;
            }
            if (baseStart < 0) {
                baseStart = insertPos;
                baseEnd = insertPos;
            }
            hunks.add(new Hunk(baseStart, baseEnd, added));
        }
        return hunks;
    }

    /**
     * Three-way merge. Non-overlapping changes from both sides are combined. Overlapping changes count as a conflict
     * and are resolved in favour of {@code mine} (the user's customization), with the other side kept as a comment
     * using {@code commentPrefix} when it is non-null.
     */
    public static Result merge(List<String> base, List<String> mine, List<String> theirs, String commentPrefix) {
        List<Hunk> hm = diff(base, mine);
        List<Hunk> ht = diff(base, theirs);
        List<String> out = new ArrayList<>();
        int conflicts = 0;
        int pos = 0;
        int im = 0;
        int it = 0;
        while (im < hm.size() || it < ht.size()) {
            Hunk m = im < hm.size() ? hm.get(im) : null;
            Hunk t = it < ht.size() ? ht.get(it) : null;
            Hunk first = m == null ? t : t == null ? m : (m.baseStart <= t.baseStart ? m : t);
            int regionStart = first.baseStart;
            int regionEnd = first.baseEnd;
            List<Hunk> ms = new ArrayList<>();
            List<Hunk> ts = new ArrayList<>();
            boolean grew = true;
            while (grew) {
                grew = false;
                while (im < hm.size() && overlaps(hm.get(im), regionStart, regionEnd)) {
                    Hunk h = hm.get(im++);
                    ms.add(h);
                    regionEnd = Math.max(regionEnd, h.baseEnd);
                    regionStart = Math.min(regionStart, h.baseStart);
                    grew = true;
                }
                while (it < ht.size() && overlaps(ht.get(it), regionStart, regionEnd)) {
                    Hunk h = ht.get(it++);
                    ts.add(h);
                    regionEnd = Math.max(regionEnd, h.baseEnd);
                    regionStart = Math.min(regionStart, h.baseStart);
                    grew = true;
                }
            }
            out.addAll(base.subList(pos, regionStart));
            List<String> mineRegion = apply(base, regionStart, regionEnd, ms);
            List<String> theirsRegion = apply(base, regionStart, regionEnd, ts);
            if (ms.isEmpty()) {
                out.addAll(theirsRegion);
            } else if (ts.isEmpty() || mineRegion.equals(theirsRegion)) {
                out.addAll(mineRegion);
            } else {
                conflicts++;
                if (commentPrefix != null) {
                    out.add(commentPrefix + " tomcat-upgrader: merge conflict, keeping your version; new default was:");
                    for (String s : theirsRegion) {
                        out.add(commentPrefix + " " + s);
                    }
                }
                out.addAll(mineRegion);
            }
            pos = regionEnd;
        }
        out.addAll(base.subList(pos, base.size()));
        return new Result(out, conflicts);
    }

    private static boolean overlaps(Hunk h, int start, int end) {
        if (h.baseStart == h.baseEnd && start == end) {
            return h.baseStart == start;
        }
        if (h.baseStart == h.baseEnd) {
            return h.baseStart >= start && h.baseStart <= end;
        }
        if (start == end) {
            return start >= h.baseStart && start <= h.baseEnd;
        }
        return h.baseStart < end && start < h.baseEnd;
    }

    private static List<String> apply(List<String> base, int start, int end, List<Hunk> hunks) {
        List<String> out = new ArrayList<>();
        int p = start;
        for (Hunk h : hunks) {
            out.addAll(base.subList(p, h.baseStart));
            out.addAll(h.lines);
            p = h.baseEnd;
        }
        out.addAll(base.subList(p, end));
        return out;
    }

    public static String join(List<String> lines, String sep, boolean trailingNewline) {
        String s = String.join(sep, lines);
        return trailingNewline ? s + sep : s;
    }
}

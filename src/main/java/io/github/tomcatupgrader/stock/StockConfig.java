package io.github.tomcatupgrader.stock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.github.tomcatupgrader.core.TomcatVersion;
import io.github.tomcatupgrader.util.FileUtil;

/**
 * Pristine configuration files of every Tomcat 9.0, 10.0, 10.1 and 11.0 release (taken from the Apache Tomcat git
 * tags and bundled de-duplicated). Knowing the stock file of the exact old version makes it possible to tell which
 * lines a user changed, so the customizations can be re-applied on the stock file of the new version.
 */
public final class StockConfig {

    private static StockConfig bundled;

    /** version -> (path -> blob id). */
    private final Map<TomcatVersion, Map<String, String>> index = new TreeMap<>();
    private final Map<String, String> blobCache = new HashMap<>();
    private final Path overrideDir;

    private StockConfig(Path overrideDir) {
        this.overrideDir = overrideDir;
        String idx = FileUtil.readResource("stock-conf/index.tsv");
        if (idx == null) {
            return;
        }
        for (String line : idx.split("\n")) {
            String[] p = line.trim().split("\t");
            if (p.length != 3 || !TomcatVersion.isValid(p[0])) {
                continue;
            }
            index.computeIfAbsent(TomcatVersion.parse(p[0]), k -> new HashMap<>()).put(p[1], p[2]);
        }
    }

    public static synchronized StockConfig bundled() {
        if (bundled == null) {
            bundled = new StockConfig(null);
        }
        return bundled;
    }

    /**
     * A stock config that prefers files from an extracted distribution (e.g. the downloaded target) over the bundled
     * snapshots.
     */
    public static StockConfig withDistribution(Path catalinaHome) {
        return new StockConfig(catalinaHome);
    }

    /** The version whose stock files are used for {@code v}: itself if known, else the closest older one. */
    public TomcatVersion resolve(TomcatVersion v) {
        if (index.containsKey(v)) {
            return v;
        }
        TomcatVersion best = null;
        for (TomcatVersion k : index.keySet()) {
            if (k.line().equals(v.line()) && k.compareTo(v) <= 0) {
                best = k;
            }
        }
        if (best == null) {
            for (TomcatVersion k : index.keySet()) {
                if (k.line().equals(v.line())) {
                    best = k;
                    break;
                }
            }
        }
        return best;
    }

    /**
     * Stock content of a file such as {@code server.xml} (conf files are named without directory) or
     * {@code webapps/manager/META-INF/context.xml}. Returns null if unknown.
     */
    public String get(TomcatVersion v, String path) {
        if (overrideDir != null) {
            Path p = overrideDir.resolve(path.startsWith("webapps/") ? path : "conf/" + path);
            if (Files.isRegularFile(p)) {
                try {
                    return FileUtil.read(p);
                } catch (IOException e) {
                    // fall back to bundled data
                }
            }
        }
        TomcatVersion r = resolve(v);
        if (r == null) {
            return null;
        }
        String blob = index.get(r).get(path);
        return blob == null ? null : blob(blob);
    }

    public boolean isExact(TomcatVersion v) {
        return index.containsKey(v);
    }

    private synchronized String blob(String id) {
        return blobCache.computeIfAbsent(id, k -> FileUtil.readResource("stock-conf/blobs/" + k));
    }

    /** Versions whose stock file at {@code path} is identical (ignoring line endings) to {@code content}. */
    public List<TomcatVersion> versionsMatching(String path, String content) {
        String norm = content.replace("\r\n", "\n");
        List<TomcatVersion> out = new ArrayList<>();
        Map<String, Boolean> matchByBlob = new HashMap<>();
        for (Map.Entry<TomcatVersion, Map<String, String>> e : index.entrySet()) {
            String id = e.getValue().get(path);
            if (id == null) {
                continue;
            }
            boolean match = matchByBlob.computeIfAbsent(id, k -> {
                String b = blob(k);
                return b != null && b.replace("\r\n", "\n").equals(norm);
            });
            if (match) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    public List<TomcatVersion> knownVersions() {
        return new ArrayList<>(index.keySet());
    }

    /** Latest bundled version of a release line, e.g. {@code 11.0}. */
    public TomcatVersion latest(String line) {
        TomcatVersion best = null;
        for (TomcatVersion k : index.keySet()) {
            if (k.line().equals(line) && !k.isMilestone()) {
                best = k;
            }
        }
        return best;
    }
}

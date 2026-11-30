# Knowledge data generators

The rules of tomcat-upgrader are driven by data files under
`src/main/resources/io/github/tomcatupgrader/`. They were produced from the Apache Tomcat git repository
(`https://github.com/apache/tomcat`, one tag per release) with the scripts in this folder. Re-run them when a new
Tomcat release appears, then update the `KNOWN_LATEST_*` constants in `Version.java`.

All scripts read a local clone and write files; run Python with `-I` and pass the clone as an argument.

| Output | Script | What it holds |
|---|---|---|
| `stock-conf/index.tsv`, `stock-conf/blobs/` | `stock_conf_index.py <tomcat-git> index.tsv`, then `git cat-file blob <sha>` for every distinct hash | The stock `conf/` files (and the manager/host-manager descriptors) of every 9.0, 10.0, 10.1 and 11.0 tag. They are the common ancestor of the three-way merges. |
| `attrs/<line>.tsv`, `attrs/history.tsv` | `extract_docs.py <tomcat-git> docs.json <tags...>`, then `attr_model.py docs.json <tag> out.tsv` | Documented attributes per configuration element (`webapps/docs/config/*.xml`) for the newest tag of each line; `history.tsv` is the union over all tags, used to tell "removed" from "never existed". |
| `api/<line>.txt`, `classes/<line>.txt` | compile `java/` of a tag (see `stubs/` for the bnd annotations it needs), then `java ApiDump.java <classes> api.txt <classes>`; `api_diff.py` prints the removals between lines | Public and protected classes, methods and fields of the Servlet/JSP/EL/WebSocket APIs and of Tomcat itself; used to find calls to removed APIs in compiled applications. |
| the table in `jvm/JvmFlags.java` | `probe_flags.sh out.tsv` (runs `java <option> -version` on JDK 8, 11, 17, 21 and 25) | Which JVM options are deprecated, ignored or fatal on which JDK. |
| `security/fixes.tsv` | `security_index.py <tomcat-site-git> fixes.tsv` (clone of `https://github.com/apache/tomcat-site`) | Every published vulnerability of 9.0, 10.0, 10.1 and 11.0 with severity, fixing release (or "unreleased") and affected range; reports list what an upgrade fixes and what the target still has. |
| review lists | `diff_docs_sections.py`, `diff_docs_sysprops.py` | Removed documentation sections, attributes and system properties between two tags, as input for new rules. |

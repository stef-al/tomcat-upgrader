# tomcat-upgrader

A single-jar command-line tool that upgrades Apache Tomcat 9.0, 10.1 and 11.0 installations and everything that
depends on them:

- **major upgrades** to a newer line: 9.0 → 10.1, 9.0 → 11.0, 10.1 → 11.0, including the `javax` → `jakarta`
  namespace change;
- **minor upgrades** to a newer patch release of the same line, e.g. 9.0.85 → 9.0.124 or 10.1.20 → 10.1.62, with
  the behaviour changes made in patch releases and a list of the security fixes you gain.

It works on the whole stack: the Tomcat installation with its configuration and customizations, deployed
applications and server libraries, application source code (Maven, Gradle, Spring Boot), Spring Boot executable jars
and container images. Migrations write a separate output unless you explicitly choose `source --in-place`.
The report lists automatic edits and work that needs a person.

```
java -jar tomcat-upgrader.jar migrate --source /opt/tomcat9 --output /opt/tomcat11 \
     --target 11.0 --java-home /usr/lib/jvm/java-21-openjdk --verify
```

The current build is in this repository: [dist/tomcat-upgrader.jar](dist/tomcat-upgrader.jar) (Java 11 or newer, any
operating system).

## Contents

- [What it handles](#what-it-handles)
- [Build](#build)
- [Major and minor upgrades](#major-and-minor-upgrades)
- [Commands](#commands)
- [How it works](#how-it-works)
- [Reports and exit codes](#reports-and-exit-codes)
- [Options](#options)
- [Testing](#testing)
- [Limitations](#limitations)
- [Further reading](#further-reading)

## What it handles

| Input | What happens |
|---|---|
| `server.xml`, `context.xml`, context descriptors | Edited in place, keeping comments, attribute order and formatting. Removed elements stay as comments. APR connectors, connector-level SSL, HTTP/2 settings, AJP secrets, `JDBCRealm`, cookie processors, access log patterns, DBCP 1 pool names, mail sessions, changed defaults, removed classes and attributes. |
| `catalina.properties`, `logging.properties`, `conf/web.xml`, `catalina.policy` | Three-way merge: the bundled stock file of your exact old release is the ancestor, so your changes survive and the new release's changes arrive. |
| `setenv.sh`/`.bat`, `/etc/default/tomcatN`, systemd units and drop-ins, Windows services (procrun) | JVM options checked against the target Java (CMS, PermGen, GC logging → `-Xlog`, biased locking …); Tomcat system properties that became attributes moved into the configuration; `JAVA_HOME`, `-security`, renamed variables. |
| `lib/`, `shared.loader` directories | `javax` jars converted with the Apache Tomcat migration tool, components that use removed Tomcat internals reported. |
| Web applications (WARs, directories, external `docBase`) | Converted ahead of time (or deployed through `webapps-javaee`), descriptors migrated, bytecode scanned for APIs removed by the target, bundled container jars and frameworks reported. |
| Maven/Gradle projects | Dependencies, Java level, `tomcat.version`, Spring Boot version, plugins, `javax` imports, `web.xml` schemas; optionally with OpenRewrite. |
| Spring Boot executable jars | Embedded Tomcat reported; within its line replaced in the jar (nested jars stay STORED, index files updated). |
| OpenText applications | OTDS, Content Server web services, Archive Center, Imaging Web Viewer, Brava!, Documentum, Application Security and others are recognized; javax releases are migrated like other applications with a warning in a major upgrade (OpenText supports its own releases on a Tomcat line, not converted copies; `--vendor-apps skip` leaves them out, `--no-vendor-checks` turns the recognition off), settings and native library paths to carry over are checked. See [docs/OPENTEXT.md](docs/OPENTEXT.md). |
| Dockerfiles, Kubernetes manifests, Helm values | Official `tomcat` image tags, JVM options in `ENV`/`env`, configuration files copied into images, embedded config maps. |
| Installation layouts | Apache tarball (with or without a separate `CATALINA_BASE`), Debian/Ubuntu and RHEL packages (also from an extracted image or chroot), Windows service, official Docker image layout. |

## Build

```
mvn package         # runs the unit tests, writes target/tomcat-upgrader-1.0.0-all.jar and dist/tomcat-upgrader.jar
./build.sh [test]   # the same jar without Maven: needs a JDK 11+ and the migration tool jar (see the script)
```

The Maven build is reproducible: rebuilding unchanged sources with the same JDK gives a byte-identical
`dist/tomcat-upgrader.jar` (the compressed bytes depend on the zlib the JDK uses, so another JDK build may differ).

The tool runs on Java 11 or newer. The target Tomcat's Java (11 for 10.1, 17 for 11.0) is only needed for
verification and is given with `--java-home`.

## Major and minor upgrades

`--target` chooses the release:

| `--target` | Meaning |
|---|---|
| `11.0`, `10.1`, `9.0` | newest known release of that line |
| `11.0.29` | exactly that release |
| `patch` (or `minor`, `latest-patch`) | newest release of the line the installation already runs (a minor upgrade) |
| omitted | newest 11.0 release |

The upgrade type is derived from source and target and shown at the top of every report.

**Major upgrades** convert applications and libraries to `jakarta`, apply the configuration changes between the
lines (see [docs/BREAKING-CHANGES.md](docs/BREAKING-CHANGES.md)), check every JVM option against the new Java and
scan applications for removed APIs.

**Minor upgrades** keep the namespace: applications and libraries are copied, external applications stay where they
are, JVM options are judged against the Java the installation already uses (they are left alone when it is not
known and no `--java-home` is given). The configuration is still merged against the exact stock files of both
releases, and the rules for changes made in patch releases apply: multipart part limits, `strictSni`, removed
OpenSSL cipher aliases, `ProxyErrorReportValve`, `EncryptInterceptor`, Tomcat Native minimums and more. Releases the
migration guides advise against (9.0.96, 9.0.109, 10.1.45) are flagged.

**Security**: every report lists the published vulnerabilities the upgrade fixes and those the target still has,
including announced ones whose fixing release is not out yet.

## Commands

### Installations: `analyze`, `migrate`, `verify`

```
# report only
java -jar tomcat-upgrader.jar analyze --source /opt/tomcat9 --target 10.1

# tarball, CATALINA_HOME == CATALINA_BASE: the new distribution is installed into --output
java -jar tomcat-upgrader.jar migrate --source /opt/tomcat9 --output /opt/tomcat11 --target 11.0 \
     --java-home /usr/lib/jvm/java-21-openjdk --verify

# separate CATALINA_BASE: a new base is written to --output; the new CATALINA_HOME is --target-home
# (an unpacked distribution, left untouched) or <output>-home (installed by the tool)
java -jar tomcat-upgrader.jar migrate --source /opt/tomcat10 --source-base /srv/tomcat/api \
     --output /srv/tomcat/api-11 --target-home /opt/apache-tomcat-11.0.29 --systemd-unit /etc/systemd/system/api.service

# Debian/Ubuntu package: files are staged as etc/, var/ and usr/ trees with an apply.sh
java -jar tomcat-upgrader.jar migrate --source /var/lib/tomcat9 --output /tmp/tomcat10-staging --target 10.1

# Windows service: pass the procrun settings exported from the registry
reg export "HKLM\SOFTWARE\WOW6432Node\Apache Software Foundation\Procrun 2.0\Tomcat9" tomcat9.reg /y
java -jar tomcat-upgrader.jar migrate --source C:\tomcat9 --output C:\tomcat11 --target 11.0 ^
     --windows-service-export tomcat9.reg

# minor upgrade to the newest patch release of the same line
java -jar tomcat-upgrader.jar migrate --source /opt/tomcat9 --output /opt/tomcat9-new --target patch --verify

# start an instance on shifted ports and probe its applications
java -jar tomcat-upgrader.jar verify --home /opt/tomcat11 --java-home /usr/lib/jvm/java-21-openjdk \
     --probe /shop/health
```

The target distribution comes from `--target-home` (unpacked) or `--target-dist` (a `.tar.gz`/`.zip`), otherwise it
is downloaded and checked against the SHA-512 that Apache publishes: current releases from dlcdn.apache.org (which
also tells the tool the newest release of a line), older ones from archive.apache.org, with Maven Central as a last
resort. `--mirror URL` puts another mirror first. Downloads are cached (`--cache-dir`, default
`~/.cache/tomcat-upgrader`) and checked again on every use; `--offline` uses only the cache. Behind a proxy the tool
uses `HTTPS_PROXY`/`NO_PROXY`, or Java's own settings (`java -Dhttps.proxyHost=… -Dhttps.proxyPort=… -jar …`) when
those are given.

Applications are converted ahead of time by default; `--apps legacy` deploys them through `webapps-javaee` instead,
`--apps copy` copies them unchanged, `--apps skip` leaves them out and renames their context descriptors to
`*.xml.disabled`, so that the new instance deploys none of them. An application needs conversion when its classes, JSPs
or configuration files (XML, TLD, properties) refer to the javax packages that the profile converts. In
`webapps-javaee` Tomcat converts only the namespace, so the tool still migrates the descriptors inside the
applications, and adds the Apache migration tool to `lib/` when the target lacks it. Applications that a Tomcat 10 or
11 installation deploys from its legacy app base stay there, carried over the same way, unless `--apps` is given:
`--apps convert` puts every one of them into the app base ahead of time, converted by the same tool that Tomcat would
use, and `--apps skip` leaves them out. As Tomcat does, an original in the legacy app base is used when it is newer
than the application of the same name in the app base (Tomcat's conversion of it, which is then not migrated); an
older one is not migrated, because Tomcat deploys the newer application.

An `appBase` or `legacyAppBase` outside CATALINA_BASE (absolute, or reaching out with `..`) is not written to: the
applications go to `appbase-<engine>-<host>` or `webapps-javaee-<engine>-<host>` in the new CATALINA_BASE (with a number
added when two Hosts would get the same name, as `public`/`eu-shop.example.com` and `public-eu`/`shop.example.com`
would), and the Host points there. The same goes for an `xmlBase` there: the context descriptors are copied to
`conf/xmlbase-<engine>-<host>` and migrated, edited or disabled only there. Descriptors in an `xmlBase` inside
CATALINA_BASE but outside `conf/` are carried over to the same place. Hosts that would share the default
`webapps-javaee` get one each, so that no Host deploys the applications of another; next to a Host that configured that
directory itself, the others get theirs even when they have nothing to put there.

Copies of external applications go to `external-apps/` (or `--external-apps-dir`), below a directory of their Host when
another one has the same name. A directory given with `--external-apps-dir` may serve several migrations, which take
turns (a run holds a lock on it until it is done): a `.tomcat-upgrader-copies` file there names each copy with every
CATALINA_BASE that uses it, the one it was made for and those that deploy it where it is (an installation whose
descriptor or inline `<Host><Context docBase="…"/></Host>` points to a converted copy), and the marker of each output
lists the copies it uses. A copy is replaced only
for a CATALINA_BASE that alone uses it, and only with `--force`, set aside while the run lasts like the output, removed
when the run succeeds and put back if it fails; a new release for one CATALINA_BASE goes elsewhere while another one
still uses the copy. With `--force`, a CATALINA_BASE gives up the copies it no longer uses, also in directories it only
deployed from, and a copy goes once none of the CATALINA_BASEs recorded for it uses it any more: a CATALINA_BASE counts
as no longer using it only when the marker of its output lists what it uses without it (an output that is gone, or that
an earlier build made, keeps its copies). A copy that the old installation deploys from stays as well. An installation
that you point at a copy by hand is not recorded: migrate it once, or remove such copies yourself. A failed run puts
that file back as it found it. Whatever else is in the directory stays, and the copy goes elsewhere. The manifest that
earlier builds kept under the name `.tomcat-upgrader` is read and renamed on the first run, so that their copies are
replaced in place.

Nothing that one migration writes may lie in what another one replaces, and nothing a migration reads may lie in what it
writes. An output is never a directory of copies, nor the reverse, nor inside one, nor inside another output;
`--external-apps-dir` is neither inside an output (which `--force` replaces as a whole) nor around one. A previous
result that holds a directory of copies or another output, as earlier builds allowed, is not replaced. The app bases,
legacy app bases and `xmlBase` directories of all Hosts, the applications that descriptors point to and the class loader
directories of `catalina.properties` must lie outside the outputs and must not contain them; `--external-apps-dir` must
not lie inside any of them, nor contain any of them but applications. All of this is checked before anything moves, in
dry runs too. The checks resolve properties from `catalina.properties` and `-D` options in `setenv`, and recognize local
`file:` URLs in the class loaders. Two applications that would still deploy as one (`shop.war` and `shop/` in the same directory; `shop##2`
is a version of its own) are an error: only the first one is migrated, and the context descriptor of the other is
renamed to `*.xml.disabled`.

A target CATALINA_HOME that serves a separate CATALINA_BASE (`--target-home` with `--source-base`), and a packaged one,
is never written to: what would go there (jars and `setenv` scripts of the old CATALINA_HOME, the migration tool) goes
to the new CATALINA_BASE, which Tomcat reads first.

`--verify` copies the migrated base to a temporary directory, shifts every port by `--port-offset` (10000), starts
Tomcat with the target Java, requests every application (and `--probe` paths), stops it and adds the results and
the startup log's problems to the report.

### Single artifacts: `scan`, `convert`

```
java -jar tomcat-upgrader.jar scan --in shop.war --target 11.0
java -jar tomcat-upgrader.jar convert --in shop.war --out shop-jakarta.war --target 11.0
```

For a single WAR or JAR, `convert` and `springboot` write a temporary file next to the destination and publish it
with an atomic rename once the archive and reports are complete. If conversion or reporting fails, an existing
archive stays in place. Dry runs check the same input and output paths, including aliases and report filenames.

### Source projects: `source`

```
java -jar tomcat-upgrader.jar source --project ~/src/shop --dry-run --target 11.0
java -jar tomcat-upgrader.jar source --project ~/src/shop --output ~/src/shop-11 --target 11.0
java -jar tomcat-upgrader.jar source --project ~/src/orders --in-place --target 11.0 --spring-boot-version 4.0.0
java -jar tomcat-upgrader.jar source --project ~/src/orders --output ~/src/orders-new --engine openrewrite --run-build
java -jar tomcat-upgrader.jar source --project ~/src/orders --output ~/src/orders-patch --target patch
```

The built-in engine updates dependencies, plugins, the Java level and `tomcat.version`, and converts `javax`
references (all Jakarta EE packages). It fixes calls to removed Servlet methods where the receiver's type is clear from
the same file (`HttpSession.getValue/putValue/removeValue`, `ServletRequest.getRealPath`,
`ServletContext.log(Exception, String)`, `setStatus(int, String)`, `encodeUrl` …) and reports the rest with their
lines. `--engine openrewrite` runs the OpenRewrite Jakarta EE and Spring Boot recipes through Maven or Gradle, using
the newest plugin and recipe releases that resolve (pin them with `--openrewrite-maven-plugin`,
`--openrewrite-gradle-plugin`, `--rewrite-migrate-java`, `--rewrite-spring`), and then adds what the recipes miss (the
WebSocket client API that WebSocket 2.1 split off). `--run-build` builds the result and reports the compiler errors.
For Spring Boot projects on the target line the embedded Tomcat is pinned to the target release with the
`tomcat.version` property.

### Spring Boot executable jars: `springboot`

```
java -jar tomcat-upgrader.jar springboot --jar orders.jar --output orders-patched.jar
```

The embedded Tomcat jars are replaced with a newer release of the same line: by default the newest one, or the one
given with `--target`. They come from Maven Central, checked against its SHA-512 (SHA-1 for old artifacts), or from
`--embed-jars-dir`. The output must be separate from every replacement JAR. Local replacements are checked for a
readable archive and matching version metadata when available. Duplicate Tomcat modules, cross-line swaps and
module downgrades stop the patch. The command updates the classpath and layer indexes, including custom locations
declared in the Spring Boot manifest. Moving to another line requires a Spring Boot upgrade in source.

### Containers: `container`

```
java -jar tomcat-upgrader.jar container --dockerfile docker/Dockerfile --k8s deploy/ --output out --target 11.0 \
     --docker-java 21
```

### Other

- `jvm-options --target 11.0 --java-home JDK -- -Xmx1g -XX:+UseConcMarkSweepGC …` migrates an option list.
- `rules` prints the rule catalog ([docs/RULES.md](docs/RULES.md)).

## How it works

1. **Detect** the installation: layout, `CATALINA_HOME`/`CATALINA_BASE`, exact version (from `catalina.jar`), Java,
   environment files, units and services.
2. **Resolve** the target release and Java; derive the upgrade type.
3. **Install** or reuse the target distribution and plan the output (layout-specific).
4. **Scripts and services**: JVM options, `JAVA_HOME`, renamed variables; Tomcat system properties are collected
   and turned into configuration attributes where the target has them.
5. **Configuration**: XML files are edited with a source-preserving editor (every edit is a text patch, the result is
   re-parsed to prove it is well formed); properties, `conf/web.xml` and the policy are three-way merged.
6. **Libraries and applications**: converted, copied or relocated; bytecode and descriptors are analysed.
7. **Verify** (optional) and **report**.

Edits that change behaviour, not only syntax, are listed under "Review". `--preserve-behavior` pins old defaults
where Tomcat offers an attribute for them (for example `maxParameterCount`, AJP `secretRequired`, session
persistence, `ProxyErrorReportValve` redirects).

The rules are driven by data extracted from the Tomcat sources of every release: documented attributes per element,
the public API of each line, the stock configuration of every tag, the security pages, and a probe of JVM options on
JDK 8 to 25 (see [tools/data](tools/data/README.md)).

## Reports and exit codes

Reports are written as Markdown, JSON and HTML (`--format`): to `<output>/upgrade-report/` for `migrate` and
`container`, to `<output>-upgrade-report/` next to a migrated project for `source`, and to `./tomcat-upgrade-report/`
(`./tomcat-verify-report/` for `verify`) otherwise. `--report-dir` chooses another directory.

`--dry-run` previews a migration and writes only its reports, to `./tomcat-upgrade-report/` or `--report-dir`:
nothing is copied, converted or downloaded, and `--output` may be omitted. The preview reads what the migration
reads (files a Dockerfile copies, `--target-home`, the entries of `--target-dist`, `--embed-jars-dir`) and lists the
findings the migration would report, with its edits under **Planned automatic changes** (`analyze` is
`migrate --dry-run`; `scan` also lists the descriptor edits `convert` would make). Whether an application needs
converting is decided by the Apache migration tool itself, run with its output discarded. `--verify` needs a
migration. For source projects, preview uses the built-in engine. OpenRewrite and `--run-build` require a working
copy or an explicit in-place migration.

- **Action required**: errors the tool could not fix (removed APIs used by your code, missing classes …);
- **Review**: behaviour changes and edits worth a look (entries marked "changed" were already edited);
- **Changed automatically** (**Planned automatic changes** in a dry run): everything else the tool edited;
- **Information**: context, security fixes gained, behaviour notes.

Exit codes: `0` done, `2` done with open errors, `1` failure, `64` usage error.

## Options

| Option | Purpose |
|---|---|
| `--source DIR` | installation (CATALINA_HOME, or a CATALINA_BASE / conf directory) |
| `--source-base DIR` | CATALINA_BASE when separate |
| `--target VERSION` | `11.0`, `10.1`, `9.0`, an exact version or `patch` |
| `--output DIR` | where the migrated installation (or project) is written; must be empty (`--force`: see below) |
| `--dry-run` | preview migration changes and write a report |
| `--target-home DIR` / `--target-dist FILE` | target distribution to use instead of downloading |
| `--java-home JDK` | Java the new instance runs on (checks JVM options, used by `--verify`) |
| `--layout auto\|tarball\|debian\|rpm\|windows\|docker` | override layout detection |
| `--apps convert\|legacy\|copy\|skip` | how applications are handled (default `convert`) |
| `--external-apps-dir DIR` | where the converted copies of applications outside the installation go, outside every output and application (default `external-apps/` in the new CATALINA_BASE); several migrations may share it |
| `--vendor-apps auto\|convert\|legacy\|copy\|skip` | how OpenText applications are handled (default `auto`: like the others, with a warning where OpenText does not support the result; `skip` leaves them out) |
| `--no-vendor-checks` | do not recognize OpenText applications and libraries, nor run the OpenText checks |
| `--profile tomcat\|ee\|servlet` | which `javax` packages to convert: Tomcat's specifications, all of Java EE, or only Servlet (`ee` is the default for source projects; `servlet` needs migration tool 1.0.9 or newer; the Maven build bundles 1.0.13) |
| `--preserve-behavior` | pin old defaults where possible |
| `--include-stock-apps` | keep bundled webapps the old installation did not have |
| `--windows-service-export FILE`, `--service-name NAME` | procrun settings and the new service name |
| `--systemd-unit FILE` | a unit of a tarball installation to migrate |
| `--verify`, `--port-offset N`, `--verify-timeout S`, `--probe PATH` | verification |
| `--report-dir DIR`, `--format md,json,html` | reports |
| `--offline`, `--cache-dir DIR`, `--mirror URL`, `--allow-unverified` | downloads |
| `--no-comments` | delete removed elements instead of commenting them out |
| `--no-jvm-probe` | do not start the target JVM to check unknown options |
| `--quiet`, `--verbose` | console output |
| `--project DIR`, `--in-place`, `--engine builtin\|openrewrite`, `--run-build`, `--spring-boot-version X`, `--update-taglib-uris` | source projects |
| `--openrewrite-maven-plugin V`, `--openrewrite-gradle-plugin V`, `--rewrite-migrate-java V`, `--rewrite-spring V` | OpenRewrite versions (default: the newest that resolve) |
| `--jar FILE`, `--embed-jars-dir DIR` | Spring Boot jars |
| `--dockerfile FILE`, `--context DIR`, `--k8s FILE\|DIR`, `--docker-java N` | containers |

Choose separate input and output paths. For directory copies, use a sibling directory or another location outside the
input tree. For `migrate`, `--force` replaces a previous result, and only one: when migrate creates an output directory
(or finds it empty), it writes a `.tomcat-upgrader` file there that names that very directory, and `--force` accepts no
other evidence (the markers of earlier builds that name the directory count too). A copy of an output, a directory that
holds reports, a CATALINA_HOME that a migration used or any other non-empty directory is refused. The previous result is
set aside in `.tomcat-upgrader-previous` while the new one is built, removed when the new one is complete, and put back
if the run fails; a run that fails in a new output removes what it wrote there, and the directory itself when it created
it. A run holds a lock on each output (`.tomcat-upgrader.lock`) from its start to that commit or rollback: a second
migration of the same output stops at once instead of replacing it or being rolled back by the first, and none reads an
output that another one is writing as its source or `--target-home`. Multiple migrations can read a managed input at
the same time. Each holds a shared lock on its existing ownership marker until commit or rollback, including during
analysis. A writer using this version checks for readers before replacing the output. Use the updated binary for all
concurrent migrations. The operating system releases the locks when a process exits. Entries whose names start with a dot, such as `.git`, stay where they are: copying the new CATALINA_HOME does
not overwrite them, nor bring the `.tomcat-upgrader` files of a migrated Tomcat used as `--target-home`. Dry runs apply
the same checks to the output (that it is a directory or can become one, that it is empty or a previous result, that it
stays apart from the inputs and from other outputs, that no migration is writing it), so they fail where the commands
would. For the other commands, `--force` writes into a non-empty output. An output that is reused must not contain a
symbolic link that leads into an input, nor a hard link to an input file. A file or directory that the tool cannot read
makes the command fail rather than leaving it out of a copy. Locks may not work on network file systems: do not run two
migrations of the same directories at once there.

## Testing

- **Unit tests**: run by `mvn package` (or `./build.sh test`), JUnit 5.
- **End-to-end**: `src/test/e2e/run-e2e.sh WORK_DIR` builds synthetic, heavily customized installations (Tomcat 9
  tarball, Tomcat 10.1 with separate base and systemd unit, Debian package layout, Windows service, Docker and
  Kubernetes files, Maven/Gradle/Spring Boot projects, a Spring Boot jar, OpenText applications) and migrates them,
  starting the results on official Apache distributions and probing every test application. It needs `TC9_HOME`,
  `TC101_HOME`, `TC11_HOME` (and `TC9_NEW_HOME`, `TC101_NEW_HOME` for the minor-upgrade scenarios). Set
  `TC9_JAVA_HOME` if the Java 8 JDK for the Tomcat 9 patch scenario is not in `/usr/lib/jvm/java-8-openjdk-amd64`.
  Every migration of an installation, a container, a Spring Boot jar and the built-in source migrations first runs
  as a dry run, which must write nothing and plan exactly the findings the migration then reports. Without network access the scripts in [tools/dev](tools/dev/README.md) assemble such
  distributions.
- **With network access** (`E2E_NETWORK=1`): downloads from the Apache mirrors (newest release, archive, cache,
  offline mode, a corrupted cache entry), real Spring Boot 2.7, 3.3 and 4.0 applications built with Maven whose
  embedded Tomcat is replaced from Maven Central and which are then run, the migrated Maven, Gradle and Spring
  Boot projects built with both engines (a build may only fail where the report asks for manual work), and OpenText's
  AppWorks Gateway Tomcat listener from Maven Central running in the migrated Tomcat 11.

## Limitations

- Binary conversion with the migration tool is reliable for most applications, but frameworks with native Jakarta
  releases (Spring 6, Hibernate 6, Jersey 3 …) should be upgraded in source; the report says which.
- Calls to removed APIs are found in compiled code; in source only the cases listed above are fixed, the rest
  (`SingleThreadModel`, `HttpSessionContext` …) need a developer.
- Helm templates and Dockerfiles that build Tomcat from scratch are reported, not rewritten.
- Windows services are migrated from a registry export; the generated script is run by an administrator. The
  Windows layout, the Windows zip download and the service migration are tested on Linux only.
- The rules cover Tomcat releases up to 9.0.124, 10.1.62 and 11.0.29; newer releases work but their changes are
  not yet in the rules (regenerate the data with `tools/data`).

## Further reading

- [docs/BREAKING-CHANGES.md](docs/BREAKING-CHANGES.md): what changes between the lines and inside them, with sources
- [docs/RULES.md](docs/RULES.md): every rule with the release that introduced the change
- [docs/OPENTEXT.md](docs/OPENTEXT.md): OpenText products on Tomcat, what OpenText published per Tomcat line, with sources

## License

GPL-3.0, see [LICENSE](LICENSE). The bundled stock configuration files come from Apache Tomcat and the
`javax` → `jakarta` conversion uses the Apache Tomcat migration tool for Jakarta EE; both are licensed under the
Apache License 2.0 (see [NOTICE](NOTICE)).

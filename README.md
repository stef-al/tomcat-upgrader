# tomcat-upgrader

A single-jar command-line tool that upgrades Apache Tomcat 9.0, 10.1 and 11.0:

- **major upgrades** to a newer line (9.0 to 10.1 or 11.0, 10.1 to 11.0), including the `javax` to `jakarta` move;
- **minor upgrades** to a newer patch release of the same line (for example 9.0.85 to 9.0.124 or 10.1.20 to 10.1.62),
  with the behaviour changes made in patch releases and the security fixes you gain.

It upgrades the whole stack: the Tomcat installation with its configuration and customizations, the deployed
applications and libraries, application source code, Spring Boot executables and container images.

> **Status:** under active development. Major and minor upgrades pass the end-to-end suite in `src/test/e2e`
> (119 checks) against Tomcat 9.0, 10.1 and 11.0 distributions: tarball, separate `CATALINA_BASE`, Debian package
> layout, Windows service, containers, source projects and Spring Boot jars. Unit tests and full documentation are
> being added. The jar has been built with `build.sh`; the Maven build is provided but has not been run yet.

## What it does

- **Installations** (Apache tarball with or without a separate `CATALINA_BASE`, Debian/Ubuntu and RHEL packages,
  Windows service, official Docker image layout): detects the exact version, installs or reuses the target
  distribution, and produces a migrated `CATALINA_BASE`:
  - `server.xml`, `context.xml` and context descriptors are edited in place, keeping comments and formatting:
    removed connectors and classes, SSL attributes moved to `SSLHostConfig`/`Certificate`, HTTP/2 settings, AJP
    secret handling, `JDBCRealm` to `DataSourceRealm`, cookie processor, access log patterns, changed defaults.
  - `catalina.properties`, `logging.properties`, `conf/web.xml` and `catalina.policy` are three-way merged
    against the stock files of the exact source release, so your changes survive and new defaults arrive.
  - `setenv.sh`/`setenv.bat`, `/etc/default/tomcatN`, systemd units and procrun (Windows service) parameters:
    JVM options checked against the target JDK, legacy GC logging rewritten to `-Xlog`, Tomcat system
    properties that became configuration attributes moved into `server.xml`/`context.xml`/`web.xml`.
  - `lib/` and web applications: `javax.*` code converted to `jakarta.*` with the Apache Tomcat migration tool
    (or deployed through `webapps-javaee`), and every class scanned for calls to APIs removed by the target.
- **Source projects** (Maven, Gradle): dependencies, Spring Boot versions, plugins, Java level, `javax` imports
  and descriptors; optionally through OpenRewrite.
- **Spring Boot executable jars**: reports the embedded Tomcat and replaces it within its line.
- **Containers**: Dockerfiles and Kubernetes manifests (official `tomcat` image tags, copied config files).
- **Verification**: starts the migrated instance on shifted ports and probes every application.
- **Reports** in Markdown, JSON and HTML: what changed automatically, what needs review, what blocks.

## Build

```
./build.sh          # JDK 11+, uses the Apache Tomcat migration tool jar (see the script header)
mvn package         # or with Maven: target/tomcat-upgrader-1.0.0-all.jar (not yet exercised, see Status)
```

## Use

```
java -jar tomcat-upgrader-1.0.0-all.jar analyze --source /opt/tomcat9 --target 11.0
java -jar tomcat-upgrader-1.0.0-all.jar migrate --source /opt/tomcat9 --output /opt/tomcat9-new --target patch
java -jar tomcat-upgrader-1.0.0-all.jar migrate --source /opt/tomcat9 --output /opt/tomcat11 \
     --target 11.0 --java-home /usr/lib/jvm/java-21-openjdk --verify
java -jar tomcat-upgrader-1.0.0-all.jar help
```

The tool never changes the source installation: everything is written to `--output`, with a report in
`<output>/upgrade-report/`.

## License

GPL-3.0, see [LICENSE](LICENSE). The bundled stock configuration files come from Apache Tomcat and the
`javax`→`jakarta` conversion uses the Apache Tomcat migration tool for Jakarta EE; both are licensed under the
Apache License 2.0 (see [NOTICE](NOTICE)).

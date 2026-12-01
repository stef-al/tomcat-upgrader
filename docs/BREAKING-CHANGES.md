# Breaking changes between Tomcat 9.0, 10.1 and 11.0

This is the research behind the rules of tomcat-upgrader: what changes when you move a Tomcat installation, its
applications and its surroundings to a newer line or a newer patch release, and what the tool does about each item.
Rule IDs refer to [RULES.md](RULES.md). Sources are listed at the end.

## The release lines

| Line | Jakarta EE | Servlet / Pages / EL / WebSocket | Java | Namespace | Status (Nov 2026) |
|---|---|---|---|---|---|
| 9.0 | Java EE 8 | 4.0 / 2.3 / 3.0 / 1.1 | 8+ | `javax.*` | supported until at least 31 Mar 2027; 9.1 planned |
| 10.0 | Jakarta EE 9 | 5.0 / 3.0 / 4.0 / 2.0 | 8+ | `jakarta.*` | end of life since 31 Oct 2022 (not a target) |
| 10.1 | Jakarta EE 10 | 6.0 / 3.1 / 5.0 / 2.1 | 11+ | `jakarta.*` | supported |
| 11.0 | Jakarta EE 11 | 6.1 / 4.0 / 6.0 / 2.2 | 17+ | `jakarta.*` | supported, newest |

Newest releases known to this build: 9.0.124, 10.1.62, 11.0.29 (9.0.125, 10.1.63 and 11.0.30 are announced
with security fixes but not released yet).

## 9.0 → 10.1 / 11.0 (major)

### Java and the namespace

- **`javax.*` to `jakarta.*`** (10.0). Servlet, Pages, EL, WebSocket, Authentication and Annotations moved package.
  Every web application and every server-level library that touches them must be converted. Tomcat can do it at
  deploy time from `webapps-javaee` (the Host `legacyAppBase`); the tool does it ahead of time with the Apache
  Tomcat migration tool (rule G001, A401, L301) or sets up `webapps-javaee` with `--apps legacy`.
- **Java 11 for 10.1, Java 17 for 11.0** (J001). The tool checks `JAVA_HOME` in every script, unit and service
  definition and every JVM option against the target Java (see "JVM options" below).
- **Server-level libraries** in `lib/` (custom valves, realms, mail, JDBC drivers) that use `javax.servlet` or
  Tomcat internals must be rebuilt or converted (L301, L306); internal APIs are not binary compatible across lines.
- **Removed Servlet 6.0 API** (10.1): `SingleThreadModel`, `HttpSessionContext`, `HttpUtils`,
  `isRequestedSessionIdFromUrl`, `encodeUrl`/`encodeRedirectUrl`, `setStatus(int, String)`, `getValue`/`putValue`…,
  `ServletContext.getServlet(s)`/`log(Exception, String)`, `ServletRequest.getRealPath` and others. The tool scans
  the bytecode of every application against the API of the target line (A403) and fixes simple cases in source.
- **Build dependencies** (P501): the `javax` API artifacts become their `jakarta` counterparts at the target's
  specification versions. Since WebSocket 2.1 (10.1) `jakarta.websocket-api` holds only `jakarta.websocket.server`;
  the `jakarta.websocket` package is in `jakarta.websocket-client-api`, which the API's pom declares `provided`, so a
  build must declare it too. The tool adds it, also after OpenRewrite, whose recipes do not.
- **Pages 3.1 / EL 5.0** (10.1): the deprecated `jakarta.servlet.jsp.el` evaluator API and
  `MethodExpression.isParmetersProvided()` are gone; `jsp:plugin` produces nothing and `ieClassId` was removed
  (A411, C137).

### Configuration (server.xml, context.xml)

| Change | Since | Rule | What the tool does |
|---|---|---|---|
| APR/native connectors removed | 10.1.0-M5 | C101 | `Http11AprProtocol`/`AjpAprProtocol` become NIO; OpenSSL stays available through Tomcat Native |
| Connector-level SSL attributes removed | 10.1.0-M1 | C103 | `SSLCertificateFile`, `keystoreFile`, `ciphers`, `clientAuth` … move to `SSLHostConfig`/`Certificate` |
| HTTP/2 settings inherited from the Connector | 10.0 | C105 | `compression`, header sizes … move from `UpgradeProtocol` to the Connector (they then apply to HTTP/1.1 too) |
| `requiredSecret` → `secret` (AJP) | 9.0.31 | C106 | renamed |
| `useAprConnector` removed | 10.0 | C102 | removed |
| `JDBCRealm` removed | 10.1 | C112 | replaced by `DataSourceRealm` plus a pooled `Resource` |
| `JDBCStore` → `DataSourceStore` | 10.1 | — | replaced |
| `LegacyCookieProcessor` removed | 10.1 | C114 | `Rfc6265CookieProcessor` |
| `%D` in access logs now microseconds | 10.0 | C120 | `%{ms}T` keeps milliseconds |
| JreMemoryLeakPreventionListener protections removed | 10.1 | C116 | removed (the leaks are gone on Java 11+) |
| Session persistence off by default | 10.0 | — | `--preserve-behavior` keeps `SESSIONS.ser` |
| Tomcat system properties became attributes | 10.0 | C138, C137 | e.g. `ALLOW_BACKSLASH` → Connector `allowBackslash`, Jasper properties → JspServlet init-params, `jvmRoute` → Engine |
| `conf/web.xml` sets UTF-8 request/response encoding | 10.0 | G003 | reported |
| `LOGGING_CONFIG` → `CATALINA_LOGGING_CONFIG` | 10.0 | S206 | renamed in setenv |

### 10.1 → 11.0

| Change | Since | Rule | What the tool does |
|---|---|---|---|
| SecurityManager support removed | 11.0.0-M3 | G002 | `catalina.policy`, `-security`, `SECURITY_MANAGER=true`, `-Djava.security.manager` and Debian `policy.d` are dropped |
| `rejectIllegalHeader`, `allowHostHeaderMismatch` removed | 11.0 | C111 | removed; validation is always on |
| `maxParameterCount` code default 10000 → 1000 | 11.0.0-M5 | C109 | warns; `--preserve-behavior` pins 10000 |
| `FailedRequestFilter` removed | 11.0.0-M11 | C134 | filter and mappings commented out (parameter errors now throw) |
| `WebdavFixFilter` removed | 11.0.0-M21 | C135 | commented out |
| `HttpHeaderSecurityFilter` `xssProtectionEnabled` removed | 11.0.0-M7 | C136 | init-param commented out |
| HTTP/2 server push removed | 11.0 | A412 | `newPushBuilder()` returns null; reported |
| `org.apache.tomcat.util.codec.binary.Base64` and other deprecated internals removed | 11.0 | L306, A404 | components that use them are reported as errors |
| Pages 4.0 / EL 6.0 remove all deprecated API | 11.0 | A403 | bytecode scan |
| `GET_CLASSLOADER_USE_PRIVILEGED` system property gone | 11.0.0-M3 | S205 | removed |

## Changes inside a line (minor upgrades)

The Tomcat developers aim for every patch release to be compatible with the previous one, but security hardening
regularly changes defaults. These matter for patch upgrades (`--target patch`) as much as for major ones.

| Change | 9.0 | 10.1 | 11.0 | Rule |
|---|---|---|---|---|
| AJP: loopback by default, `secretRequired`, unknown request attributes rejected (403) | 9.0.31 | — | — | C106-C108 |
| `${name:-default}` replaces `${name:default}` in configuration | 9.0.35 | — | — | C132 |
| No `Expires` header for CONFIDENTIAL constraints | 9.0.51 | 10.1.0-M3 | — | G003 |
| Multipart uploads use `java.nio.file.Files` (direct memory) | 9.0.53 | 10.1.0-M5 | — | G003 |
| Malformed `Content-Length` always rejected | 9.0.68 | 10.1.1 | 11.0.0-M1 | G003 |
| Access log written in UTF-8 by default | 9.0.71 | 10.1.5 | 11.0.0-M2 | G003 |
| Stock `server.xml` sets `maxParameterCount="1000"` | 9.0.74 | 10.1.8 | — | G003 |
| No X-XSS-Protection header by default | 9.0.76 | 10.1.10 | 11.0.0-M7 | G003 |
| Request/response facades discarded after each request | 9.0.90 | (10.0) | — | G003 |
| `maxTrailerSize="-1"` no longer allowed | 9.0.91 | 10.1.26 | 11.0.0-M22 | C152 |
| Log handlers without a level publish everything | 9.0.94 | 10.1.29 | 11.0.0-M25 | G003 |
| Overlapping HTTP ranges rejected | 9.0.98 | 10.1.34 | 11.0.2 | G003 |
| `maxPartCount` (10, then 50) and `maxPartHeaderSize` (512) | 9.0.106/107 | 10.1.42/43 | 11.0.8/9 | C149 |
| Strong ETags use SHA-256 | 9.0.110 | 10.1.46 | 11.0.12 | G003 |
| `strictSni` on by default | 9.0.113 | 10.1.50 | 11.0.15 | C150 |
| Tomcat Native 1.3.4+ / 2.0.12+ required | 9.0.114 | 10.1.51 | 11.0.16 | C146 |
| OpenSSL cipher aliases SSLv3, EXPORT, KRB5, FZA … rejected | 9.0.116 | 10.1.53 | 11.0.19 | C151 (removed automatically) |
| `ProxyErrorReportValve` proxies instead of redirecting | 9.0.119 | 10.1.56 | 11.0.23 | C153 |
| `EncryptInterceptor` wire format (replay protection) — restart all nodes together | 9.0.119 | 10.1.56 | 11.0.23 | C144 |
| `EncryptInterceptor` default algorithm AES/GCM | 9.0.121 | 10.1.58 | 11.0.25 | C154 |
| Unix domain socket directory permission checks | 9.0.121 | 10.1.58 | 11.0.25 | C155 |

Releases to avoid: 9.0.96 (JSPs compiled earlier are not binary compatible, fixed in 9.0.97), 9.0.109 and
10.1.45 (FileStore classes missing from the release). The tool warns when they are the target.

Patch releases also change the stock configuration files (new `jarsToSkip` entries, MIME types, policy grants …).
Those changes are merged automatically: the bundled stock files of every release are the common ancestor of a
three-way merge with your files (C142).

## Security fixes

Every report lists the published vulnerabilities that affect the current version and are fixed in the target (X801)
and those that still affect the target (X802), including announced issues whose fixing release is not out yet. The
table is built from the Tomcat security pages (`tools/data/security_index.py`). For example 9.0.118 → 9.0.124
fixes 48 published vulnerabilities, and 9.0.124 is affected by an announced critical issue (TLS-PSK with TLS 1.3 in
clusters) fixed in 9.0.125.

## JVM options

Old `setenv` files carry options that newer JDKs reject. The table was built by starting JDK 8, 11, 17, 21 and 25
with each option (`tools/data/probe_flags.sh`); unknown `-XX` options are probed against the target JVM.

| Option | Behaviour | Tool |
|---|---|---|
| `-XX:PermSize`, `-XX:MaxPermSize` | ignored since 8, fatal from 17 | removed |
| `-XX:+UseConcMarkSweepGC`, `CMS*`, `UseParNewGC` | CMS removed in 14, fatal from 17; ParNew fatal from 10 | removed (G1 is the default) |
| `-XX:+PrintGCDetails`, `-Xloggc`, `PrintGCDateStamps`, rotation flags | replaced by unified logging in 9 | translated to one `-Xlog:gc*:file=…:time,uptime,level,tags:filecount=N,filesize=S` (only for Java 9+) |
| `-XX:+UseParallelOldGC` | fatal from 17 | `-XX:+UseParallelGC` |
| `-XX:+UseBiasedLocking` | fatal from 21 | removed |
| `--illegal-access=…` | ignored from 17 | removed |
| `-XX:MaxRAMFraction` | fatal from 25 | `-XX:MaxRAMPercentage` |
| `-Djava.endorsed.dirs`, `-Djava.ext.dirs`, `-Xbootclasspath/p` | gone in 9 | removed; `JAVA_ENDORSED_DIRS` commented out |
| `-Djava.security.manager` | SecurityManager gone in Tomcat 11 / disallowed in JDK 24+ | removed |

For minor upgrades the options are judged against the Java the installation already uses, so Java 8 settings stay
valid on a Java 8 instance.

## Around the installation

- **Debian/Ubuntu packages**: `tomcat9` → `tomcat10`; configuration in `/etc/tomcatN`, base in `/var/lib/tomcatN`,
  defaults in `/etc/default/tomcatN`, local unit changes in `/etc/systemd/system/tomcatN.service.d/`, admin webapps
  from `tomcatN-admin`. The tool stages the new files under the output directory with an `apply.sh`.
- **RHEL-style packages**: `/etc/tomcat`, `/var/lib/tomcat`, `tomcat.conf`, `/etc/sysconfig/tomcat`.
- **Windows services**: JVM options and heap sizes live in the registry (procrun); export them with `reg export` and
  the tool writes an install script for the new service.
- **Containers**: official `tomcat` image tags are `<version>[-jdk|jre<N>[-temurin[-<ubuntu>]]]`; 10.1 images exist
  for Java 11/17/21/25, 11.0 images for 17/21/25.
- **Spring Boot**: 2.x embeds Tomcat 9, 3.x embeds 10.1, 4.0 embeds 11. A different line needs a Spring Boot
  upgrade; a newer patch release of the same line can be swapped into an executable jar or pinned with
  `tomcat.version`.

## Sources

- Apache Tomcat migration guides: [9.0](https://tomcat.apache.org/migration-9.html),
  [10.0](https://tomcat.apache.org/migration-10.html), [10.1](https://tomcat.apache.org/migration-10.1.html),
  [11.0](https://tomcat.apache.org/migration-11.0.html), [general](https://tomcat.apache.org/migration.html)
- Changelogs: [9.0](https://tomcat.apache.org/tomcat-9.0-doc/changelog.html),
  [10.1](https://tomcat.apache.org/tomcat-10.1-doc/changelog.html),
  [11.0](https://tomcat.apache.org/tomcat-11.0-doc/changelog.html)
- Security: [9](https://tomcat.apache.org/security-9.html), [10](https://tomcat.apache.org/security-10.html),
  [11](https://tomcat.apache.org/security-11.html)
- [Which version](https://tomcat.apache.org/whichversion.html),
  [Apache Tomcat migration tool for Jakarta EE](https://github.com/apache/tomcat-jakartaee-migration),
  [docker-library/tomcat](https://github.com/docker-library/tomcat)
- Configuration reference: [HTTP](https://tomcat.apache.org/tomcat-11.0-doc/config/http.html),
  [AJP](https://tomcat.apache.org/tomcat-11.0-doc/config/ajp.html),
  [system properties](https://tomcat.apache.org/tomcat-11.0-doc/config/systemprops.html)
- JDK: [JEP 158 (unified logging)](https://openjdk.org/jeps/158), [JEP 363 (CMS removal)](https://openjdk.org/jeps/363),
  [JEP 374 (biased locking)](https://openjdk.org/jeps/374), [JEP 486 (SecurityManager disabled)](https://openjdk.org/jeps/486)
- OpenRewrite recipes: [rewrite-migrate-java](https://github.com/openrewrite/rewrite-migrate-java),
  [rewrite-spring](https://github.com/openrewrite/rewrite-spring)

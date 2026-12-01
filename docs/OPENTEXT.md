# OpenText applications on Tomcat

Several OpenText products run in Apache Tomcat: Directory Services (OTDS), the Java web services of Content Server
and Extended ECM, Archive Center, Imaging Web Viewer, Brava!, Documentum's web applications, Application Security
(Fortify) and older AppWorks Gateway installations. This page describes how tomcat-upgrader recognizes them, what
OpenText has published about the Tomcat lines they support, and what the tool does with them.

OpenText supports **its own releases** on a given Tomcat line. A converted copy of an OpenText application (with the
Apache migration tool or `webapps-javaee`) is not supported, so moving from Tomcat 9 (javax) to 10.1 or 11 (jakarta)
means upgrading the OpenText product, not converting it. The authoritative compatibility information is on OpenText
My Support ([KB0775259](https://support.opentext.com/csm?id=kb_article_view&sysparm_article=KB0775259) is the
article OpenText staff point to); the facts below come from public copies of release notes, guides, support articles
and forum answers, listed under [Sources](#sources).

## What tomcat-upgrader does

| Situation | Default (`--vendor-apps auto`) |
|---|---|
| Major upgrade, OpenText application built for javax | Migrated like your other applications (`--apps`, converted by default) with WARNING O901: OpenText does not support the converted copy, so use it for tests; the report says which release of the product supports the target line, as far as published |
| Major upgrade, OpenText application already jakarta | Deployed as is; WARNING O901 when OpenText's published notes do not cover the target line (most products and Tomcat 11) |
| Patch upgrade within a line | Deployed as is; INFO O901 |
| Your own application that bundles OpenText classes (e.g. the OTDS client) | Handled like your other applications (`--apps`), whatever `--vendor-apps` says; WARNING to prefer jakarta releases of the bundled OpenText libraries |
| OpenText jar in Tomcat's `lib/` | Migrated like other server libraries; reported with the product (O901) |

`--vendor-apps convert`, `legacy` or `copy` handle OpenText applications like `--apps` does, whatever `--apps` says;
with `convert`, the OpenText applications that a Tomcat 10 or 11 installation deploys from `webapps-javaee` are
converted ahead of time too. `--vendor-apps skip` leaves them all out of the new instance and renames their context
descriptors to `*.xml.disabled`, for installing the OpenText releases for the target line with the OpenText
installers. `--no-vendor-checks` turns the recognition off altogether: no O9xx findings, and OpenText applications are
handled like any other application.

Around the applications, the tool checks:

- **Content Web Services** keeps the Content Server address in `WEB-INF/web.xml` (`LivelinkServer`); a new `cws.war`
  replaces that file, so the values are listed for re-applying (O902).
- **OTDS** is deployed through context descriptors (`conf/Catalina/localhost/otdsws.xml`, `ot-authws.xml`, …) whose
  `docBase` points into the OTDS installation; on Windows OTDS records the Tomcat service it was installed into, so a
  new service name (Tomcat9 → Tomcat11) needs the OTDS installer to be run against the new Tomcat (O904).
- **Archive Center** loads native libraries (`libds_jni` and its dependencies). The directories found on
  `LD_LIBRARY_PATH`, `PATH` or `java.library.path` in the scripts, units and service settings are checked in the
  migrated files; when none are found the report warns, because a Tomcat upgrade then commonly ends in
  `UnsatisfiedLinkError` (O903).
- **Brava!** needs its license library on `-Djava.library.path`, and `server.properties` holds URLs of the Tomcat
  (`done.servlet.url`, `routing.service.callback.host/port`) (O903).
- **Imaging Web Viewer** 23.4 and later is reported unresponsive in Firefox when HTTP/2 is configured on Tomcat 10; the
  report warns when the migrated `server.xml` enables HTTP/2 (O904).
- **Application Security** (Fortify): OpenText documents `maxPartCount="-1"` for recent Tomcat 10.1 releases, which
  limit the number of parts in multipart requests (O904).

## Products

| Product | Recognized by | Tomcat lines (published) |
|---|---|---|
| Directory Services (OTDS) | contexts `otdsws`, `otds-admin`, `ot-authws`, `otds-v2`, … ; docBase in the OTDS directory; `com.opentext.otds` classes | 16.x: Tomcat 7/8. 21.x: Tomcat 9 (javax). **22.1**: Tomcat 10 required. **23.1**: Tomcat 10.1 supported. Tomcat 11: not stated in the notes we could check |
| Content Web Services (Content Server) | context `cws`, `cs-services-*`, `les-services*`; `LivelinkServer` in web.xml | Deprecated since CE 22.4 (use the REST API). Extended ECM **CE 23.3** discontinued Tomcat 9 for all components except Archive Center; users report the CS 25.1 `cws.war` needs Tomcat 10 and Java 21 |
| Extended ECM web services (Enterprise Library) | context `ot-elib*` or names with `xecm` | As Content Server: Tomcat 10 from CE 23.3 |
| Archive Center | `com.opentext.ecm.asm` classes; `ds_jni` / `otac` in the environment | 20.2 and later: Tomcat 9.0. The Extended ECM CE 23.3 and 24.1 release notes keep Archive Center on Tomcat 9 ("will move to Tomcat 10 in the future"); keep its Tomcat on 9.0 and use patch upgrades (`--target patch`) until your Archive Center release supports Tomcat 10 |
| Imaging Web Viewer | context name containing `webviewer` with OpenText classes | 23.4 runs on Tomcat 10; **24.4 supports only Tomcat 10.1.x** (also delivered as a container image) |
| Brava! | contexts `BravaServer`, `BravaLicense` | 16.6: Servlet 3.1/4.0 on Java 11/13, i.e. Tomcat 8.5/9. Extended ECM 24.x uses Intelligent Viewing for viewing |
| Documentum (REST, D2, DA, DFS clients) | `com.documentum`, `com.emc.documentum`, `com.emc.d2` classes | 23.4: Tomcat 10.x and Java 17 (cloud images ship Tomcat 10.1.x); 25.4: Tomcat 11 |
| Application Security (Fortify SSC) | `com.fortify` classes | Requires Tomcat 10.1 (26.2 release notes); `maxPartCount="-1"` for recent 10.1 patch releases (ScanCentral SAST / system requirements 25.4) |
| AppWorks Gateway | `com.opentext.otag` classes | Gateway 16 was built for Tomcat 8; its Tomcat listener uses only Tomcat's stable `org.apache.catalina` lifecycle API |

Version numbers are read from the application's manifest, OpenText Maven coordinates or versioned jar names; when none
is found the advice is given without a version.

## Typical upgrade path

1. Keep Archive Center's Tomcat on 9.0 and apply patch releases with `--target patch` (the report lists the security
   fixes gained).
2. For OTDS and the Content Server components, install the OpenText releases that support Tomcat 10.1 into a new
   Tomcat 10.1 instance (OTDS 23.1 or later; Extended ECM / Content Server CE 23.3 or later). tomcat-upgrader migrates
   the instance itself (server.xml, connectors, TLS, JVM options, the Windows service or systemd unit) and reports the
   settings to re-apply; the OpenText installers deploy the applications (`--vendor-apps skip` leaves the old ones
   out of the new instance; by default they are converted for tests).
3. Move to Tomcat 11 only when the release notes of each OpenText product list it (Documentum 25.4 does).

## How this was tested

OpenText products are licensed and distributed through OpenText My Support and `registry.opentext.com`, so no complete
product was available. Images of OTDS and Extended ECM that individuals re-uploaded to Docker Hub were not used.

- The `opentext` end-to-end scenario builds a Tomcat 9 installation with stand-ins laid out as OpenText installs them
  (OTDS context descriptor into an installation directory, CWS with `LivelinkServer`, Archive Center and Brava! native
  library paths, Imaging Web Viewer with an HTTP/2 connector, an application of your own bundling OTDS client classes)
  and migrates it to Tomcat 11.0.29 (by default, with `--vendor-apps skip` and with `--no-vendor-checks`), to 10.1
  with the OpenText applications in `webapps-javaee` and from there to 11.0.29 with `--vendor-apps convert`, and as a
  patch upgrade to 9.0.124, starting the results on the official Apache distributions.
- With network access it adds a real OpenText component: the AppWorks Gateway Tomcat listener
  (`com.opentext.otag.tomcat:otag-tomcat-listener:16.3.0`, published by OpenText on Maven Central). It is kept in
  `lib/`, reported as using only Tomcat's stable API, and the migrated Tomcat 11.0.29 logs its `after_start` event.

## Sources

- OpenText Directory Services 22.4 Release Notes (public copy):
  https://www.scribd.com/document/670368292/OpenText-Directory-Services-22-4-Release-Notes
- OpenText Directory Services 16 Installation and Administration Guide (public copy):
  https://doku.pub/documents/opentext-directory-services-16-installation-and-administration-guide-english-otds160000-iwc-en-4-nl313meo9yq1
- OTDS upgrade 21.2 → 24.3 with Tomcat 9 → 10.1 (OpenText forum):
  https://forums.opentext.com/forums/developer/discussion/313044/unable-to-upgrade-otds-from-21-2-to-24-3
- OTDS contexts point into the OTDS directory (OpenText forum):
  https://forums.opentext.com/forums/developer/discussion/286855/otdsws-file-location
- Content Web Services, Tomcat setup (OpenText developer documentation):
  https://mimage.opentext.com/ot/2/devx/documentation/cws/kc/setup_Tomcat.html
- CWS of Content Server 25.1 on Tomcat 10 and Java 21 (OpenText forum):
  https://forums.opentext.com/forums/developer/discussion/313654/cws-jar-we-have-upgraded-our-cs-22-1-to-25-1-in-non-production-environment
- Recent cws.war releases require Tomcat 10 (Shinydocs):
  https://help.shinydocs.com/shinydrive/2.5.2.4/Administrator/shinydrive-server-installation-for-opentext-conten
- Extended ECM CE 23.3 and CE 24.1 Release Notes (public copies):
  https://www.scribd.com/document/996106445/Extended-ECM-23-3-Release-Notes,
  https://www.scribd.com/document/827718542/Extended-ECM-CE-24-1-Release-Notes-1
- Enterprise Library Services (`ot-elib`) on Tomcat (OpenText forum):
  https://forums.opentext.com/forums/developer/categories/cs-Enterprise-Library-Services
- Archive Center 20.2 supports Tomcat 9.0 (SAP KBA 3324222):
  https://userapps.support.sap.com/sap/support/knowledge/en/3324222
- Archive Center `ds_jni` UnsatisfiedLinkError after a Tomcat upgrade (SAP KBA 3331486):
  https://userapps.support.sap.com/sap/support/knowledge/en/3331486
- Archive Center 23.3 on Tomcat 9.0.x, OTDS on 10.1.x (OpenText forum):
  https://forums.opentext.com/forums/developer/discussion/comment/970131
- OpenText Imaging Web Viewer CE 24.4 Release Notes (public copy):
  https://www.scribd.com/document/1005951257/OpenText-Imaging-WebViewer-CE-24-4-Release-Notes-1
- Brava! on Tomcat 8.5/9 with Java 11/13 (AppWorks tips):
  https://appworks-tips.com/2021/05/28/096_grab_your_details_on_brava_content_viewer/
- Brava! Enterprise `BravaServer` and `BravaLicense` web applications (Hexagon):
  https://docs.hexagonppm.com/r/en-US/SmartPlant-Markup-Plus-Installation/960416
- Documentum Foundation Services 23.4 Release Notes (public copy):
  https://www.scribd.com/document/938663839/OpenText-Documentum-Foundation-Services-23-4-Release-Notes-1;
  Documentum CE 23.4.4 cloud patch with Tomcat 10.1.23 (OpenText KB0816041):
  https://support.opentext.com/csm?id=ot_kb_unauthenticated&sysparm_article=KB0816041;
  Documentum 25.4 on Tomcat 11: https://blog.aldago.es/category/otds/
- OpenText Application Security release notes 26.2 and system requirements 25.4:
  https://www.microfocus.com/documentation/fortify-core-documents/2620/appsec-rn-26.2.0.pdf,
  https://www.microfocus.com/documentation/fortify-core-documents/2540/appsec-sr-25.4.0.pdf
- AppWorks Gateway Tomcat listener: https://github.com/opentext/otag-tomcat-listener and
  https://repo.maven.apache.org/maven2/com/opentext/otag/tomcat/otag-tomcat-listener/16.3.0/
- Tomcat API stability (RELEASE-NOTES of each release): https://tomcat.apache.org/tomcat-11.0-doc/RELEASE-NOTES.txt

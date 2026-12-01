package io.github.tomcatupgrader.rules;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import io.github.tomcatupgrader.core.Finding.Category;
import io.github.tomcatupgrader.core.Since;

/**
 * Catalog of every rule the upgrader applies. Version boundaries come from the official migration guides and
 * changelogs (see docs/BREAKING-CHANGES.md); attribute and class removals are additionally derived from the Tomcat
 * documentation sources and source trees of 9.0.124, 10.1.62 and 11.0.29.
 */
public final class Rules {

    private Rules() {
    }

    public static final String MIG9 = "https://tomcat.apache.org/migration-9.html";
    public static final String MIG10 = "https://tomcat.apache.org/migration-10.html";
    public static final String MIG101 = "https://tomcat.apache.org/migration-10.1.html";
    public static final String MIG11 = "https://tomcat.apache.org/migration-11.0.html";
    public static final String LOG10 = "https://tomcat.apache.org/tomcat-10.0-doc/changelog.html";
    public static final String LOG101 = "https://tomcat.apache.org/tomcat-10.1-doc/changelog.html";
    public static final String LOG11 = "https://tomcat.apache.org/tomcat-11.0-doc/changelog.html";
    public static final String HTTP11 = "https://tomcat.apache.org/tomcat-11.0-doc/config/http.html";
    public static final String AJP11 = "https://tomcat.apache.org/tomcat-11.0-doc/config/ajp.html";
    public static final String REALM11 = "https://tomcat.apache.org/tomcat-11.0-doc/config/realm.html";
    public static final String MANAGER11 = "https://tomcat.apache.org/tomcat-11.0-doc/config/manager.html";
    public static final String SYSPROPS11 = "https://tomcat.apache.org/tomcat-11.0-doc/config/systemprops.html";
    public static final String JASPER11 = "https://tomcat.apache.org/tomcat-11.0-doc/jasper-howto.html";
    public static final String MIGTOOL = "https://github.com/apache/tomcat-jakartaee-migration";
    public static final String WHICH = "https://tomcat.apache.org/whichversion.html";
    public static final String JEP_GC_LOG = "https://openjdk.org/jeps/158";

    // ------------------------------------------------------------------ security

    public static final String SEC9 = "https://tomcat.apache.org/security-9.html";
    public static final String SEC10 = "https://tomcat.apache.org/security-10.html";
    public static final String SEC11 = "https://tomcat.apache.org/security-11.html";

    public static final Rule SECURITY_FIXED = new Rule("X801", "Vulnerabilities fixed by the upgrade",
            Category.SECURITY, Since.always(), "Published vulnerabilities that affect the current version and are "
                    + "fixed in the target version.", SEC9, SEC10, SEC11);
    public static final Rule SECURITY_OPEN = new Rule("X802", "Known vulnerabilities in the target version",
            Category.SECURITY, Since.always(), "Published vulnerabilities that still affect the target version: "
                    + "fixed in a later release, or not fixed in any release yet.", SEC9, SEC10, SEC11);

    // ------------------------------------------------------------------ general / Java

    public static final Rule JAVA_VERSION = new Rule("J001", "Target Tomcat needs a newer Java", Category.JAVA,
            Since.always(), "Tomcat 10.1 requires Java 11+, Tomcat 11.0 requires Java 17+.", WHICH, MIG101, MIG11);
    public static final Rule JAKARTA = new Rule("G001", "javax.* to jakarta.* namespace change", Category.GENERAL,
            Since.of("10.0.0-M1"), "Servlet, Pages, EL, WebSocket and Authentication APIs moved to jakarta.*; "
                    + "web applications and server-level libraries must be migrated.", MIG10, MIGTOOL);
    public static final Rule SECURITY_MANAGER = new Rule("G002", "SecurityManager support removed", Category.GENERAL,
            Since.of("11.0.0-M3"), "Tomcat 11 cannot run under a SecurityManager; catalina.policy and -security "
                    + "are gone.", MIG11);
    public static final Rule BEHAVIOUR = new Rule("G003", "Behaviour change between versions", Category.GENERAL, null,
            "Notable runtime behaviour changes listed in the migration guides.", MIG10, MIG101, MIG11);

    // ------------------------------------------------------------------ server.xml / context.xml

    public static final Rule APR_CONNECTOR = new Rule("C101", "APR/native connectors removed", Category.CONFIG,
            Since.of("10.1.0-M5"), "Http11AprProtocol and AjpAprProtocol were removed; NIO is used instead. "
                    + "OpenSSL can still be used through the AprLifecycleListener.", MIG101, LOG101);
    public static final Rule APR_USE_CONNECTOR = new Rule("C102", "AprLifecycleListener useAprConnector removed",
            Category.CONFIG, Since.of("10.0.0-M5"), "The useAprConnector flag was removed.", LOG10);
    public static final Rule SSL_LEGACY = new Rule("C103", "Connector-level SSL attributes removed", Category.CONFIG,
            Since.of("10.1.0-M1"), "SSL settings on the Connector element (keystoreFile, keystorePass, ciphers, "
                    + "SSLCertificateFile, ...) are no longer supported and must be nested SSLHostConfig/Certificate "
                    + "elements.", HTTP11);
    public static final Rule SSL_CERT_ON_HOSTCONFIG = new Rule("C104", "Certificate attributes on SSLHostConfig removed",
            Category.CONFIG, Since.of("10.1.0-M1"), "certificate* attributes must be on a nested Certificate element.",
            HTTP11);
    public static final Rule HTTP2_INHERIT = new Rule("C105", "HTTP/2 inherits HTTP/1.1 connector settings",
            Category.CONFIG, Since.of("10.0.0-M1"), "Compression, trailer and header size settings were removed from "
                    + "UpgradeProtocol and are taken from the parent Connector.", MIG10);
    public static final Rule AJP_REQUIRED_SECRET = new Rule("C106", "AJP requiredSecret renamed to secret",
            Category.CONFIG, Since.of("11.0.0-M1"), "requiredSecret was deprecated in 9.0.31 and removed in 11.", AJP11,
            MIG9);
    public static final Rule AJP_SECRET_REQUIRED = new Rule("C107", "AJP connector requires a secret by default",
            Category.CONFIG, Since.of("9.0.31"), "From 9.0.31 an AJP connector without secret does not start unless "
                    + "secretRequired=\"false\" (CVE-2020-1938 hardening).", MIG9, AJP11);
    public static final Rule AJP_ADDRESS = new Rule("C108", "AJP connector listens on loopback by default",
            Category.CONFIG, Since.of("9.0.31"), "The default address of the AJP connector changed to the loopback "
                    + "address.", MIG9, AJP11);
    public static final Rule MAX_PARAMETER_COUNT = new Rule("C109", "maxParameterCount default reduced to 1000",
            Category.CONFIG, Since.of("11.0.0-M5"), "Requests with more than 1000 parameters (including multipart "
                    + "parts) are rejected by default. (9.0.74 and 10.1.8 only set 1000 in the stock server.xml; "
                    + "their code default stays 10000.)", MIG9, MIG101, MIG11);
    public static final Rule REMOVED_ATTRIBUTE = new Rule("C110", "Attribute no longer supported", Category.CONFIG,
            null, "The attribute is not documented for the target version and would be ignored with a warning.",
            MIG101, MIG11);
    public static final Rule HEADER_VALIDATION = new Rule("C111", "Header validation settings hard-coded",
            Category.CONFIG, Since.of("11.0.0-M6"), "rejectIllegalHeader and allowHostHeaderMismatch were removed; "
                    + "illegal headers are always rejected and host header mismatches are not allowed.", LOG11);
    public static final Rule JDBC_REALM = new Rule("C112", "JDBCRealm removed", Category.CONFIG,
            Since.of("10.0.0-M9"), "Use DataSourceRealm with a JNDI DataSource instead.", REALM11, LOG10);
    public static final Rule JDBC_STORE = new Rule("C113", "JDBCStore replaced by DataSourceStore", Category.CONFIG,
            Since.of("10.0.0-M10"), "Legacy JDBC driver configuration for session stores is no longer supported.",
            MANAGER11, LOG10);
    public static final Rule LEGACY_COOKIE = new Rule("C114", "LegacyCookieProcessor removed", Category.CONFIG,
            Since.of("10.1.0-M1"), "Only RFC 6265 cookie handling is supported.", MIG101);
    public static final Rule TRIBES_BIO = new Rule("C115", "Tribes java.io transport removed", Category.CONFIG,
            Since.of("10.0.0-M5"), "BioReceiver/BioSender were removed in favour of the NIO implementation.", LOG10);
    public static final Rule MEMORY_LEAK_LISTENER = new Rule("C116",
            "JreMemoryLeakPreventionListener options removed", Category.CONFIG, Since.of("10.1.0-M1"),
            "Protections for leaks that no longer exist in Java 11+ were removed.", MIG101);
    public static final Rule LOADER_RELOADABLE = new Rule("C117", "Loader reloadable moved to Context",
            Category.CONFIG, Since.of("10.0.0-M5"), "The reloadable attribute of Loader duplicated Context.", LOG10);
    public static final Rule SESSION_PERSISTENCE = new Rule("C119", "Session persistence disabled by default",
            Category.CONFIG, Since.of("10.0.0-M2"), "StandardManager no longer persists sessions across restarts unless "
                    + "configured.", MIG10);
    public static final Rule ACCESSLOG_D = new Rule("C120", "Access log %D now in microseconds", Category.CONFIG,
            Since.of("10.0.0-M1"), "%D logs microseconds to align with httpd; %{ms}T logs milliseconds.", MIG10);
    public static final Rule ACCESSLOG_ENCODING = new Rule("C121", "Access log default encoding is UTF-8",
            Category.CONFIG, Since.of("11.0.0-M2"), "AccessLogValve now writes UTF-8 by default.", LOG11);
    public static final Rule BASIC_AUTH = new Rule("C122", "BASIC authentication changes", Category.CONFIG,
            Since.of("11.0.0-M1"), "Default charset is UTF-8; trimCredentials was removed (RFC 7617).", LOG11);
    public static final Rule DIGEST_AUTH = new Rule("C123", "DIGEST authentication algorithms", Category.CONFIG,
            Since.of("11.0.0-M5"), "DigestAuthenticator supports SHA-256 (RFC 7616); algorithms defaults to "
                    + "SHA-256,MD5.", LOG11);
    public static final Rule BLOOM_FILTER = new Rule("C125", "useBloomFilterForArchives removed", Category.CONFIG,
            Since.of("11.0.0-M1"), "Use <Resources archiveIndexStrategy=\"bloom\"/> instead.", LOG11);
    public static final Rule BEAN_FACTORY_FORCESTRING = new Rule("C127", "BeanFactory forceString disabled",
            Category.CONFIG, Since.of("9.0.63", "10.0.21", "10.1.0-M14"), "forceString is ignored; Tomcat looks for a "
                    + "String setter with the same name automatically.", LOG101);
    public static final Rule JAXRPC = new Rule("C128", "JAX-RPC service-ref support removed", Category.CONFIG,
            Since.of("11.0.0-M2"), "service-ref elements using JAX-RPC are no longer supported.", LOG11);
    public static final Rule REMOVED_CLASS = new Rule("C129", "Configured class does not exist in target",
            Category.CONFIG, null, "A className refers to a Tomcat class that was removed.", MIG101, MIG11);
    public static final Rule UNKNOWN_ATTRIBUTE = new Rule("C131", "Undocumented attribute", Category.CONFIG, null,
            "The attribute is not documented for this element; it may be a typo or a custom property.");
    public static final Rule PROPERTY_DEFAULT_SEPARATOR = new Rule("C132", "Property default separator is :-",
            Category.CONFIG, Since.of("9.0.35"), "${name:default} (9.0.34 only) must be ${name:-default}.", MIG9);
    public static final Rule JAKARTA_IN_CONFIG = new Rule("C133", "javax class names in configuration",
            Category.CONFIG, Since.of("10.0.0-M1"), "Resource types, factories and classes from Java EE packages "
                    + "moved to jakarta.*.", MIG10);
    public static final Rule FAILED_REQUEST_FILTER = new Rule("C134", "FailedRequestFilter removed", Category.CONFIG,
            Since.of("11.0.0-M11"), "Parameter parsing errors now throw exceptions; remove the filter.", MIG11);
    public static final Rule WEBDAV_FIX_FILTER = new Rule("C135", "WebdavFixFilter removed", Category.CONFIG,
            Since.of("11.0.0-M21"), "The filter is no longer required.", LOG11);
    public static final Rule XSS_PROTECTION = new Rule("C136", "HttpHeaderSecurityFilter xssProtectionEnabled removed",
            Category.CONFIG, Since.of("11.0.0-M7"), "Browsers dropped the X-XSS-Protection header.", LOG11);
    public static final Rule JASPER_OPTIONS = new Rule("C137", "Jasper configuration changes", Category.CONFIG,
            Since.of("10.0.0-M4"), "Jasper system properties became JspServlet init parameters; ieClassId removed in "
                    + "10.1.", JASPER11, LOG10);
    public static final Rule CONF_MERGE = new Rule("C142", "Configuration file merged", Category.CONFIG, null,
            "Customizations were carried from the old stock file onto the new stock file.");
    public static final Rule ENCRYPT_INTERCEPTOR = new Rule("C144", "Cluster EncryptInterceptor wire format changed",
            Category.CONFIG, Since.of("9.0.119", "10.1.56", "11.0.23"), "All cluster nodes must be stopped and "
                    + "restarted together.", MIG9, MIG101, MIG11);
    public static final Rule CLUSTER = new Rule("C145", "Cluster session replication across versions",
            Category.CONFIG, Since.of("10.0.0-M1"), "Sessions holding javax classes cannot be replicated to jakarta "
                    + "nodes; upgrade all nodes together.", MIG10);
    public static final Rule TCNATIVE = new Rule("C146", "Minimum Tomcat Native version raised", Category.CONFIG,
            Since.of("9.0.114", "10.1.51", "11.0.16"), "Tomcat Native 1.3.4+ or 2.0.12+ is required.", MIG9, MIG101,
            MIG11);
    // within-line (patch release) changes
    public static final Rule PART_LIMITS = new Rule("C149", "Multipart part limits", Category.CONFIG,
            Since.of("9.0.106", "10.1.42", "11.0.8"), "Connector maxPartCount (default 10, raised to 50 in 9.0.107, "
                    + "10.1.43 and 11.0.9) and maxPartHeaderSize (default 512 bytes) reject larger multipart requests.",
            "https://tomcat.apache.org/tomcat-9.0-doc/config/http.html");
    public static final Rule STRICT_SNI = new Rule("C150", "strictSni enabled by default", Category.CONFIG,
            Since.of("9.0.113", "10.1.50", "11.0.15"), "Requests whose TLS SNI host and HTTP Host header select "
                    + "different SSLHostConfig elements are rejected.", HTTP11);
    public static final Rule CIPHER_ALIASES = new Rule("C151", "Obsolete OpenSSL cipher aliases", Category.CONFIG,
            Since.of("9.0.116", "10.1.53", "11.0.19"), "SSLv3, EXPORT, EXPORT40, EXPORT56, KRB5, kFZA, aFZA, eFZA and "
                    + "FZA are no longer accepted in the ciphers attribute.", HTTP11);
    public static final Rule TRAILER_UNLIMITED = new Rule("C152", "maxTrailerSize=-1 no longer allowed",
            Category.CONFIG, Since.of("9.0.91", "10.1.26", "11.0.0-M22"), "Trailer headers always have a size limit.",
            HTTP11);
    public static final Rule PROXY_ERROR_REDIRECT = new Rule("C153", "ProxyErrorReportValve useRedirect default",
            Category.CONFIG, Since.of("9.0.119", "10.1.56", "11.0.23"), "The valve now proxies the error page instead "
                    + "of redirecting to it unless useRedirect=\"true\".", "https://tomcat.apache.org/tomcat-11.0-doc/config/valve.html");
    public static final Rule ENCRYPT_ALGORITHM = new Rule("C154", "EncryptInterceptor default algorithm",
            Category.CONFIG, Since.of("9.0.121", "10.1.58", "11.0.25"), "The default encryptionAlgorithm changed to "
                    + "AES/GCM/NoPadding; nodes with different defaults cannot read each other's messages.", MIG9, MIG101,
            MIG11);
    public static final Rule UDS_CHECKS = new Rule("C155", "Unix domain socket directory checks", Category.CONFIG,
            Since.of("9.0.121", "10.1.58", "11.0.25"), "Tomcat checks the permissions of the directory that holds the "
                    + "socket (unixDomainSocketParentPermissions/-Owner).", HTTP11);
    public static final Rule DBCP1_NAMES = new Rule("C147", "Commons DBCP 1 pool attribute names", Category.CONFIG,
            Since.always(), "Tomcat's default connection pool is Commons DBCP 2 (since Tomcat 8.0): maxActive, maxWait "
                    + "and removeAbandoned are ignored, the pool runs with its defaults (8 connections, unlimited "
                    + "wait). They are renamed to maxTotal, maxWaitMillis and removeAbandonedOnBorrow/OnMaintenance.",
            "https://tomcat.apache.org/tomcat-11.0-doc/jndi-datasource-examples-howto.html");
    public static final Rule MAIL_SESSION = new Rule("C148", "Mail sessions use Jakarta Mail", Category.CONFIG,
            Since.of("10.0.0-M1"), "Tomcat creates jakarta.mail.Session objects; a Jakarta Mail implementation (or a "
                    + "converted JavaMail jar) must be in lib/.", MIG10);
    public static final Rule MANAGER_PERSIST_NOTES = new Rule("C118", "persistAuthenticationNotes removed",
            Category.CONFIG, Since.of("10.1.0-M1"), "The Manager attribute is not available in 10.1+.", MIG101);
    public static final Rule SYSPROP_ATTRIBUTE = new Rule("C138", "System property replaced by attribute",
            Category.CONFIG, Since.of("10.0.0-M1"), "Tomcat-specific system properties were replaced by attributes "
                    + "on Connector, Context, Manager or Engine.", MIG10, SYSPROPS11);
    public static final Rule STOCK_WEBAPP = new Rule("C141", "Bundled web application", Category.APPLICATION, null,
            "manager, host-manager, docs, examples and ROOT come from the new distribution; customizations of their "
                    + "META-INF/context.xml are carried over.");

    // ------------------------------------------------------------------ scripts / JVM

    public static final Rule JVM_OPTION = new Rule("S201", "JVM option not supported by target Java", Category.JVM,
            null, "The option makes the target JVM fail to start or is ignored.", JEP_GC_LOG);
    public static final Rule GC_LOGGING = new Rule("S203", "GC logging converted to unified logging", Category.JVM,
            null, "Java 9+ replaced -XX:+PrintGC* and -Xloggc options with -Xlog.", JEP_GC_LOG);
    public static final Rule SYSPROP_REMOVED = new Rule("S205", "Tomcat system property removed", Category.JVM,
            null, "The system property has no effect in the target version.", SYSPROPS11);
    public static final Rule LOGGING_CONFIG_ENV = new Rule("S206", "LOGGING_CONFIG renamed to CATALINA_LOGGING_CONFIG",
            Category.SCRIPT, Since.of("10.0.0-M4"), "catalina.sh/bat read CATALINA_LOGGING_CONFIG.", LOG10);
    public static final Rule ENDORSED = new Rule("S207", "Endorsed standards override removed", Category.SCRIPT,
            Since.of("10.1.0-M3"), "JAVA_ENDORSED_DIRS / java.endorsed.dirs are not supported on Java 9+.", LOG101);
    public static final Rule JAVA_HOME = new Rule("S208", "JAVA_HOME points to an unsupported Java", Category.SCRIPT,
            null, "The configured Java is too old for the target Tomcat.", WHICH);
    public static final Rule JVM_ROUTE_PROPERTY = new Rule("S210", "jvmRoute system property removed", Category.JVM,
            Since.of("10.1.0-M17"), "Set jvmRoute on the Engine element instead.", LOG101);
    public static final Rule ENV_FILE = new Rule("S211", "Environment file migrated", Category.SCRIPT, null,
            "setenv, /etc/default or /etc/sysconfig settings were carried over.");
    public static final Rule SYSTEMD = new Rule("S212", "systemd unit", Category.SERVICE, null,
            "A unit file for the new installation was generated.");
    public static final Rule WINDOWS_SERVICE = new Rule("S213", "Windows service", Category.SERVICE, null,
            "Service settings of the procrun service were carried over.");
    public static final Rule SCRIPT_REVIEW = new Rule("S214", "Script needs review", Category.SCRIPT, null,
            "Lines that could not be interpreted automatically.");

    // ------------------------------------------------------------------ libraries / applications

    public static final Rule LIB_CONVERTED = new Rule("L301", "Server library converted to jakarta",
            Category.LIBRARY, Since.of("10.0.0-M1"), "A javax-based jar in lib/ was converted with the Apache "
                    + "migration tool.", MIGTOOL);
    public static final Rule LIB_REPLACE = new Rule("L302", "Library has a Jakarta EE release", Category.LIBRARY,
            null, "Prefer the native jakarta version of this library over a converted copy.");
    public static final Rule LIB_EXTERNAL = new Rule("L304", "Class loader path outside the installation",
            Category.LIBRARY, null, "common/shared/server.loader reference directories that must be migrated too.");
    public static final Rule LIB_TOMCAT_SPECIFIC = new Rule("L305", "Tomcat-version-specific jar", Category.LIBRARY,
            null, "This jar belongs to a specific Tomcat version and must be replaced.");
    public static final Rule CUSTOM_COMPONENT = new Rule("L306", "Custom component uses Tomcat internals",
            Category.LIBRARY, null, "Internal APIs are not binary compatible between major versions; recompile.",
            MIG10, MIG101, MIG11);
    public static final Rule APP_CONVERTED = new Rule("A401", "Application converted to jakarta",
            Category.APPLICATION, Since.of("10.0.0-M1"), "Converted ahead of time with the Apache Tomcat migration "
                    + "tool for Jakarta EE.", MIGTOOL);
    public static final Rule APP_REMOVED_API = new Rule("A403", "Application uses an API removed in the target",
            Category.APPLICATION, null, "Calls to removed Servlet/Pages/EL/Annotations API members fail at runtime.",
            MIG101, MIG11);
    public static final Rule APP_INTERNAL_API = new Rule("A404", "Application uses Tomcat internal classes",
            Category.APPLICATION, null, "Internal APIs are not binary compatible across major versions.", MIG11);
    public static final Rule APP_BUNDLED_API = new Rule("A405", "Application bundles container API jars",
            Category.APPLICATION, null, "servlet-api/jsp-api/el-api jars inside WEB-INF/lib are ignored by Tomcat "
                    + "and should be removed.");
    public static final Rule APP_FRAMEWORK = new Rule("A406", "Framework has a native Jakarta release",
            Category.APPLICATION, null, "Binary conversion works for many apps; upgrading the framework in source is "
                    + "the long-term fix.");
    public static final Rule APP_PRECOMPILED_JSP = new Rule("A407", "Precompiled JSPs", Category.APPLICATION, null,
            "JSP classes compiled for one Tomcat version must be regenerated for another.", MIG9);
    public static final Rule APP_CONTEXT = new Rule("A408", "Application context.xml migrated", Category.APPLICATION,
            null, "META-INF/context.xml was migrated with the same rules as conf/context.xml.");
    public static final Rule APP_SIGNED = new Rule("A410", "Signed jars", Category.APPLICATION, null,
            "Conversion changes jar content, which invalidates signatures.", MIGTOOL);
    public static final Rule APP_JSP_PLUGIN = new Rule("A411", "jsp:plugin is a no-op", Category.APPLICATION,
            Since.of("10.1.0-M15"), "jsp:plugin no longer generates HTML (Pages 3.1).", LOG101);
    public static final Rule APP_PUSH = new Rule("A412", "HTTP/2 server push removed", Category.APPLICATION,
            Since.of("11.0.0-M12"), "newPushBuilder() always returns null.", MIG11);
    public static final Rule APP_SPRING_BOOT = new Rule("A413", "Spring Boot application", Category.SPRING_BOOT,
            null, "The embedded or targeted Tomcat is controlled by the Spring Boot version.",
            "https://docs.spring.io/spring-boot/system-requirements.html");
    public static final Rule APP_EXTERNAL = new Rule("A415", "Application outside the installation",
            Category.APPLICATION, null, "docBase points outside appBase; the converted copy is written separately.");
    public static final Rule APP_CLASS_VERSION = new Rule("A416", "Class files need a newer Java",
            Category.APPLICATION, null, "Classes compiled for a newer Java than the target runtime cannot load.");
    public static final Rule APP_MIXED = new Rule("A417", "Mixed javax/jakarta application", Category.APPLICATION,
            null, "The application references both namespaces.");
    public static final Rule APP_DESTINATION = new Rule("A418", "Applications share a destination",
            Category.APPLICATION, null, "Two applications of the old installation would deploy as one in the new "
                    + "installation (the same place, or shop.war next to shop/); only the first one is migrated, and "
                    + "the context descriptor of the other is renamed to *.xml.disabled.");
    public static final Rule APP_SUMMARY = new Rule("A400", "Application analysis", Category.APPLICATION, null,
            "Inventory of deployed web applications.");

    // ------------------------------------------------------------------ source / containers / verify

    public static final Rule SRC_DEPENDENCY = new Rule("P501", "Dependency updated", Category.SOURCE, null,
            "Java EE dependency replaced by its Jakarta EE equivalent.");
    public static final Rule SRC_JAVA = new Rule("P502", "Java release updated", Category.SOURCE, null,
            "Compiler release raised to the target Tomcat's minimum.");
    public static final Rule SRC_TEXT = new Rule("P503", "Sources converted", Category.SOURCE, null,
            "javax references in sources and resources converted.");
    public static final Rule SRC_WEBXML = new Rule("P504", "Deployment descriptor schema updated", Category.SOURCE,
            null, "web.xml uses the Jakarta EE namespace and current version.");
    public static final Rule SRC_OPENREWRITE = new Rule("P505", "OpenRewrite migration", Category.SOURCE, null,
            "Semantic refactoring with OpenRewrite recipes.", "https://docs.openrewrite.org/");
    public static final Rule SRC_API = new Rule("P506", "Source uses removed API", Category.SOURCE, null,
            "Code changes are needed for APIs removed from the specifications.");
    public static final Rule SRC_PLUGIN = new Rule("P507", "Build plugin", Category.SOURCE, null,
            "Build plugins that need updating or replacing.");
    public static final Rule SRC_SPRING_BOOT = new Rule("P508", "Spring Boot upgrade", Category.SPRING_BOOT, null,
            "Spring Boot 2.x uses Tomcat 9, 3.x uses Tomcat 10.1, 4.x uses Tomcat 11.");
    public static final Rule DOCKER_IMAGE = new Rule("K601", "Base image updated", Category.CONTAINER, null,
            "Official tomcat image tag mapped to the target version.", "https://hub.docker.com/_/tomcat");
    public static final Rule DOCKER_ENV = new Rule("K602", "Container JVM options", Category.CONTAINER, null,
            "JAVA_OPTS / CATALINA_OPTS in container definitions migrated.");
    public static final Rule DOCKER_FILE = new Rule("K603", "Copied configuration/applications", Category.CONTAINER,
            null, "Files copied into the image were migrated.");
    public static final Rule DOCKER_CUSTOM = new Rule("K608", "Custom base image or installation", Category.CONTAINER,
            null, "The image is not an official tomcat image; update it manually.");
    public static final Rule K8S = new Rule("K605", "Kubernetes manifest", Category.CONTAINER, null,
            "Image tags, environment and embedded configuration in manifests.");
    public static final Rule VERIFY = new Rule("V701", "Verification", Category.VERIFY, null,
            "Result of starting the migrated instance.");

    // OpenText products (sources: docs/OPENTEXT.md)
    public static final String OT_CWS_TOMCAT = "https://mimage.opentext.com/ot/2/devx/documentation/cws/kc/"
            + "setup_Tomcat.html";
    public static final String OT_AC_TOMCAT9 = "https://userapps.support.sap.com/sap/support/knowledge/en/3324222";
    public static final String OT_AC_NATIVE = "https://userapps.support.sap.com/sap/support/knowledge/en/3331486";
    public static final String OT_OTDS_UPGRADE = "https://forums.opentext.com/forums/developer/discussion/313044/"
            + "unable-to-upgrade-otds-from-21-2-to-24-3";
    public static final String OT_FORTIFY_SR = "https://www.microfocus.com/documentation/fortify-core-documents/2540/"
            + "appsec-sr-25.4.0.pdf";
    public static final Rule VENDOR_APP = new Rule("O901", "OpenText application", Category.VENDOR, null,
            "Recognized OpenText products and the Tomcat lines OpenText published for them. OpenText supports its "
                    + "own releases on a Tomcat line, not converted copies.",
            io.github.tomcatupgrader.vendor.OpenText.COMPATIBILITY_KB);
    public static final Rule VENDOR_SETTINGS = new Rule("O902", "OpenText settings inside an application",
            Category.VENDOR, null, "Settings kept inside an OpenText application (for example the Content Server "
                    + "address of Content Web Services) that a reinstall overwrites.", OT_CWS_TOMCAT);
    public static final Rule VENDOR_ENVIRONMENT = new Rule("O903", "OpenText native libraries",
            Category.VENDOR, null, "Archive Center and Brava! load native libraries through LD_LIBRARY_PATH, PATH "
                    + "or -Djava.library.path; the new Tomcat must get the same settings.", OT_AC_NATIVE);
    public static final Rule VENDOR_TOMCAT = new Rule("O904", "Tomcat settings for OpenText products",
            Category.VENDOR, null, "Tomcat settings that OpenText documents for its products (HTTP/2 with Imaging "
                    + "Web Viewer, multipart limits for Application Security, the Windows service OTDS refers to).",
            OT_FORTIFY_SR, OT_OTDS_UPGRADE);

    /** All rules declared in this class, for documentation and the {@code rules} command. */
    public static List<Rule> all() {
        List<Rule> out = new ArrayList<>();
        for (Field f : Rules.class.getFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == Rule.class) {
                try {
                    out.add((Rule) f.get(null));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        out.sort((a, b) -> a.id().compareTo(b.id()));
        return out;
    }
}

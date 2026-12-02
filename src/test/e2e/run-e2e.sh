#!/bin/bash
# End-to-end tests: builds the synthetic fixtures and runs every command of the tool against them, checking the
# migrated files, the reports and - with real Tomcat distributions - that the migrated instances start and serve the
# test applications.
#
#   run-e2e.sh WORK_DIR [SCENARIO...]
#
# Environment:
#   TC9_HOME, TC101_HOME, TC11_HOME   stock Apache Tomcat 9.0.x, 10.1.x and 11.0.x distributions (required)
#   TC9_NEW_HOME, TC101_NEW_HOME       newer patch releases of 9.0 and 10.1 for the minor-upgrade scenarios (optional)
#   TC9_JAVA_HOME                     Java 8 JDK for the Tomcat 9 patch verification
#   TARGET_JAVA                        JDK 17+ home used for the migrated instances (default: JDK 21 in /usr/lib/jvm)
#   TCU                                command that runs the tool (default: java -jar target/tomcat-upgrader-*-all.jar)
#   JARS_DIR                           third-party jars for the fixtures (see make-fixtures.sh)
#   E2E_NETWORK=1                      also run the scenarios that need the Apache mirrors and Maven Central
#   TCU_NET                            command that runs the tool for scenarios that start Maven or Gradle; they inherit
#                                      its environment (default: TCU)
#   MVN                                Maven command for building the Spring Boot applications (default: mvn)
#
# Scenarios: tarball101 tarball11 split11 legacy11 legacy101 debian windows container source springboot minor9 minor101
#            opentext shared
#            (default: all)
# Network scenarios: download springboot-real source-build (default with E2E_NETWORK=1)
set -uo pipefail

WORK=${1:?usage: run-e2e.sh WORK_DIR [SCENARIO...]}
shift
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
mkdir -p "$WORK"
WORK=$(cd "$WORK" && pwd)
FX="$WORK/fx"
OUT="$WORK/out"
: "${TC9_HOME:?}" "${TC101_HOME:?}" "${TC11_HOME:?}"
TARGET_JAVA=${TARGET_JAVA:-/usr/lib/jvm/java-21-openjdk-amd64}
if [ -z "${TCU:-}" ]; then
    JAR=$(ls "$ROOT"/target/tomcat-upgrader-*-all.jar 2>/dev/null | head -1)
    [ -n "$JAR" ] || { echo "build the jar first (./build.sh)" >&2; exit 1; }
    TCU="java -jar $JAR"
fi
SCENARIOS=${*:-tarball101 tarball11 split11 legacy11 legacy101 debian windows container source springboot minor9 minor101 \
    opentext shared \
${E2E_NETWORK:+download springboot-real source-build}}
TCU_NET=${TCU_NET:-$TCU}
MVN=${MVN:-mvn}

PASS=0
FAIL=0
FAILED=()
check() { # description command...
    local d=$1
    shift
    if "$@" >/dev/null 2>&1; then
        PASS=$((PASS + 1))
        echo "  ok    $d"
    else
        FAIL=$((FAIL + 1))
        FAILED+=("$CURRENT: $d")
        echo "  FAIL  $d"
    fi
}
has() { grep -q -- "$2" "$1"; }
lacks() { [ -f "$1" ] && ! grep -q -- "$2" "$1"; }
active_lacks() { [ -f "$1" ] && ! grep -v '^\s*#' "$1" | grep -v '^\s*rem ' | grep -q -- "$2"; }
exists() { [ -e "$1" ]; }
absent() { [ ! -e "$1" ]; }
strip_xml_comments() { python3 -I -c 'import re,sys; sys.stdout.write(re.sub(r"<!--.*?-->", "", sys.stdin.read(), flags=re.S))'; }
xml_lacks() { [ -f "$1" ] && ! strip_xml_comments < "$1" | grep -q -- "$2"; }
zip_has() { unzip -p "$1" "$2" | grep -q -- "$3"; }
zip_lacks_active() { ! unzip -p "$1" "$2" | strip_xml_comments | grep -q -- "$3"; }
rc_is() { [ "$RC" = "$1" ]; }
tcu() { # runs the tool, keeps its exit code in RC and its output in $OUT/<scenario>.log
    $TCU "$@" > "$OUT/$CURRENT.log" 2>&1
    RC=$?
}
want() { [[ " $SCENARIOS " == *" $1 "* ]]; }
tcu_net() { # like tcu, with TCU_NET
    $TCU_NET "$@" > "$OUT/$CURRENT.log" 2>&1
    RC=$?
}
glob_exists() { compgen -G "$1" > /dev/null; }
# a failed build whose compile errors are all in the given files (Maven "X.java:[l,c]", javac/Gradle "X.java:l: error")
build_errors_only() { # report file...
    local r=$1 f files
    shift
    files=$(grep -oE '[A-Za-z0-9_]+\.java:(\[[0-9]+,[0-9]+\]|[0-9]+: error)' "$r" | sed -E 's/:.*//' | sort -u)
    [ -n "$files" ] || return 1
    for f in $files; do
        [[ " $* " == *" $f "* ]] || return 1
    done
}
report_value() { # report key: the first word of the value of the "| key | value |" row
    grep -m1 "^| $2 |" "$1" | awk -F'|' '{split($3, w, " "); print w[1]}'
}
served() { # url text: GET url answers with text
    curl -s --noproxy '*' --max-time 5 "$1" | grep -q -- "$2"
}
plan() { # output options...: dry run of the migration into output that follows; report in output-plan
    local o=$1
    shift
    $TCU analyze "$@" --output "$o" --report-dir "$o-plan" > "$OUT/$CURRENT-plan.log" 2>&1
    check "dry run wrote nothing" absent "$o"
}
same_findings() { # dry-run report, migration report (JSON): the same findings, verification aside
    python3 -I - "$1" "$2" <<'PY'
import json, re, sys
PAST = {"convert": "Converted ", "migrate": "Migrated ", "update": "Updated ", "remove": "Removed "}
def findings(path):
    with open(path, encoding="utf-8") as f:
        found = json.load(f)["findings"]
    return sorted((x["rule"], x["severity"], x["fixed"], x["file"] or "",
                   re.sub(r"^(Would (convert|migrate|update|remove) |would be )",
                          lambda m: PAST.get(m.group(2) or "", ""), x["message"] or ""))
                  for x in found if x["rule"] != "V701")
sys.exit(0 if findings(sys.argv[1]) == findings(sys.argv[2]) else 1)
PY
}
same_plan() { # output: the migration reported exactly the findings its dry run planned
    same_findings "$1-plan/migration-report.json" "$1/upgrade-report/migration-report.json"
}
tree_sum() { # dir: one checksum over the names and contents of all files below dir
    (cd "$1" && find . -type f -print0 | sort -z | xargs -0 sha1sum | sha1sum)
}

echo "== building fixtures"
TC9_HOME=$TC9_HOME TC101_HOME=$TC101_HOME "$HERE/make-fixtures.sh" "$FX" > "$WORK/fixtures.log" 2>&1 \
    || { echo "fixture build failed, see $WORK/fixtures.log" >&2; exit 1; }
rm -rf "$OUT"
mkdir -p "$OUT"

PROBES="--probe /legacy-shop/hello --probe /legacy-shop/index.jsp --probe /legacy-shop/codec --probe /reports/db
        --probe /reports/index.jsp --probe /external/ping --probe /static-site/css/site.css"

if want tarball101; then
    CURRENT=tarball101
    echo "== $CURRENT: Tomcat 9 tarball -> 10.1"
    O="$OUT/$CURRENT"
    plan "$O" --source "$FX/tc9-tarball" --target-home "$TC101_HOME" --java-home "$TARGET_JAVA"
    tcu migrate --source "$FX/tc9-tarball" --output "$O" --target-home "$TC101_HOME" --java-home "$TARGET_JAVA" \
        --verify $PROBES
    R="$O/upgrade-report/migration-report.md"
    check "exit code 2 (open errors: removed Servlet APIs)" rc_is 2
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "migrated instance started" has "$R" "Migrated instance started"
    for p in /legacy-shop/hello /legacy-shop/index.jsp /legacy-shop/codec /reports/db /reports/index.jsp /external/ping \
        /static-site/css/site.css; do
        check "GET $p -> 200" has "$R" "GET $p -> HTTP 200"
    done
    check "removed Servlet API calls reported" has "$R" "isRequestedSessionIdFromUrl"
    check "bundled javax.servlet-api not reported as API use" lacks "$R" "javax.servlet-api-4.0.1.jar!javax.servlet.AsyncEvent"
    S="$O/conf/server.xml"
    check "APR connector replaced" lacks "$S" "Http11AprProtocol"
    check "SSL attributes moved to SSLHostConfig" has "$S" "<SSLHostConfig"
    check "PEM certificate kept" has "$S" 'certificateKeyFile="${catalina.base}/conf/tls/localhost-key.pem"'
    check "AJP requiredSecret renamed" has "$S" 'secret="s3cr3t-ajp"'
    check "JDBCRealm replaced" has "$S" "DataSourceRealm"
    check "access log %D kept in milliseconds" has "$S" '%{ms}T'
    check "ALLOW_BACKSLASH became allowBackslash" has "$S" 'allowBackslash="true"'
    check "jvmRoute moved to Engine" has "$S" 'jvmRoute="node1"'
    check "context.xml: Rfc6265CookieProcessor" has "$O/conf/context.xml" "Rfc6265CookieProcessor"
    check "context.xml: DBCP 2 names" has "$O/conf/context.xml" 'maxTotal="20"'
    check "context.xml: jakarta.mail.Session" has "$O/conf/context.xml" "jakarta.mail.Session"
    check "catalina.properties keeps app.env" has "$O/conf/catalina.properties" "app.env=prod"
    check "catalina.properties keeps jarsToSkip addition" has "$O/conf/catalina.properties" "hsqldb-\*.jar"
    check "logging.properties keeps maxDays = 30" has "$O/conf/logging.properties" "maxDays = 30"
    check "web.xml keeps listings=true" has "$O/conf/web.xml" "<param-value>true</param-value>"
    check "web.xml: STRICT_WHITESPACE became strictWhitespace" has "$O/conf/web.xml" "strictWhitespace"
    check "shared.loader directory migrated" exists "$O/shared/lib/commons-lang3.jar"
    check "setenv.sh: CMS removed" active_lacks "$O/bin/setenv.sh" "UseConcMarkSweepGC"
    check "setenv.sh: GC logging converted" has "$O/bin/setenv.sh" "Xlog:gc\*:file="
    check "setenv.sh: JAVA_HOME updated" has "$O/bin/setenv.sh" "JAVA_HOME=$TARGET_JAVA"
    check "setenv.sh: CATALINA_LOGGING_CONFIG" has "$O/bin/setenv.sh" "CATALINA_LOGGING_CONFIG="
    check "custom valve converted" has "$R" "Converted custom-valve.jar"
    check "external application relocated" exists "$O/external-apps/external.war"
    check "legacy-shop converted to jakarta" zip_has "$O/webapps/legacy-shop.war" "WEB-INF/web.xml" "web-app"
    check "manager customization kept" grep -Fq -e '10.1.0.0/16' -e '10\.1\.\d+\.\d+' \
        "$O/webapps/manager/META-INF/context.xml"
fi

if want tarball11; then
    CURRENT=tarball11
    echo "== $CURRENT: Tomcat 9 tarball -> 11.0"
    O="$OUT/$CURRENT"
    plan "$O" --source "$FX/tc9-tarball" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA"
    tcu migrate --source "$FX/tc9-tarball" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --verify $PROBES
    R="$O/upgrade-report/migration-report.md"
    check "exit code 2" rc_is 2
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "migrated instance started" has "$R" "Migrated instance started"
    check "GET /legacy-shop/index.jsp -> 200 (JSTL 1.2 converted)" has "$R" "GET /legacy-shop/index.jsp -> HTTP 200"
    check "GET /reports/db -> 200" has "$R" "GET /reports/db -> HTTP 200"
    check "codec failure predicted (Base64 removed in 11)" has "$R" "org.apache.tomcat.util.codec.binary.Base64"
    check "codec fails at runtime as predicted" has "$R" "GET /legacy-shop/codec -> HTTP 500"
    check "catalina.policy dropped" absent "$O/conf/catalina.policy"
    check "rejectIllegalHeader removed" lacks "$O/conf/server.xml" "rejectIllegalHeader"
    check "FailedRequestFilter commented out in the app" zip_lacks_active "$O/webapps/legacy-shop.war" \
        "WEB-INF/web.xml" "FailedRequestFilter"
    check "xssProtectionEnabled commented out" zip_lacks_active "$O/webapps/legacy-shop.war" "WEB-INF/web.xml" \
        "xssProtectionEnabled"
fi

if want split11; then
    CURRENT=split11
    echo "== $CURRENT: Tomcat 10.1 with separate CATALINA_BASE -> 11.0"
    O="$OUT/$CURRENT"
    HOME_SUM=$(tree_sum "$TC11_HOME")
    plan "$O" --source "$FX/tc101-home" --source-base "$FX/tc101-base" --target-home "$TC11_HOME" \
        --java-home "$TARGET_JAVA" --systemd-unit "$FX/tc101.service"
    tcu migrate --source "$FX/tc101-home" --source-base "$FX/tc101-base" --output "$O" --target-home "$TC11_HOME" \
        --java-home "$TARGET_JAVA" --systemd-unit "$FX/tc101.service" --verify --probe /modern-api/status
    R="$O/upgrade-report/migration-report.md"
    check "shared CATALINA_HOME unchanged" [ "$(tree_sum "$TC11_HOME")" = "$HOME_SUM" ]
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "migrated instance started" has "$R" "Migrated instance started"
    check "GET /modern-api/status -> 200" has "$R" "GET /modern-api/status -> HTTP 200"
    check "target CATALINA_HOME not written to" absent "$TC11_HOME/lib/custom-valve.jar"
    check "allowHostHeaderMismatch removed" lacks "$O/conf/server.xml" "allowHostHeaderMismatch"
    check "WebdavFixFilter removed from the app" xml_lacks "$O/webapps/modern-api/WEB-INF/web.xml" "WebdavFixFilter"
    check "server push reported" has "$R" "newPushBuilder"
    check "unit: -security removed" lacks "$O/systemd/tc101.service" "-security"
    check "unit: JAVA_HOME updated" has "$O/systemd/tc101.service" "JAVA_HOME=$TARGET_JAVA"
    check "unit: UseParallelOldGC replaced" has "$O/systemd/tc101.service" "UseParallelGC"
    check "setenv: UseBiasedLocking removed" active_lacks "$O/bin/setenv.sh" "UseBiasedLocking"
fi

if want legacy11; then
    CURRENT=legacy11
    echo "== $CURRENT: Tomcat 9 with separate CATALINA_BASE -> 11.0 on a shared home without the migration tool, --apps legacy"
    O="$OUT/$CURRENT"
    SHARED="$WORK/tc11-shared"
    rm -rf "$SHARED" "$WORK/tc9-base"
    cp -a "$TC11_HOME" "$SHARED"
    rm -f "$SHARED"/lib/jakartaee-migration-*.jar
    cp -a "$FX/tc9-tarball" "$WORK/tc9-base"
    HOME_SUM=$(tree_sum "$SHARED")
    plan "$O" --source "$TC9_HOME" --source-base "$WORK/tc9-base" --target-home "$SHARED" --apps legacy \
        --java-home "$TARGET_JAVA"
    tcu migrate --source "$TC9_HOME" --source-base "$WORK/tc9-base" --output "$O" --target-home "$SHARED" \
        --apps legacy --java-home "$TARGET_JAVA" --verify --probe /legacy-shop/hello --probe /reports/db
    R="$O/upgrade-report/migration-report.md"
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "dry run planned the migration tool in the new base" has "$O-plan/migration-report.md" \
        "Added the Apache migration tool to the new CATALINA_BASE/lib"
    check "shared CATALINA_HOME unchanged" [ "$(tree_sum "$SHARED")" = "$HOME_SUM" ]
    check "migration tool placed in the new CATALINA_BASE/lib" exists "$O/lib/jakartaee-migration-shaded.jar"
    check "applications placed in the legacy app base" exists "$O/webapps-javaee/legacy-shop.war"
    check "legacy application descriptors migrated" zip_lacks_active "$O/webapps-javaee/legacy-shop.war" \
        "META-INF/context.xml" "LegacyCookieProcessor"
    check "migrated instance started" has "$R" "Migrated instance started"
    check "GET /legacy-shop/hello -> 200 (converted by Tomcat at deployment)" has "$R" \
        "GET /legacy-shop/hello -> HTTP 200"
    check "GET /reports/db -> 200" has "$R" "GET /reports/db -> HTTP 200"
fi

if want legacy101; then
    CURRENT=legacy101
    echo "== $CURRENT: Tomcat 10.1 with javax applications in an absolute legacyAppBase -> 11.0"
    O="$OUT/$CURRENT"
    STAGING="$WORK/legacy-staging"
    rm -rf "$STAGING" "$WORK/tc101-legacy-base"
    mkdir -p "$STAGING"
    cp "$FX/tc9-tarball/webapps/legacy-shop.war" "$STAGING/"
    cp -a "$FX/tc101-base" "$WORK/tc101-legacy-base"
    python3 -I - "$WORK/tc101-legacy-base/conf/server.xml" "$STAGING" <<'PY'
import re, sys
path, staging = sys.argv[1], sys.argv[2]
with open(path, encoding="utf-8") as f:
    xml = f.read()
xml, n = re.subn(r'(<Host\b[^>]*?name="localhost")', r'\1 legacyAppBase="' + staging + '"', xml, count=1)
assert n == 1
with open(path, "w", encoding="utf-8") as f:
    f.write(xml)
PY
    STAGING_SUM=$(tree_sum "$STAGING")
    HOME_SUM=$(tree_sum "$TC11_HOME")
    plan "$O" --source "$FX/tc101-home" --source-base "$WORK/tc101-legacy-base" --target-home "$TC11_HOME" \
        --java-home "$TARGET_JAVA"
    tcu migrate --source "$FX/tc101-home" --source-base "$WORK/tc101-legacy-base" --output "$O" \
        --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --verify --probe /legacy-shop/hello
    R="$O/upgrade-report/migration-report.md"
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "old legacy app base unchanged" [ "$(tree_sum "$STAGING")" = "$STAGING_SUM" ]
    check "shared CATALINA_HOME unchanged" [ "$(tree_sum "$TC11_HOME")" = "$HOME_SUM" ]
    check "Host legacyAppBase moved into the new base" has "$O/conf/server.xml" \
        'legacyAppBase="webapps-javaee-Catalina-localhost"'
    check "legacy application carried over" exists "$O/webapps-javaee-Catalina-localhost/legacy-shop.war"
    check "carried-over descriptors migrated" zip_lacks_active "$O/webapps-javaee-Catalina-localhost/legacy-shop.war" \
        "META-INF/context.xml" "LegacyCookieProcessor"
    check "GET /legacy-shop/hello -> 200 (converted by Tomcat 11 at deployment)" has "$R" \
        "GET /legacy-shop/hello -> HTTP 200"
fi

if want debian; then
    CURRENT=debian
    echo "== $CURRENT: Debian tomcat9 package layout -> tomcat10 (10.1)"
    O="$OUT/$CURRENT"
    plan "$O" --source "$FX/debian-root/var/lib/tomcat9" --target-home "$TC101_HOME" --java-home "$TARGET_JAVA"
    tcu migrate --source "$FX/debian-root/var/lib/tomcat9" --output "$O" --target-home "$TC101_HOME" \
        --java-home "$TARGET_JAVA" --verify
    R="$O/upgrade-report/migration-report.md"
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "migrated instance started" has "$R" "Migrated instance started"
    check "staged /etc/tomcat10/server.xml" exists "$O/etc/tomcat10/server.xml"
    check "staged /etc/default/tomcat10" exists "$O/etc/default/tomcat10"
    check "apply.sh written" exists "$O/apply.sh"
    check "default file: CMS removed" active_lacks "$O/etc/default/tomcat10" "UseConcMarkSweepGC"
    check "drop-in carried over" exists "$O/etc/systemd/system/tomcat10.service.d/override.conf"
    check "drop-in paths renamed" has "$O/etc/systemd/system/tomcat10.service.d/override.conf" "/var/lib/tomcat10/"
    check "vendor unit not staged" absent "$O/lib/systemd/system/tomcat10.service"
    check "manager descriptor points to tomcat10-admin" has "$O/etc/tomcat10/Catalina/localhost/manager.xml" \
        "/usr/share/tomcat10-admin/manager"
    check "local policy fragment paths renamed" has "$O/etc/tomcat10/policy.d/50local.policy" "/var/lib/tomcat10/"
    check "packaged policy fragment left to the package" absent "$O/etc/tomcat10/policy.d/03catalina.policy"
fi

if want windows; then
    CURRENT=windows
    echo "== $CURRENT: Tomcat 9 Windows service -> 11.0"
    O="$OUT/$CURRENT"
    plan "$O" --source "$FX/tc9-windows" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --windows-service-export "$FX/tomcat9-service.reg"
    tcu migrate --source "$FX/tc9-windows" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --windows-service-export "$FX/tomcat9-service.reg"
    check "dry run planned exactly what the migration did" same_plan "$O"
    S="$O/bin/install-service-Tomcat11.bat"
    check "service script written" exists "$S"
    check "service script updates Tomcat11" has "$S" "//US//Tomcat11"
    check "service heap carried over" has "$S" "--JvmMx 1024"
    check "service options: MaxPermSize removed" lacks "$S" "MaxPermSize"
    check "service options: old paths mapped" has "$S" '%CATALINA_BASE%\\logs\\gc.log'
    check "setenv.bat: GC logging converted" has "$O/bin/setenv.bat" "Xlog:gc"
fi

if want container; then
    CURRENT=container
    echo "== $CURRENT: Dockerfile and Kubernetes manifests -> 11.0"
    O="$OUT/$CURRENT"
    $TCU container --dry-run --dockerfile "$FX/docker/Dockerfile" --k8s "$FX/docker/k8s" --k8s "$FX/docker/chart" \
        --output "$O" --target 11.0 --docker-java 21 --report-dir "$O-plan" > "$OUT/$CURRENT-plan.log" 2>&1
    PLAN_RC=$?
    check "dry run wrote nothing" absent "$O"
    tcu container --dockerfile "$FX/docker/Dockerfile" --k8s "$FX/docker/k8s" --k8s "$FX/docker/chart" \
        --output "$O" --target 11.0 --docker-java 21
    check "dry run found the errors of the copied application (exit code $RC)" [ "$PLAN_RC" = "$RC" ]
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "FROM updated" has "$O/docker/Dockerfile" "FROM tomcat:11.0"
    check "Dockerfile JVM options migrated" lacks "$O/docker/Dockerfile" "UseConcMarkSweepGC"
    check "copied server.xml migrated" lacks "$O/docker/conf/server.xml" "Http11AprProtocol"
    check "copied WAR converted" zip_has "$O/docker/target/shop.war" "META-INF/context.xml" "Rfc6265"
    check "deployment image updated" has "$O/docker/k8s/deployment.yaml" "image: tomcat:11.0"
    check "embedded context.xml migrated" has "$O/docker/k8s/deployment.yaml" "Rfc6265CookieProcessor"
    check "Helm values tag updated" has "$O/docker/chart/values.yaml" 'tag: "11.0'
fi

if want source; then
    CURRENT=source
    echo "== $CURRENT: Maven, Gradle and Spring Boot projects -> 11.0"
    $TCU source --dry-run --project "$FX/projects/maven-war" --target 11.0 --report-dir "$OUT/maven-war-plan" \
        > "$OUT/$CURRENT-plan.log" 2>&1
    tcu source --project "$FX/projects/maven-war" --output "$OUT/maven-war" --target 11.0
    check "maven-war: dry run planned exactly what the migration did" same_findings \
        "$OUT/maven-war-plan/migration-report.json" "$OUT/maven-war-upgrade-report/migration-report.json"
    P="$OUT/maven-war"
    check "pom: servlet API 6.1" has "$P/pom.xml" "<artifactId>jakarta.servlet-api</artifactId>"
    check "pom: JSTL 3 implementation added" has "$P/pom.xml" "org.glassfish.web"
    check "pom: Java 17" has "$P/pom.xml" "<maven.compiler.source>17<"
    check "pom: tomcat.version" has "$P/pom.xml" "<tomcat.version>11.0"
    check "sources use jakarta" has "$P/src/main/java/com/example/shop/HelloServlet.java" "import jakarta.servlet"
    check "encodeUrl fixed" has "$P/src/main/java/com/example/shop/LegacyApiServlet.java" "encodeURL("
    check "web.xml: Servlet 6.1 schema" has "$P/src/main/webapp/WEB-INF/web.xml" 'version="6.1"'
    check "web.xml: FailedRequestFilter commented out" xml_lacks "$P/src/main/webapp/WEB-INF/web.xml" \
        "FailedRequestFilter"
    $TCU source --dry-run --project "$FX/projects/gradle-war" --target 11.0 --report-dir "$OUT/gradle-war-plan" \
        > "$OUT/$CURRENT-plan.log" 2>&1
    tcu source --project "$FX/projects/gradle-war" --output "$OUT/gradle-war" --target 11.0
    check "gradle-war: dry run planned exactly what the migration did" same_findings \
        "$OUT/gradle-war-plan/migration-report.json" "$OUT/gradle-war-upgrade-report/migration-report.json"
    # a project directory that cannot be read fails the migration instead of being left out (needs a user
    # without root rights: root reads everything)
    AS=""
    if [ "$(id -u)" = 0 ] && command -v runuser > /dev/null; then AS="runuser -u nobody --"; fi
    if [ "$(id -u)" != 0 ] || [ -n "$AS" ]; then
        U="$WORK/unreadable"
        rm -rf "$U"
        mkdir -p "$U"
        cp -a "$FX/projects/maven-war" "$U/project"
        mkdir -p "$U/project/src/main/resources"
        echo "greeting=hello" > "$U/project/src/main/resources/app.properties"
        [ -n "$AS" ] && chown -R nobody "$U"
        chmod 000 "$U/project/src/main/resources"
        # $TCU may be a command with arguments ("java -jar ..."), like everywhere in this script
        $AS $TCU source --project "$U/project" --output "$U/out" --target 11.0 > "$OUT/$CURRENT-unreadable.log" 2>&1
        UNREADABLE_RC=$?
        chmod 700 "$U/project/src/main/resources"
        check "an unreadable project directory fails the migration (exit code $UNREADABLE_RC, expected 1)" \
            [ "$UNREADABLE_RC" = 1 ]
    fi
    check "gradle: jakarta servlet API" has "$OUT/gradle-war/build.gradle" "jakarta.servlet:jakarta.servlet-api:6.1.0"
    check "gradle: Java 17" has "$OUT/gradle-war/build.gradle" "sourceCompatibility = '17'"
    tcu source --project "$FX/projects/boot2" --output "$OUT/boot2" --target 11.0 --spring-boot-version 4.0.0
    check "boot: parent 4.0.0" has "$OUT/boot2/pom.xml" "<version>4.0.0</version>"
    check "boot: jakarta.validation" has "$OUT/boot2/src/main/java/com/example/boot/OrdersApplication.java" \
        "import jakarta.validation"
fi

if want springboot; then
    CURRENT=springboot
    echo "== $CURRENT: embedded Tomcat patch upgrade in an executable jar"
    O="$OUT/$CURRENT"
    mkdir -p "$O"
    V=$(ls "$FX/boot/embed" | sed -n 's/tomcat-embed-core-\(.*\)\.jar/\1/p')
    $TCU springboot --dry-run --jar "$FX/boot/orders-service.jar" --target "$V" --output "$O/orders-service.jar" \
        --embed-jars-dir "$FX/boot/embed" --report-dir "$O/plan" > "$OUT/$CURRENT-plan.log" 2>&1
    check "dry run wrote nothing" absent "$O/orders-service.jar"
    tcu springboot --jar "$FX/boot/orders-service.jar" --target "$V" \
        --output "$O/orders-service.jar" --embed-jars-dir "$FX/boot/embed" --report-dir "$O/report"
    check "exit code 0" rc_is 0
    check "dry run planned exactly what the migration did" same_findings "$O/plan/migration-report.json" \
        "$O/report/migration-report.json"
    check "embedded Tomcat replaced" sh -c "unzip -l '$O/orders-service.jar' | grep -q 'tomcat-embed-core-10.1.[0-9]*.jar' && ! unzip -l '$O/orders-service.jar' | grep -q 'tomcat-embed-core-10.1.20.jar'"
    check "nested jars stored uncompressed" sh -c "unzip -v '$O/orders-service.jar' | grep 'BOOT-INF/lib/tomcat-embed-core' | grep -q Stored"
    check "classpath.idx updated" sh -c "unzip -p '$O/orders-service.jar' BOOT-INF/classpath.idx | grep -qv 10.1.20"
fi

if want minor9 && [ -n "${TC9_NEW_HOME:-}" ]; then
    CURRENT=minor9
    echo "== $CURRENT: Tomcat 9 patch upgrade (--target-home of a newer 9.0.x)"
    O="$OUT/$CURRENT"
    # no --java-home: the installation keeps its Java 8 (setenv.sh), so JVM options must stay valid for Java 8
    plan "$O" --source "$FX/tc9-tarball" --target-home "$TC9_NEW_HOME"
    tcu migrate --source "$FX/tc9-tarball" --output "$O" --target-home "$TC9_NEW_HOME" --verify \
        --probe /legacy-shop/hello --probe /legacy-shop/codec --probe /external/ping --probe /static-site/css/site.css
    R="$O/upgrade-report/migration-report.md"
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "minor upgrade detected" has "$R" "Upgrade type | minor"
    check "migrated instance started" has "$R" "Migrated instance started"
    for p in /legacy-shop/hello /legacy-shop/codec /external/ping /static-site/css/site.css; do
        check "GET $p -> 200" has "$R" "GET $p -> HTTP 200"
    done
    check "applications copied, not converted" zip_has "$O/webapps/legacy-shop.war" "WEB-INF/web.xml" "xmlns.jcp.org"
    check "custom valve not converted" sh -c "unzip -l '$O/lib/custom-valve.jar' | grep -q HeaderValve && ! grep -q 'Converted custom-valve' '$R'"
    check "external application kept in place" has "$O/conf/Catalina/localhost/external.xml" "$FX/external-apps/external.war"
    check "server.xml keeps the APR connector" has "$O/conf/server.xml" "Http11AprProtocol"
    check "setenv.sh keeps Java 8 GC options" has "$O/bin/setenv.sh" "UseConcMarkSweepGC"
    check "setenv.sh keeps -Xloggc (no -Xlog on Java 8)" has "$O/bin/setenv.sh" "Xloggc:"
    check "catalina.properties customizations kept" has "$O/conf/catalina.properties" "app.env=prod"
    check "security fixes listed" has "$R" "CVE-"
    check "nothing converted to jakarta" lacks "$O/conf/context.xml" "jakarta."
fi

if want minor101 && [ -n "${TC101_NEW_HOME:-}" ]; then
    CURRENT=minor101
    echo "== $CURRENT: Tomcat 10.1 patch upgrade with separate CATALINA_BASE"
    O="$OUT/$CURRENT"
    plan "$O" --source "$FX/tc101-home" --source-base "$FX/tc101-base" --target-home "$TC101_NEW_HOME" \
        --java-home "$TARGET_JAVA"
    tcu migrate --source "$FX/tc101-home" --source-base "$FX/tc101-base" --output "$O" --target-home "$TC101_NEW_HOME" \
        --java-home "$TARGET_JAVA" --verify --probe /modern-api/status
    R="$O/upgrade-report/migration-report.md"
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "exit code 0" rc_is 0
    check "minor upgrade detected" has "$R" "Upgrade type | minor"
    check "migrated instance started" has "$R" "Migrated instance started"
    check "GET /modern-api/status -> 200" has "$R" "GET /modern-api/status -> HTTP 200"
    check "header validation attributes kept (still supported in 10.1)" has "$O/conf/server.xml" "rejectIllegalHeader"
    check "catalina.policy kept (SecurityManager still exists in 10.1)" exists "$O/conf/catalina.policy"
    check "security fixes listed" has "$R" "X801"
    tcu analyze --source "$FX/tc101-home" --source-base "$FX/tc101-base" --target patch --report-dir "$O-analyze"
    check "analyze --target patch picks the newest 10.1" has "$O-analyze/migration-report.md" "Upgrade type | minor"
fi

if want opentext; then
    CURRENT=opentext
    echo "== $CURRENT: OpenText applications on Tomcat 9 -> 11 (also skipped, unchecked, via 10.1), patch upgrade"
    OTAG=""
    if [ -n "${E2E_NETWORK:-}" ]; then
        # the real AppWorks Gateway Tomcat listener, published by OpenText on Maven Central
        G="$WORK/otag"
        rm -rf "$G"
        mkdir -p "$G"
        U=https://repo.maven.apache.org/maven2/com/opentext/otag/tomcat/otag-tomcat-listener/16.3.0
        # Maven Central may limit the request rate: try again after a pause
        for _ in 1 2 3; do
            if curl -fsS -o "$G/otag-tomcat-listener-16.3.0.jar" "$U/otag-tomcat-listener-16.3.0.jar" \
                && [ "$(sha1sum "$G/otag-tomcat-listener-16.3.0.jar" | cut -d' ' -f1)" = "$(curl -fsS \
                    "$U/otag-tomcat-listener-16.3.0.jar.sha1" | cut -c1-40)" ]; then
                OTAG="$G/otag-tomcat-listener-16.3.0.jar"
                break
            fi
            sleep 5
        done
        [ -n "$OTAG" ] || echo "  skip  OpenText listener checks: the listener could not be downloaded from Maven Central"
    fi
    "$HERE/make-opentext-fixtures.sh" "$FX/opentext" "$TC9_HOME" "$OTAG" >> "$WORK/fixtures.log" 2>&1 \
        || { echo "OpenText fixture build failed, see $WORK/fixtures.log" >&2; exit 1; }
    S="$FX/opentext/ot-tc9"
    O="$OUT/$CURRENT-11"
    plan "$O" --source "$S" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA"
    tcu migrate --source "$S" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --verify \
        --probe /portal/home --probe /cws/ping --probe /otdsws/health
    R="$O/upgrade-report/migration-report.md"
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "exit code 0 (OpenText applications migrated with warnings)" rc_is 0
    check "OTDS recognized with its version" has "$R" "OpenText Directory Services (OTDS) 21.2.0"
    check "OTDS: what OpenText published for Tomcat 10.1" has "$R" "Tomcat 10.1 needs OTDS 23.1 or later"
    check "converted OpenText applications marked as test only" has "$R" "use the result for tests only"
    check "OTDS converted outside its installation" exists "$O/external-apps/otdsws"
    check "OTDS descriptor points to the converted copy" has "$O/conf/Catalina/localhost/otdsws.xml" \
        "$O/external-apps/otdsws"
    check "Content Web Services converted" exists "$O/webapps/cws"
    check "Content Web Services settings to re-apply" has "$R" "LivelinkServer=cs.example.com, LivelinkServerPort=2099"
    check "Archive Center: keep its Tomcat on 9.0" has "$R" "Keep the Tomcat that hosts Archive Center on 9.0"
    check "Archive Center native library path kept" has "$R" "/opt/opentext/otac/software/lib kept"
    check "Brava! license library path kept" has "$R" "/opt/opentext/brava/license kept"
    check "Imaging Web Viewer HTTP/2 note" has "$R" "unresponsive in Firefox"
    check "own application with OTDS client classes converted" exists "$O/webapps/portal"
    check "migrated instance started" has "$R" "Migrated instance started"
    check "GET /portal/home -> 200" has "$R" "GET /portal/home -> HTTP 200"
    check "converted CWS answers" has "$R" "GET /cws/ping -> HTTP 200"
    check "converted OTDS answers" has "$R" "GET /otdsws/health -> HTTP 200"
    if [ -n "$OTAG" ]; then
        check "OpenText listener kept in lib/" exists "$O/lib/otag-tomcat-listener-16.3.0.jar"
        check "OpenText listener uses only stable Tomcat API" has "$R" "uses only Tomcat's stable API"
        V=$(report_value "$R" "Verification directory")
        check "OpenText listener ran on Tomcat 11 (after_start event)" grep -q 'after_start' "$V/logs/console.log"
    fi
    plan "$O-skip" --source "$S" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --vendor-apps skip
    tcu migrate --source "$S" --output "$O-skip" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --vendor-apps skip
    R="$O-skip/upgrade-report/migration-report.md"
    check "--vendor-apps skip: dry run planned exactly what the migration did" same_plan "$O-skip"
    check "--vendor-apps skip: what to install instead" has "$R" "is left out (--vendor-apps skip): install the"
    check "--vendor-apps skip: OTDS descriptor disabled" exists "$O-skip/conf/Catalina/localhost/otdsws.xml.disabled"
    check "--vendor-apps skip: OTDS descriptor not active" absent "$O-skip/conf/Catalina/localhost/otdsws.xml"
    check "--vendor-apps skip: Content Web Services left out" absent "$O-skip/webapps/cws"
    check "--vendor-apps skip: own application still converted" exists "$O-skip/webapps/portal"
    plan "$O-nochecks" --source "$S" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --no-vendor-checks
    tcu migrate --source "$S" --output "$O-nochecks" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --no-vendor-checks
    R="$O-nochecks/upgrade-report/migration-report.md"
    check "--no-vendor-checks: dry run planned exactly what the migration did" same_plan "$O-nochecks"
    check "--no-vendor-checks: no OpenText findings" lacks "$R" "O90[0-9]"
    check "--no-vendor-checks: applications converted like any other" exists "$O-nochecks/webapps/cws"
    plan "$O-appskip" --source "$S" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --no-vendor-checks \
        --apps skip
    tcu migrate --source "$S" --output "$O-appskip" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --no-vendor-checks --apps skip
    check "--apps skip: dry run planned exactly what the migration did" same_plan "$O-appskip"
    check "--apps skip: no application copied" absent "$O-appskip/webapps/cws"
    check "--apps skip: OTDS descriptor not active" absent "$O-appskip/conf/Catalina/localhost/otdsws.xml"
    check "--apps skip: OTDS descriptor disabled" exists "$O-appskip/conf/Catalina/localhost/otdsws.xml.disabled"
    # --force replaces the previous result in the output, and only when the new one is complete
    PREVIOUS=$(tree_sum "$O")
    mkdir -p "$OUT/broken"
    printf 'not an archive' > "$OUT/broken/apache-tomcat-11.0.29.tar.gz"
    tcu migrate --source "$S" --output "$O" --target-dist "$OUT/broken/apache-tomcat-11.0.29.tar.gz" \
        --java-home "$TARGET_JAVA" --vendor-apps skip --force
    check "--force with a broken archive fails" rc_is 1
    check "--force with a broken archive leaves the working result as it was" test "$(tree_sum "$O")" = "$PREVIOUS"
    tcu migrate --source "$S" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --vendor-apps skip
    check "rerun without --force refused" rc_is 1
    tcu migrate --source "$S" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --vendor-apps skip --force
    check "--force: rerun succeeded" rc_is 0
    check "--force: CWS of the earlier run is gone" absent "$O/webapps/cws"
    check "--force: OTDS descriptor disabled" exists "$O/conf/Catalina/localhost/otdsws.xml.disabled"
    check "--force: OTDS copy of the earlier run is gone" absent "$O/external-apps/otdsws"
    check "--force: nothing set aside is left" absent "$O/.tomcat-upgrader-previous"
    cp -a "$O" "$O-copy"
    COPY=$(tree_sum "$O-copy")
    tcu migrate --source "$S" --output "$O-copy" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "--force refuses a copy of an output (not created there)" rc_is 1
    check "--force leaves the copy alone" test "$(tree_sum "$O-copy")" = "$COPY"
    # copies of external applications in a directory of their own are replaced like the output: a copy of the
    # installation with its own OTDS, which gets a new release between the runs
    X="$OUT/$CURRENT-ext-src"
    cp -a "$S" "$X"
    cp -a "$(dirname "$S")/opentext/otds/otdsws" "$OUT/$CURRENT-otdsws"
    sed -i "s|docBase=\"[^\"]*\"|docBase=\"$OUT/$CURRENT-otdsws\"|" "$X/conf/Catalina/localhost/otdsws.xml"
    printf 'release 1' > "$OUT/$CURRENT-otdsws/release.txt"
    E="$OUT/$CURRENT-external"
    tcu migrate --source "$X" --output "$O-ext" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --external-apps-dir "$E"
    check "--external-apps-dir: OTDS converted there" exists "$E/$CURRENT-otdsws/release.txt"
    check "--external-apps-dir: the descriptor points there" has "$O-ext/conf/Catalina/localhost/otdsws.xml" \
        "$E/$CURRENT-otdsws"
    EXT=$(tree_sum "$E")
    OUTPUT=$(tree_sum "$O-ext")
    rm "$OUT/$CURRENT-otdsws/release.txt"
    printf 'release 2' > "$OUT/$CURRENT-otdsws/release2.txt"
    printf 'a file' > "$OUT/$CURRENT-blocked"
    tcu migrate --source "$X" --output "$O-ext" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --external-apps-dir "$E" --force --report-dir "$OUT/$CURRENT-blocked/report"
    check "--external-apps-dir: a run that fails at the end" rc_is 1
    check "--external-apps-dir: leaves the output as it was" test "$(tree_sum "$O-ext")" = "$OUTPUT"
    check "--external-apps-dir: and the earlier release of OTDS" test "$(tree_sum "$E")" = "$EXT"
    tcu migrate --source "$X" --output "$O-ext" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --external-apps-dir "$E" --force
    check "--external-apps-dir: rerun succeeded" rc_is 0
    check "--external-apps-dir: the new release is there" exists "$E/$CURRENT-otdsws/release2.txt"
    check "--external-apps-dir: nothing of the earlier release stays" absent "$E/$CURRENT-otdsws/release.txt"
    check "--external-apps-dir: nothing set aside is left" absent "$E/.tomcat-upgrader-previous"
    FIRST=$(tree_sum "$E/$CURRENT-otdsws")
    tcu migrate --source "$X" --output "$O-ext2" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --external-apps-dir "$E"
    check "--external-apps-dir: a second migration may share the directory" rc_is 0
    check "--external-apps-dir: its copy goes elsewhere" has "$O-ext2/conf/Catalina/localhost/otdsws.xml" \
        "$E/Catalina-localhost/$CURRENT-otdsws"
    check "--external-apps-dir: the first copy stays" test "$(tree_sum "$E/$CURRENT-otdsws")" = "$FIRST"
    # the installation now uses that jakarta copy itself: kept in place, and still served after a forced rerun
    sed -i "s|docBase=\"[^\"]*\"|docBase=\"$E/$CURRENT-otdsws\"|" "$X/conf/Catalina/localhost/otdsws.xml"
    tcu migrate --source "$X" --output "$O-ext" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --external-apps-dir "$E" --force --verify --probe /otdsws/health
    check "--external-apps-dir: rerun with the copy in use succeeded" rc_is 0
    check "--external-apps-dir: the copy in use stays" test "$(tree_sum "$E/$CURRENT-otdsws")" = "$FIRST"
    check "--external-apps-dir: the descriptor keeps pointing to it" has \
        "$O-ext/conf/Catalina/localhost/otdsws.xml" "$E/$CURRENT-otdsws"
    check "--external-apps-dir: OTDS still answers" has "$O-ext/upgrade-report/migration-report.md" \
        "GET /otdsws/health -> HTTP 200"
    tcu migrate --dry-run --source "$S" --output "$E" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "the directory of copies is no output (dry run)" rc_is 1
    tcu migrate --source "$S" --output "$E" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "the directory of copies is no output" rc_is 1
    check "the directory of copies is untouched" test "$(tree_sum "$E/$CURRENT-otdsws")" = "$FIRST"
    tcu analyze --source "$S" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --external-apps-dir "$OUT/$CURRENT-blocked"
    check "a file as --external-apps-dir fails a dry run without --output" rc_is 1
    tcu migrate --dry-run --source "$S" --output "$OUT/$CURRENT-blocked" --target-home "$TC11_HOME" \
        --java-home "$TARGET_JAVA"
    check "a dry run into a file fails like the migration" rc_is 1
    mkdir -p "$OUT/$CURRENT-unowned"
    printf 'mine' > "$OUT/$CURRENT-unowned/notes.txt"
    tcu migrate --dry-run --source "$S" --output "$OUT/$CURRENT-unowned" --target-home "$TC11_HOME" \
        --java-home "$TARGET_JAVA" --force
    check "dry run refuses an output that migrate did not create" rc_is 1
    tcu migrate --source "$S" --output "$OUT/$CURRENT-unowned" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --force
    check "migration refuses it too" rc_is 1
    check "the output that migrate did not create is untouched" test "$(ls -A "$OUT/$CURRENT-unowned")" = notes.txt
    # an xmlBase outside CATALINA_BASE: the descriptors are copied before they change, the old ones stay as they are
    X="$OUT/$CURRENT-xmlbase-src"
    D="$OUT/$CURRENT-descriptors"
    cp -a "$S" "$X"
    mkdir -p "$D"
    mv "$X/conf/Catalina/localhost/otdsws.xml" "$D/"
    chmod a-w "$D/otdsws.xml"
    sed -i "s|<Host name=\"localhost\" |<Host name=\"localhost\" xmlBase=\"$D\" |" "$X/conf/server.xml"
    DESCRIPTORS=$(tree_sum "$D")
    plan "$O-xmlbase" --source "$X" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA"
    tcu migrate --source "$X" --output "$O-xmlbase" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --verify \
        --probe /otdsws/health
    R="$O-xmlbase/upgrade-report/migration-report.md"
    check "xmlBase: dry run planned exactly what the migration did" same_plan "$O-xmlbase"
    check "xmlBase: the old descriptors are unchanged" test "$(tree_sum "$D")" = "$DESCRIPTORS"
    check "xmlBase: descriptors copied into the new conf/" exists "$O-xmlbase/conf/xmlbase-Catalina-localhost/otdsws.xml"
    check "xmlBase: the Host points there" has "$O-xmlbase/conf/server.xml" 'xmlBase="conf/xmlbase-Catalina-localhost"'
    check "xmlBase: the copy points to the converted OTDS" has \
        "$O-xmlbase/conf/xmlbase-Catalina-localhost/otdsws.xml" "$O-xmlbase/external-apps/otdsws"
    check "xmlBase: OTDS deployed through the copied descriptor" has "$R" "GET /otdsws/health -> HTTP 200"
    tcu migrate --source "$X" --output "$O-xmlbase-skip" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --vendor-apps skip
    check "xmlBase, --vendor-apps skip: exit code 0" rc_is 0
    check "xmlBase, --vendor-apps skip: the old descriptors are unchanged" test "$(tree_sum "$D")" = "$DESCRIPTORS"
    check "xmlBase, --vendor-apps skip: copied descriptor disabled" \
        exists "$O-xmlbase-skip/conf/xmlbase-Catalina-localhost/otdsws.xml.disabled"
    check "xmlBase, --vendor-apps skip: no active descriptor" \
        absent "$O-xmlbase-skip/conf/xmlbase-Catalina-localhost/otdsws.xml"
    # OpenText applications staged in webapps-javaee of a Tomcat 10.1, converted ahead of time on the way to 11
    plan "$OUT/$CURRENT-101" --source "$S" --target-home "$TC101_HOME" --java-home "$TARGET_JAVA" \
        --vendor-apps legacy
    tcu migrate --source "$S" --output "$OUT/$CURRENT-101" --target-home "$TC101_HOME" --java-home "$TARGET_JAVA" \
        --vendor-apps legacy
    check "--vendor-apps legacy: CWS staged in webapps-javaee" exists "$OUT/$CURRENT-101/webapps-javaee/cws"
    O="$OUT/$CURRENT-101-11"
    plan "$O" --source "$OUT/$CURRENT-101" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --vendor-apps convert
    tcu migrate --source "$OUT/$CURRENT-101" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --vendor-apps convert --verify --probe /cws/ping
    R="$O/upgrade-report/migration-report.md"
    check "--vendor-apps convert: dry run planned exactly what the migration did" same_plan "$O"
    check "--vendor-apps convert: staged CWS converted ahead of time" exists "$O/webapps/cws"
    check "--vendor-apps convert: nothing left for conversion at deployment" absent "$O/webapps-javaee/cws"
    check "--vendor-apps convert: no javax classes in CWS" sh -c "! grep -rlq 'javax/servlet' '$O/webapps/cws'"
    check "--vendor-apps convert: marked as test only" has "$R" "use the result for tests only"
    check "--vendor-apps convert: converted CWS answers" has "$R" "GET /cws/ping -> HTTP 200"
    if [ -n "${TC9_NEW_HOME:-}" ]; then
        O="$OUT/$CURRENT-patch"
        plan "$O" --source "$S" --target-home "$TC9_NEW_HOME" --java-home "$TARGET_JAVA"
        tcu migrate --source "$S" --output "$O" --target-home "$TC9_NEW_HOME" --java-home "$TARGET_JAVA" --verify \
            --probe /cws/ping --probe /otdsws/health --probe /archive/status
        R="$O/upgrade-report/migration-report.md"
        check "patch upgrade: dry run planned exactly what the migration did" same_plan "$O"
        check "patch upgrade: exit code 0" rc_is 0
        check "patch upgrade: OpenText applications kept" exists "$O/webapps/cws"
        check "patch upgrade: OTDS descriptor still active" exists "$O/conf/Catalina/localhost/otdsws.xml"
        check "patch upgrade: GET /otdsws/health -> 200" has "$R" "GET /otdsws/health -> HTTP 200"
        check "patch upgrade: GET /archive/status -> 200" has "$R" "GET /archive/status -> HTTP 200"
    fi
fi

if want shared; then
    CURRENT=shared
    echo "== $CURRENT: outputs and directories of copies that migrations share"
    # an external javax application, a JSP and a static page
    APPS="$OUT/$CURRENT-apps"
    for a in invoice inventory; do
        mkdir -p "$APPS/$a/WEB-INF"
        printf '%s ok' "$a" > "$APPS/$a/index.html"
        printf '<%% javax.servlet.http.HttpServletRequest r = request; %%>%s jsp' "$a" > "$APPS/$a/index.jsp"
        printf '<web-app xmlns="http://xmlns.jcp.org/xml/ns/javaee" version="4.0"/>' > "$APPS/$a/WEB-INF/web.xml"
    done
    source9() { # dir [application]: a Tomcat 9 whose descriptor deploys the external application
        rm -rf "$1"
        cp -a "$TC9_HOME" "$1"
        rm -rf "$1/webapps/docs" "$1/webapps/examples"
        mkdir -p "$1/conf/Catalina/localhost"
        if [ -n "${2:-}" ]; then
            printf '<Context docBase="%s"/>' "$2" > "$1/conf/Catalina/localhost/$(basename "$2").xml"
        fi
    }
    served_by() { # base path: the migrated Tomcat in base answers path with 200
        local r="$OUT/$CURRENT-verify"
        rm -rf "$r"
        $TCU verify --home "$1" --java-home "$TARGET_JAVA" --probe "$2" --report-dir "$r" > "$OUT/$CURRENT-verify.log" 2>&1
        grep -q -- "GET $2 -> HTTP 200" "$r/migration-report.md"
    }
    real() { (cd "$1" && pwd -P); }
    jar_of() { # commit: the jar that build committed, for upgrades from it
        local j="$WORK/tcu-$1.jar"
        [ -s "$j" ] || git -C "$ROOT" show "$1:dist/tomcat-upgrader.jar" > "$j" 2>/dev/null || rm -f "$j"
        [ -s "$j" ] && echo "$j"
    }

    # two installations deploy one converted copy: it stays until neither does
    A="$OUT/$CURRENT-a9"
    B="$OUT/$CURRENT-b9"
    X="$OUT/$CURRENT-copies"
    OA="$OUT/$CURRENT-a11"
    OB="$OUT/$CURRENT-b11"
    source9 "$A" "$APPS/invoice"
    tcu migrate --source "$A" --output "$OA" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --external-apps-dir "$X"
    check "A: converted into the directory of copies" exists "$X/invoice/index.html"
    source9 "$B" "$X/invoice"
    plan "$OB" --source "$B" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA"
    tcu migrate --source "$B" --output "$OB" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --verify \
        --probe /invoice/index.html
    check "B: dry run planned exactly what the migration did" same_plan "$OB"
    check "B: deploys A's copy where it is" has "$OB/upgrade-report/migration-report.md" \
        "GET /invoice/index.html -> HTTP 200"
    check "B: recorded as one that uses the copy" has "$X/.tomcat-upgrader-copies" "copy: invoice  for: $(real "$OB")"
    # A third installation declares the same deployment directly under Host in server.xml.
    INLINE="$OUT/$CURRENT-inline9"
    OI="$OUT/inline-target/$CURRENT-inline11"
    source9 "$INLINE"
    sed -i "s|</Host>|<Context path=\"/billing\" docBase=\"../../$CURRENT-copies/invoice\"/></Host>|" "$INLINE/conf/server.xml"
    tcu migrate --source "$INLINE" --output "$OI" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA"
    check "inline Context: relocated Host still points to the shared copy" has "$OI/conf/server.xml" "$X/invoice"
    check "inline Context: installation recorded in the store" has "$X/.tomcat-upgrader-copies" \
        "copy: invoice  for: $(real "$OI")"
    rm "$A/conf/Catalina/localhost/invoice.xml"
    COPY=$(tree_sum "$X/invoice")
    tcu migrate --source "$A" --output "$OA" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
        --external-apps-dir "$X" --force
    check "A without the application: rerun succeeded" rc_is 0
    check "A without the application: the copy B deploys stays as it was" test "$(tree_sum "$X/invoice")" = "$COPY"
    check "A without the application: B still answers" served_by "$OB" /invoice/index.html
    rm "$B/conf/Catalina/localhost/invoice.xml"
    tcu migrate --source "$B" --output "$OB" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "B without the application: rerun succeeded" rc_is 0
    check "inline Context: still serves the application after both descriptor users leave" served_by "$OI" /billing/index.html
    cp "$TC9_HOME/conf/server.xml" "$INLINE/conf/server.xml"
    tcu migrate --source "$INLINE" --output "$OI" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "last inline Context removed: rerun succeeded" rc_is 0
    check "last inline Context removed: unused copy retired" absent "$X/invoice"

    # two migrations of one output: the second stops while the first holds it, the first then fails alone
    O="$OUT/$CURRENT-c11"
    R="$OUT/$CURRENT-c-report"
    hold() { # options...: a migration in the background that holds the output until its report is read, then fails
        rm -rf "$R"
        mkdir -p "$R/migration-report.json"
        mkfifo "$R/migration-report.md"
        $TCU migrate "$@" --report-dir "$R" > "$OUT/$CURRENT-first.log" 2>&1 &
        FIRST=$!
        for _ in $(seq 240); do
            [ -e "$O/.tomcat-upgrader.lock" ] && break
            sleep 0.25
        done
        sleep 3
    }
    release() { cat "$R/migration-report.md" > /dev/null; wait "$FIRST"; FIRST_RC=$?; }
    source9 "$OUT/$CURRENT-c9" "$APPS/inventory"
    hold --source "$OUT/$CURRENT-c9" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA"
    tcu migrate --source "$OUT/$CURRENT-c9" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "a second migration of an output in use stops" rc_is 1
    check "it names the migration in progress" has "$OUT/$CURRENT.log" "Another migration is using $O"
    tcu analyze --source "$OUT/$CURRENT-c9" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "so does its dry run" rc_is 1
    release
    check "the first one fails writing its report" test "$FIRST_RC" = 1
    check "and removes the new output it created" absent "$O"
    tcu migrate --source "$OUT/$CURRENT-c9" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA"
    check "a migration afterwards succeeds" rc_is 0
    BEFORE=$(tree_sum "$O")
    hold --source "$OUT/$CURRENT-c9" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    tcu migrate --source "$OUT/$CURRENT-c9" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "--force: a second replacement of an output in use stops" rc_is 1
    release
    check "--force: the first one fails writing its report" test "$FIRST_RC" = 1
    check "--force: the previous result is back as it was" test "$(tree_sum "$O")" = "$BEFORE"
    check "--force: and still answers" served_by "$O" /inventory/index.html

    # A writer must also yield when an existing output is the input of an unfinished migration.
    MANAGED="$O"
    O="$OUT/$CURRENT-reader11"
    hold --source "$MANAGED/conf" --output "$O" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    tcu migrate --source "$OUT/$CURRENT-c9" --output "$MANAGED" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "writer stops while another process reads the managed source" rc_is 1
    check "writer identifies the busy input" has "$OUT/$CURRENT.log" "Another migration is reading $MANAGED"
    release
    check "failed reader rolled back its own output" absent "$O"
    check "input stayed unchanged throughout" test "$(tree_sum "$MANAGED")" = "$BEFORE"

    # a Host whose appBase is in the previous output, which --force would replace: refused before anything moves
    D="$OUT/$CURRENT-d9"
    OD="$OUT/$CURRENT-d11"
    source9 "$D"
    cp -a "$APPS/inventory" "$D/webapps/shop"
    tcu migrate --source "$D" --output "$OD" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA"
    sed -i "s|appBase=\"webapps\"|appBase=\"$OD/webapps\"|" "$D/conf/server.xml"
    BEFORE=$(tree_sum "$OD")
    tcu analyze --source "$D" --output "$OD" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "appBase in the output: dry run refused" rc_is 64
    tcu migrate --source "$D" --output "$OD" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" --force
    check "appBase in the output: migration refused" rc_is 64
    check "appBase in the output: the output is as it was" test "$(tree_sum "$OD")" = "$BEFORE"
    check "appBase in the output: and still serves shop" served_by "$OD" /shop/index.html

    # a directory of copies inside an application: refused at once
    source9 "$OUT/$CURRENT-e9" "$APPS/invoice"
    timeout 120 $TCU migrate --source "$OUT/$CURRENT-e9" --output "$OUT/$CURRENT-e11" --target-home "$TC11_HOME" \
        --java-home "$TARGET_JAVA" --external-apps-dir "$APPS/invoice/copies" > "$OUT/$CURRENT.log" 2>&1
    RC=$?
    check "copies inside the application: refused" rc_is 64
    check "copies inside the application: nothing created" absent "$APPS/invoice/copies"

    # with an earlier build, two installations kept their copies in A's output: --force no longer replaces it
    OLD=$(jar_of 3a0d2d2)
    if [ -n "$OLD" ]; then
        source9 "$OUT/$CURRENT-f9" "$APPS/invoice"
        source9 "$OUT/$CURRENT-g9" "$APPS/inventory"
        OF="$OUT/$CURRENT-f11"
        OG="$OUT/$CURRENT-g11"
        java -jar "$OLD" migrate --source "$OUT/$CURRENT-f9" --output "$OF" --target-home "$TC11_HOME" \
            --java-home "$TARGET_JAVA" --external-apps-dir "$OF/external-apps" > "$OUT/$CURRENT-old.log" 2>&1
        java -jar "$OLD" migrate --source "$OUT/$CURRENT-g9" --output "$OG" --target-home "$TC11_HOME" \
            --java-home "$TARGET_JAVA" --external-apps-dir "$OF/external-apps" >> "$OUT/$CURRENT-old.log" 2>&1
        check "3a0d2d2: B's copy in A's output" exists "$OF/external-apps/inventory/index.html"
        BEFORE=$(tree_sum "$OF")
        tcu migrate --source "$OUT/$CURRENT-f9" --output "$OF" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
            --external-apps-dir "$OF/external-apps" --force
        check "copies inside the output: refused" rc_is 64
        tcu migrate --source "$OUT/$CURRENT-f9" --output "$OF" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
            --force
        check "an output that holds copies others use: not replaced" rc_is 1
        tcu migrate --source "$OUT/$CURRENT-g9" --output "$OG" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
            --external-apps-dir "$OF/external-apps" --force
        check "copies inside another migration's output: refused" rc_is 1
        check "A's output is as it was" test "$(tree_sum "$OF")" = "$BEFORE"
        check "B still answers" served_by "$OG" /inventory/index.html
    else
        echo "  skip  the earlier builds are not in this checkout"
    fi

    # outputs and copies of earlier builds are replaced in place
    OLD=$(jar_of 242b1fe)
    if [ -n "$OLD" ]; then
        H="$OUT/$CURRENT-h9"
        OH="$OUT/$CURRENT-h11"
        XH="$OUT/$CURRENT-h-copies"
        cp -a "$APPS/invoice" "$OUT/$CURRENT-h-invoice"
        source9 "$H" "$OUT/$CURRENT-h-invoice"
        java -jar "$OLD" migrate --source "$H" --output "$OH" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
            --external-apps-dir "$XH" > "$OUT/$CURRENT-old.log" 2>&1
        check "242b1fe: its manifest under the name of the output marker" has "$XH/.tomcat-upgrader" "copy: $CURRENT-h-invoice"
        printf 'release 2' > "$OUT/$CURRENT-h-invoice/release.txt"
        tcu migrate --source "$H" --output "$OH" --target-home "$TC11_HOME" --java-home "$TARGET_JAVA" \
            --external-apps-dir "$XH" --force --verify --probe "/$CURRENT-h-invoice/index.html"
        check "242b1fe: rerun succeeded" rc_is 0
        check "242b1fe: the copy is replaced in place" exists "$XH/$CURRENT-h-invoice/release.txt"
        check "242b1fe: no second copy" absent "$XH/Catalina-localhost"
        check "242b1fe: the manifest has its own name now" absent "$XH/.tomcat-upgrader"
        check "242b1fe: and records the copy" has "$XH/.tomcat-upgrader-copies" "copy: $CURRENT-h-invoice  for: $(real "$OH")"
        check "242b1fe: the application answers" has "$OH/upgrade-report/migration-report.md" \
            "GET /$CURRENT-h-invoice/index.html -> HTTP 200"
    fi
    OLD=$(jar_of dffd456)
    if [ -n "$OLD" ]; then
        source9 "$OUT/$CURRENT-i9"
        java -jar "$OLD" migrate --source "$OUT/$CURRENT-i9" --output "$OUT/$CURRENT-i11" --target-home "$TC11_HOME" \
            --java-home "$TARGET_JAVA" > "$OUT/$CURRENT-old.log" 2>&1
        tcu migrate --source "$OUT/$CURRENT-i9" --output "$OUT/$CURRENT-i11" --target-home "$TC11_HOME" \
            --java-home "$TARGET_JAVA" --force
        check "dffd456: its output is replaced with --force" rc_is 0
    fi
fi

if want download; then
    CURRENT=download
    echo "== $CURRENT: target distributions from the Apache mirrors"
    O="$OUT/$CURRENT"
    C="$WORK/download-cache"
    rm -rf "$C"
    mkdir -p "$C"
    plan "$O" --source "$FX/tc9-tarball" --target 11.0 --cache-dir "$C" --java-home "$TARGET_JAVA"
    check "dry run downloaded nothing" sh -c "[ -z \"\$(ls -A '$C')\" ]"
    tcu migrate --source "$FX/tc9-tarball" --output "$O" --target 11.0 --cache-dir "$C" --java-home "$TARGET_JAVA" \
        --verify --probe /legacy-shop/hello
    cp "$OUT/$CURRENT.log" "$OUT/$CURRENT-latest.log"
    R="$O/upgrade-report/migration-report.md"
    check "exit code 2 (as tarball11)" rc_is 2
    check "dry run planned exactly what the migration did" same_plan "$O"
    check "newest 11.0 downloaded from dlcdn.apache.org" has "$OUT/$CURRENT-latest.log" \
        "Downloading https://dlcdn.apache.org/tomcat/tomcat-11/"
    check "archive and its checksum cached" glob_exists "$C/apache-tomcat-11.0.*.tar.gz.sha512"
    check "migrated instance started" has "$R" "Migrated instance started"
    check "GET /legacy-shop/hello -> 200" has "$R" "GET /legacy-shop/hello -> HTTP 200"
    V=$(report_value "$R" "Target version")
    tcu migrate --source "$FX/tc9-tarball" --output "$O-offline" --target "$V" --cache-dir "$C" --offline
    check "--offline uses the cached archive" has "$OUT/$CURRENT.log" "Using cached"
    tcu migrate --source "$FX/tc9-tarball" --output "$O-archive" --target 10.1.49 --cache-dir "$C"
    check "older release downloaded from archive.apache.org" has "$OUT/$CURRENT.log" \
        "Downloading https://archive.apache.org/dist/tomcat/tomcat-10/v10.1.49/"
    check "no dlcdn attempt for an archived release" lacks "$OUT/$CURRENT.log" "Downloading https://dlcdn"
    echo "corrupted" >> "$C/apache-tomcat-10.1.49.tar.gz"
    tcu migrate --source "$FX/tc9-tarball" --output "$O-archive2" --target 10.1.49 --cache-dir "$C"
    check "corrupted cache entry detected and downloaded again" has "$OUT/$CURRENT.log" "does not match its checksum"
fi

if want springboot-real; then
    CURRENT=springboot-real
    echo "== $CURRENT: embedded Tomcat of real Spring Boot applications, jars from Maven Central"
    A="$WORK/boot-apps"
    rm -rf "$A"
    "$HERE/make-boot-apps.sh" "$A"
    port=18480
    for n in sb2 sb3 sb4; do
        (cd "$A/$n" && $MVN -B -q -ntp package -DskipTests) > "$OUT/$CURRENT-$n-build.log" 2>&1
        check "$n: application built with Maven" exists "$A/$n/target/hello-$n-1.0.jar"
        tcu springboot --jar "$A/$n/target/hello-$n-1.0.jar" --output "$A/$n/patched.jar" --report-dir "$A/$n/report"
        cp "$OUT/$CURRENT.log" "$OUT/$CURRENT-$n-patch.log"
        R="$A/$n/report/migration-report.md"
        V=$(report_value "$R" "Target version")
        check "$n: embedded Tomcat replaced (newest of its line by default)" has "$OUT/$CURRENT.log" \
            "repo.maven.apache.org/maven2/org/apache/tomcat/embed/tomcat-embed-core/$V/"
        port=$((port + 1))
        "$TARGET_JAVA/bin/java" -jar "$A/$n/patched.jar" --server.port=$port > "$OUT/$CURRENT-$n-run.log" 2>&1 &
        pid=$!
        for _ in $(seq 1 60); do served "http://127.0.0.1:$port/hello" "Hello" && break; sleep 1; done
        check "$n: patched application serves requests on Tomcat $V" served "http://127.0.0.1:$port/hello" \
            "Apache Tomcat/$V"
        kill $pid 2>/dev/null
        wait $pid 2>/dev/null
    done
fi

if want source-build; then
    CURRENT=source-build
    echo "== $CURRENT: migrated projects built with Maven and Gradle, both engines"
    for engine in builtin openrewrite; do
        for p in maven-war gradle-war; do
            O="$OUT/$CURRENT-$engine-$p"
            tcu_net source --project "$FX/projects/$p" --output "$O" --target 11.0 --engine $engine --run-build
            R="$O-upgrade-report/migration-report.md"
            check "$engine/$p: build fails only where the report asks for work (SingleThreadModel)" \
                build_errors_only "$R" CounterServlet.java
            check "$engine/$p: SingleThreadModel reported" has "$R" "SingleThreadModel was removed"
            check "$engine/$p: WebSocket client API added" grep -rq "jakarta.websocket-client-api" \
                "$O/pom.xml" "$O/build.gradle"
        done
        O="$OUT/$CURRENT-$engine-boot2"
        if [ $engine = builtin ]; then
            tcu_net source --project "$FX/projects/boot2" --output "$O" --target 11.0 --spring-boot-version 4.0.0 \
                --run-build
        else
            tcu_net source --project "$FX/projects/boot2" --output "$O" --target 11.0 --engine openrewrite --run-build
        fi
        R="$O-upgrade-report/migration-report.md"
        check "$engine/boot2: Spring Boot 4 project builds" has "$R" "Build succeeded"
        check "$engine/boot2: embedded Tomcat pinned to the target" has "$O/pom.xml" "<tomcat.version>11.0."
    done
    check "openrewrite: versions recorded in the report" has "$OUT/$CURRENT-openrewrite-boot2-upgrade-report/migration-report.md" \
        "| OpenRewrite | rewrite-maven-plugin"
fi

echo
echo "== $PASS passed, $FAIL failed"
for f in "${FAILED[@]:-}"; do
    [ -n "$f" ] && echo "   FAILED: $f"
done
[ "$FAIL" -eq 0 ]

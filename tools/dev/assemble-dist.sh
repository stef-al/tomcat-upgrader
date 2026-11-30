#!/bin/bash
# Dev-only: assembles an Apache-Tomcat-like CATALINA_HOME from Ubuntu-packaged jars plus files from the git tag,
# because the Apache download sites and Maven Central are not reachable from this workspace.
# Usage: assemble-dist.sh <tomcat-git-dir> <version> <ubuntu-prefix tomcat9|tomcat10> <out-dir>
set -euo pipefail
REPO=$1; VER=$2; PFX=$3; OUT=$4
rm -rf "$OUT"; mkdir -p "$OUT"
git -C "$REPO" archive --format=tar "$VER" bin conf webapps/ROOT webapps/manager webapps/host-manager RELEASE-NOTES LICENSE NOTICE RUNNING.txt 2>/dev/null | tar -x -C "$OUT"
cp "$OUT/RELEASE-NOTES" "$OUT/webapps/ROOT/RELEASE-NOTES.txt"
chmod +x "$OUT"/bin/*.sh
J=/usr/share/java
cp $J/$PFX-juli.jar "$OUT/bin/tomcat-juli.jar"
mkdir -p "$OUT/lib" /tmp/bootstrap-$$
for n in annotations-api catalina catalina-ant catalina-ha catalina-tribes el-api jasper jasper-el jaspic-api jsp-api servlet-api websocket-api; do
  src=$J/$PFX-$n.jar; [ -f $src ] && cp $src "$OUT/lib/$n.jar"
done
cp $J/$PFX-storeconfig.jar "$OUT/lib/catalina-storeconfig.jar"; cp $J/$PFX-tribes.jar "$OUT/lib/catalina-tribes.jar"
for n in api coyote dbcp jdbc jni util util-scan websocket i18n-de i18n-es i18n-fr i18n-ja i18n-ru; do
  src=$J/$PFX-$n.jar; [ -f $src ] && cp $src "$OUT/lib/tomcat-$n.jar"
done
[ -f $J/$PFX-websocket-client-api.jar ] && cp $J/$PFX-websocket-client-api.jar "$OUT/lib/websocket-client-api.jar"
cp $J/eclipse-jdt-core-3.32.0.jar "$OUT/lib/ecj-4.26.jar"
# bootstrap.jar per Tomcat's build.xml patternset
cd /tmp/bootstrap-$$
unzip -q -o $J/$PFX-catalina.jar 'org/apache/catalina/startup/Bootstrap*' 'org/apache/catalina/startup/catalina.properties' 'org/apache/catalina/startup/CatalinaProperties*' 'org/apache/catalina/startup/ClassLoaderFactory*' 'org/apache/catalina/startup/Constants*' 'org/apache/catalina/startup/SafeForkJoinWorkerThreadFactory*' 'org/apache/catalina/startup/Tool*' 'org/apache/catalina/security/SecurityClassLoad*' 'org/apache/catalina/webresources/war/*' 2>/dev/null || true
unzip -q -o $J/$PFX-util.jar 'org/apache/tomcat/util/buf/UriUtil*' 2>/dev/null || true
printf "Main-Class: org.apache.catalina.startup.Bootstrap\n" > /tmp/bootstrap-$$/manifest.txt
env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS jar cfm "$OUT/bin/bootstrap.jar" /tmp/bootstrap-$$/manifest.txt -C /tmp/bootstrap-$$ org
cd / && rm -rf /tmp/bootstrap-$$
mkdir -p "$OUT/logs" "$OUT/temp" "$OUT/work"
echo "assembled $OUT"

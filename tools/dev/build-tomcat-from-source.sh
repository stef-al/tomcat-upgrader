#!/bin/bash
# Dev-only: builds a CATALINA_HOME for Tomcat 9.0, 10.1 or 11.0 from a source checkout with plain javac (no Ant, no
# downloads). JDTCompiler is compiled from a copy whose newer JDT version constants are replaced by string literals so
# it builds against the JDT 3.32 shipped by Ubuntu.
# Usage: build-tomcat-from-source.sh <src-dir> <version> <out-dir>   (JDK 17+ javac on PATH or in JAVAC)
set -euo pipefail
SRC=$1; VER=$2; OUT=$3
STUBS=$(cd "$(dirname "$0")/../data/stubs" && pwd)
W=/tmp/tc-build-$VER; rm -rf $W "$OUT"; mkdir -p $W/src $W/classes "$OUT"
J=/usr/share/java
cp -r "$SRC/java/." $W/src/
cp -r "$SRC/modules/jdbc-pool/src/main/java/." $W/src/
rm -rf $W/src/org/apache/tomcat/buildutil $W/src/org/apache/tomcat/util/net/openssl/panama $W/src/org/apache/tomcat/util/openssl
# JAX-RPC service-ref support needs jaxrpc/wsdl4j jars, which the normal build downloads; not needed for tests
rm -rf $W/src/org/apache/naming/factory/webservices
sed -i -E 's/CompilerOptions\.VERSION_(2[0-9])/"\1"/g' $W/src/org/apache/jasper/compiler/JDTCompiler.java
case "$VER" in
    9.*) RELEASE=8; NS=javax ;;
    10.*) RELEASE=11; NS=jakarta ;;
    *) RELEASE=17; NS=jakarta ;;
esac
mkdir -p $W/src/aQute/bnd/annotation/spi
cp "$STUBS"/aQute/bnd/annotation/spi/*.java $W/src/aQute/bnd/annotation/spi/
cp "$STUBS"/aQute/bnd/annotation/*.java $W/src/aQute/bnd/annotation/
BUILT=$(date -u "+%b %d %Y %H:%M:%S UTC"); ISO=$(date -u +%F)
sed -i -e "s/@VERSION@/$VER/" -e "s/@VERSION_NUMBER@/$VER.0/" -e "s/@VERSION_BUILT@/$BUILT/" -e "s/@VERSION_BUILT_ISO@/$ISO/" $W/src/org/apache/catalina/util/ServerInfo.properties
find $W/src -name '*.java' > $W/files.txt
CP=$J/ant.jar:$J/eclipse-jdt-core-3.32.0.jar:/usr/share/tomcat-jakartaee-migration/lib/jakartaee-migration-shaded.jar
JAVAC=${JAVAC:-/usr/lib/jvm/java-17-openjdk-amd64/bin/javac}
env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS "$JAVAC" -nowarn -Xlint:-options -proc:none -encoding UTF-8 --release $RELEASE \
    -cp $CP -d $W/classes @$W/files.txt 2>&1 | grep -E "error" | head -20 || true
(cd $W/src && find . -type f ! -name '*.java' -exec cp --parents {} $W/classes/ \;)
rm -rf $W/classes/aQute
mkdir -p "$OUT/bin" "$OUT/lib"
mkjar() { # name, then path patterns relative to classes; adds res/META-INF/<jar>/ when present
  local name=$1; shift
  local base=$(basename "$name")
  rm -rf "$W/meta"; mkdir -p "$W/meta/META-INF"
  if [ -d "$SRC/res/META-INF/$base" ]; then cp -r "$SRC/res/META-INF/$base/." "$W/meta/META-INF/"; fi
  (cd $W/classes && env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS jar cf "$name" "$@" -C "$W/meta" META-INF)
}
cd $W/classes
mkjar "$OUT/bin/tomcat-juli.jar" org/apache/juli
mkjar "$OUT/lib/servlet-api.jar" $(ls -d $NS/servlet/* | grep -v $NS/servlet/jsp)
mkjar "$OUT/lib/jsp-api.jar" $NS/servlet/jsp
mkjar "$OUT/lib/el-api.jar" $NS/el
mkjar "$OUT/lib/websocket-api.jar" $NS/websocket
mkjar "$OUT/lib/jaspic-api.jar" $NS/security
mkjar "$OUT/lib/annotations-api.jar" $NS/annotation $(ls -d $NS/* | grep -vE "$NS/(servlet|el|websocket|security|annotation)$")
mkjar "$OUT/lib/jasper.jar" org/apache/jasper
mkjar "$OUT/lib/jasper-el.jar" org/apache/el
mkjar "$OUT/lib/catalina-ha.jar" org/apache/catalina/ha
mkjar "$OUT/lib/catalina-tribes.jar" org/apache/catalina/tribes
mkjar "$OUT/lib/catalina-storeconfig.jar" org/apache/catalina/storeconfig
mkjar "$OUT/lib/catalina-ant.jar" org/apache/catalina/ant
mkjar "$OUT/lib/catalina-ssi.jar" org/apache/catalina/ssi
mkjar "$OUT/lib/tomcat-dbcp.jar" org/apache/tomcat/dbcp
mkjar "$OUT/lib/tomcat-jdbc.jar" org/apache/tomcat/jdbc
mkjar "$OUT/lib/tomcat-websocket.jar" org/apache/tomcat/websocket
mkjar "$OUT/lib/tomcat-jni.jar" org/apache/tomcat/jni
mkjar "$OUT/lib/tomcat-util-scan.jar" org/apache/tomcat/util/scan org/apache/tomcat/util/descriptor org/apache/tomcat/util/digester
mkjar "$OUT/lib/tomcat-coyote.jar" org/apache/coyote org/apache/tomcat/util/net org/apache/tomcat/util/http org/apache/tomcat/util/modeler org/apache/tomcat/util/log org/apache/tomcat/util/threads
mkjar "$OUT/lib/tomcat-util.jar" $(ls -d org/apache/tomcat/util/* | grep -vE "util/(scan|descriptor|digester|net|http|modeler|log|threads)$")
mkjar "$OUT/lib/tomcat-api.jar" $(ls org/apache/tomcat/*.class org/apache/tomcat/*.properties 2>/dev/null)
mkjar "$OUT/lib/catalina.jar" $(ls -d org/apache/catalina/* | grep -vE "catalina/(ha|tribes|storeconfig|ant|ssi)$") org/apache/naming
cp $J/eclipse-jdt-core-3.32.0.jar "$OUT/lib/ecj-4.26.jar"
# bootstrap.jar
B=$W/boot; mkdir -p $B
(cd $W/classes && cp --parents org/apache/catalina/startup/Bootstrap*.class org/apache/catalina/startup/CatalinaProperties*.class org/apache/catalina/startup/ClassLoaderFactory*.class org/apache/catalina/startup/Constants*.class org/apache/catalina/startup/SafeForkJoinWorkerThreadFactory*.class org/apache/catalina/startup/Tool*.class org/apache/tomcat/util/buf/UriUtil*.class $(ls org/apache/catalina/security/SecurityClassLoad*.class 2>/dev/null) $B/ && cp -r --parents org/apache/catalina/webresources/war $B/)
printf "Main-Class: org.apache.catalina.startup.Bootstrap\n" > $W/manifest.txt
env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS jar cfm "$OUT/bin/bootstrap.jar" $W/manifest.txt -C $B org
cp -r "$SRC/bin/." "$OUT/bin/"; chmod +x "$OUT"/bin/*.sh
cp -r "$SRC/conf" "$OUT/conf"
mkdir -p "$OUT/webapps" "$OUT/logs" "$OUT/temp" "$OUT/work"
cp -r "$SRC/webapps/ROOT" "$SRC/webapps/manager" "$SRC/webapps/host-manager" "$OUT/webapps/"
cp "$SRC/RELEASE-NOTES" "$OUT/RELEASE-NOTES"; cp "$SRC/RELEASE-NOTES" "$OUT/webapps/ROOT/RELEASE-NOTES.txt"
cp "$SRC/LICENSE" "$SRC/NOTICE" "$OUT/"
echo "built $OUT"

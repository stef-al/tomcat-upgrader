#!/bin/sh
# Builds the single executable jar without Maven: needs only a JDK 11+ and the Apache Tomcat migration tool jar.
# The Maven build (mvn package) is the reference build; this script is for machines without Maven Central access.
#
#   ./build.sh            compile and package target/tomcat-upgrader-<version>-all.jar
#   ./build.sh test       also compile and run the unit tests (needs junit-platform-console-standalone)
#
# Environment:
#   MIGRATION_JAR  jakartaee-migration-<version>-shaded.jar (default: the version in pom.xml from the local
#                  Maven repository, then the Debian/Ubuntu package path, then target/lib/*.jar)
#   JUNIT_JAR      junit-platform-console-standalone-<version>.jar (default: Debian/Ubuntu package path)
#   JAVA_HOME      JDK to use (default: javac on the PATH)
set -eu
cd "$(dirname "$0")"

bin() {
    if [ -n "${JAVA_HOME:-}" ]; then echo "$JAVA_HOME/bin/$1"; else echo "$1"; fi
}
JAVAC=$(bin javac)
JAR=$(bin jar)
JAVA=$(bin java)

if [ -z "${MIGRATION_JAR:-}" ]; then
    MV=$(sed -n 's:.*<jakartaee-migration.version>\(.*\)</jakartaee-migration.version>.*:\1:p' pom.xml)
    M2="${HOME}/.m2/repository/org/apache/tomcat/jakartaee-migration/$MV/jakartaee-migration-$MV-shaded.jar"
    for c in "$M2" /usr/share/tomcat-jakartaee-migration/lib/jakartaee-migration-shaded.jar target/lib/jakartaee-migration-*-shaded.jar; do
        if [ -f "$c" ]; then MIGRATION_JAR=$c; break; fi
    done
fi
if [ -z "${MIGRATION_JAR:-}" ] || [ ! -f "$MIGRATION_JAR" ]; then
    echo "Set MIGRATION_JAR to jakartaee-migration-<version>-shaded.jar" >&2
    echo "(https://repo1.maven.org/maven2/org/apache/tomcat/jakartaee-migration/)" >&2
    exit 1
fi

VERSION=$(sed -n 's/.*String VERSION = "\(.*\)";.*/\1/p' src/main/java/io/github/tomcatupgrader/Version.java)
W=target/offline
rm -rf "$W"
mkdir -p "$W/classes" "$W/fat"

echo "Compiling tomcat-upgrader $VERSION (migration tool: $MIGRATION_JAR)"
find src/main/java -name '*.java' > "$W/sources.txt"
"$JAVAC" --release 11 -encoding UTF-8 -nowarn -Xlint:-options -cp "$MIGRATION_JAR" -d "$W/classes" @"$W/sources.txt"
cp -R src/main/resources/. "$W/classes/"

# Fat jar: the migration tool (already shaded) plus our classes.
MIGRATION_ABS="$(cd "$(dirname "$MIGRATION_JAR")" && pwd)/$(basename "$MIGRATION_JAR")"
(cd "$W/fat" && "$JAR" xf "$MIGRATION_ABS")
rm -f "$W/fat/META-INF/MANIFEST.MF" "$W/fat/META-INF/"*.SF "$W/fat/META-INF/"*.RSA "$W/fat/META-INF/"*.DSA
cp -R "$W/classes/." "$W/fat/"
printf 'Main-Class: io.github.tomcatupgrader.cli.Main\nImplementation-Title: tomcat-upgrader\nImplementation-Version: %s\n' \
    "$VERSION" > "$W/manifest.txt"
OUT="target/tomcat-upgrader-$VERSION-all.jar"
rm -f "$OUT"
"$JAR" cfm "$OUT" "$W/manifest.txt" -C "$W/fat" .
echo "Built $OUT"

if [ "${1:-}" = "test" ]; then
    JUNIT_JAR=${JUNIT_JAR:-/usr/share/java/junit-platform-console-standalone.jar}
    if [ ! -f "$JUNIT_JAR" ]; then
        echo "Set JUNIT_JAR to junit-platform-console-standalone-<version>.jar" >&2
        exit 1
    fi
    mkdir -p "$W/test-classes"
    find src/test/java -name '*.java' > "$W/test-sources.txt"
    "$JAVAC" --release 11 -encoding UTF-8 -nowarn -Xlint:-options -cp "$W/classes:$MIGRATION_JAR:$JUNIT_JAR" \
        -d "$W/test-classes" @"$W/test-sources.txt"
    if [ -d src/test/resources ]; then cp -R src/test/resources/. "$W/test-classes/"; fi
    "$JAVA" -jar "$JUNIT_JAR" --disable-banner --details=summary \
        -cp "$W/test-classes:$W/classes:$MIGRATION_JAR" --scan-classpath "$W/test-classes"
fi

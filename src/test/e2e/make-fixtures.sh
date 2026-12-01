#!/bin/bash
# Builds the synthetic, heavily customized Tomcat installations used by the end-to-end tests.
#
#   make-fixtures.sh OUT_DIR
#
# Environment:
#   TC9_HOME     stock Apache Tomcat 9.0.x distribution (required)
#   TC101_HOME   stock Apache Tomcat 10.1.x distribution (required)
#   TC9_JAVA_HOME  Java 8 JDK used by the Tomcat 9 patch-upgrade fixture (default: /usr/lib/jvm/java-8-openjdk-amd64)
#   JARS_DIR     directory with third-party jars (default /usr/share/java): taglibs-standard-impl*.jar,
#                taglibs-standard-spec*.jar, hsqldb*.jar, servlet-api-4.0.1.jar, commons-lang3*.jar
#   JAVA_HOME    JDK 11+ used to compile the fixtures (default: javac on the PATH)
#
# Creates in OUT_DIR:
#   tc9-tarball/          Tomcat 9 with CATALINA_HOME == CATALINA_BASE and every kind of customization
#   external-apps/        a WAR deployed from outside the installation
#   tc101-home/ tc101-base/   Tomcat 10.1 with a separate CATALINA_BASE, plus tc101.service (systemd unit)
#   debian-root/          a Debian/Ubuntu tomcat9 package layout below a fake root
#   tc9-windows/          Tomcat 9 installed as a Windows service, plus tomcat9-service.reg (procrun export)
#   docker/               Dockerfile and Kubernetes manifests based on the official tomcat:9 image
#   projects/             Maven, Gradle and Spring Boot 2 source projects
#   boot/                 a Spring Boot executable jar with an embedded Tomcat 10.1
set -euo pipefail

OUT=${1:?usage: make-fixtures.sh OUT_DIR}
HERE=$(cd "$(dirname "$0")" && pwd)
FIX=$(cd "$HERE/../fixtures" && pwd)
: "${TC9_HOME:?set TC9_HOME to a Tomcat 9.0 distribution}"
: "${TC101_HOME:?set TC101_HOME to a Tomcat 10.1 distribution}"
JARS_DIR=${JARS_DIR:-/usr/share/java}
if [ -n "${JAVA_HOME:-}" ]; then JBIN="$JAVA_HOME/bin/"; else JBIN=""; fi
JAVAC="${JBIN}javac"
JAR="${JBIN}jar"
KEYTOOL="${JBIN}keytool"

mkdir -p "$OUT"
OUT=$(cd "$OUT" && pwd)
W="$OUT/.work"
rm -rf "$W"
mkdir -p "$W"

log() { echo "[fixtures] $*"; }

find_jar() { # pattern
    local f
    f=$(ls "$JARS_DIR"/$1 2>/dev/null | grep -v -- '-sources' | head -1 || true)
    if [ -z "$f" ]; then echo "missing $1 in $JARS_DIR" >&2; exit 1; fi
    echo "$f"
}
JSTL_IMPL=$(find_jar 'taglibs-standard-impl-1*.jar')
JSTL_SPEC=$(find_jar 'taglibs-standard-spec-1*.jar')
HSQLDB=$(find_jar 'hsqldb-2*.jar')
SERVLET_API4=$(find_jar 'servlet-api-4.0*.jar')
LANG3=$(find_jar 'commons-lang3-3*.jar')

# compile_jar NAME SRC_DIR CLASSPATH RELEASE OUT_JAR [RES_DIR]
compile_jar() {
    local name=$1 src=$2 cp=$3 rel=$4 out=$5 res=${6:-}
    local cls="$W/classes-$name"
    rm -rf "$cls"
    mkdir -p "$cls"
    find "$src" -name '*.java' > "$W/$name.txt"
    "$JAVAC" -nowarn -Xlint:-options --release "$rel" -encoding UTF-8 -cp "$cp" -d "$cls" @"$W/$name.txt"
    if [ -n "$res" ]; then cp -R "$res/." "$cls/"; fi
    mkdir -p "$(dirname "$out")"
    rm -f "$out"
    "$JAR" cf "$out" -C "$cls" .
}

# compile_classes NAME SRC_DIR CLASSPATH RELEASE OUT_DIR
compile_classes() {
    local name=$1 src=$2 cp=$3 rel=$4 out=$5
    mkdir -p "$out"
    find "$src" -name '*.java' > "$W/$name.txt"
    "$JAVAC" -nowarn -Xlint:-options --release "$rel" -encoding UTF-8 -cp "$cp" -d "$out" @"$W/$name.txt"
}

make_tls() { # dir
    mkdir -p "$1"
    "$KEYTOOL" -genkeypair -alias tomcat -keyalg RSA -keysize 2048 -validity 3650 -dname CN=localhost \
        -storetype JKS -keystore "$1/localhost.jks" -storepass changeit -keypass changeit 2>/dev/null
    openssl req -x509 -newkey rsa:2048 -nodes -keyout "$1/localhost-key.pem" -out "$1/localhost-cert.pem" \
        -days 3650 -subj /CN=localhost 2>/dev/null
}

clean_dist() { # dir
    rm -rf "$1/webapps/docs" "$1/webapps/examples" "$1/logs" "$1/temp" "$1/work"
    mkdir -p "$1/logs" "$1/temp" "$1/work"
}

TC9_CP="$TC9_HOME/lib/servlet-api.jar:$TC9_HOME/lib/jsp-api.jar:$TC9_HOME/lib/websocket-api.jar"
TC9_CP="$TC9_CP:$TC9_HOME/lib/annotations-api.jar:$TC9_HOME/lib/catalina.jar:$TC9_HOME/lib/tomcat-util.jar"
TC9_CP="$TC9_CP:$TC9_HOME/lib/tomcat-coyote.jar:$TC9_HOME/lib/tomcat-api.jar"
TC101_CP="$TC101_HOME/lib/servlet-api.jar:$TC101_HOME/lib/catalina.jar:$TC101_HOME/lib/tomcat-util.jar"
TC101_CP="$TC101_CP:$TC101_HOME/lib/tomcat-coyote.jar:$TC101_HOME/lib/tomcat-api.jar"

# ---------------------------------------------------------------------------------------------------------------
# Shared libraries and applications (javax, compiled for Java 8 against Tomcat 9)
# ---------------------------------------------------------------------------------------------------------------
log "compiling javax libraries and applications"
LIBS9="$W/lib9"
compile_jar custom-valve "$FIX/libs/custom-valve/src" "$TC9_CP" 8 "$LIBS9/custom-valve.jar"
compile_jar legacy-codec "$FIX/libs/legacy-codec/src" "$TC9_CP" 8 "$LIBS9/legacy-codec.jar"
compile_jar javax-mail "$FIX/libs/javax-mail-stub/src" "" 8 "$LIBS9/mail-1.4.7.jar" "$FIX/libs/javax-mail-stub/res"
cp "$HSQLDB" "$LIBS9/hsqldb-2.6.0.jar"

# legacy-shop.war
SHOP="$W/legacy-shop"
mkdir -p "$SHOP/WEB-INF/classes" "$SHOP/WEB-INF/lib"
cp -R "$FIX/apps/legacy-shop/web/." "$SHOP/"
compile_classes legacy-shop "$FIX/apps/legacy-shop/src" "$TC9_CP:$LIBS9/legacy-codec.jar" 8 "$SHOP/WEB-INF/classes"
cp "$JSTL_IMPL" "$SHOP/WEB-INF/lib/taglibs-standard-impl-1.2.5.jar"
cp "$JSTL_SPEC" "$SHOP/WEB-INF/lib/taglibs-standard-spec-1.2.5.jar"
cp "$SERVLET_API4" "$SHOP/WEB-INF/lib/javax.servlet-api-4.0.1.jar"
SHOP_WAR="$W/legacy-shop.war"
(cd "$SHOP" && "$JAR" cf "$SHOP_WAR" .)

# reports (exploded)
REPORTS="$W/reports"
mkdir -p "$REPORTS/WEB-INF/classes"
cp -R "$FIX/apps/reports/web/." "$REPORTS/"
compile_classes reports "$FIX/apps/reports/src" "$TC9_CP" 8 "$REPORTS/WEB-INF/classes"

# external.war
EXT="$W/external"
mkdir -p "$EXT/WEB-INF/classes"
cp -R "$FIX/apps/external/web/." "$EXT/"
compile_classes external "$FIX/apps/external/src" "$TC9_CP" 8 "$EXT/WEB-INF/classes"
rm -rf "$OUT/external-apps"
mkdir -p "$OUT/external-apps"
(cd "$EXT" && "$JAR" cf "$OUT/external-apps/external.war" .)

# ---------------------------------------------------------------------------------------------------------------
# Fixture A: Tomcat 9, HOME == BASE, heavily customized
# ---------------------------------------------------------------------------------------------------------------
build_tc9_instance() { # dir
    local A=$1
    rm -rf "$A"
    cp -R "$TC9_HOME" "$A"
    clean_dist "$A"
    cp "$FIX/tc9/conf/server.xml" "$FIX/tc9/conf/context.xml" "$A/conf/"
    mkdir -p "$A/conf/Catalina/localhost"
    sed "s|@EXTERNAL_WAR@|$OUT/external-apps/external.war|" "$FIX/tc9/conf/Catalina/localhost/external.xml" \
        > "$A/conf/Catalina/localhost/external.xml"
    cp "$FIX/tc9/bin/setenv.sh" "$FIX/tc9/bin/setenv.bat" "$A/bin/"
    chmod +x "$A/bin/setenv.sh"
    make_tls "$A/conf/tls"

    python3 -I - "$A/conf" "${TC9_JAVA_HOME:-}" <<'PY'
import re, shlex, sys
from pathlib import Path
conf = sys.argv[1]
if sys.argv[2]:
    script = Path(conf).parent / "bin/setenv.sh"
    text = script.read_text(encoding="utf-8")
    text = re.sub(r"(?m)^JAVA_HOME=.*$", lambda _: "JAVA_HOME=" + shlex.quote(sys.argv[2]), text, count=1)
    script.write_text(text, encoding="utf-8")

def edit(name, fn):
    p = f"{conf}/{name}"
    with open(p, encoding="utf-8", newline="") as f:
        s = f.read()
    t = fn(s)
    if t == s:
        raise SystemExit(f"edit of {name} changed nothing")
    with open(p, "w", encoding="utf-8", newline="") as f:
        f.write(t)

def props(s):
    s = s.replace("tomcat.util.scan.StandardJarScanFilter.jarsToSkip=\\\n",
                  "tomcat.util.scan.StandardJarScanFilter.jarsToSkip=\\\nhsqldb-*.jar,\\\n", 1)
    s = re.sub(r"(?m)^shared\.loader=.*$",
               'shared.loader="${catalina.base}/shared/lib","${catalina.base}/shared/lib/*.jar"', s, count=1)
    return s + ("\n# Site settings\napp.env=prod\n"
                "org.apache.tomcat.util.buf.UDecoder.ALLOW_ENCODED_SLASH=true\n"
                "tomcat.util.buf.StringCache.byte.enabled=true\n")
edit("catalina.properties", props)

def logging(s):
    s = s.replace("1catalina.org.apache.juli.AsyncFileHandler.maxDays = 90",
                  "1catalina.org.apache.juli.AsyncFileHandler.maxDays = 30")
    return s + "\n# Application logging\ncom.example.level = FINE\n"
edit("logging.properties", logging)

def webxml(s):
    s = re.sub(r"(<param-name>listings</param-name>\s*<param-value>)false(</param-value>)", r"\1true\2", s, count=1)
    s = re.sub(r"(<param-name>xpoweredBy</param-name>\s*<param-value>false</param-value>\s*</init-param>)",
               r"""\1
        <init-param>
            <param-name>development</param-name>
            <param-value>false</param-value>
        </init-param>
        <init-param>
            <param-name>genStringAsCharArray</param-name>
            <param-value>true</param-value>
        </init-param>
        <init-param>
            <param-name>ieClassId</param-name>
            <param-value>clsid:8AD9C840-044E-11D1-B3E9-00805F499D93</param-value>
        </init-param>""", s, count=1)
    s = re.sub(r"<session-timeout>30</session-timeout>", "<session-timeout>60</session-timeout>", s, count=1)
    s = s.replace("    <welcome-file-list>", """    <mime-mapping>
        <extension>webmanifest</extension>
        <mime-type>application/manifest+json</mime-type>
    </mime-mapping>

    <welcome-file-list>""", 1)
    return s
edit("web.xml", webxml)

def users(s):
    return s.replace("</tomcat-users>", """  <role rolename="manager-gui"/>
  <user username="admin" password="admin-pw" roles="manager-gui"/>
</tomcat-users>""")
edit("tomcat-users.xml", users)
PY
    # manager reachable from the admin network (RemoteCIDRValve in current 9.0, RemoteAddrValve in older ones)
    python3 -I - "$A/webapps/manager/META-INF/context.xml" <<'PY'
import sys
p = sys.argv[1]
s = open(p, encoding="utf-8").read()
t = s.replace('allow="127.0.0.0/8,::1/128"', 'allow="127.0.0.0/8,::1/128,10.1.0.0/16"')
t = t.replace('allow="127\\.\\d+\\.\\d+\\.\\d+|::1|0:0:0:0:0:0:0:1"',
              'allow="127\\.\\d+\\.\\d+\\.\\d+|::1|0:0:0:0:0:0:0:1|10\\.1\\.\\d+\\.\\d+"')
if t == s:
    raise SystemExit("manager context.xml: no allow attribute found")
open(p, "w", encoding="utf-8").write(t)
PY

    cp "$LIBS9/custom-valve.jar" "$LIBS9/legacy-codec.jar" "$LIBS9/mail-1.4.7.jar" "$LIBS9/hsqldb-2.6.0.jar" "$A/lib/"
    mkdir -p "$A/shared/lib"
    cp "$LANG3" "$A/shared/lib/commons-lang3.jar"
    cp "$SHOP_WAR" "$A/webapps/legacy-shop.war"
    cp -R "$REPORTS" "$A/webapps/reports"
    cp -R "$FIX/apps/static-site" "$A/webapps/static-site"
}
log "fixture A: tc9-tarball"
build_tc9_instance "$OUT/tc9-tarball"

# ---------------------------------------------------------------------------------------------------------------
# Fixture B: Tomcat 10.1 with a separate CATALINA_BASE
# ---------------------------------------------------------------------------------------------------------------
log "fixture B: tc101-home + tc101-base"
H="$OUT/tc101-home"
B="$OUT/tc101-base"
rm -rf "$H" "$B"
cp -R "$TC101_HOME" "$H"
clean_dist "$H"
mkdir -p "$B/bin" "$B/lib" "$B/webapps" "$B/logs" "$B/temp" "$B/work"
cp -R "$TC101_HOME/conf" "$B/conf"
cp "$FIX/tc101/conf/server.xml" "$B/conf/server.xml"
cat "$FIX/tc101/conf/catalina.policy.append" >> "$B/conf/catalina.policy"
make_tls "$B/conf/tls"
cp "$FIX/tc101/bin/setenv.sh" "$B/bin/setenv.sh"
chmod +x "$B/bin/setenv.sh"
cp -R "$TC101_HOME/webapps/ROOT" "$B/webapps/ROOT"
# jakarta builds of the server libraries
mkdir -p "$W/valve-jakarta"
sed 's/javax\.servlet/jakarta.servlet/' "$FIX/libs/custom-valve/src/com/example/valves/HeaderValve.java" \
    > "$W/valve-jakarta/HeaderValve.java"
compile_jar custom-valve-jakarta "$W/valve-jakarta" "$TC101_CP" 11 "$B/lib/custom-valve.jar"
compile_jar legacy-codec-101 "$FIX/libs/legacy-codec/src" "$TC101_CP" 11 "$B/lib/legacy-codec.jar"
# modern-api (exploded, jakarta)
API="$B/webapps/modern-api"
mkdir -p "$API/WEB-INF/classes"
cp -R "$FIX/apps/modern-api/web/." "$API/"
compile_classes modern-api "$FIX/apps/modern-api/src" "$TC101_CP" 11 "$API/WEB-INF/classes"
cat > "$OUT/tc101.service" <<EOF
[Unit]
Description=Apache Tomcat 10.1 (api-node)
After=network.target

[Service]
Type=forking
User=tomcat
Environment=JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
Environment=CATALINA_HOME=$H
Environment=CATALINA_BASE=$B
Environment="CATALINA_OPTS=-Xms512M -Xmx1024M -XX:+UseParallelOldGC -XX:+UseBiasedLocking"
Environment=CATALINA_PID=$B/temp/tomcat.pid
ExecStart=$H/bin/startup.sh -security
ExecStop=$H/bin/shutdown.sh

[Install]
WantedBy=multi-user.target
EOF

# ---------------------------------------------------------------------------------------------------------------
# Fixture C: Debian/Ubuntu tomcat9 package layout below a fake root
# ---------------------------------------------------------------------------------------------------------------
log "fixture C: debian-root"
R="$OUT/debian-root"
rm -rf "$R"
mkdir -p "$R/usr/share/tomcat9" "$R/etc/tomcat9/policy.d" "$R/var/lib/tomcat9/webapps" "$R/var/lib/tomcat9/lib" \
    "$R/var/log/tomcat9" "$R/var/cache/tomcat9/Catalina" "$R/etc/default" "$R/lib/systemd/system" \
    "$R/etc/systemd/system/tomcat9.service.d" "$R/usr/libexec/tomcat9" "$R/usr/share/tomcat9-admin" \
    "$R/etc/tomcat9/Catalina/localhost"
cp -R "$TC9_HOME/bin" "$TC9_HOME/lib" "$R/usr/share/tomcat9/"
rm -f "$R/usr/share/tomcat9/bin/"*.bat
cp -R "$TC9_HOME/conf" "$R/usr/share/tomcat9/etc"
cp -R "$TC9_HOME/conf/." "$R/etc/tomcat9/"
# Debian deltas: no shutdown port, trimmed logging, policy fragments, admin webapps outside the base
sed -i 's/<Server port="8005" shutdown="SHUTDOWN">/<Server port="-1" shutdown="SHUTDOWN">/' "$R/etc/tomcat9/server.xml"
sed -i 's/port="8080" protocol="HTTP\/1.1"/port="8080" protocol="HTTP\/1.1"\n               URIEncoding="UTF-8"/' \
    "$R/etc/tomcat9/server.xml"
mv "$R/etc/tomcat9/catalina.policy" "$R/etc/tomcat9/policy.d/03catalina.policy"
rm -f "$R/usr/share/tomcat9/etc/catalina.policy"
mkdir -p "$R/usr/share/tomcat9/etc/policy.d"
cp "$R/etc/tomcat9/policy.d/03catalina.policy" "$R/usr/share/tomcat9/etc/policy.d/03catalina.policy"
printf '// local grants\n' > "$R/usr/share/tomcat9/etc/policy.d/50local.policy"
printf '// local grants\ngrant codeBase "file:/var/lib/tomcat9/webapps/legacy-shop/-" {\n    permission java.security.AllPermission;\n};\n' \
    > "$R/etc/tomcat9/policy.d/50local.policy"
cp -R "$TC9_HOME/webapps/manager" "$TC9_HOME/webapps/host-manager" "$R/usr/share/tomcat9-admin/"
cat > "$R/etc/tomcat9/Catalina/localhost/manager.xml" <<'EOF'
<Context path="/manager" docBase="/usr/share/tomcat9-admin/manager" antiResourceLocking="false" privileged="true" />
EOF
cp -R "$TC9_HOME/webapps/ROOT" "$R/var/lib/tomcat9/webapps/ROOT"
cp "$SHOP_WAR" "$R/var/lib/tomcat9/webapps/legacy-shop.war"
cp "$LIBS9/hsqldb-2.6.0.jar" "$LIBS9/legacy-codec.jar" "$LIBS9/mail-1.4.7.jar" "$R/var/lib/tomcat9/lib/"
cp "$FIX/tc9/conf/context.xml" "$R/etc/tomcat9/context.xml"
ln -s /etc/tomcat9 "$R/var/lib/tomcat9/conf"
ln -s ../../log/tomcat9 "$R/var/lib/tomcat9/logs"
ln -s ../../cache/tomcat9 "$R/var/lib/tomcat9/work"
cat > "$R/etc/default/tomcat9" <<'EOF'
# The home directory of the Java development kit (JDK). You need at least
# JDK version 8. If JAVA_HOME is not set, some common directories for
# OpenJDK and the Oracle JDK are tried.
JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64

# You may pass JVM startup parameters to Java here. If you run Tomcat with
# Java 8 instead of 9 or newer, add "-XX:+UseG1GC" to select a suitable GC.
# If unset, the default options will be: -Djava.awt.headless=true
JAVA_OPTS="-Djava.awt.headless=true -XX:+UseConcMarkSweepGC -Xmx1g -XX:MaxPermSize=256m"

# To enable remote debugging uncomment the following line.
# You will then be able to use a Java debugger on port 8000.
#JAVA_OPTS="${JAVA_OPTS} -agentlib:jdwp=transport=dt_socket,address=8000,server=y,suspend=n"

# Java compiler to use for translating JavaServer Pages (JSPs). You can use all
# compilers that are accepted by Ant's build.compiler property.
#JSP_COMPILER=javac

# Enable the Java security manager? (true/false, default: false)
#SECURITY_MANAGER=true
EOF
cat > "$R/lib/systemd/system/tomcat9.service" <<'EOF'
[Unit]
Description=Apache Tomcat 9 Web Application Server
Documentation=https://tomcat.apache.org/tomcat-9.0-doc/index.html
After=network.target
RequiresMountsFor=/var/log/tomcat9 /var/lib/tomcat9

[Service]
Environment="CATALINA_HOME=/usr/share/tomcat9"
Environment="CATALINA_BASE=/var/lib/tomcat9"
Environment="CATALINA_TMPDIR=/tmp"
Environment="JAVA_OPTS=-Djava.awt.headless=true"
ExecStartPre=/usr/libexec/tomcat9/tomcat-update-policy.sh
ExecStart=/bin/sh /usr/libexec/tomcat9/tomcat-start.sh
SuccessExitStatus=143
Restart=on-abort
User=tomcat
Group=tomcat
PrivateTmp=yes
AmbientCapabilities=CAP_NET_BIND_SERVICE
NoNewPrivileges=true
CacheDirectory=tomcat9
CacheDirectoryMode=750
ProtectSystem=strict
ReadWritePaths=/etc/tomcat9/Catalina/
ReadWritePaths=/var/lib/tomcat9/webapps/
ReadWritePaths=/var/log/tomcat9/

[Install]
WantedBy=multi-user.target
EOF
cat > "$R/etc/systemd/system/tomcat9.service.d/override.conf" <<'EOF'
[Service]
Environment="JAVA_OPTS=-Djava.awt.headless=true -Xmx1g -XX:+UseConcMarkSweepGC -XX:+PrintGCDateStamps"
ReadWritePaths=/srv/shop/uploads/
ReadWritePaths=/var/lib/tomcat9/shared/
EOF
printf '#!/bin/sh\n# vendor start script (stub)\nexec /usr/share/tomcat9/bin/catalina.sh run\n' > "$R/usr/libexec/tomcat9/tomcat-start.sh"

# ---------------------------------------------------------------------------------------------------------------
# Fixture D: Tomcat 9 as a Windows service (procrun)
# ---------------------------------------------------------------------------------------------------------------
log "fixture D: tc9-windows"
build_tc9_instance "$OUT/tc9-windows"
: > "$OUT/tc9-windows/bin/tomcat9.exe"
: > "$OUT/tc9-windows/bin/tomcat9w.exe"
python3 -I - "$OUT/tomcat9-service.reg" <<'PY'
import sys
def multi_sz(values):
    data = ("\0".join(values) + "\0\0").encode("utf-16-le")
    return "hex(7):" + ",".join(f"{b:02x}" for b in data)
opts = ["-Dcatalina.home=C:\\tomcat9", "-Dcatalina.base=C:\\tomcat9", "-Dignore.endorsed.dirs=C:\\tomcat9\\endorsed",
        "-Djava.io.tmpdir=C:\\tomcat9\\temp", "-Djava.util.logging.manager=org.apache.juli.ClassLoaderLogManager",
        "-Djava.util.logging.config.file=C:\\tomcat9\\conf\\logging.properties", "-XX:MaxPermSize=256m",
        "-XX:+UseConcMarkSweepGC", "-XX:+PrintGCDetails", "-Xloggc:C:\\tomcat9\\logs\\gc.log",
        "-Dorg.apache.catalina.connector.CoyoteAdapter.ALLOW_BACKSLASH=true"]
key = "HKEY_LOCAL_MACHINE\\SOFTWARE\\WOW6432Node\\Apache Software Foundation\\Procrun 2.0\\Tomcat9\\Parameters"
lines = ["Windows Registry Editor Version 5.00", "",
         f"[{key}\\Java]",
         '"Jvm"="C:\\\\Program Files\\\\Java\\\\jdk1.8.0_392\\\\jre\\\\bin\\\\server\\\\jvm.dll"',
         '"Classpath"="C:\\\\tomcat9\\\\bin\\\\bootstrap.jar;C:\\\\tomcat9\\\\bin\\\\tomcat-juli.jar"',
         '"Options"=' + multi_sz(opts),
         '"JvmMs"=dword:00000100', '"JvmMx"=dword:00000400', '"JvmSs"=dword:00000000', "",
         f"[{key}\\Start]", '"Class"="org.apache.catalina.startup.Bootstrap"', '"Mode"="jvm"', "",
         f"[{key}\\Log]", '"Path"="C:\\\\tomcat9\\\\logs"', '"Prefix"="commons-daemon"', ""]
with open(sys.argv[1], "w", encoding="utf-16") as f:
    f.write("\r\n".join(lines))
PY

# ---------------------------------------------------------------------------------------------------------------
# Fixture E: Docker image and Kubernetes manifests
# ---------------------------------------------------------------------------------------------------------------
log "fixture E: docker"
D="$OUT/docker"
rm -rf "$D"
mkdir -p "$D/conf" "$D/lib" "$D/target" "$D/k8s" "$D/chart/templates"
cp "$OUT/tc9-tarball/conf/server.xml" "$OUT/tc9-tarball/conf/context.xml" "$D/conf/"
cp "$OUT/tc9-tarball/conf/catalina.properties" "$D/conf/"
cp "$LIBS9/custom-valve.jar" "$D/lib/"
cp "$SHOP_WAR" "$D/target/shop.war"
cat > "$D/Dockerfile" <<'EOF'
FROM tomcat:9.0.85-jdk11-temurin-jammy

ENV CATALINA_OPTS="-Xmx512m -XX:+UseConcMarkSweepGC -XX:+PrintGCDetails"
ENV JAVA_OPTS="-Djava.security.egd=file:/dev/./urandom"

RUN rm -rf /usr/local/tomcat/webapps/* && mkdir -p /usr/local/tomcat/conf/tls
COPY conf/server.xml /usr/local/tomcat/conf/server.xml
COPY conf/context.xml conf/catalina.properties /usr/local/tomcat/conf/
COPY lib/custom-valve.jar /usr/local/tomcat/lib/
COPY target/shop.war /usr/local/tomcat/webapps/ROOT.war

EXPOSE 8080
CMD ["catalina.sh", "run"]
EOF
cat > "$D/k8s/deployment.yaml" <<'EOF'
apiVersion: apps/v1
kind: Deployment
metadata:
  name: shop
spec:
  replicas: 2
  selector:
    matchLabels:
      app: shop
  template:
    metadata:
      labels:
        app: shop
    spec:
      containers:
        - name: tomcat
          image: tomcat:9.0-jre8
          env:
            - name: CATALINA_OPTS
              value: "-Xmx768m -XX:MaxPermSize=256m -XX:+UseParNewGC"
            - name: JAVA_OPTS
              value: "-Dfile.encoding=UTF-8"
          ports:
            - containerPort: 8080
          volumeMounts:
            - name: conf
              mountPath: /usr/local/tomcat/conf/context.xml
              subPath: context.xml
      volumes:
        - name: conf
          configMap:
            name: shop-conf
---
apiVersion: v1
kind: ConfigMap
metadata:
  name: shop-conf
data:
  context.xml: |
    <?xml version="1.0" encoding="UTF-8"?>
    <Context>
        <WatchedResource>WEB-INF/web.xml</WatchedResource>
        <CookieProcessor className="org.apache.tomcat.util.http.LegacyCookieProcessor" />
        <Manager pathname="" />
    </Context>
EOF
printf 'image:\n  repository: tomcat\n  tag: "9.0-jdk17"\nreplicaCount: 2\n' > "$D/chart/values.yaml"
cat > "$D/chart/templates/deployment.yaml" <<'EOF'
apiVersion: apps/v1
kind: Deployment
metadata:
  name: {{ .Release.Name }}
spec:
  template:
    spec:
      containers:
        - name: tomcat
          image: "{{ .Values.image.repository }}:{{ .Values.image.tag | default "9.0-jdk17" }}"
EOF

# ---------------------------------------------------------------------------------------------------------------
# Fixture F: source projects
# ---------------------------------------------------------------------------------------------------------------
log "fixture F: projects"
P="$OUT/projects"
rm -rf "$P"
mkdir -p "$P"
cp -R "$FIX/projects/." "$P/"
for p in maven-war gradle-war; do
    mkdir -p "$P/$p/src/main/java/com/example/shop" "$P/$p/src/main/webapp"
    cp "$FIX/apps/legacy-shop/src/com/example/shop/"*.java "$P/$p/src/main/java/com/example/shop/"
    rm -f "$P/$p/src/main/java/com/example/shop/CodecServlet.java"
    cp -R "$FIX/apps/legacy-shop/web/." "$P/$p/src/main/webapp/"
done

# ---------------------------------------------------------------------------------------------------------------
# Fixture G: Spring Boot executable jar with an embedded Tomcat 10.1
# ---------------------------------------------------------------------------------------------------------------
log "fixture G: boot"
G="$OUT/boot"
rm -rf "$G"
mkdir -p "$G"
compile_classes boot-app "$FIX/boot" "" 17 "$W/boot-classes"
python3 -I "$HERE/make_boot_jar.py" "$TC101_HOME" "$W/boot-classes" "$G"

rm -rf "$W"
log "done: $OUT"

#!/bin/bash
# Builds a Tomcat 9 installation that hosts stand-ins for OpenText applications, laid out the way OpenText installs
# them, for the "opentext" end-to-end scenario:
#
#   OTDS                 conf/Catalina/localhost/otdsws.xml with docBase in an OTDS installation directory
#   Content Web Services webapps/cws with the Content Server address (LivelinkServer) in WEB-INF/web.xml
#   Archive Center       webapps/archive, native libraries on LD_LIBRARY_PATH (bin/setenv.sh)
#   Brava!               webapps/BravaServer, license library on -Djava.library.path
#   Imaging Web Viewer   webapps/WebViewer and an HTTP/2 connector
#   portal               an application of your own that bundles OTDS client classes
#
# The stand-ins are small javax servlets in the products' package names; they contain no OpenText code. With a
# third argument, the real AppWorks Gateway Tomcat listener jar (com.opentext.otag.tomcat:otag-tomcat-listener, from
# Maven Central) is installed in lib/ and registered in server.xml.
#
#   make-opentext-fixtures.sh OUT_DIR TC9_HOME [OTAG_LISTENER_JAR]
set -euo pipefail
OUT=${1:?usage: make-opentext-fixtures.sh OUT_DIR TC9_HOME [OTAG_LISTENER_JAR]}
TC9=${2:?TC9_HOME}
OTAG=${3:-}
JBIN=${JAVA_HOME:+$JAVA_HOME/bin/}
rm -rf "$OUT"
mkdir -p "$OUT"
OUT=$(cd "$OUT" && pwd)
T="$OUT/ot-tc9"
OTDS_DIR="$OUT/opentext/otds"
SRC="$OUT/src"
cp -r "$TC9" "$T"
rm -rf "$T"/webapps/{docs,examples,host-manager,manager} "$T"/logs/* "$T"/work/*

# servlet stand-ins: one per application, answering "ok <name>"
servlet() { # dir package class path
    local dir=$1 pkg=$2 cls=$3 path=$4
    mkdir -p "$SRC/$dir/${pkg//.//}"
    cat > "$SRC/$dir/${pkg//.//}/$cls.java" <<EOF
package $pkg;

import java.io.IOException;

import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

@WebServlet("$path")
public class $cls extends HttpServlet {
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setContentType("text/plain");
        resp.getWriter().println("ok $dir");
    }
}
EOF
}
compile() { # dir classes-output
    mkdir -p "$2"
    "${JBIN}javac" -nowarn --release 8 -cp "$T/lib/servlet-api.jar" -d "$2" $(find "$SRC/$1" -name '*.java')
}
webxml() { # file [context-param name value]...
    local f=$1
    shift
    mkdir -p "$(dirname "$f")"
    {
        echo '<?xml version="1.0" encoding="UTF-8"?>'
        echo '<web-app xmlns="http://xmlns.jcp.org/xml/ns/javaee"'
        echo '         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"'
        echo '         xsi:schemaLocation="http://xmlns.jcp.org/xml/ns/javaee http://xmlns.jcp.org/xml/ns/javaee/web-app_4_0.xsd"'
        echo '         version="4.0">'
        while [ $# -ge 2 ]; do
            printf '  <context-param>\n    <param-name>%s</param-name>\n    <param-value>%s</param-value>\n  </context-param>\n' "$1" "$2"
            shift 2
        done
        echo '</web-app>'
    } > "$f"
}

# OTDS: deployed through a context descriptor that points into the OTDS installation, with a versioned jar
servlet otdsws com.opentext.otds.fixture AuthServlet /health
compile otdsws "$OTDS_DIR/otdsws/WEB-INF/classes"
webxml "$OTDS_DIR/otdsws/WEB-INF/web.xml"
mkdir -p "$SRC/otds-version/com/opentext/otds/fixture" "$OTDS_DIR/otdsws/WEB-INF/lib"
echo 'package com.opentext.otds.fixture; public class Version { public static final String V = "21.2.0"; }' \
    > "$SRC/otds-version/com/opentext/otds/fixture/Version.java"
compile otds-version "$SRC/otds-version-classes"
"${JBIN}jar" cf "$OTDS_DIR/otdsws/WEB-INF/lib/otds-core-21.2.0.jar" -C "$SRC/otds-version-classes" .
mkdir -p "$T/conf/Catalina/localhost"
echo "<Context docBase=\"$OTDS_DIR/otdsws\"/>" > "$T/conf/Catalina/localhost/otdsws.xml"

# Content Web Services: the Content Server address lives in WEB-INF/web.xml
servlet cws com.opentext.livelink.fixture PingServlet /ping
compile cws "$T/webapps/cws/WEB-INF/classes"
webxml "$T/webapps/cws/WEB-INF/web.xml" LivelinkServer cs.example.com LivelinkServerPort 2099

# Archive Center, Brava!, Imaging Web Viewer
servlet archive com.opentext.ecm.asm.fixture StatusServlet /status
compile archive "$T/webapps/archive/WEB-INF/classes"
webxml "$T/webapps/archive/WEB-INF/web.xml"
servlet BravaServer com.opentext.brava.fixture PropertiesServlet /properties
compile BravaServer "$T/webapps/BravaServer/WEB-INF/classes"
webxml "$T/webapps/BravaServer/WEB-INF/web.xml"
servlet WebViewer com.opentext.imaging.fixture ViewerServlet /view
compile WebViewer "$T/webapps/WebViewer/WEB-INF/classes"
webxml "$T/webapps/WebViewer/WEB-INF/web.xml"

# an application of your own with OTDS client classes
servlet portal com.example.portal HomeServlet /home
mkdir -p "$SRC/portal/com/opentext/otds/client/fixture"
echo 'package com.opentext.otds.client.fixture; public class OtdsClient { public String url() { return "x"; } }' \
    > "$SRC/portal/com/opentext/otds/client/fixture/OtdsClient.java"
compile portal "$T/webapps/portal/WEB-INF/classes"
webxml "$T/webapps/portal/WEB-INF/web.xml"

# native libraries of Archive Center and Brava!
cat > "$T/bin/setenv.sh" <<'EOF'
# Archive Center native libraries (libds_jni)
export LD_LIBRARY_PATH=/opt/opentext/otac/software/lib:$LD_LIBRARY_PATH
# Brava! license library
CATALINA_OPTS="$CATALINA_OPTS -Xmx768m -Djava.library.path=/opt/opentext/brava/license"
EOF

# an HTTP/2 connector (h2c) and, if given, the AppWorks Gateway listener
python3 -I - "$T/conf/server.xml" "${OTAG:+com.opentext.otag.tomcat.TomcatLifecycleListener}" <<'EOF'
import sys
path, listener = sys.argv[1], sys.argv[2]
s = open(path).read()
anchor = '  <Service name="Catalina">'
assert anchor in s
s = s.replace(anchor, anchor + '\n\n    <Connector port="8081" protocol="HTTP/1.1" connectionTimeout="20000">\n'
              '      <UpgradeProtocol className="org.apache.coyote.http2.Http2Protocol" />\n    </Connector>', 1)
if listener:
    s = s.replace('<Listener className="org.apache.catalina.startup.VersionLoggerListener" />',
                  '<Listener className="org.apache.catalina.startup.VersionLoggerListener" />\n'
                  '  <Listener className="' + listener + '" />', 1)
open(path, "w").write(s)
EOF
if [ -n "$OTAG" ]; then
    cp "$OTAG" "$T/lib/"
fi
rm -rf "$SRC"
echo "OpenText fixtures in $OUT"

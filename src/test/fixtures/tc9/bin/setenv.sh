#!/bin/sh
# Site settings for the shop instance (maintained by ops)
JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64
CATALINA_PID="$CATALINA_BASE/temp/tomcat.pid"

JAVA_OPTS="$JAVA_OPTS -Djava.awt.headless=true -Dfile.encoding=UTF-8 -Djava.security.egd=file:/dev/./urandom"

# Heap and GC
CATALINA_OPTS="$CATALINA_OPTS -Xms256m -Xmx512m -XX:PermSize=64m -XX:MaxPermSize=256m"
CATALINA_OPTS="$CATALINA_OPTS -XX:+UseConcMarkSweepGC -XX:+CMSClassUnloadingEnabled -XX:+UseParNewGC"
CATALINA_OPTS="$CATALINA_OPTS -verbose:gc -XX:+PrintGCDetails -XX:+PrintGCDateStamps -Xloggc:$CATALINA_BASE/logs/gc.log -XX:+UseGCLogFileRotation -XX:NumberOfGCLogFiles=5 -XX:GCLogFileSize=10M"

# Tomcat switches
CATALINA_OPTS="$CATALINA_OPTS -Dorg.apache.catalina.connector.CoyoteAdapter.ALLOW_BACKSLASH=true"
CATALINA_OPTS="$CATALINA_OPTS -Dorg.apache.jasper.compiler.Parser.STRICT_WHITESPACE=false -DjvmRoute=node1"

LOGGING_CONFIG="-Djava.util.logging.config.file=$CATALINA_BASE/conf/logging.properties"
JAVA_ENDORSED_DIRS="$CATALINA_HOME/endorsed"
UMASK=0027
export CATALINA_OPTS JAVA_OPTS

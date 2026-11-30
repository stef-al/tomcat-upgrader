#!/bin/sh
# api-node instance settings
JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
CATALINA_OPTS="-Xms256m -Xmx768m -XX:+UseParallelOldGC -XX:+UseBiasedLocking -XX:MaxRAMFraction=2"
CATALINA_OPTS="$CATALINA_OPTS --illegal-access=warn -Dorg.apache.el.GET_CLASSLOADER_USE_PRIVILEGED=true"
CATALINA_OPTS="$CATALINA_OPTS -Dapi.node=1"
export CATALINA_OPTS

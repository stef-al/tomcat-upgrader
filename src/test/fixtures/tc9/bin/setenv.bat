@echo off
rem Site settings for the shop instance (Windows hosts)
set "JAVA_HOME=C:\Program Files\Java\jdk1.8.0_392"
set "CATALINA_OPTS=%CATALINA_OPTS% -Xms256m -Xmx512m -XX:MaxPermSize=256m -XX:+UseConcMarkSweepGC"
set "CATALINA_OPTS=%CATALINA_OPTS% -XX:+PrintGCDetails -Xloggc:%CATALINA_BASE%\logs\gc.log"
set "CATALINA_OPTS=%CATALINA_OPTS% -Dorg.apache.catalina.connector.CoyoteAdapter.ALLOW_BACKSLASH=true"
set JAVA_OPTS=%JAVA_OPTS% -Dfile.encoding=UTF-8
set "LOGGING_CONFIG=-Djava.util.logging.config.file=%CATALINA_BASE%\conf\logging.properties"

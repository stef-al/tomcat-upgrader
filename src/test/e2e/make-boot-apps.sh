#!/bin/bash
# Writes small Spring Boot applications for the springboot-real end-to-end scenario: one per embedded Tomcat line,
# each answering GET /hello with the server info of the Tomcat that runs it.
#
#   make-boot-apps.sh OUT_DIR
#
# Builds need Maven and access to Maven Central.
set -euo pipefail
OUT=${1:?usage: make-boot-apps.sh OUT_DIR}
mkdir -p "$OUT"

# name : Spring Boot version (with an older embedded Tomcat) : servlet namespace : Java release
for app in sb2:2.7.18:javax:11 sb3:3.3.13:jakarta:17 sb4:4.0.0:jakarta:17; do
    IFS=: read -r name boot ns java <<<"$app"
    d="$OUT/$name"
    mkdir -p "$d/src/main/java/demo"
    cat > "$d/pom.xml" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>$boot</version>
    <relativePath/>
  </parent>
  <groupId>demo</groupId>
  <artifactId>hello-$name</artifactId>
  <version>1.0</version>
  <properties>
    <java.version>$java</java.version>
  </properties>
  <dependencies>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
EOF
    cat > "$d/src/main/java/demo/HelloApplication.java" <<EOF
package demo;

import $ns.servlet.http.HttpServletRequest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
@RestController
public class HelloApplication {

    public static void main(String[] args) {
        SpringApplication.run(HelloApplication.class, args);
    }

    @GetMapping("/hello")
    public String hello(HttpServletRequest request) {
        return "Hello from " + request.getServletContext().getServerInfo();
    }
}
EOF
done

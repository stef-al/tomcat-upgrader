# Test distributions without network access

The end-to-end tests need real Tomcat distributions. Normally you download them from
`https://archive.apache.org/dist/tomcat/`. Where that is not possible, these scripts assemble equivalent
CATALINA_HOME directories:

- `assemble-dist.sh <tomcat-git> <tag> <tomcat9|tomcat10> <out>` combines the jars of the Debian/Ubuntu
  `libtomcat9-java` / `libtomcat10-java` packages with `bin/`, `conf/` and the manager webapps of the git tag.
- `build-tomcat-from-source.sh <tomcat-src-dir> <version> <out>` compiles a Tomcat 9.0, 10.1 or 11.0 source tree
  with plain `javac` (no Ant, no downloads) and lays the classes out in the jars of a binary distribution. JAX-RPC
  service-ref support is left out because it needs jars the normal build downloads.

The resulting directories are for testing only; they are not identical to the Apache binaries (for example the
Ubuntu jars carry Debian patches and the server number of the packaged release).

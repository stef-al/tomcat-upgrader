"""Builds a Spring Boot style executable jar with an embedded Tomcat, for the springboot command tests.

Usage: python3 -I make_boot_jar.py TOMCAT_10_1_HOME APP_CLASSES_DIR OUT_DIR

The embedded Tomcat jars are assembled from the jars of a Tomcat 10.1 distribution. The jar inside the
application claims version 10.1.20 (file names, pom.properties, ServerInfo), the replacement set in
OUT_DIR/embed/ carries the distribution's own version.
"""
import io
import os
import re
import sys
import zipfile

home, classes, out = sys.argv[1], sys.argv[2], sys.argv[3]
OLD = "10.1.20"


def dist_version():
    with zipfile.ZipFile(os.path.join(home, "lib", "catalina.jar")) as z:
        info = z.read("org/apache/catalina/util/ServerInfo.properties").decode("iso-8859-1")
    return re.search(r"server\.number=(\d+\.\d+\.\d+)", info).group(1)


NEW = dist_version()
PARTS = {
    "tomcat-embed-core": ["lib/catalina.jar", "lib/tomcat-coyote.jar", "lib/tomcat-util.jar", "lib/tomcat-util-scan.jar",
                          "lib/tomcat-api.jar", "lib/servlet-api.jar", "bin/tomcat-juli.jar"],
    "tomcat-embed-el": ["lib/el-api.jar", "lib/jasper-el.jar"],
    "tomcat-embed-websocket": ["lib/websocket-api.jar", "lib/tomcat-websocket.jar"],
}


def embed_jar(artifact, version):
    buf = io.BytesIO()
    seen = set()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zout:
        zout.writestr("META-INF/MANIFEST.MF", f"Manifest-Version: 1.0\nImplementation-Version: {version}\n\n")
        zout.writestr(f"META-INF/maven/org.apache.tomcat.embed/{artifact}/pom.properties",
                      f"groupId=org.apache.tomcat.embed\nartifactId={artifact}\nversion={version}\n")
        for part in PARTS[artifact]:
            with zipfile.ZipFile(os.path.join(home, part)) as zin:
                for e in zin.infolist():
                    if e.is_dir() or e.filename in seen or e.filename.startswith("META-INF/"):
                        continue
                    seen.add(e.filename)
                    data = zin.read(e)
                    if e.filename == "org/apache/catalina/util/ServerInfo.properties":
                        text = data.decode("iso-8859-1")
                        text = re.sub(r"(?m)^server\.number=.*$", f"server.number={version}.0", text)
                        text = re.sub(r"(?m)^server\.info=.*$", f"server.info=Apache Tomcat/{version}", text)
                        data = text.encode("iso-8859-1")
                    zout.writestr(e.filename, data)
    return buf.getvalue()


def stub_jar(group, artifact, version):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("META-INF/MANIFEST.MF", f"Manifest-Version: 1.0\nImplementation-Version: {version}\n\n")
        z.writestr(f"META-INF/maven/{group}/{artifact}/pom.properties",
                   f"groupId={group}\nartifactId={artifact}\nversion={version}\n")
    return buf.getvalue()


def stored(z, name, data):
    info = zipfile.ZipInfo(name, date_time=(2024, 4, 18, 12, 0, 0))
    info.compress_type = zipfile.ZIP_STORED
    z.writestr(info, data)


libs = [("spring-boot-3.2.5.jar", stub_jar("org.springframework.boot", "spring-boot", "3.2.5")),
        ("spring-webmvc-6.1.6.jar", stub_jar("org.springframework", "spring-webmvc", "6.1.6"))]
for artifact in PARTS:
    libs.append((f"{artifact}-{OLD}.jar", embed_jar(artifact, OLD)))

manifest = ("Manifest-Version: 1.0\n"
            "Main-Class: org.springframework.boot.loader.launch.JarLauncher\n"
            "Start-Class: com.example.App\n"
            "Spring-Boot-Version: 3.2.5\n"
            "Spring-Boot-Classes: BOOT-INF/classes/\n"
            "Spring-Boot-Lib: BOOT-INF/lib/\n"
            "Spring-Boot-Classpath-Index: BOOT-INF/classpath.idx\n"
            "Spring-Boot-Layers-Index: BOOT-INF/layers.idx\n\n")
classpath_idx = "".join(f'- "BOOT-INF/lib/{n}"\n' for n, _ in libs)
layers_idx = ('- "dependencies":\n  - "BOOT-INF/lib/"\n- "application":\n  - "BOOT-INF/classes/"\n'
              '  - "BOOT-INF/classpath.idx"\n  - "BOOT-INF/layers.idx"\n  - "META-INF/"\n')

os.makedirs(out, exist_ok=True)
with zipfile.ZipFile(os.path.join(out, "orders-service.jar"), "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr("META-INF/MANIFEST.MF", manifest)
    for root, _, files in os.walk(classes):
        for f in files:
            p = os.path.join(root, f)
            z.write(p, "BOOT-INF/classes/" + os.path.relpath(p, classes).replace(os.sep, "/"))
    z.writestr("BOOT-INF/classes/application.properties", "server.port=8081\n")
    for name, data in libs:
        stored(z, "BOOT-INF/lib/" + name, data)
    z.writestr("BOOT-INF/classpath.idx", classpath_idx)
    z.writestr("BOOT-INF/layers.idx", layers_idx)

embed_dir = os.path.join(out, "embed")
os.makedirs(embed_dir, exist_ok=True)
for artifact in PARTS:
    with open(os.path.join(embed_dir, f"{artifact}-{NEW}.jar"), "wb") as f:
        f.write(embed_jar(artifact, NEW))
print(f"boot jar with embedded Tomcat {OLD}; replacements for {NEW} in {embed_dir}")

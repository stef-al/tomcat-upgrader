"""Build element-attribute model per version from docs_attrs.json. Usage: attr_model.py docs.json tag out.tsv"""
import json, sys, re
d = json.load(open(sys.argv[1])); tag = sys.argv[2]
SIMPLE = {"ajp.xml": "Connector#ajp", "http2.xml": "UpgradeProtocol#org.apache.coyote.http2.Http2Protocol",
          "context.xml": "Context", "host.xml": "Host", "engine.xml": "Engine", "server.xml": "Server",
          "service.xml": "Service", "executor.xml": "Executor", "loader.xml": "Loader", "manager.xml": "Manager",
          "resources.xml": "Resources", "jar-scanner.xml": "JarScanner", "jar-scan-filter.xml": "JarScanFilter",
          "cookie-processor.xml": "CookieProcessor", "sessionidgenerator.xml": "SessionIdGenerator",
          "credentialhandler.xml": "CredentialHandler", "cluster.xml": "Cluster"}
BYCLASS = {"valve.xml": "Valve", "realm.xml": "Realm", "listeners.xml": "Listener", "cookie-processor.xml": "CookieProcessor",
           "credentialhandler.xml": "CredentialHandler", "manager.xml": "Manager", "cluster-manager.xml": "Manager"}
model = {}
def add(k, attrs): model.setdefault(k, set()).update(attrs)
for doc, entries in d[tag].items():
    for e in entries:
        attrs = [re.sub(r"\s+", "", a) for a in e.get("attributes", [])]
        if not attrs: continue
        path = e["path"]
        if doc == "http.xml":
            if "SSLHostConfig" in path: add("SSLHostConfig", attrs)
            elif "Certificate" in path: add("Certificate", attrs)
            elif "PreSharedKey" in path: add("PreSharedKey", attrs)
            else: add("Connector#http", attrs)
            continue
        classes = e["classes"] or re.findall(r"org\.apache\.[\w.]+[\w]", path)
        if doc in BYCLASS and classes:
            for c in classes: add(BYCLASS[doc] + "#" + c, attrs)
            continue
        if doc in SIMPLE: add(SIMPLE[doc], attrs)
        elif doc in BYCLASS: add(BYCLASS[doc] + "#*common*", attrs)
with open(sys.argv[3], "w") as f:
    for k in sorted(model): f.write(k + "\t" + ",".join(sorted(model[k])) + "\n")
print(tag, len(model), "elements")

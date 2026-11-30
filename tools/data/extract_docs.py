"""Extract documented configuration attributes / system properties per Tomcat tag.
Usage: python3 -I extract_docs.py <tomcat-git-dir> <out.json> <tag> [<tag>...]"""
import json, re, subprocess, sys
import xml.etree.ElementTree as ET

def git_show(repo, tag, path):
    r = subprocess.run(["git", "-C", repo, "show", f"{tag}:{path}"], capture_output=True)
    return r.stdout.decode("utf-8") if r.returncode == 0 else None

def git_ls(repo, tag, path):
    r = subprocess.run(["git", "-C", repo, "ls-tree", "--name-only", tag, path], capture_output=True, text=True)
    return r.stdout.split()

def parse(text):
    text = re.sub(r"<!DOCTYPE.*?\]>", "", text, flags=re.S)
    text = re.sub(r"<!DOCTYPE[^>]*>", "", text)
    text = re.sub(r"&(?!(lt|gt|amp|quot|apos|#\d+|#x[0-9a-fA-F]+);)\w+;", "", text)
    return ET.fromstring(text)

def walk(el, path, out):
    for ch in el:
        if ch.tag in ("section", "subsection"):
            walk(ch, path + [ch.get("name", "?")], out)
        elif ch.tag == "attributes":
            attrs, classes = [], []
            for a in ch.iter("attribute"):
                n = a.get("name")
                if not n: continue
                attrs.append(n)
                if n == "className":
                    txt = ET.tostring(a, encoding="unicode")
                    classes += re.findall(r"<(?:strong|code)>\s*(org\.apache\.[A-Za-z0-9_.$]+)\s*</(?:strong|code)>", txt)
            out.append({"path": " / ".join(path), "classes": sorted(set(classes)), "attributes": attrs})
        elif ch.tag == "properties":
            props = [p.get("name") for p in ch.iter("property") if p.get("name")]
            out.append({"path": " / ".join(path), "classes": [], "properties": props})
        else:
            walk(ch, path, out)

def main():
    repo, out_file, tags = sys.argv[1], sys.argv[2], sys.argv[3:]
    result = {}
    for tag in tags:
        docs = {}
        for f in git_ls(repo, tag, "webapps/docs/config/"):
            if not f.endswith(".xml") or f.endswith("project.xml"): continue
            text = git_show(repo, tag, f)
            try:
                root = parse(text)
            except ET.ParseError as e:
                print("parse error", tag, f, e, file=sys.stderr); continue
            entries = []
            body = root.find("body")
            walk(body if body is not None else root, [], entries)
            docs[f.rsplit("/", 1)[1]] = entries
        result[tag] = docs
    json.dump(result, open(out_file, "w"), indent=1)

main()

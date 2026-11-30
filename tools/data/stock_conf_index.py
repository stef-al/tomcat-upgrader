"""Build an index of stock conf/ file blob hashes per release tag (no blob download needed).
Usage: python3 -I stock_conf_index.py <repo> <out.tsv>"""
import re, subprocess, sys
repo, out = sys.argv[1], sys.argv[2]
tags = subprocess.run(["git","-C",repo,"tag","-l"],capture_output=True,text=True).stdout.split()
rx = re.compile(r"^(9\.0|10\.0|10\.1|11\.0)\.\d+(-M\d+)?$")
tags = [t for t in tags if rx.match(t)]
rows = []
for t in tags:
    r = subprocess.run(["git","-C",repo,"ls-tree",t,"conf/"],capture_output=True,text=True)
    for line in r.stdout.splitlines():
        meta, path = line.split("\t")
        mode, typ, sha = meta.split()
        if typ == "blob": rows.append((t, path[5:], sha))
with open(out,"w") as f:
    for r in rows: f.write("\t".join(r)+"\n")
print(len(tags), "tags", len(rows), "rows", len({r[2] for r in rows}), "distinct blobs")

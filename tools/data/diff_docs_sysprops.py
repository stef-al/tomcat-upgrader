import json, sys, re
d = json.load(open(sys.argv[1])); a, b = sys.argv[2], sys.argv[3]
norm = lambda s: re.sub(r"\s+", "", s)
def index(docs):
    idx = {}
    for doc, entries in docs.items():
        for e in entries:
            vals = [norm(x) for x in e.get("attributes", e.get("properties", []))]
            idx.setdefault((doc, e["path"]), {"classes": set(), "vals": set()})
            idx[(doc, e["path"])]["classes"] |= set(e["classes"]); idx[(doc, e["path"])]["vals"] |= set(vals)
    return idx
A, B = index(d[a]), index(d[b])
print(f"### Removed doc sections ({a} -> {b}) with their attributes")
for k in sorted(A):
    if k not in B and k[0] != "systemprops.xml":
        print(" -", k[0], "|", k[1], sorted(A[k]["classes"])); print("     ", sorted(A[k]["vals"]))
sp = lambda I: set().union(*[v["vals"] for k, v in I.items() if k[0] == "systemprops.xml"])
print(f"\n### System properties documented in {a} but not in {b}")
for p in sorted(sp(A) - sp(B)): print("  -", p)
print(f"\n### System properties NEW in {b}")
for p in sorted(sp(B) - sp(A)): print("  +", p)

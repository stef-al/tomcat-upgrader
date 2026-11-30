import json, sys
d = json.load(open(sys.argv[1])); a, b = sys.argv[2], sys.argv[3]
def index(docs):
    idx = {}
    for doc, entries in docs.items():
        for e in entries:
            key = (doc, e["path"])
            vals = e.get("attributes", e.get("properties", []))
            idx.setdefault(key, {"classes": set(), "vals": set()})
            idx[key]["classes"] |= set(e["classes"]); idx[key]["vals"] |= set(vals)
    return idx
A, B = index(d[a]), index(d[b])
# map by class too
def by_class(I):
    m = {}
    for k, v in I.items():
        for c in v["classes"]: m.setdefault(c, set()).update(v["vals"])
    return m
CA, CB = by_class(A), by_class(B)
print(f"### Paths in {a} missing in {b}")
for k in sorted(A):
    if k not in B: print("  -", k, sorted(A[k]["classes"]))
print(f"\n### Removed attributes/properties per path ({a} -> {b})")
for k in sorted(A):
    if k in B:
        rem = sorted(A[k]["vals"] - B[k]["vals"])
        if rem: print("  ", k[0], "|", k[1], "->", rem)
print(f"\n### Classes documented in {a} but not in {b}")
for c in sorted(CA):
    if c not in CB and c.replace("javax","jakarta") not in CB: print("  -", c)

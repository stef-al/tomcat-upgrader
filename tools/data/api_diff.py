import re, sys
EE = r"javax/(servlet|el|websocket|security/auth/message|ejb|mail|persistence|transaction(?!/xa)|annotation/(Generated|ManagedBean|PostConstruct|PreDestroy|Priority|Resource|Resources|security/|sql/))"
def mapj(s): return re.sub(EE, lambda m: "jakarta/" + m.group(0)[6:], s)
def load(v, mj=False):
    cls, mem, dep = {}, set(), set()
    for line in open(f"api/api-{v}.txt"):
        if mj: line = mapj(line)
        p = line.split()
        if p[0] == "C": cls[p[1]] = p
        else:
            mem.add((p[1], p[2], p[3]))
            if p[-1] == "D": dep.add((p[1], p[2], p[3]))
    return cls, mem, dep
c9, m9, d9 = load("9.0.124", True); c10, m10, d10 = load("10.1.62"); c11, m11, d11 = load("11.0.29")
def diff(a, b, label):
    (ac, am, _), (bc, bm, _) = a, b
    rc = sorted(set(ac) - set(bc))
    rm = sorted(x for x in am - bm if x[0] in bc)
    print(f"== {label}: removed classes {len(rc)}, removed members {len(rm)}")
    for x in rc: print("  C", x)
    for x in rm: print("  M", *x)
diff((c9, m9, d9), (c10, m10, d10), "9.0.124 -> 10.1.62")
diff((c10, m10, d10), (c11, m11, d11), "10.1.62 -> 11.0.29")

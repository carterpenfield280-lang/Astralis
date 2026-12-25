#!/usr/bin/env python3
"""Generate bundled catalogs for the app from public sources.

Sources (downloaded into tools-data/):
 - bright.csv: Yale Bright Star Catalogue derived table (public domain),
   HIP id, RA/Dec deg (J2000), V mag, B-V, constellation, Bayer, proper name.
   https://github.com/dyuk108/brightstar_dataset
 - modern_iau.json: Stellarium's IAU constellation line definitions (HIP ids).
   https://github.com/Stellarium/stellarium (skycultures/modern_iau)
 - messier.json: Messier catalogue (names, RA/Dec, mag, type).
Outputs (app/src/main/assets/):
 - stars.txt:          hip<TAB>raDeg<TAB>decDeg<TAB>mag<TAB>bv<TAB>cst<TAB>name
 - constellations.txt: abbr<TAB>name<TAB>hip,hip,hip;hip,hip  (lines split by ';')
 - messier.txt:        name<TAB>raDeg<TAB>decDeg<TAB>mag<TAB>type<TAB>constellation
"""
import csv, json, os, re, sys

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DATA = os.path.join(BASE, "tools-data")
OUT = os.path.join(BASE, "app/src/main/assets")
os.makedirs(OUT, exist_ok=True)

GREEK = {"alf":"α","bet":"β","gam":"γ","del":"δ","eps":"ε","zet":"ζ","eta":"η",
"the":"θ","iot":"ι","kap":"κ","lam":"λ","mu":"μ","nu":"ν","ksi":"ξ","omi":"ο",
"pi":"π","rho":"ρ","sig":"σ","tau":"τ","ups":"υ","phi":"φ","chi":"χ","psi":"ψ","ome":"ω"}

def num(s, default=0.0):
    s = (s or "").strip().replace(",", ".").replace("-", "-")
    s = s.replace("+", "")
    try:
        return float(s)
    except ValueError:
        return default

# --- stars ---
stars = {}  # hip -> line
rows = list(csv.DictReader(open(os.path.join(DATA, "bright.csv"), encoding="utf-8", errors="ignore"), delimiter=";"))
for r in rows:
    try:
        hip = int(r["HIP"])
        ra = num(r["RAdeg"]); dec = num(r["DEdeg"]); mag = num(r["Vmag"], 99)
    except Exception:
        continue
    if mag > 6.5 or not (-90 <= dec <= 90):
        continue
    bv = num(r.get("B-V", ""), 0.65)
    cst = (r.get("Cst") or "").strip()
    name = (r.get("Name") or "").strip()
    if not name:
        bayer = (r.get("Bayer") or "").strip().lower()
        sym = GREEK.get(bayer)
        if sym and cst:
            name = f"{sym} {cst}"
        elif (r.get("Fl") or "").strip() and cst:
            name = f"{r['Fl'].strip()} {cst}"
    stars[hip] = (hip, ra, dec, mag, bv, cst, name)

with open(os.path.join(OUT, "stars.txt"), "w", encoding="utf-8") as f:
    for s in stars.values():
        f.write("\t".join([str(s[0]), f"{s[1]:.5f}", f"{s[2]:.5f}", f"{s[3]:.2f}", f"{s[4]:.2f}", s[5], s[6]]) + "\n")
print(f"stars: {len(stars)}")

# --- constellations (Stellarium modern_iau lines, HIP ids) ---
iau = json.load(open(os.path.join(DATA, "modern_iau.json"), encoding="utf-8"))
nlines = 0
with open(os.path.join(OUT, "constellations.txt"), "w", encoding="utf-8") as f:
    for c in iau.get("constellations", []):
        abbr = c.get("id", "").rsplit(" ", 1)[-1]
        name = (c.get("common_name") or {}).get("native") or (c.get("common_name") or {}).get("english") or abbr
        kept_lines = []
        for line in c.get("lines", []):
            kept = [str(h) for h in line if h in stars]
            # keep maximal consecutive runs of >=2 in the original sequence
            run = []
            for h in line:
                if h in stars:
                    run.append(str(h))
                else:
                    if len(run) >= 2: kept_lines.append(",".join(run))
                    run = []
            if len(run) >= 2: kept_lines.append(",".join(run))
        if kept_lines:
            f.write(f"{abbr}\t{name}\t{';'.join(kept_lines)}\n")
            nlines += 1
print(f"constellations: {nlines}")

# --- Messier ---
def parse_ra(s):
    m = re.match(r"\s*(\d+)h\s*([\d.]+)m", s or "")
    return (int(m.group(1)) + float(m.group(2)) / 60.0) * 15.0 if m else 0.0

def parse_dec(s):
    m = re.match(r"\s*([+-])(\d+)°\s*([\d.]+)′?", s or "")
    if not m: return 0.0
    v = int(m.group(2)) + float(m.group(3)) / 60.0
    return -v if m.group(1) == "-" else v

try:
    mess = json.load(open(os.path.join(DATA, "messier.json"), encoding="utf-8"))
except Exception:
    mess = []
with open(os.path.join(OUT, "messier.txt"), "w", encoding="utf-8") as f:
    for o in mess:
        label = o.get("M", "") + ((" " + o["N"]) if o.get("N") else "")
        f.write("\t".join([label, f"{parse_ra(o.get('RA','')):.4f}", f"{parse_dec(o.get('Dec','')):.4f}",
                           str(num(o.get("V", "9"), 9.0)), (o.get("T") or ""), (o.get("Con") or "")]) + "\n")
print(f"messier: {len(mess)}")
